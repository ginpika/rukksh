/** Decode UTF-8 characters for display without changing URL delimiters or double decoding. */
export function readableUrl(url: string): string {
  return url.replace(/%(?:[cC][2-9a-fA-F](?:%[89aAbB][0-9a-fA-F])|[eE][0-9a-fA-F](?:%[89aAbB][0-9a-fA-F]){2}|[fF][0-4](?:%[89aAbB][0-9a-fA-F]){3})/g, encoded => {
    try {
      const decoded = decodeURIComponent(encoded)
      return /[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/u.test(decoded) ? encoded : decoded
    } catch { return encoded }
  })
}

export function navigationUrl(input: string): string {
  return new URL(input.trim()).href
}

/** Normalize user address-bar input: prepend https:// for bare domains and reject non-http(s) schemes. */
export function normalizeBrowserUrl(input: string): string {
  const trimmed = input.trim()
  if (!trimmed) throw new Error('请输入要打开的网页地址')
  const candidate = /^[a-zA-Z][a-zA-Z\d+\-.]*:/.test(trimmed) ? trimmed : `https://${trimmed}`
  let parsed: URL
  try {
    parsed = new URL(candidate)
  } catch {
    throw new Error('请输入有效的 http 或 https 网页地址')
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    throw new Error('内置浏览器仅支持 http 或 https 公开网页')
  }
  return parsed.href
}
