import { useAsyncRead } from '../components/useAsyncRead'
import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react'
import { AppIcon } from '../components/AppIcon'
import { ModelBrandIcon } from '../components/ModelBrandIcon'
import {
  createModel,
  deleteModel,
  fetchModelContextWindow,
  getSettings,
  loginUrlOf,
  resetKnowledgeBase,
  saveDefaults,
  saveEmbedding,
  saveRerank,
  testEmbedding,
  testModelChat,
  testRerank,
  updateModel,
  type EmbeddingView,
  type ModelApiFormat,
  type ModelRequest,
  type ModelView,
  type RerankView,
  type SettingsView,
} from '../api/client'
import FloatWindow from '../components/FloatWindow'
import TtsPanel from '../components/TtsPanel'
import ComfyUiPanel from '../components/ComfyUiPanel'
import DeepSeekWebPanel from '../components/DeepSeekWebPanel'
import DeepSeekBalance from '../components/DeepSeekBalance'
import { isOfficialDeepSeek } from '../api/deepseekBalance'
import { PortalAppearanceContext } from '../components/portalAppearance'
import { Switch } from '../components/Switch'
import Toast from '../components/Toast'
import { useConfirmDialog } from '../components/useConfirmDialog'
import { btnDanger, btnPrimary, btnQuiet, miniBtn } from '../components/buttonStyles'
import { ModeBtn, Select } from '../components/formKit'
import { Badge } from '../components/PageElements'
import { Field, Panel } from '../components/SettingsFields'
import { DraftNotice } from '../components/DraftNotice'
import { LoadState } from '../components/LoadState'
import { resetWindowStates, useDraftState, useRememberedState } from '../components/windowState'
import { useDashboardWindow } from './dashboard/dashboardContext'
import PromptsPanel from './PromptsPanel'
import SettingsTabs, { SettingsTabPanel, type SettingsTab } from './settings/SettingsTabs'
import ClientSharingPanel from './settings/ClientSharingPanel'
import DeploymentPanels from './settings/DeploymentPanels'
import { deploymentTabs } from './settings/deploymentTabs'
import SiteSettingsPanel from './settings/SiteSettingsPanel'
import SystemObservatoryPanel from './settings/SystemObservatoryPanel'
import SystemToolsPanel from './settings/SystemToolsPanel'
import './settings/settings.css'
import './settings/systemPanels.css'

const SETTINGS_SECTIONS: SettingsTab[] = [
  { id: 'settings-models', text: '大模型', icon: 'sparkles', group: '模型与服务' },
  { id: 'settings-embedding', text: 'Embedding', icon: 'graph', group: '模型与服务' },
  { id: 'settings-rerank', text: 'Rerank', icon: 'analyze', group: '模型与服务' },
  { id: 'settings-deepseek-web', text: 'DeepSeek Search', icon: 'globe', group: '模型与服务' },
  { id: 'settings-tts', text: 'TTS 语音', icon: 'dictation', group: '模型与服务' },
  { id: 'settings-comfyui', text: 'ComfyUI 绘图', icon: 'image', group: '模型与服务' },
  { id: 'settings-site', text: '实例站点', icon: 'site', group: '系统与数据' },
  { id: 'settings-client', text: '设备信息', icon: 'appearance-system', group: '系统与数据' },
  ...deploymentTabs.map(tab => ({ ...tab, group: '系统与数据' })),
  { id: 'system-dashboard', text: '观测台', icon: 'activity', group: '运行与维护' },
  { id: 'system-tools', text: '工具', icon: 'wrench', group: '运行与维护' },
  { id: 'system-dev', text: '开发者选项', icon: 'terminal', group: '运行与维护' },
  { id: 'settings-danger', text: '危险操作', icon: 'alert', group: '运行与维护' },
]

function initialSettingsTab(href: string | undefined): string {
  if (href) {
    const queryIndex = href.indexOf('?')
    if (queryIndex >= 0) {
      const requested = new URLSearchParams(href.slice(queryIndex + 1)).get('tab')
      if (requested && SETTINGS_SECTIONS.some(section => section.id === requested)) {
        return requested
      }
    }
  }
  return SETTINGS_SECTIONS[0].id
}

const OPENAI_FORMAT: ModelApiFormat = 'openai-chat-completions'
const ANTHROPIC_FORMAT: ModelApiFormat = 'anthropic-messages'
const GOOGLE_FORMAT: ModelApiFormat = 'google-ai'
const MODEL_FORMAT_OPTIONS = [
  { value: OPENAI_FORMAT, label: 'OpenAI Chat Completions' },
  { value: ANTHROPIC_FORMAT, label: 'Anthropic Messages' },
  { value: GOOGLE_FORMAT, label: 'Google AI API' },
]

function normalizeApiFormat(value: string | undefined): ModelApiFormat {
  if (value === ANTHROPIC_FORMAT) return ANTHROPIC_FORMAT
  if (value === GOOGLE_FORMAT) return GOOGLE_FORMAT
  return OPENAI_FORMAT
}

/** Embedding 表单草稿（可编辑态） */
type EmbDraft = {
  mode: 'llm' | 'custom'
  llmModelId: string
  baseUrl: string
  apiKey: string
  model: string
}

function draftFromEmbedding(e: EmbeddingView): EmbDraft {
  return {
    mode: e.mode,
    llmModelId: e.llmModelId ?? 'env',
    baseUrl: e.baseUrl ?? '',
    apiKey: e.apiKey ?? '',
    model: e.model ?? '',
  }
}

/** Rerank 表单草稿（可编辑态）；mode=off 表示关闭精排 */
type RnkDraft = {
  mode: 'llm' | 'custom' | 'off'
  resumeMode?: EmbDraft['mode']
  llmModelId: string
  baseUrl: string
  apiKey: string
  model: string
}

