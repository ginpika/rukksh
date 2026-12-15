# 第一轮 UI Review 报告（全站视觉一致性、控件设计与交互美化）

- 日期：2026-12-15
- 审查范围：`frontend/src` 全部活跃页面、组件、共享原语与样式表（首页单聊/群聊、侧边栏、Dashboard 内部窗口与随行浏览器、智能体名册与详情、提示词与系统面板、记忆星云与运行时观察、知识库/图谱/文档/导入/分析/快照、项目与待办、工作空间、IDE、系统设置、用量统计、上下文调试、全局搜索）
- 审查方式：全量前端源码静态审计（样式令牌、原语组件、表单控件、弹窗与浮层、响应式断点、明暗对比度、无障碍与焦点态）+ Headless Chrome 实机渲染截图核验（Light / Dark 双主题与桌面 / 390px 窄屏）

---

## 一、核心诊断与系统性根因

Rukksh 的核心界面（首页对话、Dashboard 总览、记忆星云、知识图谱）已经确立了非常清晰且现代的视觉语言：**亮色采用 GitHub 中性白灰 + 森林绿点缀（`#1f883d`），暗色采用深炭黑层级（`#101213` / `#151819` / `#191c1e`）+ 荧光青柠点缀（`#c8ff5f`）**。但随着多轮功能迭代，全站存在以下 **5 类系统性 UI 割裂**：

1. **全站残留 20 处浏览器原生 `<select>` 下拉框，且共享 `<Select>` 自身样式与承载机制有缺陷**：
   - 包括知识图谱、记忆星云、群聊顶栏与群设置、智能体资料弹窗、对话管理、表情分类、项目筛选与工作目录绑定、设置部署项与移动端分类、上下文调试与 JSON 查看器在内的 **14 个文件共 20 处**仍使用原生 `<select>`；即使外框做了伪装，点击后仍会弹出割裂的操作系统原生菜单。
   - 已有的 `components/Select.tsx` 存在浅色下蓝绿撞色、暗色背景与页面齐平缺少层次、无入场动效、原生 `<dialog>` 顶层内 portal 到 `body` 被遮挡、`InternalWindow` 滚动时浮层脱锚、`!important` 与页面样式打架、无占位态颜色与无搜索图标/清除按钮等问题。
2. **`.rukksh-surface` 到 `--c-*` 令牌桥接不完整且色相冲突**：
   - `rukkshAppearance.css` 将 `--c-accent` 映射为蓝色 `--sl-link`（`#0969da`），同时将 `--c-accent-soft` 映射为淡绿色 `--sl-accent-soft`（`#dafbe1`），并遗漏了 `--c-accent-fg`、`--c-accent-hover`、`--c-hint`、`--c-ok`、`--c-warn`、`--c-mark`、`--c-surface-container-*`，导致按钮蓝底绿悬浮、浅绿背景配蓝字/蓝勾、暗色模式对比度失效以及外部旧主题令牌渗漏。
3. **`PortalAppearanceContext` 未在应用/窗口边界提供**：
   - `App` 与 `DashboardWindow` 未提供默认 `PortalAppearanceContext("rukksh-surface")`，`Analyze` 等知识库页未提供 `kn-surface`，导致从这些页面挂到 `document.body` 的 `Select`、`FloatWindow`、`Toast`、`SideDrawer` 丢失全部 `--sl-*`/`--k-*` 令牌（甚至在 Analyze/ExtractStep 弹窗中出现透明按钮和丢失边框）。
4. **原生弹窗与未美化原生控件割裂**：
   - 全站残留 **13 处活跃页面 `window.confirm()` 与 2 处 `window.prompt()`**，破坏桌面端沉浸感与暗色主题一致性；
   - 首页顶栏「临时」开关、群设置、自主策略、工作目录绑定、编码中断确认、ComfyUI 文件上传等多处仍暴露未定制的系统蓝复选框/单选框与原生文件选择框。
