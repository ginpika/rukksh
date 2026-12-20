import { useLayoutEffect, useMemo, useRef, useState } from 'react'
import { CornerDownLeft, X } from 'lucide-react'
import { useSiteSettings } from '../../site/siteStore'
import { AppIcon } from '../../components/AppIcon'
import { scopes, searchCatalog, searchSections, type Scope, type SearchData, type Target } from './homeSearchModel'
import { loginUrlOf, search, type SearchResponse } from '../../api/client'
import ResultCard from '../../components/ResultCard'
import WebSearchResults from '../../components/WebSearchResults'
import './homeSearch.css'

type SearchState = { query: string } & (
  { status: 'loading' }
  | { status: 'error'; message?: string }
  | { status: 'ready'; response: SearchResponse }
)

function SearchMatches({ query, response, rag }: { query: string; response: SearchResponse; rag: boolean }) {
  const { hits, web } = response
  if (!rag) return web?.enabled
    ? <WebSearchResults web={web} compact />
    : <p className="sl-search__message">网页搜索未开启。请在「系统设置 → DeepSeek Search」中开启首页网页搜索。</p>
  if (!hits.length) return <p className="sl-search__message">知识库中没有与「{query}」匹配的片段。</p>
  return <section aria-label="知识库结果">
    <h2>知识库片段</h2>
    {hits.map((hit, i) => <ResultCard key={hit.chunkId ?? i} hit={hit} compact />)}
  </section>
}

type Props = SearchData & {
  creating: boolean
  onClose: () => void
  onSelect: (target: Exclude<Target, { kind: 'search' }>) => void
}

