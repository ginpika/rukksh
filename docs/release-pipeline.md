# Rukksh 多端发布指南（macOS / Windows / Android PWA）

本文档说明 Rukksh 的三端交付形态、本地打包与手动发布流程、渐进式签名配置以及本地验收方式。

> `.github/workflows/release.yml` 已移除，桌面端不再通过 GitHub Actions 构建或发布 Release；macOS 与 Windows 产物改为在本地打包后手动上传至 GitHub Releases。

---

## 1. 交付矩阵

| 端 | 形态与产物 | 运行环境 / 说明 | 构建方式 |
| --- | --- | --- | --- |
| **macOS (Apple Silicon)** | `Rukksh-<tag>-macos-arm64.dmg` | 内置 arm64 `jlink` JRE 21 + 含前端后端 JAR；支持本机与远程双模式 | 本地打包，手动上传 GitHub Releases |
| **macOS (Intel)** | `Rukksh-<tag>-macos-x64.dmg` | 内置 x86_64 `jlink` JRE 21 + 含前端后端 JAR；支持本机与远程双模式 | 本地打包，手动上传 GitHub Releases |
| **Windows (x64)** | `Rukksh-<tag>-windows-x64.zip` | **免安装便携压缩包**（解压后直接运行 `Rukksh.exe`，不走 NSIS/MSI 安装程序）；数据位于 `%APPDATA%\cc.ginpika.rukksh` | 本地打包，手动上传 GitHub Releases |
| **Android** | **Web PWA（直接安装到桌面，无需原生 APK）** | 随 Web/Docker 实例交付；可通过本地验收脚本校验清单、自适应 `maskable` 图标、SW 激活及 CDP `Page.getInstallabilityErrors == []` | 随 Web / Docker 交付，本地脚本验收 |
| **Docker All-in-One** | `ghcr.io/<repo>:<tag>` (`amd64` + `arm64`) | 由 `.github/workflows/docker-build.yml` 在同标签同步构建与推送 | GitHub Actions (`ubuntu-24.04` / `ubuntu-24.04-arm`) |

桌面归档产物可在本地生成统一校验文件 `SHA256SUMS.txt` 后，与安装包一并上传到 **GitHub Releases**。

---

## 2. 发布流程

1. 准备 Node.js、npm、Maven、完整 JDK 21+ 和对应平台的 Rust / Tauri 构建环境。入口在缺少 node_modules 时自动执行 npm ci，之后直接调用 TypeScript、Vite、Maven、jlink 和 Tauri CLI。
2. 在仓库根目录运行第 4 节对应平台的一条命令。脚本直接读取 branding.json，用临时 Tauri 配置和 Maven 构建参数传入版本。传入 v0.2.0 或 v0.2.0-rc.1 时，应用版本与新构建的后端版本一致。自定义标签如 v1.0-beta.2 仅影响文件名和关于面板，构建版本沿用 tauri.conf.json。
3. **生成统一校验文件（可选）**：
   ```bash
   cd dist/release && shasum -a 256 *.dmg *.zip > SHA256SUMS.txt && shasum -a 256 -c SHA256SUMS.txt
   ```
4. **手动创建 GitHub Release 并上传产物**：在 GitHub Releases 页面创建对应 `v*` 标签并上传 `.dmg`、`.zip` 及 `SHA256SUMS.txt`（若为预发布版本，勾选 Prerelease）。
5. **Docker 镜像（自动）**：推送 `v*` 标签（或在 GitHub Releases 页面发布新 `v*` 标签）时，`.github/workflows/docker-build.yml` 仍会自动构建并推送 `ghcr.io/<repo>:<tag>` 多架构镜像。

---

## 3. 渐进式代码签名配置（本地环境变量）

本地打包脚本默认 **零证书即可完整跑通**：
- **macOS**：未配置证书时自动执行由内而外 **Ad-hoc 签名**（`codesign --sign -` + `desktop/macos/Entitlements.plist`），保证 Apple Silicon / Intel 可执行内置 JRE，无签名失效崩溃。
- **Windows**：未配置证书时产出未签名便携 `.zip`。
- **Android**：Web PWA 通过部署实例的 HTTPS 域名直接安装，无需 Android Keystore。

如需升级为正式签名与 Apple 公证，只需在本地打包时设置以下环境变量，脚本会自动切换：

