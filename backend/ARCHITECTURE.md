# 后端架构总览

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

    Chat --> ContextV4["Context Engine v4 (agent/context)"]
    Chat --> Runtime["AgentRuntime (agent/runtime)"]
    Group --> GroupCtx["GroupContextAssembler"]
    GroupCtx --> ContextV4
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

    ContextV4 --> MemoryV8["Memory v8 个人记忆 & 自我演化 (ai/memory)"]
    ContextV4 --> Knowledge["Document KG & RAG (ai/knowledge)"]
    SharedLoop --> LLM["OpenAiChatClient / AnthropicMessagesStream (ai/llm)"]
```

## 从一轮请求看职责边界

| 阶段 | 负责的代码 | 应保持的行为 |
| --- | --- | --- |
| 接受请求 | 单聊 `ChatTurnRunner` 与 `ChatLiveStore`，群聊 `GroupChatService` | 同一会话只有一轮前台生成。同步请求、首个 SSE 事件之前也要拦截回退。 |
| 选择上下文 | `ContextPlan` 与 `MemoryLiveContext` | 每次尝试复核已选记忆，再拟合出站副本。群聊按消息行保护本轮用户输入，裁剪后合并连续同角色发言。后台由 `WindowGuard` 检查预算。 |
| 执行与提交 | `AgentRuntime`、`ModelLoop`、`ChatTurnRunner.settleReply` | 单聊把回复、轮次配对、产物与任务终态放在一个短事务里。模型调用在事务外，回答后的提炼故障单独处理。 |
| 回退 | `ChatSessionService`、`GroupSessionStore`、`TaskStore`、`MemoryRetractionStore` | 用触发轮次、服务端写入的 `turn_key` 和父任务关系定位派生任务。撤回来源并保留审计。迟到回报在提交事务中复核，清空记忆保留已撤回任务的编号。 |

故障复现、验证范围及剩余限制见[第一轮整修记录](../docs/reviews/backend-stability-round1-2026-12-13.md)。

## 五大核心支柱

### 1. 共享运行时底座（`ai/runtime` + `agent/runtime`）
所有场景（单聊、群聊、子代理、心跳/计划、实名成员委派、AI IDE Coding）共用同一套底层运行协议与韧性机制：
- **`ModelLoop`**：唯一模型 ↔ 工具往返协议循环；支持派生可取消 `CallControl`、可重试失败指数退避 + 抖动 + `Retry-After`、重试前 `retrying` 流式重置（杜绝 SSE 正文拼接污染）、`tool_choice="none"` 优雅收尾。
- **`OutputContinuation`**：主线与 Coding 共用的输出截断续接能力——当上游返回 `finish_reason = length | max_tokens` 时，丢弃不完整 `tool_calls`、累积纯文本段并自动续接。
- **工具原文和预览**。单聊在共享循环截断前保存允许回读的完整结果，按任务和会话校验 `artifact`，用 `read_context_source` 分页。Coding 的 `read_spill` 仅接受当前运行的逻辑句柄。无法保留原文时提示缩小范围。
- **`ToolBatchExecutor`**：跨场景共享的分段并行批执行器（连续只读段按 `MAX_PARALLEL=4` 虚拟线程并发，写操作作为串行屏障），自动透传 `UserScope` / `MemoryScopeCtx` / `AgentScope`，取消信号即时向同批兄弟任务广播。
- **`AgentRunner` & `TaskRecovery`**：后台执行统一接入 `ContextWindowManager.WindowGuard` 发送前窗口准入与熔断保护；运行中逐轮落结构化 JSON `memory_checkpoint`（含 `work` 数组供 `WorkingSetRestorer` 重启还原），异常/取消兜底落终态，`ToolExecutionRecorder` 识别软/硬失败并记录演化信号，重启时将中断在途的 `tool_execution` 置为 `uncertain`。

### 2. Memory v8 个人记忆、自我演化与 Document KG 边界（`ai/memory` ↔ `ai/knowledge`）
- **存储边界**。个人长期记忆与部分知识关系共用 `graph_claim`，通过归属、命名空间和来源类型区分。个人记忆的可见性、体检（`MemoryHealthService`）、目录（`MemoryCatalogService`）、巩固（`active()`）与双时态查询（`asOf()`）均严格排除 `owner='KNOWLEDGE'` 与内部项目文档/锚点/图元数据。
- **信念修正、偏好冲突与权限**。`MemoryExtractor` 仅对规范化正文精确相等走零成本 `NOOP`，所有数值/版本/否定更正及自动推断软偏好均进入冲突裁决（`SUPERSEDE`/`UPDATE`）；`UserProfileService` 重复印证软偏好时自动续期 30 天、抬升 `salience` 并自动提交 `repeated` 候选；`MemoryEditService` 严禁 Agent 改写 `manual`/`pinned` 用户正式画像。
- **有界延迟召回与发送前复核**。`EmbeddingClient` 与 `RerankClient` 在交互读路径启用线程级超时护栏（默认 1.8s / 1.5s，零重试 + 60s LRU 查询向量缓存），超时无缝降级本地词法；`MemoryItemRecall` 精排后不再回填未精排尾部噪声。`MemoryLiveContext` 每次按已选 ID 复核可见性和工作项状态。共享撤权和工作项归档不一定写入 `memory_revision`。
- **统一事件回读与撤回闭环**。`graph_episode` 持有完整索引化元数据（`kind/actor/title/agent_id/project_id/session_id/task_id/identity`），`MemoryRecall`（`mode="event"`）按授权与去重合并 `graph_episode` 与 `memory_event`；回退时联动撤回 `ingest:*`/`window:*` 副本及依赖经验。
- **经验与人工审阅**。按成员配置手动、审阅、主动三档。`reflect_and_learn` 记录带来源的假设，自评按独立任务或群提问去重，仅供参考。模型读取要求人工确认，旧库自评通过的记录也须复核。用户可以单独发布改写后的通用原则。项目停用、虚构身份、临时会话和总开关在模型入口生效。
- **回答依据**。`lesson_delivery` 按提交时选中的经验编号保存与单聊轮次的关系，不依赖保留完整模型请求。输入证据和模型实际采纳是两件事。撤回会扣回已删除任务产生的自评，停用来源失效的经验，并阻止失效任务再次写回。
- **临时对话**。创建时设置 `memory_off`，分支继承。临时对话关闭个人记忆、经验、图谱与跨任务委派。历史消息、附件、会话内工具证据和执行记录仍保留。

### 3. Context Engine v4（`agent/context` + `agent/chat` + `agent/group`）
- **单聊自动压缩**。输入框齿轮控制当前会话的 `autoCompact`，旧会话默认开启，分支继承设置。关闭后沿用已有摘要，停止新的后台压缩和可选固定滑窗。手动整理、发送前限长和原文回读仍可用。服务端 `CONTEXT_COMPRESS_HISTORY=false` 优先禁用自动压缩。
- **压缩预算**。单聊和群聊按可回放历史的估算量判断，默认阈值为扣除输出预留、安全余量、系统提示和工具定义后预算的 65%。`CONTEXT_COMPACT_HIGH_WATER_TOKENS` 默认为 0，显式设为正数时取更低的阈值。临时工具结果和动态提醒不累计进历史。单聊自动保留约三成近期正文，至少两轮。群聊保留最近六条有效消息。
- **持久摘要**。单聊与群聊先按时间顺序分批，超长内容分段，各批携带前序摘要。只有全批成功且范围仍有效才更新检查点。自动写入要求估算至少节省 512 Token 且达到原替换部分的 20%。手动整理保留用户指定的范围，不受收益门槛限制。详见[压缩评估和整改验证](../docs/reviews/context-compression-2026-12-19.md)。
- **Tier-1 微压缩与逐次发送**。单聊与群聊在工具往返与重试时通过 `ContextPlan` 重建出站副本：超预算时优先对陈旧在途工具结果做 Tier-1 原地微压缩（归档并收束为紧凑指针，保留 `tool_calls/tool_call_id` 配对），保护历史对话与本轮记忆/RAG；`read_context_source` 支持 `pattern` 正则行筛选与 `start_line/end_line` 行读；没有归档回调的场景（如群聊）会裁剪工具正文。必选输入仍超窗时在本地拒绝发送。详见[第七轮评审](../docs/reviews/agent-architecture-review-round7-2026-12-13.md)。
- **稳定缓存前缀与线格式校准**。
  - `tools` 顺序恒定为 `[core..., read_context_source, sticky_deferred...]`，粘性延迟工具持久化在 `hub_session.loaded_tools_json` 中；
  - `AnthropicMessagesRequest` 将 Breakpoint #3 稳定锚定在活跃工具轮之前的最后历史 `assistant` 上，BP #4 落在尾部最新消息，避免多轮工具循环让跨轮历史缓存失活；
  - `CalibratedTokenEstimator` 基于真实出站 `wire` payload 按 `(provider, model, apiFormat, hasTools)` 分桶做在线 EWMA 校准，自动跳过含图请求与内部 `_anthropic_content`/`signature` 字段；
  - `ChatSteering` 以尾部提醒追加轮内补充，单聊、群聊与演化提供者均通过动态尾部提醒注入，不破坏静态前缀。
- **保留 R1 Role-Play Scene Fork，移除 R2/R3 历史包袱**：完整保留 `hub_session.scene_fork_enabled` 与 `ChatScenes` 副本分叉/合并/丢弃能力；轮中 `settle` 仍保持该轮 `FICTION` 身份防渗漏。
- **SQL 切片、条件结算与压缩熔断**。`ContextProvider.fragmentsAfter(req, cutoff)` 按压缩水位取历史；`ChatCompactionService` 在阶段压缩收口时联动蒸馏本会话工作集；`ContextWindowManager.WindowGuard` 为 Coding 与后台执行提供连续不收敛熔断保护与滞回压缩。
- **Anthropic 缓存写入全链路计费**：完整采集并计价 `cache_creation_input_tokens`（默认 `1.25×` 或显式 `cache_write_per_million`）。

### 4. 五大多智能体协同场景与统一 SubAgent 内核
- **单聊委派（`agent/subagent`）**：单一有界、可取消的 SubAgent 执行内核；`SubagentContextProvider` 改用日粒度日期保护跨子代理缓存前缀。
- **多智能体群聊**。按群维护前端消息、草稿与流状态。`group_turn` 在成员发言前关联触发消息和快照。回退事务校验同群用户消息及所见最后一条消息，更新版本、撤销来源、删除消息，任一步失败均回滚。压缩只在版本、项目、原摘要同时匹配时提交。界面向前分页，模型按压缩水位读精简列。
- **工具结果**。终端、编程、工作项目和待办通过结构化状态交付。旧工具由兼容适配器处理。稳定投递编号按会话、轮次和调用编号去重。结果不明的操作可在成员详情核对，核对仅改审计记录。已有外部效果不会随回退撤销。
- **后台心跳**。手动模式停止自动唤醒。默认审阅模式仅按已启用的职责唤醒。主动模式额外领取无项目范围内未恢复的同会话同工具重复失败或有效交接。成功确认，无动作也完成，失败冷却 15 分钟，最多三次。每日自动运行次数、Token、人民币费用在派发前核验，已开始的调用可能超预算。详见[第九轮整改记录](../docs/reviews/round9-implementation.md)。
- **实名成员异步消息（`agent/peer`）**：独立有界轮数、统一窗口准入与停机可取消，共享知识检索且隔离收件成员私有记忆。结果回投来源会话，不作为收件人的全局记忆提炼。
- **AI IDE 编程工作台（`coding/*`）**：独立沙箱副本、基线 Diff、操作日志与多角色只读专家（`CodingSubagents` 补齐重试准入与 `ResolvedModel`），复用 `ModelLoop`、`ToolBatchExecutor`、`ContextWindowManager` 与 `CodingMemory`。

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
| 个人记忆 v8、维护整理与自我演化 | `ai/memory/MemoryPolicy`、`MemoryExtractor`、`MemoryBudget`、`MemoryLiveContext`、`MemoryMaintenanceService`、`ai/memory/evolution/CognitiveEvolutionStore`、`agent/context/EvolutionContextProvider` |
| 文档知识图谱与中英文混合 RAG | `ai/knowledge/store/GraphStore`、`ChunkStore`、`retrieval/FastSearchService`、`KeywordRecaller`、`EntityEnricher` |
| 统一有界 SubAgent 与投递 | `agent/subagent/SubagentService`、`ScopedSubagentRun`、`agent/chat/SubagentDeliveryService` |
| 多智能体群聊 | `agent/group/GroupChatService`、`GroupContextAssembler`、`GroupFloorScheduler`、`GroupSessionStore` |
| 后台心跳与成员异步消息 | `agent/heartbeat/HeartbeatService`、`agent/peer/AgentMessageService` |
| AI IDE 编程工作台 | `coding/CodingService`、`coding/engine/CodingSubagents`、`coding/integration/CodingMemory` |
