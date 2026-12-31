import test, { after } from 'node:test'
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { mkdtempSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { tmpdir } from 'node:os'
import { basename, dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import vm from 'node:vm'

const frontend = fileURLToPath(new URL('..', import.meta.url))
const root = resolve(tmpdir())
const output = mkdtempSync(join(root, 'rukksh-desktop-frame-test-'))
if (dirname(resolve(output)) !== root || !basename(output).startsWith('rukksh-desktop-frame-test-')) {
  throw new Error('临时测试目录校验失败')
}
after(() => rmSync(output, { recursive: true, force: true }))

try {
  execFileSync(
    process.execPath,
    [
      join(frontend, 'node_modules/typescript/bin/tsc'),
      '--ignoreConfig',
      '--outDir',
      output,
      '--module',
      'commonjs',
      '--moduleResolution',
      'node',
      '--resolveJsonModule',
      '--types',
      'vite/client',
      '--jsx',
      'react-jsx',
      '--target',
      'ES2022',
      '--lib',
      'ES2022,DOM',
      '--skipLibCheck',
      '--ignoreDeprecations',
      '6.0',
      'src/shell/DesktopFrame.tsx',
      'src/components/InternalWindow.tsx',
      'src/components/RukkshPage.tsx',
      'src/pages/coding/CodingToolbar.tsx',
    ],
    { cwd: frontend, stdio: 'inherit' },
  )
  writeFileSync(join(output, 'package.json'), JSON.stringify({ type: 'commonjs' }))
  symlinkSync(join(frontend, 'node_modules'), join(output, 'node_modules'))

  const require = createRequire(join(frontend, 'package.json'))
  const Module = require('node:module')
  const origLoad = Module._load
  Module._load = function (request, ...rest) {
    if (typeof request === 'string' && request.endsWith('.css')) return {}
    return origLoad.call(this, request, ...rest)
  }
  after(() => {
    Module._load = origLoad
  })
  const React = require('react')
  const { renderToStaticMarkup } = require('react-dom/server')
  const buildSrc = join(output, 'frontend/src')
  const { DesktopFrame } = require(join(buildSrc, 'shell/DesktopFrame.js'))
  const InternalWindow = require(join(buildSrc, 'components/InternalWindow.js')).default
  const RukkshPage = require(join(buildSrc, 'components/RukkshPage.js')).default
  const CodingToolbar = require(join(buildSrc, 'pages/coding/CodingToolbar.js')).default

  test('Windows keeps window controls without a duplicate brand across routes', () => {
    const previousNavigator = Object.getOwnPropertyDescriptor(globalThis, 'navigator')
    try {
      for (const [platform, expectMac] of [['Win32', false], ['MacIntel', true], ['Linux x86_64', false]]) {
        Object.defineProperty(globalThis, 'navigator', {
          configurable: true,
          value: { platform },
        })
        for (const path of ['/', '/dashboard', '/knowledge', '/todos', '/coding']) {
          const html = renderToStaticMarkup(
            React.createElement(
              DesktopFrame,
              null,
              React.createElement('div', { 'data-content': path }, 'content'),
            ),
          )
          assert.equal(html.includes('df__stage'), true, `${platform} ${path}`)
          assert.equal(html.includes('df--mac'), expectMac, `${platform} ${path}`)
          assert.equal(html.includes('df--windows'), platform === 'Win32', platform)
          assert.match(html, /class="df__drag" data-tauri-drag-region="true"><\/div>/, platform)
          assert.doesNotMatch(html, /df--conversation/, path)
          assert.doesNotMatch(html, /df__acrylic/, path)
          assert.doesNotMatch(html, /df__rail/, path)
          assert.doesNotMatch(html, /data-slot="(?:tools|home|user)"/, path)
          assert.match(html, /class="df__drag"/, path)
          if (expectMac) {
            assert.doesNotMatch(html, /class="df__win"/, `${platform} ${path}`)
            assert.doesNotMatch(html, /class="df__resize"/, `${platform} ${path}`)
          } else {
            assert.match(html, /class="df__win"/, `${platform} ${path}`)
            assert.match(html, /class="df__resize"/, `${platform} ${path}`)
          }
        }
      }
    } finally {
      if (previousNavigator) Object.defineProperty(globalThis, 'navigator', previousNavigator)
      else delete globalThis.navigator
    }
  })

  test('legacy frame props cannot bring back the theme menu or navigation rail', () => {
    const previousNavigator = Object.getOwnPropertyDescriptor(globalThis, 'navigator')
    try {
      for (const [platform, expectMac] of [['Win32', false], ['MacIntel', true]]) {
        Object.defineProperty(globalThis, 'navigator', {
          configurable: true,
          value: { platform },
        })
        const html = renderToStaticMarkup(
          React.createElement(
            DesktopFrame,
            {
              activePath: '/search',
              toolsSlot: React.createElement('span', { 'data-slot': 'tools' }),
              homeSlot: React.createElement('span', { 'data-slot': 'home' }),
              userSlot: React.createElement('span', { 'data-slot': 'user' }),
            },
            React.createElement('div', null, 'legacy'),
          ),
        )
        assert.match(html, /df__stage/, platform)
        assert.equal(html.includes('df--mac'), expectMac, platform)
        assert.doesNotMatch(html, /df__acrylic|df__rail|data-slot=/, platform)
        assert.match(html, />legacy<\/div>/, platform)
        if (expectMac) {
          assert.doesNotMatch(html, /class="df__win"/, platform)
          assert.doesNotMatch(html, /class="df__resize"/, platform)
        } else {
          assert.match(html, /class="df__win"/, platform)
          assert.match(html, /class="df__resize"/, platform)
        }
      }
    } finally {
      if (previousNavigator) Object.defineProperty(globalThis, 'navigator', previousNavigator)
      else delete globalThis.navigator
    }
  })

  test('RukkshPage and CodingToolbar expose window drag attributes on headers', () => {
    const pageHtml = renderToStaticMarkup(
      React.createElement(
        RukkshPage,
        { title: 'Dashboard', backHref: '#/', backLabel: '回到对话' },
        React.createElement('div', null, 'grid'),
      ),
    )
    assert.match(pageHtml, /<header class="sl-page__header" data-tauri-drag-region="true">/)
    assert.match(pageHtml, /<h1[^>]*data-tauri-drag-region="true">Dashboard<\/h1>/)

    const codingHtml = renderToStaticMarkup(React.createElement(CodingToolbar))
    assert.match(codingHtml, /<header class="coding-toolbar" data-tauri-drag-region="true">/)
    assert.doesNotMatch(codingHtml, />IDE</)
  })

  test('InternalWindow enables drag region on chrome controls only when maximized', () => {
    const floatingHtml = renderToStaticMarkup(
      React.createElement(
        InternalWindow,
        {
          label: 'Dashboard',
          chrome: React.createElement('div', { className: 'dash-tabs' }),
          maximized: false,
          onToggleMaximize: () => {},
          onClose: () => {},
        },
        React.createElement('div', null, 'body'),
      ),
    )
    assert.match(floatingHtml, /<div class="iw-chrome__controls">/)
    assert.doesNotMatch(floatingHtml, /<div class="iw-chrome__controls" data-tauri-drag-region/)

    const maxHtml = renderToStaticMarkup(
      React.createElement(
        InternalWindow,
        {
          label: 'Dashboard',
          chrome: React.createElement('div', { className: 'dash-tabs', 'data-tauri-drag-region': 'deep' }),
          maximized: true,
          onToggleMaximize: () => {},
          onClose: () => {},
        },
        React.createElement('div', null, 'body'),
      ),
    )
    assert.match(maxHtml, /<div class="iw-chrome__controls" data-tauri-drag-region="true">/)
    assert.match(maxHtml, /<div class="dash-tabs" data-tauri-drag-region="deep">/)
    assert.doesNotMatch(maxHtml, /<button[^>]*data-tauri-drag-region/)
  })

  test('Windows title bar takes its own row and no longer needs header insets', () => {
    const css = readFileSync(join(frontend, 'src/shell/desktopFrame.css'), 'utf8')
    assert.match(css, /\.df\s*\{[^}]*height:\s*100dvh;/)
    assert.doesNotMatch(css, /\.df\s*\{[^}]*(?:padding|gap):|\.df__stage\s*\{[^}]*(?:border-radius|box-shadow):/)
    assert.match(css, /--df-edge-line:/)
    assert.match(css, /\.df:not\(\.df--maximized\)::after\s*\{[\s\S]*box-shadow:\s*inset 0 0 0 1px var\(--df-edge-line\)/)
    assert.match(css, /\.df--windows \.df__titlebar\s*\{[^}]*position: relative;[^}]*flex: none;/)
    for (const selector of ['.sl-page__header > .sl-appearance', '.coding-toolbar', '.sl-chat__header']) {
      assert.ok(css.includes(`.df:not(.df--mac, .df--windows) ${selector}`))
    }
    assert.match(css, /\.df\.df--mac\s+\.sl-page__back/)
    assert.match(css, /\.df\.df--mac\s+\.coding-toolbar/)
    assert.match(css, /\.df\.df--mac\s*\{\s*border-radius:\s*0;/)
    assert.doesNotMatch(css, /df__rail|df__acrylic|df__toolbtn/)
    assert.match(css, /\.df\.df--mac\.df--fullscreen\s+\.coding-toolbar/)
    for (const fakeColor of ['#ff5f57', '#febc2e', '#28c840']) {
      assert.equal(css.includes(fakeColor), false, `desktopFrame.css should not draw fake traffic light ${fakeColor}`)
    }

    const pageCss = readFileSync(join(frontend, 'src/components/rukkshPage.css'), 'utf8')
    assert.match(pageCss, /\.sl-page__header\s*\{[\s\S]*grid-template-columns:\s*minmax\(max-content,\s*1fr\)\s+minmax\(0,\s*auto\)\s+minmax\(max-content,\s*1fr\)/)
    assert.match(pageCss, /\.sl-page__back\s*\{\s*justify-self:\s*end;\s*\}/)

    const app = readFileSync(join(frontend, 'src/App.tsx'), 'utf8')
    assert.match(app, /<DesktopFrame>/)
    assert.doesNotMatch(app, /AppShell|ThemePanel|theme\/registry/)
  })

  test('index.html first-frame skeleton enables frameless mode for Dashboard and content pages', () => {
    const html = readFileSync(join(frontend, 'index.html'), 'utf8')
    const scripts = [...html.matchAll(/<script>([\s\S]*?)<\/script>/g)]
    const skeletonScript = scripts.at(-1)?.[1]
    assert.ok(skeletonScript)

    const classesFor = (hash, platform) => {
      const classes = new Set()
      const sandbox = {
        window: { __TAURI_INTERNALS__: {}, location: { hash } },
        navigator: platform ? { platform } : undefined,
        document: {
          documentElement: {
            classList: {
              add: (...names) => names.forEach((n) => classes.add(n)),
              remove: (...names) => names.forEach((n) => classes.delete(n)),
            },
          },
          getElementById: () => null,
        },
        setTimeout: () => 0,
      }
      vm.runInNewContext(skeletonScript, sandbox)
      return classes
    }

    const homeClasses = classesFor('#/')
    assert.doesNotMatch(html, /mds-rail|mds-titlebar|mds-logo/)
    assert.equal(homeClasses.has('rukksh-df-conversation'), true)
    assert.equal(homeClasses.has('rukksh-df-mac'), false)

    const macHomeClasses = classesFor('#/', 'MacIntel')
    assert.equal(macHomeClasses.has('rukksh-df-windows'), false)
    assert.equal(classesFor('#/', 'Win32').has('rukksh-df-windows'), true)
    assert.equal(classesFor('#/', 'Linux x86_64').has('rukksh-df-windows'), false)
    assert.equal(macHomeClasses.has('rukksh-df-mac'), true)
    assert.equal(macHomeClasses.has('rukksh-df-skeleton'), true)
    assert.equal(macHomeClasses.has('rukksh-df-conversation'), true)

    for (const hash of ['#/dashboard', '#/coding', '#/knowledge', '#/todos', '#/memory', '#/article/1',
      '#/search?q=test', '#/memory/ops', '#/memory/profile', '#/missing']) {
      const classes = classesFor(hash)
      assert.equal(classes.has('rukksh-df-skeleton'), true, hash)
      assert.equal(classes.has('rukksh-df-conversation'), false, hash)
    }
  })
} catch (error) {
  rmSync(output, { recursive: true, force: true })
  throw error
}
