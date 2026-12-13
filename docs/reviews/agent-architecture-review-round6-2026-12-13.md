# Rukksh 第六轮架构评审

2026-12-13 · 基线 `2ed86cc` · 后端 Spring Boot / Java 21 / SQLite

**结论**　建议保留现有的模块化单体、分层上下文和带来源的记忆存储。最影响连续工作的两个问题发生在选择材料时。已完成的历史和本轮任务曾共用裁剪条件，精排结果也会被快照再次排序。本轮修复了这两点，并让群聊在每次发送前重新选择上下文。真实任务正确率、供应商缓存命中率和对话延迟仍需线上或受控回放评测。

## 公开设计对照

下表依据本轮查阅的官方资料。比较范围是公开机制与本地可观测行为，未对 Claude Code 和 Codex 做同题跑分。

| 维度 | 公开设计 | Rukksh 的判断与取舍 |
| --- | --- | --- |
| 长上下文 | [Claude Code 工作方式](https://code.claude.com/docs/en/how-claude-code-works)介绍自动压缩、延迟加载工具、隔离子任务，以及上下文反复填满时停止压缩。[Codex Agent Loop](https://openai.com/index/unrolling-the-codex-agent-loop/)说明尽量追加输入保持缓存前缀，并在达到阈值后使用服务端压缩。 | 保留稳定工具顺序、按需加载、可回读的历史引用及本地压缩。单聊和群聊共享逐次预算检查。当前支持多种模型协议，继续以本地转录为正本，未引入供应商专属压缩协议。 |
| 规则与记忆 | [Claude Code 记忆](https://code.claude.com/docs/en/memory)区分人为规则和自动记忆，启动时限制自动记忆索引大小。[Codex 项目指令](https://developers.openai.com/codex/guides/agents-md/)按目录收集指令并限制总大小。 | 保留人工确认、固定条目及作用域。单聊已确认规则进入必带任务层，推断偏好按问题相关性召回。群聊延续资料语义，避免把某个成员读到的个人规则升级成全群指令。 |
| 跨会话学习 | [Codex 记忆](https://developers.openai.com/codex/memories/)说明后台处理符合条件的历史对话，并允许分别控制当前会话使用和生成记忆。 | Rukksh 已有逐条原话取证、失效期、撤回和作用域查询。本轮补上事件写入总开关，保留可修改的个人画像。读、学、保留和删除的用户控制还要分开落实。 |

## R6-01　上下文与群聊

[ContextPlan](../../backend/src/main/java/cc/ginpika/rukksh/agent/context/ContextPlan.java) 在发送副本上处理工具配对、预算及材料取舍。单聊沿用压缩阶段的高低水位和按引用回读。默认继续关闭滑动窗口。

| 原行为及影响 | 本轮改变 |
| --- | --- |
| 默认窗口关闭时，旧工具引用写入不可变空集合会抛出 `UnsupportedOperationException`。开启时，本轮 `TASK` 也会因来源以 `history/` 开头而被删除。 | 使用可写索引。仅已完成历史进入窗口和阶段裁剪。轮次和 token 两个维度可以分别启用。当前输入的图片不受历史截图数量限制，必带内容太大时明确报错。 |
| 本轮记忆与检索资料先于旧历史退出。两份回读提示分别使用了全部剩余预算，内部快照也可能被当作发送内容计费。 | 先清理旧工具往返，再处理可裁剪的旧对话、本轮可选资料和剩余可选工作。最近一轮对话优先于可选资料，最新工具组最后尝试缩短。两个提示共享余额。按出站字段估算，最后再核对完整请求。 |
| 单聊的结构估算没有利用已观测的输入用量，直接给结构估算乘系数又会重复放大开销。 | 装配时按供应商与模型固定当轮校准系数。取结构估算和经校准的原始估算中较大者。两种图片块都按固定成本估算。估算不等同于供应商实际分词。 |
| 群聊只在首轮尝试压缩，后续工具扩展和重试没有重新检查，历史发言与动态记忆还混在同一条正文中。 | [GroupContextAssembler](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupContextAssembler.java) 先处理历史，再加入独立记忆与工作区片段。通过 `ModelLoop.RequestPreparation` 逐次执行选择，仅在发送副本合并相邻发言。保留成员视角、群聊工具输出上限和小窗口的预留策略，不引入私人会话续接摘录。 |

**取舍**　预算受压时，较早的对话可能比以前更早退出。近期追问、当前任务及工具协议获得优先保护。单聊在有空间且存在可读引用时提供索引。群聊仍通过共享时间线和压缩摘要延续历史，没有新增单聊专属回读权限。

## R6-02　记忆质量

- **检索排序**　[MemoryItemRecall](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/recall/MemoryItemRecall.java) 继续在 SQL 授权范围内融合词法、向量、图邻居及时间信号。精排只比较前 20 个普通候选，未精排候选按融合顺序补位。快照只按优先级稳定分组。精排分含非有限值时整批回退，向量尚未生成的词法命中不再按低余弦降权。有向量时保留小图的一跳回退。
- **偏好与权威**　`USER / profile / auto / inferred` 且未固定的偏好需要通过相关性门槛，参与普通候选上限和分桶。人工画像、已确认规则和显式固定仍然优先。存储留存规则与原有最长 30 天有效期不变。这可能降低无关问题中主动套用个人习惯的频率。
- **重试与撤回**　[MemoryLiveContext](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryLiveContext.java) 与 Coding 保留初始候选，每次使用前沿同范围版本链重新读取。暂时没有预算的条目可以在下次复核时恢复。撤销的记忆不再通过该记忆片段进入新请求。已经发出的请求、用户自己引用的文本或历史回答中的复述无法由该机制收回。
- **事件时间序**　旧事件库过去先取最早 200 条，再对这批内容倒排。现按授权和时间过滤后取最新 200 条，按相关度稳定排序。默认写入的 `graph_episode` 尚未统一到事件模式。此次没有擅自扩大原始事件的可见范围。`MemoryWriter` 在全局关闭记忆时同时跳过图与旧事件投影。

## R6-03　后端复用与验证

[MemoryBudget](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryBudget.java) 统一首次装配和重试时的总预算、普通候选上限、分层额度、工作集及项目摘录裁剪。查询向量降级、历史索引、图片识别和 Anthropic 输出预留也各自共用实现。没有改动数据库结构、前端或 HTTP 接口。

| 验证 | 结果 |
| --- | --- |
| 修改前，默认离线全量 | 658 项，642 通过，16 跳过 |
| 首批新增回归在原实现上 | 7 项全部复现，6 个断言失败、1 个不可变集合异常 |
| 修改后，启用本地 HTTP 回环 | 671 项，665 通过，0 失败，0 错误，6 跳过。新增 13 项，另有 10 项原有协议和用量测试通过 |
| 生产 Java 差异 | 既有文件增加 335 行、删除 573 行，另新增 105 行预算类，合计净减少 133 行。测试和文档另计 |

在 `backend` 下使用 JDK 21、已缓存依赖及 Maven 运行 `RUKKSH_TEST_LOOPBACK=true mvn -o -B -ntp test`。覆盖真实 SQLite、模拟模型错误重试及本地 HTTP 协议。4 项真实浏览器和 2 项 Docker 测试未启用，未调用付费模型。关键用例见 [窗口测试](../../backend/src/test/java/cc/ginpika/rukksh/agent/context/ContextPlanTest.java)、[群聊测试](../../backend/src/test/java/cc/ginpika/rukksh/agent/group/GroupChatServiceTest.java)、[检索测试](../../backend/src/test/java/cc/ginpika/rukksh/ai/memory/MemoryArchitectureRegressionTest.java) 与 [复核测试](../../backend/src/test/java/cc/ginpika/rukksh/ai/memory/MemoryLiveContextRefreshTest.java)。

## 后续按风险排序

| 优先级 | 未覆盖的问题 | 建议与验收 |
| --- | --- | --- |
| P1 | [MemoryRecall](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/recall/MemoryRecall.java) 的事件模式仍读旧表。新图记录并非全部带有可直接复用的发言者、会话与时态信息。 | 给新事件补齐可核验的作者、来源版本和归属，再按来源去重合并两条时间线。覆盖同项目不同会话、撤回、重置、双写同一条消息和旧数据缺字段。未获授权的原文必须零返回。 |
| P1 | 心跳、普通后台执行与 Coding 各自有不同的窗口策略。单聊和群聊的估算也先于供应商最终协议转换。 | 共用发送前检查入口，保留各自的压缩策略。用真实协议适配后的模拟请求验证超限零提交、工具配对及连续压缩不收敛时有界退出。 |
| P1 | 相关性可以减少无关偏好，仍不能判断两条相反偏好的生效顺序。快照被选中也不保证最终发送。 | 将明确的更正关联到同一主体、属性、作用域和源版本，保留冲突证据，避免单凭相似度覆盖。区分候选命中与实际出站后再更新热度。重放否定、数值更正、撤回和角色扮演。 |
| P2 | 自动召回仍依赖同步向量服务和精排。现有测试不能证明端到端准确率或速度提升。 | 给检索设置统一截止时间，超时退回本地词法结果。固定中文回放集，分别报告证据 Recall@6、错误注入率、撤回残留率、首个输出延迟 P95 与缓存用量，再决定是否引入额外向量索引。 |