function draftFromRerank(r: RerankView): RnkDraft {
  const resumeMode: EmbDraft['mode'] = r.baseUrl || r.apiKey ? 'custom' : 'llm'
  return {
    mode: r.mode,
    ...(r.mode === 'off' && { resumeMode }),
    llmModelId: r.llmModelId ?? 'env',
    baseUrl: r.baseUrl ?? '',
    apiKey: r.apiKey ?? '',
    model: r.model ?? '',
  }
}

function rerankEndpointMode(draft: RnkDraft): EmbDraft['mode'] {
  return draft.mode === 'off'
    ? draft.resumeMode ?? (draft.baseUrl || draft.apiKey ? 'custom' : 'llm')
    : draft.mode
}

function toggleRerank(draft: RnkDraft): RnkDraft {
  if (draft.mode !== 'off') return { ...draft, mode: 'off', resumeMode: draft.mode }
  const { resumeMode: _, ...fields } = draft
  return { ...fields, mode: rerankEndpointMode(draft) }
}

/** api-key 脱敏展示：仅保留头尾少量字符 */
function maskKey(k: string): string {
  if (!k) return '—'
  if (k.length <= 8) return '••••••'
  return `${k.slice(0, 3)}••••${k.slice(-4)}`
}

/** 上下文窗口标签：262144 → 256K（1024 进制）、200000 → 200K（1000 进制）、1048576 → 1M */
function ctxLabel(n: number | null | undefined): string | null {
  if (n == null || n <= 0) return null
  if (n < 1000) return String(n)
  const k = n / (n % 1024 === 0 ? 1024 : 1000)
  if (k >= 1000) return `${+(k / 1000).toFixed(1)}M`
  return `${+k.toFixed(k >= 100 ? 0 : 1)}K`
}

function draftFromModel(initial: ModelView | null) {
  const windowTokens = initial?.contextWindow
  return {
    name: initial?.name ?? '',
    baseUrl: initial?.baseUrl ?? '',
    apiKey: initial?.apiKey ?? '',
    model: initial?.model ?? '',
    apiFormat: initial?.apiFormat ?? OPENAI_FORMAT,
    contextWindow: windowTokens != null && windowTokens > 0 ? String(windowTokens) : '',
    maxOutputTokens: initial?.maxOutputTokens != null ? String(initial.maxOutputTokens) : '',
  }
}

