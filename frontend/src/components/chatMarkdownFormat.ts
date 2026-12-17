import type { Root, Parent, Node } from 'mdast'

export const XML_TAG_ATTR = 'data-xml-tag'

const XML_TAG_NAME_RE = /^[A-Za-z_][A-Za-z0-9_.:-]{0,63}$/
const BR_HTML_RE = /^<br\s*\/?>$/i

/** Safe HTML tags allowed by ChatMarkdown's rehype-sanitize schema (defaultSchema + small). */
export const SAFE_HTML_TAGS = new Set([
  'a', 'b', 'blockquote', 'br', 'code', 'dd', 'del', 'details', 'div', 'dl', 'dt',
  'em', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'hr', 'i', 'img', 'input', 'ins', 'kbd',
  'li', 'ol', 'p', 'picture', 'pre', 'q', 'rp', 'rt', 'ruby', 's', 'samp', 'section',
  'small', 'source', 'span', 'strike', 'strong', 'sub', 'summary', 'sup', 'table',
  'tbody', 'td', 'tfoot', 'th', 'thead', 'tr', 'tt', 'ul', 'var',
])

/** Active, embedded, or structural HTML tags that must stay untouched for rehype-sanitize. */
export const FORBIDDEN_HTML_TAGS = new Set([
  'applet', 'area', 'audio', 'base', 'basefont', 'bgsound', 'blink', 'body', 'button',
  'canvas', 'embed', 'fieldset', 'form', 'frame', 'frameset', 'head', 'html', 'iframe',
  'isindex', 'keygen', 'label', 'legend', 'link', 'listing', 'map', 'marquee', 'math',
  'meta', 'noembed', 'noframes', 'noscript', 'object', 'optgroup', 'option', 'param',
  'plaintext', 'portal', 'script', 'select', 'slot', 'style', 'svg', 'template',
  'textarea', 'track', 'video', 'xmp',
])

export function isValidXmlTagName(value: unknown): value is string {
  return typeof value === 'string' && XML_TAG_NAME_RE.test(value)
}

type Span = { start: number; end: number }

type LineInfo = {
  start: number
  end: number
  text: string
}

type XmlToken = {
  kind: 'open' | 'close' | 'self'
  name: string
  start: number
  end: number
}

type XmlRange = {
  name: string
  openStart: number
  openEnd: number
  closeStart: number
  closeEnd: number
  unclosed: boolean
  children: XmlRange[]
  isBlock: boolean
}

function splitLines(text: string): LineInfo[] {
  const lines: LineInfo[] = []
  let start = 0
  for (let i = 0; i <= text.length; i++) {
    if (i === text.length || text.charCodeAt(i) === 10) {
      lines.push({ start, end: i, text: text.slice(start, i) })
      start = i + 1
    }
  }
  return lines
}

function extractQuotePrefix(line: string): { prefix: string; depth: number; rest: string } {
  const match = /^((?:[ \t]*>[ \t]?)*)/.exec(line)
  const prefix = match ? match[1] : ''
  let depth = 0
  for (let i = 0; i < prefix.length; i++) {
    if (prefix.charCodeAt(i) === 62) depth++
  }
  return { prefix, depth, rest: line.slice(prefix.length) }
}

function isTableDelimiterLine(rest: string): boolean {
  const trimmed = rest.trim()
  if (!trimmed || !trimmed.includes('-')) return false
  if (!trimmed.includes('|') && !/^:?-{3,}:?$/.test(trimmed)) return false
  return /^\|?\s*:?-{3,}:?\s*(?:\|\s*:?-{3,}:?\s*)*\|?$/.test(trimmed)
}

