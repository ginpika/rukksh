# 后端架构总览（Round 3 统一架构）

Rukksh 是一款**单人本地优先（Single-Owner Local-First）的 AI 伙伴系统**，采用按能力域组织的 Spring Boot 模块化单体 + SQLite（WAL + `transaction_mode=IMMEDIATE` + `busy_timeout=15000`）持久化正本。模型调用完全无状态，运行态通过显式参数、上下文工程、任务检查点与持久化存储传递。

> SSO 仅作为单人门禁（`rukksh.sso.single-owner-only=true`），不承载企业多租户权限治理负担。

## 核心架构分层与调用拓扑

```mermaid
flowchart TD
    Web["Web / HTTP / SSE / WS 接入层 (web/*)"]
    Web --> Chat["单聊用例 (agent/chat)"]
    Web --> Group["多智能体群聊 (agent/group)"]
    Web --> Coding["AI IDE 编程工作台 (coding/*)"]
    Web --> Heartbeat["后台心跳与常驻职责 (agent/heartbeat)"]

    Chat --> ContextV3["Context Engine v3 (agent/context)"]
    Chat --> Runtime["AgentRuntime (agent/runtime)"]
    Group --> GroupCtx["GroupContextAssembler"]
    Group --> Runtime
    Heartbeat --> Runner["AgentRunner (agent/runtime)"]
    Subagent["统一有界 SubAgent 引擎 (agent/subagent)"] --> Runner
    Peer["实名成员异步消息 (agent/peer)"] --> Runner
    Runner --> Runtime

    Runtime --> SharedLoop["共享运行时底座 (ai/runtime)"]
    Coding --> SharedLoop

    subgraph SharedLoop["ai/runtime 共享协议与韧性底座"]
        ML["ModelLoop (含重试退避/抖动/Retry-After/CallControl)"]
        OC["OutputContinuation (截断自动续接)"]
        Spill["ToolOutputSpill (超长输出落盘保护)"]
        TB["ToolBatchExecutor (有界并行批执行)"]
        Cal["CalibratedTokenEstimator (在线 EWMA 校准)"]
        CWM["ContextWindowManager (多模态安全窗口管理)"]
    end

    ContextV3 --> MemoryV7["Memory v7 个人记忆 (ai/memory)"]
    ContextV3 --> Knowledge["Document KG & RAG (ai/knowledge)"]
    SharedLoop --> LLM["OpenAiChatClient / AnthropicMessagesStream (ai/llm)"]
```

## 五大核心支柱

### 1. 共享运行时底座（`ai/runtime` + `agent/runtime`）
所有场景（单聊、群聊、子代理、心跳/计划、实名成员委派、AI IDE Coding）共用同一套底层运行协议与韧性机制：
- **`ModelLoop`**：唯一模型 ↔ 工具往返协议循环；支持派生可取消 `CallControl`、可重试失败指数退避 + 抖动 + `Retry-After`、重试前 `retrying` 流式重置（杜绝 SSE 正文拼接污染）、`tool_choice="none"` 优雅收尾。
- **`OutputContinuation`**：主线与 Coding 共用的输出截断续接能力——当上游返回 `finish_reason = length | max_tokens` 时，丢弃不完整 `tool_calls`、累积纯文本段并自动续接。
- **`ToolOutputSpill`**：统一超长工具输出落盘保护，避免单次 MB 级工具输出膨胀 `chat_message.tool_rounds` 与 JVM 堆。
- **`ToolBatchExecutor`**：跨场景共享的有界并发（`MAX_PARALLEL=4`）虚拟线程批执行器，自动透传 `UserScope` / `MemoryScopeCtx` / `AgentScope`，取消信号即时穿透。
- **`AgentRunner` & `TaskRecovery`**：运行中逐轮落结构化 JSON `memory_checkpoint`（含 `work` 数组供 `WorkingSetRestorer` 重启还原），异常/取消兜底落终态（零僵尸 `running` 任务），重启时将中断在途的 `tool_execution` 置为 `uncertain`。

### 2. Memory v7 个人记忆与 Document KG 物理分离（`ai/memory` ↔ `ai/knowledge`）
- **物理隔离、联邦召回**：个人长期记忆（`graph_claim` / `USER` & `AGENT` & `PROJECT`）与文档知识图谱（`graph_entity` / `graph_relation`，`namespace='knowledge'`）物理分离；知识图谱实体不再向 `graph_claim` 写入 JSON 镜像，清空个人记忆（`MemoryItemStore.clearAll(true)`）绝不误删文档知识图谱。
- **诚实审计与单人自编辑**：`MemoryItemStore.insertPersonal(...)` 如实记录 `actor_kind=AGENT` 与 `turn_id`；`MemoryEditService` 在个人模式下允许 Agent 按用户明确要求更新/遗忘 `USER` 画像与 `PROJECT × L1` 结论。
- **时间演化与预算护栏**：`MemoryItemRecall` 结合作用域差异化时间衰减、`access_count` 强化与 `salience` 综合排序；`MemorySnapshotBuilder` 将非指令/非置顶 `USER` 画像预算封顶在总记忆预算的 35%，防止挤压项目记忆与工作集；`MemoryProvider` 将 `directive` 放入 `Layer.TASK / Trust.AUTHORITATIVE_STATE`，其余动态记忆放入 `Layer.EVIDENCE / Trust.DATA`。
- **KV-Cache 友好的中轮刷新与夜间整理**：`MemoryLiveContext` 先用 O(1) 水印短路，仅在有变动时以尾部 `<context-reminder source="memory_delta">` 追加；`MemoryMaintenanceService` 定期清理过期快照并归档长期未访问的低显著度情节。

