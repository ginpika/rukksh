#!/usr/bin/env bash
# macOS 一体化打包脚本（含运行时组装）：
# 前端构建 → 内含前端的后端 JAR → jlink JRE → 构建 Rukksh.app →
# 由内而外签名内置 JRE 与应用（支持正式 Developer ID 与 Ad-hoc 渐进模式）→
# 运行时实测冒烟 → 打包标准拖拽安装 .dmg → 可选公证与装订 → 生成 SHA256 校验。
#
# 用法：
#   bash scripts/release/package-macos.sh [选项]
#   仅组装开发运行时（macOS / Linux 均可）：
#   bash scripts/release/package-macos.sh --assemble-only [--skip-frontend] [--skip-jre] [--backend-jar <path>]
#
# 可选环境变量（全部缺省时自动走 Ad-hoc 自签模式，零 Secrets 即可跑通）：
#   JAVA_HOME                   显式指定 JDK 21+ 目录（缺省自动探测）
#   RUKKSH_ABOUT_VERSION        关于面板版本号（可被 --release-label 覆盖）
#   RUKKSH_ABOUT_COMMIT         关于面板提交号（可被 --commit 覆盖）
#   RUKKSH_ABOUT_DATE           关于面板发布日期（可被 --release-date 覆盖）
#   APPLE_SIGNING_IDENTITY      Developer ID Application 证书名（例如 "Developer ID Application: ... (TEAMID)"）
#   APPLE_CERTIFICATE           Base64 编码的 .p12 证书（CI 自动导入临时钥匙串）
#   APPLE_CERTIFICATE_PASSWORD  .p12 证书密码
#   APPLE_API_KEY               App Store Connect API Key ID（用于公证）
#   APPLE_API_ISSUER            App Store Connect Issuer ID（用于公证）
#   APPLE_API_KEY_BASE64        Base64 编码的 AuthKey_*.p8 内容（或使用 APPLE_API_KEY_PATH）
#   APPLE_API_KEY_PATH          本地 AuthKey_*.p8 文件路径
#   APPLE_ID / APPLE_PASSWORD / APPLE_TEAM_ID  Apple ID 公证凭据（API Key 的备选方式）
set -euo pipefail

script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
root_dir="$(cd -- "$script_dir/../.." && pwd)"
desktop_dir="$root_dir/desktop"
runtime_dir="$desktop_dir/runtime"
entitlements="$desktop_dir/macos/Entitlements.plist"

arch=""
release_label=""
about_version="${RUKKSH_ABOUT_VERSION:-}"
about_commit="${RUKKSH_ABOUT_COMMIT:-}"
about_date="${RUKKSH_ABOUT_DATE:-}"
expect_version=""
output_dir="$root_dir/dist/release"
skip_runtime=false
skip_frontend=false
skip_jre=false
prebuilt_jar=""
assemble_only=false
skip_tauri_build=false
skip_verify=false
verify_dir=""

