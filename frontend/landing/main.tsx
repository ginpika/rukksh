import { useEffect, useRef, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { ArrowUpRight, Check, Copy, Download, Globe, Laptop, Smartphone, Terminal, X } from 'lucide-react'
import github from '@lobehub/icons-static-svg/icons/github.svg'
import logo from '../public/icon-256x256.png'
import { Demo } from './Demo'
import { Light } from './Light'
import './site.css'

const repo = 'https://github.com/ginpika/rukksh'
const releases = `${repo}/releases/latest`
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
          <button className="pill" onClick={open}><Download size={19}/>{t('Get Rukksh', '获取 Rukksh')}</button>
          <a className="pill dark" href={repo}><img src={github} alt=""/>GitHub <ArrowUpRight size={16}/></a>
        </div>
      </div>
    </header>
    <main className="frame">
      <Demo zh={zh}/>
      <section id="start">
        <h2>{start}</h2>
        <p>{t('Download desktop builds for macOS (.dmg) and Windows (portable .zip), run with Docker, or install directly as a Web PWA on Android.', '下载 macOS（.dmg）与 Windows 免安装便携版（.zip），用 Docker 部署服务端，或在 Android 浏览器中直接安装为桌面应用（PWA）。')}</p>
        <Install zh={zh}/>
        <p>{t('Open ', '打开 ')}<a href="http://localhost:18081">localhost:18081</a>{t(' and add your model in Settings → Models.', '，在「设置 → 大模型」里添加模型。')}</p>
        <div className="start-links">
          <a className="source" href={releases}>{t('GitHub Releases (macOS / Windows)', '下载桌面端（macOS / Windows）')} <ArrowUpRight size={16}/></a>
          <a className="source" href={zh ? repo + '/blob/main/README-zh-CN.md#从源码构建' : repo + '#build-from-source'}>{t('Build from source', '从源码构建')} <ArrowUpRight size={16}/></a>
        </div>
      </section>
    </main>
    <footer className="frame"><a className="brand" href="#top"><img src={logo} alt=""/>Rukksh</a>
      <a href={releases}>{t('Releases', '版本下载')}</a><a href={repo}>GitHub</a><a href={repo + '/issues'}>Issues</a>
    </footer>
    <dialog ref={dialog} aria-labelledby="get-title" onClick={e => { if (e.target === dialog.current) dialog.current.close() }}>
      <section>
        <button className="icon close" aria-label={t('Close', '关闭')} onClick={() => dialog.current?.close()}><X/></button>
        <h2 id="get-title">{t('Get Rukksh', '获取 Rukksh')}</h2>
        <p>{t('Choose a desktop client, self-host with Docker, or install the Web PWA directly on Android.', '下载桌面客户端、用 Docker 自托管，或在 Android 上直接通过网页安装到桌面。')}</p>

        <div className="platforms">
          <a className="platform-card" href={releases} data-platform="desktop">
            <div className="platform-card__head">
              <span><Laptop size={16}/>{t('Desktop Releases', '桌面客户端')}</span>
              <ArrowUpRight size={15}/>
            </div>
            <p>{t('macOS Apple Silicon / Intel (.dmg) · Windows x64 portable (.zip, no installer)', 'macOS Apple Silicon / Intel（.dmg）· Windows x64 免安装便携版（.zip，解压即用）')}</p>
          </a>
          <div className="platform-card platform-card--note" data-platform="android-pwa">
            <div className="platform-card__head">
              <span><Smartphone size={16}/>{t('Android (Web PWA)', 'Android（网页安装到桌面）')}</span>
            </div>
            <p>{t('No APK needed. Open your Rukksh Web URL in Chrome/Edge and tap "Add to Home screen" or Settings → Instance Site.', '无需下载 APK。在 Chrome / Edge 打开你的 Rukksh 网页实例，通过菜单「添加到主屏幕」或「设置 → 实例站点」直接安装到桌面。')}</p>
          </div>
        </div>

        <Install zh={zh}/>
        <p>{t('Then open ', '启动后打开 ')}<a href="http://localhost:18081">localhost:18081</a>{t(' and configure your model in Settings → Models.', '，在「设置 → 大模型」里配置模型。')}</p>
        <div className="dialog-actions">
          <a className="pill" href={releases}><Download size={17}/>{t('Download Releases', '前往 Releases 下载')}</a>
          <a className="pill dark" href={repo + '/archive/refs/heads/main.zip'}><Download size={17}/>{t('Source (ZIP)', '源码（ZIP）')}</a>
        </div>
      </section>
    </dialog>
  </>
}

createRoot(document.getElementById('root')!).render(<Site/>)
