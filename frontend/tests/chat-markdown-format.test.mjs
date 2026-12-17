import assert from 'node:assert/strict'
import { describe, it } from 'node:test'
import { unified } from 'unified'
import remarkParse from 'remark-parse'
import remarkGfm from 'remark-gfm'
import remarkRehype from 'remark-rehype'
import rehypeRaw from 'rehype-raw'
import rehypeSanitize, { defaultSchema } from 'rehype-sanitize'
import {
  XML_TAG_ATTR,
  isValidXmlTagName,
  preprocessChatMarkdown,
  remarkSoftBreaks,
} from '../src/components/chatMarkdownFormat.ts'

const sanitizeSchema = {
  ...defaultSchema,
  tagNames: [...(defaultSchema.tagNames ?? []), 'small'],
  strip: [...(defaultSchema.strip ?? []), 'style'],
  attributes: {
    ...defaultSchema.attributes,
    div: [
      ...(defaultSchema.attributes?.div ?? []),
      ['dataXmlTag', /^[A-Za-z_][A-Za-z0-9_.:-]{0,63}$/],
    ],
  },
}

const processor = unified()
  .use(remarkParse)
  .use(remarkGfm)
  .use(remarkSoftBreaks)
  .use(remarkRehype, { allowDangerousHtml: true })
  .use(rehypeRaw)
  .use(rehypeSanitize, sanitizeSchema)

async function renderHast(content) {
  const prepared = preprocessChatMarkdown(content)
  return processor.run(processor.parse(prepared))
}

function findElements(node, predicate, out = []) {
  if (!node || typeof node !== 'object') return out
  if (node.type === 'element' && predicate(node)) out.push(node)
  if (Array.isArray(node.children)) {
    for (const child of node.children) findElements(child, predicate, out)
  }
  return out
}

function textContent(node) {
  if (!node) return ''
  if (node.type === 'text') return node.value
  if (node.type === 'element' && node.tagName === 'br') return '\n'
  if (Array.isArray(node.children)) {
    let out = ''
    for (let i = 0; i < node.children.length; i++) {
      const child = node.children[i]
      // remark-rehype emits `{ type: 'text', value: '\n' }` right after `<br>` for HTML formatting;
      // in browsers that whitespace collapses and does not create a second line break.
      if (
        child.type === 'text' &&
        node.children[i - 1]?.type === 'element' &&
        node.children[i - 1]?.tagName === 'br'
      ) {
        out += child.value.replace(/^\n/, '')
        continue
      }
      out += textContent(child)
    }
    return out
  }
  return ''
}

