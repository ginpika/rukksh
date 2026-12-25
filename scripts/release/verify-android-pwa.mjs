#!/usr/bin/env node
/**
 * Android Web PWA 发布门禁校验脚本。
 *
 * Rukksh Android 端直接通过 Web 端安装到桌面（PWA / WebAPK），无需原生 APK。
 * 本脚本在真实运行中的 Rukksh 实例（或由 --jar 启动的隔离实例）上完整验证：
 *   1. /api/health、首页 HTML 清单声明（稳定无 query 参数、crossorigin="use-credentials"）与移动视口元数据；
 *   2. /api/site/manifest.webmanifest 与 /manifest.webmanifest 合规性（standalone、start_url、scope、4 组 PNG 图标）；
 *   3. 所有 any/maskable/apple-touch 图标返回 HTTP 200、image/png 与精确像素尺寸（PNG IHDR 校验）；
 *   4. /sw.js 静态资源存在、绕过 /api/ 与 /ws/、提供 200 状态离线兜底页；
 *   5. 真实无头 Chrome（Android 移动端 UA + 390×844 视口）通过 CDP 调用
 *      Page.getAppManifest 与 Page.getInstallabilityErrors，断言 0 安装阻断错误、SW 正常激活、零横向溢出；
 *   6. 自定义站点名称与自定义图标上传后，动态清单与 maskable 图标仍保持 0 安装阻断错误（仅 --jar 隔离模式执行写操作）。
 *
 * 用法：
 *   node scripts/release/verify-android-pwa.mjs --jar path/to/rukksh-backend.jar [--expect-version 0.2.0]
 *   node scripts/release/verify-android-pwa.mjs --url http://127.0.0.1:18081 [--expect-version 0.2.0]
 */
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import fs from 'node:fs'
import { createRequire } from 'node:module'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const scriptDir = path.dirname(fileURLToPath(import.meta.url))
const rootDir = path.resolve(scriptDir, '../..')
const ANDROID_UA =
  'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36'

function parseArgs(argv) {
  const opts = {
    jar: '',
    url: '',
    expectVersion: '',
    playwrightDir: process.env.RUKKSH_PLAYWRIGHT_DIR || path.join(rootDir, 'frontend'),
    skipBrowser: false,
  }
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i]
    if (arg === '--jar') opts.jar = argv[++i] || ''
    else if (arg.startsWith('--jar=')) opts.jar = arg.slice(6)
    else if (arg === '--url') opts.url = argv[++i] || ''
    else if (arg.startsWith('--url=')) opts.url = arg.slice(6)
    else if (arg === '--expect-version') opts.expectVersion = argv[++i] || ''
    else if (arg.startsWith('--expect-version=')) opts.expectVersion = arg.slice(17)
    else if (arg === '--playwright-dir') opts.playwrightDir = argv[++i] || opts.playwrightDir
    else if (arg === '--skip-browser') opts.skipBrowser = true
    else if (arg === '-h' || arg === '--help') {
      console.log('用法：node scripts/release/verify-android-pwa.mjs (--jar <path> | --url <url>) [--expect-version <ver>]')
      process.exit(0)
    } else {
      throw new Error(`未知参数：${arg}`)
    }
  }
  if (!opts.jar && !opts.url) {
    throw new Error('请指定 --jar <rukksh-backend.jar> 或 --url <http://...>')
  }
  if (opts.jar && opts.url) {
    throw new Error('--jar 与 --url 不能同时指定')
  }
  return opts
}

function readPngDimensions(buf) {
  const sig = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])
  assert.ok(buf.length >= 24, `PNG 文件过小（${buf.length} bytes）`)
  assert.ok(buf.subarray(0, 8).equals(sig), '文件头不是有效的 PNG 签名')
  assert.equal(buf.subarray(12, 16).toString('ascii'), 'IHDR', 'PNG 缺少 IHDR 块')
  return {
    width: buf.readUInt32BE(16),
    height: buf.readUInt32BE(20),
  }
}

