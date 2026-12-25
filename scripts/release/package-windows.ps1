# Windows 免安装便携版发布打包脚本：
#   tauri build --no-bundle → 可选 Authenticode 签名 → 实机运行时与 CLI 冒烟校验 → 打包免安装便携 .zip + .sha256
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File scripts/release/package-windows.ps1
#   powershell -ExecutionPolicy Bypass -File scripts/release/package-windows.ps1 -ReleaseLabel v0.2.0 -OutputDir dist\release
#
# 可选环境变量（全部缺省时自动输出未签名免安装便携包，零 Secrets 即可跑通）：
#   WINDOWS_CERTIFICATE_BASE64    Base64 编码的 .pfx 代码签名证书
#   WINDOWS_CERTIFICATE_PASSWORD  .pfx 证书密码
#   WINDOWS_TIMESTAMP_URL         RFC 3161 时间戳服务地址（默认 http://timestamp.digicert.com）
[CmdletBinding()]
param(
    [string]$Arch = "x64",
    [string]$ReleaseLabel = "",
    [string]$ExpectVersion = "",
    [string]$OutputDir = "",
    [switch]$SkipTauriBuild,
    [switch]$SkipVerify
)

$ErrorActionPreference = "Stop"

$scriptDir = Resolve-Path $PSScriptRoot
$rootDir = Resolve-Path (Join-Path $scriptDir "..\..")
$desktopDir = Join-Path $rootDir "desktop"
$runtimeDir = Join-Path $desktopDir "runtime"

if ([string]::IsNullOrWhiteSpace($OutputDir)) {
    $OutputDir = Join-Path $rootDir "dist\release"
}

switch ($Arch) {
    "x64" { $rustTarget = "x86_64-pc-windows-msvc" }
    default { throw "暂不支持的 Windows 架构：$Arch（当前支持 x64）" }
}

$brand = Get-Content (Join-Path $rootDir "branding.json") -Raw | ConvertFrom-Json
$tauriConf = Get-Content (Join-Path $desktopDir "tauri.conf.json") -Raw | ConvertFrom-Json
$productName = [string]$brand.displayName
$slug = [string]$brand.slug
$identifier = [string]$brand.identifier
$confVersion = [string]$tauriConf.version
if ([string]::IsNullOrWhiteSpace($ReleaseLabel)) {
    $ReleaseLabel = "v$confVersion"
}

$binName = if ($productName -match '^[A-Za-z0-9][A-Za-z0-9_-]*$') {
    $productName
} else {
    ($slug -replace '[^A-Za-z0-9_-]+', '-').Trim('-')
}
if ([string]::IsNullOrWhiteSpace($binName)) { $binName = "desktop" }
$safeProduct = ($productName -replace '[^A-Za-z0-9._-]+', '-').Trim('-')
if ([string]::IsNullOrWhiteSpace($safeProduct)) { $safeProduct = $slug }

$javawPath = Join-Path $runtimeDir "jre\bin\javaw.exe"
$javaPath = Join-Path $runtimeDir "jre\bin\java.exe"
$jarPath = Join-Path $runtimeDir "$slug-backend.jar"
if (-not (Test-Path $javawPath -PathType Leaf)) { throw "缺少桌面 JRE（$javawPath），请先执行 desktop\assemble-runtime.ps1" }
if (-not (Test-Path $javaPath -PathType Leaf)) { throw "缺少桌面 JRE（$javaPath），请先执行 desktop\assemble-runtime.ps1" }
if (-not (Test-Path $jarPath -PathType Leaf)) { throw "缺少桌面后端 JAR（$jarPath），请先执行 desktop\assemble-runtime.ps1" }

if (-not $SkipTauriBuild) {
    Write-Host "[package-windows] 1/5 同步品牌并构建免安装桌面可执行程序（target=$rustTarget）..."
    node (Join-Path $rootDir "scripts/brand-sync.mjs")
    if ($LASTEXITCODE -ne 0) { throw "brand-sync 失败（退出码 $LASTEXITCODE）" }
    Push-Location $desktopDir
    try {
        npm run tauri -- build --no-bundle --target $rustTarget
        if ($LASTEXITCODE -ne 0) { throw "tauri build --no-bundle 失败（退出码 $LASTEXITCODE）" }
    } finally {
        Pop-Location
    }
} else {
    Write-Host "[package-windows] 1/5 跳过 tauri build，复用已有可执行文件"
}