5. **60%×80% Dashboard `InternalWindow` 内的视口 `@media` 断点错配与暗色硬编码问题**：
   - `Stats`、`Workspace`、`Settings`、`ContextDebug`、`Todos`、`Projects`、`WorkHome`、`Knowledge`、`Analyze`、`ArticleDetail`、`ExtractStep`、`BrowserTabPane` 多处使用视口 `@media` 而非针对 `.dash-win__pane` 的 `@container`，在默认 60% 宽度的内部窗口内挤压错位；
   - 存在若干严重暗色/对比度 P0 缺陷：`.ui-btn--danger:hover` 对比度仅 ~1.1:1、群聊停止按钮暗色白字配粉底（1.77:1）、`SnapshotReader` iframe 硬编码纯白背景、`WorkspaceBindDialog` 使用未定义类 `bg-surface` 导致弹窗背景完全透明、`ArticleDetail` TOC 在宽屏飞出内部窗口之外。

---

## 二、全面问题清单（按严重程度分级）

### P0 — 严重视觉 / 对比度 / 功能性界面缺陷

| 编号 | 模块与位置 | 缺陷描述 | 修复方向 |
| --- | --- | --- | --- |
| UI1-01 | `components/rukkshAppearance.css:28-64` | `.rukksh-surface` 将 `--c-accent` 映射为蓝色 `--sl-link` 而 `--c-accent-soft` 为淡绿色，且漏映射 `--c-accent-fg`/`--c-accent-hover`/`--c-ok`/`--c-warn`/`--c-hint`/`--c-surface-container-*`，导致多处蓝绿撞色与旧主题色渗漏 | 补全明暗双套 `--c-*` 语义映射，统一 `--c-accent` 指向 `--sl-accent`，新增实底危险色 `--sl-danger-solid` 与统一阴影层级令牌 |
| UI1-02 | `index.css:326-334` | `.ui-btn--danger:hover` 将背景切到 `--c-danger-soft` 却未切换文字色，导致浅色白字配浅粉（~1.1:1）、暗色炭黑字配深红（~1.2:1），悬浮后几乎不可见 | 全局修复 `.ui-btn--danger:hover` 文字色回退到 `var(--c-danger)`，在 `.rukksh-surface` 中统一高对比危险按钮 |
| UI1-03 | `pages/agent/groupPane.css:529-532` | 群聊停止按钮 `.sl-group__stop-btn` 在暗色模式使用浅粉 `--sl-danger`（`#ffb4ab`）配纯白字，对比度仅 **1.77:1** | 改用 `--sl-danger-solid` / `--sl-on-danger` 高对比实底红 |
| UI1-04 | `pages/Projects.tsx:394` | `WorkspaceBindDialog` 使用了不存在的 Tailwind 类 `bg-surface`，弹窗背景**完全透明**，且缺少 Esc 关闭与原生控件未美化 | 重构为标准 `.rukksh-surface` 弹窗（`var(--sl-panel)` + 柔焦遮罩 + Esc 关闭 + `<Select>` + 语义错误条） |
| UI1-05 | `App.tsx:426`, `DashboardWindow.tsx:541`, `Analyze.tsx`, `SideDrawer.tsx` | 窗口/应用边界缺少 `PortalAppearanceContext` 且 `kn-surface` 从未挂载，导致 `Analyze`/`ExtractStep`/`EnhanceStep` 的 `FloatWindow` 内按钮/输入框变量失效，且多页 `Select`/`Toast`/`SideDrawer` 退回外部主题 | 在 `App`、`DashboardWindow` 提供 `rukksh-surface`，在知识分析页提供 `rukksh-surface kn-surface`，接入 `SideDrawer` |
| UI1-06 | `components/SnapshotReader.tsx:4-16` | `<iframe srcDoc>` 硬编码纯白背景与亮色色板，暗色模式下出现刺眼纯白矩形 | 监听 `data-scheme` 注入明暗自适应 CSS 变量样式表，移除 `bg-white` |
| UI1-07 | `pages/ArticleDetail.tsx:153-174`, `pages/knowledge.css:647-657` | ① `>= 1536px` 屏幕下目录 `.kn-article__toc` 采用视口 `position: fixed` 直接飞出 `InternalWindow` 左侧边界；② 加载失败时关闭 Error Toast 会陷入无法关闭的死循环且无重试按钮 | 改为 `@container` 内的 `sticky` 布局；用标准错误卡+重试按钮替代循环 Toast；为 GFM 表格增加横向滚动容器 |
| UI1-08 | `pages/agent/agent.css:183,266` | 底部「回到底部」悬浮钮（`bottom: 140px`）与聊天 Toast（`bottom: 150px`）硬编码偏移，多行输入或带附件时直接遮挡输入框 | 将回到底部按钮与提示条相对 `.sl-chat__composearea` 上缘定位，并区分成功/失败视觉态 |