describe('chatMarkdownFormat', () => {
  it('separates multiple custom XML blocks and preserves line breaks inside each block', async () => {
    const input = [
      '## 时间：上午 ／ 地点：学园都市·正门',
      '',
      '<details>',
      '<summary>人设</summary>',
      '',
      '**九条 咲耶**',
      '- 身高：167cm',
      '',
      '</details>',
      '',
      '<jp>',
      '第一行日文。',
      '「第一句台词」',
      '「第二句台词」',
      '</jp>',
      '',
      '<zh>',
      '第一行中文。',
      '「第一句台词」',
      '「第二句台词」',
      '</zh>',
    ].join('\n')

    const tree = await renderHast(input)
    const xmlBlocks = findElements(tree, el => el.tagName === 'div' && typeof el.properties?.dataXmlTag === 'string')
    assert.equal(xmlBlocks.length, 2)
    assert.equal(xmlBlocks[0].properties.dataXmlTag, 'jp')
    assert.equal(xmlBlocks[1].properties.dataXmlTag, 'zh')

    assert.equal(findElements(xmlBlocks[0], el => el.tagName === 'br').length, 2)
    assert.equal(findElements(xmlBlocks[1], el => el.tagName === 'br').length, 2)
    assert.equal(textContent(xmlBlocks[0]).trim(), '第一行日文。\n「第一句台词」\n「第二句台词」')
    assert.equal(textContent(xmlBlocks[1]).trim(), '第一行中文。\n「第一句台词」\n「第二句台词」')
  })

  it('splits adjacent XML blocks with no blank lines or on the same line', async () => {
    const cases = [
      '<xml>块一</xml><xml>块二</xml>',
      '<jp>おはよう</jp>\n<zh>早安</zh>',
      '翻译：<jp>おはよう</jp><zh>早安</zh>',
      '<status>HP: 100</status> <mood>平静</mood>',
    ]
    for (const sample of cases) {
      const tree = await renderHast(sample)
      const xmlBlocks = findElements(tree, el => el.tagName === 'div' && typeof el.properties?.dataXmlTag === 'string')
      assert.equal(xmlBlocks.length, 2, `Expected 2 XML blocks for: ${sample}`)
    }
  })

  it('handles nested and 4-space indented XML blocks without turning them into code blocks', async () => {
    const input = [
      '<scene>',
      '    <jp>',
      '        **第一行**',
      '        「おはよう」',
      '    </jp>',
      '    <zh>',
      '        **第一行**',
      '        「早安」',
      '    </zh>',
      '</scene>',
    ].join('\n')

    const tree = await renderHast(input)
    assert.equal(findElements(tree, el => el.tagName === 'pre').length, 0)
    const scene = findElements(tree, el => el.properties?.dataXmlTag === 'scene')
    assert.equal(scene.length, 1)
    const inner = findElements(scene[0], el => el !== scene[0] && typeof el.properties?.dataXmlTag === 'string')
    assert.deepEqual(inner.map(el => el.properties.dataXmlTag), ['jp', 'zh'])
    assert.equal(findElements(inner[0], el => el.tagName === 'strong').length, 1)
    assert.equal(findElements(inner[0], el => el.tagName === 'br').length, 1)
  })

  it('parses markdown and safe HTML inside XML blocks and details without blank lines', async () => {
    const input = [
      '<details>',
      '<summary>人设</summary>',
      '**九条 咲耶**',
      '- 身高：167cm',
      '</details>',
      '<jp>',
      '<ruby>漢字<rt>かんじ</rt></ruby>と<small>注釈</small>',
      '- 項目一',
      '- 項目二',
      '</jp>',
    ].join('\n')

    const tree = await renderHast(input)
    const details = findElements(tree, el => el.tagName === 'details')
    assert.equal(details.length, 1)
    assert.equal(findElements(details[0], el => el.tagName === 'strong').length, 1)
    assert.equal(findElements(details[0], el => el.tagName === 'li').length, 1)

    const jp = findElements(tree, el => el.properties?.dataXmlTag === 'jp')
    assert.equal(jp.length, 1)
    assert.equal(findElements(jp[0], el => el.tagName === 'ruby').length, 1)
    assert.equal(findElements(jp[0], el => el.tagName === 'small').length, 1)
    assert.equal(findElements(jp[0], el => el.tagName === 'li').length, 2)
  })

  it('keeps XML blocks inside <details> nested inside the disclosure', async () => {
    const input = [
      '<details>',
      '<summary>双语展开</summary>',
      '<jp>',
      '日文行一',
      '日文行二',
      '</jp>',
      '<zh>',
      '中文行一',
      '中文行二',
      '</zh>',
      '</details>',
    ].join('\n')

    const tree = await renderHast(input)
    const details = findElements(tree, el => el.tagName === 'details')
    assert.equal(details.length, 1)
    const innerXml = findElements(details[0], el => el.tagName === 'div' && typeof el.properties?.dataXmlTag === 'string')
    assert.deepEqual(innerXml.map(el => el.properties.dataXmlTag), ['jp', 'zh'])
  })

  it('handles unclosed streaming XML blocks and ignores empty XML blocks', async () => {
    const streaming = [
      '<jp>',
      '第一行日文',
      '</jp>',
      '',
      '<zh>',
      '正在输出第一行',
      '正在输出第二行',
    ].join('\n')

    const tree = await renderHast(streaming)
    const xmlBlocks = findElements(tree, el => el.tagName === 'div' && typeof el.properties?.dataXmlTag === 'string')
    assert.deepEqual(xmlBlocks.map(el => el.properties.dataXmlTag), ['jp', 'zh'])
    assert.equal(findElements(xmlBlocks[1], el => el.tagName === 'br').length, 1)

    const emptyBlock = '<jp>有效内容</jp>\n<empty>\n  \n</empty>\n<zh></zh>'
    const emptyTree = await renderHast(emptyBlock)
    const nonEmpty = findElements(emptyTree, el => el.tagName === 'div' && typeof el.properties?.dataXmlTag === 'string')
    assert.deepEqual(nonEmpty.map(el => el.properties.dataXmlTag), ['jp'])
  })

  it('never alters fenced code, inline code, indented code, comments, or GFM tables', async () => {
    const input = [
      '```xml',
      '<jp>code block</jp><zh>keep raw</zh>',
      '```',
      '',
      '行内代码 `<jp>a</jp><zh>b</zh>` 与 ``<xml>`</xml>``。',
      '',
      '    <jp>indented code</jp>',
      '',
      '| 列 | 值 |',
      '| --- | --- |',
      '| 1 | <jp>单元格</jp> |',
    ].join('\n')

    const prepared = preprocessChatMarkdown(input)
    assert.equal(prepared, input)

    const tree = await renderHast(input)
    assert.equal(findElements(tree, el => el.tagName === 'div' && typeof el.properties?.dataXmlTag === 'string').length, 0)
    assert.equal(findElements(tree, el => el.tagName === 'table').length, 1)
    assert.equal(findElements(tree, el => el.tagName === 'pre').length, 2)
  })

  it('preserves generics, autolinks, comparisons, and single inline custom tags', async () => {
    const input = [
      '泛型 List<String> 和 Map<K, V> 与比较 a < b && c > d。',
      '链接 <https://example.com> 与 <user@example.com>。',
      '她低声说 <whisper>别动</whisper> 然后转身。',
    ].join('\n\n')

    const tree = await renderHast(input)
    assert.equal(findElements(tree, el => el.tagName === 'div' && typeof el.properties?.dataXmlTag === 'string').length, 0)
    const links = findElements(tree, el => el.tagName === 'a')
    assert.equal(links.length, 2)
    assert.equal(findElements(tree, el => el.tagName === 'p').length, 3)
  })

  it('preserves blockquotes containing XML blocks', async () => {
    const input = [
      '> <jp>',
      '> 第一行',
      '> 第二行',
      '> </jp>',
      '> <zh>',
      '> 第一行中文',
      '> </zh>',
    ].join('\n')

    const tree = await renderHast(input)
    const quotes = findElements(tree, el => el.tagName === 'blockquote')
    assert.equal(quotes.length, 1)
    const inner = findElements(quotes[0], el => el.tagName === 'div' && typeof el.properties?.dataXmlTag === 'string')
    assert.deepEqual(inner.map(el => el.properties.dataXmlTag), ['jp', 'zh'])
  })

  it('strips dangerous HTML and unsafe attributes on custom XML tags', async () => {
    const input = [
      '<script>window.pwned=1</script>',
      '<style>body{display:none}</style>',
      '<iframe src="https://evil.test"></iframe>',
      '<svg onload="window.pwned=1"></svg>',
      '<jp onclick="window.pwned=1" style="color:red" class="evil">',
      '<script>window.pwned=2</script>安全文本',
      '</jp>',
    ].join('\n\n')

    const tree = await renderHast(input)
    assert.equal(findElements(tree, el => ['script', 'style', 'iframe', 'svg'].includes(el.tagName)).length, 0)
    const jp = findElements(tree, el => el.properties?.dataXmlTag === 'jp')
    assert.equal(jp.length, 1)
    assert.deepEqual(Object.keys(jp[0].properties), ['dataXmlTag'])
    assert.equal(textContent(tree).trim(), '安全文本')
  })

  it('avoids duplicate <br> around explicit <br> tags and handles adversarial inputs linearly', async () => {
    const tree = await renderHast('第一行<br>\n第二行\n<br>第三行  \n第四行')
    assert.equal(findElements(tree, el => el.tagName === 'br').length, 3)

    // Adversarial malformed tag with many spaces should finish in milliseconds.
    const adversarial = '<unclosed' + ' '.repeat(50000) + 'text'
    const t0 = performance.now()
    const out = preprocessChatMarkdown(adversarial)
    const elapsed = performance.now() - t0
    assert.equal(out, adversarial)
    assert.ok(elapsed < 200, `Expected linear runtime, got ${elapsed}ms`)

    assert.equal(XML_TAG_ATTR, 'data-xml-tag')
    assert.equal(isValidXmlTagName('jp'), true)
    assert.equal(isValidXmlTagName('ns:block_1.2-a'), true)
    assert.equal(isValidXmlTagName('bad tag'), false)
    assert.equal(isValidXmlTagName('1bad'), false)
  })
})