function hasPipeOutsideCode(rest: string): boolean {
  let i = 0
  while (i < rest.length) {
    const ch = rest[i]
    if (ch === '\\') {
      i += 2
      continue
    }
    if (ch === '`') {
      let n = 1
      while (i + n < rest.length && rest[i + n] === '`') n++
      let j = i + n
      let closed = false
      while (j < rest.length) {
        if (rest[j] === '`') {
          let m = 1
          while (j + m < rest.length && rest[j + m] === '`') m++
          if (m === n) {
            i = j + m
            closed = true
            break
          }
          j += m
        } else {
          j++
        }
      }
      if (!closed) i += n
      continue
    }
    if (ch === '|') return true
    i++
  }
  return false
}

function mergeSpans(spans: Span[]): Span[] {
  if (spans.length <= 1) return spans
  spans.sort((a, b) => a.start - b.start || a.end - b.end)
  const merged: Span[] = [spans[0]]
  for (let i = 1; i < spans.length; i++) {
    const prev = merged[merged.length - 1]
    const cur = spans[i]
    if (cur.start <= prev.end) {
      if (cur.end > prev.end) prev.end = cur.end
    } else {
      merged.push({ ...cur })
    }
  }
  return merged
}

/** Find regions where XML/HTML preprocessing must never operate: fenced code, indented code, tables, inline code, comments. */
function findProtectedRanges(text: string): Span[] {
  const spans: Span[] = []
  const lines = splitLines(text)

  let i = 0
  while (i < lines.length) {
    const line = lines[i]
    const { depth, rest } = extractQuotePrefix(line.text)

    // 1. Fenced code block (``` or ~~~)
    const fenceMatch = /^ {0,3}(`{3,}|~{3,})(.*)$/.exec(rest)
    if (fenceMatch && (fenceMatch[1][0] === '~' || !fenceMatch[2].includes('`'))) {
      const fenceChar = fenceMatch[1][0]
      const fenceLen = fenceMatch[1].length
      const blockStart = line.start
      let j = i + 1
      while (j < lines.length) {
        const next = lines[j]
        const nextQuote = extractQuotePrefix(next.text)
        if (depth > 0 && nextQuote.depth < depth) {
          j--
          break
        }
        const closeMatch = /^ {0,3}(`{3,}|~{3,})[ \t]*$/.exec(nextQuote.rest)
        if (closeMatch && closeMatch[1][0] === fenceChar && closeMatch[1].length >= fenceLen) {
          break
        }
        j++
      }
      const endIndex = Math.min(j, lines.length - 1)
      spans.push({ start: blockStart, end: lines[endIndex].end })
      i = endIndex + 1
      continue
    }

    // 2. Top-level indented code block (4+ spaces or tab after start-of-input or blank line)
    const prevBlank = i === 0 || extractQuotePrefix(lines[i - 1].text).rest.trim() === ''
    if (prevBlank && depth === 0 && /^(?: {4}|\t)/.test(rest) && rest.trim() !== '') {
      const blockStart = line.start
      let lastContent = i
      let j = i + 1
      while (j < lines.length) {
        const nextRest = lines[j].text
        if (nextRest.trim() === '') {
          j++
          continue
        }
        if (/^(?: {4}|\t)/.test(nextRest)) {
          lastContent = j
          j++
          continue
        }
        break
      }
      spans.push({ start: blockStart, end: lines[lastContent].end })
      i = lastContent + 1
      continue
    }

    // 3. GFM table block (header row + delimiter row + body rows)
    if (
      i + 1 < lines.length &&
      hasPipeOutsideCode(rest)
    ) {
      const nextQuote = extractQuotePrefix(lines[i + 1].text)
      if (nextQuote.depth === depth && nextQuote.rest.includes('|') && isTableDelimiterLine(nextQuote.rest)) {
        const blockStart = line.start
        let j = i + 2
        while (j < lines.length) {
          const rowQuote = extractQuotePrefix(lines[j].text)
          if (rowQuote.depth !== depth || !rowQuote.rest.trim() || !hasPipeOutsideCode(rowQuote.rest)) {
            break
          }
          j++
        }
        spans.push({ start: blockStart, end: lines[j - 1].end })
        i = j
        continue
      }
    }

    i++
  }

  const blockProtected = mergeSpans(spans)
  const allProtected: Span[] = [...blockProtected]

  // 4. Inline code spans & HTML comments outside block-protected spans
  let bpIdx = 0
  let pos = 0
  while (pos < text.length) {
    while (bpIdx < blockProtected.length && blockProtected[bpIdx].end <= pos) bpIdx++
    if (bpIdx < blockProtected.length && pos >= blockProtected[bpIdx].start) {
      pos = blockProtected[bpIdx].end
      continue
    }

    // HTML comment: <!-- ... -->
    if (text.startsWith('<!--', pos)) {
      const close = text.indexOf('-->', pos + 4)
      const end = close >= 0 ? close + 3 : text.length
      allProtected.push({ start: pos, end })
      pos = end
      continue
    }

    // Inline code span: N backticks matched by exact N backticks
    if (text.charCodeAt(pos) === 96) {
      let tickLen = 1
      while (pos + tickLen < text.length && text.charCodeAt(pos + tickLen) === 96) tickLen++
      const nextBlockStart = bpIdx < blockProtected.length ? blockProtected[bpIdx].start : text.length
      let search = pos + tickLen
      let matchedEnd = -1
      while (search < nextBlockStart) {
        if (text.charCodeAt(search) === 96) {
          let run = 1
          while (search + run < nextBlockStart && text.charCodeAt(search + run) === 96) run++
          if (run === tickLen) {
            matchedEnd = search + run
            break
          }
          search += run
        } else {
          search++
        }
      }
      if (matchedEnd >= 0) {
        allProtected.push({ start: pos, end: matchedEnd })
        pos = matchedEnd
      } else {
        pos += tickLen
      }
      continue
    }

    pos++
  }

  return mergeSpans(allProtected)
}

function isTagNameStart(code: number): boolean {
  return (code >= 65 && code <= 90) || (code >= 97 && code <= 122) || code === 95
}

function isTagNameChar(code: number): boolean {
  return (
    isTagNameStart(code) ||
    (code >= 48 && code <= 57) ||
    code === 45 || // -
    code === 46 || // .
    code === 58    // :
  )
}

function isAsciiSpace(code: number): boolean {
  return code === 32 || code === 9 || code === 10 || code === 13
}

/** O(k) character scanner for an XML/HTML tag at `start` (where `text[start] === '<'`). */
function parseTagAt(text: string, start: number, limit: number): XmlToken | null {
  let i = start + 1
  if (i >= limit) return null

  let isClose = false
  if (text.charCodeAt(i) === 47) { // '/'
    isClose = true
    i++
  }

  if (i >= limit || !isTagNameStart(text.charCodeAt(i))) return null
  const nameStart = i
  i++
  while (i < limit && i - nameStart < 64 && isTagNameChar(text.charCodeAt(i))) i++
  const name = text.slice(nameStart, i)

  if (i >= limit) return null

  // Reject overflowed tag names or autolink-like tokens (e.g. `<https://...>`, `<a@b.com>`).
  if (isClose) {
    while (i < limit && (text.charCodeAt(i) === 32 || text.charCodeAt(i) === 9)) i++
    if (i < limit && text.charCodeAt(i) === 62) { // '>'
      return { kind: 'close', name, start, end: i + 1 }
    }
    return null
  }

  const nextCode = text.charCodeAt(i)
  if (nextCode === 62) { // '>'
    return { kind: 'open', name, start, end: i + 1 }
  }
  if (nextCode === 47) { // '/'
    if (i + 1 < limit && text.charCodeAt(i + 1) === 62) {
      return { kind: 'self', name, start, end: i + 2 }
    }
    return null
  }
  if (!isAsciiSpace(nextCode)) return null

  // Scan attributes up to '>' with bounded length and quote awareness.
  const maxEnd = Math.min(limit, start + 1024)
  let quote = 0
  let consecutiveNewlines = 0
  while (i < maxEnd) {
    const code = text.charCodeAt(i)
    if (code === 10) {
      consecutiveNewlines++
      if (consecutiveNewlines >= 2) return null
    } else if (code !== 32 && code !== 9 && code !== 13) {
      consecutiveNewlines = 0
    }

    if (quote !== 0) {
      if (code === quote) quote = 0
      i++
      continue
    }

    if (code === 34 || code === 39) { // '"' or '\''
      quote = code
      i++
      continue
    }
    if (code === 60) return null // nested '<' before '>' => not a valid tag
    if (code === 62) { // '>'
      // Look back past optional horizontal whitespace for '/'
      let back = i - 1
      while (back > nameStart && (text.charCodeAt(back) === 32 || text.charCodeAt(back) === 9)) back--
      const isSelf = text.charCodeAt(back) === 47
      return { kind: isSelf ? 'self' : 'open', name, start, end: i + 1 }
    }
    i++
  }

  return null
}

function scanCustomXmlTags(text: string, protectedSpans: Span[]): XmlToken[] {
  const tokens: XmlToken[] = []
  let spIdx = 0
  let pos = 0

  while (pos < text.length) {
    while (spIdx < protectedSpans.length && protectedSpans[spIdx].end <= pos) spIdx++
    if (spIdx < protectedSpans.length && pos >= protectedSpans[spIdx].start) {
      pos = protectedSpans[spIdx].end
      continue
    }

    if (text.charCodeAt(pos) === 60) { // '<'
      const limit = spIdx < protectedSpans.length ? protectedSpans[spIdx].start : text.length
      const token = parseTagAt(text, pos, limit)
      if (token) {
        const lower = token.name.toLowerCase()
        if (!SAFE_HTML_TAGS.has(lower) && !FORBIDDEN_HTML_TAGS.has(lower)) {
          tokens.push(token)
        }
        pos = token.end
        continue
      }
    }

    pos++
  }

  return tokens
}

function getLineBounds(text: string, pos: number): { lineStart: number; lineEnd: number } {
  const prevNl = text.lastIndexOf('\n', Math.max(0, pos - 1))
  const lineStart = prevNl < 0 ? 0 : prevNl + 1
  const nextNl = text.indexOf('\n', pos)
  const lineEnd = nextNl < 0 ? text.length : nextNl
  return { lineStart, lineEnd }
}

function isStandaloneOpenTagLine(text: string, start: number, end: number): boolean {
  const { lineStart, lineEnd } = getLineBounds(text, start)
  if (end > lineEnd) return false
  const before = text.slice(lineStart, start)
  const after = text.slice(end, lineEnd)
  return /^(?:[ \t]*>[ \t]?)*[ \t]*$/.test(before) && /^[ \t]*$/.test(after)
}

function isHorizontalSpaceOnly(segment: string): boolean {
  return /^[ \t]*$/.test(segment)
}

function buildRangeTree(ranges: XmlRange[]): XmlRange[] {
  ranges.sort((a, b) => a.openStart - b.openStart || b.closeEnd - a.closeEnd)
  const roots: XmlRange[] = []
  const stack: XmlRange[] = []

  for (const range of ranges) {
    while (stack.length > 0 && stack[stack.length - 1].closeEnd <= range.openStart) {
      stack.pop()
    }
    const parent = stack[stack.length - 1]
    if (parent) {
      if (range.closeEnd <= parent.closeStart) {
        parent.children.push(range)
        stack.push(range)
      }
    } else {
      roots.push(range)
      stack.push(range)
    }
  }

  return roots
}

function markBlockRanges(text: string, siblings: XmlRange[]): void {
  // Recurse into children first so parent knows if any child is a block.
  for (const node of siblings) {
    if (node.children.length > 0) markBlockRanges(text, node.children)
  }

  // Group single-line siblings by their lineStart to detect standalone or adjacent blocks.
  const byLine = new Map<number, XmlRange[]>()
  for (const node of siblings) {
    const spansMultiLine = text.slice(node.openStart, node.closeEnd).includes('\n')
    if (node.unclosed || spansMultiLine || node.children.some(child => child.isBlock)) {
      node.isBlock = true
      continue
    }
    const { lineStart } = getLineBounds(text, node.openStart)
    const list = byLine.get(lineStart)
    if (list) list.push(node)
    else byLine.set(lineStart, [node])
  }

  for (const [lineStart, group] of byLine) {
    const { lineEnd } = getLineBounds(text, lineStart)
    // Check if any siblings on this line are directly adjacent (only spaces/tabs between them).
    for (let i = 0; i < group.length - 1; i++) {
      if (isHorizontalSpaceOnly(text.slice(group[i].closeEnd, group[i + 1].openStart))) {
        group[i].isBlock = true
        group[i + 1].isBlock = true
      }
    }

    // Check if the entire line (excluding optional blockquote prefix) contains only these XML tags + whitespace.
    const prefix = extractQuotePrefix(text.slice(lineStart, lineEnd)).prefix
    let cursor = lineStart + prefix.length
    let onlyXmlAndSpace = true
    for (const node of group) {
      if (!isHorizontalSpaceOnly(text.slice(cursor, node.openStart))) {
        onlyXmlAndSpace = false
        break
      }
      cursor = node.closeEnd
    }
    if (onlyXmlAndSpace && !isHorizontalSpaceOnly(text.slice(cursor, lineEnd))) {
      onlyXmlAndSpace = false
    }
    if (onlyXmlAndSpace) {
      for (const node of group) node.isBlock = true
    }
  }
}

function matchBlockXmlRanges(text: string, tokens: XmlToken[]): XmlRange[] {
  const stack: XmlToken[] = []
  const ranges: XmlRange[] = []

  for (const token of tokens) {
    if (token.kind === 'open') {
      stack.push(token)
    } else if (token.kind === 'close') {
      const target = token.name.toLowerCase()
      let matchIdx = -1
      for (let i = stack.length - 1; i >= 0; i--) {
        if (stack[i].name.toLowerCase() === target) {
          matchIdx = i
          break
        }
      }
      if (matchIdx >= 0) {
        const open = stack[matchIdx]
        stack.length = matchIdx
        ranges.push({
          name: open.name,
          openStart: open.start,
          openEnd: open.end,
          closeStart: token.start,
          closeEnd: token.end,
          unclosed: false,
          children: [],
          isBlock: false,
        })
      }
    }
  }

  // Handle standalone unclosed opening tags (e.g. during live streaming or stopped replies).
  for (const open of stack) {
    if (!isStandaloneOpenTagLine(text, open.start, open.end)) continue
    let bound = text.length
    let valid = true
    for (const paired of ranges) {
      if (paired.openStart < open.start && paired.closeStart > open.end) {
        bound = Math.min(bound, paired.closeStart)
      } else if (paired.openStart > open.end && paired.openStart < bound && paired.closeEnd > bound) {
        valid = false
        break
      }
    }
    if (!valid) continue
    ranges.push({
      name: open.name,
      openStart: open.start,
      openEnd: open.end,
      closeStart: bound,
      closeEnd: bound,
      unclosed: true,
      children: [],
      isBlock: true,
    })
  }

  const roots = buildRangeTree(ranges)
  markBlockRanges(text, roots)
  return roots
}

function stripQuotePrefixFromLines(content: string, depth: number): string {
  if (depth <= 0) return content
  return content
    .split('\n')
    .map(line => {
      let rest = line
      for (let d = 0; d < depth; d++) {
        const m = /^[ \t]*>[ \t]?/.exec(rest)
        if (!m) break
        rest = rest.slice(m[0].length)
      }
      return rest
    })
    .join('\n')
}

function dedentInnerContent(content: string): string {
  const lines = content.split('\n')
  let first = 0
  while (first < lines.length && lines[first].trim() === '') first++
  let last = lines.length - 1
  while (last >= first && lines[last].trim() === '') last--
  if (first > last) return ''

  const slice = lines.slice(first, last + 1)
  if (slice.length === 1) return slice[0].trim()

  let minIndent = Infinity
  for (const line of slice) {
    if (line.trim() === '') continue
    let indent = 0
    while (indent < line.length && (line[indent] === ' ' || line[indent] === '\t')) indent++
    if (indent < minIndent) minIndent = indent
    if (minIndent === 0) break
  }

  if (!Number.isFinite(minIndent) || minIndent === 0) {
    return slice.join('\n')
  }

  return slice
    .map(line => (line.trim() === '' ? '' : line.slice(minIndent)))
    .join('\n')
}

function prefixLines(content: string, quotePrefix: string): string {
  if (!quotePrefix) return content
  const trimmedPrefix = quotePrefix.replace(/[ \t]+$/, '')
  return content
    .split('\n')
    .map(line => (line === '' ? trimmedPrefix : `${quotePrefix}${line}`))
    .join('\n')
}

function transformCustomXml(text: string, depth = 0): string {
  if (depth > 16 || !text.includes('<')) return text

  const protectedSpans = findProtectedRanges(text)
  const tokens = scanCustomXmlTags(text, protectedSpans)
  if (tokens.length === 0) return text

  const roots = matchBlockXmlRanges(text, tokens)
  const blockRoots = roots.filter(node => node.isBlock)
  if (blockRoots.length === 0) return text

  let out = ''
  let cursor = 0

  for (const block of blockRoots) {
    const before = text.slice(cursor, block.openStart)
    out += before

    const { lineStart } = getLineBounds(text, block.openStart)
    const { prefix: quotePrefix, depth: quoteDepth } = extractQuotePrefix(text.slice(lineStart, block.openStart))

    const rawInner = text.slice(block.openEnd, block.closeStart)
    const unquoted = stripQuotePrefixFromLines(rawInner, quoteDepth)
    const dedented = dedentInnerContent(unquoted)
    const processedInner = dedented ? transformCustomXml(dedented, depth + 1) : ''

    if (processedInner.trim()) {
      const htmlBlock = `<div ${XML_TAG_ATTR}="${block.name}">\n\n${processedInner}\n\n</div>`
      const rendered = quoteDepth > 0 ? prefixLines(htmlBlock, quotePrefix) : htmlBlock

      // Ensure clean blank-line separation before the opening <div>
      const outTrimmedRight = out.replace(/[ \t]+$/, '')
      const blankSep = quoteDepth > 0 ? `\n${quotePrefix.replace(/[ \t]+$/, '')}\n` : '\n\n'
      if (outTrimmedRight.length === 0) {
        out = rendered
      } else if (quoteDepth > 0 && out.endsWith(quotePrefix) && (out.length === quotePrefix.length || out[out.length - quotePrefix.length - 1] === '\n')) {
        // The current line already starts with the exact quotePrefix for this block.
        const beforePrefix = out.slice(0, out.length - quotePrefix.length)
        const needsBlank = beforePrefix.length > 0 && !beforePrefix.endsWith('\n\n') && !beforePrefix.endsWith(`${quotePrefix.replace(/[ \t]+$/, '')}\n`)
        out = beforePrefix + (needsBlank ? `${quotePrefix.replace(/[ \t]+$/, '')}\n` : '') + rendered
      } else if (out.endsWith('\n\n')) {
        out = out + rendered
      } else if (out.endsWith('\n')) {
        out = out + (quoteDepth > 0 ? `${quotePrefix.replace(/[ \t]+$/, '')}\n` : '\n') + rendered
      } else {
        out = outTrimmedRight + blankSep + rendered
      }

      // Peek at what follows block.closeEnd so following text/blocks start cleanly on a new paragraph.
      const rest = text.slice(block.closeEnd)
      if (rest.length > 0) {
        const leadingSpaces = /^[ \t]*/.exec(rest)?.[0].length ?? 0
        const afterSpaces = rest.slice(leadingSpaces)
        if (afterSpaces.startsWith('\n\n')) {
          // Already separated by blank line; skip redundant spaces on closing line.
          cursor = block.closeEnd + leadingSpaces
          continue
        }
        if (afterSpaces.startsWith('\n')) {
          out += quoteDepth > 0 ? `\n${quotePrefix.replace(/[ \t]+$/, '')}` : '\n'
          cursor = block.closeEnd + leadingSpaces
          continue
        }
        // Adjacent content on the same line (e.g. `<jp>a</jp><zh>b</zh>` or `</jp>后续正文`)
        out += blankSep
        cursor = block.closeEnd + leadingSpaces
        continue
      }
    }

    cursor = block.closeEnd
  }

  out += text.slice(cursor)
  return out
}

/** Ensure Markdown inside `<details>` has blank lines after `</summary>` / `<details>` and before `</details>`. */
function normalizeDetailsSpacing(text: string): string {
  if (!/<\/?(?:details|summary)\b/i.test(text)) return text
  const protectedSpans = findProtectedRanges(text)

  let out = ''
  let spIdx = 0
  let pos = 0

  while (pos < text.length) {
    while (spIdx < protectedSpans.length && protectedSpans[spIdx].end <= pos) spIdx++
    if (spIdx < protectedSpans.length && pos >= protectedSpans[spIdx].start) {
      out += text.slice(pos, protectedSpans[spIdx].end)
      pos = protectedSpans[spIdx].end
      continue
    }

    if (text.charCodeAt(pos) === 60) {
      const limit = spIdx < protectedSpans.length ? protectedSpans[spIdx].start : text.length
      const token = parseTagAt(text, pos, limit)
      if (token) {
        const lower = token.name.toLowerCase()

        // <details> without <summary> followed immediately by markdown content
        if (lower === 'details' && token.kind === 'open') {
          out += text.slice(token.start, token.end)
          const rest = text.slice(token.end)
          const wsMatch = /^[ \t]*\n?[ \t]*/.exec(rest)
          const afterWs = rest.slice(wsMatch ? wsMatch[0].length : 0)
          if (
            afterWs &&
            !/^[ \t]*\n[ \t]*\n/.test(rest) &&
            !/^<summary\b/i.test(afterWs) &&
            !/^<\/details\b/i.test(afterWs)
          ) {
            const { lineStart } = getLineBounds(text, token.start)
            const { prefix, depth } = extractQuotePrefix(text.slice(lineStart, token.start))
            const blank = depth > 0 ? `\n${prefix.replace(/[ \t]+$/, '')}\n${prefix}` : '\n\n'
            out += blank
            pos = token.end + (wsMatch ? wsMatch[0].length : 0)
            continue
          }
          pos = token.end
          continue
        }

        // </summary> followed by content without a blank line
        if (lower === 'summary' && token.kind === 'close') {
          out += text.slice(token.start, token.end)
          const rest = text.slice(token.end)
          const wsMatch = /^[ \t]*\n?[ \t]*/.exec(rest)
          const afterWs = rest.slice(wsMatch ? wsMatch[0].length : 0)
          if (afterWs && !/^[ \t]*\n[ \t]*\n/.test(rest) && !/^<\/details\b/i.test(afterWs)) {
            const { lineStart } = getLineBounds(text, token.start)
            const { prefix, depth } = extractQuotePrefix(text.slice(lineStart, token.start))
            const blank = depth > 0 ? `\n${prefix.replace(/[ \t]+$/, '')}\n${prefix}` : '\n\n'
            out += blank
            pos = token.end + (wsMatch ? wsMatch[0].length : 0)
            continue
          }
          pos = token.end
          continue
        }

        // </details> not preceded by a blank line
        if (lower === 'details' && token.kind === 'close') {
          const { lineStart } = getLineBounds(text, token.start)
          const { prefix, depth } = extractQuotePrefix(text.slice(lineStart, token.start))
          const trimmedPrefix = prefix.replace(/[ \t]+$/, '')
          const trimmedOut = out.replace(/[ \t]+$/, '')
          if (trimmedOut.length > 0 && !trimmedOut.endsWith('\n\n')) {
            const blank = depth > 0 ? `\n${trimmedPrefix}\n${prefix}` : '\n\n'
            if (depth > 0 && out.endsWith(prefix)) {
              const beforePrefix = out.slice(0, out.length - prefix.length)
              if (
                beforePrefix.length > 0 &&
                !beforePrefix.endsWith('\n\n') &&
                !beforePrefix.endsWith(`${trimmedPrefix}\n`)
              ) {
                out = beforePrefix + `${trimmedPrefix}\n${prefix}`
              }
            } else if (trimmedOut.endsWith('\n')) {
              out = trimmedOut + (depth > 0 ? `${trimmedPrefix}\n${prefix}` : '\n')
            } else {
              out = trimmedOut + blank
            }
          }
          out += text.slice(token.start, token.end)
          pos = token.end
          continue
        }
      }
    }

    out += text[pos]
    pos++
  }

  return out
}

/**
 * Prepare assistant markdown before passing to ReactMarkdown:
 * 1. Normalizes line endings.
 * 2. Converts block-level custom XML blocks (e.g. `<jp>...</jp><zh>...</zh>`, `<status>...</status>`, `<xml>...</xml>`)
 *    into clean `<div data-xml-tag="...">` sections so blocks never merge onto one line and inner Markdown renders properly.
 * 3. Ensures `<details>` blocks separate `<summary>` and body with blank lines so inner Markdown renders reliably.
 */
export function preprocessChatMarkdown(content: string): string {
  if (!content) return content
  const normalized = content.includes('\r') ? content.replace(/\r\n?/g, '\n') : content
  const withXml = transformCustomXml(normalized)
  return normalizeDetailsSpacing(withXml)
}

function isBrNode(node: Node | undefined): boolean {
  if (!node) return false
  if (node.type === 'break') return true
  if (node.type === 'html' && 'value' in node && typeof node.value === 'string') {
    return BR_HTML_RE.test(node.value.trim())
  }
  return false
}

function transformSoftBreaks(parent: Parent): void {
  const children = parent.children
  if (!Array.isArray(children) || children.length === 0) return

  for (let i = 0; i < children.length; i++) {
    const child = children[i]
    if (child.type === 'text') {
      let value = child.value
      if (!value.includes('\n')) continue

      // Avoid double <br> when an author wrote `<br>\nnext` or `prev\n<br>`.
      if (isBrNode(children[i - 1])) {
        value = value.replace(/^\r?\n/, '')
      }
      if (isBrNode(children[i + 1])) {
        value = value.replace(/\r?\n$/, '')
      }

      if (!value.includes('\n')) {
        if (value === '') {
          children.splice(i, 1)
          i--
        } else {
          child.value = value
        }
        continue
      }

      const parts = value.split(/\r?\n/)
      const replacement: Node[] = []
      for (let p = 0; p < parts.length; p++) {
        if (parts[p].length > 0) {
          replacement.push({ type: 'text', value: parts[p] } as Node)
        }
        if (p < parts.length - 1) {
          replacement.push({ type: 'break' } as Node)
        }
      }
      children.splice(i, 1, ...(replacement as typeof children))
      i += replacement.length - 1
    } else if ('children' in child && Array.isArray((child as Parent).children)) {
      transformSoftBreaks(child as Parent)
    }
  }
}

/** Lightweight remark plugin (like remark-breaks): renders single newlines inside prose as `<br>`. */
export function remarkSoftBreaks() {
  return (tree: Root) => {
    transformSoftBreaks(tree)
  }
}
