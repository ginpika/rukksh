# Rukksh Agent 架构复审

2026-12-04 · 基线为 `main` 的 `4a1fae8` 及评审时的工作区，含未提交的 Round 3 实现。

## 结论

Rukksh 可以继续采用单人、本地优先的 Spring Boot 模块化单体和 SQLite。三轮重构已经让模型协议、工具循环、单聊上下文和记忆检索更易维护。但系统还无法在所有入口可靠回答三个问题。**这次模型看见的数据是否仍然有效？这次执行有哪些权力？重复或晚到的结果能否再改变状态？**

我会优先修本地管理员的网络边界、工具执行授权和撤回后的出站一致性。记忆方面，最值得做的是把用户确认的规则从模型推断中分离，并保留每条结论的版本与证据。上下文方面，最值得做的是拆开稳定缓存前缀和每次发送前必须重新验证的材料。群聊、心跳、实名委派和 Coding 可以继续有各自的交互方式，但应使用相同的权限、证据和请求准入契约。

仓库中可核对的本轮依据是架构概览和三组回归测试。Gemini Neon 三轮原始报告未在工作区或 Git 历史中找到。历史中的 P1–P4、R1–R7 设计另行用于比对原始产品问题，报告中的优先级按本次评审定义。 [Round 3 架构](../../backend/ARCHITECTURE.md) · [第一组架构测试](../../backend/src/test/java/cc/ginpika/rukksh/ArchitectureEvalTest.java#L59) · [Round 2 测试](../../backend/src/test/java/cc/ginpika/rukksh/RoundTwoArchitectureTest.java#L69) · [Round 3 测试](../../backend/src/test/java/cc/ginpika/rukksh/RoundThreeArchitectureTest.java#L89)

## 当前架构与前三轮的变化

| 路径 | 当前结构和应保留的设计 | 架构缺口 |
| --- | --- | --- |
| 单聊与角色扮演 | `ChatTurnRunner` 调用 `ChatContextService` 与 `ContextPlan`，提供转录、来源分页回读、上下文压缩、模型轮内插话和场景分叉。 | 已能按场景选取历史。派生内容的撤回、临时角色的授权和压缩后的来源仍断开。 |
| 群聊 | `GroupChatService` 逐成员调度，`GroupContextAssembler` 独立装配，复用 `AgentRuntime`。独立路由字段和回退时撤回记忆是正确方向。 | 会话写入和后台压缩的并发边界薄弱，后续工具轮缺统一的窗口检查。 |
| 子代理与实名成员 | 子代理有受限委派、报告与可回读引用。实名消息保留收件人的身份及记忆范围。 | 有界执行与可靠投递是两个契约，当前的报告发布和消息交付跨越了几套状态机。 |
| 心跳、计划 | 定时执行通过 `AgentRunner` 使用独立轮数，后台主动性与前台解耦。 | 模型轮数只是单次预算。需要覆盖队列、时间、总花费、外部副作用和重新投递。 |
| Coding | 主执行和只读专家复用 `ModelLoop`，工作副本、审核差异、未知操作和接收时校验是可借鉴的模式。 | 独立装配和记忆刷新产生另一套撤回行为。执行、代码审核与写回权限应有明确边界。 |
| 个人记忆与文档知识 | `graph_claim` 带归属和版本字段。FTS、向量、图、快照与重试作业形成了可复用基础。文档实体已减少 JSON 镜像，个人可见查询能排除知识声明。 | 两者仍在一个 SQLite 正本中通过 `graph_claim` 与图关系耦合，独立保留期与重置边界有待明确。检索命中后仍需验证结论是否受证据支持。 |

共享 `ModelLoop`、供应商适配器、取消信号、只读工具并发、ArchUnit 分层和出站观测都值得保留。Round 3 的“统一”主要在**协议与部分运行机制**，入口在何时裁剪、何时检查授权、何时提交状态还有明显差异。 [架构拓扑与分层](../../backend/ARCHITECTURE.md#核心架构分层与调用拓扑) · [AgentRuntime](../../backend/src/main/java/cc/ginpika/rukksh/agent/runtime/AgentRuntime.java#L238-L304) · [图谱表](../../backend/src/main/resources/schema.sql#L1393-L1433) · [知识实体写入](../../backend/src/main/java/cc/ginpika/rukksh/ai/knowledge/store/GraphStore.java#L118-L141)

从回归套件看，第一组把缓存、延迟工具、中文召回及遗忘变成可测试行为。第二轮扩展到了语义取代、历史快照兼容、场景分叉与窗口压缩。第三轮增加了群聊、文档实体去镜像、截断续接、检查点和故障恢复验证。这些测试分别验证了局部机制，本轮发现集中在机制的交界，例如规则分层后再撤回、历史回退与并行压缩，以及截断续接到上限后是否执行工具。 [第一组测试范围](../../backend/src/test/java/cc/ginpika/rukksh/ArchitectureEvalTest.java#L59-L62) · [Round 2 测试范围](../../backend/src/test/java/cc/ginpika/rukksh/RoundTwoArchitectureTest.java#L69-L73) · [Round 3 测试范围](../../backend/src/test/java/cc/ginpika/rukksh/RoundThreeArchitectureTest.java#L89-L97)

## 优先级

| 优先级 | 主要缺陷 | 影响 |
| --- | --- | --- |
| P0，限默认 Compose 可被第三方访问的部署 | 未配置 SSO 时注入本地管理员身份，Compose 的端口发布覆盖所有接口。 | 外部请求可能以本地所有者身份访问 Agent 与管理面。 |
| P1 | 单聊与群聊未在执行点强制校验本次请求实际允许的工具。流式响应耗尽截断续接次数后仍有工具分发路径。 | 能力限制在关键异常路径缺少服务端保障。 |
| P1 | 撤回、纠正、改绑可留下旧的指令、摘要和派生内容。 | 已纠正的资料再次被发送，影响回复、项目状态与后续记忆。 |
| P1 | 自动提炼可把模型判断提升为全局规则或项目结论，语义相似会盖过真实冲突。 | 单次误判可持续影响多会话，用户也难以恢复上一条有效结论。 |
| P1 | 群聊结算、压缩与回退缺少统一的执行代号。工具记录缺少处理副作用不确定性的协议。 | 旧结果可晚到，部分外部操作无法安全重试。 |
| P2 | 窗口与成本预算、跨场景交付、审计留存、迁移和质量评估存在缺口。 | 长会话质量、运行成本和排查能力受入口差异影响。 |

## 一、记忆架构

### M1 · 全局规则需要来自用户，模型提炼只能提出候选 · P1

默认个人模式能直接发布高置信度提炼。`MemoryIngest` 拼接用户与助手正文，批次层的“显式”标记可影响该批次的多个事实。`MemoryExtractor` 根据模型结果决定是否快速写入，个人模式下可直接形成项目 L1。在这条链上，没有逐条验证某个声明确实来自用户的原话及其持久化意图。画像保存为 `REAL`、active，生成的 `directive` 又会被装配为持续生效的任务状态。一次性的格式要求、助手复述和长期规则在这里容易混淆。 [MemoryIngest](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryIngest.java#L46-L93) · [提炼与发布](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryExtractor.java#L405-L437) · [画像写入](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/UserProfileService.java#L133-L149) · [规则装配](../../backend/src/main/java/cc/ginpika/rukksh/agent/context/MemoryProvider.java#L92-L114)

**设计。** 持久指令和长期推断各有写入契约。直接用户来源、明确的长期意图和适用范围齐备时，用户仍可在一句话内完成修改。每条事实或规则保留来源类型、正文位置和版本。自动发现的低风险偏好可进入可撤回的软偏好池，附有效期和解释。它的权威低于本轮用户输入。跨项目规则、可触发操作的规则、项目正式决定需要领域回执或用户明确确认。

**验收。** 重放“这次用表格”“以后用列表”“助手以为我想用长文”“角色在故事里宣称我住在月球”。逐项检查写入、下一轮及另一个 Agent 的出站请求和当前输入冲突时的优先顺序。

### M2 · 相似度只能提出候选，记忆变更需要版本和时态 · P1

高余弦相似度可以直接导向 `NOOP`，近义的否定句和仅变更数字的事实也会进入这条分支。原位更新会清空部分时态信息，某些语义关系继续存活。取代没有使用计划时读取的目标版本做条件更新。撤回新条目的来源时，旧条目也可能因为早已被标成 superseded 而无法恢复。此时“图上连得更多”会放大错误，无法纠正它。 [相似度决策](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryExtractor.java#L273-L305) · [更新和取代](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/store/MemoryItemStore.java#L683-L723) · [来源撤回](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/store/MemoryRetractionStore.java#L71-L117)

**设计。** 让 `Claim` 有稳定 ID，让 `ClaimVersion` 保留主体、属性、作用域、实际有效期、系统记录时间、作者和证据。相似度给出待比对的声明，提交时以期望版本校验。现行版本和图边由仍受证据支持的版本投影生成。撤回可以重算有效视图，同时保留受控审计记录。

**验收。** 测试数字变化、否定、时态变化、不同范围和同一声明的并发更正。删除新版本唯一来源后，验证旧版只有在独立证据仍有效时才恢复。图、全文、向量与当前读取应得出相同版本。

### M3 · 记忆撤回后，下一次请求仍可能带旧值 · P1

单聊把规则渲染成独立的 `memory_directives` 块。轮内刷新搜寻的是动态记忆标签，撤回时只替换首个匹配块。纯规则请求甚至没有这个标签。普通偏好的改写可以只追加增量，同时保留原版。旧增量也可能继续留在后续消息里。Coding 同样依赖文本标记，部分撤回有自己的残留路径。模型重试还可能使用已经组装过的请求。 [单聊轮内刷新](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryLiveContext.java#L91-L131) · [实际替换逻辑](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryLiveContext.java#L184-L239) · [Coding 记忆](../../backend/src/main/java/cc/ginpika/rukksh/coding/integration/CodingMemory.java#L46-L110) · [重试循环](../../backend/src/main/java/cc/ginpika/rukksh/ai/runtime/ModelLoop.java#L239-L283)

**设计。** 原始材料始终持有稳定引用与版本。每次发送前，从本轮允许的片段重建动态部分。能影响执行授权或结论的证据变化时，在副作用安全点重建本轮，或者取消后续发送、工具和结算。已到达供应商的请求无法召回，产品应准确说明后续行为。前缀缓存使用稳定配置和经验证的不可变内容。

**验收。** 用可捕获请求的模拟提供商，在两次工具轮之间以及退避重试期间分别执行“仅规则撤回”“旧偏好原位改写”“先改后撤”“相同条数替换”的测试。检查实际序列化出站正文和运行结算。

### M4 · 采集模式、撤回与清除需要明确的用户契约 · P1

全局记忆配置声明禁止记忆，但 `MemoryWriter` 写入图情节的路径不检查该配置。会话的 `memory_off` 由入口各自使用，部分入口仍可读历史记忆，写工具也靠入口列举拦截。管理侧 purge 能清快照、FTS 和向量，声明正文、来源情节、修订记录或独立的请求跟踪仍有各自留存。用户需要知道“停止学习”“临时不读历史记忆”“撤销授权”和“清除已保存的内容”分别控制什么。 [全局配置](../../backend/src/main/java/cc/ginpika/rukksh/config/MemoryProps.java#L14-L44) · [图情节写入](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryWriter.java#L70-L96) · [记忆工具](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryToolExecutor.java#L80-L152) · [Purge 实现](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryPurgeService.java#L78-L94) · [检索留痕](../../backend/src/main/java/cc/ginpika/rukksh/ai/knowledge/recall/RagRecallRecorder.java#L111-L116)

**设计。** 所有入口共享读、采集、继承和调试留痕的策略。将撤销后续访问、回退业务影响、清除保存正文设计成不同动作，界面显示会处理的转录、索引、产物、快照、请求跟踪和备份。以引用关系定位副本。备份设定留存期，恢复流程重放已确认的删除记录。文档知识与个人记忆先实现独立的数据约束和删除测试，仍可放在同一个 SQLite 文件内。

### M5 · 检索与后台整理缺少质量和持久化契约 · P2

- **写入可靠性。** 记忆作业已有 lease、退避与撤回机制，但主回复提交和记忆入队分开，提炼结果写入与作业完成也分开。进程崩溃可漏采，或重新提炼同一来源并产生不同结果。用 SQLite 事务同时写入领域事件与 outbox，以来源版本幂等消费，投影与处理回执同事务提交。 [回复结算](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatTurnRunner.java#L665-L679) · [提炼作业](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryIngest.java#L70-L95) · [作业租约](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/store/MemoryIngestStore.java#L59-L77)
- **检索质量。** 中文 FTS、向量、重排和图扩展值得保留。自动召回同步依赖嵌入和重排，并有线性向量扫描。注入前记录的访问热度也会把后来没选中的候选计作已访问。给自动召回总时限，超时保留 FTS 等可用结果，将候选、实际出站、回答使用及用户反馈分别度量。先用证据检索评测决定是否需要 ANN 或更深图遍历。 [记忆召回](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/recall/MemoryItemRecall.java#L93-L115) · [向量扫描](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/store/MemoryItemEmbeddingStore.java#L94-L115) · [访问热度](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemorySnapshotBuilder.java#L79-L98)
- **正本边界。** 项目文档、Todo、工作区与运行检查点分别保存实际业务状态。模型生成的文字记忆是索引和解释。需要一致的来源权限与版本契约，使项目文档更新、记忆编辑和知识索引重建可以分别执行。当前文档实体去镜像是实质进展，图关系仍依赖 `graph_claim`，重置知识库的入口还同时清理记忆。 [图谱外键](../../backend/src/main/resources/schema.sql#L1393-L1433) · [重置实现](../../backend/src/main/java/cc/ginpika/rukksh/agent/maintenance/KnowledgeResetService.java#L38-L59)
- **找回原始事件。** `recall_memory` 仍提供事件模式，默认配置已关闭旧 `memory_event` 写入，新情节进入 `graph_episode`，事件回读却仍查旧表。应通过授权的情节查询支持新旧来源，从结果回到原消息和实际执行，并区分日期、作者与作品世界。无项目的虚构记忆仍可能按 Agent 在多个虚构会话间通用。应增加显式世界 ID，使角色身份和数据归属各自生效。 [事件工具分发](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryToolExecutor.java#L239-L250) · [事件读取](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/recall/MemoryRecall.java#L83-L95) · [写入配置](../../backend/src/main/java/cc/ginpika/rukksh/config/MemoryProps.java#L44-L47) · [默认归属](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryExtractor.java#L520-L539) · [可见性策略](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryPolicy.java#L67-L103)

## 二、上下文架构

### C1 · 当前场景与压缩摘要缺少共同的版本边界 · P1

退出任务段时推进普通段消息边界，但旧普通段摘要仍存在。重建计划时，摘要加载不核对传入的可见集合，旧摘要可以进入新段。压缩从取材到模型返回存在跨线程时间差，写回只比较压缩水位。回退或改绑将水位清空也无法阻止旧压缩结果重新写入。改绑清活动指针后，场景表中的活动状态还能被部分视图和结算逻辑使用。 [任务段结束](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatScenes.java#L99-L116) · [场景读与校验](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatScenes.java#L390-L438) · [摘要装配](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatCompactionService.java#L108-L119) · [压缩结算](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatCompactionService.java#L198-L215) · [重绑状态](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/store/HubSessionStore.java#L55-L80)

**设计。** 给每个普通工作段与任务场景一个稳定 ID。任务归属、授权版本、来源水位、摘要版本随压缩任务保存。提交时以 SQL 条件更新核对版本和当前授权。读取摘要时也核对依赖。摘要存目标、已确认约束、决定、未决项和引用，允许从原始材料重算。明确活动段的唯一正本。

**验收。** 在小于 50% 上下文窗口时执行“跑团 → 普通代码问答 → 恢复跑团”，检查角色、明文、摘要三个层次。用屏障让压缩先读取，再执行回退、改绑 A→B→A 或结束场景，最后才允许压缩返回。验证旧摘要未发布。

### C2 · 派生材料需要可失效的来源，模型文字需要保留作者 · P1

Round 3 选择独立分支并移除 R3 级联隐藏。`ChatContextRun` 仍能临时收集部分引用，最终持久化是空实现。独立分支是可以成立的产品语义：用户明确复制的转录可以形成独立记录。自动生成的摘要、支线桥接、子报告和记忆需要另有证据依赖，否则原始输入退出授权后，其复述仍能被召回。场景还有一条独立的权威问题：历史背景、模型可填写的角色与临时约束被合并为 system 指令，渲染文案称约束已由用户确认。群聊也会以供应商 `user` 角色承载其他 Agent 的发言，并合并相邻输入。 [移除依赖持久化](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatContextRun.java#L104-L121) · [发送前只检查部分引用](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatContextRun.java#L168-L193) · [场景出站内容](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatContextService.java#L292-L316) · [群聊角色装配](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupContextAssembler.java#L135-L166)

**设计。** 把作者、确认方式、范围、版本与可信级别作为服务器元数据。用户确认的临时角色和规则才获得该场景的指令权。模型生成的背景、报告、文档和输出以数据身份参与选择，保留作者。为机器派生物建立来源依赖，发送前与结果结算时校验。UI 保留可见转录并标出已失效来源，模型侧以当前授权重新装配。是否让独立分支保留用户明确复制的材料，应由用户预期和产品操作定义。

### C3 · 所有入口应对最终请求做窗口与协议准入 · P1

单聊有独立估算与工作集选择，工作窗口默认关闭，历史通常到高水位才收敛。群聊首轮获得 fit 结果却没有处理 `overflow`，后续工具轮没有 preparation。心跳和计划也未统一接入。Coding 每轮的窗口检查提供了对照。估算还需要与供应商适配后的消息、工具 schema、媒体、缓存和输出及推理预留对应。同一用户任务在不同入口或模型上，由不同机制决定能否发送。 [默认工作窗口](../../backend/src/main/resources/application.yaml#L94-L106) · [单聊预算](../../backend/src/main/java/cc/ginpika/rukksh/agent/context/ContextPlan.java#L294-L325) · [群聊装配](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupContextAssembler.java#L176-L184) · [群聊运行](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupChatService.java#L419-L423) · [Coding](../../backend/src/main/java/cc/ginpika/rukksh/coding/CodingService.java#L336-L341)

**设计。** 任务策略先给工作历史一个可见上限，按目标、有效约束和相关证据收敛。硬准入对每次实际发送生效。先解析最终目标及其真实能力，再做带版本的授权选取和供应商渲染。对不可裁剪内容超过预算的请求返回结构化原因，对可裁剪部分使用一致的降级顺序。缓存收益用供应商真实用量和延迟度量。可保留稳定前缀、复用原生工具交换，并让动态片段独立更新。

**验收。** 单聊、群聊、心跳、实名委派、子代理和 Coding 跑同一组合夹具，覆盖小窗口、长工具定义、多图、OpenAI 兼容与 Anthropic、轮内插话及重试。检查实际请求中有完整工具配对、输出预留正确、超限时零提交。使用相同任务评估不同工作窗口下的正确率、延迟与缓存成本。

### C4 · 归档与观测缺少可回读的统一描述 · P2

目前通用循环先把大工具输出转成临时文件和预览。单聊后续归档拿到的已是裁剪后的内容，模型收到的宿主路径也缺少统一的作用域回读和回收。另一方面，召回日志在预算选取前产生，记忆块没有逐条引用，出站 Manifest 是单聊进程内环形记录，原始请求跟踪又各自保留正文。用户能看到“准备过什么”与“部分出站元数据”，仍难以追到某个过期结论为何进入该请求。 [溢出落盘](../../backend/src/main/java/cc/ginpika/rukksh/ai/runtime/ToolOutputSpill.java#L25-L97) · [主线归档](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatContextRun.java#L161-L165) · [出站记录](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatContextManifests.java#L34-L62) · [调试接口](../../backend/src/main/java/cc/ginpika/rukksh/web/controller/ChatController.java#L407-L428)

**设计。** 第一次裁剪前保存受控产物，返回不包含本机路径的引用，提供按当前权限分页的回读和按来源的清理。出站记录默认保存脱敏元数据，包含来源 ID/版本、候选与选中原因、各阶段预算、适配后摘要哈希、实际输入用量和尝试 ID。详细正文调试可单次启用并设留存期。历史回放、调试与删除分别以可追踪权限操作。

## 三、运行时、协作与部署

### R1 · 所有者边界与工具授权要由服务端执行 · P0／P1

**默认部署，条件性 P0。** 两份 Compose 默认发布到所有宿主接口，而无 SSO 时进入本地管理员路径。影响取决于宿主网络和反向代理是否可达。即使启用了 SSO，空所有者名单也允许已认证用户通过。单人模式可以维持简洁：本机发布默认回环，远程模式显式开启并配置拥有者，远程反代请求也须走同一 gate。 [标准 Compose](../../docker-compose.yml#L44-L51) · [单容器 Compose](../../docker-compose.fullstack.yml#L18-L25) · [本地身份](../../backend/src/main/java/cc/ginpika/rukksh/web/sso/SsoInterceptor.java#L49-L55) · [所有者判定](../../backend/src/main/java/cc/ginpika/rukksh/config/SsoProps.java#L63-L77)

**工具执行，P1。** 单聊、群聊按入口过滤提交给模型的工具定义，但分发时没有一处强制校验当前实际暴露的工具及授予的资源权限。工作工具传入的 `userRequested` 谓词在分发器未使用。普通运行时的另一条失败路径是输出截断达续接上限后仍可能走工具分发。Coding 独立实现选择暂停。以运行级能力授权同时生成工具 schema 和校验分发，由业务服务检查资源授权和变更时的版本。只有明确完成且合法的工具请求进入执行。用模拟提供商和无副作用假工具验证能力收敛、授权撤销、截断上限和所有入口的一致拒绝。 [单聊分发](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatTurnRunner.java#L547-L579) · [群聊分发](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupChatService.java#L523-L582) · [工作工具分发](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatToolDispatcher.java#L173-L197) · [续接](../../backend/src/main/java/cc/ginpika/rukksh/ai/runtime/OutputContinuation.java#L50-L73) · [工具批](../../backend/src/main/java/cc/ginpika/rukksh/ai/runtime/ModelLoop.java#L134-L190)

### R2 · 群聊的发言、回退和迟到结果共用一个提交边界 · P1

群聊的“停止并等待旧流”与登记新流是两个操作，且等待超时后可继续。旧执行、压缩或实名成员回执可在新轮或回退之后尝试写入。普通群聊重试只清服务端缓冲，前端可能在最终消息落库前仍展示旧尝试的残片。建议会话采用单写调度，SQLite 条件提交校验会话代号、运行状态与来源轮是否仍有效。SSE 给每次尝试独立 ID，支持重置、重连和去重。 [发送争用](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupChatService.java#L254-L290) · [群聊结算](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupChatService.java#L425-L453) · [压缩写入](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupSessionStore.java#L198-L226) · [实名回执](../../backend/src/main/java/cc/ginpika/rukksh/agent/peer/AgentMessageDelivery.java#L42-L72) · [群聊流消费](../../frontend/src/pages/GroupChat.tsx#L253-L291)

遗留圆桌会话通过兼容模式进入群聊，删除逻辑只删消息及会话。旧话题外键仍存在。用当前 schema 的合成旧圆桌夹具执行相同删除 SQL，SQLite 返回外键约束错误。发布前应明确保留旧圆桌为只读归档，或迁移保留任务、文档和历史归属。验收从旧版数据库升级，验证显示、回读、删除及重启。若群聊还承诺多人交付，把负责人、产物、验收和结算留在项目域。 [兼容列表](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupSessionStore.java#L81-L95) · [删除](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupSessionStore.java#L139-L143) · [旧话题外键](../../backend/src/main/resources/schema.sql#L600-L611)

### R3 · 外部写操作需要区分逻辑操作、执行尝试与结果未知 · P1

通用工具执行器的幂等键目前用于留痕，执行前仍会直接新增记录并调用。重启能标记在途记录 `uncertain`，但未将其接入后续重试决策。SSH 路径在派发后发生通道 I/O 错误时也可能重新执行命令。给逻辑操作稳定键，区分每次尝试与已确认回执。仅在已知尚未派发或下游支持幂等时透明重试。未知结果走对账或手动恢复。Coding 的产物校验和未知操作提示可复用为产品模式。 [通用记录](../../backend/src/main/java/cc/ginpika/rukksh/agent/runtime/ToolExecutionRecorder.java#L47-L84) · [重启恢复](../../backend/src/main/java/cc/ginpika/rukksh/agent/runtime/TaskRecovery.java#L42-L58) · [SSH 重连](../../backend/src/main/java/cc/ginpika/rukksh/ai/computer/terminal/exec/SshExecTarget.java#L76-L98) · [Coding 接收与恢复](../../backend/src/main/java/cc/ginpika/rukksh/coding/CodingService.java#L248-L298)

### R4 · 后台自治的上限应继承自根运行 · P2

目前工具批的并发上限是单批的，子代理限制活跃执行但等待缺少统一的准入和取消边界。心跳在上下文准备前已登记运行，准备阶段抛错等情况可以长期留下 running 记录。采用跨入口的运行预算，覆盖排队、总运行时间、模型调用、费用和子任务数量。子运行继承根运行剩余配额和截止时间。后台工具与终端目标需要明确授权，工作目录本身无法约束 shell 的实际访问范围。为接受请求、完成任务和发布结果使用可恢复的投递记录。 [工具批](../../backend/src/main/java/cc/ginpika/rukksh/ai/runtime/ToolBatchExecutor.java#L49-L84) · [子代理并发](../../backend/src/main/java/cc/ginpika/rukksh/agent/subagent/SubagentService.java#L307-L329) · [心跳生命周期](../../backend/src/main/java/cc/ginpika/rukksh/agent/heartbeat/HeartbeatService.java#L291-L347) · [终端目标](../../backend/src/main/java/cc/ginpika/rukksh/ai/computer/terminal/TerminalService.java#L102-L121)

## 四、目标架构与改造顺序

```mermaid
flowchart TD
    Surface["单聊 · 群聊 · 心跳 · 委派 · Coding"] --> Run["运行范围、权限、版本与预算"]
    Canonical["转录、业务状态与原始产物"] --> Select["授权核验、工作窗口与相关性选择"]
    Memory["版本化规则、声明与证据"] --> Select
    Run --> Select
    Select --> Wire["供应商适配、最终预算与逐次出站复核"]
    Wire --> Model["模型提供商"]
    Wire --> Manifest["出站凭证"]
    Model --> Dispatch["工具能力与资源校验"]
    Run --> Dispatch
    Dispatch --> Commit["条件结算、操作回执与投递记录"]
    Commit --> Canonical
    Commit --> Learn["按来源版本幂等提炼"]
    Learn --> Memory
```

这条链可以在现有模块内渐进实现。复用 `ContextFragment`、`MemoryPolicy`、`ModelLoop.PreparedRequest`、任务和运行存储，把每次执行用到的主体、会话、工作段、Agent、项目、授权版本与预算绑定到同一个显式参数。Provider 提供带引用的候选，选择层负责裁剪，适配器负责合法消息和预算估算，出站边界负责复验，领域服务负责工具授权和结算。以单聊建立参考实现，群聊和 Coding 用相同契约验证后再扩展到后台入口。首阶段可以读取已有记录，通过新写入积累来源版本。

| 顺序 | 实施范围 | 完成标准 |
| --- | --- | --- |
| 1 · 权限与停止条件 | 修正本地／远程默认门禁，执行前核验工具能力，截断到上限时暂停。识别不确定外部操作并核对结果。 | 本地默认部署可用，远程错配拒绝。模拟提供商产生未授权或不完整工具调用时，假工具零执行。验证确认丢失后只有一份有效结果。 |
| 2 · 单聊出站与记忆纠正 | 版本化引用、逐次模型准入、规则与软偏好分离，压缩和场景提交加事务条件，定义读、学习、撤回和清除控制。 | 撤回后下一次允许发送的请求和结算中没有旧正文。跑团切换通过验收。普通偏好更正、证据撤回和语义冲突均可解释。 |
| 3 · 统一群聊与后台运行边界 | 推广授权和准入契约，建立持久投递、运行代号和共享预算，把 Coding 的产物校验和单聊的出站观测接入同一追踪。 | 并发、回退和迟到投递夹具稳定。重启后未确认动作可核对，持久结果交付可重放。群聊与 Coding 的实际出站都可追踪。 |
| 4 · 迁移与质量基线 | 使用旧数据库备份的脱敏夹具，保留 schema 迁移记录，覆盖圆桌、上下文阶段、记忆和文档，并建立中文为主的真实任务样本。 | 测完升级、重复启动、恢复与清除，SQL 外键检查通过。对照工作窗口和检索策略，在相同任务上公布正确率、证据命中、撤回违规数、输入成本及 p95 延迟。 |

质量评估至少需要两类用例。确定性用例用模拟提供商抓每次真实出站并断言权限、顺序、预算、工具执行和结算，覆盖更新、回退、重试、重启组合。模型质量用例用已脱敏的中文偏好纠正、连续项目任务、短词检索、多证据冲突和跨场景问答测量答案与证据。以“零越权发送、零撤回回流、零重复确认副作用”为回归门槛，质量与成本先用现状作基线，再决定扩大记忆图、提高缓存或调整窗口。当前镜像构建跳过 Maven 测试，CI 有容器启动 smoke test，建议将可确定的场景验收接入独立门禁。 [镜像构建](../../backend/Dockerfile#L13-L19) · [容器 smoke test](../../.github/workflows/docker-build.yml#L80-L105)

## 五、我会挑战的三个产品决定

1. **你希望 Agent 有多强的自主学习权？** 我的判断是，自动观察应生成可过期的软偏好，明确确认才可成为跨会话规则。尤其当“记住”会影响操作、共享范围或另一个 Agent 时，用户能否查看来源并即时撤回，比学习条目数量更重要。
2. **你希望长会话何时主动收敛？** 当前默认优先维持缓存前缀。我的判断是，普通会话应在仍远低于容量时保留短而相关的工作历史，角色扮演和长文深读选择各自的上下文策略。应用保留完整转录，工作段与证据索引负责长期找回。假如实测固定窗口损害叙事连续性，按场景调预算。
3. **你希望群聊完成讨论，还是拥有交付责任？** 无状态发言调度适合讨论。若用户期待“分工、完成、验收、重启后继续”，负责人、产物版本、验收和进度必须进入项目正本。这个选择决定该迁移旧圆桌的哪些概念，也决定群聊能承诺什么。

## 六、验证结果

### 后端回归

在临时源码副本用 JDK 21 和离线 Maven 重建，显式加载 Mockito agent。三组架构回归 30 项、应用装配 1 项、ArchUnit 13 项通过。全量共 627 项，沙箱内先有 591 项通过、16 项跳过，另有 20 项因本地回环监听受限报错。随后允许测试进程监听回环地址，定向复跑涉及的五组集成套件，24 项全部通过。合并两次结果，611 项通过、16 项跳过。

### 前端定向回归

`test:memory`、`test:chat`、`test:coding`、`test:graph` 共 44 项，通过 44 项。这些测试覆盖界面状态、回放和图渲染。

### 隔离复现与评审范围

- **记忆权威。** 用实际提炼器、SQLite 生产 schema 与模拟提炼响应，确认缺少用户原话的推断可以成为 active 的 USER directive。
- **轮内撤回。** 用 `MemoryProvider.fragments()` 和 `MemoryLiveContext.refresh()` 确认撤回的全局规则仍留在下一次待发送的消息列表。工具轮夹具也确认了追加更新会保留旧偏好正文。
- **旧数据。** 用当前 schema 的内存 SQLite 和合成圆桌数据，在启用外键后执行群聊现有删除 SQL，复现外键约束错误。

其余发现基于当前源码和测试覆盖的对照。未连接真实模型或部署实例来测量答案质量、缓存收益与端到端延迟。评审此次交付为 Markdown 文档。