### P1 — 系统级控件割裂、布局错位与交互一致性缺陷

| 编号 | 模块与位置 | 缺陷描述 | 修复方向 |
| --- | --- | --- | --- |
| UI1-09 | `components/Select.tsx`, `selectModel.ts` + 全站 14 文件共 **20 处 `<select>`** | 全站 20 处仍弹出浏览器原生下拉框；共享 `<Select>` 缺少暗色抬升层次、入场动效、占位态灰字、搜索图标与清空键、`<dialog>` 顶层 portal 兼容、滚出面板自动关闭、键盘首字跳转及紧凑工具栏尺寸 | 全面打磨 `Select`（新增 `select.css`、暗色浮层质感、无冲突翻转动画、`dialog[open]` portal 适配、滚动裁剪关闭、搜索清除与 description 过滤、类型前缀跳转、多档紧凑尺寸），替换全站全部 **20 处**原生 `<select>` 达成全站零原生下拉框 |
| UI1-10 | `Settings.tsx`, `agent/AgentDetail.tsx`, `PromptsPanel.tsx`, `Analyze.tsx`, `Snapshots.tsx`, `MemoryWorkbench.tsx` | 活跃页面残留 **13 处 `window.confirm()`** 与 **2 处 `window.prompt()`**，弹系统原生对话框打断暗色与桌面壳体验 | 将 `ConfirmDialog` 提升为自包含共享组件 `components/ConfirmDialog.tsx` + `useConfirmDialog`，替换全部确认弹窗，并将 `MemoryWorkbench` 两次 `window.prompt` 升级为内置共享弹窗 |
| UI1-11 | `AgentHome.tsx`, `ComfyUiPanel.tsx`, `ExtractStep.tsx`, `Projects.tsx`, `GroupConfigModal.tsx`, `AutonomyPanel.tsx`, `SessionPanel.tsx`, `CodingStudio.tsx`, `Settings.tsx`, `PriceEditor.tsx` | 原生复选框/单选框漏配 `accent-color` 呈系统蓝；首页顶栏「临时」直接裸放原生复选框；`ComfyUiPanel` 暴露原生文件上传按钮；`ExtractStep` 复选框仅 `12×12px`；`PriceEditor` 0.00000001 步进微调按钮杂乱 | 全局统一 `.rukksh-surface` 控件 `accent-color: var(--sl-accent)`；首页「临时」升级为胶囊切换按钮；`ComfyUiPanel` 升级为可视化上传按钮；修正 `ExtractStep` 复选框尺寸与 `PriceEditor` 数字微调器 |
| UI1-12 | `Dashboard.tsx`, `dashboard.css`, `MemoryFilters.tsx`, `MemoryHome.tsx` | `Dashboard` 搜索框同时出现自定义 `×` 与 WebKit 原生蓝色 `×` 两个清除按钮 | 在 `.rukksh-surface` 全局隐藏 `::-webkit-search-cancel-button` |
| UI1-13 | `agent/ComposerModelPicker.tsx`, `composerModelPicker.css`, `agent.css` | 模型选择器使用独立暖灰硬编码色板与暗色炭黑割裂；浅色刻度点发暗；固定 `97px` 高度易裁切；居中定位在窄屏溢出右边缘；展开时切换文案导致工具栏水平跳动 | 全面绑定 `--sl-*` 令牌、使用 `var(--sl-on-accent)` 刻度点、改 `min-height` 与右对齐锚定、稳定触发钮文本 |
| UI1-14 | `agent/AutonomyPanel.tsx`, `agent/agentDetail.css`, `agent/SessionPanel.tsx`, `agent/GroupConfigModal.tsx`, `agent/AgentDetail.tsx` | `AutonomyPanel` 双重内边距、数字输入框常驻灰底、停用按钮因全局 `margin-right: auto` 高度错位、缺空态与滚动代码块；`SessionPanel` 拖选文本松手误关弹窗；`GroupConfigModal` 缺关闭按钮；暗色 `.ad-segments` 选中态几乎不可辨 | 统一对话框关闭交互与遮罩；修复 `AutonomyPanel` 卡片层次、按钮对齐与代码块样式；增强暗色分段器对比度 |
| UI1-15 | `agent/AgentHome.tsx`, `agent.css`, `homeCreateDialog.css`, `groupPane.css`, `homeSearch.css`, `agentSidebar.css`, `ChatMarkdown.tsx`, `UserQuestionCard.tsx` | 助手消息下方操作栏分成两行堆叠；首页顶栏对称三列在中等宽度挤压标题；新建弹窗提交按钮悬浮失效；群设置成员/路由卡无悬浮反馈；搜索框无 `:focus-within`；侧栏徽标激活描边穿帮；`ChatMarkdown` 无语言围栏代码块误套行内圆角底且表格无横向滚动；`UserQuestionCard` 双重焦点环 | 合并单行消息操作栏、优化顶栏栅格与悬浮/焦点态、修复 `ChatMarkdown` 代码块与表格滚动、修正双重焦点环 |
| UI1-16 | `stats.css`, `workspacePage.css`, `settings.css`, `SettingsTabs.tsx`, `contextDebug.css`, `debugAssembly.css`, `debugRecords.css`, `todo.css`, `projects.css`, `workHome.css`, `projectPicker.css`, `knowledge.css`, `foundation.css`, `browserTabPane.css`, `dashboard.css`, `Analyze.tsx`, `MemoryWorkbench.tsx` | 60%×80% `InternalWindow` 内大量模块沿用视口 `@media` 导致桌面默认窗口下严重挤压；`Analyze` 分块表 `min-w-[980px]` 必然溢出；`SettingsTabs` `closest('main')` 切页不回顶；`MemoryWorkbench` 窄容器下泳道被压扁；`MemoryInspector` Esc 误关抽屉；`CreateEntityModal` 挂 body 丢失禁用/悬浮态 | 全面切换为 `@container` 断点适配 60%×80% 内部窗口；修复分块表溢出、`SettingsTabs` 回顶、`MemoryWorkbench` 窄屏换行、`MemoryInspector` Esc 守卫及 `CreateEntityModal` 独立按钮态 |
| UI1-17 | `workspacePage.css`, `Projects.tsx:300`, `settings.css`, `DeepSeekWebPanel.tsx`, `BrowserWorkspace.tsx`, `SnapshotRename.tsx`, `SnapshotImageExport.tsx`, `ProjectDialog.tsx`, `TtsPanel.tsx`, `Articles.tsx`, `Import.tsx`, `Snapshots.tsx` | Workspace 暗色硬编码 GitHub 蓝绿脱离青柠炭黑体系；`Projects` 漏写 `.work-projects__glyph` 导致图标失形；`settings.css` 压扁 `.ui-btn--sm`/`.ui-btn--quiet`；多处硬编码 `text-red-500`；`Snapshots` 子组件与 `.kn-*` 割裂；知识子页缺标题且重复显示返回链接；`TtsPanel` 窄屏硬编码 2 列 | 统一 Workspace 暗色青柠令牌与语义错误色；修复图标类与设置按钮层级；统一 `Snapshots` 视觉令牌；补全知识子页标题并隐藏窗口内重复返回链；修复窄屏 2 列挤压 |

