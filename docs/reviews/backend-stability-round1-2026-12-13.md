# 第一轮整修 · 后端稳定性评估

2026-12-13，基于当日工作区，包含前几轮尚未提交的改动。对应 [后端架构总览](../../backend/ARCHITECTURE.md)。

## 结论

按单人本地日常使用评估，修复后达到本轮约 80 分的目标。建议保留模块化单体、共享模型循环和 SQLite。评估依据是核心路径能否正确完成、停止、回退、隔离和恢复。分数是工程判断，不代表故障概率或覆盖率。

初始检查发现三个优先处理的问题。撤回后的内容可能重新进入模型或群聊，任务失败后可能一直显示运行中，长群聊可能无法再接收很短的提问。新增的第一批 7 个用例在修复前全部复现异常。修复后，加上故障注入和边界验证共新增 17 个用例。已验证的路径未发现仍会阻断日常使用的严重问题。

## 关键路径与证据

| 路径 | 故障和处理 | 回归依据 |
| --- | --- | --- |
| 单聊任务 | 输入登记或回复配对失败会遗留运行中任务。统一异常收尾，只更新运行中的任务。回复、配对、产物和终态同事务提交。SQLite 触发器强制配对失败后，只保留用户输入，任务失败，无回复产物。 | ChatTurnRunnerTest、ChatSceneSwitchTest |
| 同步与流式并发 | 原先回退只看 SSE 状态，漏掉同步请求和首个事件之前的生成。共用在途状态，生成时限制回退、删会话、外部切换成员和场景。单聊发送与删除拒绝群聊 ID。 | ChatSceneSwitchTest、ChatRewindMemoryTest |
| 迟到回报 | 群聊收到实名成员回报时原先只核对群是否存在。现同事务检查原发言轮次和用户消息。匿名委派由服务端写入来源键，单聊与群聊沿父任务和轮次撤回派生任务。报告和批次总结提交时再次检查。 | GroupRewindTest、SubagentDeliveryServiceTest |
| 任务撤回 | 保留任务审计，阻止撤回后的任务继续提交普通后台请求、写检查点、回读工作消息、回填共享黑板或参与记忆采集。清空记忆时保留撤回的任务编号。 | AgentRunnerLifecycleTest、GroupRewindTest、ChatRewindMemoryTest |
| 长群聊 | 在 16,384 token 窗口中，某成员此前未发言，旧消息与短提问合并后必选输入估算达 40,322，可用 7,168。现按原始行保护当前提问，先裁剪可选历史，再合并同角色消息。保留独立的持久摘要压缩。 | GroupRewindTest、GroupChatServiceTest |
| 后台窗口 | 旧预算将真实输出上限也折半，且强行保留至少 1,000 输入 token。现按协议实际输出上限预留，只有估算预留可缩减。 | ModelLoopProtocolTest |
| 记忆复核 | 当共享撤权或工作项归档时，记忆修订编号可保持不变。每次尝试重新核验已选 ID，避免发送失效快照。代价是增加本地 SQLite 查询，不重复执行向量检索。 | ChatRewindMemoryTest、MemoryLiveContextRefreshTest |
| 事件与身份 | 旧事件表允许空项目或空身份匹配其他范围。与图事件统一过滤。轮中结束角色扮演后，最终回答仍保留本轮虚构身份。 | ChatRewindMemoryTest、ChatTurnRunnerTest、RoundSevenArchitectureTest |
| 后台隔离 | 心跳按标题复用会话排除群聊和临时会话，直接投递也核对目标。实名委派结果保留执行审计并回投来源，不在接收人的全局记忆中学习。回答提交后的记忆采集失败单独记录。 | ChatRewindMemoryTest、AgentRunnerLifecycleTest、ChatTurnCompletionTest |

## 验收

在 backend 目录使用 JDK 21、Maven 离线依赖、本机 Chrome 和本地缓存的 Docker 镜像。最终 723 项全部通过，0 失败、0 错误、0 跳过，含 13 项 ArchUnit 分层检查、SQLite 重启恢复、HTTP 回环与浏览器、容器集成测试。git diff --check 通过。未修改前端或数据库结构。

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
export RUKKSH_WEB_EXECUTABLE_PATH="/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
export RUKKSH_TEST_LOOPBACK=true RUKKSH_BROWSER_TEST=true
export RUKKSH_TEST_DOCKER=true RUKKSH_TEST_DOCKER_IMAGE=postgres:16.11-alpine
mvn -o -B -ntp test
```

## 仍需关注

- 未在用户实际数据库执行迁移或清理。旧版匿名委派若同时缺少父任务和来源轮次，无法可靠地逆推归属。本轮不按时间批量撤销历史任务，也未追溯重标历史虚构事件。
- 回退作用于系统内的可见记录和后续处理。已经发出的模型请求、已发生的外部操作不能撤销。审计记录仍然保留。
- 缺少持续数小时并发运行、大型历史库下回退耗时及真实供应商端到端数据。优先量测回退事务持锁时间和每次重试复核延迟。当前回退仍会扫描记忆条目和提炼作业，在大库里可能影响其他写入。
- 对模型和工具协议使用本地回环与模拟响应。没有测量真实模型对中文记忆的采纳率、长期偏好准确率或实际费用。未对每个后端文件进行逐行形式验证。
