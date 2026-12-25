#!/usr/bin/env bash
# 校验已组装的桌面端运行时目录（JRE + 内含前端的后端 JAR）能否真实启动并提供健康检查与 Web 资源。
# 用法：bash scripts/release/verify-desktop-runtime.sh <runtime-dir> [--expect-version <ver>]
set -euo pipefail

usage() {
    cat <<'EOF'
用法：bash scripts/release/verify-desktop-runtime.sh <runtime-dir> [--expect-version <ver>]
EOF
}

fail() { printf '[verify-runtime] 错误：%s\n' "$*" >&2; exit 1; }

runtime_dir=""
expect_version=""
while (($# > 0)); do
    case "$1" in
        --expect-version)
            shift
            (($# > 0)) || fail "--expect-version 缺少参数"
            expect_version="$1"
            ;;
        --expect-version=*)
            expect_version="${1#--expect-version=}"
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        -*)
            fail "未知参数：$1"
            ;;
        *)
            [[ -z "$runtime_dir" ]] || fail "多余参数：$1"
            runtime_dir="$1"
            ;;
    esac
    shift
done

[[ -n "$runtime_dir" ]] || { usage >&2; fail "请指定运行时目录"; }
[[ -d "$runtime_dir" ]] || fail "运行时目录不存在：$runtime_dir"

script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
root_dir="$(cd -- "$script_dir/../.." && pwd)"
slug="$(node -e 'const b = require(process.argv[1]); process.stdout.write(b.slug)' "$root_dir/branding.json")"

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
cleanup() {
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
trap cleanup EXIT

mkdir -p "$work_dir/article" "$work_dir/logs"
log_file="$work_dir/stdout.log"
token="verify-$(date +%s)-$$"

printf '[verify-runtime] 启动内置后端冒烟验证...\n'
(
    cd -- "$work_dir"
    RUKKSH_DESKTOP=1 \
    RUKKSH_DESKTOP_RUNTIME="$runtime_dir" \
    RUKKSH_LOCAL_TOKEN="$token" \
    RUKKSH_DB_PATH="$work_dir/rukksh.db" \
    RUKKSH_ARTICLE_DIR="$work_dir/article" \
    RUKKSH_LOG_FILE="$work_dir/logs/rukksh.log" \
    SERVER_SHUTDOWN=immediate \
    "$java_bin" -jar "$jar_path" --server.address=127.0.0.1 --server.port=0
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

health_json="$(curl --fail --silent --show-error --max-time 10 \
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

html="$(curl --fail --silent --show-error --max-time 10 "$base_url/")"
grep -Fq '<div id="root"></div>' <<< "$html" || fail "首页 HTML 缺少 #root 挂载点"
asset="$(sed -nE 's|.*<script type="module"[^>]*src="(/assets/[^" ]+\.js)".*|\1|p' <<< "$html" | head -n 1)"
[[ -n "$asset" ]] || fail "首页 HTML 未找到前端主脚本资源"
content_type="$(curl --fail --silent --show-error --max-time 10 --output /dev/null --write-out '%{content_type}' "$base_url$asset")"
printf '%s\n' "$content_type" | grep -Eq '^(application|text)/(javascript|ecmascript)' \
    || fail "前端主脚本 MIME 异常：$content_type"

manifest_json="$(curl --fail --silent --show-error --max-time 10 "$base_url/api/site/manifest.webmanifest")"
node -e '
const m = JSON.parse(process.argv[1]);
if (m.display !== "standalone" || !Array.isArray(m.icons) || m.icons.length < 4) {
  console.error("PWA 清单异常:", m);
  process.exit(1);
}
' "$manifest_json"

printf '[verify-runtime] 运行时冒烟验证全部通过（%s）\n' "$runtime_dir"
