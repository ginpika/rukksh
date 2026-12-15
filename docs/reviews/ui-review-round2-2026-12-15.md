# 第二轮 UI Review 报告（日期/时间定制控件、暗色质感精修、开关统一与细节打磨）

- 日期：2026-12-15
- 审查范围：`frontend/src` 全站页面、浮层、表单控件、主题面板与样式表（承接第一轮零原生 `<select>` 与令牌桥接成果，深入排查剩余浏览器原生控件、暗色悬浮反转、安全确认缺失、容器响应式及微交互细节）
- 审查方式：两路深度源码静态审计（覆盖工作台/统计/工作空间/IDE/系统/搜索 与 记忆/知识库/图谱/智能体/媒体设置/主题面板）+ 60%×80% Dashboard 内部窗口下 12 页 Light/Dark 实机渲染截图核验

---

## 一、核心诊断（第二轮发现的系统性问题）

第一轮 UI Review 已清零全站 20 处原生 `<select>` 与 15 处活跃 `window.confirm`/`prompt`，补全了 `.rukksh-surface` 令牌体系并取消了输入框内描边。进入第二轮深度审图与代码排查后，我们发现了 **5 类深层 UI 体验与质感缺陷**：

1. **全站残留 10 处浏览器原生日期/月份/日期时间输入（`date` / `month` / `datetime-local`）与 2 处原生取色框**：
   - 分布在用量统计（`Stats`、`PriceEditor`）、项目待办（`Todos`、`TodoEditor`、`FocusEditor`）及记忆工作台（`MemoryWorkbench`），点击后会弹出割裂的操作系统日历面板，且原生日历图标与定制 `<Select>` 并排时视觉落差明显。
   - 主题面板中仍有 2 处裸露的 `<input type="color">` 原生色块。
2. **暗色模式大面积「悬浮变暗（Hover Inversion）」与色相/对比度冲突**：
   - 暗色模式下 `--sl-panel`（`#191c1e`）亮于 `--sl-side`（`#151819`），全站多达 **12 个样式表**在卡片/列表行/按钮的 `:hover` 上误用 `--sl-side`，导致鼠标移入后反而「沉下去变暗」（甚至在 `--sl-side` 底上零变化），而非柔和提亮至 `--sl-hover`（`#24292b`）。
   - 同时存在：`.workspace-popover` 暗色青柠底配纯白字（~1.1:1 不可读）、智能体名册暗色实心角色徽标低对比度、`BrowserTabPane` 暗色视口 `#fff` 白闪、`.kn-tab` 暗色选中态几乎不可辨、`.mem-switch` 暗色切换 2px 抖动、待办/工作空间浅色下蓝色激活态与森林绿主色割裂等问题。
3. **残余 `window.confirm()`、缺少破坏性确认、以及 `InternalWindow` Esc 碰撞**：
   - 主题面板（`ThemePanel`、`EndfieldThemePanel`）仍有 2 处活跃 `window.confirm()`；`ComfyUiPanel`、`TtsPanel`、`AutonomyPanel`、`AgentBackground`、`MemoryWorkbench` 多处高危删除/清空/拒绝操作零二次确认；`FocusEditor`、`PriceEditor`、`Workspace` 删除仍使用不统一的内联二次点击或无遮罩悬浮窗；已弃用的 `pages/AgentDetail.tsx`、`agent/confirmDialog.css`、`PropsEditor.tsx` 构成死代码噪音。
   - `InternalWindow.hasActiveInnerOverlay()` 漏检 `[role="dialog"][aria-modal="true"]`（`WorkspaceBindDialog`）、`[role="alertdialog"]` 与 `.cb-log-popover`，导致在这些子弹窗内按 `Esc` 直接关闭整个 Dashboard 窗口。
4. **布尔开关碎片化与折叠面板丢失指示箭头**：
   - 全站存在 4 套不统一的自定义开关实现，同时 `DeploymentPanels`、`DeepSeekWebPanel`、`GroupConfigModal`、`SessionPanel`、`AutonomyPanel` 等处仍裸露原生复选框；
   - `Coding` 的 3 处 `<details>/<summary>` 因设置 `display: flex` 导致浏览器原生折叠箭头完全消失，用户无法感知可展开/收起。
