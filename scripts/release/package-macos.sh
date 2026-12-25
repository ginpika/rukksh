#!/usr/bin/env bash
# macOS 发布打包脚本：构建 Rukksh.app → 由内而外签名内置 JRE 与应用（支持正式 Developer ID 与 Ad-hoc 渐进模式）
# → 运行时实测冒烟 → 打包标准拖拽安装 .dmg → 可选公证与装订 → 生成 SHA256 校验。
#
# 用法：
#   bash scripts/release/package-macos.sh [--arch arm64|x64] [--release-label v0.2.0] [--output-dir dist/release]
#
# 可选环境变量（全部缺省时自动走 Ad-hoc 自签模式，零 Secrets 即可跑通）：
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
entitlements="$desktop_dir/Entitlements.plist"

arch=""
release_label=""
expect_version=""
output_dir="$root_dir/dist/release"
skip_tauri_build=false
skip_verify=false

usage() {
    cat <<'EOF'
用法：bash scripts/release/package-macos.sh [选项]
  --arch <arm64|x64>        目标架构（默认跟随当前主机架构）
  --release-label <label>   产物文件名中的版本标签（如 v0.2.0，默认读取 desktop/tauri.conf.json）
  --expect-version <ver>    校验 /api/health 返回的版本号（可选）
  --output-dir <dir>        产物输出目录（默认 dist/release）
  --skip-tauri-build        复用已有 target/<triple>/release/bundle/macos/*.app
  --skip-verify             跳过运行时启动冒烟校验
  -h, --help                显示帮助
EOF
}

fail() { printf '[package-macos] 错误：%s\n' "$*" >&2; exit 1; }

while (($# > 0)); do
    case "$1" in
        --arch) shift; arch="${1:-}";;
        --arch=*) arch="${1#--arch=}";;
        --release-label) shift; release_label="${1:-}";;
        --release-label=*) release_label="${1#--release-label=}";;
        --expect-version) shift; expect_version="${1:-}";;
        --expect-version=*) expect_version="${1#--expect-version=}";;
        --output-dir) shift; output_dir="${1:-}";;
        --output-dir=*) output_dir="${1#--output-dir=}";;
        --skip-tauri-build) skip_tauri_build=true;;
        --skip-verify) skip_verify=true;;
        -h|--help) usage; exit 0;;
        *) usage >&2; fail "未知参数：$1";;
    esac
    shift
done

[[ "$(uname -s)" == Darwin ]] || fail "本脚本仅支持在 macOS 上运行"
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

product_name="$(node -e 'const b = require(process.argv[1]); process.stdout.write(b.displayName)' "$root_dir/branding.json")"
slug="$(node -e 'const b = require(process.argv[1]); process.stdout.write(b.slug)' "$root_dir/branding.json")"
conf_version="$(node -e 'const c = require(process.argv[1]); process.stdout.write(c.version)' "$desktop_dir/tauri.conf.json")"
if [[ -z "$release_label" ]]; then
    release_label="v$conf_version"
fi

safe_product="$(printf '%s' "$product_name" | sed -E 's/[^A-Za-z0-9._-]+/-/g; s/^-+//; s/-+$//')"
[[ -n "$safe_product" ]] || safe_product="$slug"

runtime_java="$desktop_dir/runtime/jre/bin/java"
runtime_jar="$desktop_dir/runtime/$slug-backend.jar"
[[ -x "$runtime_java" ]] || fail "缺少桌面 JRE（$runtime_java），请先执行 bash desktop/assemble-runtime.sh"
[[ -f "$runtime_jar" && -s "$runtime_jar" ]] || fail "缺少桌面后端 JAR（$runtime_jar），请先执行 bash desktop/assemble-runtime.sh"

jre_archs="$(lipo -archs "$runtime_java" 2>/dev/null || true)"
printf '%s\n' "$jre_archs" | grep -qw "$expected_macho_arch" \
    || fail "内置 JRE 架构（${jre_archs:-unknown}）与目标架构 ${expected_macho_arch} 不匹配，请在对应架构机器重新组装 JRE"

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
keychain_path=""
original_keychains=()
cleanup() {
    if [[ -n "$keychain_path" && -f "$keychain_path" ]]; then
        security delete-keychain "$keychain_path" >/dev/null 2>&1 || true
        if ((${#original_keychains[@]} > 0)); then
            security list-keychains -d user -s "${original_keychains[@]}" >/dev/null 2>&1 || true
        fi
    fi
    rm -rf -- "$work_dir"
}
trap cleanup EXIT

if ! "$skip_tauri_build"; then
    printf '[package-macos] 1/5 同步品牌并构建 %s.app（target=%s）...\n' "$product_name" "$rust_target"
    node "$root_dir/scripts/brand-sync.mjs"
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
            npm run tauri -- build --bundles app --target "$rust_target"
    )
else
    printf '[package-macos] 1/5 跳过 tauri build，复用已有 .app\n'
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

printf '[package-macos] 2/5 由内而外签名内置 JRE 与应用（模式：%s）...\n' "$sign_mode"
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
    printf '[package-macos] 3/5 冒烟验证签名后 .app 内置运行时...\n'
    verify_args=("$app_work/Contents/Resources/runtime")
    if [[ -n "$expect_version" ]]; then
        verify_args+=(--expect-version "$expect_version")
    fi
    bash "$script_dir/verify-desktop-runtime.sh" "${verify_args[@]}"
else
    printf '[package-macos] 3/5 已跳过运行时冒烟验证\n'
fi

printf '[package-macos] 4/5 打包无头可靠 .dmg...\n'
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
    printf '[package-macos] 5/5 签名 .dmg 并检查 Apple 公证配置...\n'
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
    printf '[package-macos] 5/5 Ad-hoc 模式：跳过 .dmg Developer ID 签名与 Apple 公证\n'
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