usage() {
    cat <<'EOF'
用法：bash scripts/release/package-macos.sh [选项]

运行时组装（默认随打包自动执行）：
  --assemble-only           仅组装 desktop/runtime/（前端 + 后端 JAR + JRE），不构建 .app / .dmg
  --skip-runtime            跳过运行时组装，直接复用已有 desktop/runtime/
  --skip-frontend           复用已有 frontend/dist，仅重新打包后端 JAR（和 JRE）
  --skip-jre                复用已有 desktop/runtime/jre，通常与 --skip-frontend 一起使用
  --backend-jar <path>      复用已构建的含前端后端 fat JAR（跳过前端构建与 Maven 打包）

打包与关于面板信息：
  --arch <arm64|x64>        目标架构（默认跟随当前主机架构）
  --release-label <label>   产物文件名标签及关于面板版本号（如 v1.0-beta.2；默认取精确 git tag 或 tauri.conf.json）
  --commit <hash>           关于面板提交号（默认取 git rev-parse --short=7 HEAD，也可设 RUKKSH_ABOUT_COMMIT）
  --release-date <date>     关于面板发布日期（支持 YYYY-MM-DD 或中文日期，默认当天；也可设 RUKKSH_ABOUT_DATE）
  --expect-version <ver>    校验 /api/health 返回的版本号（可选）
  --output-dir <dir>        产物输出目录（默认 dist/release）
  --skip-tauri-build        复用已有 target/<triple>/release/bundle/macos/*.app（同时跳过运行时组装）
  --verify-only <dir>       仅验证指定运行时目录，可配合 --expect-version
  --skip-verify             跳过运行时启动冒烟校验
  -h, --help                显示帮助

组装运行时需要 Node/npm、Maven 和完整 JDK 21+（含 jlink），JAVA_HOME 可显式选择 JDK。
EOF
}

format_cn_date() {
    local raw="$1"
    if [[ "$raw" =~ ^([0-9]{4})-0?([0-9]{1,2})-0?([0-9]{1,2})$ ]]; then
        printf '%s 年 %s 月 %s 日' "${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}" "${BASH_REMATCH[3]}"
    else
        printf '%s' "$raw"
    fi
}

fail() { printf '[package-macos] 错误：%s\n' "$*" >&2; exit 1; }

while (($# > 0)); do
    case "$1" in
        --assemble-only) assemble_only=true;;
        --skip-runtime) skip_runtime=true;;
        --skip-frontend) skip_frontend=true;;
        --skip-jre) skip_jre=true;;
        --backend-jar)
            shift
            (($# > 0)) || fail "--backend-jar 缺少文件路径参数"
            prebuilt_jar="$1"
            ;;
        --backend-jar=*)
            prebuilt_jar="${1#--backend-jar=}"
            [[ -n "$prebuilt_jar" ]] || fail "--backend-jar 缺少文件路径参数"
            ;;
        --arch) shift; arch="${1:-}";;
        --arch=*) arch="${1#--arch=}";;
        --release-label) shift; release_label="${1:-}"; about_version="$release_label";;
        --release-label=*) release_label="${1#--release-label=}"; about_version="$release_label";;
        --commit) shift; about_commit="${1:-}";;
        --commit=*) about_commit="${1#--commit=}";;
        --release-date) shift; about_date="${1:-}";;
        --release-date=*) about_date="${1#--release-date=}";;
        --expect-version) shift; expect_version="${1:-}";;
        --expect-version=*) expect_version="${1#--expect-version=}";;
        --output-dir) shift; output_dir="${1:-}";;
        --output-dir=*) output_dir="${1#--output-dir=}";;
        --skip-tauri-build) skip_tauri_build=true;;
        --verify-only) shift; verify_dir="${1:-}"; [[ -n "$verify_dir" ]] || fail "--verify-only 缺少目录";;
        --skip-verify) skip_verify=true;;
        -h|--help) usage; exit 0;;
        *) usage >&2; fail "未知参数：$1";;
    esac
    shift
done

if "$skip_tauri_build"; then skip_runtime=true; fi
if "$skip_runtime" && { "$assemble_only" || "$skip_frontend" || "$skip_jre" || [[ -n "$prebuilt_jar" ]]; }; then
    fail "复用运行时与重新组装参数不能同时使用"
fi
if [[ -n "$verify_dir" ]] && { "$assemble_only" || "$skip_runtime" || "$skip_verify" || "$skip_frontend" || "$skip_jre" || [[ -n "$prebuilt_jar" ]]; }; then
    fail "--verify-only 不能与组装或跳过验证选项同时使用"
fi

# 统一退出清理：同时覆盖 jlink 暂存目录、临时签名钥匙串与打包工作目录。
staging_dir=""
work_dir=""
keychain_path=""
original_keychains=()
cleanup() {
    if [[ -n "$staging_dir" && -d "$staging_dir" && ! -d "$staging_dir/previous-jre" ]]; then
        rm -rf -- "$staging_dir"
    fi
    if [[ -n "$keychain_path" && -f "$keychain_path" ]]; then
        security delete-keychain "$keychain_path" >/dev/null 2>&1 || true
        if ((${#original_keychains[@]} > 0)); then
            security list-keychains -d user -s "${original_keychains[@]}" >/dev/null 2>&1 || true
        fi
    fi
    if [[ -n "$work_dir" && -d "$work_dir" ]]; then
        rm -rf -- "$work_dir"
    fi
}
trap cleanup EXIT

slug="$(node -e 'const b = require(process.argv[1]); if (!/^[a-z0-9][a-z0-9-]*$/.test(b.slug)) process.exit(1); process.stdout.write(b.slug)' "$root_dir/branding.json")"
jar_name="$slug-backend.jar"

# 在子 shell 中运行，避免冒烟测试覆盖打包阶段的清理逻辑。
verify_runtime() (
    [[ -d "$1" ]] || fail "运行时目录不存在：$1"
    runtime_dir="$(cd -- "$1" && pwd)"
    java_bin="$runtime_dir/jre/bin/java"
    jar_path="$runtime_dir/$slug-backend.jar"

    [[ -x "$java_bin" ]] || fail "找不到可执行 JRE：$java_bin"
    [[ -f "$jar_path" && -s "$jar_path" ]] || fail "找不到后端 JAR：$jar_path"

    printf '[verify-runtime] 检查内置 JRE 版本...\n'
    java_ver_out="$("$java_bin" -version 2>&1)"
    printf '%s\n' "$java_ver_out"
    printf '%s\n' "$java_ver_out" | grep -Eq 'version "2[1-9]\.|version "[3-9][0-9]\.' \
        || fail "内置 JRE 版本不是 21+：$java_ver_out"

    work_dir="$(mktemp -d "${TMPDIR:-/tmp}/rukksh-runtime-verify.XXXXXX")"
    backend_pid=""
    stop_backend() {
        if [[ -n "$backend_pid" ]] && kill -0 "$backend_pid" 2>/dev/null; then
            kill "$backend_pid" 2>/dev/null || true
            for _ in 1 2 3 4 5; do
                kill -0 "$backend_pid" 2>/dev/null || break
                sleep 0.2
            done
            kill -9 "$backend_pid" 2>/dev/null || true
            wait "$backend_pid" 2>/dev/null || true
        fi
        rm -rf -- "$work_dir"
    }
    trap stop_backend EXIT

    mkdir -p "$work_dir/article" "$work_dir/logs"
    log_file="$work_dir/stdout.log"
    token="verify-$(date +%s)-$$"

    printf '[verify-runtime] 启动内置后端冒烟验证...\n'
    (
        cd -- "$work_dir"
        SSO_SERVER_URL= \
        RUKKSH_DESKTOP=1 \
        RUKKSH_DESKTOP_RUNTIME="$runtime_dir" \
        RUKKSH_LOCAL_TOKEN="$token" \
        RUKKSH_DB_PATH="$work_dir/rukksh.db" \
        RUKKSH_ARTICLE_DIR="$work_dir/article" \
        RUKKSH_LOG_FILE="$work_dir/logs/rukksh.log" \
        SERVER_SHUTDOWN=immediate \
        exec "$java_bin" -jar "$jar_path" --server.address=127.0.0.1 --server.port=0
    ) >"$log_file" 2>&1 &
    backend_pid="$!"

    port=""
    for _ in $(seq 1 120); do
        if ! kill -0 "$backend_pid" 2>/dev/null; then
            printf '[verify-runtime] 后端进程提前退出，日志如下：\n' >&2
            cat "$log_file" >&2 || true
            fail "内置后端启动失败"
        fi
        port="$(sed -nE 's/.*RUKKSH_READY port=([0-9]+).*/\1/p' "$log_file" | head -n 1 || true)"
        if [[ -n "$port" ]]; then
            break
        fi
        sleep 0.5
    done

    if [[ -z "$port" ]]; then
        printf '[verify-runtime] 60 秒内未收到 RUKKSH_READY 握手，日志如下：\n' >&2
        cat "$log_file" >&2 || true
        fail "等待后端就绪超时"
    fi

    base_url="http://127.0.0.1:$port"
    printf '[verify-runtime] 后端已就绪：%s\n' "$base_url"

    health_json="$(curl --noproxy 127.0.0.1 --fail --silent --show-error --max-time 10 \
        -H "X-Rukksh-Token: $token" "$base_url/api/health")"
    node -e '
    const health = JSON.parse(process.argv[1]);
    const expected = process.argv[2];
    if (health.status !== "ok") {
      console.error("健康检查状态异常:", health);
      process.exit(1);
    }
    if (!health.version || health.version === "dev") {
      console.error("打包后端版本号不应为 dev:", health);
      process.exit(1);
    }
    if (expected && health.version !== expected) {
      console.error(`版本号不匹配：期望 ${expected}，实际 ${health.version}`);
      process.exit(1);
    }
    console.log(`[verify-runtime] /api/health 通过：service=${health.service} version=${health.version}`);
    ' "$health_json" "$expect_version"

    html="$(curl --noproxy 127.0.0.1 --fail --silent --show-error --max-time 10 "$base_url/")"
    grep -Fq '<div id="root"></div>' <<< "$html" || fail "首页 HTML 缺少 #root 挂载点"
    asset="$(sed -nE 's|.*<script type="module"[^>]*src="(/assets/[^" ]+\.js)".*|\1|p' <<< "$html" | head -n 1)"
    [[ -n "$asset" ]] || fail "首页 HTML 未找到前端主脚本资源"
    content_type="$(curl --noproxy 127.0.0.1 --fail --silent --show-error --max-time 10 --output /dev/null --write-out '%{content_type}' "$base_url$asset")"
    printf '%s\n' "$content_type" | grep -Eq '^(application|text)/(javascript|ecmascript)' \
        || fail "前端主脚本 MIME 异常：$content_type"

    manifest_json="$(curl --noproxy 127.0.0.1 --fail --silent --show-error --max-time 10 "$base_url/api/site/manifest.webmanifest")"
    node -e '
    const m = JSON.parse(process.argv[1]);
    if (m.display !== "standalone" || !Array.isArray(m.icons) || m.icons.length < 4) {
      console.error("PWA 清单异常:", m);
      process.exit(1);
    }
    ' "$manifest_json"

    printf '[verify-runtime] 运行时冒烟验证全部通过（%s）\n' "$runtime_dir"
)

if [[ -n "$verify_dir" ]]; then
    verify_runtime "$verify_dir"
    exit 0
fi

product_name="$(node -e 'const b = require(process.argv[1]); process.stdout.write(b.displayName)' "$root_dir/branding.json")"
conf_version="$(node -e 'const c = require(process.argv[1]); process.stdout.write(c.version)' "$desktop_dir/tauri.conf.json")"
if [[ -z "$release_label" ]]; then
    if [[ -n "$about_version" ]]; then
        release_label="$about_version"
    else
        exact_tag="$(git -C "$root_dir" describe --tags --exact-match HEAD 2>/dev/null || true)"
        release_label="${exact_tag:-v$conf_version}"
    fi
fi
[[ "$release_label" =~ ^[a-zA-Z0-9][a-zA-Z0-9._+-]*$ ]] || fail "发布标签格式无效：$release_label"
build_version="$conf_version"
if [[ "$release_label" =~ ^[vV]?([0-9]+\.[0-9]+\.[0-9]+(-[a-zA-Z0-9.-]+)?)$ ]]; then
    build_version="${BASH_REMATCH[1]}"
fi

ensure_dependencies() {
    [[ -d "$1/node_modules" ]] || npm --prefix "$1" ci --no-audit --no-fund
}

select_jdk() {
    # macOS 的 /usr/bin/java 可能只是系统入口；Homebrew JDK 不一定注册到 java_home。
    # 显式 JAVA_HOME 优先，否则优先选择项目使用的 JDK 21。
    if [[ -z "${JAVA_HOME:-}" && "$(uname -s)" == Darwin ]]; then
        detected_jdk="$(/usr/libexec/java_home -F -v 21 2>/dev/null || true)"
        if [[ -z "$detected_jdk" ]] && command -v brew >/dev/null; then
            brew_jdk="$(brew --prefix openjdk@21 2>/dev/null || true)"
            if [[ -n "$brew_jdk" && -x "$brew_jdk/libexec/openjdk.jdk/Contents/Home/bin/javac" ]]; then
                detected_jdk="$brew_jdk/libexec/openjdk.jdk/Contents/Home"
            fi
        fi
        if [[ -n "$detected_jdk" ]]; then export JAVA_HOME="$detected_jdk"; fi
    fi
    if [[ -n "${JAVA_HOME:-}" ]]; then
        [[ -x "$JAVA_HOME/bin/java" && -x "$JAVA_HOME/bin/javac" ]] || fail "JAVA_HOME 不是有效的 JDK：$JAVA_HOME"
        export PATH="$JAVA_HOME/bin:$PATH"
    fi
    command -v javac >/dev/null || fail "找不到 javac，请安装 JDK 21+ 或设置 JAVA_HOME"
    local javac_version java_major
    javac_version="$(javac -version 2>&1)"
    java_major="$(printf '%s\n' "$javac_version" | awk '{split($2, v, "."); print v[1]}')"
    [[ "$java_major" =~ ^[0-9]+$ ]] && (( java_major >= 21 )) || fail "需要 JDK 21+，当前为 ${javac_version}；请设置 JAVA_HOME"
    printf '[package-macos]   使用 JDK：%s（%s）\n' "${JAVA_HOME:-PATH}" "$javac_version"
}

assemble_runtime() {
    if [[ -z "$prebuilt_jar" ]] || ! "$skip_jre"; then select_jdk; fi
    if ! "$skip_jre"; then
        command -v jlink >/dev/null || fail "找不到 jlink，请使用完整 JDK"
    elif [[ ! -x "$runtime_dir/jre/bin/java" ]]; then
        fail "$runtime_dir/jre/bin/java 不存在，不能 --skip-jre；去掉该开关重跑"
    fi

    if [[ -n "$prebuilt_jar" ]]; then
        [[ -f "$prebuilt_jar" && -s "$prebuilt_jar" ]] || fail "指定的 --backend-jar 不存在或为空：$prebuilt_jar"
    elif "$skip_frontend" && [[ ! -f "$root_dir/frontend/dist/index.html" ]]; then
        fail "frontend/dist 不存在，不能 --skip-frontend；去掉该开关重跑"
    fi

    local backend_jar
    if [[ -n "$prebuilt_jar" ]]; then
        printf '[package-macos]   [运行时 1/3] 复用预构建后端 JAR（跳过前端构建）\n'
        printf '[package-macos]   [运行时 2/3] 复用预构建后端 JAR：%s\n' "$prebuilt_jar"
        backend_jar="$prebuilt_jar"
    else
        command -v mvn >/dev/null || fail "找不到 mvn，请安装 Maven 并加入 PATH"
        if "$skip_frontend"; then
            printf '[package-macos]   [运行时 1/3] 跳过前端构建（复用 frontend/dist）\n'
        else
            printf '[package-macos]   [运行时 1/3] 构建前端...\n'
            ensure_dependencies "$root_dir/frontend"
            (
                cd -- "$root_dir/frontend"
                npm exec --offline -- tsc -b
                npm exec --offline -- vite build
            )
            [[ -s "$root_dir/frontend/dist/index.html" ]] || fail "前端构建未生成 dist/index.html"
        fi

        printf '[package-macos]   [运行时 2/3] 打包后端（-Pdesktop 会把前端产物拷进 JAR）...\n'
        (
            cd -- "$root_dir/backend"
            mvn -q -B -Pdesktop "-Drevision=$build_version" -DskipTests package
        )

        backend_jar="$root_dir/backend/target/desktop-backend.jar"
        [[ -s "$backend_jar" ]] || fail "打包后未找到 $backend_jar"
        if [[ -z "$expect_version" ]]; then expect_version="$build_version"; fi
    fi

    mkdir -p -- "$runtime_dir"
    staging_dir="$(mktemp -d "$desktop_dir/.runtime.XXXXXX")"
    cp -- "$backend_jar" "$staging_dir/$jar_name"

    if "$skip_jre"; then
        printf '[package-macos]   [运行时 3/3] 跳过 jlink（保留 runtime/jre）\n'
    else
        printf '[package-macos]   [运行时 3/3] 生成 jlink 运行时...\n'
        # 与 Windows 脚本保持相同模块集。先生成再替换，jlink 失败时保留旧运行时。
        local modules='java.base,java.compiler,java.desktop,java.instrument,java.logging,java.management,java.naming,java.net.http,java.prefs,java.rmi,java.scripting,java.security.jgss,java.security.sasl,java.sql,java.sql.rowset,java.transaction.xa,java.xml,java.xml.crypto,jdk.crypto.ec,jdk.jfr,jdk.unsupported,jdk.zipfs'
        jlink --add-modules "$modules" --strip-debug --no-header-files --no-man-pages \
            --compress=zip-6 --output "$staging_dir/jre"
        "$staging_dir/jre/bin/java" -version
        # 让 Tauri 下次构建时能覆盖 jlink 生成的只读许可证文件。
        chmod -R u+w "$staging_dir/jre"
        if [[ -d "$runtime_dir/jre" ]]; then mv -- "$runtime_dir/jre" "$staging_dir/previous-jre"; fi
        if ! mv -- "$staging_dir/jre" "$runtime_dir/jre"; then
            if [[ -d "$staging_dir/previous-jre" ]]; then mv -- "$staging_dir/previous-jre" "$runtime_dir/jre"; fi
            fail "替换 JRE 失败"
        fi
    fi
    if ! mv -f -- "$staging_dir/$jar_name" "$runtime_dir/$jar_name"; then
        if ! "$skip_jre"; then
            mv -- "$runtime_dir/jre" "$staging_dir/jre"
            if [[ -d "$staging_dir/previous-jre" ]]; then mv -- "$staging_dir/previous-jre" "$runtime_dir/jre"; fi
        fi
        fail "替换后端 JAR 失败"
    fi
    rm -rf -- "$staging_dir"
    staging_dir=""
    for old_jar in "$runtime_dir/"*-backend.jar; do
        if [[ -f "$old_jar" && "$old_jar" != "$runtime_dir/$jar_name" ]]; then
            printf '[package-macos]   清理旧名 JAR：%s\n' "$old_jar"
            rm -- "$old_jar"
        fi
    done
}

if "$assemble_only"; then
    printf '[package-macos] 组装桌面运行时（仅运行时模式）...\n'
    assemble_runtime
    printf '\n[package-macos] 运行时已就绪：%s\n  %s\n  JRE 已就绪\n接着可在 desktop/ 执行：npm run dev\n' "$runtime_dir" "$jar_name"
    exit 0
fi

[[ "$(uname -s)" == Darwin ]] || fail "完整打包仅支持在 macOS 上运行（仅组装开发运行时请加 --assemble-only）"
[[ -f "$entitlements" ]] || fail "缺少 macOS 权限文件：$entitlements"

if [[ -z "$arch" ]]; then
    case "$(uname -m)" in
        arm64|aarch64) arch="arm64" ;;
        x86_64|amd64) arch="x64" ;;
        *) fail "无法识别主机架构：$(uname -m)" ;;
    esac