### P2 — 细节打磨、暗色层次、滚动条与清理

| 编号 | 模块与位置 | 缺陷描述 | 修复方向 |
| --- | --- | --- | --- |
| UI1-18 | `Toast.tsx`, `ChatNotifier.tsx`, `agentSidebar.css`, `memory.css`, `memoryGalaxy.css`, `studio.css`, `FloatWindow.tsx` | `Toast` 与侧栏账户面板缺少投影；多处浮层在暗色模式下投影几乎不可见；`ChatNotifier` 缺焦点环且易盖住侧栏；`LoadState` 骨架静止无流光 | 接入 `--sl-shadow-popover`/`--sl-shadow-modal` 暗色层次投影与细亮描边；`Toast`/`ChatNotifier` 补齐焦点态与安全宽度；`LoadState` 补齐流光骨架动效 |
| UI1-19 | `BrowserTabPane.tsx`, `browserTabPane.css`, `internalWindow.css`, `TerminalSession.tsx`, `TodoEditor.tsx`, `PromptsPanel.tsx` | 随行浏览器 AI 回复纯文本展示未渲染 Markdown 且暗色视口底白闪；移动端 `InternalWindow` 隐藏最大化钮后留下孤立竖线；终端字体跳过 macOS 等宽字体；`PromptsPanel` 菜单删除项非红色且背景缺抬升；溢出容器漏挂 `scrollbar-slim` | 随行回复改用 `ChatMarkdown` 与 `--sl-panel` 底；清理移动端孤立分隔线；优化等宽字体栈与菜单危险态；关键溢出容器补齐 `scrollbar-slim` |

