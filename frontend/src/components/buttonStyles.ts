/** 描边按钮（登出 / 面板次级主行动）；可指定圆角 */
export const btnOutline = (radius: string = '') => `ui-btn ui-btn--outline${radius ? ` ${radius}` : ''}`

/** 主行动按钮（保存 / 搜索）；可指定圆角 */
export const btnPrimary = (radius: string = '') => `ui-btn ui-btn--primary${radius ? ` ${radius}` : ''}`

/** 安静按钮（低优先级动作）；可指定圆角 */
export const btnQuiet = (radius: string = '') => `ui-btn ui-btn--quiet${radius ? ` ${radius}` : ''}`

/** 破坏性动作；可指定圆角 */
export const btnDanger = (radius: string = '') => `ui-btn ui-btn--danger${radius ? ` ${radius}` : ''}`

/** 表格操作列小动作钮（Analyze 系列共用）；圆角走 --ui-r-btn-sm 控件刻度 */
export const miniBtn = 'ui-btn ui-btn--quiet ui-btn--sm'