fi

case "$arch" in
    arm64) rust_target="aarch64-apple-darwin"; expected_macho_arch="arm64" ;;
    x64)   rust_target="x86_64-apple-darwin";  expected_macho_arch="x86_64" ;;
    *) fail "不支持的 macOS 架构：$arch（仅支持 arm64 或 x64）" ;;
esac

if [[ -z "$about_version" ]]; then
    about_version="$release_label"
fi
if [[ -z "$about_commit" ]]; then
    about_commit="$(git -C "$root_dir" rev-parse --short=7 HEAD 2>/dev/null || true)"
fi
if [[ -z "$about_date" ]]; then
    about_date="$(date '+%Y 年 %-m 月 %-d 日')"
else
    about_date="$(format_cn_date "$about_date")"
fi
about_display_version="版本 ${about_version}${about_commit:+ · ${about_commit}}"

safe_product="$(printf '%s' "$product_name" | sed -E 's/[^A-Za-z0-9._-]+/-/g; s/^-+//; s/-+$//')"
[[ -n "$safe_product" ]] || safe_product="$slug"

if ! "$skip_runtime"; then
    printf '[package-macos] 1/6 组装桌面运行时（前端 + 后端 JAR + JRE）...\n'
    assemble_runtime
else
    printf '[package-macos] 1/6 跳过运行时组装，复用已有 desktop/runtime/\n'