---

## 三、本轮整改落地结果

### 3.1 共享设计令牌与浮层基座（UI1-01 / UI1-02 / UI1-05 / UI1-11 / UI1-12 / UI1-18）
- `frontend/src/main.tsx` 全局引入 `rukkshAppearance.css`，在 `App.tsx` 与 `DashboardWindow.tsx` 边界提供默认 `PortalAppearanceContext("rukksh-surface")`，并在 `Analyze.tsx` 提供 `rukksh-surface kn-surface`，确保挂载到 `document.body` 的浮层与抽屉完整继承明暗令牌。
- `frontend/src/components/rukkshAppearance.css` 补全明暗双套 `--c-*` 语义映射（将 `--c-accent` 统一至 `--sl-accent` 消除蓝绿撞色，补齐 `--c-accent-hover`、`--c-accent-fg`、`--c-hint`、`--c-ok*`、`--c-warn*`、`--c-info`、`--c-mark`、`--c-entity-1..4`、`--c-surface-container-*`），新增 `--sl-danger-solid` / `--sl-on-danger` 与三档层次阴影 `--sl-shadow-sm` / `--sl-shadow-popover` / `--sl-shadow-modal`；全局设置 `accent-color: var(--sl-accent)` 并隐藏 `::-webkit-search-cancel-button`（根治 Dashboard 搜索框双 `×`）。
- `frontend/src/index.css` 修复 `.ui-btn--danger:hover` 对比度失效缺陷；`frontend/src/foundation.css` 为 `.load-state__skeleton` 增加流光动效并打磨 `.side-drawer` 与 `.extract-columns` 容器响应；`FloatWindow`、`SideDrawer`、`Toast`、`ChatNotifier` 统一层次投影、焦点环与安全层级。

