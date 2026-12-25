# Rukksh 多端发布流水线（macOS / Windows / Android PWA）

本文档说明 Rukksh 的三端发布架构、自动化 CI/CD 流水线、渐进式签名配置以及本地构建与验收方式。

---

## 1. 交付矩阵

| 端 | 形态与产物 | 运行环境 / 说明 | CI Runner |
| --- | --- | --- | --- |
| **macOS (Apple Silicon)** | `Rukksh-<tag>-macos-arm64.dmg` | 内置 arm64 `jlink` JRE 21 + 含前端后端 JAR；支持本机与远程双模式 | `macos-15` |
| **macOS (Intel)** | `Rukksh-<tag>-macos-x64.dmg` | 内置 x86_64 `jlink` JRE 21 + 含前端后端 JAR；支持本机与远程双模式 | `macos-15-intel` |
| **Windows (x64)** | `Rukksh-<tag>-windows-x64.zip` | **免安装便携压缩包**（解压后直接运行 `Rukksh.exe`，不走 NSIS/MSI 安装程序）；数据位于 `%APPDATA%\cc.ginpika.rukksh` | `windows-latest` |
| **Android** | **Web PWA（直接安装到桌面，无需原生 APK）** | 随 Web/Docker 实例交付；CI 自动启动真实后端 + 无头 Chrome（Android 390×844）校验清单、自适应 `maskable` 图标、SW 激活及 CDP `Page.getInstallabilityErrors == []` | `ubuntu-24.04` |
| **Docker All-in-One** | `ghcr.io/<repo>:<tag>` (`amd64` + `arm64`) | 由 `.github/workflows/docker-build.yml` 在同标签同步构建与推送 | `ubuntu-24.04` / `ubuntu-24.04-arm` |

所有桌面归档产物均附带统一校验文件 `SHA256SUMS.txt` 发布到 **GitHub Releases**。

---

## 2. 流水线拓扑（`.github/workflows/release.yml`）

```text
prepare (版本归一 + 脚本文本单测)
   └─▶ build-core (单次构建 frontend + backend fat JAR + 核心单测与分层门禁)
          ├──▶ verify-android-pwa (真实 JAR + Chrome CDP 0 安装阻断错误 + 390px 移动回归)
          ├──▶ build-macos [arm64, x64] (原生 jlink JRE + Cargo test + 由内而外签名 + 运行时冒烟 + DMG)
          └──▶ build-windows [x64] (原生 jlink JRE + Cargo test + --no-bundle + 运行时冒烟 + 便携 ZIP)
                 └─▶ publish-release (汇总 SHA256SUMS.txt + 幂等创建/更新 GitHub Release)
```

- **共享核心包**：`build-core` 仅执行一次前端构建与 `mvn -Pdesktop package`，产出跨平台 `rukksh-backend.jar`，随后分发给 macOS 双架构、Windows 与 Android PWA 门禁，消除重复编译并保证三端内容逐字节一致。
- **版本号统一**：通过 `scripts/sync-version.mjs` 将标签版本号同步写入 `desktop/tauri.conf.json`、`desktop/Cargo.toml`、`desktop/Cargo.lock`、`desktop/package.json`、`backend/pom.xml` 和 `frontend/package.json`，确保应用包元数据与 `/api/health` 返回的 `version` 完全一致。

---

## 3. 触发方式

### 3.1 正式发版（推送 `v*` 标签）

```bash
git tag v0.2.0
git push origin v0.2.0
```

推送后将自动触发：
1. `.github/workflows/release.yml`：构建并验证 macOS (`arm64` / `x64`) DMG、Windows (`x64`) 便携 ZIP、Android Web PWA 门禁，并将产物与 `SHA256SUMS.txt` 发布至 GitHub Releases（若标签包含 `-rc` / `-beta` 等预发布后缀，会自动标记为 Prerelease）。
2. `.github/workflows/docker-build.yml`：同步构建并推送 `ghcr.io/<repo>:v0.2.0` 多架构镜像。

> **通过 GitHub Releases 页面直接发布**：在网页点 **Draft a new release** 并创建新的 `v*` 标签（如 `v0.2.0`）后点击 **Publish release**，GitHub 创建该标签时同样会触发上述流水线。流水线跑完后会自动把 `.dmg` / `.zip` / `SHA256SUMS.txt` 上传挂载到该 Release 下，且**保留你在网页里手写的标题与更新说明**（若正文留空则自动填充默认下载指引）。注意保存为 Draft（草稿）阶段尚未创建标签，点击发布后才开始构建；若在网页里选择了早已存在的旧标签，不会重复触发 `push` 事件。

### 3.2 手动构建（`workflow_dispatch`）