/** 添加 / 编辑模型弹窗 */
function ModelDialog({
  initial,
  busy,
  loading,
  onClose,
  onSubmit,
}: {
  initial: ModelView | null
  busy: boolean
  loading: boolean
  onClose: () => void
  onSubmit: (req: ModelRequest) => Promise<boolean>
}) {
  const [modelDraft, setModelDraft, modelDraftState] = useDraftState(`settings:model:${initial?.id ?? 'new'}`, () => draftFromModel(initial))
  const { name, baseUrl, apiKey, model, contextWindow } = modelDraft
  const apiFormat = normalizeApiFormat(modelDraft.apiFormat)
  const usesAnthropic = apiFormat === ANTHROPIC_FORMAT
  const usesGoogle = apiFormat === GOOGLE_FORMAT
  const maxOutputTokens = modelDraft.maxOutputTokens ?? ''
  const initializeModelDraft = modelDraftState.initialize
  const setName = (value: string) => setModelDraft(v => ({ ...v, name: value }))
  const setBaseUrl = (value: string) => setModelDraft(v => ({ ...v, baseUrl: value }))
  const setApiKey = (value: string) => setModelDraft(v => ({ ...v, apiKey: value }))
  const setModel = (value: string) => setModelDraft(v => ({ ...v, model: value }))
  const setContextWindow = (value: string) => setModelDraft(v => ({ ...v, contextWindow: value }))
  // Probe missing values as a suggestion without modifying the user's draft.
  const initialFormat = normalizeApiFormat(initial?.apiFormat)
  const canProbeFormat = apiFormat === OPENAI_FORMAT || apiFormat === GOOGLE_FORMAT
  const probeEndpoint = canProbeFormat && initial && initialFormat === apiFormat
    && baseUrl === initial.baseUrl && apiKey === initial.apiKey && model === initial.model
    ? initial : null
  const canProbe = probeEndpoint && !(probeEndpoint.contextWindow && probeEndpoint.contextWindow > 0)
    && baseUrl.trim() && apiKey.trim() && model.trim()
  const readWindow = useCallback(async () => {
    const { contextWindow: found } = await fetchModelContextWindow({ baseUrl, apiKey, model, apiFormat })
    return found != null && Number.isInteger(found) && found > 0 && found <= 2_147_483_647 ? found : null
  }, [baseUrl, apiKey, model, apiFormat])
  const { data: suggestion, loading: detecting } = useAsyncRead(canProbe ? readWindow : null)
  const win = contextWindow.trim() ? Number(contextWindow.trim()) : suggestion
  const output = maxOutputTokens.trim() ? Number(maxOutputTokens.trim()) : null
  const invalidWindow = win !== null && (!Number.isInteger(win) || win < 1 || win > 2_147_483_647)
  const invalidOutput = output !== null && (!Number.isInteger(output) || output < 1 || output > 1_000_000)
  const valid = !!(name.trim() && baseUrl.trim() && apiKey.trim() && model.trim()) && !invalidWindow && !invalidOutput

  useEffect(() => {
    initializeModelDraft(draftFromModel(initial))
  }, [initial, initializeModelDraft])

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (!valid || busy || loading) return
    const saved = await onSubmit({
      name: name.trim(),
      baseUrl: baseUrl.trim(),
      apiKey: apiKey.trim(),
      model: model.trim(),
      apiFormat,
      contextWindow: win,
      maxOutputTokens: output,
    })
    if (saved) modelDraftState.accept(initial ? modelDraft : draftFromModel(null), modelDraft)
  }

  return (
    <FloatWindow title={initial ? '编辑模型' : '添加模型'} onClose={onClose} width={480}>
      <form onSubmit={submit} className="space-y-3">
        <DraftNotice dirty={modelDraftState.dirty} onDiscard={modelDraftState.discard} disabled={busy} />
        <fieldset className="space-y-3" disabled={busy}>
          <div className="flex flex-wrap gap-2">
            <button type="button" className={btnQuiet()} disabled={busy} onClick={() => setModelDraft(current => ({
              ...current,
              apiFormat: OPENAI_FORMAT,
              baseUrl: 'https://api.deepseek.com',
              name: !current.name || current.name === 'Gemini 4 Neon' ? 'DeepSeek' : current.name,
              model: !current.model || current.model === 'gemini-4-neon' ? 'deepseek-flash' : current.model,
            }))}>使用 DeepSeek 官方端点</button>
            <button type="button" className={btnQuiet()} disabled={busy} onClick={() => setModelDraft(current => ({
              ...current,
              apiFormat: GOOGLE_FORMAT,
              baseUrl: 'https://generativelanguage.googleapis.com/v1beta',
              name: !current.name || current.name === 'DeepSeek' ? 'Gemini 4 Neon' : current.name,
              model: !current.model || current.model === 'deepseek-flash' ? 'gemini-4-neon' : current.model,
              contextWindow: current.contextWindow || '1048576',
              maxOutputTokens: current.maxOutputTokens || '65536',
            }))}>使用 Google AI（Gemini 4 Neon）</button>
          </div>
          <Field label="名称" hint="用于在列表中区分，例如 Gemini 4 Neon / GPT-4o / 本地 vLLM">
            <input
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder={usesGoogle ? 'Gemini 4 Neon' : 'GPT-4o'}
              autoFocus
            />
          </Field>
          <Field label="API 格式" wrap={false}>
            <Select
              label="API 格式"
              value={apiFormat}
              onChange={value => setModelDraft(current => ({ ...current, apiFormat: normalizeApiFormat(value) }))}
              options={MODEL_FORMAT_OPTIONS}
              disabled={busy}
            />
          </Field>
          <Field label="Base URL" hint={usesAnthropic
            ? '支持 Bedrock 的 /anthropic 基础路径，也可粘贴完整的 /anthropic/v1/messages 地址。'
            : usesGoogle
              ? 'Google AI API 根地址，默认 https://generativelanguage.googleapis.com/v1beta，也支持自定义反向代理。'
              : isOfficialDeepSeek(baseUrl)
                ? '已识别 DeepSeek 官方端点；保存后自动查询账户余额。支持根地址或 /v1。'
                : 'OpenAI Compatible 接口根地址，通常以 /v1 结尾'}>
            <input
              value={baseUrl}
              onChange={(e) => setBaseUrl(e.target.value)}
              className="font-mono"
              placeholder={usesAnthropic
                ? 'https://bedrock-mantle.us-east-1.api.aws/anthropic/v1/messages'
                : usesGoogle
                  ? 'https://generativelanguage.googleapis.com/v1beta'
                  : 'https://api.openai.com/v1'}
              spellCheck={false}
            />
          </Field>
          <Field label="API Key" hint={usesAnthropic
            ? '连接 Bedrock 时填写 Amazon Bedrock API Key。'
            : usesGoogle
              ? '填写 Google AI Studio API Key（通过 x-goog-api-key 请求头发送）。'
              : undefined}>
            <input
              type="password"
              value={apiKey}
              onChange={(e) => setApiKey(e.target.value)}
              className="font-mono"
              placeholder={usesAnthropic ? undefined : usesGoogle ? 'AIza...' : 'sk-...'}
              spellCheck={false}
              autoComplete="off"
            />
          </Field>
          <Field label="模型名" hint={usesAnthropic
            ? '使用 Bedrock 时填写 AWS 模型卡对应端点的模型 ID 或推理配置文件 ID。'
            : usesGoogle
              ? 'Gemini 模型 ID，例如 gemini-4-neon（支持低/中/高/极高思考强度）。'
              : '请求体 model 字段，例如 gpt-4o / deepseek-chat'}>
            <input
              value={model}
              onChange={(e) => setModel(e.target.value)}
              className="font-mono"
              placeholder={usesAnthropic ? undefined : usesGoogle ? 'gemini-4-neon' : 'gpt-4o'}
              spellCheck={false}
            />
          </Field>
          <Field
            label="上下文窗口"
            hint={
              invalidWindow
                ? '请输入 1 至 2147483647 的整数。'
                : usesAnthropic
                  ? '按模型文档填写 token 数，留空使用默认值 262144。'
                  : detecting
                    ? '正在从模型 API 获取上下文窗口 …'
                    : usesGoogle
                      ? 'token 数；留空则保存时自动从 Google AI API（/models/{model}）获取，Gemini 4 Neon 为 1048576。'
                      : 'token 数；留空则保存时自动从模型 API（/models）获取，取不到用默认值 262144'
            }
          >
            <input
              value={contextWindow}
              onChange={(e) => setContextWindow(e.target.value.replace(/[^\d]/g, ''))}
              className="font-mono"
              placeholder={usesAnthropic ? '262144' : suggestion !== null ? `自动 · ${suggestion}` : detecting ? '获取中 …' : usesGoogle ? '自动获取（如 1048576）' : '自动获取'}
              aria-invalid={invalidWindow || undefined}
              inputMode="numeric"
              spellCheck={false}
            />
          </Field>
          <Field label="单次输出上限" hint={invalidOutput
            ? '请输入 1 至 1000000 的整数。'
            : usesAnthropic
              ? '聊天和编码使用的最大输出 token 数，留空使用 8192。'
              : usesGoogle
                ? '聊天和编码使用的 maxOutputTokens 上限；留空跟随模型默认（Gemini 4 Neon 默认 65536）。'
                : '编码任务使用的 token 数；留空使用模型服务默认。'}>
            <input aria-label="单次输出上限" value={maxOutputTokens} onChange={e => setModelDraft(current => ({ ...current, maxOutputTokens: e.target.value.replace(/[^\d]/g, '') }))} className="font-mono" placeholder={usesAnthropic ? '8192' : '跟随模型服务'} inputMode="numeric" spellCheck={false} aria-invalid={invalidOutput || undefined} />
          </Field>
        </fieldset>
        <div className="flex justify-end gap-2 pt-1">
          <button type="button" className={btnQuiet('rounded-md')} onClick={onClose}>
            {modelDraftState.dirty ? '保留草稿并关闭' : '关闭'}
          </button>
          <button
            type="submit"
            className={btnPrimary('rounded-md')}
            disabled={!valid || busy || loading}
          >
            {busy ? '保存中 …' : '保存'}
          </button>
        </div>
      </form>
    </FloatWindow>
  )
}