fi

runtime_java="$runtime_dir/jre/bin/java"
runtime_jar="$runtime_dir/$jar_name"
if ! "$skip_tauri_build"; then
    [[ -x "$runtime_java" ]] || fail "缺少桌面 JRE（$runtime_java），请去掉 --skip-runtime 或先执行 bash scripts/release/package-macos.sh --assemble-only"
    [[ -f "$runtime_jar" && -s "$runtime_jar" ]] || fail "缺少桌面后端 JAR（$runtime_jar），请去掉 --skip-runtime 或先执行 bash scripts/release/package-macos.sh --assemble-only"

    jre_archs="$(lipo -archs "$runtime_java" 2>/dev/null || true)"
    printf '%s\n' "$jre_archs" | grep -qw "$expected_macho_arch" \
        || fail "内置 JRE 架构（${jre_archs:-unknown}）与目标架构 ${expected_macho_arch} 不匹配，请在对应架构机器重新组装 JRE"
fi

# 捕获签名与公证凭据，构建 .app 阶段暂不让 Tauri 提前签名或公证，待由内而外签完内置 JRE 再统一处理。
signing_identity="${APPLE_SIGNING_IDENTITY:-}"
cert_b64="${APPLE_CERTIFICATE:-}"
cert_pass="${APPLE_CERTIFICATE_PASSWORD:-}"
api_key="${APPLE_API_KEY:-}"
api_issuer="${APPLE_API_ISSUER:-}"
api_key_b64="${APPLE_API_KEY_BASE64:-}"
api_key_path="${APPLE_API_KEY_PATH:-}"
apple_id="${APPLE_ID:-}"
apple_pass="${APPLE_PASSWORD:-}"
apple_team="${APPLE_TEAM_ID:-}"

