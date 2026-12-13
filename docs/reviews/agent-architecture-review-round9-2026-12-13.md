# Rukksh 第九轮架构评审｜用户改了主意，系统还能否跟上

> 评审后的修复状态及测试结果见[第九轮整改与验收记录](round9-implementation.md)。下文保留整改前的发现。

2026-12-13 · 基线为 `main@2ed86cc` 加评审开始时的工作区改动。按用户提供的轮次编号，仓库内可查到的独立报告至第七轮。以下判断以实际代码为准，不推断第八轮做过哪些改动。

**建议暂停扩大自主学习和主动唤醒的范围。** 当前最严重的问题是用户看着一个群的消息，却可能删掉另一个群的历史。即使删对了，旧摘要和派生经验仍可能影响后续回答。先让用户可靠地撤销一次输入，再提高模型利用历史的能力。

本轮沿群聊、单聊、记忆、心跳、工具执行及前端入口追踪状态变化。没有改业务代码。P0 表示建议在继续使用相关高风险操作前处理，P1 表示下一批修复，P2 表示需要数据或产品选择。下方 Java 路径相对于 [后端源码目录](../../backend/src/main/java/cc/ginpika/rukksh/)。测试使用临时副本、内存 SQLite 和模拟模型，未读取用户数据库，未做真实浏览器、外部模型或并发负载验证。

## 一、最先修的三个问题

### P0 · 群聊回退没有校验消息属于当前群

**已复现服务端行为。** 在 A 群写一条消息，随后在 B 群写两条。将 A 的消息 ID 和 B 的会话 ID 交给回退服务，返回删除 2 条。B 变空，A 保留。删除范围限定在请求指定的群，但起点取自另一个群。普通的切群操作就有机会产生这种错配。