function resolveJavaBinary() {
  if (process.env.JAVA_HOME) {
    const candidate = path.join(process.env.JAVA_HOME, 'bin', process.platform === 'win32' ? 'java.exe' : 'java')
    if (fs.existsSync(candidate)) return candidate
  }
  if (process.platform === 'darwin') {
    for (const brewPath of [
      '/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home/bin/java',
      '/usr/local/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home/bin/java',
    ]) {
      if (fs.existsSync(brewPath)) return brewPath
    }
  }
  return 'java'
}

async function bootJar(jarPath) {
  const absJar = path.resolve(jarPath)
  assert.ok(fs.existsSync(absJar), `找不到后端 JAR：${absJar}`)
  const workDir = fs.mkdtempSync(path.join(os.tmpdir(), 'rukksh-pwa-verify-'))
  fs.mkdirSync(path.join(workDir, 'article'), { recursive: true })
  fs.mkdirSync(path.join(workDir, 'logs'), { recursive: true })

  const javaBin = resolveJavaBinary()
  const logs = []
  const child = spawn(
    javaBin,
    ['-jar', absJar, '--server.address=127.0.0.1', '--server.port=0'],
    {
      cwd: workDir,
      env: {
        ...process.env,
        RUKKSH_DB_PATH: path.join(workDir, 'rukksh.db'),
        RUKKSH_ARTICLE_DIR: path.join(workDir, 'article'),
        RUKKSH_LOG_FILE: path.join(workDir, 'logs', 'rukksh.log'),
        SERVER_SHUTDOWN: 'immediate',
      },
      stdio: ['ignore', 'pipe', 'pipe'],
    },
  )

  let port = ''
  const onChunk = (chunk) => {
    const text = chunk.toString('utf8')
    logs.push(text)
    const match = text.match(/Tomcat started on port (\d+)/) || text.match(/RUKKSH_READY port=(\d+)/)
    if (match && !port) port = match[1]
  }
  child.stdout.on('data', onChunk)
  child.stderr.on('data', onChunk)

  const cleanup = async () => {
    if (!child.killed && child.exitCode === null) {
      child.kill('SIGTERM')
      await new Promise((resolve) => {
        const timer = setTimeout(() => {
          if (child.exitCode === null) child.kill('SIGKILL')
          resolve()
        }, 5000)
        child.once('exit', () => {
          clearTimeout(timer)
          resolve()
        })
      })
    }
    fs.rmSync(workDir, { recursive: true, force: true })
  }

  const deadline = Date.now() + 60_000
  while (!port && Date.now() < deadline) {
    if (child.exitCode !== null) {
      await cleanup()
      throw new Error(`后端 JAR 提前退出（code=${child.exitCode}）：\n${logs.join('')}`)
    }
    await new Promise((r) => setTimeout(r, 250))
  }
  if (!port) {
    await cleanup()
    throw new Error(`60 秒内未监听端口：\n${logs.join('')}`)
  }

  const baseUrl = `http://127.0.0.1:${port}`
  const healthDeadline = Date.now() + 30_000
  while (Date.now() < healthDeadline) {
    try {
      const res = await fetch(`${baseUrl}/api/health`)
      if (res.ok) return { baseUrl, cleanup }
    } catch {
      /* waiting for startup */
    }
    await new Promise((r) => setTimeout(r, 250))
  }
  await cleanup()
  throw new Error(`健康检查超时（${baseUrl}/api/health）:\n${logs.join('')}`)
}