5. **跨页面细节打磨缺口**：
   - 全局隐藏 `::-webkit-search-cancel-button` 后，`HomeSearch`、`Projects`、`Workspace`、`Search` 缺少一键清除按钮；
   - `AgentBackground`（`ResultDetail`）、`Workspace`（`LocalCommand`）、`Coding`、`HomeSearch` 错误条与 Markdown 未做视觉排版；404 页面无返回入口；多处滚动容器漏挂 `scrollbar-slim`；多处局部样式仍残留刺眼的蓝色/绿色外框 focus 光晕。

---

## 二、第二轮问题清单（按严重程度分级）

### P0 — 交互阻断、暗色对比度故障与高危操作缺口

| 编号 | 模块与位置 | 缺陷描述 | 修复方向 |
| --- | --- | --- | --- |
| UI2-01 | `components/InternalWindow.tsx:28-34`, `Projects.tsx:392`, `BrowserTabPane.tsx:726`, `CodingStudio.tsx:238`, `PromptsPanel.tsx:452`, `CreateEntityModal.tsx:55` | ① `InternalWindow` Esc 守卫漏检 `WorkspaceBindDialog`、`alertdialog`、`.cb-log-popover` 与自定义日期弹层，按 Esc 误关整个 Dashboard；② `PromptsPanel` 省略菜单触发弹窗后不自动关闭，且重命名缺 IME 守卫；③ `CreateEntityModal` 缺拖选防误关与保存锁 | 补全 `hasActiveInnerOverlay()`；为 `.cb-log-popover` 增加 Esc/点击外部关闭；`WorkspaceBindDialog` 与 `CodingStudio` 拦截 Esc 并为后者补遮罩点击关闭与柔焦；修复菜单收起、IME 守卫与拖选防误关 |
| UI2-02 | `workspacePage.css:376`, `multiAgent.css` / `MultiAgent.tsx`, `browserTabPane.css:589`, `knowledge.css:455`, `memory.css:38`, `settings.css:409` | ① `.workspace-popover` 暗色硬编码 `--c-primary-fg: #fff` 配青柠底（~1.1:1）；② 智能体名册暗色实心角色徽标低对比度且「工作中」无视觉标识；③ 随行浏览器 `.cb-viewport` 硬编码 `#fff` 暗色白闪；④ `.kn-tab` 暗色激活态近乎不可见；⑤ `.mem-switch` 暗色切换 2px 高度抖动；⑥ `Settings` 重置弹窗主危险钮被覆盖成幽灵轮廓 | 全面绑定 `--sl-on-accent`；名册角色徽标改柔和半透明染色胶囊+清晰前景与「工作中」状态点；视口改 `var(--sl-panel)`；补齐 `.kn-tab` 暗色激活态与 `.mem-switch` 透明底框；区分内联与主弹窗危险钮 |
| UI2-03 | `dashboard.css`, `workspaceDialog.css`, `workspaceFiles.css`, `workspaceTools.css`, `studio.css`, `contextDebug.css`, `debugRecords.css`, `homeSearch.css`, `knowledge.css`, `multiAgent.css`, `agentDetail.css`, `settings.css`（12 文件） | 暗色模式下悬停将 `--sl-panel`（`#191c1e`）切换为更暗的 `--sl-side`（`#151819`），产生「悬浮变暗」反转或在 `--sl-side` 底上完全无反馈 | 全站统一可交互卡片/行/按钮悬停态为 `var(--sl-hover)`，选中模式卡改用柔和 `--sl-accent-soft` 混色 |
| UI2-04 | `coding/studio.css:135,145,155,292` 及全站 `<details>/<summary>` | `Coding` 3 处 `<summary>` 因 `display: flex` 丢失折叠三角图标；工具事件折叠行在 WebKit 上出现双箭头 | 在 `foundation.css` 定义统一 `.sl-disclosure` 折叠头样式并在 Coding / Stats / Todos / Workspace 统一消除双箭头、补齐清晰旋转 chevron |
| UI2-05 | `ThemePanel.tsx:345`, `EndfieldThemePanel.tsx:419`, `ComfyUiPanel.tsx`, `TtsPanel.tsx`, `AutonomyPanel.tsx`, `AgentBackground.tsx`, `MemoryWorkbench.tsx`, `FocusEditor.tsx`, `PriceEditor.tsx`, `Workspace.tsx`, `pages/AgentDetail.tsx` | 主题面板残留 2 处 `window.confirm`；媒体/自主原则/召回留痕/记忆工作台高危删除/清空/拒绝无二次确认；专注/价格/工作空间删除样式割裂；死文件 `pages/AgentDetail.tsx`、`agent/confirmDialog.css`、`PropsEditor.tsx` 残留 | 清理 3 份死代码文件；全站接入 `useConfirmDialog()` 实现零 `window.confirm` 与一致的高危操作二次确认（保留 `stats-browser-check` 确认按钮文案兼容） |