- [GroupChat.tsx](../../frontend/src/pages/GroupChat.tsx#L158) 的历史请求返回后直接覆盖共享的 `messages`。切换群时旧消息仍在，点击左侧列表也不受生成状态限制。流式回调同样写入共享数组。第 341–348 行回退时将当前 `activeId` 和气泡的 `msg.id` 拼起来，未比较已有的 `msg.sessionId`。这是静态确认的竞态路径，没有用浏览器模拟乱序。
- [GroupChatController](../../backend/src/main/java/cc/ginpika/rukksh/web/controller/GroupChatController.java#L86) 只检查正数。[GroupChatService](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupChatService.java#L212) 先停止当前群，再按下界删除。[GroupSessionStore](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupSessionStore.java#L207) 未要求存在同群同 ID 的用户消息。单聊 [ChatSessionService](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatSessionService.java#L228) 已有同会话、角色校验。

**最小修复**。先拒绝无效目标，避免误停另一个群。将同群定位、角色验证、版本检查和删除放在同一写事务内，旧版本返回冲突并刷新。界面按群保存消息、草稿、当前生成和请求序号，丢弃过期响应。加载中隐藏旧群操作，切换后晚到的回退结果只能更新原群。前端防误触之外，服务端必须独立保证无效请求零删除。

**验收**。切群后历史乱序返回、A 仍在推流时打开 B、两窗口同时回退、重复提交、非用户消息和无效 ID，均不能改变无关消息。合法回退只移除目标及之后的消息。回退前展示群名与影响条数。

### P0 · 群聊回退成功后，已删除内容能再次送给模型

[GroupChatService](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupChatService.java#L231) 先读历史，调用压缩器，最后无条件保存。[自动压缩](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupChatService.java#L590) 独立于当前生成。回退能清理已经落库的摘要，无法阻止较晚返回的摘要重新落库。另有两条独立路径。

| 复现条件 | 实际结果 | 用户影响 |
| --- | --- | --- |
| 压缩器读完 8 条消息，在其返回前回退全部消息，再发送新消息 | 下一轮经 `prepare` 拟合的请求体含已删标记 | 旧内容再次进入模型输入 |
| 给撤回服务注入异常 | 消息删除成功，回退服务捕获异常后仍返回删除数 | 用户看不到派生记忆清理失败 |
| 一次用户提问由两位成员回答，再回退 3 条消息 | 该群快照数从 2 变为 2 | 回放记录残留。此项没有证明快照会再次注入 |

[群聊每次发言生成 turnId](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupChatService.java#L345)，[装配时保存快照](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupContextAssembler.java#L314)，回退却向 [MemoryRetractionStore](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/store/MemoryRetractionStore.java#L147) 传空的轮次和任务列表。群聊经验也有类似断点，`exec.taskId` 为空时工具写入的来源是 `[]`。

**建议共用两项机制**。

1. 参考 [单聊压缩的条件更新](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatCompactionService.java#L354)。回退或切项目时递增会话版本，压缩只在版本、项目和旧摘要均匹配时提交，并检查受影响行数。迟到结果直接作废。耗时模型调用放在事务外。
2. 为群聊发言持久化触发消息、发言轮次、回复及任务关联，包括未产出回复的发言。回退在同一事务内登记来源失效、更新版本并删除消息。短期直接复用现有撤回事务，异常回滚。数据量大后可把物理清理放进持久队列，前提是所有读取和写回都检查失效标记。外部工具已经造成的效果单列展示，不承诺随聊天撤销。

### P0 · 同一个 Agent 的项目经验和虚构场景缺少一致的读写边界

**已复现**。同一 Agent 在项目 A 建立专属经验，B 的普通列表为空，B 的锚点却显示 A 的原则，信号列表能看到 A 的错误详情，B 还能给 A 的经验加一票。同一项目的虚构场景可以列出现实经验并投票。测试证明的是同一 Agent 的不同上下文存在差异，没有证据表明发生过真实用户数据泄露。

| 入口 | 当前决策 |
| --- | --- |
| [EvolutionContextProvider](../../backend/src/main/java/cc/ginpika/rukksh/agent/context/EvolutionContextProvider.java#L68) | 检查开关、虚构身份，经验按项目匹配 |
| [AgentAnchorService](../../backend/src/main/java/cc/ginpika/rukksh/agent/member/AgentAnchorService.java#L125) | 按 Agent 跨项目列出 8 条，含假设 |
| [MemoryToolExecutor](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/MemoryToolExecutor.java#L263) | 仅新增经验检查虚构身份，反馈与信号查询只向存储传 Agent 身份及动作参数 |
| [ToolExecutionRecorder](../../backend/src/main/java/cc/ginpika/rukksh/agent/runtime/ToolExecutionRecorder.java#L118) | 检查虚构身份，未检查记忆总开关或会话开关，缺少作用域仍可回退到内置 Agent |

另一个静态缺口是 [ChatTurnRunner](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatTurnRunner.java#L63) 的手工写工具名单遗漏 `reflect_and_learn`。[MemoryExec](../../backend/src/main/java/cc/ginpika/rukksh/ai/core/MemoryExec.java) 也不携带会话记忆开关。现有工作区只查到测试调用 `setMemoryOff`，不应假设用户已有可靠的临时会话入口。

**我的产品建议**。人格名称、语气、用户明确批准的通用方法可以跨项目。由某个项目产生的经验、错误详情、待验证假设默认留在当地。允许用户将去掉项目细节的原则单独发布为全局经验。若产品确实希望所有项目共享，需要统一列表、锚点和反馈语义，并明确告诉用户。

**实现**。沿用 `MemoryExec`，在执行入口确定读、写、留痕三项决定。把模型可调用的列表、详情、反馈、锚点、信号和后台聚合统一交给同一策略，存储更新也带可见性条件。跨项目管理查询只给人工管理界面。给单聊、群聊和心跳做同一张测试矩阵，覆盖本项目、其他项目、无项目、虚构、禁用记忆及缺失作用域。

## 二、我会挑战的三个设计决定

### P1 · 两次自评不能证明方法有效

[第七轮测试](../../backend/src/test/java/cc/ginpika/rukksh/RoundSevenArchitectureTest.java#L518) 在同一执行作用域连续提交两次 `helped`，明确期待 `validated`。本轮也复现了这一转移。[recordFeedback](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/evolution/CognitiveEvolutionStore.java#L141) 没有应用实例、结果证据和反馈去重键。当前计数能证明模型提交过两次评价，无法区分两次独立成功和一次重试。回退某次应用后也无法单独扣回那一票。

**更好的最小版本**。保留反思工具产生假设，暂缓自动晋升。记录每次经验在何轮被引用、是否实际采用、验证依据、结果和来源。按经验与独立任务去重，模型自评仅作为备注。可客观验证的原则以预先定义的检查结果为证据，例如同类测试由失败变为通过。沟通偏好以用户明确确认或纠正为准。缺少证据保持待验证。撤回后重新计算，不把历史计数自动升级为有证据的结论。

尤其要删除 [回退信号里写死的动机](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatSessionService.java#L262)。用户可能想改错字、换附件或试另一条路径。只记录发生了回退，用户明确说明原因时才记录原因。

### P1 · 待处理信号不该无限期驱动付费请求

[HeartbeatService](../../backend/src/main/java/cc/ginpika/rukksh/agent/heartbeat/HeartbeatService.java#L188) 对已开启心跳的 Agent 按节拍检查任何未处理信号。[sleepEvolve](../../backend/src/main/java/cc/ginpika/rukksh/ai/memory/evolution/CognitiveEvolutionStore.java#L346) 只消费近七天凑够三条的工具失败，只清理已处理且超过三十天的信号。反思工具提供列表，没有确认处理动作。

- 测试把维护时间推进 90 天，回退、恢复、孤立失败三条仍全部满足唤醒计数条件。默认新 Agent 心跳关闭。开启且采用 60 秒节拍时，单个 Agent 每天理论上有 1,440 次调度机会，实际调用受执行时长、扫描间隔及其他条件影响，未实测账单。
- 失败与恢复交替三次也被描述成“连续失败”。对来源任务执行经验撤回后，这批信号仍能生成含原始报错片段的经验，来源为空。现有测试中恢复信号的存在与实际连续失败判定没有关联。

**改法**。分开记录“发生过”和“需要行动”。恢复关闭对应故障，孤立失败在本地合并或到期，只有可处理的新事件触发唤醒。持久化每批信号的领取、确认、重试时间、尝试上限和失效来源。无动作也是一次完成。先设置每日费用上限及停用入口，再展示每次唤醒的触发事件、动作、成本。验收时模拟连续 100 个节拍，同一已处理事件不得再次触发，停用后不派发。

### P1 · 工具状态不应靠猜返回文本

[ToolResult](../../backend/src/main/java/cc/ginpika/rukksh/ai/core/tool/ToolResult.java) 只有工具名、参数、正文和写标识。[记录器](../../backend/src/main/java/cc/ginpika/rukksh/agent/runtime/ToolExecutionRecorder.java#L63) 从字符串推断成功，测试中 [编程工具真实错误前缀](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatToolDispatcher.java#L129) 记为 `done`，取消异常记为 `failed`。上游结果错误会污染运行统计及后续经验。

给现有结果加明确状态和可选错误码，模型文本只供展示。工具适配器负责确定成功、拒绝、失败、取消或结果未知。先迁移有副作用的工具。取消生成时若操作可能已提交，显示“结果待核对”。[ToolExecutionStore](../../backend/src/main/java/cc/ginpika/rukksh/agent/runtime/ToolExecutionStore.java#L85) 已有查询和重启标记，但未发现生产代码调用 `byIdemKey`。群聊记录器拿到的批次和任务均为空，不能把当前参数哈希直接加唯一约束，否则不同轮次有意重复的动作也会被合并。建议以逻辑操作 ID 区分重投和再次执行，提供结果核对入口。这里没有观察到真实重复外部操作。

## 三、缺少的产品能力与可删的复杂度

| 优先级 | 缺口和依据 | 交付标准 |
| --- | --- | --- |
| P1 | 当前首页路由使用 [AgentHome](../../frontend/src/App.tsx#L375)，回退与分支调用仍在 [旧 Home](../../frontend/src/pages/Home.tsx#L1751)。当前首页的气泡展示附件和复制，未找到这两个入口 | 优先提供保留原文的“从这里分支”，再提供带影响预览的回退。明确附件与已执行动作的去向。迁移完能力再清理旧页面 |
| P1 | 记忆回放可看快照和请求，但用户缺少针对本次回答的经验来源、纠正和停用入口。会话禁用开关缺少完整接线 | 从一条回答查看实际进入请求的经验及来源，区分“被提供”和“被采用”。允许按项目停用、撤销或全局批准，临时会话说明保留哪些运行记录 |
| P1 | [ModelLoop](../../backend/src/main/java/cc/ginpika/rukksh/ai/runtime/ModelLoop.java#L199) 先将超长结果换为首尾预览，随后 [ChatContextRun](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatContextRun.java#L167) 归档的是消息正文。[来源读取](../../backend/src/main/java/cc/ginpika/rukksh/agent/chat/ChatContextSources.java#L37) 识别 message 和 artifact，未找到解析共享 spill 句柄的读取路径 | 先为允许回读的原文创建受会话与任务约束的 artifact，再生成预览。正文中间放唯一标记，用引用能取回，撤回后不可取回。无法支持时明确显示只能重跑 |
| P2 | [群聊查询](../../backend/src/main/java/cc/ginpika/rukksh/agent/group/GroupSessionStore.java#L184) 按会话取全量历史，包括推理、工具轮和原始上下文，装配时才跳过压缩水位。读取代价仍随累计历史增长 | 分开列表、模型时间线和详情查询，按水位读取必要列，分页获取详情。用等长活跃尾部、不同总历史量对比读取字节、堆占用及首字延迟，尚未实测收益 |

**架构取舍**。保留模块化单体、SQLite、现有模型循环和分层检查。当前缺失的约束大多可以在同一进程和数据库内完成。优先共用会话版本校验、来源失效和记忆作用域决策。单聊与群聊继续独立决定谁发言、怎么排版。不要为统一而合并成一个巨大 Runner，也不用先引入消息中间件。

## 四、建议的交付顺序

1. **止损**。先保护群聊回退目标与作用域，拒绝旧摘要，撤回失败不得静默成功。限制跨项目锚点、反馈与信号访问。以乱序切群、错误目标、回退中压缩和角色隔离为发布检查。
2. **恢复可控性**。补齐群聊轮次关联、来源撤销和快照处理。为心跳增加消费确认、预算与暂停。把工具状态从文本中拆出，提供未知结果核对入口。对历史无来源经验先暂停自动注入，保留用户查看和处理能力。
3. **证明收益**。将中文回放评测提前。用同一组输入对照关闭学习、仅记录、启用已验证经验三种配置，固定模型和工具桩。先检查错群删除、撤回残留、跨项目混入、重复唤醒均为零，再比较完成率、同类错误复发率、每次成功任务成本和首字延迟 P95。报告样本量和失败样例。缓存优化仅在这些指标可比较后排序。

**最值得讨论的产品选择**。默认允许 Agent 跨项目带走哪些经验？我的建议是只允许用户明确批准的通用原则。其次，回退是否意味着撤销该段历史对未来行为的影响？建议默认撤销，另保留“从这里分支”满足探索需求。这两个选择会直接决定数据模型和界面措辞。

## 五、复现记录

JDK 21，离线 Maven，临时复制当前 `backend/src` 与 `pom.xml`。既有分层 13 项、第七轮 11 项、群聊 7 项，均通过。另有 [群聊复现 4 项](probes/GroupRewindProbeTest.java) 和 [记忆、心跳条件及工具复现 6 项](probes/RoundNineProbeTest.java)，均观察到上述异常。合计 41 项，0 失败，0 错误，0 跳过。**复现用例断言当前异常存在**，修复后应改为断言期望行为再加入正式测试。并未运行全量套件。

从仓库根目录复跑，使用 JDK 21 和已有的 Maven 依赖缓存。只在临时副本加入复现用例。

```sh
set -eu
review_dir=$(mktemp -d)
cp -R backend/src backend/pom.xml "$review_dir/"
tests="$review_dir/src/test/java/cc/ginpika/rukksh"
cp docs/reviews/probes/RoundNineProbeTest.java "$tests/"
cp docs/reviews/probes/GroupRewindProbeTest.java "$tests/agent/group/"
(cd "$review_dir" && mvn -o -B -ntp -Dtest=RoundNineProbeTest,GroupRewindProbeTest,GroupChatServiceTest,RoundSevenArchitectureTest,LayeringTest test)
```