async function verifyManifestAndIcons(baseUrl, expectName = null) {
  for (const manifestPath of ['/api/site/manifest.webmanifest', '/manifest.webmanifest']) {
    const res = await fetch(`${baseUrl}${manifestPath}`)
    assert.equal(res.status, 200, `${manifestPath} 必须返回 HTTP 200`)
    const ct = res.headers.get('content-type') || ''
    assert.match(ct, /application\/manifest\+json/i, `${manifestPath} Content-Type 异常：${ct}`)
    const manifest = await res.json()
    assert.equal(manifest.display, 'standalone', `${manifestPath} display 必须为 standalone`)
    assert.equal(manifest.start_url, '/', `${manifestPath} start_url 必须为 /`)
    assert.equal(manifest.scope, '/', `${manifestPath} scope 必须为 /`)
    assert.ok(typeof manifest.name === 'string' && manifest.name.trim().length > 0, 'manifest.name 不能为空')
    assert.ok(typeof manifest.short_name === 'string' && manifest.short_name.trim().length > 0, 'manifest.short_name 不能为空')
    if (expectName) {
      assert.equal(manifest.name, expectName, `期望 manifest.name 为 ${expectName}`)
    }
    assert.ok(Array.isArray(manifest.icons), 'manifest.icons 必须为数组')

    for (const [sizes, purpose] of [
      ['192x192', 'any'],
      ['512x512', 'any'],
      ['192x192', 'maskable'],
      ['512x512', 'maskable'],
    ]) {
      const icon = manifest.icons.find((i) => i.sizes === sizes && i.purpose === purpose)
      assert.ok(icon, `${manifestPath} 缺少 ${sizes} (${purpose}) 图标条目`)
      assert.equal(icon.type, 'image/png', `图标 ${icon.src} 必须为 image/png`)
      const iconRes = await fetch(new URL(icon.src, baseUrl))
      assert.equal(iconRes.status, 200, `图标 ${icon.src} 请求失败：HTTP ${iconRes.status}`)
      assert.match(iconRes.headers.get('content-type') || '', /image\/png/i, `图标 ${icon.src} MIME 异常`)
      const bytes = Buffer.from(await iconRes.arrayBuffer())
      const dim = readPngDimensions(bytes)
      const [expW, expH] = sizes.split('x').map(Number)
      assert.equal(dim.width, expW, `图标 ${icon.src} 宽度应为 ${expW}，实际 ${dim.width}`)
      assert.equal(dim.height, expH, `图标 ${icon.src} 高度应为 ${expH}，实际 ${dim.height}`)
    }
  }
}

async function verifyHttpContract(baseUrl, expectVersion) {
  const healthRes = await fetch(`${baseUrl}/api/health`)
  assert.equal(healthRes.status, 200, '/api/health 必须返回 200')
  const health = await healthRes.json()
  assert.equal(health.status, 'ok', '/api/health status 必须为 ok')
  if (expectVersion) {
    assert.equal(health.version, expectVersion, `期望版本 ${expectVersion}，实际 ${health.version}`)
  }

  const indexRes = await fetch(`${baseUrl}/`)
  assert.equal(indexRes.status, 200, '首页 / 必须返回 200')
  const html = await indexRes.text()
  assert.match(
    html,
    /<link\s+rel="manifest"\s+href="\/api\/site\/manifest\.webmanifest"\s+crossorigin="use-credentials"/,
    '首页缺少稳定且带凭据透传的 manifest 声明',
  )
  assert.match(html, /<meta\s+name="mobile-web-app-capable"\s+content="yes"/, '首页缺少 mobile-web-app-capable')
  assert.match(html, /<meta\s+name="theme-color"/, '首页缺少 theme-color 元数据')
  assert.match(html, /<link\s+rel="apple-touch-icon"/, '首页缺少 apple-touch-icon')

  const appleIconRes = await fetch(`${baseUrl}/apple-touch-icon.png`)
  assert.equal(appleIconRes.status, 200, '/apple-touch-icon.png 必须返回 200')
  const appleDim = readPngDimensions(Buffer.from(await appleIconRes.arrayBuffer()))
  assert.equal(appleDim.width, 180)
  assert.equal(appleDim.height, 180)

  const swRes = await fetch(`${baseUrl}/sw.js`)
  assert.equal(swRes.status, 200, '/sw.js 必须返回 200')
  assert.match(swRes.headers.get('content-type') || '', /javascript/i, '/sw.js MIME 必须为 javascript')
  const swSource = await swRes.text()
  assert.ok(swSource.includes("'/api/'") && swSource.includes("'/ws/'"), '/sw.js 必须绕过 /api/ 与 /ws/')
  assert.ok(swSource.includes('status: 200'), '/sw.js 离线兜底页必须返回 HTTP 200')

  await verifyManifestAndIcons(baseUrl)
  console.log(`[verify-android-pwa] HTTP / Manifest / 图标尺寸 / SW 契约通过（version=${health.version}）`)
}