export default function HomeSearch({ sessions, groups, projects, peers, creating, onClose, onSelect }: Props) {
  const dialogRef = useRef<HTMLDialogElement>(null)
  const inputRef = useRef<HTMLInputElement>(null)
  const requestRef = useRef<AbortController | null>(null)
  const resultsRef = useRef<HTMLDivElement>(null)
  const backdropPress = useRef(false)
  const [query, setQuery] = useState('')
  const [scope, setScope] = useState<Scope>('all')
  const [active, setActive] = useState(0)
  const remote = scope === 'WEB' || scope === 'RAG'
  const [state, setState] = useState<SearchState | null>(null)
  const text = query.trim()
  const catalog = useMemo(() => searchCatalog({ sessions, groups, projects, peers }), [sessions, groups, projects, peers])
  const sections = useMemo(() => searchSections(catalog, scope, text), [catalog, scope, text])
  const items = useMemo(() => sections.flatMap(section => section.items), [sections])
  const selected = active < items.length ? active : 0
  const loading = state?.status === 'loading'

  useLayoutEffect(() => {
    const dialog = dialogRef.current
    dialog?.showModal()
    // On phones the software keyboard can shrink the visual viewport without changing dvh.
    const viewport = window.visualViewport
    const fit = () => dialog?.style.setProperty('--search-viewport', (viewport?.height ?? window.innerHeight) + 'px')
    if (viewport) {
      fit()
      viewport.addEventListener('resize', fit)
    }
    inputRef.current?.focus({ preventScroll: true })
    return () => {
      viewport?.removeEventListener('resize', fit)
      requestRef.current?.abort()
      dialog?.close()
    }
  }, [])

  async function runSearch(query: string, mode: 'RAG' | 'WEB') {
    requestRef.current?.abort()
    const controller = new AbortController()
    requestRef.current = controller
    setState({ status: 'loading', query })
    resultsRef.current?.scrollTo(0, 0)
    try {
      const response = await search(query, mode, controller.signal)
      if (!controller.signal.aborted) setState({ status: 'ready', query, response })
    } catch (error) {
      if (controller.signal.aborted) return
      const loginUrl = loginUrlOf(error)
      if (loginUrl) window.location.assign(loginUrl)
      else setState({
        status: 'error',
        query,
        message: error instanceof Error && error.message ? error.message : undefined,
      })
    }
  }

  function reset() {
    requestRef.current?.abort()
    setState(null)
    setActive(0)
    resultsRef.current?.scrollTo(0, 0)
  }

  function chooseScope(next: Scope) {
    if (scope !== next) {
      reset()
      setScope(next)
      if (text && (next === 'WEB' || next === 'RAG')) void runSearch(text, next)
    }
    inputRef.current?.focus({ preventScroll: true })
  }

  function blocked(target: Target) {
    return creating && target.kind !== 'dashboard' && target.kind !== 'search'
  }

  function activate(target: Target) {
    if (blocked(target)) return
    if (target.kind === 'search') chooseScope(target.scope)
    else onSelect(target)
  }

  const site = useSiteSettings()
  const placeholder = scope === 'all' ? '搜索 ' + site.name : '搜索' + scopes[scope]
  const selectedId = items.length ? 'home-option-' + selected : undefined
  return <dialog
    ref={dialogRef}
    id="rukksh-home-search"
    className="rukksh-surface sl-search"
    aria-label={'搜索 ' + site.name}
    onCancel={event => { event.preventDefault(); onClose() }}
    onPointerDown={event => { backdropPress.current = event.target === event.currentTarget }}
    onClick={event => { if (backdropPress.current && event.target === event.currentTarget) onClose() }}
    onKeyDown={event => {
      const composing = event.nativeEvent.isComposing || event.keyCode === 229
      if (event.key === 'Enter' && composing) event.preventDefault()
      if (event.key !== 'Escape') return
      event.preventDefault()
      if (!composing) onClose()
    }}
  >
    <div className="sl-search__stack">
      <form role="search" className="sl-search__field" onSubmit={event => {
        event.preventDefault()
        if (remote) {
          if (text && !loading) void runSearch(text, scope)
        } else if (items[selected]) activate(items[selected].target)
      }}>
        <input
          ref={inputRef}
          type="search"
          role={remote ? 'searchbox' : 'combobox'}
          aria-expanded={remote ? undefined : true}
          aria-controls={remote ? undefined : 'home-search-options'}
          aria-activedescendant={selectedId}
          aria-autocomplete={remote ? undefined : 'list'}
          enterKeyHint="search"
          aria-label="搜索关键词"
          placeholder={placeholder}
          value={query}
          autoComplete="off"
          onChange={event => { reset(); setQuery(event.target.value) }}
          onKeyDown={event => {
            if (event.nativeEvent.isComposing || event.keyCode === 229 || !items.length) return
            if (event.key !== 'ArrowDown' && event.key !== 'ArrowUp') return
            event.preventDefault()
            const next = (selected + (event.key === 'ArrowDown' ? 1 : -1) + items.length) % items.length
            setActive(next)
            document.getElementById('home-option-' + next)?.scrollIntoView({ block: 'nearest' })
          }}
        />
        {query && <button type="button" aria-label="清空搜索" title="清空" onClick={() => {
          reset()
          setQuery('')
          inputRef.current?.focus()
        }}><X size={16} /></button>}
        {remote && text && <button type="submit" aria-label="提交搜索" title="搜索（Enter）" disabled={loading}>
          <CornerDownLeft size={17} />
        </button>}
        {!query && <button type="button" className="sl-search__close" aria-label="关闭搜索" title="关闭搜索（Esc）" onClick={onClose}>
          <X size={17} />
        </button>}
      </form>
      <div ref={resultsRef} className="sl-search__results scrollbar-slim" aria-busy={loading}>
        {!remote ? <div id="home-search-options" role="listbox" aria-label="搜索结果">
          {sections.map(section => <section key={section.label} role="group" aria-label={section.label}>
            <h2>{section.label}</h2>
            {section.items.map((item, offset) => {
              const i = section.start + offset
              return <button key={i} type="button" role="option" tabIndex={-1} id={'home-option-' + i}
                className="sl-search__option" aria-selected={selected === i} disabled={blocked(item.target)}
                onMouseDown={event => event.preventDefault()} onMouseMove={() => setActive(i)}
                onClick={() => activate(item.target)}>
                <AppIcon name={item.icon} />
                <span>{item.title}</span>
                {item.detail && <small>{item.detail}</small>}
                {selected === i && !item.detail && <kbd aria-hidden="true"><CornerDownLeft size={13} /></kbd>}
              </button>
            })}
          </section>)}
          {!items.length && <p role="status" className="sl-search__message">{text ? '没有匹配的' : '暂无'}{scopes[scope]}</p>}
        </div> : <>
          {!state && <p className="sl-search__message">{text ? '按回车搜索' + scopes[scope] : '输入关键词搜索' + scopes[scope]}</p>}
          {loading && <p className="sl-search__message" role="status">正在搜索…</p>}
          {state?.status === 'error' && <div className="sl-search__message">
            <span role="alert" className="sl-search__error">{state.message ? `搜索失败：${state.message}` : '搜索失败。'}</span>
            <button type="button" onClick={() => void runSearch(state.query, scope)}>重试</button>
          </div>}
          {state?.status === 'ready' && <>
            <span className="sr-only" role="status">找到 {scope === 'RAG' ? state.response.hits.length : state.response.web?.results.length ?? 0} 条结果</span>
            <SearchMatches rag={scope === 'RAG'} query={state.query} response={state.response} />
          </>}
        </>}
      </div>
      <div className="sl-search__modes" role="group" aria-label="搜索范围">
        {(Object.keys(scopes) as Scope[]).map(key => <button key={key} type="button"
          aria-pressed={scope === key} onClick={() => chooseScope(key)}>{scopes[key]}</button>)}
      </div>
    </div>
  </dialog>
}
