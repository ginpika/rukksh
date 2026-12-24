type Opener = (sessionId: string) => void
/** 会话页注册的「打开某会话」入口（它没挂载时为 null） */
let opener: Opener | null = null
/** 会话页尚未挂载时先攒下要打开的会话，等它挂载后立刻兑现 */
let pending: string | null = null

/** 会话页挂载时注册入口、卸载时注销（注销时清空，避免指向已卸载组件的回调） */
export function registerChatOpener(fn: Opener | null): void {
  opener = fn
  if (fn && pending !== null) {
    const id = pending
    pending = null
    fn(id)
  }
}

/** 气泡被点击：会话页在就交给它打开；不在（用户停在别的页）就先攒着，
 *  路由切回首页后会话页挂载时自会来取 */
export function requestOpenSession(id: string): void {
  if (opener) opener(id)
  else pending = id
}
