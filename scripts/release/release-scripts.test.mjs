import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'
import { normalizeVersion, syncVersions } from '../project.mjs'

const rootDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..')

function setupFixtureRepo() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'rukksh-version-test-'))
  fs.mkdirSync(path.join(dir, 'desktop'), { recursive: true })
  fs.mkdirSync(path.join(dir, 'backend'), { recursive: true })
  fs.mkdirSync(path.join(dir, 'frontend'), { recursive: true })

  fs.writeFileSync(
    path.join(dir, 'desktop/tauri.conf.json'),
    JSON.stringify({ productName: 'Rukksh', version: '0.1.0', identifier: 'cc.ginpika.rukksh' }, null, 2) + '\n',
  )
  fs.writeFileSync(
    path.join(dir, 'desktop/Cargo.toml'),
    `[package]\nname = "rukksh-desktop"\nversion = "0.1.0"\nedition = "2021"\n\n[dependencies]\ntauri = { version = "2.12.5" }\n`,
  )
  fs.writeFileSync(
    path.join(dir, 'desktop/Cargo.lock'),
    `[[package]]\nname = "other-crate"\nversion = "0.1.0"\n\n[[package]]\nname = "rukksh-desktop"\nversion = "0.1.0"\ndependencies = []\n`,
  )
  fs.writeFileSync(
    path.join(dir, 'desktop/package.json'),
    JSON.stringify({ name: 'rukksh-desktop', version: '0.1.0' }, null, 2) + '\n',
  )
  fs.writeFileSync(
    path.join(dir, 'backend/pom.xml'),
    `<project>\n\t<parent>\n\t\t<groupId>org.springframework.boot</groupId>\n\t\t<artifactId>spring-boot-starter-parent</artifactId>\n\t\t<version>3.5.16</version>\n\t</parent>\n\t<groupId>cc.ginpika</groupId>\n\t<artifactId>rukksh-backend</artifactId>\n\t<version>\${revision}</version>\n\t<properties><revision>0.0.1-SNAPSHOT</revision></properties>\n</project>\n`,
  )
  fs.writeFileSync(
    path.join(dir, 'frontend/package.json'),
    JSON.stringify({ name: 'rukksh-frontend', version: '0.0.0' }, null, 2) + '\n',
  )
  return dir
}

test('normalizeVersion strips refs/tags and leading v and validates SemVer', () => {
  assert.equal(normalizeVersion('v1.2.3'), '1.2.3')
  assert.equal(normalizeVersion('refs/tags/v0.4.0-rc.1'), '0.4.0-rc.1')
  assert.equal(normalizeVersion('0.10.2-beta.2'), '0.10.2-beta.2')
  for (const invalid of ['', 'v1.2', 'latest', '01.2.3', '1.2.3+meta', '1.2.3_bad']) {
    assert.throws(() => normalizeVersion(invalid))
  }
})

test('syncVersions updates all manifests without touching parent or dependency versions', () => {
  const dir = setupFixtureRepo()
  try {
    const first = syncVersions(dir, 'v0.5.0-rc.1')
    assert.equal(first.version, '0.5.0-rc.1')
    assert.equal(first.changed.length, 6)

    assert.equal(JSON.parse(fs.readFileSync(path.join(dir, 'desktop/tauri.conf.json'), 'utf8')).version, '0.5.0-rc.1')
    assert.equal(JSON.parse(fs.readFileSync(path.join(dir, 'desktop/package.json'), 'utf8')).version, '0.5.0-rc.1')
    assert.equal(JSON.parse(fs.readFileSync(path.join(dir, 'frontend/package.json'), 'utf8')).version, '0.5.0-rc.1')

    const cargoToml = fs.readFileSync(path.join(dir, 'desktop/Cargo.toml'), 'utf8')
    assert.match(cargoToml, /name = "rukksh-desktop"\nversion = "0\.5\.0-rc\.1"/)
    assert.match(cargoToml, /tauri = \{ version = "2\.12\.5" \}/)

    const cargoLock = fs.readFileSync(path.join(dir, 'desktop/Cargo.lock'), 'utf8')
    assert.match(cargoLock, /name = "other-crate"\nversion = "0\.1\.0"/)
    assert.match(cargoLock, /name = "rukksh-desktop"\nversion = "0\.5\.0-rc\.1"/)

    const pomXml = fs.readFileSync(path.join(dir, 'backend/pom.xml'), 'utf8')
    assert.match(pomXml, /<artifactId>spring-boot-starter-parent<\/artifactId>\s*<version>3\.5\.16<\/version>/)
    assert.match(pomXml, /<revision>0\.5\.0-rc\.1<\/revision>/)

    const second = syncVersions(dir, '0.5.0-rc.1', { check: true })
    assert.deepEqual(second.changed, [])
  } finally {
    fs.rmSync(dir, { recursive: true, force: true })
  }
})