work_dir="$(mktemp -d "${TMPDIR:-/tmp}/rukksh-macos-release.XXXXXX")"

if ! "$skip_tauri_build"; then
    printf '[package-macos] 2/6 构建 %s.app（target=%s）...\n' "$product_name" "$rust_target"
    printf '[package-macos]   关于信息：%s | 发布于 %s\n' "$about_display_version" "$about_date"
    ensure_dependencies "$desktop_dir"
    node -e '
        const {displayName, slug, identifier} = require(process.argv[1])
        const mainBinaryName = /^[A-Za-z0-9][A-Za-z0-9_-]*$/.test(displayName) ? displayName : slug
        console.log(JSON.stringify({productName: displayName, identifier, mainBinaryName, version: process.argv[2]}))
    ' "$root_dir/branding.json" "$build_version" > "$work_dir/tauri.release.json"
    (
        cd -- "$desktop_dir"
        env \
            -u APPLE_SIGNING_IDENTITY \
            -u APPLE_CERTIFICATE \
            -u APPLE_CERTIFICATE_PASSWORD \
            -u APPLE_ID \
            -u APPLE_PASSWORD \
            -u APPLE_TEAM_ID \
            -u APPLE_API_KEY \
            -u APPLE_API_ISSUER \
            -u APPLE_API_KEY_PATH \
            RUKKSH_ABOUT_VERSION="$about_version" \
            RUKKSH_ABOUT_COMMIT="$about_commit" \
            RUKKSH_ABOUT_DATE="$about_date" \
            npm exec --offline -- tauri build --bundles app --target "$rust_target" --config "$work_dir/tauri.release.json"
    )
