# Windows x64 便携包。默认构建运行时和桌面程序，签名可选。
# powershell -ExecutionPolicy Bypass -File scripts/release/package-windows.ps1 -ReleaseLabel v0.2.0
# 仅更新本地运行时：-AssembleOnly [-SkipFrontend] [-SkipJre] [-BackendJar <path>]
[CmdletBinding()]
param(
    [ValidateSet("x64")][string]$Arch = "x64",
    [string]$ReleaseLabel = "",
    [string]$Commit = "",
    [string]$ReleaseDate = "",
    [string]$ExpectVersion = "",
    [string]$OutputDir = "",
    [switch]$AssembleOnly,
    [switch]$SkipRuntime,
    [switch]$SkipFrontend,
    [switch]$SkipJre,
    [string]$BackendJar = "",
    [switch]$SkipTauriBuild,
    [switch]$SkipVerify,
    [switch]$Help
)

$ErrorActionPreference = "Stop"
if ($Help) {
    Write-Host @"
package-windows.ps1 [-ReleaseLabel <tag>] [-OutputDir <dir>] [-ExpectVersion <version>]
  -Commit          关于面板提交号（默认由构建工具读取 Git）
  -ReleaseDate     关于面板发布日期（默认当天）
  -AssembleOnly    仅组装 desktop/runtime，不打包 ZIP
  -SkipFrontend    复用 frontend/dist
  -BackendJar      指定已有的后端 JAR，跳过前端与 Maven
  -SkipJre         复用 runtime/jre
  -SkipRuntime     复用现有运行时，重新构建桌面端
  -SkipTauriBuild  复用现有 EXE 和运行时
  -SkipVerify      跳过 CLI 与后端冒烟测试
完整构建需要 Node/npm、Maven、JDK 21+ 和 Rust / Tauri Windows 构建环境。
"@
    return
}
if ($SkipTauriBuild) { $SkipRuntime = $true }
if ($SkipRuntime -and ($AssembleOnly -or $SkipFrontend -or $SkipJre -or $BackendJar)) {
    throw "复用运行时与重新组装参数不能同时使用"
}
$rootDir = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot "..\..")).Path
$desktopDir = Join-Path $rootDir "desktop"
$runtimeDir = Join-Path $desktopDir "runtime"
$rustTarget = "x86_64-pc-windows-msvc"
if (-not $OutputDir) { $OutputDir = Join-Path $rootDir "dist\release" }
$brand = Get-Content -LiteralPath (Join-Path $rootDir "branding.json") -Raw -Encoding UTF8 | ConvertFrom-Json
$productName = [string]$brand.displayName
$slug = [string]$brand.slug
$identifier = [string]$brand.identifier
if ($slug -cnotmatch '^[a-z0-9][a-z0-9-]*$' -or -not $productName -or -not $identifier) {
    throw "branding.json 中的品牌配置无效"
}
$binName = if ($productName -cmatch '^[A-Za-z0-9][A-Za-z0-9_-]*$') { $productName } else { $slug }
$safeProduct = ($productName -replace '[^A-Za-z0-9._-]+', '-').Trim('-')
if (-not $safeProduct) { $safeProduct = $slug }
$version = (Get-Content -LiteralPath (Join-Path $desktopDir "tauri.conf.json") -Raw -Encoding UTF8 | ConvertFrom-Json).version
if (-not $ReleaseLabel) { $ReleaseLabel = $env:RUKKSH_ABOUT_VERSION }
if (-not $ReleaseLabel -and (Test-Path -LiteralPath (Join-Path $rootDir ".git")) -and (Get-Command git -ErrorAction SilentlyContinue)) {
    $ReleaseLabel = git -C $rootDir tag --points-at HEAD | Select-Object -First 1
}
if (-not $ReleaseLabel) { $ReleaseLabel = "v$version" }
if ($ReleaseLabel -notmatch '^[a-z0-9][a-z0-9._+-]*$') { throw "发布标签格式无效：$ReleaseLabel" }
if ($ReleaseLabel -match '^v?(\d+\.\d+\.\d+(?:-[a-z0-9.-]+)?)$') { $version = $Matches[1] }
$jarName = "$slug-backend.jar"

function Invoke-BuildTool([string]$Tool, [string[]]$Arguments) {
    & $Tool @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Tool 执行失败（退出码 $LASTEXITCODE）" }
}

