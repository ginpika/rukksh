# Rukksh Agent 全面架构评估与第五轮深度复审（Round 5）

2026-12-04 · 评审基线：`main`（`5601960`）+ 工作区未提交的 Round 4 改动（30 个文件，+727/-475 行）。本轮对后端全量能力域（运行时底座、LLM 协议、单聊、群聊、子代理、心跳、实名委派、AI IDE Coding、Computer-Use、个人记忆 v7、文档 KG/RAG、项目/待办、提示词系统、安全/部署、SQLite 持久化）以及前后端 SSE/WS 协议进行了全栈源码级复审与实证验证。

---

## 一、执行摘要与整体架构评估

### 1.1 总评结论

经过前四轮高强度重构，Rukksh 已经具备非常扎实的技术亮点：模块化单体分层清晰（ArchUnit 13 条规则守门）、OpenAI/Anthropic 双协议流式适配完整、单聊 `ChatLiveStore` + `ChatSteering` 体验领先、记忆提取的“逐条原话取证 + 租约作业表 + 重置代号围栏”具备很好的工程功底、Coding IDE 拥有清晰的状态机与产物 Diff 验收闭环。

但站在第五轮的全局视角审视，**系统已经到达“局部补丁收益递减、结构债务集中反噬”的拐点**。本轮我们不仅复核了 Round 4 的未提交改动，更挖出了 **12 个此前四轮均未发现的 P0 阻断级缺陷**（包括 `sqlite-jdbc` 静默丢弃 5/6 个 PRAGMA 导致生产环境 `foreign_keys=OFF` & `busy_timeout=3000ms`、心跳/计划崩溃重启触发无限启动崩溃环、`ProjectKnowledgeStore.progress()` 必现 SQL 报错、心跳主会话绕过全部终端 ACL 与工具白名单、Coding 确认 `UNKNOWN` 操作反而骗模型说 `NOT_EXECUTED`、`ContextWindowManager` 二次压缩把可撤回记忆永久烤进摘要等）。

**一句话判断**：Rukksh 当前最大的风险不是“功能不够多”，而是**功能面（6+ 条 Agent 执行路径、90+ 张 SQLite 表）已经远远超过统一治理底座的覆盖能力**。如果继续在现有可变结构上打补丁，每一轮修好单聊，都会在群聊、心跳、子代理、Coding 或迁移升级的交界处炸出新的 P0。下一轮（Round 5）必须停止横向加功能，转入**“P0 止血 → 统一核心运行契约 → 解耦存储正本 → 删减历史化石层”**的结构性收口。

### 1.2 全架构九维评估卡

| 评估维度 | 当前成熟度 | 值得保留的优秀设计 | 核心结构短板 |
| --- | :---: | --- | --- |
| **底层运行时与协议**（`ai/runtime`, `ai/llm`） | ★★★★☆ | 共享 `ModelLoop`、Anthropic 思考签名与缓存断点、EWMA 在线 Token 校准、OkHttp `CallControl` 派生取消 | `ModelLoop` 挂了 29 个回调且直接原地改可变 JSON；截断续接达上限后仍放行残缺 `tool_calls`；`ContextWindowManager` 二次压缩严重串味；`ToolBatchExecutor` 缺全局并发上限与兄弟取消 |
| **上下文工程**（`agent/context`, `agent/chat`） | ★★★☆☆ | `ContextPlan` 分层/信任模型、单聊延迟工具粘性加载、`ChatCompactionService` SQL CAS | 仅单聊接了 `ContextPlan`；`ContextPlan` 淘汰序倒挂（先丢本轮记忆/RAG 再裁旧闲聊）且没用校准估算器；`manage_scene` 允许模型自写 `Trust.INSTRUCTION`；群聊原地改尾部破坏缓存 |
| **个人记忆与知识图谱**（`ai/memory`, `ai/knowledge`） | ★★★☆☆ | SQL 级 `MemoryPolicy` 可见性、逐条用户原话验证、租约 Outbox + 重置围栏、版本 CAS 向量回写 | `graph_claim` 五合一上帝表导致 Purge/Catalog/Health 反复跨界泄露；虚构角色扮演可覆盖真实项目 L1；缺 `world_id`；检索热路径同步阻塞最坏 130s 且 Rerank 分数尺度倒挂 |
| **多智能体协同与后台自治**（`group`, `subagent`, `heartbeat`, `peer`） | ★★☆☆☆ | 群聊 `[PASS]` 首部缓冲、ScopedSubagent 读写授权设计、心跳与前台解耦 | 6 套路径各自为政；7 套重叠子代理状态机；心跳主会话无工具白名单/无终端 ACL/崩溃后重启必现启动死循环；群聊发消息/回退/压缩竞态；无全链路运行预算与持久投递 Outbox |
| **AI IDE 编程工作台**（`coding/*`） | ★★★★☆ | 显式状态机、独立沙箱副本、基线 Diff + 产物哈希验收、准入与并发双信号量、自动验证与审阅门 | 与主线完全平行的 16 张表与独立运行时；`maxRounds=0` 且默认无 token 上限；确认 `UNKNOWN` 后向模型谎报 `NOT_EXECUTED`；`CodingStream` 写 SQLite 风暴 + 500ms 轮询；零磁盘/容器 GC |
| **工具与 Computer-Use**（`ai/core/tool`, `ai/computer`） | ★★☆☆☆ | `ToolValidator` 参数自检、ComfyUI `isOneShot` 防重、只读工具批并行 | **`CapabilityGuard` 只活在 3 处 Javadoc 中，代码根本不存在**；SSH 派发后异常盲目重执行；Docker 镜像装 Chromium 而 `ChromeBrowser` 硬编码 Chrome；双 Playwright 引擎无空闲回收且存在 DNS Rebinding |
| **安全边界与部署运维**（`web/sso`, `docker-compose`, `nginx`） | ★★☆☆☆ | 单人模式定位明确、桌面壳一次性 Token 机制、`ChromeSocket` 32B 配对密钥 | 默认 `0.0.0.0:18081` + 无 SSO 注入管理员；`isAllowedOwner` 空表放行 + 硬编码 `ginpika`；5 处不一致的管理员判定；Docker/SSH 目标越权配置与明文密钥回显；缺反向代理头策略与 `/ws/workspaces/terminals/` 反代 |
| **持久化与数据演进**（`persistence`, `schema.sql`） | ★★☆☆☆ | `VACUUM INTO` 迁移前备份、`transaction_mode=IMMEDIATE` 意识 | **`hikari.connection-init-sql` 静默丢弃 5/6 PRAGMA（含 `foreign_keys=ON` 和 `busy_timeout=15000`）**；90+ 张表含大量退役化石表；多步写缺事务；无备份轮转与权限收紧 |
| **可观测性、前后端契约与测试**（`stats`, `web`, `frontend`, `test`） | ★★★☆☆ | 611+ 后端单测、ArchUnit 分层守门、单聊 `ChatLiveStore` 断点续传与 `reset` | `WebExceptionAdvice` 把全部 `IOException` 静默吞成 HTTP 200；群聊缺 `reset`/续传且双发 `error`；Coding 时间线主子 `attempt` 串联污染；`cache_write_per_million` 未接通保存接口；缺真实池/重启集成与中文质量评测集 |

---

## 二、Round 4 未提交改动专项复核

工作区当前 30 个修改文件落地了 Round 4 报告中“记忆权威分层、单聊/Coding 轮内记忆刷新、单聊压缩 CAS”三个切片，方向正确且 70 项相关架构与回归测试通过（JDK 21 实测）。但逐行审计发现，**这批未提交改动自身引入或遗留了 7 个明显问题**，合并前应一并处理：