test('explicit brand maintenance supports previews and keeps the Maven revision', t => {
  const dir = setupFixtureRepo()
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }))
  const read = file => fs.readFileSync(path.join(dir, file), 'utf8')
  const write = (file, text) => fs.writeFileSync(path.join(dir, file), text)
  write('branding.json', JSON.stringify({ displayName: '示例', slug: 'sample', identifier: 'org.example.sample' }))
  write('desktop/Cargo.toml', read('desktop/Cargo.toml') + '\n[[bin]]\nname = "Rukksh"\n')
  write('backend/pom.xml', read('backend/pom.xml').replace('</project>', '<name>rukksh-backend</name></project>'))
  write('docker-compose.yml', 'image: rukksh:latest\n')
  const run = (...args) => {
    const result = spawnSync(process.execPath, [path.join(rootDir, 'scripts/project.mjs'), 'brand', '--root', dir, ...args])
    assert.equal(result.status, 0, result.stderr.toString())
  }
  run('--dry-run')
  assert.equal(JSON.parse(read('desktop/tauri.conf.json')).productName, 'Rukksh')
  run()
  run('--check')
  assert.equal(JSON.parse(read('desktop/tauri.conf.json')).productName, '示例')
  assert.match(read('desktop/Cargo.toml'), /name = "sample"/)
  assert.match(read('backend/pom.xml'), /<artifactId>sample-backend<\/artifactId>/)
  assert.ok(read('backend/pom.xml').includes('<revision>0.0.1-SNAPSHOT</revision>'))
  assert.equal(read('docker-compose.yml'), 'image: sample:latest\n')
})

test('desktop macOS plists and tauri.conf.json bundle config are aligned', () => {
  const tauriConf = JSON.parse(fs.readFileSync(path.join(rootDir, 'desktop/tauri.conf.json'), 'utf8'))
  assert.equal(tauriConf.bundle?.macOS?.entitlements, 'macos/Entitlements.plist')
  assert.equal(tauriConf.bundle?.macOS?.infoPlist, 'macos/Info.plist')
  assert.equal(tauriConf.bundle?.macOS?.hardenedRuntime, true)
  const entitlements = fs.readFileSync(path.join(rootDir, 'desktop/macos/Entitlements.plist'), 'utf8')
  for (const key of [
    'com.apple.security.cs.allow-jit',
    'com.apple.security.cs.allow-unsigned-executable-memory',
    'com.apple.security.cs.disable-library-validation',
    'com.apple.security.network.client',
    'com.apple.security.network.server',
  ]) {
    assert.ok(entitlements.includes(key), `Entitlements.plist 缺少 ${key}`)
  }
  const infoPlist = fs.readFileSync(path.join(rootDir, 'desktop/macos/Info.plist'), 'utf8')
  for (const lang of ['en', 'zh-Hans', 'zh-Hant']) {
    assert.ok(infoPlist.includes(`<string>${lang}</string>`), `Info.plist 缺少 ${lang}`)
  }
})

test('packagers call build tools directly and share the same JRE modules', () => {
  const modules = ['package-macos.sh', 'package-windows.ps1'].map(name => {
    const script = fs.readFileSync(path.join(rootDir, 'scripts/release', name), 'utf8')
    assert.doesNotMatch(script, /(?:\.mjs\b|\bmvnw\b|npm run (?:build|tauri)|verify-desktop-runtime|assemble-runtime)/)
    return script.match(/modules\s*=\s*["']([^"']+)["']/)[1].split(',').sort()
  })
  assert.deepEqual(modules[0], modules[1])
})

const powershell = process.platform === 'win32' ? 'powershell.exe' : 'pwsh'
const hasPowerShell = !spawnSync(powershell, ['-NoProfile', '-Command', 'exit 0']).error