### P1 — 定制日期/时间控件、共享开关、聚焦克制与视觉统一

| 编号 | 模块与位置 | 缺陷描述 | 修复方向 |
| --- | --- | --- | --- |
| UI2-06 | 新增 `components/DatePicker.tsx` + `datePickerModel.ts` + 全站 6 文件共 **10 处** `date`/`month`/`datetime-local` | `Stats`（2）、`PriceEditor`（1）、`Todos`（2）、`TodoEditor`（2）、`FocusEditor`（2）、`MemoryWorkbench`（1）仍弹出浏览器原生丑陋日历与黑色默认图标 | 构建与 `<Select>` 同源美学的定制 `DatePicker`、`MonthPicker`、`DateTimePicker`（保留真实可编辑文本输入兼容键盘与 `.fill()`，支持 `<dialog open>` portal、`min`/`max`、今天/本月/此刻/清除、明暗自适应与零内描边），替换全站全部 10 处 |
| UI2-07 | 新增 `components/Switch.tsx` + `Settings` / `DeploymentPanels` / `DeepSeekWebPanel` / `GroupConfigModal` / `SessionPanel` / `AutonomyPanel` / `AgentBackground` / `BrowserWorkspace` | 4 套碎片化开关并存且大量重要设置项仍用裸复选框；`BrowserWorkspace` 3 项媒体勾选框呈默认 `<fieldset>` 风格 | 抽离共享平滑动效 `<Switch>` 组件统一接入 7 处布尔开关；将 `BrowserWorkspace` 媒体选项改造成清爽的图标胶囊切换组 |
| UI2-08 | `browserTabPane.css`, `workspacePage.css`, `workspaceFiles.css`, `workspaceTools.css`, `projectPicker.css`, `studio.css`, `BrowserWorkspace.tsx`, `homeSearch.css` | 多处遗留 2–3px 刺眼蓝/绿焦点光晕环或粗外框，违背统一克制聚焦规范；`HomeSearch` 过度屏蔽结果链 `:focus-visible` | 清除全部文本输入框/搜索壳的外加光晕环与蓝色覆盖，统一回归 `--sl-focus-line` 细腻边框变化并恢复结果项键盘焦点可见性 |
| UI2-09 | `ThemePanel.tsx`, `EndfieldThemePanel.tsx`, `todo.css`, `workspaceDialog.css`, `TimeAllocation.tsx`, `ExtractStep.tsx`, `contextDebug.css`, `dashboardWindow.css` | 主题面板裸露原生 `<input type="color">`；待办与工作空间浅色激活态蓝绿割裂；时间分配图硬编码浅色色板在暗色发灰；若干硬编码色值与阴影 | 将主题面板取色器封装为圆润色点控件；浅色激活态统一 `--sl-accent`；为 `TimeAllocation` 补暗色感知 CSS 变量色板；清理剩余硬编码色与阴影 |
| UI2-10 | `AgentBackground.tsx` (`ResultDetail`), `Workspace.tsx` (`LocalCommand`), `CodingStudio.tsx`, `HomeSearch.tsx`, `WebSearchResults.tsx`, `App.tsx` (404) | 运行详情 Markdown 未排版、分段标签生硬、错误条呈灰字；工作空间/编程/搜索错误提示弱化；404 页面光秃无入口 | 接入 `ChatMarkdown` 与柔和分段胶囊；全站统一 `--sl-danger-soft`/`--sl-danger` 错误条；美化 404 空态页并提供「返回首页 / 打开 Dashboard」按钮 |