### 3.2 定制 `<Select>` 升级与全站零原生下拉框（UI1-09）
- 升级 `components/Select.tsx` + `components/selectModel.ts` + `foundation.css`（`.sl-select*` 样式集中在 `foundation.css`，保持 `npm run test:memory` Node CJS 单测无 `.css` 导入兼容）：
  - 支持原生 `<dialog open>` 顶层 portal（解决 `SessionPanel`、`GroupConfigModal`、`AgentDetail` 资料弹窗等被顶层裁切/遮挡问题）；
  - 滚动祖先移出视口自动收起、支持 `bottom` 基准向上展开与 `130ms` 轻快弹入动效；
  - 新增 `xs` / `sm` / `compact` / `md` 四档尺寸、`default` / `subtle` / `ghost` 三种外观、`align: 'start' | 'end'`、`menuMinWidth`、搜索图标与清空按钮、`description` 联合检索、非搜索态键盘首字跳转与可选分组标题；
  - 修正 5 处历史局部样式（`settings.css`、`todo.css`、`workspacePage.css`、`stats.css`、`contextDebug.css`）对 `[aria-selected='true']` 绿底高亮的覆盖，实现全站统一的薄荷绿/荧光青柠选中质感。
- 全站 **14 个文件共 20 处原生 `<select>` 全部替换完毕**（`grep -rn "<select\b" frontend/src/` 结果为 **0 处**）：
  - 首页与智能体：`GroupChatPane`（发言调度策略，带中文描述）、`GroupConfigModal`（2 处）、`SessionPanel`（3 处）、`ComposerEmojiPicker`（表情分类）、`AgentDetail`（模型选择，带品牌图标与模型 ID 描述）；
  - 知识与记忆：`Graph`（2 处）、`GraphInspector`（关系谓词）、`MemoryPage`（2 处）；
  - 工作、设置与调试：`Projects`（状态、分类、工作空间 3 处）、`DeploymentPanels`、`SettingsTabs`（移动端分类）、`DebugRecords`、`JsonViewer`。

### 3.3 共享 `ConfirmDialog` 与零活跃页面原生弹窗（UI1-10）
- 将 `ConfirmDialog` 提升为自包含共享原语（`components/ConfirmDialog.tsx`、`confirmDialog.css`、`useConfirmDialog.tsx`），提供柔焦遮罩、危险实底红按钮、`children` 槽位与异步 `confirm()` 钩子。
- 替换全部 **13 处活跃页面 `window.confirm()`**（`Settings`、`agent/AgentDetail`、`PromptsPanel`、`Analyze`、`Snapshots`、`MemoryWorkbench`）与 **2 处 `window.prompt()`**（`MemoryWorkbench` 升级为内置 `<Select>` 共享授权弹窗）。