function Initialize-NodeModules([string]$Directory) {
    if (-not (Test-Path -LiteralPath (Join-Path $Directory "node_modules"))) {
        Invoke-BuildTool npm @("--prefix", $Directory, "ci", "--no-audit", "--no-fund")
    }
}

function Assert-RuntimeFile([string]$File) {
    if (-not (Test-Path -LiteralPath $File -PathType Leaf) -or (Get-Item -LiteralPath $File).Length -eq 0) {
        throw "文件缺失或为空：$File"
    }
}

function Assert-Jre([string]$Directory) {
    Assert-RuntimeFile (Join-Path $Directory "bin\java.exe")
    Assert-RuntimeFile (Join-Path $Directory "bin\javaw.exe")
}

function Build-Runtime {
    $frontend = Join-Path $rootDir "frontend"
    $backend = Join-Path $rootDir "backend"
    $jre = Join-Path $runtimeDir "jre"
    if ($SkipJre) { Assert-Jre $jre }
    if ($BackendJar) {
        Assert-RuntimeFile $BackendJar
        $jar = (Resolve-Path -LiteralPath $BackendJar).Path
    }
    if (-not $BackendJar -or -not $SkipJre) {
        if ($env:JAVA_HOME) {
            $javaBin = Join-Path $env:JAVA_HOME "bin"
            Assert-RuntimeFile (Join-Path $javaBin "javac.exe")
            $env:PATH = "$javaBin$([IO.Path]::PathSeparator)$env:PATH"
        }
        $javacVersion = (& javac -version | Out-String).Trim()
        if ($LASTEXITCODE -ne 0 -or $javacVersion -notmatch 'javac\s+(\d+)' -or [int]$Matches[1] -lt 21) {
            throw "需要 JDK 21+，当前为 $javacVersion"
        }
    }
    if (-not $BackendJar) {
        if (-not (Get-Command mvn -ErrorAction SilentlyContinue)) { throw "找不到 mvn，请安装 Maven 并加入 PATH" }
        if (-not $SkipFrontend) {
            Initialize-NodeModules $frontend
            Push-Location -LiteralPath $frontend
            try {
                Invoke-BuildTool npm @("exec", "--offline", "--", "tsc", "-b")
                Invoke-BuildTool npm @("exec", "--offline", "--", "vite", "build")
            } finally { Pop-Location }
        }
        Assert-RuntimeFile (Join-Path $frontend "dist\index.html")
        Push-Location -LiteralPath $backend
        try {
            Invoke-BuildTool mvn @("-q", "-B", "-Pdesktop", "-Drevision=$version", "-DskipTests", "package")
        } finally { Pop-Location }
        $jar = Join-Path $backend "target\desktop-backend.jar"
        Assert-RuntimeFile $jar
    }

    # 同卷暂存，JRE 验证通过后才替换旧运行时。
    New-Item -ItemType Directory -Force -Path $runtimeDir | Out-Null
    $stage = Join-Path $desktopDir (".runtime-" + [guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Path $stage | Out-Null
    try {
        $newJar = Join-Path $stage $jarName
        Copy-Item -LiteralPath $jar -Destination $newJar
        if (-not $SkipJre) {
            $newJre = Join-Path $stage "jre"
            $modules = "java.base,java.compiler,java.desktop,java.instrument,java.logging,java.management,java.naming,java.net.http,java.prefs,java.rmi,java.scripting,java.security.jgss,java.security.sasl,java.sql,java.sql.rowset,java.transaction.xa,java.xml,java.xml.crypto,jdk.crypto.ec,jdk.jfr,jdk.unsupported,jdk.zipfs"
            Invoke-BuildTool jlink @("--add-modules", $modules, "--strip-debug", "--no-header-files", "--no-man-pages", "--compress=zip-6", "--output", $newJre)
            Assert-Jre $newJre
            Invoke-BuildTool (Join-Path $newJre "bin\java.exe") @("-version")
        }
        $backup = Join-Path $stage "previous-jre"
        if (-not $SkipJre -and (Test-Path -LiteralPath $jre)) { [IO.Directory]::Move($jre, $backup) }
        try {
            if (-not $SkipJre) { [IO.Directory]::Move($newJre, $jre) }
            Move-Item -LiteralPath $newJar -Destination (Join-Path $runtimeDir $jarName) -Force
        } catch {
            if (Test-Path -LiteralPath $backup) {
                if (Test-Path -LiteralPath $jre) { [IO.Directory]::Move($jre, $newJre) }
                [IO.Directory]::Move($backup, $jre)
            }
            throw
        }
        Get-ChildItem -LiteralPath $runtimeDir -File -Filter "*-backend.jar" |
            Where-Object { $_.Name -ne $jarName } | Remove-Item -Force
    } finally {
        Remove-Item -LiteralPath $stage -Recurse -Force
    }
}

if (-not $SkipRuntime) {
    Write-Host "[package-windows] 组装前端、后端和 JRE..."
    $previousPath = $env:PATH
    try { Build-Runtime } finally { $env:PATH = $previousPath }
    if (-not $BackendJar -and -not $ExpectVersion) { $ExpectVersion = $version }
}
Assert-Jre (Join-Path $runtimeDir "jre")
Assert-RuntimeFile (Join-Path $runtimeDir $jarName)
if ($AssembleOnly) {
    Write-Host "[package-windows] 运行时已就绪：$runtimeDir"
    return
}

$workDir = Join-Path ([IO.Path]::GetTempPath()) ("rukksh-win-" + [guid]::NewGuid().ToString("N"))
$folderName = "$safeProduct-$ReleaseLabel-windows-$Arch"
$stageRoot = Join-Path $workDir "stage"
$bundleDir = Join-Path $stageRoot $folderName
$releaseBinDir = Join-Path $desktopDir "target\$rustTarget\release"
$exeSrc = Join-Path $releaseBinDir "$binName.exe"
$signMode = "unsigned"
try {
    New-Item -ItemType Directory -Force -Path $bundleDir | Out-Null
    if (-not $SkipTauriBuild) {
        Write-Host "[package-windows] 1/5 构建桌面端（$rustTarget）..."
        Initialize-NodeModules $desktopDir
        $config = Join-Path $workDir "tauri.release.json"
        $override = @{ productName = $productName; identifier = $identifier; mainBinaryName = $binName; version = $version }
        [IO.File]::WriteAllText($config, ($override | ConvertTo-Json -Compress))
        $previousVersion = $env:RUKKSH_ABOUT_VERSION
        $previousCommit = $env:RUKKSH_ABOUT_COMMIT
        $previousDate = $env:RUKKSH_ABOUT_DATE
        Push-Location -LiteralPath $desktopDir
        try {
            $env:RUKKSH_ABOUT_VERSION = $ReleaseLabel
            if ($Commit) { $env:RUKKSH_ABOUT_COMMIT = $Commit }
            if ($ReleaseDate) { $env:RUKKSH_ABOUT_DATE = $ReleaseDate }
            Invoke-BuildTool npm @("exec", "--offline", "--", "tauri", "build", "--no-bundle", "--target", $rustTarget, "--config", $config)
        } finally {
            Pop-Location
            $env:RUKKSH_ABOUT_VERSION = $previousVersion
            $env:RUKKSH_ABOUT_COMMIT = $previousCommit
            $env:RUKKSH_ABOUT_DATE = $previousDate
        }
    }
    Assert-RuntimeFile $exeSrc
    Write-Host "[package-windows] 2/5 组装免安装便携目录（$folderName）..."
    Copy-Item $exeSrc (Join-Path $bundleDir "$binName.exe") -Force

    # MSVC 默认静态链接 WebView2LoaderStatic.lib；若构建目录存在动态库则一并附带。
    $wv2Dll = Join-Path $releaseBinDir "WebView2Loader.dll"
    if (Test-Path $wv2Dll -PathType Leaf) {
        Copy-Item $wv2Dll (Join-Path $bundleDir "WebView2Loader.dll") -Force
    }

    $stagedRuntime = Join-Path $bundleDir "runtime"
    New-Item -ItemType Directory -Path $stagedRuntime | Out-Null
    Copy-Item -LiteralPath (Join-Path $runtimeDir "jre") -Destination $stagedRuntime -Recurse
    Copy-Item -LiteralPath (Join-Path $runtimeDir $jarName) -Destination $stagedRuntime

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
        Invoke-BuildTool $stagedJava @("-version")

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
            "SSO_SERVER_URL"         = ""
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
            if ($indexResp.Content -notmatch '<script type="module"[^>]*src="(/assets/[^" ]+\.js)"') {
                throw "首页 HTML 未找到前端主脚本"
            }
            $asset = Invoke-WebRequest -Uri "$baseUrl$($Matches[1])" -UseBasicParsing -TimeoutSec 10
            if ([string]$asset.Headers["Content-Type"] -notmatch '^(application|text)/(javascript|ecmascript)') {
                throw "前端主脚本 MIME 异常"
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