### P2 — 跨模块排版、表格、清除按钮、滚动条与微交互精修

| 编号 | 模块与位置 | 缺陷描述 | 修复方向 |
| --- | --- | --- | --- |
| UI2-11 | `HomeSearch.tsx`, `Projects.tsx`, `Workspace.tsx`, `Search.tsx`, `ResultCard.tsx` | 隐藏 WebKit 原生搜索 `×` 后这 4 处搜索框无法一键清空；`Search.tsx` 空态错用未提交草稿且内边距堆叠 | 统一补齐搜索清空按钮；修复 `Search.tsx` 空态引用与内边距；微调 `<mark>` 圆角高亮 |
| UI2-12 | `comfyui.css`, `deepseekWeb.css`, `TtsPanel.tsx`, `BrowserWorkspace.tsx`, `SnapshotRename.tsx`, `SnapshotImageExport.tsx`, `AutonomyPanel.tsx`, `PromptsPanel.tsx`, `MemoryWorkbench.tsx`, `knowledgeGraph.css`, `memoryGalaxy.css` | `ComfyUI`/`DeepSeekWeb` 字号偏大（16px vs 设置页 14px）；`TtsPanel` 缺空态；快照子卡片暗色无背景抬升且多标签页激活态不可见；`AutonomyPanel` 预算输入复用指针手型且缺焦点态；`MemoryWorkbench` 共享需手输 UUID 且空态简陋；图谱窄屏筛选栏遗留旧 `select` 断点；星云/图谱粘性预览头缺底边线 | 统一字号与卡片表面；修复多浏览器标签激活态；分离 `AutonomyPanel` 表单项与单选卡；升级共享弹窗目标为可搜索 `<Select>`；补齐图谱窄屏 `.kg-bar-select` 布局与粘性头底线 |
| UI2-13 | `stats.css` / `Stats.tsx`, `todo.css`, `SystemPanel.tsx` / `systemPanel.css`, `studio.css` / `coding.css` / `CodingStudio.tsx`, `jsonViewer.css`, `debug*.css` | `Stats` 桌面输入框 16px 偏大、quiet 按钮实框、表格缺行悬停与状态徽标；`Todos` 标签页溢出露原生滚动条；`SystemPanel` 仍用 `@media` 且列表无面板背景；`Coding` 窄窗标签无底色与悬停；`JsonViewer` 字号不齐；残留死 `select` CSS | 精细化调整各页字号、表格悬停/状态徽标、`@container` 适配、工具快捷筛选、隐藏标签滚动条及清理死 CSS |
| UI2-14 | `AgentHome.tsx:1148`, `Toast.tsx`, `SideDrawer.tsx`, `GroupChatPane.tsx`, `MemoryInspector.tsx`, `HomeCreateDialog.tsx`, `GroupConfigModal.tsx`, 15 处滚动容器 | 历史面板运行脉动类名漏挂；关闭/折叠仍混用字符 `×`/`▸`/纯文字；部分弹窗未显式声明 `rukksh-surface`；15 处溢出容器缺 `scrollbar-slim`；多处按钮缺平滑过渡 | 补挂 `is-running` 脉动类；统一 Lucide 图标与 `130ms` 过渡；显式挂载 `rukksh-surface`；全面补齐 `scrollbar-slim` |

---

## 三、本轮整改落地记录

全部 14 项审查缺陷（`UI2-01` – `UI2-14`）已全量落地，核心交付如下：