else
    printf '[package-macos] 2/6 跳过 tauri build，复用已有 .app\n'
fi

app_src="$desktop_dir/target/$rust_target/release/bundle/macos/$product_name.app"
[[ -d "$app_src" ]] || fail "未找到构建产物：$app_src"

app_work="$work_dir/$product_name.app"
ditto "$app_src" "$app_work"
chmod -R u+w "$app_work/Contents/Resources/runtime"

# 准备签名身份：配置了证书则走 Developer ID + Hardened Runtime，否则走 Ad-hoc 自签。
sign_mode="ad-hoc"
if [[ -n "$signing_identity" ]]; then
    if [[ -n "$cert_b64" ]]; then
        [[ -n "$cert_pass" ]] || fail "已提供 APPLE_CERTIFICATE，但缺少 APPLE_CERTIFICATE_PASSWORD"
        keychain_path="$work_dir/signing.keychain-db"
        keychain_pass="kc-$(date +%s)-$$"
        p12_path="$work_dir/cert.p12"
        printf '%s' "$cert_b64" | base64 --decode > "$p12_path"

        while IFS= read -r line; do
            clean="$(printf '%s' "$line" | sed -E 's/^[[:space:]]*"?//; s/"?[[:space:]]*$//')"
            [[ -n "$clean" ]] && original_keychains+=("$clean")
        done < <(security list-keychains -d user)

        security create-keychain -p "$keychain_pass" "$keychain_path"
        security set-keychain-settings -lut 21600 "$keychain_path"
        security unlock-keychain -p "$keychain_pass" "$keychain_path"
        security import "$p12_path" -P "$cert_pass" -A -t cert -f pkcs12 -k "$keychain_path"
        security set-key-partition-list -S apple-tool:,apple:,codesign: -s -k "$keychain_pass" "$keychain_path" >/dev/null
        security list-keychains -d user -s "$keychain_path" "${original_keychains[@]}"
        rm -f "$p12_path"
    fi
    sign_mode="developer-id"
