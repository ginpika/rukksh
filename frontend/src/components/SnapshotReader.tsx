import { useEffect, useMemo, useRef, useState } from 'react'
import type { Claim } from '../api/webSnapshots'

const KIND = { fact: '事实陈述', opinion: '作者观点', inference: '推断' }
const escape = (text: string) => text.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;').replaceAll('"', '&quot;')

function readScheme(): 'light' | 'dark' {
  if (typeof document === 'undefined') return 'light'
  return document.documentElement.dataset.scheme === 'dark' ? 'dark' : 'light'
}

function readerCss(dark: boolean): string {
  const vars = dark
    ? ':root{color-scheme:dark;--bg:#101213;--panel:#191c1e;--side:#151819;--line:#303638;--fg:#e6edf3;--fg2:#c0c9cd;--muted:#919c9f;--accent:#c8ff5f;--on-accent:#172009;--link:#c8ff5f;--mark:#332712}'
    : ':root{color-scheme:light;--bg:#ffffff;--panel:#f6f8fa;--side:#f0f2f4;--line:#d1d9e0;--fg:#1f2328;--fg2:#424a53;--muted:#656d76;--accent:#1f883d;--on-accent:#ffffff;--link:#0969da;--mark:#fff8c5}'
  return `${vars}body{max-width:780px;margin:24px auto;padding:0 24px;background:var(--bg);color:var(--fg);font:15.5px/1.85 -apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif}h1,h2,h3{line-height:1.4;color:var(--fg)}img,video{max-width:100%;height:auto;border-radius:6px}audio{width:100%}a{color:var(--link);overflow-wrap:anywhere}pre{padding:14px 16px;background:var(--panel);border:1px solid var(--line);border-radius:8px;overflow:auto;font-size:13.5px}code{font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace}table{display:block;overflow:auto;border-collapse:collapse}td,th{border:1px solid var(--line);padding:8px}th{background:var(--panel)}p,li{overflow-wrap:anywhere;color:var(--fg2)}:target{background:var(--mark);border-radius:4px}small{color:var(--muted)}section{background:var(--panel);border:1px solid var(--line);padding:16px;border-radius:10px}.snapshot-infobox{float:right;width:44%;max-width:320px;margin:0 0 20px 24px;background:var(--panel);border:1px solid var(--line);border-radius:8px;box-sizing:border-box}table.snapshot-infobox{display:table;table-layout:fixed}.snapshot-infobox img{display:block;max-width:100%;margin:0 auto}.snapshot-infobox dl{padding:0 12px}.snapshot-infobox dt{font-weight:600;color:var(--fg)}.snapshot-infobox dd{margin:0 0 10px;overflow-wrap:anywhere;color:var(--fg2)}article{display:flow-root}figure{margin:20px 0}figcaption{color:var(--muted);font-size:13.5px}details{margin:12px 0}summary{font-weight:600;cursor:pointer}@media(max-width:640px){.snapshot-infobox{float:none;width:100%;max-width:100%;margin:0 0 20px}}.snapshot-tabs{display:flex;flex-wrap:wrap;gap:4px;margin:16px 0;position:relative;clear:both}.snapshot-tab{display:contents}.snapshot-tab-control{position:absolute;width:1px;height:1px;opacity:0;overflow:hidden}.snapshot-tab-label{order:0;cursor:pointer;border:1px solid var(--line);border-radius:6px;padding:5px 10px;font-size:14px;line-height:1.6;background:var(--panel);color:var(--fg2)}.snapshot-tab-control:checked+.snapshot-tab-label{background:var(--accent);border-color:var(--accent);color:var(--on-accent)}.snapshot-tab-control:focus-visible+.snapshot-tab-label{outline:2px solid var(--accent);outline-offset:2px}.snapshot-tabs .snapshot-tab-panel{display:none;order:1;flex:0 0 100%;min-width:0;box-sizing:border-box;background:transparent;border:0;border-radius:0;padding:12px 0}.snapshot-tab-control:checked~.snapshot-tab-panel,.snapshot-tabs .snapshot-tab-panel:has(:target){display:block}.snapshot-tab-heading{display:none}.snapshot-gallery{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(160px,100%),1fr));gap:16px}.snapshot-gallery figure{margin:0;padding:8px;border:1px solid var(--line);border-radius:8px;text-align:center;min-width:0;background:var(--panel)}.snapshot-gallery img{display:block;width:auto;max-width:100%;height:auto;max-height:360px;object-fit:contain;margin:0 auto}.snapshot-gallery figcaption{overflow-wrap:anywhere;line-height:1.5;margin-top:8px}.snapshot-infobox .snapshot-tabs{margin:12px}.snapshot-infobox .snapshot-tab-label{padding:4px 7px;font-size:12px}@media print{.snapshot-tabs .snapshot-tab-panel{display:block}.snapshot-tab-label,.snapshot-tab-control{display:none}.snapshot-tab-heading{display:block}}`
}

/** Browser content is server-sanitized; only embedded data media can load in the scriptless iframe. */
export default function SnapshotReader({ title, sourceHtml, summary = '', claims = [] }: {
  title: string; sourceHtml: string; summary?: string; claims?: Claim[]
}) {
  const frame = useRef<HTMLIFrameElement>(null)
  const [scheme, setScheme] = useState<'light' | 'dark'>(readScheme)

  useEffect(() => {
    const root = document.documentElement
    const observer = new MutationObserver(() => setScheme(readScheme()))
    observer.observe(root, { attributes: true, attributeFilter: ['data-scheme'] })
    return () => observer.disconnect()
  }, [])

  const html = useMemo(() => `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; media-src data:; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'"><title>${escape(title)}</title><style>${readerCss(scheme === 'dark')}</style></head><body><h1>${escape(title)}</h1>${summary || claims.length ? `<section><h2>蒸馏结果 · 模型生成</h2><p>${escape(summary)}</p>${claims.map(c => `<p><small>${KIND[c.kind]}</small> ${escape(c.text)} ${c.evidence.map(ref => `<a href="#${escape(ref)}">[${escape(ref)}]</a>`).join(' ')}</p>`).join('')}</section>` : ''}<h2>正文证据</h2><article>${sourceHtml}</article></body></html>`, [title, sourceHtml, summary, claims, scheme])

  return <iframe ref={frame} title={`${title} · 离线正文`} sandbox="" srcDoc={html} className="h-[65dvh] min-h-96 w-full rounded-xl border border-line bg-[var(--sl-bg,var(--c-bg))]" />
}