1. **零原生日期/时间/月份输入（`UI2-06`）**：
   - 新增共享日期模型与定制组件 [`datePickerModel.ts`](file:///Users/yuzhou.jin/Documents/worktable/rukksh/frontend/src/components/datePickerModel.ts)、[`DatePicker.tsx`](file:///Users/yuzhou.jin/Documents/worktable/rukksh/frontend/src/components/DatePicker.tsx)（提供 `DatePicker`、`MonthPicker`、`DateTimePicker`）及对应样式 [`foundation.css`](file:///Users/yuzhou.jin/Documents/worktable/rukksh/frontend/src/foundation.css)。
   - 保留真实可编辑文本 `<input>` 以兼容键盘输入、`<label>` 绑定与自动化 `.fill()`；内置 `<dialog open>` 顶层 Portal、视口防裁剪翻转、月/年视图快切、`min`/`max` 边界约束、打开 `DateTimePicker` 时自动将已选时/分在列内居中、以及克制的零内描边聚焦态。
   - 全站替换 `Stats`（2 处）、`PriceEditor`（1 处）、`Todos`（2 处）、`TodoEditor`（2 处）、`FocusEditor`（2 处）、`MemoryWorkbench`（1 处）共计 **10 处**原生日期控件（全站 0 残留），并新增 5 项单元测试 [`date-picker.test.mjs`](file:///Users/yuzhou.jin/Documents/worktable/rukksh/frontend/tests/date-picker.test.mjs)。
2. **统一共享滑动开关与媒体选项胶囊（`UI2-07`）**：
   - 新增共享 [`Switch.tsx`](file:///Users/yuzhou.jin/Documents/worktable/rukksh/frontend/src/components/Switch.tsx)（底层保留真实 `<input type="checkbox">` 兼顾无障碍与既有测试，明暗双主题清晰滑块对比），统一接入 `Settings`（Rerank）、`DeploymentPanels`、`DeepSeekWebPanel`、`GroupConfigModal`、`SessionPanel`、`AutonomyPanel` 与 `AgentBackground`。
   - 将 `BrowserWorkspace` 的 3 项媒体复选框升级为清爽的图标胶囊切换组并修复多浏览器标签激活态与暗色卡片抬升。
3. **清零全站 `window.confirm`、补齐高危操作确认与清理死代码（`UI2-05`）**：
   - 删除 3 份零引用死代码文件（`pages/AgentDetail.tsx`、`pages/agent/confirmDialog.css`、`components/PropsEditor.tsx`）。
   - 替换 `ThemePanel` 与 `EndfieldThemePanel` 最后 2 处 `window.confirm()`（全站 0 残留）并封装 2 处原生 `<input type="color">` 为圆润取色块；为 `ComfyUiPanel`、`TtsPanel`、`AutonomyPanel`、`AgentBackground`、`MemoryWorkbench`、`PriceEditor`、`FocusEditor`、`Workspace` 统一接入 `useConfirmDialog()`（保留 `stats-browser-check` 的确认按钮文案兼容）。
4. **暗色模式「悬浮变暗」清零与核心对比度修复（`UI2-02`、`UI2-03`、`UI2-08`、`UI2-09`）**：
   - 治理 `dashboard.css`、`dashboardWindow.css`、`browserTabPane.css`、`workspacePage.css`、`workspaceDialog.css`、`workspaceFiles.css`、`workspaceTools.css`、`knowledge.css`、`multiAgent.css`、`agentDetail.css`、`settings.css`、`memory.css`、`memoryGalaxy.css`、`knowledgeGraph.css`、`stats.css`、`todo.css`、`systemPanel.css`、`workHome.css`、`projects.css`、`studio.css`、`projectPicker.css`、`contextDebug.css`、`debugRecords.css`、`debugAssembly.css`、`homeSearch.css`、`homeCreateDialog.css`、`groupPane.css` 等全量样式表。
   - 修复 `.workspace-popover` 暗色主按钮白字不可读、`MultiAgent` 暗色实心角色徽标低对比度（改半透明染色胶囊并补齐绿色工作状态点）、`BrowserTabPane` 暗色视口 `#fff` 白闪、`.kn-tab` 暗色激活态、`.mem-switch` 暗色 2px 抖动、`TimeAllocation` 暗色色板、`ExtractStep` 硬编码紫/蓝色、`contextDebug` 硬编码警示色，以及清除残留输入框外加聚焦光晕环。
5. **内部窗口 Esc 防穿透、折叠箭头、搜索清空、排版与微交互（`UI2-01`、`UI2-04`、`UI2-10`–`UI2-14`）**：
   - 扩展 `InternalWindow.hasActiveInnerOverlay()` 覆盖 `[role="dialog"][aria-modal="true"]`、`[role="alertdialog"]`、`.cb-log-popover` 与 `.sl-date__popover`；补全 `BrowserTabPane` 轨迹浮层、`WorkspaceBindDialog`、`CodingStudio`、`CreateEntityModal`、`PromptsPanel` 菜单与 IME 守卫。
   - 定义共享 `.sl-disclosure` 折叠头样式并统一替换 `Coding`、`Stats`、`PriceEditor`、`Workspace`、`AutonomyPanel`、`AgentBackground`、`BrowserWorkspace` 的折叠箭头与 `GroupChatPane` 的 Unicode 符号。
   - 补全 `HomeSearch`、`Search`、`Projects`、`Workspace`、`SystemPanel` 工具清单的搜索清空与筛选能力；升级 `AgentBackground` `ResultDetail` 为 `ChatMarkdown`；美化 `App.tsx` 404 空态页（含「返回首页 / 打开 Dashboard」按钮）；升级 `MemoryWorkbench` 共享目标为可搜索 `<Select>`；将 `Toast`、`SideDrawer`、`GroupChatPane`、`MemoryInspector` 文本关闭符号统一为 Lucide 图标，并补全历史运行脉动与全部溢出容器的 `scrollbar-slim`。

---

## 四、验证与实机截图验收

1. **静态零原生控件审计**：
   - `frontend/src` 内 `<select>`：**0 处**；`input[type="date"|"month"|"datetime-local"]`：**0 处**；`window.confirm` / `window.prompt`：**0 处**。
2. **构建、静态检查与前端单测**：
   - `npm run build`（`tsc -b && vite build`）：**0 错误**。
   - `npx oxlint --deny-warnings` 覆盖所有新增/核心组件（`DatePicker.tsx`、`datePickerModel.ts`、`Switch.tsx`、`InternalWindow.tsx`、`AgentPresence.tsx`）：**0 警告、0 错误**；全量 `npm run lint`：**0 错误**。
   - 全量前端单测：**107 / 107 全部通过**（`92` 项通用单测含新增 `date-picker.test.mjs` 5 项 + `15` 项 `test:memory`）。
3. **无头 Chrome 端到端与视觉回归（20 组通过）**：
   - 既活跃 19 组全部通过：`stats`、`ui-review-round1`、`dashboard-window`、`settings-tabs`、`deepseek-web`、`workspace-shell`、`home-navigation`（6 组主题）、`history-clear`、`conversation`、`composer-model-picker`、`knowledge-graph`、`memory-galaxy`、`agent-capabilities`、`google-ai-model`、`deepseek-balance`、`chat-markdown`、`user-question`、`graph`、`raw-context`。
   - 新增第二轮专项视觉与交互回归 [`ui-review-round2-browser-check.mjs`](file:///Users/yuzhou.jin/Documents/worktable/rukksh/frontend/tests/ui-review-round2-browser-check.mjs)（`npm run test:ui-round2:browser`），覆盖 Light / Dark / 390px 窄屏下的 `Stats` `DatePicker`、`Todos` `MonthPicker` / `DateTimePicker`、`Settings` `<Switch>` 与 ComfyUI 删除确认、`MultiAgent` 染色徽标与工作中指示点、`Workspace` 暗色主按钮对比度与删除 `ConfirmDialog`、`InternalWindow` 子弹窗 Esc 防穿透、`SystemPanel` 语义工具徽标与筛选及 404 空态页，输出 12 张实机截图至 `backend/target/ui-review-round2/` 并逐张审图验收（审图阶段顺手修复了 `DateTimePicker` 时/分列初开居中滚入与暗色 404 外框背景透色两处微瑕并二次复验通过）。