### 3. Context Engine v3（`agent/context` + `agent/chat`）
- **KV-Cache 零击穿不变量**：
  - `tools` 顺序恒定为 `[core..., read_context_source, sticky_deferred...]`，粘性延迟工具持久化在 `hub_session.loaded_tools_json` 中；
  - `ChatSteering` 与 `CodingMemory` 绝不原地改写 `messages[0]` / `messages[1]`，所有中轮补充与记忆增量均以尾部 `<context-reminder>` 追加；
  - `CalibratedTokenEstimator` 基于供应商真实 `prompt_tokens` 做在线 EWMA 校准，多模态图片固定成本核算，彻底消除 Base64 图像导致的错误溢出与压缩风暴。
- **保留 R1 Role-Play Scene Fork，移除 R2/R3 历史包袱**：完整保留 `hub_session.scene_fork_enabled` 与 `ChatScenes` 副本分叉/合并/丢弃能力；移除跨分支关联失忆（R2）与派生回复级联隐藏（R3），分支会话独立演进。
- **SQL 切片与完整压缩覆盖**：`ContextProvider.fragmentsAfter(req, cutoff)` 在 SQL 层按压缩水位切片加载历史；`ChatCompactionService` 与 `ContextPlan` 完整纳入 `scene_summary`、`KIND_SUBAGENT`、`KIND_SUBAGENT_BATCH`。
- **Anthropic 缓存写入全链路计费**：完整采集并计价 `cache_creation_input_tokens`（默认 `1.25×` 或显式 `cache_write_per_million`）。

### 4. 五大多智能体协同场景与统一 SubAgent 内核
- **单聊委派（`agent/subagent`）**：单一有界、可取消的 SubAgent 执行内核（同步/异步均过 `concurrency` 信号量、`CallControl` 取消登记与步数上限）；`ScopedSubagentRun` 支持 `round == MAX_MODEL_CALLS` 的 `tool_choice="none"` 优雅收尾；`SubagentDeliveryService` 固定批次总结的 `sceneId` 与原报告一致。
- **多智能体群聊（`agent/group`）**：Grok 风格无状态机群聊，使用独立 `hub_session.routing_mode` 列、轮次串行防交错、`[PASS]` 首部缓冲防 SSE 闪现、`MemoryEvidence.ref` 标准 JSON 记忆取证、回退联动记忆撤回及内联窗口溢出兜底。
- **后台心跳与常驻职责（`agent/heartbeat`）**：受控轮数 + 停机即取消 + `delegate_subagent` 与 `delegate_heartbeat` 共享单拍配额 + 后台工具面过滤不可路由工具（`chrome`/`web_browser`/`coding_task`）。
- **实名成员异步消息（`agent/peer`）**：独立有界轮数与停机可取消，共享知识检索且隔离收件成员私有记忆。
- **AI IDE 编程工作台（`coding/*`）**：独立沙箱副本、基线 Diff、操作日志与多角色只读专家（`CodingSubagents`），复用 `ModelLoop`、`ToolBatchExecutor`、`ContextWindowManager` 与 `CodingMemory`。

### 5. 模块边界与分层守门
`LayeringTest`（ArchUnit）在每次构建时强制守门：
- `ai.core` 不依赖 `ai.knowledge` / `ai.memory` / `agent`；
- `ai.runtime` 不依赖 `agent` / `ai.memory` / `coding` / `web`；
- `ai.knowledge` 与 `ai.memory` 互不反向依赖 `agent` 且彼此物理隔离；
- `coding.{engine,context,repository,runner,store}` 不依赖 `agent` / `web`；
- 非 `web` 包不依赖 Spring Web / Servlet 类型；`ChatContextService` 不执行模型或工具。

## 修改索引

| 想修改的行为 | 首先查看 |
| --- | --- |
| HTTP / SSE / 单人 SSO 门禁 | `web/sso/SsoInterceptor`、`web/controller/ChatController`、`GroupChatController` |
| 单聊循环、停止、插话与流式重置 | `agent/chat/ChatTurnRunner`、`ChatSteering`、`ChatLiveStore` |
| 上下文装配、KV-Cache 与 Role-Play Scene | `agent/chat/ChatContextService`、`ChatScenes`、`agent/context/ContextBuilder`、`ContextPlan` |
| 共享模型循环、截断续接与超长输出落盘 | `ai/runtime/ModelLoop`、`OutputContinuation`、`ToolOutputSpill`、`ToolBatchExecutor`、`CalibratedTokenEstimator` |
| 个人记忆 v7 与维护整理 | `ai/memory/MemoryPolicy`、`MemorySnapshotBuilder`、`MemoryLiveContext`、`MemoryMaintenanceService` |
| 文档知识图谱与中英文混合 RAG | `ai/knowledge/store/GraphStore`、`ChunkStore`、`retrieval/FastSearchService`、`KeywordRecaller`、`EntityEnricher` |
| 统一有界 SubAgent 与投递 | `agent/subagent/SubagentService`、`ScopedSubagentRun`、`agent/chat/SubagentDeliveryService` |
| 多智能体群聊 | `agent/group/GroupChatService`、`GroupContextAssembler`、`GroupFloorScheduler`、`GroupSessionStore` |
| 后台心跳与成员异步消息 | `agent/heartbeat/HeartbeatService`、`agent/peer/AgentMessageService` |
| AI IDE 编程工作台 | `coding/CodingService`、`coding/engine/CodingSubagents`、`coding/integration/CodingMemory` |