### 3.4 各模块 P0/P1/P2 视觉与容器响应修复（UI1-03 / UI1-04 / UI1-06~08 / UI1-13~19）
- **首页与智能体**：顶栏「临时」升级为胶囊切换按钮（保留无障碍 checkbox 与 Playwright 交互）；合并助手消息操作栏为单行；回到底部按钮与提示条相对输入区定位不再遮挡多行输入；`groupPane.css` 修复暗色停止按钮对比度；`ComposerModelPicker` 全面绑定 `--sl-*` 令牌、右对齐锚定并消除展开文案跳动；`ProfileDialog` 修复关闭钮右对齐与遮罩点击关闭；`SessionPanel` 增加拖选防误关；`AutonomyPanel` 修复双重内边距、数字框底色、按钮高度错位与代码块；`ChatMarkdown` 修复无语言代码块圆角误判与表格滚动。
- **知识库、图谱与快照**：`SnapshotReader` 监听 `data-scheme` 注入明暗自适应 `<iframe srcDoc>` 样式；`SnapshotRename` 修正「改名」按钮在 `.kn-stack` 下的全宽拉伸；`ArticleDetail` 修复错误 Toast 死循环、TOC 改为 `@container` 粘性网格布局并隐藏窗口内重复返回链；`Analyze` / `ExtractStep` / `BrowserWorkspace` / `Articles` / `Import` / `Snapshots` 清理硬编码红黄白字、增大复选框、隐藏空态分页并补全页头。
- **工作、设置、统计、调试与随行浏览器**：`Projects` 中 `WorkspaceBindDialog` 改为 `createPortal` + 柔焦遮罩 + 实体 `--sl-panel` 背景与 Esc 关闭，并修正 `.work-projects__glyph`；`Workspace` 暗色统一至青柠炭黑体系；`BrowserTabPane` 随行 AI 回复接入 `ChatMarkdown`；`internalWindow.css` 清理窄屏孤立分隔线；`ComfyUiPanel` 美化文件上传按钮；`TtsPanel` / `DeepSeekWebPanel` / `TerminalSession` / `TodoEditor` / `PromptsPanel` / `stats.css` 逐一修补并全面将内部窗口页断点切换为 `@container`。

---

## 四、验证与实机截图验收记录

1. **构建与静态检查**：
   - `cd frontend && npm run build`（`tsc -b && vite build`）：**通过（0 错误，447ms）**；
   - `npx oxlint --deny-warnings` 核查核心新增/重写文件（`Select.tsx`、`selectModel.ts`、`ConfirmDialog.tsx`、`useConfirmDialog.tsx`、`SnapshotReader.tsx`、`SettingsTabs.tsx`）：**0 警告、0 错误**；
   - 全仓库 `npm run lint`：**0 错误**（全量既有警告由 156 条降至 151 条）。
2. **前端单测**：
   - `node --test tests/*.test.mjs tests/settled-chat.test.cjs tests/user-question.test.cjs`：**83/83 通过**；
   - `npm run test:memory`：**15/15 通过**；合计 **98/98 全部通过**。
3. **Headless Chrome 端到端与视觉截图验收（18 组回归全部通过）**：
   - 新增专项视觉回归 `frontend/tests/ui-review-round1-browser-check.mjs`（`npm run test:ui-round1:browser`），覆盖 Light / Dark 双主题与 390px 窄屏共 13 张关键界面截图（输出至 `backend/target/ui-review-round1/`），实机审图并二次修正了 4 处细节（`ProfileDialog` 关闭按钮靠右对齐、`WorkspaceBindDialog` 遮罩透明柔焦、`Select` 在历史 popover 内的统一绿底选中态、`SnapshotRename` 按钮紧凑宽度）；
   - 同步验证 17 组既有 Chrome 回归全部通过：`dashboard-window`、`home-navigation`（6 组主题变体）、`history-clear`、`conversation`、`composer-model-picker`、`knowledge-graph`、`memory-galaxy`、`settings-tabs`、`agent-capabilities`、`google-ai-model`、`stats`、`workspace-shell`、`chat-markdown`、`user-question`、`deepseek-web`、`deepseek-balance`、`graph`。

---

## 五、后续第二轮 UI Review 建议清单

1. **自定义日期 / 月份选择器**：替换用量统计、待办编辑等页面残留的浏览器原生 `<input type="date">` / `<input type="month">`，彻底消除不同操作系统日历弹层割裂。
2. **媒体与主题配置次级交互统一**：为 `ComfyUiPanel` / `TtsPanel` 的配置删除接入 `useConfirmDialog`；逐步下线未路由的遗留 `pages/AgentDetail.tsx` 与旧主题面板内残余 `window.confirm`。
3. **表单控件体系化与动效微调**：考虑将分散的开关（Switch）、标签页（Tabs）和空态卡（EmptyState）收敛至共享原语，并对知识库/项目/统计等子页做进一步的排版留白与微交互打磨。