fi

sign_macho() {
    local target_file="$1"
    local with_entitlements="${2:-false}"
    local args=(--force)
    if [[ "$sign_mode" == "developer-id" ]]; then
        args+=(--timestamp --options runtime --sign "$signing_identity")
        if [[ -n "$keychain_path" ]]; then
            args+=(--keychain "$keychain_path")
        fi
        if [[ "$with_entitlements" == "true" ]]; then
            args+=(--entitlements "$entitlements")
        fi
    else
        args+=(--sign -)
        if [[ "$with_entitlements" == "true" ]]; then
            args+=(--entitlements "$entitlements")
        fi
    fi
    codesign "${args[@]}" "$target_file"
}

printf '[package-macos] 3/6 由内而外签名内置 JRE 与应用（模式：%s）...\n' "$sign_mode"
# 先签动态库，再签可执行文件，最后签 .app 包体，确保 Apple 公证与 Apple Silicon 校验完全通过。
dylibs=()
executables=()
while IFS= read -r -d '' f; do
    info="$(file -b "$f" 2>/dev/null || true)"
    case "$info" in
        *Mach-O*shared\ library*|*Mach-O*bundle*)
            chmod u+rx "$f"
            dylibs+=("$f")
            ;;
        *Mach-O*executable*)
            chmod u+rx "$f"
            executables+=("$f")
            ;;
    esac
done < <(find "$app_work/Contents/Resources/runtime" -type f -print0)

