# 组装桌面端运行时（Windows）：品牌同步 → 前端构建 → 后端 jar（内含前端产物）→ jlink 裁剪 JRE。
#
# 产物落在 desktop/runtime/，由 tauri.conf.json 的 bundle.resources 随应用分发；本机模式启动时
# 按 branding.json 的 slug 去找 <slug>-backend.jar 与 jre/bin/javaw.exe（见 src/backend.rs 的
# runtime_dir）。所以改名 slug 之后必须重跑本脚本，否则壳会报"未找到内置后端运行时"。
#
# macOS / Linux 使用 ../scripts/release/package-macos.sh --assemble-only，见 README.md。
# 用法（在 desktop/ 目录执行；从别处调用也行，脚本按自身位置解析路径）：
#   powershell -ExecutionPolicy Bypass -File assemble-runtime.ps1
#   powershell -ExecutionPolicy Bypass -File assemble-runtime.ps1 -SkipFrontend
#   powershell -ExecutionPolicy Bypass -File assemble-runtime.ps1 -SkipFrontend -SkipJre
#   powershell -ExecutionPolicy Bypass -File assemble-runtime.ps1 -BackendJar path\to\rukksh-backend.jar
#
#   不带参数              全量：前端 → jar → jre
#   -SkipFrontend         前端产物没动，重打 jar + 重做 jre
#   -SkipFrontend -SkipJre  只重打 jar（保留现成 jre，最快）
#   -BackendJar <path>    复用已构建的含前端后端 fat JAR（跳过前端构建与 Maven 打包）
[CmdletBinding()]
param(
    # 跳过前端构建，复用已有的 frontend/dist（改了 frontend/ 就别跳）
    [switch]$SkipFrontend,
    # 不重做 jlink 裁剪的 JRE，保留 runtime/jre（改了 jlink 模块集或换了 JDK 就别跳）
    [switch]$SkipJre,
    # 复用已构建好的后端 fat JAR（例如 CI 中 build-core 产出的跨平台 JAR）
    [string]$BackendJar = ""
)

$ErrorActionPreference = "Stop"

$desktop = Resolve-Path $PSScriptRoot
$root = Resolve-Path (Join-Path $PSScriptRoot "..")
$frontend = Join-Path $root "frontend"
$backend = Join-Path $root "backend"
$runtime = Join-Path $desktop "runtime"

if ($env:JAVA_HOME) {
    $javaBin = Join-Path $env:JAVA_HOME "bin"
    if (Test-Path $javaBin) {
        $env:PATH = "$javaBin;$env:PATH"
    }
}

$javac = Get-Command javac -ErrorAction SilentlyContinue
if (-not $javac) { throw "找不到 javac，请安装 JDK 21+ 或设置 JAVA_HOME" }
$javacVersion = (& javac -version 2>&1 | Out-String).Trim()
if ($javacVersion -match '(\d+)(?:\.\d+)*') {
    $javaMajor = [int]$Matches[1]
    if ($javaMajor -lt 21) { throw "需要 JDK 21+，当前为 $javacVersion" }
}
Write-Host "使用 JDK：$($javac.Source)（$javacVersion）"

if (-not $SkipJre) {
    if (-not (Get-Command jlink -ErrorAction SilentlyContinue)) {
        throw "找不到 jlink，请使用完整 JDK 21+"
    }
} elseif (-not (Test-Path (Join-Path $runtime "jre\bin\javaw.exe"))) {
    throw "runtime\jre\bin\javaw.exe 不存在，不能 -SkipJre；去掉该开关重跑"
}

# 品牌名以根 branding.json 为准：先同步静态配置，再取 slug 拼出 jar 名
node (Join-Path $root "scripts/brand-sync.mjs")
if ($LASTEXITCODE -ne 0) { throw "brand-sync 失败（退出码 $LASTEXITCODE）" }
$slug = (Get-Content (Join-Path $root "branding.json") -Raw | ConvertFrom-Json).slug
if ([string]::IsNullOrWhiteSpace($slug)) { throw "branding.json 里没读到 slug" }
$jarName = "$slug-backend.jar"

