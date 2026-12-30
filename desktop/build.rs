use std::path::{Path, PathBuf};
use std::process::Command;

fn non_empty_env(key: &str) -> Option<String> {
    std::env::var(key)
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
}

fn git_stdout(repo_root: &Path, args: &[&str]) -> Option<String> {
    let output = Command::new("git")
        .args(args)
        .current_dir(repo_root)
        .output()
        .ok()?;
    if !output.status.success() {
        return None;
    }
    let text = String::from_utf8(output.stdout).ok()?;
    let trimmed = text.trim();
    if trimmed.is_empty() {
        None
    } else {
        Some(trimmed.to_string())
    }
}

fn format_cn_date(raw: &str) -> String {
    let trimmed = raw.trim();
    let mut parts = trimmed.split('-');
    if let (Some(y), Some(m), Some(d), None) =
        (parts.next(), parts.next(), parts.next(), parts.next())
    {
        if y.len() == 4
            && y.bytes().all(|b| b.is_ascii_digit())
            && (1..=2).contains(&m.len())
            && m.bytes().all(|b| b.is_ascii_digit())
            && (1..=2).contains(&d.len())
            && d.bytes().all(|b| b.is_ascii_digit())
        {
            if let (Ok(year), Ok(month), Ok(day)) =
                (y.parse::<u32>(), m.parse::<u32>(), d.parse::<u32>())
            {
                if (1..=12).contains(&month) && (1..=31).contains(&day) {
                    return format!("{year} 年 {month} 月 {day} 日");
                }
            }
        }
    }
    trimmed.to_string()
}

fn detect_local_date() -> String {
    if let Ok(output) = Command::new("date").arg("+%Y-%-m-%-d").output() {
        if output.status.success() {
            if let Ok(text) = String::from_utf8(output.stdout) {
                let formatted = format_cn_date(&text);
                if !formatted.is_empty() {
                    return formatted;
                }
            }
        }
    }
    // 兜底（如无 POSIX date 的平台）：用 UTC 天数换算公历日期
    let Ok(duration) = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH) else {
        return String::new();
    };
    let z = (duration.as_secs() / 86_400) as i64 + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let mut y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    if m <= 2 {
        y += 1;
    }
    format!("{y} 年 {m} 月 {d} 日")
}

fn emit_git_rerun_hints(repo_root: &Path) {
    let head_path = repo_root.join(".git").join("HEAD");
    if !head_path.exists() {
        return;
    }
    println!("cargo:rerun-if-changed={}", head_path.display());
    if let Ok(head_text) = std::fs::read_to_string(&head_path) {
        if let Some(ref_rel) = head_text.trim().strip_prefix("ref:") {
            let ref_path = repo_root.join(".git").join(ref_rel.trim());
            if ref_path.exists() {
                println!("cargo:rerun-if-changed={}", ref_path.display());
            }
        }
    }
}

fn main() {
    // tauri-build 自己只声明了对 tauri.conf.json / capabilities / runtime 的依赖，没有声明图标。
    // 结果是「只换图标」不会触发 build script 重跑，也就不会重新链接——exe 里内嵌的还是旧图标；
    // 而 Windows 的窗口/任务栏图标恰恰是从 exe 的内嵌资源取的（见 tauri::image 的
    // default_window_icon_from_app_icon_resource），于是换了 icons/ 之后界面看不出来。
    // 这里替它补上：icons 目录一有改动就重跑 build script、重新编译资源并链接。
    println!("cargo:rerun-if-changed=icons");

    // 品牌名来自仓库根目录 branding.json：编译期读入并注入环境变量，供 main.rs / backend.rs 取用。
    // 这样改正式名称只需改根 branding.json，桌面端窗口标题 / 引导页 / jar 名随之统一。
    let manifest_dir = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").unwrap());
    let repo_root = manifest_dir.join("..");
    let brand_path = repo_root.join("branding.json");
    println!("cargo:rerun-if-changed={}", brand_path.display());

    let brand: serde_json::Value = std::fs::read_to_string(&brand_path)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default();
    let read = |key: &str, fallback: &str| {
        brand
            .get(key)
            .and_then(|v| v.as_str())
            .unwrap_or(fallback)
            .to_string()
    };
    println!("cargo:rustc-env=BRAND_NAME={}", read("displayName", "Rukksh"));
    println!("cargo:rustc-env=BRAND_SLUG={}", read("slug", "rukksh"));

    // 关于面板元数据：优先读取手动环境变量，缺省时自动从 git 与构建日期生成。
    for env_key in [
        "RUKKSH_ABOUT_VERSION",
        "RUKKSH_ABOUT_COMMIT",
        "RUKKSH_ABOUT_DATE",
    ] {
        println!("cargo:rerun-if-env-changed={env_key}");
    }
    emit_git_rerun_hints(&repo_root);

    let about_version = non_empty_env("RUKKSH_ABOUT_VERSION")
        .or_else(|| git_stdout(&repo_root, &["describe", "--tags", "--exact-match", "HEAD"]))
        .unwrap_or_else(|| format!("v{}", env!("CARGO_PKG_VERSION")));
    let about_commit = non_empty_env("RUKKSH_ABOUT_COMMIT")
        .or_else(|| git_stdout(&repo_root, &["rev-parse", "--short=7", "HEAD"]))
        .unwrap_or_default();
    let about_date = non_empty_env("RUKKSH_ABOUT_DATE")
        .map(|raw| format_cn_date(&raw))
        .unwrap_or_else(detect_local_date);

    println!("cargo:rustc-env=ABOUT_VERSION={about_version}");
    println!("cargo:rustc-env=ABOUT_COMMIT={about_commit}");
    println!("cargo:rustc-env=ABOUT_DATE={about_date}");

    tauri_build::try_build(
        tauri_build::Attributes::new().app_manifest(
            tauri_build::AppManifest::new().commands(&[
                "desktop_state",
                "desktop_client_sharing",
                "desktop_client_info",
                "desktop_open_storage_settings",
                "desktop_permissions_status",
                "desktop_open_permission_settings",
                "desktop_users",
                "desktop_switch_user",
                "desktop_save_local_user",
                "desktop_hostid_base",
                "desktop_relogin_hostid",
                "desktop_return_done",
                "desktop_dismiss_session_notice",
                "desktop_logout_hostid",
                "desktop_choose_local",
                "desktop_choose_remote",
                "desktop_show_instance",
                "desktop_login_hostid",
            ]),
        ),
    )
    .expect("error while running tauri build script");
}