printf '[package-macos]   待签名运行时动态库 %d 个，可执行文件 %d 个\n' "${#dylibs[@]}" "${#executables[@]}"
for f in "${dylibs[@]}"; do
    sign_macho "$f" false
done
for f in "${executables[@]}"; do
    sign_macho "$f" true
done
for bin in "$app_work/Contents/MacOS/"*; do
    [[ -f "$bin" ]] && sign_macho "$bin" true
done
sign_macho "$app_work" true

codesign --verify --deep --strict --verbose=2 "$app_work"

if ! "$skip_verify"; then
    printf '[package-macos] 4/6 冒烟验证签名后 .app 内置运行时...\n'
    verify_runtime "$app_work/Contents/Resources/runtime"
else
    printf '[package-macos] 4/6 已跳过运行时冒烟验证\n'
fi

printf '[package-macos] 5/6 打包无头可靠 .dmg...\n'
mkdir -p -- "$output_dir"
dmg_name="${safe_product}-${release_label}-macos-${arch}.dmg"
dmg_path="$(cd -- "$output_dir" && pwd)/$dmg_name"
dmg_stage="$work_dir/dmg-stage"
mkdir -p "$dmg_stage"
ditto "$app_work" "$dmg_stage/$product_name.app"
ln -s /Applications "$dmg_stage/Applications"

rm -f "$dmg_path"
dmg_created=false
# 内置后端 JAR 与 jlink 运行时本身已采用 ZIP 压缩，zlib-level=1 兼顾体积与速度（避免 level=9 耗费十余分钟）。
for attempt in 1 2 3; do
    if hdiutil create -volname "$product_name" -srcfolder "$dmg_stage" -ov -format UDZO -imagekey zlib-level=1 "$dmg_path"; then
        dmg_created=true
        break
    fi
    if [[ "$attempt" -lt 3 ]]; then
        printf '[package-macos] hdiutil create 瞬态失败（第 %d/3 次），5 秒后重试...\n' "$attempt" >&2
        sleep 5
    fi
done
[[ "$dmg_created" == true ]] || fail "hdiutil create 连续失败"

notarize_mode="skipped"
if [[ "$sign_mode" == "developer-id" ]]; then
    printf '[package-macos] 6/6 签名 .dmg 并检查 Apple 公证配置...\n'
    dmg_sign_args=(--force --timestamp --sign "$signing_identity")
    if [[ -n "$keychain_path" ]]; then
        dmg_sign_args+=(--keychain "$keychain_path")
    fi
    codesign "${dmg_sign_args[@]}" "$dmg_path"

    if [[ -n "$api_key" && -n "$api_issuer" && ( -n "$api_key_b64" || -n "$api_key_path" ) ]]; then
        key_file="$api_key_path"
        if [[ -z "$key_file" ]]; then
            key_file="$work_dir/AuthKey_${api_key}.p8"
            printf '%s' "$api_key_b64" | base64 --decode > "$key_file"
            chmod 600 "$key_file"
        fi
        xcrun notarytool submit "$dmg_path" --key "$key_file" --key-id "$api_key" --issuer "$api_issuer" --wait
        xcrun stapler staple "$dmg_path"
        xcrun stapler validate "$dmg_path"
        notarize_mode="notarized (API key)"
    elif [[ -n "$apple_id" && -n "$apple_pass" && -n "$apple_team" ]]; then
        xcrun notarytool submit "$dmg_path" --apple-id "$apple_id" --password "$apple_pass" --team-id "$apple_team" --wait
        xcrun stapler staple "$dmg_path"
        xcrun stapler validate "$dmg_path"
        notarize_mode="notarized (Apple ID)"
    else
        printf '[package-macos] 未配置 Apple 公证凭据，已跳过 notarytool（保留 Developer ID 签名）\n'
    fi
else
    printf '[package-macos] 6/6 Ad-hoc 模式：跳过 .dmg Developer ID 签名与 Apple 公证\n'
fi

(
    cd -- "$(dirname -- "$dmg_path")"
    shasum -a 256 "$(basename -- "$dmg_path")" > "${dmg_path}.sha256"
)

size_mb="$(node -e 'const fs = require("node:fs"); console.log((fs.statSync(process.argv[1]).size / 1048576).toFixed(1))' "$dmg_path")"
printf '\n[package-macos] 完成！\n'
printf '  产物：%s（%s MB）\n' "$dmg_path" "$size_mb"
printf '  校验：%s\n' "${dmg_path}.sha256"
printf '  签名：%s | 公证：%s\n' "$sign_mode" "$notarize_mode"