function findSystemChrome() {
  const candidates =
    process.platform === 'darwin'
      ? [
          '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
          '/Applications/Chromium.app/Contents/MacOS/Chromium',
          '/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge',
        ]
      : process.platform === 'win32'
        ? [
            'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
            'C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe',
            'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
          ]
        : ['/usr/bin/google-chrome', '/usr/bin/chromium-browser', '/usr/bin/chromium']
  return candidates.find((p) => fs.existsSync(p)) || ''
}

async function tryLaunchPlaywright(playwrightDir) {
  const pkgPath = path.join(playwrightDir, 'package.json')
  if (!fs.existsSync(pkgPath)) return null
  let chromium
  try {
    const require = createRequire(pkgPath)
    ;({ chromium } = require('playwright'))
  } catch {
    return null
  }

  const launchCandidates = [
    { channel: 'chrome', headless: true },
    { executablePath: '/usr/bin/google-chrome', headless: true },
    { executablePath: '/usr/bin/chromium-browser', headless: true },
    { executablePath: '/usr/bin/chromium', headless: true },
    { headless: true },
  ]
  for (const cfg of launchCandidates) {
    if (cfg.executablePath && !fs.existsSync(cfg.executablePath)) continue
    try {
      return await chromium.launch(cfg)
    } catch {
      /* try next candidate */
    }
  }
  return null
}