$releaseBinDir = Join-Path $desktopDir "target\$rustTarget\release"
$exeSrc = Join-Path $releaseBinDir "$binName.exe"
if (-not (Test-Path $exeSrc -PathType Leaf)) {
    throw "未找到构建产物：$exeSrc"
}

$workDir = Join-Path ([System.IO.Path]::GetTempPath()) ("rukksh-win-release-" + [System.Guid]::NewGuid().ToString("N").Substring(0, 8))
$folderName = "$safeProduct-$ReleaseLabel-windows-$Arch"
$stageRoot = Join-Path $workDir "stage"
$bundleDir = Join-Path $stageRoot $folderName
New-Item -ItemType Directory -Force -Path $bundleDir | Out-Null

$signMode = "unsigned"
try {
    Write-Host "[package-windows] 2/5 组装免安装便携目录（$folderName）..."
    Copy-Item $exeSrc (Join-Path $bundleDir "$binName.exe") -Force

    # MSVC 默认静态链接 WebView2LoaderStatic.lib；若构建目录存在动态库则一并附带。
    $wv2Dll = Join-Path $releaseBinDir "WebView2Loader.dll"
    if (Test-Path $wv2Dll -PathType Leaf) {
        Copy-Item $wv2Dll (Join-Path $bundleDir "WebView2Loader.dll") -Force
    }

    $stagedRuntime = Join-Path $bundleDir "runtime"
    Copy-Item $runtimeDir $stagedRuntime -Recurse -Force

    $readmeText = @"
$productName ($ReleaseLabel) - Windows Portable ($Arch)

使用说明 / Quick Start:
1. 将整个压缩包解压到任意本地目录（请勿直接在压缩包预览窗口中双击运行）。
2. 双击 $binName.exe 启动，无需安装程序。
   - 本机模式：使用同目录 runtime\ 内置的 JRE 与后端服务，自动启动本地实例。
   - 远程模式：直接连接已部署的 $productName 服务器。
3. 数据默认保存在：%APPDATA%\$identifier
4. 需要 Windows 10 / 11 内置的 Microsoft Edge WebView2 Runtime（如系统精简版缺失，可从微软官网安装 Evergreen WebView2 Runtime）。
"@
    Set-Content -Path (Join-Path $bundleDir "README.txt") -Value $readmeText -Encoding UTF8

    $stagedExe = Join-Path $bundleDir "$binName.exe"
    $certB64 = $env:WINDOWS_CERTIFICATE_BASE64
    $certPass = $env:WINDOWS_CERTIFICATE_PASSWORD
    if (-not [string]::IsNullOrWhiteSpace($certB64)) {
        Write-Host "[package-windows] 3/5 使用 Authenticode 证书签名 $binName.exe..."
        if ([string]::IsNullOrWhiteSpace($certPass)) {
            throw "已提供 WINDOWS_CERTIFICATE_BASE64，但缺少 WINDOWS_CERTIFICATE_PASSWORD"
        }
        $signtool = Get-Command signtool.exe -ErrorAction SilentlyContinue
        if (-not $signtool) {
            $kitsBin = Get-ChildItem "C:\Program Files (x86)\Windows Kits\10\bin\*\x64\signtool.exe" -ErrorAction SilentlyContinue |
                Sort-Object FullName -Descending | Select-Object -First 1
            if ($kitsBin) { $signtool = $kitsBin }
        }
        if (-not $signtool) { throw "找不到 signtool.exe，请安装 Windows 10/11 SDK" }
        $signtoolPath = if ($signtool.PSObject.Properties['Source']) { $signtool.Source } else { $signtool.FullName }

        $timestampUrl = if ([string]::IsNullOrWhiteSpace($env:WINDOWS_TIMESTAMP_URL)) {
            "http://timestamp.digicert.com"
        } else {
            $env:WINDOWS_TIMESTAMP_URL
        }
        $pfxPath = Join-Path $workDir "signing.pfx"
        [System.IO.File]::WriteAllBytes($pfxPath, [System.Convert]::FromBase64String($certB64))
        try {
            & $signtoolPath sign /fd SHA256 /f $pfxPath /p $certPass /tr $timestampUrl /td SHA256 $stagedExe
            if ($LASTEXITCODE -ne 0) { throw "signtool 签名失败（退出码 $LASTEXITCODE）" }
            $sig = Get-AuthenticodeSignature $stagedExe
            if ($sig.Status -ne "Valid") {
                throw "Authenticode 签名校验未通过：$($sig.Status) - $($sig.StatusMessage)"
            }
            $signMode = "authenticode"
        } finally {
            if (Test-Path $pfxPath) { Remove-Item $pfxPath -Force }
        }
    } else {
        Write-Host "[package-windows] 3/5 未配置 WINDOWS_CERTIFICATE_BASE64，跳过 Authenticode 签名（免安装未签名模式）"
    }

    if (-not $SkipVerify) {
        Write-Host "[package-windows] 4/5 冒烟验证便携包可执行程序与内置运行时..."
        # 验证可执行文件能正常加载依赖并响应 CLI（不依赖窗口权限返回 ok=true，只要输出合法 JSON 即证明无缺失 DLL）。
        $cliOut = (& $stagedExe --computer-use list 2>&1 | Out-String).Trim()
        try {
            $cliJson = $cliOut | ConvertFrom-Json
            if ($null -eq $cliJson.ok) { throw "CLI 返回缺少 ok 字段" }
            Write-Host "[package-windows]   $binName.exe CLI 加载校验通过（ok=$($cliJson.ok)）"
        } catch {
            throw "$binName.exe CLI 启动异常，输出：$cliOut（错误：$_）"
        }

        $stagedJava = Join-Path $stagedRuntime "jre\bin\java.exe"
        $stagedJar = Join-Path $stagedRuntime "$slug-backend.jar"
        $javaVer = (& $stagedJava -version 2>&1 | Out-String).Trim()
        Write-Host $javaVer
        if ($LASTEXITCODE -ne 0) { throw "内置 JRE java.exe 验证失败" }

        $verifyDir = Join-Path $workDir "verify-run"
        New-Item -ItemType Directory -Force -Path (Join-Path $verifyDir "article"), (Join-Path $verifyDir "logs") | Out-Null
        $stdoutLog = Join-Path $verifyDir "stdout.log"
        $stderrLog = Join-Path $verifyDir "stderr.log"
        $token = "verify-" + [System.Guid]::NewGuid().ToString("N")
        $port = $null

        $savedEnv = @{}
        $envPairs = @{
            "RUKKSH_DESKTOP"         = "1"
            "RUKKSH_DESKTOP_RUNTIME" = $stagedRuntime
            "RUKKSH_LOCAL_TOKEN"     = $token
            "RUKKSH_DB_PATH"         = (Join-Path $verifyDir "rukksh.db")
            "RUKKSH_ARTICLE_DIR"     = (Join-Path $verifyDir "article")
            "RUKKSH_LOG_FILE"        = (Join-Path $verifyDir "logs\rukksh.log")
            "SERVER_SHUTDOWN"        = "immediate"
        }
        foreach ($k in $envPairs.Keys) {
            $savedEnv[$k] = [System.Environment]::GetEnvironmentVariable($k, "Process")
            [System.Environment]::SetEnvironmentVariable($k, $envPairs[$k], "Process")
        }
        $backendProc = $null
        try {
            $backendProc = Start-Process -FilePath $stagedJava `
                -ArgumentList @("-jar", "`"$stagedJar`"", "--server.address=127.0.0.1", "--server.port=0") `
                -WorkingDirectory $verifyDir `
                -RedirectStandardOutput $stdoutLog `
                -RedirectStandardError $stderrLog `
                -NoNewWindow -PassThru

            $deadline = (Get-Date).AddSeconds(60)
            while ((Get-Date) -lt $deadline) {
                if (Test-Path $stdoutLog) {
                    $content = Get-Content $stdoutLog -Raw -ErrorAction SilentlyContinue
                    if ($content -match 'RUKKSH_READY port=(\d+)') {
                        $port = $Matches[1]
                        break
                    }
                }
                if ($backendProc.HasExited) {
                    Write-Host (Get-Content $stdoutLog -Raw -ErrorAction SilentlyContinue)
                    Write-Host (Get-Content $stderrLog -Raw -ErrorAction SilentlyContinue)
                    throw "内置后端进程提前退出（code=$($backendProc.ExitCode)）"
                }
                Start-Sleep -Milliseconds 500
            }
            if (-not $port) {
                Write-Host (Get-Content $stdoutLog -Raw -ErrorAction SilentlyContinue)
                Write-Host (Get-Content $stderrLog -Raw -ErrorAction SilentlyContinue)
                throw "60 秒内未收到 RUKKSH_READY 握手"
            }

            $baseUrl = "http://127.0.0.1:$port"
            Write-Host "[package-windows]   后端已就绪：$baseUrl"
            $health = Invoke-RestMethod -Uri "$baseUrl/api/health" -Headers @{ "X-Rukksh-Token" = $token } -TimeoutSec 10
            if ($health.status -ne "ok") { throw "健康检查状态异常：$($health | ConvertTo-Json -Compress)" }
            if ([string]::IsNullOrWhiteSpace($health.version) -or $health.version -eq "dev") {
                throw "打包后端版本号不应为 dev：$($health.version)"
            }
            if (-not [string]::IsNullOrWhiteSpace($ExpectVersion) -and $health.version -ne $ExpectVersion) {
                throw "版本号不匹配：期望 $ExpectVersion，实际 $($health.version)"
            }
            Write-Host "[package-windows]   /api/health 通过：service=$($health.service) version=$($health.version)"

            $indexResp = Invoke-WebRequest -Uri "$baseUrl/" -UseBasicParsing -TimeoutSec 10
            if ($indexResp.Content -notlike '*<div id="root"></div>*') {
                throw "首页 HTML 缺少 #root 挂载点"
            }
            $manifest = Invoke-RestMethod -Uri "$baseUrl/api/site/manifest.webmanifest" -TimeoutSec 10
            if ($manifest.display -ne "standalone" -or $manifest.icons.Count -lt 4) {
                throw "PWA 清单校验失败"
            }
            Write-Host "[package-windows]   内置前端与 PWA 清单校验通过"
        } finally {
            if ($backendProc -and -not $backendProc.HasExited) {
                try { $backendProc.Kill(); $backendProc.WaitForExit(5000) | Out-Null } catch {}
            }
            foreach ($k in $savedEnv.Keys) {
                [System.Environment]::SetEnvironmentVariable($k, $savedEnv[$k], "Process")
            }
        }
    } else {
        Write-Host "[package-windows] 4/5 已跳过运行时冒烟验证"
    }

    Write-Host "[package-windows] 5/5 打包便携压缩包 (.zip)..."
    New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
    $resolvedOut = (Resolve-Path $OutputDir).Path
    $zipName = "$folderName.zip"
    $zipPath = Join-Path $resolvedOut $zipName
    if (Test-Path $zipPath) { Remove-Item $zipPath -Force }

    # 内置后端 JAR 与 jlink 运行时已预压缩，Fastest 保持标准 ZIP 兼容同时显著缩短 CI 打包耗时。
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [System.IO.Compression.ZipFile]::CreateFromDirectory(
        $stageRoot,
        $zipPath,
        [System.IO.Compression.CompressionLevel]::Fastest,
        $false
    )

    $hash = (Get-FileHash -Path $zipPath -Algorithm SHA256).Hash.ToLowerInvariant()
    Set-Content -Path "$zipPath.sha256" -Value "$hash  $zipName" -Encoding Ascii

    $sizeMb = [math]::Round((Get-Item $zipPath).Length / 1MB, 1)
    Write-Host ""
    Write-Host "[package-windows] 完成！"
    Write-Host "  产物：$zipPath（$sizeMb MB）"
    Write-Host "  校验：$zipPath.sha256"
    Write-Host "  签名：$signMode"
} finally {
    if (Test-Path $workDir) { Remove-Item -Recurse -Force $workDir -ErrorAction SilentlyContinue }
}
