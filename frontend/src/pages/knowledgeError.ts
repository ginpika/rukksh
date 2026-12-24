import { loginUrlOf } from '../api/client'

export function knowledgeError(reason: unknown): string | null {
  const login = loginUrlOf(reason)
  if (login) {
    window.location.assign(login)
    return null
  }
  return reason instanceof Error ? reason.message : String(reason)
}