async function runNativeChromeCdpCheck(baseUrl, label, expectName = null) {
  const chromeBin = findSystemChrome()
  assert.ok(chromeBin, '未找到 Playwright 且本机未安装 Chrome/Chromium，无法执行 CDP PWA 校验')
  const userDataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'rukksh-cdp-chrome-'))
  const child = spawn(
    chromeBin,
    [
      '--headless=new',
      '--no-first-run',
      '--no-default-browser-check',
      '--disable-gpu',
      '--remote-debugging-port=0',
      `--user-data-dir=${userDataDir}`,
      'about:blank',
    ],
    { stdio: ['ignore', 'pipe', 'pipe'] },
  )

  let wsRoot = ''
  let stderrBuf = ''
  const onData = (chunk) => {
    const text = chunk.toString('utf8')
    stderrBuf += text
    const m = text.match(/DevTools listening on (ws:\/\/[^\s]+)/)
    if (m && !wsRoot) wsRoot = m[1]
  }
  child.stderr.on('data', onData)
  child.stdout.on('data', onData)

  let ws = null
  try {
    const deadline = Date.now() + 20_000
    while (!wsRoot && Date.now() < deadline) {
      if (child.exitCode !== null) throw new Error(`Chrome 提前退出：${stderrBuf}`)
      await new Promise((r) => setTimeout(r, 150))
    }
    assert.ok(wsRoot, `等待 Chrome DevTools 端口超时：${stderrBuf}`)

    const debugPort = new URL(wsRoot).port
    const targets = await (await fetch(`http://127.0.0.1:${debugPort}/json/list`)).json()
    const pageTarget = targets.find((t) => t.type === 'page' && t.webSocketDebuggerUrl)
    assert.ok(pageTarget, '未找到可用的 Chrome Page Target')

    ws = new WebSocket(pageTarget.webSocketDebuggerUrl)
    await new Promise((resolve, reject) => {
      ws.addEventListener('open', resolve, { once: true })
      ws.addEventListener('error', (e) => reject(new Error(`CDP WebSocket 连接失败：${e.message || e}`)), { once: true })
    })

    let seq = 1
    const pending = new Map()
    const exceptions = []
    ws.addEventListener('message', (ev) => {
      const msg = JSON.parse(String(ev.data))
      if (msg.id && pending.has(msg.id)) {
        const { resolve, reject } = pending.get(msg.id)
        pending.delete(msg.id)
        if (msg.error) reject(new Error(msg.error.message || JSON.stringify(msg.error)))
        else resolve(msg.result)
      } else if (msg.method === 'Runtime.exceptionThrown') {
        exceptions.push(msg.params?.exceptionDetails?.text || 'Runtime exception')
      }
    })
    const send = (method, params = {}) =>
      new Promise((resolve, reject) => {
        const id = seq++
        pending.set(id, { resolve, reject })
        ws.send(JSON.stringify({ id, method, params }))
      })

    await send('Page.enable')
    await send('Runtime.enable')
    await send('Network.enable')
    await send('Emulation.setUserAgentOverride', { userAgent: ANDROID_UA })
    await send('Emulation.setDeviceMetricsOverride', {
      width: 390,
      height: 844,
      deviceScaleFactor: 3,
      mobile: true,
    })

    await send('Page.navigate', { url: `${baseUrl}/` })

    // 等待文档加载、应用渲染及 Service Worker 激活
    const evalDeadline = Date.now() + 20_000
    let swState = ''
    let overflow = true
    while (Date.now() < evalDeadline) {
      const evalRes = await send('Runtime.evaluate', {
        expression: `(async () => {
          if (document.readyState !== 'complete') return { ready: false };
          const sw = 'serviceWorker' in navigator ? await navigator.serviceWorker.getRegistration('/') : null;
          const active = sw && sw.active ? sw.active.state : '';
          return {
            ready: Boolean(active),
            swState: active,
            overflow: document.documentElement.scrollWidth > window.innerWidth,
          };
        })()`,
        awaitPromise: true,
        returnByValue: true,
      })
      const val = evalRes?.result?.value
      if (val?.ready) {
        swState = val.swState
        overflow = val.overflow
        break
      }
      await new Promise((r) => setTimeout(r, 250))
    }
    assert.ok(swState === 'activated' || swState === 'activating', `${label}: SW 状态异常（${swState || 'missing'}）`)

    const manifestRes = await send('Page.getAppManifest')
    assert.deepEqual(manifestRes.errors || [], [], `${label}: Page.getAppManifest 存在错误：${JSON.stringify(manifestRes.errors)}`)
    assert.ok(manifestRes.url && manifestRes.url.includes('/api/site/manifest.webmanifest'), `${label}: manifest URL 异常：${manifestRes.url}`)
    const parsedManifest = JSON.parse(manifestRes.data)
    if (expectName) {
      assert.equal(parsedManifest.name, expectName, `${label}: Chrome 读取到的清单名不匹配`)
    }

    const installRes = await send('Page.getInstallabilityErrors')
    assert.deepEqual(
      installRes.installabilityErrors || [],
      [],
      `${label}: Chrome PWA 可安装性校验存在阻断错误：${JSON.stringify(installRes.installabilityErrors)}`,
    )
    assert.equal(overflow, false, `${label}: Android 390×844 视口存在横向溢出`)
    assert.deepEqual(exceptions, [], `${label}: 页面出现运行时异常：${exceptions.join('; ')}`)

    console.log(`[verify-android-pwa] Native Chrome CDP 校验通过（${label}）：0 清单错误，0 安装阻断错误，SW=${swState}，390px 零溢出`)
  } finally {
    if (ws) try { ws.close() } catch {}
    if (!child.killed && child.exitCode === null) {
      child.kill('SIGTERM')
      await new Promise((resolve) => {
        const timer = setTimeout(() => {
          if (child.exitCode === null) child.kill('SIGKILL')
          resolve()
        }, 3000)
        child.once('exit', () => {
          clearTimeout(timer)
          resolve()
        })
      })
    }
    try {
      fs.rmSync(userDataDir, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 })
    } catch {
      /* ignore leftover browser profile lock on teardown */
    }
  }
}