### macOS（Developer ID + Notarization）

| 环境变量 | 说明 |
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

| 环境变量 | 说明 |
| --- | --- |
| `WINDOWS_CERTIFICATE_BASE64` | `.pfx` 代码签名证书的 Base64 编码 |
| `WINDOWS_CERTIFICATE_PASSWORD` | `.pfx` 证书密码 |
| `WINDOWS_TIMESTAMP_URL` | 可选，RFC 3161 时间戳服务（默认 `http://timestamp.digicert.com`） |

---

## 4. 本地构建与验证命令

### 4.1 可选检查

打包无需预先同步。只有需要修改仓库默认值时才使用 `node scripts/project.mjs brand` 或 `node scripts/project.mjs version v0.2.0`。更新桌面图标使用 `node scripts/project.mjs icons`。

```bash
node scripts/project.mjs version --dry-run v0.2.0
node --test scripts/release/release-scripts.test.mjs
```

### 4.2 macOS 本地打包与冒烟

```bash
# 一键组装运行时（前端 + 后端 JAR + jlink JRE）→ 构建 .app → 由内而外签名 → 冒烟 → 输出 .dmg 与 .sha256
bash scripts/release/package-macos.sh --release-label v0.2.0 --output-dir dist/release

# 可选：手动覆盖关于面板提交号 / 发布日期，或跳过部分阶段
# bash scripts/release/package-macos.sh --release-label v1.0-beta.2 --commit 85695f3 --release-date 2026-12-30 --output-dir dist/release
# bash scripts/release/package-macos.sh --skip-runtime --release-label v0.2.0 --output-dir dist/release
# bash scripts/release/package-macos.sh --assemble-only
# bash scripts/release/package-macos.sh --verify-only desktop/runtime --expect-version 0.2.0
```

产物位于 `dist/release/Rukksh-v0.2.0-macos-<arm64|x64>.dmg`。

### 4.3 Windows 本地打包免安装便携 ZIP

```powershell
# 默认组装运行时、构建 EXE、按需签名、验证并输出 ZIP 和校验文件
powershell -ExecutionPolicy Bypass -File scripts\release\package-windows.ps1 -ReleaseLabel v0.2.0 -OutputDir dist\release
```

产物位于 `dist\release\Rukksh-v0.2.0-windows-x64.zip`。

| 作用 | Windows | macOS |
| --- | --- | --- |
| 仅更新开发运行时 | `-AssembleOnly` | `--assemble-only` |
| 复用前端产物 | `-SkipFrontend` | `--skip-frontend` |
| 使用已有的含前端 JAR | `-BackendJar <path>` | `--backend-jar <path>` |
| 复用 JRE | `-SkipJre` | `--skip-jre` |
| 复用整个运行时 | `-SkipRuntime` | `--skip-runtime` |
| 复用已有桌面构建 | `-SkipTauriBuild` | `--skip-tauri-build` |
| 校验后端版本 | `-ExpectVersion <version>` | `--expect-version <version>` |
| 查看帮助 | `-Help` | `--help` |

复用已有运行时或桌面构建时，已有文件保留原版本。可用版本校验参数检查实际后端版本。

### 4.4 Android Web PWA 门禁本地验证

```bash
# 直接针对已打包的后端 JAR（内含 frontend/dist）执行完整 HTTP + 清单 + 图标尺寸 + Chrome CDP 验收
node scripts/release/verify-android-pwa.mjs --jar desktop/runtime/rukksh-backend.jar

# 或针对正在运行的本地/测试站点执行只读验收
node scripts/release/verify-android-pwa.mjs --url http://127.0.0.1:18081
```

---

## 5. 独立 Linux 部署：编译 `rukksh-local-sandbox`

Docker 镜像已内置 `rukksh-local-sandbox`；使用本机工作空间时，按需挂载宿主机项目目录并在工作空间页填写容器内路径。

若在 Linux 宿主机直接部署后端，需要 Landlock ABI >= 3、seccomp 与非 root 服务用户，先安装 C 编译器、Linux UAPI 头文件与 `libseccomp` 开发包，再从仓库根目录编译安装：

```bash
cc -O2 backend/native/local-sandbox.c -o rukksh-local-sandbox -lseccomp
sudo install -o root -g root -m 0755 rukksh-local-sandbox /usr/local/bin/rukksh-local-sandbox
```