1. **老用户的历史指令被静默降级且无恢复路径（P1）**：`SchemaMigrations.migrateV2MemoryScope()` 将历史 `directive` 设为 `source_kind='inferred'`，而 Round 4 新增的 `ItemRow.isConfirmedDirective()` 要求 8 列同时匹配且必须 `source_kind='real'`。所有迁移过来的用户全局规则会被静默降级为 `未确认规则，仅供参考`，且 `updateContentCas()` 不会修正 `source_kind`。 [ItemRow.isConfirmedDirective](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/store/MemoryItemStore.java#L48-L56) · [v2 迁移](../../backend/src/main/java/cc/ginpika/rukksh/persistence/migration/SchemaMigrations.java#L194-L199)
2. **指令写保护在无 `MemoryScopeCtx` 时 Fail-Open（P1）**：`MemoryItemStore.insertInternal()` 与 `updateContentCas()` 的判定条件为 `caller != null && (...)`，当调用方未绑定 `MemoryScopeCtx` 时直接放行（与 `UserProfileService.approve()` 的 fail-closed 行为矛盾）。此外 `MemoryVocabulary.isProtected()` 和 `protectedVisible()` 仍只判断 `scope='directive'` 而未检查 `isConfirmedDirective()`。 [MemoryItemStore 守门](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/store/MemoryItemStore.java#L212-L217) · [updateContentCas 守门](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/store/MemoryItemStore.java#L700-L705)
3. **`MemoryProvider` 收窄 `capture()` 导致 Subagent / Heartbeat 失去轮内记忆刷新（P1）**：Round 4 将 `MemoryLiveContext.capture(snapshot)` 限制为仅 `req.surface() == Surface.CHAT` 执行，导致 Subagent 与 Heartbeat 不再携带 `_rukksh_memory`，长工具轮中记忆被撤回/编辑后不会再刷新。 [MemoryProvider](../../backend/src/main/java/cc/ginpika/rukksh/agent/context/MemoryProvider.java#L88-L90) · [systemSuffix](../../backend/src/main/java/cc/ginpika/rukksh/agent/context/MemoryProvider.java#L146-L148)
4. **`MemoryLiveContext.revalidate()` 单调丢失 + 无法追踪 `superseded_by`（P1）**：`refresh()` 执行 `CURRENT.set(refreshed)` 覆盖了初始快照，若重试期间临时受预算裁剪或被开关屏蔽，后续尝试永久丢失原候选集；同时只按 `old.id()` 查 `visibleById()`，一旦条目被 `supersede(oldId, newId)` 取代，该事实在轮内直接消失而不是切到新版本。 [MemoryLiveContext](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryLiveContext.java#L130-L155)
5. **Coding 记忆刷新撞上 `ContextWindowManager` 二次压缩 Bug（P0/P1）**：`CodingService.beforeAttempt()` 刷新 `<rukksh-memory>` 后再调 `CodingContext.compact()`。第一次压缩把原始用户输入 + `<rukksh-memory>` + `<context-compaction>` 合并进同一条 `messages[1]`；**第二次压缩**命中 `text.contains("<context-compaction")` 分支，将整个 `<rukksh-memory>` 原文喂给摘要器，**把可撤回记忆永久烤进自然语言摘要**；随后 `afterCompaction` 找不到旧标签，直接在工具循环末尾追加一条孤立的 `role="user"` 消息（紧跟在 `role="tool"` 后），且超预算时直接抛 `ContextOverflow` 中断运行而非省略可选记忆块。 [ContextWindowManager](../../backend/src/main/java/cc/ginpika/rukksh/ai/runtime/ContextWindowManager.java#L79-L117) · [CodingContext](../../backend/src/main/java/cc/ginpika/rukksh/coding/context/CodingContext.java#L95-L109) · [CodingMemory](../../backend/src/main/java/cc/ginpika/rukksh/coding/integration/CodingMemory.java#L79-L103)
6. **软偏好（`learnPreference`）缺少去重冲突处理且霸占受保护高优位（P1）**：`MemoryExtractor.decideAction()` 跳过全部 `PROFILE_SCOPES`，`learnPreference()` 只按精确正文指纹去重，导致同义改写或相互矛盾的软偏好同时以 `owner='USER'` 存活；且因为 `owner='USER'` 被 `MemoryVocabulary.isProtected()` 判为受保护，30 天自动软偏好绕过相关性阈值与精排，排序甚至高于项目事实与 `open_issue`。 [UserProfileService.learnPreference](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/UserProfileService.java#L97-L133) · [MemoryExtractor.decideAction](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryExtractor.java#L229-L234)
7. **`ChatCompactionService` 场景内压缩静默丢弃插话，且 `HubSessionStore` 重绑未关闭 `chat_scene`（P1）**：`ChatCompactionService` 在 `sceneId != null` 时未把 `KIND_STEER`/`KIND_STEER_REPLY` 纳入压缩输入但推进了 `cutoffMessageId`，场景内插话永久丢失；同时 `HubSessionStore.setProject()`/`updateConfig(agentId)` 只清空 `hub_session.active_scene_id` 而未将 `chat_scene.status` 置为 `ended`，导致 `ChatScenes.active()` 仍返回僵尸场景并永久阻塞新建/恢复场景。 [ChatCompactionService](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatCompactionService.java#L185-L191) · [HubSessionStore](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/store/HubSessionStore.java#L57-L71) · [ChatScenes.active](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatScenes.java#L390-L394)

---

## 三、五大深层根因诊断（为什么四轮重构后交界处仍在爆 P0？）

在罗列具体缺陷前，先看穿背后的 5 个系统性根因：

1. **协议层统一了，但治理层分裂成 6 套平行宇宙**：`ModelLoop` 和 `AgentRuntime` 统一了模型往返循环，但**上下文装配、工具鉴权、预算控制、并发准入、事件推流、崩溃恢复**在单聊、群聊、旧子代理、Scoped 子代理、心跳/计划、实名消息、Coding 七条路径上依然各自实现。每修一处，其余五处照旧裸奔。
2. **用“可变无类型 JSON + XML 文本标记”替代不可变领域 IR**：一个 OpenAI 形状的 `ObjectNode body` 同时充当工作转录、数据库检查点、轮内记忆刷新目标、插话缓冲、压缩输入与网络出站体。各层被迫在字符串里偷渡 `_rukksh_memory`、`_rukksh_memory_slot`、`<rukksh-memory>`、`<context-compaction>`，导致压缩、刷新、插话、多模态和协议转换两两碰撞。
3. **上帝表过载与 90+ 张表的“地质化石层”**：`graph_claim` 混装 5 类完全不同生命周期的数据；数据库同时共存两代图谱表、两代情景表、退役圆桌与 11 张 `collaboration_*` 表、4 套待办/进度表、16 张平行 `coding_*` 表。为绕开表设计欠账，业务层写出了 130 行嵌套 `json_extract` SQL CTE，又因 `foreign_keys=ON` 实际未生效而掩盖了大量删除/引用完整性炸弹。
4. **“文档里的权限设计”替代“服务端 Fail-Closed 门禁”**：`CapabilityGuard` 被写进 3 个核心类 Javadoc 却从未实现；`ProjectWorkflowService` 用中英文正则解析聊天文本当授权门；`manage_scene` 允许模型把自写约束升级为系统指令；心跳提示词口头约束“不要写知识库”却在代码里开放了全部写工具和全部终端目标。
5. **测试覆盖“局部机制”，漏掉“真实基础设施与跨边界组合”**：611 项单测主要验证独立类或手工 SQLite 连接，从未测试过“Spring Boot + Hikari 真实连接池的 PRAGMA 生效”、“心跳崩溃后二次启动恢复”、“真实开启外键后的群聊/圆桌删除”、“跨轮二次压缩 + 撤回”、“未授权工具被模拟供应商主动调用”。

---

## 四、本轮新发现与未关闭的 P0 阻断级缺陷总表

以下 12 项均经过源码逐行核验（部分已在本机实证复现），属于**必须立刻止血**的最高优先级缺陷：

| 编号 | 缺陷摘要 | 危害与触发条件 | 精确位置与实证 |
| :---: | --- | --- | --- |
| **P0-1** | **`hikari.connection-init-sql` 静默丢弃 5/6 个 SQLite PRAGMA** | `sqlite-jdbc` 的 `Statement.execute` 只执行首个分号前语句。生产连接池实际上在以 **`foreign_keys=OFF`**、**`busy_timeout=3000`**（非 15000）、`synchronous=FULL`、`cache_size=-2000` 运行，高并发更易 `SQLITE_BUSY` 且 3/4 连接完全不校验外键。 | [application.yaml](../../backend/src/main/resources/application.yaml#L14-L18)（本机 `sqlite-jdbc-3.47.1.0` 实测确认） |
| **P0-2** | **心跳/计划崩溃重启后触发 Spring Boot 无限启动崩溃环** | Round 3 让 `AgentRunner` 逐轮写 `task.memory_checkpoint`。心跳/计划的 `task.session_id=NULL`；进程崩溃后重启，`TaskRecovery.@PostConstruct` → `WorkingSetRestorer` → `MemoryWorkStore.add(null, ...)` 撞上 `memory_work.session_id TEXT NOT NULL`，直接炸毁 Spring Boot 启动，手动改库前无法开机。 | [WorkingSetRestorer](../../backend/src/main/java/cc/ginpika/rukksh/agent/runtime/WorkingSetRestorer.java#L47-L79) · [WorkingSetService](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/WorkingSetService.java#L68-L80) · [schema.sql](../../backend/src/main/resources/schema.sql#L874) |
| **P0-3** | **默认部署公网裸奔 + 管理员越权 + 明文密钥暴露** | Compose 默认绑定 `0.0.0.0:18081` 且 SSO 关闭即注入管理员；`application.yaml` 硬编码 `admin-usernames: [ginpika]`；`SsoProps.isAllowedOwner()` 空表 fail-open；非管理员/远程访问者可配置 `docker`/`ssh` 终端（任意挂载宿主机目录到 root 容器、读宿主机 SSH 私钥文件）、打开 Workspace 终端、`GET /api/terminal` 返回明文 SSH 密码与私钥。 | [docker-compose.yml](../../docker-compose.yml#L51) · [application.yaml](../../backend/src/main/resources/application.yaml#L71-L74) · [SsoProps](../../backend/src/main/java/cc/ginpika/rukksh/config/SsoProps.java#L63-L77) · [TerminalController](../../backend/src/main/java/cc/ginpika/rukksh/web/controller/TerminalController.java#L57-L94) · [TerminalService](../../backend/src/main/java/cc/ginpika/rukksh/ai/computer/terminal/TerminalService.java#L581-L588) · [WorkspaceTerminalController](../../backend/src/main/java/cc/ginpika/rukksh/web/controller/WorkspaceTerminalController.java#L24-L27) |
| **P0-4** | **心跳主会话绕过全部终端 ACL 与工具白名单** | `HeartbeatService.heartbeatTool()` 调 `terminal.run(call, SOURCE_HEARTBEAT)` 传 `allowedTargetIds=null`（任何成员心跳均可执行全系统已启用 Docker/SSH/本地终端），且默认直通 `toolbox.run(call, "heartbeat")` 无白名单校验，提示词注入即可删改记忆与知识库。 | [HeartbeatService](../../backend/src/main/java/cc/ginpika/rukksh/agent/heartbeat/HeartbeatService.java#L400-L417) |
| **P0-5** | **全系统缺失工具执行期授权门禁 + 截断 `tool_calls` 仍可被执行** | `CapabilityGuard` 仅存在于 Javadoc；单聊与群聊在分发点不校验工具是否在当前 `tools`/权限范围内；`manage_scene` 允许模型写入被服务端标成 `Trust.INSTRUCTION`（“用户确认的任务约束”）的 system 文本；`ModelLoop` 在 `OutputContinuation` 耗尽或禁用时仍将 `finish_reason=length` 的残缺 `tool_calls` 交给分发器。 | [ModelLoop](../../backend/src/main/java/cc/ginpika/rukksh/ai/runtime/ModelLoop.java#L138-L192) · [OutputContinuation](../../backend/src/main/java/cc/ginpika/rukksh/ai/runtime/OutputContinuation.java#L50-L68) · [ChatTurnRunner](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatTurnRunner.java#L547-L580) · [GroupChatService](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupChatService.java#L548-L570) · [ChatContextService](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatContextService.java#L309-L315) |
| **P0-6** | **`ProjectKnowledgeStore.progress()` 必现 SQL 崩溃** | 代码查询 `personal_todo.status`、`personal_todo.user_id` 与 `'cancelled'`，而 `todo/schema.sql` 真实列名为 `state`、`owner_id` 与 `'dropped'`。凡项目有关联待办，`read_work_project(progress)` 与 `ProjectKnowledgeStore.context()` 必抛 SQL 异常。 | [ProjectKnowledgeStore](../../backend/src/main/java/cc/ginpika/rukksh/project/ProjectKnowledgeStore.java#L116-L129) · [todo/schema.sql](../../backend/src/main/resources/todo/schema.sql#L6-L21) |
| **P0-7** | **`MemoryPurgeService` 可误删文档知识图谱、项目文档与系统锚点** | `MemoryItemStore.findForPurge()` 未排除 `owner='KNOWLEDGE'` 与 `source_kind IN ('project_document','system_anchor','graph_metadata')`，空条件 purge 可一次性撤销 500 条文档 KG 边、项目文档正本与锚点。 | [MemoryItemStore](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/store/MemoryItemStore.java#L641-L673) · [MemoryPurgeService](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryPurgeService.java#L78-L101) |
| **P0-8** | **虚构/角色扮演记忆污染真实项目 L1，且无项目 RP 跨世界串味** | `MemoryPolicy` 允许 `FICTION` 读 `REAL`；`MemoryExtractor.compatibleForReconcile()` 不检查 `identity`，且 `Action.UPDATE` 伪造 `MemoryExec.system()`，使项目内跑团场景可直接覆盖/取代真实项目 L1 事实。无项目 RP 统一落 `AGENT×L2(session_id=NULL)` 与空命名空间 `"fiction:session:"`，不同虚构世界互相污染。 | [MemoryPolicy](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryPolicy.java#L67-L74) · [MemoryExtractor](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryExtractor.java#L289-L300) · [MemoryGraphStore](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/graph/MemoryGraphStore.java#L58-L63) |
| **P0-9** | **`ContextWindowManager` 二次压缩把可撤回记忆烤进摘要 + 丢原目标与图片** | 首次压缩把原始输入 + `<rukksh-memory>` + `<context-compaction>` 合成一条 user 消息；二次压缩将其整体当作 `previousSummary` 交给模型概括，导致已撤回记忆永久固化在摘要里；此外 `asText("")` 会静默丢弃多模态数组内容，且多条 `<context-reminder>` 只保留最后一条。 | [ContextWindowManager](../../backend/src/main/java/cc/ginpika/rukksh/ai/runtime/ContextWindowManager.java#L75-L117) |
| **P0-10** | **Coding 恢复 `UNKNOWN` 操作反骗模型 `NOT_EXECUTED` + SSH 派发后盲目重试** | `CodingService.resume()` 先把 `UNKNOWN` 改为 `INTERRUPTED`，导致 `CodingStore.resultForCall()` 落入 `default` 向模型返回 `{"status":"NOT_EXECUTED"}`，诱导模型重复执行破坏性副作用；`SshExecTarget.run()` 在 `session.exec()` 已派发后遇 `IOException` 直接整条命令重跑一遍。 | [CodingService](../../backend/src/main/java/cc/ginpika/rukksh/coding/CodingService.java#L256-L259) · [CodingStore](../../backend/src/main/java/cc/ginpika/rukksh/coding/store/CodingStore.java#L257-L266) · [SshExecTarget](../../backend/src/main/java/cc/ginpika/rukksh/ai/computer/terminal/exec/SshExecTarget.java#L76-L99) |
| **P0-11** | **群聊并发覆写 / 漏外键删除 / 零轮内窗口准入 / 委派子代理与实名会话崩溃** | `GroupChatService` `stopAndAwait(3s)` 超时直接覆写 `activeRuns`；`assemble` 忽略 `overflow` 且后续工具轮无准备/压缩；删除漏清 `chat_turn`/`roundtable_topic`/`collaboration_issue`（开启真外键即爆错）；群聊调子代理后 `SubagentDeliveryService` 把 `role="peer"` 直接发给 LLM（必现 400）；群聊实名对话查询接口必现 404（`turn:group:...` 不匹配整型 `chat_turn.id`）。 | [GroupChatService](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupChatService.java#L255-L290) · [GroupSessionStore](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupSessionStore.java#L139-L144) · [SubagentDeliveryService](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/SubagentDeliveryService.java#L243-L257) · [ExecStore](../../backend/src/main/java/cc/ginpika/rukksh/agent/runtime/ExecStore.java#L220-L225) |
| **P0-12** | **`WebExceptionAdvice` 吞所有 `IOException` 返回 HTTP 200 + Workspace 符号链接/禁用绕过 + Nginx 缺 WS 反代 + Docker Chrome 不可用** | `WebExceptionAdvice` 把全部 `IOException` 当流断开返回 200 空体；`WorkspaceService` 对 Docker/SSH 跳过 `enabled` 校验与符号链接防护；`frontend/nginx.conf` 漏配 `/ws/workspaces/terminals/`；`ChromeBrowser` 硬编码 `.setChannel("chrome")` 而镜像只装 `chromium`。 | [WebExceptionAdvice](../../backend/src/main/java/cc/ginpika/rukksh/web/advice/WebExceptionAdvice.java#L35-L38) · [WorkspaceService](../../backend/src/main/java/cc/ginpika/rukksh/agent/workspace/WorkspaceService.java#L172-L196) · [nginx.conf](../../frontend/nginx.conf#L15-L24) · [ChromeBrowser](../../backend/src/main/java/cc/ginpika/rukksh/ai/computer/browser/ChromeBrowser.java#L49-L53) |

---

## 五、分域深度架构审计

### 5.1 核心运行时与 LLM 协议层（`ai/runtime`, `ai/llm`, `agent/runtime`）

- **`ModelLoop` 回调膨胀与双重截断续接**：`ModelLoop.Hooks`（19 方法）+ `Steering`（8 方法）+ `RequestPreparation` + `Dispatch` 共 29 个钩子，所有状态通过原地修改 `ObjectNode body` 协作。Coding 未复用 `OutputContinuation`，而是用 `continueAfterResponse` 维护了第二套 `CodingOutput`。此外，`OutputContinuation` 触发续接时 `round++` 会消耗工具步数配额。 [ModelLoop](../../backend/src/main/java/cc/ginpika/rukksh/ai/runtime/ModelLoop.java#L32-L101)
- **`ToolBatchExecutor` 无全局舱壁且取消不传播给兄弟任务**：`MAX_PARALLEL=4` 仅限单批，多个会话/子代理/心跳同时并发时虚拟线程无上限竞争 SQLite 与外部 API；当同批第 1 个 future 抛 `CancellationException` 时，其余 3 个 future 未调用 `cancel(true)`，持续在后台空跑；第 93 行靠反射类名 `"ChatCancelledException".equals(e.getClass().getSimpleName())` 判断取消，属于糟糕的跨包耦合（应统一让 `ChatCancelledException` 继承 `CancellationException`）。 [ToolBatchExecutor](../../backend/src/main/java/cc/ginpika/rukksh/ai/runtime/ToolBatchExecutor.java#L31-L98)
- **`AgentRunner` 隐式耦合与留痕盲区**：第 229 行以 `if (preparation != null) return ...` 作为“ScopedSubagent 不写记忆”的隐式开关，一旦为心跳或实名消息接入统一窗口 `RequestPreparation`，会静默破坏记忆写回与工作集蒸馏；`ToolExecutionRecorder` 仅接入了单聊与群聊，完全未覆盖 `AgentRunner`（子代理/心跳/计划/实名）与 Coding，导致重启时的 `markRunningUncertain()` 对后台任务失效。 [AgentRunner](../../backend/src/main/java/cc/ginpika/rukksh/agent/runtime/AgentRunner.java#L229-L248) · [ToolExecutionRecorder](../../backend/src/main/java/cc/ginpika/rukksh/agent/runtime/ToolExecutionRecorder.java#L47-L65)
- **`ToolOutputSpill` 宿主机路径泄露与双归档冲突**：超长工具输出明文落盘到共享 `/tmp/rukksh-tool-spills` 保留 7 天（不受 `memory_off`/purge 控制），并向模型暴露本机绝对路径；且在单聊中先于 `ChatContextRun.archive` 执行，导致单聊归档拿到的是已截断预览而非完整原文。 [ToolOutputSpill](../../backend/src/main/java/cc/ginpika/rukksh/ai/runtime/ToolOutputSpill.java#L25-L61)
- **Anthropic 协议估算偏差与思考强度缺失**：`OpenAiChatClient.recordUsage()` 用 OpenAI 格式 `requestBody` 而非转换后的 Anthropic `wire` 体校准 `CalibratedTokenEstimator`；同时 `AnthropicMessagesRequest` 完全忽略 `reasoning_effort`（未映射 Anthropic extended thinking），且单聊 `ContextPlan` 根本没有使用 `CalibratedTokenEstimator`！ [OpenAiChatClient](../../backend/src/main/java/cc/ginpika/rukksh/ai/llm/OpenAiChatClient.java#L352-L357) · [AnthropicMessagesRequest](../../backend/src/main/java/cc/ginpika/rukksh/ai/llm/AnthropicMessagesRequest.java#L39-L94)

### 5.2 上下文工程与提示词架构（`agent/context`, `agent/chat`, `ai/core/prompt`）

- **`ContextPlan` 预算淘汰优先级倒挂**：当默认关闭 `slidingWorkingWindow=false` 的长对话触及 `allowance` 时，`ContextPlan.fit()` 第 330 行**最先淘汰 `Layer.EVIDENCE`（本轮刚召回的记忆与 RAG 证据）**，之后才去剥离历史工具调用（335 行）、推进历史 Epoch（345 行）或裁剪陈旧 `Layer.WORK` 闲聊（360 行）。这导致 10 轮前的废话比本轮关键记忆和知识证据优先级更高。 [ContextPlan.fit](../../backend/src/main/java/cc/ginpika/rukksh/agent/context/ContextPlan.java#L330-L370)
- **双套估算器与 OpenAI 线格式硬编码**：`ContextPlan` 自写 `estimateNode()`，与 `CalibratedTokenEstimator` 分裂；`wireSkeleton()` 硬编码 OpenAI `stream_options`，导致预算估算基于 OpenAI JSON 而非实际发送给 Anthropic 的 wire 结构。 [ContextPlan](../../backend/src/main/java/cc/ginpika/rukksh/agent/context/ContextPlan.java#L547-L656)
- **`ChatTurnRunner` 上帝编排类（993 行、19 依赖）与隐式时序耦合**：单类同时管单飞锁、停止句柄、插话、落消息/Turn/Task、虚构判定（与 `ChatContextService` 重复实现）、7 分支工具特判、生图后处理、取消结算、压缩触发与收尾；第 523 行在 `ToolDispatch.run()` 里直接偷读 `msgs.get(msgs.size() - 1)` 依赖 `ModelLoop` 内部顺序；`ChatToolDispatcher.runWorkTool()` 传入的 `userRequested` 谓词完全未使用；`list_heartbeats` 暴露在 CHAT 工具面却漏出 `PLAN_TOOLS` 分发列表。 [ChatTurnRunner](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatTurnRunner.java#L521-L580) · [ChatToolDispatcher](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatToolDispatcher.java#L67-L68)
- **会话生命周期（删除/分支）数据卫生缺陷**：`ChatSessionService.delete()` 不检查会话是否运行中，且漏删 `chat_scene`、`memory_work`、`memory_ingest_job`、`subagent_scratch`、`task` 等关联数据；`ChatSessionService.branch()` **不继承 `memory_off`**（临时隐私会话分叉后立刻开始向长期记忆泄露正文），且不复制 `chat_turn`/`chat_scene`/`loaded_tools_json`。 [ChatSessionService](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatSessionService.java#L169-L297)
- **提示词架构自相矛盾与场景污染**：`ChatGuidanceBlock` 第 47–51 行仍在宣称旧版“基于博客的三维记忆架构（图谱存主观偏好）”，紧接着第 53–56 行又声明“个人记忆与文档 KG 彼此独立”；第 67 行要求模型“不要指出用户打错词，自行联想更正”，在工程/命令场景易引发静默误操作；`AgentPromptService.ideSystem()` 把整套情感陪伴与博客图谱引导词拼进了 Coding IDE 的 system prompt。 [ChatGuidanceBlock](../../backend/src/main/java/cc/ginpika/rukksh/ai/core/prompt/block/ChatGuidanceBlock.java#L41-L68) · [AgentPromptService](../../backend/src/main/java/cc/ginpika/rukksh/agent/member/AgentPromptService.java#L133-L138)
- **`ProjectWorkflowService` 用自然语言正则做工具授权**：`confirmation()` / `explicitRequest()` 用脆弱的中英文正则解析最后一条用户消息判断授权（如“帮我看看有没有创建”误判通过、“行，改成 Beta 吧”误判拒绝），应改为显式确认回执协议。 [ProjectWorkflowService](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ProjectWorkflowService.java#L248-L278)

### 5.3 个人记忆与文档知识图谱（`ai/memory`, `ai/knowledge`, `project`）

- **`updateContentCas` 破坏时态、遗留过期图边、缺墓碑与冲突检查**：`Action.UPDATE` 把 `temporal_json`/`valid_at`/`invalid_at` 清成 `NULL` 且不重新解析；保留旧正文拆出的语义 `graph_relation` 造成图谱事实中毒；不查 `relearnBlocked(fp)` 与重复指纹（撞唯一索引 `uq_memory_item_fp` 直接抛异常回滚整批提炼）；且因原地改写 + 追加 `evidenceRefs`，回退新轮次会把合并前的旧记忆整条撤销。 [MemoryItemStore.updateContentCas](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/store/MemoryItemStore.java#L698-L727) · [MemoryExtractor.persist](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryExtractor.java#L388-L399)
- **`compatibleForReconcile` 违反受保护条目不变量 I10**：未排除 `pinned=true`、`retention IN ('pinned','long')`、`scope='open_issue'`、`layer='L4'`，自动提炼可直接改写或取代用户置顶或已发布结论；`supersede()` 缺少 `expectedVersion` CAS 且未失效 `memory_edge`。 [MemoryExtractor](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryExtractor.java#L289-L300) · [MemoryItemStore.supersede](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/store/MemoryItemStore.java#L730-L745)
- **策略开关 `MemoryProps.enabled=false` 与 `session.memory_off=1` 漏洞百出**：
  - `enabled=false` 时：`MemoryWriter`、`MemoryToolExecutor`、`MemoryItemEmbeddingWriter.repairMissing`、`MemoryMaintenanceService.sleepConsolidation`、`WorkingSetService` 均未短路。
  - `memory_off=1` 时：子代理（`SubagentService` + `AgentRunner`）和实名消息完全无视该标记；单聊/群聊拦截表漏掉 `manage_handoff`、`backfill_memory_vectors` 与全部图谱写工具（`upsert_node`/`upsert_edge` 等）；`RagRecallRecorder` 照常记录临时会话查询与结果（高达 50K 字符/条且无清理策略）。
- **检索热路径阻塞 + 排序失真 + 死功能**：
  - 读路径复用 30s 超时 × 重试的 `EmbeddingClient`/`RerankClient`，故障时单聊 TTFT 阻塞 90–130 秒；向量召回在 Java 层全表解码 BLOB 并带相关子查询；`EntityEnricher` 查询边无 SQL `LIMIT`；`GraphStore.scoped` 单查展开 3 遍 `visibleSql`（57 参数）。
  - `maybeRerank` 仅精排前 20 条并改写为交叉编码器 `[0,1]` 分，尾部 #21–30 保留原始余弦/RRF 高分，随后 `MemorySnapshotBuilder.fill()` 统一按 `score DESC` 重排，导致未精排尾部反超精排冠军！
  - `touchAccess()` 在注入前对全部必带保护条目刷热度并重置衰减时间，制造“越老越常驻”的马太回音室，且让 `archiveStaleEpisodes()`（要求 `access_count=0`）失效；`salience` 列全程死代码。
  - `recall_memory(mode="event")` 在默认 `legacyEventStore=false` 时永远查空表 `memory_event`，即使打开也按 `id ASC LIMIT 200` 永远只扫最老的 200 条。
  - `MemoryTime` 仅解析 ±3 天，`"上周/去年/下月"` 无法归一化也无法命中时间区间查询。
- **知识重置与项目文档耦合**：`KnowledgeResetService.resetKnowledgeBase()` 清 `chunks` 不清 `documents` 留僵尸文档；`GraphStore.clearAll()` 无视 `deleteProjectKnowledge=false` 全清图实体与关系；`ProjectKnowledgeStore.save()` 清空 `project_document.content` 改存 `graph_claim` 并异步生成永远不会被检索的向量；`MemoryHealthService` 与 `MemoryCatalogService` 把文档 KG 与项目文档混进个人记忆拥挤度统计与目录。 [KnowledgeResetService](../../backend/src/main/java/cc/ginpika/rukksh/agent/maintenance/KnowledgeResetService.java#L39-L60) · [ProjectKnowledgeStore](../../backend/src/main/java/cc/ginpika/rukksh/project/ProjectKnowledgeStore.java#L25-L28)

### 5.4 多智能体、子代理、心跳与实名委派（`group`, `subagent`, `heartbeat`, `peer`）

- **群聊架构裂痕**：
  - `GroupContextAssembler` 把人类与所有其他 Agent 均拼成单条 `role="user"` 消息（无转义，可伪造 `[用户]` 发言），且把 `<context-reminder>` 直接拼接在最后一条 `user` 消息正文里，**每轮都改写历史前缀字节，彻底击穿 KV Cache**。
  - `GroupFloorScheduler`：`routeWithLlm` 重复带入最新用户消息；`mention` 模式无人被 @ 时仍强推首成员发言；`handoff` 仅在 `queue.isEmpty()` 时触发，多初始发言人时吞掉前序成员的 `@` 交棒。
  - `ChatSessionService.rewind()` 仅拦截 `"multi-agent"` 未拦截 `"group"`，单聊接口可直接破坏运行中的群聊。
- **子代理 5 套执行路径 × 7 套状态机**：
  - `SubagentService` 的 `delegateTool`（`runId=null`）与 `delegateAsync(background=false, selfManagedBatch)` 永久泄漏 `heartbeat_run(status='running')`；`startScoped` 未走 `executeBounded`（与注释矛盾）；`Semaphore(6)` 非公平、无队列上限且跨心跳/同步/异步共享导致饥饿，取消会话不中断排队线程。
  - `MAX_PER_BATCH` 在并行调用 `delegate_subagent` 时有 TOCTOU 绕过；`rerun()` 仅校验 scoped 任务的 `agentId`，旧任务存在跨 Agent 越权且允许重跑 `done`/`cancelled` 任务；服务端重启丢失纯内存批次映射，且 `SubagentScope` 的 `parent.status NOT IN ('interrupted')` 让崩溃恢复场景下 `rerunScoped()` 永远返回 `-1`。
  - `ScratchpadStore` 仅按 `session_id` 建键，无视回退、删除、场景切换、项目切换与 `memory_off`，持续向后续子代理泄露脏黑板结论。
- **心跳治理失控**：
  - `HeartbeatService.beat`/`runPlan`/`delegate` 在上下文准备前写入 `heartbeat_run(running)`，准备抛错永久留僵尸 `running` 行。
  - `AgentDirectory.delete()` 不删 `heartbeat`/`heartbeat_plan`，已删除的 Agent 继续定时醒来烧 token。
  - 单拍 `16 + 8×16 = 144` 次模型调用无时间/费用/副作用预算；失败计划无退避熔断（每 5s 死循环重试）；`send_message` 无幂等键可重复刷屏，且 `open_thread` 按标题查全库不限 `mode='ai'` 可误注入群聊。
- **实名委派（`agent/peer`）**：
  - 无 `cancelSession()`；单聊投递 `ChatThreads.appendAssistantMessage` 传 `sceneId=null` 导致场景内委派回执泄露到主线；群聊投递无版本/回退检查且与内存 `history` 脱节；`AgentRunner.billingSourceOf("agent_message")` 漏分支导致全部计费归入 `heartbeat`；全局 `synchronized(acceptance)` 锁住 `REQUIRES_NEW` 写事务；无显式跳数/防环信封。

### 5.5 AI IDE Coding 与 Computer-Use（`coding/*`, `ai/computer/*`, `ai/comfyui/*`）

- **Coding 引擎隐患**：
  - 默认 `maxRounds=0` 且 `max-estimated-tokens=0`，模型死循环可连续烧 30 分钟 token；`CodingSubagents` 子任务超预算不通知根运行、后台只读与主运行 `apply_patch` 无互斥存在撕裂读、`resume()` 全局锁且跳过每根 8 子代理上限。
  - **资源泄漏**：`data/coding/runs` 双份全仓拷贝无 GC；重启后未恢复的 `rukksh-coding-*` Docker 容器永不回收；远端 `.rukksh-coding/` 目录永不清理；`accept-journal.json` 回滚后仍残留导致任务永久锁死；`CodingWorkspace` 与 `WorkspaceProjects` 大量方法加 Spring 单例全局 `synchronized` 锁，16MiB 远端上传拆成 ~930 次串行 SSH exec，且依赖 GNU 专用 `stat -c`/`setsid`/`timeout`。
  - `CodingStream` 每 150ms/512 字开事务写 SQLite + `CodingController` 每 500ms 轮询，在 4 连接 Hikari 池上制造严重写放大与锁争用。
- **Computer-Use 与外部副作用**：
  - `DockerExecTarget` 超时不关 `ExecStartResultCallback` 泄漏 8 连接池连接；删除终端目标不清理 `rukksh-term-*` 容器；Docker 终端容器缺 `--cap-drop=ALL`/`--memory`/`--pids-limit`/`--user` 硬化。
  - 双 Playwright 引擎（`ChromeBrowser` vs `WebBrowserService`）重复维护，均无后台空闲回收器（128MB 抓图常驻堆内），且均存在 DNS Rebinding TOCTOU；ComfyUI 超时不调 `/interrupt` 留僵尸 GPU 任务，轮询 `/history` 遇单次瞬断即丢单。
  - `TerminalSocket` / `InteractiveTerminals` 在 Java 21 虚拟线程的 `synchronized` 块内执行 `wait()` 与阻塞 WS 发送，触发 carrier thread pinning。

### 5.6 安全、部署、持久化与前后端协议

- **反向代理与回环信任错乱**：`application.yaml` 未配置 `server.forward-headers-strategy`。2 容器 Compose 下流量来自 `172.x.x.x` 误伤本地 `CodingAccess`/`hostAccess`；而在宿主机反代（Nginx/Caddy → `127.0.0.1:18081`）场景下，`remoteAddr` 恒为 `127.0.0.1`，公网流量会被误判为本机回环并拿到最高权限！
- **部署配置远程篡改**：`SSO_SERVER_URL`、`RUKKSH_WEB_PROXY_SERVER`、`RUKKSH_WEB_ALLOW_FAKE_IP` 标记为 `hostAccess=false`，未开 SSO 时远程请求可将其篡改指向攻击者服务器或 MitM 代理。
- **SQLite 持久化与迁移债**：`economy_observation.image`（3MB）和 `web_snapshot.source_html`（128MB）大 BLOB 直接塞在热交易 SQLite 中拖慢 WAL 与 `VACUUM INTO`；`SchemaIndexes` 静默吞掉唯一索引建表失败；迁移备份无清理与 `0600` 权限收敛；`docker-build.yml` 冒烟测试仍在校验已删除的 `CONTEXT_EPHEMERAL_CHAT`。
- **前后端 SSE 与计费缺口**：
  - 群聊缺少 `reset`/`round` SSE 事件与 `/live` 断点续传，重试或工具轮会前端拼接脏正文，且 `GroupChatService` 与 `GroupChatController` 双发 `error`；前端断开连接不会停止后端群聊继续烧 token。
  - Coding 前端 `timeline.ts` / `state.ts` 混用根运行 `attempt` 与子代理 `executionAttempt` 导致重连与重试渲染错乱；`SystemController` / `AgentController` SSE 轮询线程未注册 `onCompletion`/`onTimeout` 断开回调。
  - `TokenUsageService.savePrice()` 与 `StatsDtos.Price` 漏传 `cacheWritePerMillion`；`EconomyService` 抛原生 `IllegalArgumentException` 返回 500。

---

## 六、坏的设计、过度工程与真正欠缺的能力

### 6.1 应当立刻改正的“坏设计”

1. **Javadoc 驱动的幽灵安全（`CapabilityGuard` 缺失 + 正则鉴权 + 模型自写 system 约束）**：权限只能在服务端单一网关强制执行，绝不能靠提示词自觉或自然语言正则。
2. **用 `ObjectNode` 承载一切运行时隐式状态**：把快照 JSON、slot 标记、压缩摘要、记忆正文、原始用户输入全部混进 `messages` 数组字符串里互相覆盖。
3. **五合一 `graph_claim` 上帝表 + 4 维度过度细分的记忆治理仪式**：单人场景下 L1/L2/L3/L4 + promotion + handoff + share + edge + salience 的复杂度远超实际收益，反过来制造了跨界误删与逻辑漏洞。
4. **把 SQLite 当成流式消息队列（`CodingStream` 150ms 写库 + 500ms 轮询）和大对象存储（128MB HTML BLOB）**：在 4 连接 SQLite 上制造无谓锁争用。
5. **用“注释已统一”掩盖多路径分裂**：如 `SubagentService` 注释声称所有路径均走 `executeBounded`，实际 `startScoped` 复制了一遍；`ChatScenes` 注释宣称“不提供模型工具入口”，下面紧接着实现了 `forkFromTool`。

### 6.2 系统真正欠缺的 6 项核心能力

1. **统一的运行信封、能力授权与多维预算（`ExecutionEnvelope` + `CapabilityGrant` + `RunBudget`）**：覆盖时间、总 Token、费用上限、最大步数、最大子任务数与外部副作用配额，子运行严格继承根运行剩余配额与截止时间。
2. **结构化人机确认协议（Human-in-the-Loop Tool Approval）**：对高风险工具（终端命令、项目创建/绑定、场景角色/约束生效、定时计划自建、批量遗忘）建立统一的“服务端挂起审批单 → 前端显式按钮确认 → 一次性回执放行”，彻底消灭正则猜意图与提示词自提权。
3. **统一产物与引用存储（替代 `/tmp` 裸路径与双归档）**：所有超大工具输出、网页快照、大图片存入受控作用域的本地对象存储（文件落 `data/blobs/` + SQLite 存元数据与权限指针），统一支持分页回读、随会话/记忆撤回清理和 TTL GC。
4. **全链路生命周期回收器（GC Daemon）**：定时清理过期 `data/coding/runs`、孤儿 `rukksh-coding-*`/`rukksh-term-*` 容器、远端 `.rukksh-coding/`、空闲 Chromium 进程、过期 `rag_recall` 与老旧迁移备份。
5. **密钥静态加密与脱敏展示**：对 SQLite 内的 LLM API Key、SSH 密码/私钥、ComfyUI Key 做本地主密钥加密（AES-GCM），所有 GET 接口只返回 `configured: true` + 尾号脱敏。
6. **端到端确定性回归 + 中文 Agent 质量评测基线**：覆盖“真实 Hikari PRAGMA → 真实外键删除 → 崩溃二次启动 → 模拟供应商越权/截断/重试/撤回”的集成测试门禁，以及基于脱敏中文语料的记忆准确率、冲突纠错率、KV 缓存实测命中率与 P95 首包延迟基线。

---

## 七、目标架构蓝图

```mermaid
flowchart TD
    subgraph Ingress["统一接入与信任边界 (Local-Only / Remote+SSO)"]
        HTTP["HTTP / SSE / WS (统一 AccessPolicy + Forwarded 策略)"]
    end

    HTTP --> Surfaces["统一入口层：Single Chat · Group Chat · Heartbeat · Peer · Coding"]
    Surfaces --> Actor["Session / Run Coordinator (单写序列化 + 代号围栏 + 实时内存流)"]
    Actor --> Env["ExecutionEnvelope (主体 · 作用域 · world_id · memoryOff · hopDepth · scopeRevision)"]
    Actor --> Grant["CapabilityGrant (Schema 生成与执行分发同源 Fail-Closed)"]
    Actor --> Budget["RunBudget (步数 · 时间 · Token · 费用 · 副作用 · 子任务配额继承)"]

    subgraph Kernel["唯一 Agent 执行内核"]
        Ctx["ContextPipeline (不可变 Transcript + Ephemeral View + 校准窗口准入)"]
        Loop["ModelLoop (强类型 TurnState + 严格截断止损 + 统一重试)"]
        GW["ToolGateway (CapabilityGrant 校验 + 参数校验 + 幂等/未知结果状态机 + 审批门)"]
    end

    Env --> Ctx
    Grant --> Ctx
    Budget --> Loop
    Ctx --> Wire["Provider Adapter (OpenAI / Anthropic 适配后最终预算准入 + 脱敏 Manifest)"]
    Wire --> LLM["LLM Provider"]
    Loop --> GW
    GW --> Blob["受控 Artifact / Blob Store (替代 /tmp 与 SQLite 大 BLOB)"]
    GW --> Outbox["Durable DeliveryOutbox & Idempotent Memory Outbox"]

    subgraph Storage["物理正本分离 (SQLite: URL 全量 PRAGMA + 外键强约束)"]
        Canonical["会话转录 · 项目文档 · PersonalTodo · Task/Run"]
        Mem["PersonalMemory (Rule / Fact / SoftPref + 不可变版本链 + world_id)"]
        KG["Document KG (独立 kg_entity / kg_relation / chunks)"]
    end

    Outbox --> Canonical
    Outbox --> Mem
    Ctx --> Canonical
    Ctx --> Mem
    Ctx --> KG
```

### 6 大核心收敛契约

1. **`ExecutionEnvelope`**：作为显式不可变参数贯穿全栈（减少 `ThreadLocal` 隐式泄漏），携带 `actorId / agentId / projectId / sessionId / sceneId / worldId / scopeRevision / memoryOff / parentExecId / hopDepth / traceChain`。
2. **`CapabilityGrant` + `ToolGateway`**：Schema 暴露与工具分发读取同一份白名单与资源策略（终端列表、工作区、渠道、写权限、记忆写权限）；未授权工具 100% 服务端拦截并记录安全审计事件。
3. **三层分离的 `ContextPipeline`**：
   - `CanonicalTranscript`（永不写入动态记忆/临时提醒/压缩合并污染块）；
   - `EphemeralView`（每次模型尝试前按最新授权、工作窗口与 `CalibratedTokenEstimator` 实时投影，确认规则放 `TASK`，本轮召回证据优先级高于陈旧闲聊）；
   - `WireAdapter`（适配 OpenAI/Anthropic 真实线格式后再做最终硬准入并落 Manifest）。
4. **不可变版本链记忆 + 物理分表**：`graph_claim` 彻底剥离文档 KG（迁入 `kg_relation`）与项目文档（回归 `project_document.content`）；自动调和一律走带 `expectedVersion` CAS 的 `supersede`，撤回新版本时自动按证据活性恢复旧版；显式 `governance_state` 替代 8 列 `isConfirmedDirective()`；显式 `world_id` 彻底隔离虚构世界。
5. **持久 `DeliveryOutbox` + 副作用三态机**：子代理批次收敛、实名回复投递、心跳通知统一走 SQLite 持久 Outbox（带 `expected_scope_revision` 与 `idempotency_key`）；外部写操作（SSH/Docker/Coding/审批写）严格区分“未派发可重试”与“已派发结果未知 `UNKNOWN`”，人工确认记录在独立 `acknowledged_at` 字段而不篡改 `UNKNOWN` 语义。
6. **真 PRAGMA + 真实 GC + 真流式推送**：SQLite PRAGMA 全量写入 JDBC URL/DataSource 配置并加启动自检断言；Coding/GroupChat/Heartbeat 全部走内存发布-订阅推流 + 断开取消/续传策略；独立定时 GC 回收容器、运行目录、Blob 与备份。

---

## 八、我想直接挑战与讨论的 6 个关键架构决策

在动手进入 Round 5 重构前，这 6 个根本性取舍需要你明确拍板——我给出我的立场，欢迎你反驳：

1. **你到底要维护 1 套 Agent 内核，还是继续在单体里养 3 个割裂的产品？**
   - 目前 Coding IDE 拥有 16 张平行表和完整独立运行时，GroupChat / Heartbeat / Peer / Subagent 又各写了一半框架。**我的立场**：短期内保留 Coding 的沙箱/Diff 领域层，但把 `ModelLoop` 截断止损、`ContextPipeline`、`MemoryLiveContext`、`RunBudget`、`CapabilityGrant` 收敛为一套底座；同时果断**删除退役的旧圆桌与 11 张 `collaboration_*` 僵尸表、退役旧版无作用域 Subagent 与 `ScratchpadStore`、合并两套 Playwright 浏览器引擎**。如果你仍打算让群聊承担多人交付，请把负责人/产物/验收放进 Project 域，别在群聊里再长出第二套项目管理状态机。
2. **单人伙伴真的需要 Memory v7 这套“企业级四层治理 ERP”吗？**
   - 当前 Owner(4) × Domain(4) × Layer(L1–L4) × Scope(11) × Retention(4) × Identity(4) + Promotion + Handoff + Share + Edge + Salience 的组合空间极大，实际 `personalMode=true` 绕过了大半，反而把 Bug 藏在各种边界条件里。**我的立场**：大刀阔斧做减法——物理拆出 `UserRule`（明确规则）、`PersonalMemory`（带 `world_id` 与 `supersede` 版本链的个人/项目/Agent 记忆）和 `DocumentKG`（独立文档知识图谱），砍掉未使用的 `salience`、旧 `memory_event`、以及单人模式下徒增复杂度的 L3/L4 晋升仪式。
3. **“KV-Cache 优先”是不是已经变成了未经实测的宗教，正在伤害回答质量与正确性？**
   - 为保前缀缓存，目前默认关闭滑窗、把历史攒到 48K 才压缩、`ContextPlan` 宁可先扔本轮记忆/RAG 也不裁旧闲聊、`GroupContextAssembler` 甚至写坏了尾部拼接反而每轮击穿缓存，却没有任何实测数据证明缓存省了多少钱、准确率掉了多少。**我的立场**：先补齐 `cache_write_per_million` 与实测缓存命中率监控，修正淘汰序（本轮证据优先于陈旧闲聊），并在真实中文多轮任务上 A/B 对比“48K Append-Only”与“紧凑工作窗口 + 证据索引”。
4. **要不要用“显式工具审批协议”彻底替换正则表达式和提示词自觉？**
   - 目前项目创建靠正则猜 `"好|好的|可以"`，场景约束允许模型自己标成“用户确认”，心跳靠提示词念经防删库。**我的立场**：高风险能力（Shell 执行、定时计划创建、跨会话投递、项目绑定变更、场景角色/约束生效）必须走结构化审批回执，哪怕多一次点击，也远胜于被一次网页提示词注入删掉记忆或跑出任意命令。
5. **本地零配置体验 vs 远程自托管安全：你愿意接受“显式双模式”吗？**
   - 现状既想让本地一键起飞，又把 Docker Compose 暴露在 `0.0.0.0:18081` 且无鉴权、硬编码 `ginpika`、允许远程改代理/配 Docker 容器。**我的立场**：默认 `local` 模式只绑 `127.0.0.1` 且拒绝携带代理头的远程访问；切到 `remote` 模式若未配 SSO、非空 `ownerUsernames` 和密钥加密主密钥，直接拒绝启动（Fail-Fast）。
6. **下一轮是否同意“零新功能窗口期”，专注止血、解耦与做减法？**
   - 四轮重构下来，局部补丁已经开始互相打架（Round 3 检查点炸了心跳重启，Round 4 记忆刷新断了子代理/心跳、降级了迁移规则、撞了 Coding 二次压缩）。**我的立场**：Round 5 坚决不加新功能，花 1–2 个迭代把地基、安全、一致性、垃圾回收和真实集成测试门禁彻底焊死。

---

## 九、Round 5 下一轮优化工作路线图

按风险收益与依赖顺序拆分为 4 个清晰阶段（建议作为 4 个独立可验收 PR 推进）：

### Phase 1 · P0 止血与启动/安全地基修复（优先级最高，建议立即执行）

| 任务项 | 具体改动范围 | 验收标准（DoD） |
| --- | --- | --- |
| **1.1 修复 SQLite PRAGMA 静默失效** | `application.yaml` 改为 JDBC URL 全量 PRAGMA（或 `SQLiteConfig` Bean）；新增启动断言验证连接池每条连接的 `foreign_keys=1`、`busy_timeout=15000`、`journal_mode=wal`；全量回归排查因开启真外键暴露的删除顺序问题（`GroupSessionStore.delete`、`ChatSessionService.delete`、Coding/Document 删除）。 | 真实 Hikari 4 连接池集成测试断言每条连接 PRAGMA 值正确；群聊/旧圆桌/单聊/文档删除在 `foreign_keys=ON` 下零报错、零孤儿。 |
| **1.2 修复启动崩溃环与必现 SQL 崩溃** | `memory_work.session_id` 迁移改为可空（或按 `task:<id>` 归属）+ `WorkingSetRestorer` 逐任务 `try/catch` 兜底；修复 `ProjectKnowledgeStore.progress()` SQL 列名（`state`/`owner_id`/`'dropped'`）并补全单测。 | 构造心跳 `running` + `memory_checkpoint` 崩溃夹具，完整重启 Spring Boot 成功恢复且不抛异常；项目关联 `personal_todo` 时 `progress()` 与 `context()` 正常返回。 |
| **1.3 修复默认安全边界与越权缺口** | Compose 端口默认绑 `127.0.0.1`；移除默认 `ginpika`；`SsoProps.isAllowedOwner()` 改为 fail-closed；统一全站唯一 `AccessPolicy` 拦截 `/api/admin/**`、`/api/terminal/**`、`/api/settings/**`、`/api/workspaces/**`、`/api/memory/**`；`WorkspaceService` 补齐 Docker/SSH `enabled` 校验与符号链接防护；`TerminalService`/`ComfyUiSettings` 脱敏返回密钥；配置 `forward-headers-strategy` 与反向代理信任策略；`frontend/nginx.conf` 补 `/ws/workspaces/terminals/`；修复 `WebExceptionAdvice` 仅静默客户端断连异常。 | 远程未认证访问被 401/403 拒绝；空所有者名单在 SSO 模式下拒绝登录；普通用户无法配置 Docker/SSH 终端或读明文密钥；`IOException` 业务接口不再返回 200；CI 移除已废弃的 `CONTEXT_EPHEMERAL_CHAT` 断言。 |
| **1.4 修复截断工具执行、心跳裸奔与副作用重跑** | `ModelLoop` 在 `OutputContinuation.isTruncated(raw)` 时**绝对禁止**进入 `dispatch`（即便续接耗尽或关闭，强制暂停/返回错误）；`HeartbeatService` 传入成员 `allowedTerminals` 并加 `heartbeat` 工具白名单，且 `insertRun` 与 `finishRun` 严格 `try/finally` 配对；`AgentDirectory.delete()` 级联清理/停止心跳；`CodingStore` 新增 `acknowledged_at` 字段保留 `UNKNOWN` 原态使 `resultForCall()` 仍警示模型；`SshExecTarget` 拆分建连重试与派发后禁止自动重执行；`ChromeBrowser` 默认使用 `chromium`。 | 模拟供应商返回 `finish_reason=length` + 残缺 `tool_calls`，续接上限后假工具零执行；心跳越权调用终端/写工具被 100% 拒绝；Coding `UNKNOWN` 恢复后喂给模型的是 `UNKNOWN` 而非 `NOT_EXECUTED`；SSH 派发后断连不再二次执行命令。 |

### Phase 2 · 统一运行契约与修复上下文/并发架构

| 任务项 | 具体改动范围 | 验收标准（DoD） |
| --- | --- | --- |
| **2.1 落地 `CapabilityGrant` + `ToolGateway`** | 以不可变 `CapabilityGrant` 同时驱动 `ToolRegistry` schema 暴露与统一分发鉴权；接管单聊、群聊、子代理、心跳、实名消息；修复 `list_heartbeats` 漏分发；取消 `manage_scene` 模型自写 `Trust.INSTRUCTION`（需用户确认或降级为 `Trust.DATA`）；用结构化审批替代 `ProjectWorkflowService` 正则。 | 全入口用模拟供应商发起未授权工具调用（未加载延迟工具、跨域工具、禁写记忆工具、跨终端），假工具零执行。 |
| **2.2 重构 `ContextWindowManager` 与 `ContextPlan` 优先级** | 彻底分离 `CanonicalTranscript` 与 `EphemeralView`：动态记忆块永不进 `compactInPlace` 摘要输入和 Coding 检查点；修复二次压缩保留原始目标与多模态图片；修正 `ContextPlan` 淘汰序（陈旧 `WORK` 先于本轮 `EVIDENCE` 退出）并接入 `CalibratedTokenEstimator`；`GroupContextAssembler` 改为独立尾部提醒保前缀缓存并给所有入口接通每轮 `RequestPreparation` 与 `overflow` 处理。 | 二次压缩 + 撤回记忆回归测试证明出站摘要与正文零残留；多模态初始输入经压缩后图片与文本完整保留；群聊/子代理/心跳长工具链自动压缩不爆 400。 |
| **2.3 统一 `ExecutionEnvelope`、`RunBudget` 与 `SessionActor`** | 启用 `task.budget` 实现跨入口时间/Token/费用/副作用/子任务配额继承；单聊/群聊采用每会话串行协调器替代 racy `stopAndAwait(3s)`，群聊压缩加 SQL CAS；`ToolBatchExecutor` 加全局并发舱壁与取消传播给兄弟任务；`ToolExecutionRecorder` 覆盖全部入口；补齐群聊 SSE `reset`/`round` 与 `/live` 续传、修复 Coding 前端 `attempt` 键分离、消除虚拟线程 `synchronized` pinning。 | 群聊并发发送+回退+压缩屏障夹具 100 次零错乱；父运行取消立即中断排队中的子代理与并行工具；断线/重试后群聊与 Coding 前端无脏正文拼接。 |
| **2.4 持久 `DeliveryOutbox` 与统一子代理内核** | 退役旧版无作用域子代理路径与 `ScratchpadStore`，收口到单一 `ScopedSubagent` 内核；将批次汇总、实名消息投递、心跳通知迁移至 SQLite `delivery_outbox`（带 `scope_revision`、幂等键与 `sceneId`）；修复 `AgentMessage` 群聊会话 404 与计费归类；心跳计划加失败指数退避与熔断。 | 进程重启后在途子代理批次状态一致、无丢单；迟到投递在回退/改绑后零误写；群聊委派子代理与实名对话端到端通过。 |

### Phase 3 · 记忆体系解耦、修正 Round 4 缺口与检索提速

| 任务项 | 具体改动范围 | 验收标准（DoD） |
| --- | --- | --- |
| **3.1 物理拆解 `graph_claim` 上帝表与显式治理态** | 新增 v9 迁移：文档 KG 边迁入独立表或与个人记忆硬隔离，`project_document` 回收自有 `content` 正本；`MemoryPurgeService`/`Health`/`Catalog` 严禁触碰 KG/项目文档/锚点；加 `governance_state`/`confirmed_at` 替代 8 列 `isConfirmedDirective()` 并迁移恢复历史人工指令；`MemoryItemStore` 守门改为 fail-closed。 | 空条件 purge 对文档 KG、项目文档、系统锚点零误删；历史人工指令升级后仍处于确认指令层。 |
| **3.2 修复 `world_id` 隔离、策略开关与版本链** | 新增显式 `world_id` 替换 `role_prompt != null => FICTION` 启发式，在 `MemoryPolicy` 与 `compatibleForReconcile` 对称强制隔离；`MemoryProps.enabled` 与 `ExecutionEnvelope.memoryOff` 单点全覆盖（含 `MemoryWriter`、`MemoryToolExecutor`、子代理、KG 写工具、`RagRecallRecorder`、分支继承）；自动调和优先 `supersede(oldId, newId, expectedVersion)` 支持撤回自动恢复旧版；`MemoryLiveContext` 支持所有面且沿 `superseded_by` 追踪新版本；软偏好取消 `isProtected()` 并接入冲突消解。 | 项目内跑团绝不污染真实 L1；两个无项目 RP 世界零串味；`memory_off=1` 会话在单聊/群聊/子代理/分支全链路零写入、零召回留痕；撤回新版本后旧版本按独立证据准确恢复。 |
| **3.3 检索延迟护栏与排序修复** | 读路径 `EmbeddingClient`/`RerankClient` 使用独立快超时（如 2s、0 重试），超时平滑降级 FTS；建立进程内轻量浮点向量索引替换全表 SQLite BLOB 扫描；修复 `maybeRerank` 分数尺度倒挂与 `touchAccess` 回音室；修复 `recall_memory(mode="event")` 读 `graph_episode` 倒序；补齐 `MemoryTime` 相对周/月/年解析；修正 `KnowledgeResetService` 同步清理 `documents` 与 `session_continuation`。 | Embedding/Rerank 故障时单聊首包延迟增量 < 2.5s；精排前 20 名绝不被未精排尾部反超；事件回读可查最新 `graph_episode`。 |

### Phase 4 · 收口删减、资源 GC 与量化评测门禁

| 任务项 | 具体改动范围 | 验收标准（DoD） |
| --- | --- | --- |
| **4.1 清理僵尸表与重复组件** | 评估并归档/移除退役 `roundtable_*` 与 11 张 `collaboration_*` 表、旧 `memory_event`、死列 `salience`、旧 R2/R3 残留表；合并 `ChromeBrowser` 与 `WebBrowserService` 为单一 Playwright 引擎并加空闲回收与防 DNS Rebinding 代理/IP 固定；清理 `ChatGuidanceBlock` 自相矛盾文案并分离 IDE system prompt。 | 表结构与文档一致，零死写路径；两套浏览器合并后内存峰值与进程数减半。 |
| **4.2 全链路 GC、密钥加密与计费补齐** | 新增定时 GC 清理 `data/coding/runs`、孤儿 `rukksh-coding-*`/`rukksh-term-*` 容器、远端 `.rukksh-coding/`、过期 `rag_recall` 与迁移备份（`0600`）；大 BLOB 迁出热库至 `data/blobs/`；静态密钥 AES-GCM 加密；打通 `cacheWritePerMillion` 全栈配置与 `EconomyService` 异常映射；修复 `CodingWorkspace` 恢复 `accept-journal` 接口。 | 重启 24h 后无孤儿容器或失控磁盘增长；`TokenUsage` 可正确配置并统计 1h/5m 缓存写入费用。 |
| **4.3 真实集成门禁与中文评测集** | CI 接入 Maven 确定性验收套件（真实 Hikari 池、真实重启恢复、模拟供应商越权/截断/撤回/二次压缩）；建立脱敏中文 Agent 评测集，量化记录记忆召回率/误写率、KV 缓存实测命中率、P95 延迟与单轮成本。 | CI 构建不再 `skipTests` 绕过核心确定性门禁；后续任何上下文/记忆改动均有量化前后对比数据支撑。 |

---

## 十、本轮实证验证记录

1. **JDK 21 定向架构与 Round 4 回归验证**：使用 Homebrew OpenJDK 21（`/opt/homebrew/opt/openjdk@21`）离线运行 `LayeringTest`、`ArchitectureEvalTest`、`RoundTwoArchitectureTest`、`RoundThreeArchitectureTest`、`ChatCompactionServiceTest`、`MemoryArchitectureRegressionTest`、`MemoryLiveContextRefreshTest`、`CodingMemoryTest`，共 **70 项全部通过**（`0 failures, 0 errors`，耗时 8.1s）。
2. **`sqlite-jdbc-3.47.1.0` 多语句 PRAGMA 实测**：使用项目 Maven 本地仓库中的真实 `sqlite-jdbc-3.47.1.0.jar` 直接执行 `application.yaml:18` 原串 `PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL; PRAGMA busy_timeout=15000; PRAGMA foreign_keys=ON; PRAGMA temp_store=MEMORY; PRAGMA cache_size=-32000;`，回读结果确认为：`synchronous=2`、`busy_timeout=3000`、`foreign_keys=0`、`temp_store=0`、`cache_size=-2000`——**100% 证实 5 项关键 PRAGMA 在生产中静默失效**。
3. **跨模块源码逐行交叉复核**：对 `ModelLoop`、`OutputContinuation`、`ToolBatchExecutor`、`ContextWindowManager`、`AgentRuntime`、`AgentRunner`、`WorkingSetRestorer`、`ChatTurnRunner`、`ChatContextService`、`ChatContextRun`、`ContextPlan`、`ChatCompactionService`、`ChatScenes`、`ChatSteering`、`ChatToolDispatcher`、`ChatSessionService`、`GroupChatService`、`SubagentService`、`HeartbeatService`、`AgentMessageService`、`WorkspaceService`、`CodingService`、`CodingStore`、`MemoryExtractor`、`MemoryItemStore`、`MemoryLiveContext`、`MemoryPolicy`、`ProjectKnowledgeStore`、`SsoInterceptor`、`WebExceptionAdvice`、`frontend/nginx.conf`、`todo/schema.sql`、`schema.sql` 等核心文件进行了直接源码查证。