/** 重置知识库弹窗：须输入「确认」二字方可提交的二次确认 */
function ResetKnowledgeDialog({
  busy,
  onClose,
  onSubmit,
}: {
  busy: boolean
  onClose: () => void
  onSubmit: (deleteProjectKnowledge: boolean) => void
}) {
  const [text, setText] = useState('')
  const [deleteProjectKnowledge, setDeleteProjectKnowledge] = useState(false)
  const confirmed = text.trim() === '确认'

  const submit = (e: FormEvent) => {
    e.preventDefault()
    if (!confirmed || busy) return
    onSubmit(deleteProjectKnowledge)
  }

  return (
    <FloatWindow title="重置知识库与记忆" onClose={() => { if(!busy) onClose() }} width={540}>
      <form onSubmit={submit} className="space-y-3">
        <p className="text-base leading-relaxed text-fg">
          此操作将删除知识索引与图谱学习内容，并清除派生记忆、用户画像与候选、共享授权、
          工作集、记忆快照、召回留痕、提炼队列及原始经历副本。任务记忆检查点和相关向量一并清除。
          <span className="font-semibold text-danger">此操作不可恢复。</span>
        </p>
        <label className="flex items-start gap-3 rounded-md border border-line p-3 text-base leading-relaxed">
          <input type="checkbox" className="mt-1 h-4 w-4 shrink-0" checked={deleteProjectKnowledge} disabled={busy} onChange={e=>setDeleteProjectKnowledge(e.target.checked)} />
          <span>同时删除项目知识文档及全部历史版本<span className="mt-1 block text-sm text-muted">这是项目积累的成果。未勾选时正文与版本会保留，相关项目文档仍会出现在记忆目录。</span></span>
        </label>
        <p className="text-sm leading-relaxed text-muted">聊天与执行记录、文档原件、项目协作记录、模型配置保留；旧会话仍含历史内容。系统基础锚点会重建，防止旧任务回写的无正文标记会保留。请先结束正在运行的 Agent 执行。</p>
        <Field label="输入「确认」二字以继续">
          <input
            value={text}
            onChange={(e) => setText(e.target.value)}
            placeholder="确认"
            spellCheck={false}
            autoComplete="off"
            autoFocus
          />
        </Field>
        <div className="flex justify-end gap-2 pt-1">
          <button type="button" className={btnQuiet('rounded-md')} disabled={busy} onClick={onClose}>
            取消
          </button>
          <button type="submit" className={btnDanger('rounded-md')} disabled={!confirmed || busy}>
            {busy ? '重置中 …' : '确认重置'}
          </button>
        </div>
      </form>
    </FloatWindow>
  )
}

export default function Settings() {
  return (
    <PortalAppearanceContext value="rukksh-surface sl-settings-popover">
      <SettingsContent />
    </PortalAppearanceContext>
  )
}