// 仅复制一个打包入口。测试目录没有源码、其他脚本、构建缓存或 Git 元数据。
function packageFixture(t, windows) {
  const dir = setupFixtureRepo()
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }))
  const file = name => path.join(dir, name)
  const script = 'scripts/release/' + (windows ? 'package-windows.ps1' : 'package-macos.sh')
  fs.mkdirSync(file('scripts/release'), { recursive: true })
  fs.copyFileSync(path.join(rootDir, script), file(script))
  fs.writeFileSync(file('branding.json'), JSON.stringify({ slug: 'example', displayName: 'Example', identifier: 'org.example.app' }))
  fs.mkdirSync(file('desktop/runtime/jre/bin'), { recursive: true })
  for (const bin of windows ? ['java.exe', 'javaw.exe'] : ['java']) {
    fs.writeFileSync(file('desktop/runtime/jre/bin/' + bin), 'java', { mode: 0o755 })
  }
  fs.writeFileSync(file('desktop/runtime/old-backend.jar'), 'old')
  fs.writeFileSync(file('prebuilt jar.jar'), 'current')
  const original = fs.readFileSync(file('desktop/tauri.conf.json'), 'utf8')
  const run = (args, success = true) => {
    const command = windows ? powershell : 'bash'
    const prefix = windows ? ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File'] : []
    const result = spawnSync(command, [...prefix, script, ...args], {
      cwd: dir, encoding: 'utf8', timeout: 30000,
      env: { ...process.env, WINDOWS_CERTIFICATE_BASE64: '', RUKKSH_ABOUT_VERSION: '', JAVA_HOME: file('absent') },
    })
    assert.ifError(result.error)
    assert.equal(result.status === 0, success, result.stdout + result.stderr)
    assert.equal(fs.readFileSync(file('desktop/tauri.conf.json'), 'utf8'), original)
  }
  return { run, file }
}

for (const windows of [true, false]) {
  const skip = windows ? !hasPowerShell : process.platform === 'win32'
  test((windows ? 'Windows' : 'macOS') + ' assembles a prebuilt JAR without a JDK or helper scripts', { skip }, t => {
    const { run, file } = packageFixture(t, windows)
    const args = windows ? ['-AssembleOnly', '-SkipJre', '-BackendJar'] : ['--assemble-only', '--skip-jre', '--backend-jar']
    run([...args, 'absent.jar'], false)
    assert.equal(fs.readFileSync(file('desktop/runtime/old-backend.jar'), 'utf8'), 'old')
    run([...args, 'prebuilt jar.jar'])
    assert.equal(fs.readFileSync(file('desktop/runtime/example-backend.jar'), 'utf8'), 'current')
    assert.equal(fs.existsSync(file('desktop/runtime/old-backend.jar')), false)
    assert.equal(fs.existsSync(file('dist')), false)
    run([args[0], windows ? '-SkipRuntime' : '--skip-runtime'], false)
  })
}

test('Windows portable ZIP includes only selected runtime files and has a matching SHA-256', { skip: !hasPowerShell }, t => {
  const { run, file } = packageFixture(t, true)
  const release = 'desktop/target/x86_64-pc-windows-msvc/release'
  fs.mkdirSync(file(release), { recursive: true })
  fs.writeFileSync(file(release + '/Example.exe'), 'exe')
  fs.writeFileSync(file('desktop/runtime/example-backend.jar'), 'jar')
  fs.writeFileSync(file('desktop/runtime/private.txt'), 'excluded')
  run(['-SkipTauriBuild', '-SkipVerify', '-ReleaseLabel', 'v1.2.3-rc.1'])
  const name = 'Example-v1.2.3-rc.1-windows-x64.zip'
  const archive = file('dist/release/' + name)
  const zip = fs.readFileSync(archive)
  const digest = createHash('sha256').update(zip).digest('hex')
  assert.equal(fs.readFileSync(archive + '.sha256', 'utf8').trim(), digest + '  ' + name)
  for (const entry of ['Example.exe', 'example-backend.jar', 'javaw.exe', 'java.exe', 'README.txt']) {
    assert.ok(zip.includes(entry), entry)
  }
  for (const entry of ['private.txt', 'old-backend.jar']) assert.ok(!zip.includes(entry))
})
