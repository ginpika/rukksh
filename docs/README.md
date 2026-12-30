# Rukksh 文档导航

本目录分为两类内容：**当前功能与规范文档**（根目录）与**历史评审和整改记录**（`reviews/`）。涉及后端分层与桌面端开发的说明位于对应子目录。

## 当前功能与规范

- [按工作阶段展示 Agent 的行为目的](agent-action-purpose.md) — 行为目的与输出解耦的设计说明
- [秘书式 Agent 与项目自主推进](agent-project-autonomy.md) — 项目分析、Coding Agent、单聊汇报与统一待办
- [Agent 如何读取当前访问设备](client-environment.md) — 「设备信息」共享范围与站点隔离说明
- [记忆星云的三类记忆](galaxy-memory.md) — 记忆分类、分享授权与运行时快照观察
- [多端发布指南](release-pipeline.md) — macOS / Windows / Android PWA 交付、本地打包与渐进式签名说明
- [UI 字体大小与可读性规范](ui-design-font-size.md) — 前端字号层级与排版约定

### 仓库内其他入口

- [后端架构总览](../backend/ARCHITECTURE.md)
- [品牌配置说明](../BRANDING.md)
- [桌面端开发指南](../desktop/README.md)

## 历史评审与整改记录（`reviews/`）

以下文件记录各轮演进时的诊断结论、验证过程与探针用例，部分描述反映当时工作区状态，**不代表当前接口契约或部署默认值**：

- **架构与稳定性**
  - [Agent 架构复审（2026-12-04）](reviews/agent-architecture-review-2026-12-04.md)
  - [第五轮深度复审（2026-12-04）](reviews/agent-architecture-review-round5-2026-12-04.md)
  - [第六轮架构评审（2026-12-13）](reviews/agent-architecture-review-round6-2026-12-13.md)
  - [第七轮架构评审与演进报告（2026-12-13）](reviews/agent-architecture-review-round7-2026-12-13.md)
  - [第九轮架构评审（2026-12-13）](reviews/agent-architecture-review-round9-2026-12-13.md) · [第九轮整改与验收记录](reviews/round9-implementation.md)
  - [第一轮整修 · 后端稳定性评估（2026-12-13）](reviews/backend-stability-round1-2026-12-13.md)
  - [第二轮整修 · 前端与后端适配（2026-12-14）](reviews/frontend-stability-round2-2026-12-14.md)
- **专题**
  - [会话私有记忆隔离与旧库升级（2026-12-16）](reviews/private-memory-session-isolation-2026-12-16.md)
  - [单聊上下文增长与自动压缩评估（2026-12-19）](reviews/context-compression-2026-12-19.md)
- **UI 评审**
  - [第一轮 UI Review 报告（2026-12-15）](reviews/ui-review-round1-2026-12-15.md)
  - [第二轮 UI Review 报告（2026-12-15）](reviews/ui-review-round2-2026-12-15.md)
- **探针用例**：`reviews/probes/`（`GroupRewindProbeTest.java`、`RoundNineProbeTest.java`）