function SettingsContent() {
  const dashboard = useDashboardWindow()
  const contentRef = useRef<HTMLDivElement>(null)
  const [activeTab, setActiveTab] = useState(() => initialSettingsTab(dashboard?.activeHref))
  const [visitedTabs, setVisitedTabs] = useState(() => new Set([initialSettingsTab(dashboard?.activeHref)]))
  const [data, setData] = useRememberedState<SettingsView | null>('settings:data', null)
  const [loadErr, setLoadErr] = useState<string | null>(null)
  const [busy, setBusy] = useRememberedState('settings:busy', false)
  const [toast, setToast] = useState<{ kind: 'success' | 'error'; msg: string } | null>(null)

  const [modelDlg, setModelDlg] = useRememberedState<{ open: boolean; editing: ModelView | null }>('settings:model-dialog', {
    open: false,
    editing: null,
  })
  /* 重置知识库确认弹窗 */
  const [resetOpen, setResetOpen] = useState(false)
  const [emb, setEmb, embDraft] = useDraftState<EmbDraft>('settings:embedding', {
    mode: 'llm',
    llmModelId: 'env',
    baseUrl: '',
    apiKey: '',
    model: '',
  })
  const [rnk, setRnk, rnkDraft] = useDraftState<RnkDraft>('settings:rerank', {
    mode: 'llm',
    llmModelId: 'env',
    baseUrl: '',
    apiKey: '',
    model: '',
  })
  /* 正在做连通性测试的模型 id（同一时刻只允许一个测试） */
  const [testingId, setTestingId] = useState<string | null>(null)
  /* 正在做连通性测试的 Embedding / Rerank 表单区块 */
  const [testingRag, setTestingRag] = useState<'emb' | 'rnk' | null>(null)
  /* 任一测试进行中（测试按钮互斥，避免同时打多条探针） */
  const testing = testingId !== null || testingRag !== null
  const [loading, setLoading] = useState(true)
  const [retry, setRetry] = useState(0)
  const actionPending = busy || loading
  const initializeEmb = embDraft.initialize
  const initializeRnk = rnkDraft.initialize

  const fail = (e: unknown): void => {
    const loginUrl = loginUrlOf(e)
    if (loginUrl) {
      window.location.assign(loginUrl)
      return
    }
    setToast({ kind: 'error', msg: e instanceof Error ? e.message : String(e) })
  }

  useEffect(() => {
    let alive = true
    getSettings()
      .then((v) => {
        if (!alive) return
        setData(v)
        initializeEmb(draftFromEmbedding(v.embedding))
        initializeRnk(draftFromRerank(v.rerank))
        setLoadErr(null)
      })
      .catch((e: unknown) => {
        if (!alive) return
        const loginUrl = loginUrlOf(e)
        if (loginUrl) {
          window.location.assign(loginUrl)
          return
        }
        setLoadErr(e instanceof Error ? e.message : String(e))
      })
      .finally(() => { if (alive) setLoading(false) })
    return () => {
      alive = false
    }
  }, [retry, initializeEmb, initializeRnk, setData])

  /** 统一提交：成功后以后端返回的最新视图覆盖本地，并提示结果 */
  const run = async (fn: () => Promise<SettingsView>, ok: string): Promise<boolean> => {
    if (actionPending) return false
    setBusy(true)
    try {
      setData(await fn())
      setToast({ kind: 'success', msg: ok })
      return true
    } catch (e) {
      fail(e)
      return false
    } finally {
      setBusy(false)
    }
  }

  const submitModel = async (req: ModelRequest) => {
    const editing = modelDlg.editing
    const saved = await run(
      () => (editing ? updateModel(editing.id, req) : createModel(req)),
      editing ? '模型已更新' : '模型已添加',
    )
    if (saved) setModelDlg({ open: false, editing: null })
    return saved
  }

  const { confirm: confirmDeleteModel, dialog: deleteModelDialog } = useConfirmDialog()

  const removeModel = async (m: ModelView) => {
    const ok = await confirmDeleteModel({
      title: `删除模型「${m.name}」？`,
      description: '删除后该端点配置将被移除，已绑定该模型的智能体需重新选择模型。',
      confirmLabel: '删除模型',
      danger: true,
    })
    if (!ok) return
    void run(() => deleteModel(m.id), '模型已删除').then(saved => {
      if (!saved) return
      resetWindowStates(`settings:model:${m.id}`)
      if (modelDlg.editing?.id === m.id) setModelDlg({ open: false, editing: null })
    })
  }

  /** 连通性测试：基于基准对话验证该模型接口能否正常返回（不改设置数据，独立于 busy） */
  const testModel = async (m: ModelView) => {
    setTestingId(m.id)
    try {
      const r = await testModelChat(m.id)
      const name = m.name || m.model || '.env'
      if (r.ok) {
        setToast({
          kind: 'success',
          msg: `「${name}」接口正常（${(r.elapsedMs / 1000).toFixed(1)}s）：${r.reply ?? ''}`,
        })
      } else {
        setToast({ kind: 'error', msg: `「${name}」接口异常：${r.error ?? '未知错误'}` })
      }
    } catch (e) {
      fail(e)
    } finally {
      setTestingId(null)
    }
  }

  /** Embedding 连通性测试：按表单当前草稿端点向量化一条探针文本（不改设置数据，独立于 busy） */
  const testEmb = async () => {
    setTestingRag('emb')
    try {
      const custom = emb.mode === 'custom'
      const r = await testEmbedding({
        mode: emb.mode,
        llmModelId: custom ? null : emb.llmModelId,
        baseUrl: custom ? emb.baseUrl.trim() : null,
        apiKey: custom ? emb.apiKey.trim() : null,
        model: emb.model.trim(),
      })
      if (r.ok) {
        setToast({
          kind: 'success',
          msg: `Embedding 接口正常（${(r.elapsedMs / 1000).toFixed(1)}s）：${r.detail ?? ''}`,
        })
      } else {
        setToast({ kind: 'error', msg: `Embedding 接口异常：${r.error ?? '未知错误'}` })
      }
    } catch (e) {
      fail(e)
    } finally {
      setTestingRag(null)
    }
  }

  /** Rerank 连通性测试：按表单当前草稿端点对探针文档打分（不改设置数据，独立于 busy） */
  const testRnk = async () => {
    setTestingRag('rnk')
    try {
      const custom = rnk.mode === 'custom'
      const r = await testRerank({
        mode: rnk.mode,
        llmModelId: custom ? null : rnk.llmModelId,
        baseUrl: custom ? rnk.baseUrl.trim() : null,
        apiKey: custom ? rnk.apiKey.trim() : null,
        model: rnk.model.trim(),
      })
      if (r.ok) {
        setToast({
          kind: 'success',
          msg: `Rerank 接口正常（${(r.elapsedMs / 1000).toFixed(1)}s）：${r.detail ?? ''}`,
        })
      } else {
        setToast({ kind: 'error', msg: `Rerank 接口异常：${r.error ?? '未知错误'}` })
      }
    } catch (e) {
      fail(e)
    } finally {
      setTestingRag(null)
    }
  }

  const setDefaultModel = (id: string) => {
    void run(() => saveDefaults({ modelId: id }), '已设为默认模型')
  }

  const saveEmb = async () => {
    if (actionPending) return
    setBusy(true)
    try {
      const custom = emb.mode === 'custom'
      const v = await saveEmbedding({
        mode: emb.mode,
        llmModelId: custom ? null : emb.llmModelId,
        baseUrl: custom ? emb.baseUrl.trim() : null,
        apiKey: custom ? emb.apiKey.trim() : null,
        model: emb.model.trim(),
      })
      setData(v)
      embDraft.accept(draftFromEmbedding(v.embedding), emb)
      setToast({ kind: 'success', msg: 'Embedding 配置已保存' })
    } catch (e) {
      fail(e)
    } finally {
      setBusy(false)
    }
  }

  const modelOptions = (data?.models ?? []).map((model) => ({
    value: model.id,
    label: model.name || model.model || '.env',
  }))
  const embEndpointAvailable = modelOptions.some(option => option.value === emb.llmModelId)
  const rnkEndpointAvailable = modelOptions.some(option => option.value === rnk.llmModelId)
  const endpointPlaceholder = modelOptions.length ? '选择可用端点' : '暂无可复用的端点'
  const embInvalid = !emb.model.trim() || (emb.mode === 'custom'
    ? !emb.baseUrl.trim() || !emb.apiKey.trim()
    : !embEndpointAvailable)

  const saveRnk = async () => {
    if (actionPending) return
    setBusy(true)
    try {
      const custom = rerankEndpointMode(rnk) === 'custom'
      const v = await saveRerank({
        mode: rnk.mode,
        llmModelId: custom ? null : rnk.llmModelId,
        baseUrl: custom ? rnk.baseUrl.trim() : null,
        apiKey: custom ? rnk.apiKey.trim() : null,
        model: rnk.model.trim(),
      })
      setData(v)
      rnkDraft.accept(draftFromRerank(v.rerank), rnk)
      setToast({
        kind: 'success',
        msg: rnk.mode === 'off' ? '已关闭 Rerank 精排' : 'Rerank 配置已保存',
      })
    } catch (e) {
      fail(e)
    } finally {
      setBusy(false)
    }
  }

  const rnkInvalid = rnk.mode !== 'off' && (!rnk.model.trim() || (rnk.mode === 'custom'
    ? !rnk.baseUrl.trim() || !rnk.apiKey.trim()
    : !rnkEndpointAvailable))

  /** 重置知识库：清空全部 chunk、图谱实体与关系，并连带清除整个记忆子系统及相关 embedding（二次确认弹窗内提交） */
  const doReset = async (deleteProjectKnowledge: boolean) => {
    if (actionPending) return
    setBusy(true)
    try {
      const r = await resetKnowledgeBase(deleteProjectKnowledge)
      resetWindowStates('analyze:', 'extract:', 'enhance:')
      window.dispatchEvent(new Event('rukksh:memory-reset'))
      setToast({
        kind: 'success',
        msg:
          `知识库已重置：删除 ${r.chunks} 个 chunk、${r.entities} 个实体、${r.relations} 条关系、` +
          `${r.memories} 条记忆（时序 ${r.memoryEvents} + 条目 ${r.memoryItems}）、` +
          `${r.candidates} 条画像候选、${r.shares} 条共享；清理 ${r.episodes ?? 0} 份经历、${r.ingestJobs ?? 0} 段提炼材料、` +
          `${r.checkpoints ?? 0} 个记忆检查点、${r.recallTraces ?? 0} 条召回留痕。` +
          (deleteProjectKnowledge ? `删除 ${r.deletedProjectDocuments ?? 0} 个项目文档版本。` : `保留 ${r.retainedProjectDocuments ?? 0} 个项目文档版本。`),
      })
      setResetOpen(false)
    } catch (e) {
      fail(e)
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="sl-settings">
      {data && <SettingsTabs items={SETTINGS_SECTIONS} active={activeTab} onChange={id => {
        if (id === activeTab) return
        contentRef.current?.scrollTo({ top: 0 })
        setActiveTab(id)
        setVisitedTabs(previous => previous.has(id) ? previous : new Set([...previous, id]))
      }} />}
      <div ref={contentRef} className="sl-settings__content scrollbar-slim">
        <LoadState loading={loading} error={loadErr} hasData={!!data} label="设置" onRetry={() => { if (!busy) { setLoading(true); setLoadErr(null); setRetry(v => v + 1) } }} />
        {data && (
          <>
            <SettingsTabPanel id="settings-models" active={activeTab}>
              <Panel title="大模型" meta={
                <button
                  type="button"
                  className={btnPrimary()}
                  disabled={actionPending}
                  onClick={() => setModelDlg({ open: true, editing: null })}
                >
                  <AppIcon name="plus" />
                  添加模型
                </button>
              }>
                <p className="text-sm leading-relaxed text-muted">
                  支持 OpenAI Chat Completions、Anthropic Messages 和 Google AI API。
                  {data.models.some(model => model.builtin) && '内置端点需在 .env 中修改。'}
                </p>
                <div className="sl-settings__model-list">
                  {data.models.length ? (
                    <p className="sl-settings__model-count">{data.models.length} 个端点</p>
                  ) : (
                    <div className="sl-settings__empty">
                      <AppIcon name="sparkles" size={24} />
                      <p className="font-semibold text-fg">还没有模型端点</p>
                      <p>点击「添加模型」，填写服务地址、API Key 和模型名称。</p>
                    </div>
                  )}
                  {data.models.map((m) => (
                    <div key={m.id} className="sl-settings__model">
                      <div className="sl-settings__model-title flex flex-wrap items-center gap-2">
                        <ModelBrandIcon model={m.model} size={20} />
                        <span className="text-base font-semibold text-fg">
                          {m.name || m.model || '.env'}
                        </span>
                        {data.defaultModelId === m.id && <Badge tone="accent">默认</Badge>}
                        {m.builtin && <Badge>内置</Badge>}
                      </div>
                      <div className="w-full min-w-0">
                        <div className="sl-settings__model-meta">
                          {m.name && m.model && m.name !== m.model && <span className="font-mono">{m.model}</span>}
                          {m.apiFormat === ANTHROPIC_FORMAT && <Badge>Anthropic Messages</Badge>}
                          {m.apiFormat === GOOGLE_FORMAT && <Badge>Google AI API</Badge>}
                          {ctxLabel(m.contextWindow) && (
                            <Badge>上下文 {ctxLabel(m.contextWindow)}</Badge>
                          )}
                          {m.maxOutputTokens != null && m.maxOutputTokens > 0 && <Badge>{m.apiFormat === ANTHROPIC_FORMAT || m.apiFormat === GOOGLE_FORMAT ? '输出' : '编码输出'} {ctxLabel(m.maxOutputTokens)}</Badge>}
                        </div>
                        <p className="font-mono text-xs text-faint">
                          {m.baseUrl || '未配置服务地址'}
                        </p>
                        <p className="mt-0.5 font-mono text-xs text-hint">API Key {maskKey(m.apiKey)}</p>
                      </div>
                      <div className="sl-settings__model-actions">
                        <button
                          type="button"
                          className={miniBtn}
                          disabled={actionPending || testing}
                          onClick={() => void testModel(m)}
                        >
                          {testingId === m.id ? '测试中 …' : '测试'}
                        </button>
                        {data.defaultModelId !== m.id && (
                          <button
                            type="button"
                            className={miniBtn}
                            disabled={actionPending}
                            onClick={() => setDefaultModel(m.id)}
                          >
                            设为默认
                          </button>
                        )}
                        {!m.builtin && (
                          <>
                            <button
                              type="button"
                              className={miniBtn}
                              disabled={actionPending}
                              onClick={() => setModelDlg({ open: true, editing: m })}
                            >
                              编辑
                            </button>
                            <button
                              type="button"
                              className={btnDanger('ui-btn--sm')}
                              disabled={actionPending}
                              onClick={() => removeModel(m)}
                            >
                              删除
                            </button>
                          </>
                        )}
                      </div>
                      {isOfficialDeepSeek(m.baseUrl) && <div className="w-full basis-full"><DeepSeekBalance path={`/api/settings/models/${encodeURIComponent(m.id)}/balance`} revision={m} /></div>}
                    </div>
                  ))}
                </div>
              </Panel>
            </SettingsTabPanel>
            <SettingsTabPanel id="settings-embedding" active={activeTab}>
              <Panel title="Embedding">
                <p className="text-sm leading-relaxed text-muted">
                  将文本转换为向量，用于检索相关内容。
                </p>
                <div className="sl-settings__modes">
                  <ModeBtn
                    active={emb.mode === 'llm'}
                    title="复用大模型端点"
                    desc="使用已有的服务地址和 API Key"
                    onClick={() => setEmb((v) => ({ ...v, mode: 'llm' }))}
                  />
                  <ModeBtn
                    active={emb.mode === 'custom'}
                    title="独立端点"
                    desc="单独填写服务地址和 API Key"
                    onClick={() => setEmb((v) => ({ ...v, mode: 'custom' }))}
                  />
                </div>

                <div className="mt-4 space-y-3">
                  {emb.mode === 'llm' ? (
                    <Field label="复用模型端点" wrap={false}>
                      <Select
                        label="复用模型端点"
                        value={emb.llmModelId}
                        onChange={(v) => setEmb((prev) => ({ ...prev, llmModelId: v }))}
                        options={modelOptions}
                        placeholder={endpointPlaceholder}
                        disabled={modelOptions.length === 0}
                      />
                    </Field>
                  ) : (
                    <>
                      <Field label="Base URL">
                        <input
                          value={emb.baseUrl}
                          onChange={(e) => setEmb((v) => ({ ...v, baseUrl: e.target.value }))}
                          className="font-mono"
                          placeholder="https://api.openai.com/v1"
                          spellCheck={false}
                        />
                      </Field>
                      <Field label="API Key">
                        <input
                          type="password"
                          value={emb.apiKey}
                          onChange={(e) => setEmb((v) => ({ ...v, apiKey: e.target.value }))}
                          className="font-mono"
                          placeholder="sk-..."
                          spellCheck={false}
                          autoComplete="off"
                        />
                      </Field>
                    </>
                  )}
                  <Field label="Embedding 模型名" hint="例如 text-embedding-3-small / bge-m3">
                    <input
                      value={emb.model}
                      onChange={(e) => setEmb((v) => ({ ...v, model: e.target.value }))}
                      className="font-mono"
                      placeholder="text-embedding-3-small"
                      spellCheck={false}
                    />
                  </Field>
                </div>

                {embDraft.dirty && <div className="mt-4"><DraftNotice dirty disabled={busy} onDiscard={embDraft.discard} /></div>}
                <div className="mt-4 flex justify-end gap-2">
                  <button
                    type="button"
                    className={btnQuiet('rounded-md')}
                    disabled={actionPending || embInvalid || testing}
                    onClick={() => void testEmb()}
                  >
                    {testingRag === 'emb' ? '测试中 …' : '测试'}
                  </button>
                  <button
                    type="button"
                    className={btnPrimary('rounded-md')}
                    disabled={actionPending || embInvalid}
                    onClick={() => void saveEmb()}
                  >
                    {busy ? '保存中 …' : '保存'}
                  </button>
                </div>
              </Panel>
            </SettingsTabPanel>
            <SettingsTabPanel id="settings-rerank" active={activeTab}>
              <Panel title="Rerank">
                <p className="text-sm leading-relaxed text-muted">
                  根据文档与查询的相关性重新排列检索结果。
                </p>
                <div className="sl-settings__toggle-row">
                  <div>
                    <p className="font-semibold" id="settings-rerank-toggle">启用精排</p>
                    <p className="mt-1 text-sm text-muted" id="settings-rerank-hint">
                      关闭时保留原有的融合排序，不调用精排端点。
                    </p>
                  </div>
                  <Switch
                    asSwitchRole
                    checked={rnk.mode !== 'off'}
                    ariaLabelledBy="settings-rerank-toggle"
                    onChange={() => setRnk(toggleRerank)}
                  />
                </div>

                {rnk.mode !== 'off' && (
                  <>
                    <div className="sl-settings__modes">
                      <ModeBtn
                        active={rnk.mode === 'llm'}
                        title="复用大模型端点"
                        desc="使用已有的服务地址和 API Key"
                        onClick={() => setRnk((v) => ({ ...v, mode: 'llm' }))}
                      />
                      <ModeBtn
                        active={rnk.mode === 'custom'}
                        title="独立端点"
                        desc="单独填写服务地址和 API Key"
                        onClick={() => setRnk((v) => ({ ...v, mode: 'custom' }))}
                      />
                    </div>

                    <div className="mt-4 space-y-3">
                      {rnk.mode === 'llm' ? (
                        <Field label="复用模型端点" wrap={false}>
                          <Select
                            label="复用模型端点"
                            value={rnk.llmModelId}
                            onChange={(v) => setRnk((prev) => ({ ...prev, llmModelId: v }))}
                            options={modelOptions}
                            placeholder={endpointPlaceholder}
                            disabled={modelOptions.length === 0}
                          />
                        </Field>
                      ) : (
                        <>
                          <Field label="Base URL">
                            <input
                              value={rnk.baseUrl}
                              onChange={(e) =>
                                setRnk((v) => ({ ...v, baseUrl: e.target.value }))
                              }
                              className="font-mono"
                              placeholder="https://api.openai.com/v1"
                              spellCheck={false}
                            />
                          </Field>
                          <Field label="API Key">
                            <input
                              type="password"
                              value={rnk.apiKey}
                              onChange={(e) => setRnk((v) => ({ ...v, apiKey: e.target.value }))}
                              className="font-mono"
                              placeholder="sk-..."
                              spellCheck={false}
                              autoComplete="off"
                            />
                          </Field>
                        </>
                      )}
                      <Field label="Rerank 模型名" hint="例如 bge-reranker-v2-m3 / rerank">
                        <input
                          value={rnk.model}
                          onChange={(e) => setRnk((v) => ({ ...v, model: e.target.value }))}
                          className="font-mono"
                          placeholder="bge-reranker-v2-m3"
                          spellCheck={false}
                        />
                      </Field>
                    </div>
                  </>
                )}

                {rnkDraft.dirty && <div className="mt-4"><DraftNotice dirty disabled={busy} onDiscard={rnkDraft.discard} /></div>}
                <div className="mt-4 flex justify-end gap-2">
                  <button
                    type="button"
                    className={btnQuiet('rounded-md')}
                    disabled={actionPending || rnk.mode === 'off' || rnkInvalid || testing}
                    onClick={() => void testRnk()}
                  >
                    {testingRag === 'rnk' ? '测试中 …' : '测试'}
                  </button>
                  <button
                    type="button"
                    className={btnPrimary('rounded-md')}
                    disabled={actionPending || rnkInvalid}
                    onClick={() => void saveRnk()}
                  >
                    {busy ? '保存中 …' : '保存'}
                  </button>
                </div>
              </Panel>
            </SettingsTabPanel>
            <SettingsTabPanel id="settings-deepseek-web" active={activeTab}>
              {visitedTabs.has('settings-deepseek-web') && <DeepSeekWebPanel />}
            </SettingsTabPanel>
            <SettingsTabPanel id="settings-tts" active={activeTab}>
              {visitedTabs.has('settings-tts') && <TtsPanel />}
            </SettingsTabPanel>
            <SettingsTabPanel id="settings-comfyui" active={activeTab}>
              {visitedTabs.has('settings-comfyui') && <ComfyUiPanel />}
            </SettingsTabPanel>
            <SettingsTabPanel id="settings-site" active={activeTab}>
              {visitedTabs.has('settings-site') && (
                <SiteSettingsPanel onNotice={(kind, msg) => setToast({ kind, msg })} />
              )}
            </SettingsTabPanel>
            <SettingsTabPanel id="settings-client" active={activeTab}>
              {activeTab === 'settings-client' && <ClientSharingPanel />}
            </SettingsTabPanel>
            <DeploymentPanels active={activeTab} models={data.models} />
            <SettingsTabPanel id="system-dashboard" active={activeTab}>
              {visitedTabs.has('system-dashboard') && (
                <SystemObservatoryPanel
                  active={activeTab === 'system-dashboard'}
                  onNotice={(kind, msg) => setToast({ kind, msg })}
                />
              )}
            </SettingsTabPanel>
            <SettingsTabPanel id="system-tools" active={activeTab}>
              {visitedTabs.has('system-tools') && <SystemToolsPanel />}
            </SettingsTabPanel>
            <SettingsTabPanel id="system-dev" active={activeTab}>
              {visitedTabs.has('system-dev') && <PromptsPanel variant="settings" />}
            </SettingsTabPanel>
            <SettingsTabPanel id="settings-danger" active={activeTab}>
              <Panel title="危险操作">
                <p className="text-sm leading-relaxed text-muted">以下操作不可撤销，请谨慎执行。</p>
                <div className="sl-settings__danger-row">
                  <div className="min-w-0">
                    <p className="text-base font-semibold text-fg">重置知识库</p>
                    <p className="mt-1 text-xs leading-relaxed text-faint">
                      清除知识索引、图谱学习内容、派生记忆、提炼队列、记忆检查点与召回留痕。
                      可选择一并删除项目知识文档；聊天与执行记录、文档原件保留。
                    </p>
                  </div>
                  <button
                    type="button"
                    className={btnDanger('rounded-md')}
                    disabled={actionPending}
                    onClick={() => setResetOpen(true)}
                  >
                    重置知识库
                  </button>
                </div>
              </Panel>
            </SettingsTabPanel>
          </>
        )}
      </div>
      <Toast
        kind={toast?.kind}
        message={toast?.msg ?? null}
        onClose={() => setToast(null)}
      />

      {modelDlg.open && (
        <ModelDialog
          key={modelDlg.editing?.id ?? 'new'}
          initial={modelDlg.editing}
          busy={busy}
          loading={loading}
          onClose={() => setModelDlg({ open: false, editing: null })}
          onSubmit={submitModel}
        />
      )}

      {deleteModelDialog}
      {resetOpen && (
        <ResetKnowledgeDialog
          busy={actionPending}
          onClose={() => setResetOpen(false)}
          onSubmit={deleteProjectKnowledge => void doReset(deleteProjectKnowledge)}
        />
      )}
    </div>
  )
}
