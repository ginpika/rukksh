import assert from 'node:assert/strict'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'
import { normalizeVersion, syncVersions } from '../sync-version.mjs'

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
    `<project>\n\t<parent>\n\t\t<groupId>org.springframework.boot</groupId>\n\t\t<artifactId>spring-boot-starter-parent</artifactId>\n\t\t<version>3.5.16</version>\n\t</parent>\n\t<groupId>cc.ginpika</groupId>\n\t<artifactId>rukksh-backend</artifactId>\n\t<version>0.0.1-SNAPSHOT</version>\n</project>\n`,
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
    assert.match(pomXml, /<artifactId>rukksh-backend<\/artifactId>\s*<version>0\.5\.0-rc\.1<\/version>/)

    const second = syncVersions(dir, '0.5.0-rc.1', { check: true })
    assert.deepEqual(second.changed, [])
  } finally {
    fs.rmSync(dir, { recursive: true, force: true })
  }
})

test('desktop Entitlements.plist and tauri.conf.json macOS bundle config are aligned', () => {
  const tauriConf = JSON.parse(fs.readFileSync(path.join(rootDir, 'desktop/tauri.conf.json'), 'utf8'))
  assert.equal(tauriConf.bundle?.macOS?.entitlements, 'Entitlements.plist')
  assert.equal(tauriConf.bundle?.macOS?.hardenedRuntime, true)
  const entitlements = fs.readFileSync(path.join(rootDir, 'desktop/Entitlements.plist'), 'utf8')
  for (const key of [
    'com.apple.security.cs.allow-jit',
    'com.apple.security.cs.allow-unsigned-executable-memory',
    'com.apple.security.cs.disable-library-validation',
    'com.apple.security.network.client',
    'com.apple.security.network.server',
  ]) {
    assert.ok(entitlements.includes(key), `Entitlements.plist 缺少 ${key}`)
  }
})

test('package-macos.sh merges runtime assembly and replaces desktop/assemble-runtime.sh', () => {
  assert.equal(fs.existsSync(path.join(rootDir, 'desktop/assemble-runtime.sh')), false)
  const script = fs.readFileSync(path.join(rootDir, 'scripts/release/package-macos.sh'), 'utf8')
  for (const flag of [
    '--assemble-only',
    '--skip-runtime',
    '--skip-frontend',
    '--skip-jre',
    '--backend-jar',
    '--release-label',
    '--commit',
    '--release-date',
  ]) {
    assert.ok(script.includes(flag), `package-macos.sh 缺少选项 ${flag}`)
  }
})