$resolvedBackendJar = ""
if (-not [string]::IsNullOrWhiteSpace($BackendJar)) {
    if (-not (Test-Path $BackendJar -PathType Leaf)) {
        throw "指定的 -BackendJar 不存在：$BackendJar"
    }
    $resolvedBackendJar = (Resolve-Path $BackendJar).Path
    if ((Get-Item $resolvedBackendJar).Length -le 0) {
        throw "指定的 -BackendJar 为空文件：$resolvedBackendJar"
    }
    Write-Host "== 1/3 复用预构建后端 JAR（跳过前端构建）=="
    Write-Host "== 2/3 复用预构建后端 JAR：$resolvedBackendJar =="
} else {
    # 1/3 前端：产物进 frontend/dist，下一步由 -Pdesktop 拷进 jar 的 static/
    if ($SkipFrontend) {
        if (-not (Test-Path (Join-Path $frontend "dist\index.html"))) {
            throw "frontend/dist 不存在，不能 -SkipFrontend；去掉该开关重跑"
        }
        Write-Host "== 1/3 跳过前端构建（复用 frontend/dist）=="
    } else {
        Write-Host "== 1/3 构建前端 =="
        Push-Location $frontend
        try {
            npm run build
            if ($LASTEXITCODE -ne 0) { throw "前端构建失败（退出码 $LASTEXITCODE）" }
        } finally { Pop-Location }
    }

    # 2/3 后端：-Pdesktop 会把前端 dist 拷进 jar 的 static/，--server.port=0 由壳启动时给
    Write-Host "== 2/3 打包后端（-Pdesktop 会把前端产物拷进 jar 的 static/）=="
    Push-Location $backend
    try {
        & .\mvnw.cmd -q -B -Pdesktop -DskipTests package
        if ($LASTEXITCODE -ne 0) { throw "后端打包失败（退出码 $LASTEXITCODE）" }
    } finally { Pop-Location }

    # 由 pom.xml 的项目自身 version 精确匹配本次产物，避免误取 target 中其他版本的旧 jar
    $pomXml = (Get-Content (Join-Path $backend "pom.xml") -Raw) -replace '(?s)<parent>.*?</parent>', ''
    if ($pomXml -match '<version>([^<]+)</version>') {
        $backendVersion = $Matches[1].Trim()
        $candidate = Join-Path $backend "target\$slug-backend-$backendVersion.jar"
        if (Test-Path $candidate -PathType Leaf) {
            $resolvedBackendJar = (Resolve-Path $candidate).Path
        }
    }
    if (-not $resolvedBackendJar) {
        $jar = Get-ChildItem (Join-Path $backend "target\$slug-backend-*.jar") |
               Where-Object { $_.Name -notlike "*.original" } |
               Sort-Object LastWriteTime -Descending |
               Select-Object -First 1
        if (-not $jar) { throw "没找到 target\$slug-backend-*.jar，打包步骤没成功？" }
        $resolvedBackendJar = $jar.FullName
    }
}

if (-not (Test-Path $runtime)) { New-Item -ItemType Directory -Force -Path $runtime | Out-Null }

# 3/3 jlink：先输出到临时目录再替换，失败时保留旧 runtime/jre
if ($SkipJre) {
    Write-Host "== 3/3 跳过 jlink（保留 runtime/jre）=="
} else {
    Write-Host "== 3/3 生成 jlink 运行时 =="
    $jre = Join-Path $runtime "jre"
    $stagingRoot = Join-Path $runtime (".jlink-" + [System.Guid]::NewGuid().ToString("N").Substring(0, 8))
    $stagingJre = Join-Path $stagingRoot "jre"
    New-Item -ItemType Directory -Force -Path $stagingRoot | Out-Null
    try {
        # 模块集覆盖 Spring Boot(web/jdbc/logging)、sqlite-jdbc、OkHttp、sshj、docker-java 及 Playwright(jdk.zipfs) 的实际依赖
        $modules = @(
            "java.base", "java.compiler", "java.desktop", "java.instrument", "java.logging",
            "java.management", "java.naming", "java.net.http", "java.prefs", "java.rmi",
            "java.scripting", "java.security.jgss", "java.security.sasl", "java.sql",
            "java.sql.rowset", "java.transaction.xa", "java.xml", "java.xml.crypto",
            "jdk.crypto.ec", "jdk.jfr", "jdk.unsupported", "jdk.zipfs"
        ) -join ","

        jlink --add-modules $modules --strip-debug --no-header-files --no-man-pages `
              --compress=zip-6 --output $stagingJre
        if ($LASTEXITCODE -ne 0) { throw "jlink 失败（退出码 $LASTEXITCODE，需 PATH 里有 jlink）" }

        & (Join-Path $stagingJre "bin\java.exe") -version
        if ($LASTEXITCODE -ne 0) { throw "jlink 产物 java.exe 验证失败" }

        if (Test-Path $jre) { Remove-Item -Recurse -Force $jre }
        Move-Item -Path $stagingJre -Destination $jre
    } finally {
        if (Test-Path $stagingRoot) { Remove-Item -Recurse -Force $stagingRoot }
    }
}

$destJar = Join-Path $runtime $jarName
if ($resolvedBackendJar -ne $destJar) {
    Copy-Item $resolvedBackendJar $destJar -Force
}

# 清掉别的 slug 留下的旧 jar
Get-ChildItem $runtime -Filter "*-backend.jar" |
    Where-Object { $_.Name -ne $jarName } |
    ForEach-Object {
        Write-Host "== 清理旧名 jar：$($_.Name)（当前 slug 是 $slug）=="
        Remove-Item $_.FullName -Force
    }

Write-Host ""
Write-Host "完成：$runtime"
Write-Host ("  {0}  {1} MB" -f $jarName, [math]::Round((Get-Item $destJar).Length / 1MB, 1))
Write-Host ("  jre  {0}" -f $(if (Test-Path (Join-Path $runtime "jre\bin\javaw.exe")) { "已就绪" } else { "缺失（去掉 -SkipJre 重跑）" }))
Write-Host "接着在 desktop/ 执行：npm run dev 或 npm run release:windows"
