#!/usr/bin/env node
/**
 * 统一发布版本号同步脚本。
 *
 * 将发布标签（如 v0.2.0 / v0.2.0-rc.1）或 SemVer 版本号同步到：
 *   - desktop/tauri.conf.json
 *   - desktop/Cargo.toml（仅 [package] 段）
 *   - desktop/Cargo.lock（仅 name = "rukksh-desktop" 包条目）
 *   - desktop/package.json
 *   - backend/pom.xml（仅项目自身 <version>，不动 <parent>）
 *   - frontend/package.json
 *
 * 用法：
 *   node scripts/sync-version.mjs v0.2.0
 *   node scripts/sync-version.mjs --check 0.2.0
 *   node scripts/sync-version.mjs --print v0.2.0
 */
import { existsSync, readFileSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const SEMVER_RE = /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?$/

export function normalizeVersion(raw) {
  if (typeof raw !== 'string') {
    throw new Error('缺少版本号参数，例如 v0.2.0 或 0.2.0')
  }
  const trimmed = raw.trim().replace(/^refs\/tags\//, '').replace(/^[vV]/, '')
  if (!SEMVER_RE.test(trimmed)) {
    throw new Error(`版本号格式无效：「${raw}」。需要符合 SemVer（如 0.2.0 或 0.2.0-rc.1）`)
  }
  return trimmed
}

function updateJsonVersion(filePath, version) {
  const before = readFileSync(filePath, 'utf8')
  const parsed = JSON.parse(before)
  if (parsed.version === version) return { changed: false, before, after: before }
  parsed.version = version
  const after = `${JSON.stringify(parsed, null, 2)}\n`
  return { changed: after !== before, before, after }
}

function updateCargoTomlVersion(filePath, version) {
  const before = readFileSync(filePath, 'utf8')
  const packageSectionRe = /(\[package\][\s\S]*?)(?=\r?\n\[|$)/
  if (!packageSectionRe.test(before)) {
    throw new Error(`未在 ${filePath} 中找到 [package] 段`)
  }
  let matched = false
  const after = before.replace(packageSectionRe, (section) =>
    section.replace(/^version\s*=\s*"[^"]*"/m, () => {
      matched = true
      return `version = "${version}"`
    }),
  )
  if (!matched) {
    throw new Error(`未在 ${filePath} 的 [package] 段找到 version 字段`)
  }
  return { changed: after !== before, before, after }
}

function updateCargoLockVersion(filePath, version) {
  if (!existsSync(filePath)) return { changed: false, before: '', after: '' }
  const before = readFileSync(filePath, 'utf8')
  const lockEntryRe = /(\[\[package\]\]\r?\nname\s*=\s*"rukksh-desktop"\r?\nversion\s*=\s*")[^"]*(")/
  if (!lockEntryRe.test(before)) {
    return { changed: false, before, after: before }
  }
  const after = before.replace(lockEntryRe, `$1${version}$2`)
  return { changed: after !== before, before, after }
}

function updatePomVersion(filePath, version) {
  const before = readFileSync(filePath, 'utf8')
  const pomVersionRe = /(<\/parent>[\s\S]*?<artifactId>[^<]+<\/artifactId>\s*<version>)[^<]*(<\/version>)/
  if (!pomVersionRe.test(before)) {
    throw new Error(`未在 ${filePath} 中找到项目自身 <version> 标签`)
  }
  const after = before.replace(pomVersionRe, `$1${version}$2`)
  return { changed: after !== before, before, after }
}

export function syncVersions(rootDir, rawVersion, { check = false, dryRun = false } = {}) {
  const version = normalizeVersion(rawVersion)
  const targets = [
    { rel: 'desktop/tauri.conf.json', fn: updateJsonVersion },
    { rel: 'desktop/Cargo.toml', fn: updateCargoTomlVersion },
    { rel: 'desktop/Cargo.lock', fn: updateCargoLockVersion },
    { rel: 'desktop/package.json', fn: updateJsonVersion },
    { rel: 'backend/pom.xml', fn: updatePomVersion },
    { rel: 'frontend/package.json', fn: updateJsonVersion },
  ]

  const changed = []
  for (const target of targets) {
    const abs = join(rootDir, target.rel)
    if (!existsSync(abs)) {
      if (target.rel === 'desktop/Cargo.lock') continue
      throw new Error(`缺少目标文件：${target.rel}`)
    }
    const result = target.fn(abs, version)
    if (result.changed) {
      changed.push(target.rel)
      if (!check && !dryRun) {
        writeFileSync(abs, result.after)
      }
    }
  }
  return { version, changed }
}

function parseCli(argv) {
  let check = false
  let dryRun = false
  let printOnly = false
  let rootDir = resolve(dirname(fileURLToPath(import.meta.url)), '..')
  let versionArg = ''

  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i]
    if (arg === '--check') {
      check = true
    } else if (arg === '--dry-run') {
      dryRun = true
    } else if (arg === '--print') {
      printOnly = true
    } else if (arg === '--root') {
      rootDir = resolve(argv[++i] || '')
    } else if (arg === '-h' || arg === '--help') {
      console.log(`用法：node scripts/sync-version.mjs [--check|--dry-run|--print] [--root <dir>] <version>
  例如：node scripts/sync-version.mjs v0.2.0`)
      process.exit(0)
    } else if (arg.startsWith('-')) {
      throw new Error(`未知参数：${arg}`)
    } else if (!versionArg) {
      versionArg = arg
    } else {
      throw new Error(`多余参数：${arg}`)
    }
  }
  return { check, dryRun, printOnly, rootDir, versionArg }
}

if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  try {
    const { check, dryRun, printOnly, rootDir, versionArg } = parseCli(process.argv.slice(2))
    const version = normalizeVersion(versionArg)
    if (printOnly) {
      process.stdout.write(`${version}\n`)
      process.exit(0)
    }
    const result = syncVersions(rootDir, version, { check, dryRun })
    if (check) {
      if (result.changed.length > 0) {
        console.error(`[sync-version] 以下文件未同步到 ${result.version}: ${result.changed.join(', ')}`)
        process.exit(1)
      }
      console.log(`[sync-version] 全部文件已同步为 ${result.version}`)
    } else if (dryRun) {
      console.log(
        result.changed.length > 0
          ? `[sync-version] 预检将更新为 ${result.version}: ${result.changed.join(', ')}`
          : `[sync-version] 预检无需变更（已是 ${result.version}）`,
      )
    } else {
      console.log(
        result.changed.length > 0
          ? `[sync-version] 已同步为 ${result.version}: ${result.changed.join(', ')}`
          : `[sync-version] 无需变更（已是 ${result.version}）`,
      )
    }
  } catch (err) {
    console.error(`[sync-version] 错误：${err instanceof Error ? err.message : String(err)}`)
    process.exit(1)
  }
}