在 GitHub Actions 的 **Release Clients** 页面点击 **Run workflow**：
- `version`：可选，例如 `v0.2.0-rc.1`；留空则以 `0.0.0-ci.<sha>` 执行演练构建（仅上传 Actions Artifacts，不发 Release）。
- `publish_release`：勾选且填写了 `version` 时，自动创建或更新对应 GitHub Release。
- `prerelease`：显式标记为预发布版本。
- `platforms`：可选 `all` / `macos` / `windows` / `android-pwa`，便于单端定向回归。

### 3.3 Pull Request 校验

修改桌面端、发布脚本、PWA 清单或站点设置相关路径时，PR 自动执行全链编译、单测、运行时冒烟与 Android PWA 安装门禁（不发布 Release）。

---

## 4. 渐进式代码签名配置（GitHub Secrets）

流水线默认 **零 Secrets 即可完整跑通**：
- **macOS**：未配置证书时自动执行由内而外 **Ad-hoc 签名**（`codesign --sign -` + `Entitlements.plist`），保证 Apple Silicon / Intel 可执行内置 JRE，无签名失效崩溃。
- **Windows**：未配置证书时产出未签名便携 `.zip`。
- **Android**：Web PWA 通过部署实例的 HTTPS 域名直接安装，无需 Android Keystore。

如需升级为正式签名与 Apple 公证，只需在仓库 **Settings → Secrets and variables → Actions** 中添加以下 Secrets，流水线会自动切换：

### macOS（Developer ID + Notarization）

| Secret 名称 | 说明 |
| --- | --- |
| `APPLE_SIGNING_IDENTITY` | Developer ID Application 证书名，如 `Developer ID Application: Example Corp (TEAMID)` |
| `APPLE_CERTIFICATE` | `.p12` 证书的 Base64 编码（`base64 -i cert.p12 \| tr -d '\n'`） |
| `APPLE_CERTIFICATE_PASSWORD` | `.p12` 导出密码 |
| `APPLE_API_KEY` | App Store Connect API Key ID（推荐公证方式） |
| `APPLE_API_ISSUER` | App Store Connect Issuer UUID |
| `APPLE_API_KEY_BASE64` | `AuthKey_<ID>.p8` 文件的 Base64 编码 |
| `APPLE_ID` / `APPLE_PASSWORD` / `APPLE_TEAM_ID` | 备选公证方式（Apple ID + App 专用密码 + Team ID，未设 API Key 时生效） |

> 签名脚本（`scripts/release/package-macos.sh`）会先递归签名 `Rukksh.app/Contents/Resources/runtime/jre` 内的所有 `.dylib`、可执行文件与 `jspawnhelper`，再签名主程序与 `.app`，最后生成 `.dmg`、签名并提交 `notarytool` 与 `stapler`。

### Windows（Authenticode）

| Secret 名称 | 说明 |
| --- | --- |
| `WINDOWS_CERTIFICATE_BASE64` | `.pfx` 代码签名证书的 Base64 编码 |
| `WINDOWS_CERTIFICATE_PASSWORD` | `.pfx` 证书密码 |
| `WINDOWS_TIMESTAMP_URL` | 可选，RFC 3161 时间戳服务（默认 `http://timestamp.digicert.com`） |

---

## 5. 本地构建与验证命令

### 5.1 版本同步检查

```bash
node scripts/sync-version.mjs --dry-run v0.2.0
node --test scripts/release/release-scripts.test.mjs
```

### 5.2 macOS 本地打包与冒烟

```bash
# 1. 组装前端、后端 JAR 与当前架构 jlink JRE
bash desktop/assemble-runtime.sh

# 2. 构建 .app → 由内而外签名 → 启动内置后端冒烟 → 输出 .dmg 与 .sha256
bash scripts/release/package-macos.sh --release-label v0.2.0 --output-dir dist/release
```

产物位于 `dist/release/Rukksh-v0.2.0-macos-<arm64|x64>.dmg`。

### 5.3 Windows 本地打包免安装便携 ZIP

```powershell
# 1. 组装前端、后端 JAR 与 Windows x64 jlink JRE
powershell -ExecutionPolicy Bypass -File desktop\assemble-runtime.ps1

# 2. 编译免安装 Rukksh.exe → 可选签名 → 实机运行时冒烟 → 打包便携 .zip 与 .sha256
powershell -ExecutionPolicy Bypass -File scripts\release\package-windows.ps1 -ReleaseLabel v0.2.0 -OutputDir dist\release
```

产物位于 `dist\release\Rukksh-v0.2.0-windows-x64.zip`。

### 5.4 Android Web PWA 门禁本地验证

```bash
# 直接针对已打包的后端 JAR（内含 frontend/dist）执行完整 HTTP + 清单 + 图标尺寸 + Chrome CDP 验收
node scripts/release/verify-android-pwa.mjs --jar desktop/runtime/rukksh-backend.jar

# 或针对正在运行的本地/测试站点执行只读验收
node scripts/release/verify-android-pwa.mjs --url http://127.0.0.1:18081
```