async function assertChromeInstallability(browser, baseUrl, label, expectName = null) {
  if (!browser) {
    await runNativeChromeCdpCheck(baseUrl, label, expectName)
    return
  }
  const context = await browser.newContext({
    viewport: { width: 390, height: 844 },
    userAgent: ANDROID_UA,
    isMobile: true,
    hasTouch: true,
    serviceWorkers: 'allow',
  })
  const page = await context.newPage()
  const pageErrors = []
  page.on('pageerror', (err) => pageErrors.push(err.message))
  try {
    const cdp = await context.newCDPSession(page)
    await cdp.send('Page.enable')
    await page.goto(`${baseUrl}/`, { waitUntil: 'networkidle' })

    const swState = await page.evaluate(async () => {
      if (!('serviceWorker' in navigator)) return 'unsupported'
      const reg = await Promise.race([
        navigator.serviceWorker.ready,
        new Promise((_, reject) => setTimeout(() => reject(new Error('Service Worker 激活超时')), 10_000)),
      ])
      return reg.active ? reg.active.state : 'missing'
    })
    assert.ok(swState === 'activated' || swState === 'activating', `${label}: SW 状态异常（${swState}）`)

    const manifestRes = await cdp.send('Page.getAppManifest')
    assert.deepEqual(manifestRes.errors || [], [], `${label}: Page.getAppManifest 存在错误：${JSON.stringify(manifestRes.errors)}`)
    assert.ok(manifestRes.url && manifestRes.url.includes('/api/site/manifest.webmanifest'), `${label}: manifest URL 异常：${manifestRes.url}`)
    const parsedManifest = JSON.parse(manifestRes.data)
    if (expectName) {
      assert.equal(parsedManifest.name, expectName, `${label}: Chrome 读取到的清单名不匹配`)
    }

    const installRes = await cdp.send('Page.getInstallabilityErrors')
    assert.deepEqual(
      installRes.installabilityErrors || [],
      [],
      `${label}: Chrome PWA 可安装性校验存在阻断错误：${JSON.stringify(installRes.installabilityErrors)}`,
    )

    const overflow = await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth)
    assert.equal(overflow, false, `${label}: Android 390×844 视口存在横向溢出`)
    assert.deepEqual(pageErrors, [], `${label}: 页面出现运行时异常：${pageErrors.join('; ')}`)

    console.log(`[verify-android-pwa] Chrome CDP 校验通过（${label}）：0 清单错误，0 安装阻断错误，SW=${swState}，390px 零溢出`)
  } finally {
    await context.close()
  }
}

async function verifyCustomSitePwa(browser, baseUrl) {
  const renameRes = await fetch(`${baseUrl}/api/settings/site`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ name: 'Rukksh Mobile PWA' }),
  })
  assert.equal(renameRes.status, 200, '自定义站点名称接口返回异常')

  const iconBytes = fs.readFileSync(path.join(rootDir, 'frontend/public/icon-512x512.png'))
  const form = new FormData()
  form.append('file', new Blob([iconBytes], { type: 'image/png' }), 'icon.png')
  const uploadRes = await fetch(`${baseUrl}/api/settings/site/icon`, { method: 'POST', body: form })
  assert.equal(uploadRes.status, 200, '自定义站点图标上传返回异常')

  await verifyManifestAndIcons(baseUrl, 'Rukksh Mobile PWA')
  await assertChromeInstallability(browser, baseUrl, 'custom-site-android', 'Rukksh Mobile PWA')
}

async function main() {
  const opts = parseArgs(process.argv.slice(2))
  let baseUrl = opts.url.replace(/\/+$/, '')
  let cleanup = async () => {}

  if (opts.jar) {
    console.log(`[verify-android-pwa] 启动隔离后端实例：${opts.jar}`)
    const booted = await bootJar(opts.jar)
    baseUrl = booted.baseUrl
    cleanup = booted.cleanup
  }

  try {
    await verifyHttpContract(baseUrl, opts.expectVersion)
    if (!opts.skipBrowser) {
      const browser = await tryLaunchPlaywright(opts.playwrightDir)
      try {
        await assertChromeInstallability(browser, baseUrl, 'default-site-android')
        if (opts.jar) {
          await verifyCustomSitePwa(browser, baseUrl)
        }
      } finally {
        if (browser) await browser.close()
      }
    }
    console.log('[verify-android-pwa] Android Web PWA 发布门禁全部通过！')
  } finally {
    await cleanup()
  }
}

main().catch((err) => {
  console.error(`[verify-android-pwa] 失败：${err instanceof Error ? err.stack || err.message : String(err)}`)
  process.exit(1)
})
