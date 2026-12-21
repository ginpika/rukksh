import { useEffect, useRef, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { ArrowUpRight, Check, Copy, Download, Globe, Terminal, X } from 'lucide-react'
import github from '@lobehub/icons-static-svg/icons/github.svg'
import logo from '../public/icon-256x256.png'
import { Demo } from './Demo'
import { Light } from './Light'
import './site.css'

const repo = 'https://github.com/ginpika/rukksh'
const docker = 'docker run -d --name rukksh --init --restart unless-stopped --shm-size 256m -p 127.0.0.1:18081:18081 -v rukksh-data:/data ghcr.io/ginpika/rukksh:latest'

function Install({ zh }: { zh: boolean }) {
  const [status, setStatus] = useState('')
  const code = useRef<HTMLElement>(null)
  useEffect(() => {
    if (!status) return
    const timeout = setTimeout(() => setStatus(''), 2400)
    return () => clearTimeout(timeout)
  }, [status])
  async function copy() {
    try {
      await navigator.clipboard.writeText(docker)
      setStatus('copied')
    } catch {
      window.getSelection()?.selectAllChildren(code.current!)
      setStatus('manual')
    }
  }
  return <div className="install">
    <div><span><Terminal size={16} />Docker</span>
      <button onClick={copy} aria-live="polite">
        {status === 'copied' ? <Check size={15}/> : <Copy size={15}/>}
        {status === 'manual' ? zh ? '请手动复制' : 'Copy selection' :
          status ? zh ? '已复制' : 'Copied' : zh ? '复制命令' : 'Copy command'}
      </button>
    </div>
    <code ref={code}>{docker}</code>
  </div>
}

export function Site() {
  const [zh, setZh] = useState(() => {
    const lang = new URLSearchParams(location.search).get('lang')
    return lang ? lang === 'zh' : navigator.language.startsWith('zh')
  })
  const dialog = useRef<HTMLDialogElement>(null)
  const t = (en: string, cn: string) => zh ? cn : en
  const start = t('Quick start', '快速开始')
  const open = () => dialog.current?.showModal()
  useEffect(() => {
    document.documentElement.lang = zh ? 'zh-CN' : 'en'
    document.title = zh ? 'Rukksh — 你的 AI 智能体工作台' : 'Rukksh — A home for your AI agents'
  }, [zh])
  return <>
    <header id="top">
      <Light />
      <nav className="frame">
        <a className="brand" href="#top"><img src={logo} alt=""/>Rukksh</a>
        <div className="links">
          <a href="#demo">DEMO</a>
          <a href="#start">{start}</a>
        </div>
        <div className="tools">
          <button className="language" onClick={() => {
            const url = new URL(location.href)
            url.searchParams.set('lang', zh ? 'en' : 'zh')
            history.replaceState(null, '', url)
            setZh(!zh)
          }}><Globe size={16}/>{zh ? 'EN' : '中文'}</button>
          <button className="pill download" onClick={open}><Download size={16}/>{t('Download', '下载')}</button>
        </div>
      </nav>
      <div className="intro">
        <h1><img src={logo} alt=""/>Rukksh</h1>
        <p>{zh
          ? <>我和 AI 一起讨论如何构建基于 Graph 的长期记忆，<br/>并一步步设计了它，<span>现在它觉得我像个智障。</span></>
          : <>My AI and I talked through how to build graph-based long-term memory and designed it together, step by step. <span>Now it thinks I’m an idiot.</span></>
        }</p>
        <div className="actions">
          <button className="pill" onClick={open}><Terminal size={19}/>{t('Run with Docker', '用 Docker 启动')}</button>
          <a className="pill dark" href={repo}><img src={github} alt=""/>GitHub <ArrowUpRight size={16}/></a>
        </div>
      </div>
    </header>
    <main className="frame">
      <Demo zh={zh}/>
      <section id="start">
        <h2>{start}</h2>
        <p>{t('Run this command with Docker installed.', '安装 Docker 后，运行这条命令。')}</p>
        <Install zh={zh}/>
        <p>{t('Open ', '打开 ')}<a href="http://localhost:18081">localhost:18081</a>{t(' and add your model in Settings → Models.', '，在「设置 → 大模型」里添加模型。')}</p>
        <a className="source" href={zh ? repo + '/blob/main/README-zh-CN.md#从源码构建' : repo + '#build-from-source'}>{t('Build from source', '从源码构建')} <ArrowUpRight size={16}/></a>
      </section>
    </main>
    <footer className="frame"><a className="brand" href="#top"><img src={logo} alt=""/>Rukksh</a>
      <a href={repo}>GitHub</a><a href={repo + '/issues'}>Issues</a>
    </footer>
    <dialog ref={dialog} aria-labelledby="get-title" onClick={e => { if (e.target === dialog.current) dialog.current.close() }}>
      <section>
        <button className="icon close" aria-label={t('Close', '关闭')} onClick={() => dialog.current?.close()}><X/></button>
        <h2 id="get-title">{t('Get Rukksh', '获取 Rukksh')}</h2>
        <p>{t('Start the prebuilt image with Docker, or download the source code.', '用 Docker 启动预构建镜像，或下载源代码。')}</p>
        <Install zh={zh}/>
        <p>{t('Then open ', '启动后打开 ')}<a href="http://localhost:18081">localhost:18081</a>{t(' and configure your model in Settings → Models.', '，在「设置 → 大模型」里配置模型。')}</p>
        <a className="pill" href={repo + '/archive/refs/heads/main.zip'}><Download size={17}/>{t('Download source (ZIP)', '下载源码（ZIP）')}</a>
      </section>
    </dialog>
  </>
}

createRoot(document.getElementById('root')!).render(<Site/>)
