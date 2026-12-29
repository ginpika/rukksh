//! Only the active main instance may request the selected fields. No shell command or
//! command arguments come from the webview.
use crate::{backend, config, Shell, WINDOW_LABEL};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tauri::{AppHandle, Manager, Webview};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct Sharing {
    basic: bool,
    hardware: bool,
    proxy: bool,
    ip: bool,
}

impl Default for Sharing {
    fn default() -> Self {
        Self {
            basic: true,
            hardware: false,
            proxy: false,
            ip: false,
        }
    }
}

fn instance_key(app: &AppHandle, view: &Webview) -> Result<String, String> {
    let url = view.url().map_err(|e| e.to_string())?;
    let shell = app.state::<Shell>();
    let status = shell.status.lock().map_err(|_| "实例不可用")?.clone();
    if view.label() != WINDOW_LABEL || status.instance.is_none() {
        return Err("仅限当前实例".into());
    }
    match status.mode {
        config::Mode::Local
            if url.scheme() == "http"
                && url.host_str() == Some("127.0.0.1")
                && url.port().is_some()
                && backend::known_port(app) == url.port() =>
        {
            Ok("local".into())
        }
        config::Mode::Remote
            if url.scheme() == "https"
                && tauri::Url::parse(&status.remote_base_url)
                    .is_ok_and(|site| site.origin() == url.origin()) =>
        {
            Ok(url.origin().ascii_serialization())
        }
        _ => Err("仅限当前实例".into()),
    }
}

#[tauri::command]
pub fn desktop_client_sharing(
    app: AppHandle,
    webview: Webview,
    update: Option<Sharing>,
) -> Result<Sharing, String> {
    let key = instance_key(&app, &webview)?;
    if let Some(sharing) = update {
        config::update(&app, |cfg| {
            cfg.client_sharing.insert(key, sharing);
            Ok(())
        })?;
        return Ok(sharing);
    }
    Ok(config::load(&app)
        .client_sharing
        .get(&key)
        .copied()
        .unwrap_or_default())
}

#[tauri::command]
pub async fn desktop_client_info(app: AppHandle, webview: Webview) -> Result<Value, String> {
    let share = desktop_client_sharing(app, webview, None)?;
    tauri::async_runtime::spawn_blocking(move || collect(share))
        .await
        .map_err(|e| e.to_string())
}

#[cfg(target_os = "macos")]
const MAC_STORAGE_SETTINGS_URL: &str =
    "x-apple.systempreferences:com.apple.preference.security?Privacy_FilesAndFolders";

#[cfg(target_os = "macos")]
const MAC_SCREEN_CAPTURE_SETTINGS_URL: &str =
    "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture";

#[cfg(target_os = "macos")]
#[link(name = "CoreGraphics", kind = "framework")]
extern "C" {
    fn CGPreflightScreenCaptureAccess() -> bool;
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PermissionItem {
    pub id: &'static str,
    pub label: &'static str,
    /// "granted" | "denied" | "not_configured" | "unavailable"
    pub status: String,
    pub detail: String,
    pub can_open_settings: bool,
    pub settings_pane: Option<&'static str>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PermissionsSnapshot {
    pub items: Vec<PermissionItem>,
}

#[cfg(target_os = "macos")]
fn open_mac_settings_url(url: &str, fallback_hint: &str) -> Result<(), String> {
    let status = std::process::Command::new("/usr/bin/open")
        .arg(url)
        .status()
        .map_err(|e| format!("无法打开系统设置：{e}"))?;
    if !status.success() {
        return Err(format!("无法打开系统设置，请手动前往{fallback_hint}。"));
    }
    Ok(())
}

/// 仅打开固定的 macOS「隐私与安全性 → 文件与文件夹」页面，不接受网页端传入地址或参数。
#[tauri::command]
pub fn desktop_open_storage_settings(app: AppHandle, webview: Webview) -> Result<(), String> {
    desktop_open_permission_settings(app, webview, "files".into())
}

/// 仅允许打开固定白名单内的 macOS 隐私权限页面，禁止传入任意 URL 或命令行参数。
#[tauri::command]
pub fn desktop_open_permission_settings(
    app: AppHandle,
    webview: Webview,
    pane: String,
) -> Result<(), String> {
    let _ = instance_key(&app, &webview)?;
    #[cfg(target_os = "macos")]
    {
        return match pane.as_str() {
            "files" => open_mac_settings_url(
                MAC_STORAGE_SETTINGS_URL,
                "「系统设置 → 隐私与安全性 → 文件与文件夹」",
            ),
            "screen_capture" => open_mac_settings_url(
                MAC_SCREEN_CAPTURE_SETTINGS_URL,
                "「系统设置 → 隐私与安全性 → 屏幕录制」",
            ),
            _ => Err("不支持的权限设置页面。".into()),
        };
    }
    #[cfg(not(target_os = "macos"))]
    {
        let _ = pane;
        Err("当前系统暂不支持直接打开该权限设置。".into())
    }
}

/// 采集桌面端实际依赖的权限与运行环境就绪状态（不弹授权对话框、不伪造未使用的权限项）。
#[tauri::command]
pub async fn desktop_permissions_status(
    app: AppHandle,
    webview: Webview,
) -> Result<PermissionsSnapshot, String> {
    let _ = instance_key(&app, &webview)?;
    let config_dir = app.path().app_config_dir().ok();
    tauri::async_runtime::spawn_blocking(move || collect_permissions(config_dir))
        .await
        .map_err(|e| e.to_string())
}

fn collect_permissions(config_dir: Option<std::path::PathBuf>) -> PermissionsSnapshot {
    let docs = crate::local_workspace::check_existing_status();
    let docs_item = PermissionItem {
        id: "documents",
        label: "文稿目录读写",
        status: docs.status,
        detail: docs.detail,
        can_open_settings: cfg!(target_os = "macos"),
        settings_pane: cfg!(target_os = "macos").then_some("files"),
    };

    #[cfg(target_os = "macos")]
    let screen_item = {
        let granted = unsafe { CGPreflightScreenCaptureAccess() };
        PermissionItem {
            id: "screen_capture",
            label: "屏幕录制",
            status: if granted { "granted" } else { "denied" }.into(),
            detail: if granted {
                "已允许捕获其他应用窗口画面".into()
            } else {
                "未授权时无法使用窗口截图观察；启用后需重启 Rukksh".into()
            },
            can_open_settings: true,
            settings_pane: Some("screen_capture"),
        }
    };
    #[cfg(not(target_os = "macos"))]
    let screen_item = PermissionItem {
        id: "screen_capture",
        label: "窗口捕获",
        status: "granted".into(),
        detail: "当前系统无需单独授予屏幕录制权限".into(),
        can_open_settings: false,
        settings_pane: None,
    };

    let storage_access = config_dir
        .as_deref()
        .map(crate::local_workspace::ensure_and_check_at)
        .unwrap_or(crate::local_workspace::WorkspaceAccess {
            path: String::new(),
            status: "unavailable".into(),
            detail: "无法定位应用配置目录".into(),
        });
    let storage_item = PermissionItem {
        id: "app_storage",
        label: "应用数据目录",
        status: storage_access.status,
        detail: storage_access.detail,
        can_open_settings: cfg!(target_os = "macos"),
        settings_pane: cfg!(target_os = "macos").then_some("files"),
    };

    let (browser_status, browser_detail) = detect_browser_runtime();
    let browser_item = PermissionItem {
        id: "browser",
        label: "内置浏览器内核",
        status: browser_status.into(),
        detail: browser_detail,
        can_open_settings: false,
        settings_pane: None,
    };

    PermissionsSnapshot {
        items: vec![docs_item, screen_item, storage_item, browser_item],
    }
}

fn detect_browser_runtime() -> (&'static str, String) {
    if let Ok(custom) = std::env::var("RUKKSH_WEB_EXECUTABLE_PATH") {
        let path = std::path::Path::new(custom.trim());
        if !custom.trim().is_empty() && path.is_file() {
            return ("granted", format!("已配置浏览器（{}）", path.display()));
        }
    }
    let candidates: &[(&str, &str)] = if cfg!(target_os = "macos") {
        &[
            ("Google Chrome", "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"),
            ("Microsoft Edge", "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge"),
            ("Chromium", "/Applications/Chromium.app/Contents/MacOS/Chromium"),
        ]
    } else if cfg!(windows) {
        &[
            ("Google Chrome", r"C:\Program Files\Google\Chrome\Application\chrome.exe"),
            ("Microsoft Edge", r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe"),
        ]
    } else {
        &[
            ("Google Chrome", "/usr/bin/google-chrome"),
            ("Chromium", "/usr/bin/chromium"),
            ("Chromium", "/usr/bin/chromium-browser"),
        ]
    };
    for (name, path) in candidates {
        if std::path::Path::new(path).is_file() {
            return ("granted", format!("已检测到 {name}"));
        }
    }
    ("unavailable", "未检测到 Chrome / Edge / Chromium".into())
}

fn collect(share: Sharing) -> Value {
    let mut out = json!({ "share": share });
    if share.basic {
        out["os"] = json!(match std::env::consts::OS {
            "macos" => "macOS",
            "windows" => "Windows",
            "linux" => "Linux",
            _ => "unknown",
        });
        #[cfg(target_os = "macos")]
        {
            static VERSION: std::sync::OnceLock<Option<String>> = std::sync::OnceLock::new();
            if let Some(version) =
                VERSION.get_or_init(|| read("/usr/bin/sw_vers", &["-productVersion"]))
            {
                out["osVersion"] = json!(version.trim());
            }
        }
    }
    if share.hardware {
        out["architecture"] = json!(std::env::consts::ARCH);
        #[cfg(target_os = "macos")]
        {
            static HARDWARE: std::sync::OnceLock<Value> = std::sync::OnceLock::new();
            let hardware = HARDWARE.get_or_init(|| {
                read(
                    "/usr/sbin/system_profiler",
                    &["SPHardwareDataType", "-json", "-timeout", "2"],
                )
                .as_deref()
                .map(mac_hardware)
                .unwrap_or_default()
            });
            if let Some(fields) = hardware.as_object() {
                out.as_object_mut().unwrap().extend(fields.clone());
            }
        }
    }
    if share.proxy {
        // Never export environment values, endpoints, credentials, bypass lists or PAC URLs.
        if [
            "http_proxy",
            "https_proxy",
            "all_proxy",
            "HTTP_PROXY",
            "HTTPS_PROXY",
            "ALL_PROXY",
        ]
        .iter()
        .any(|key| std::env::var_os(key).is_some_and(|v| !v.is_empty()))
        {
            out["proxySignal"] = json!("environment");
        }
        #[cfg(target_os = "macos")]
        if read("/usr/sbin/scutil", &["--proxy"]).is_some_and(|text| mac_proxy_enabled(&text)) {
            out["proxySignal"] = json!("system");
        }
    }
    out
}

#[cfg(target_os = "macos")]
fn read(path: &str, args: &[&str]) -> Option<String> {
    let result = std::process::Command::new(path).args(args).output().ok()?;
    result
        .status
        .success()
        .then(|| String::from_utf8_lossy(&result.stdout).into_owned())
}

#[cfg(any(target_os = "macos", test))]
fn mac_hardware(raw: &str) -> Value {
    let parsed: Value = serde_json::from_str(raw).unwrap_or_default();
    let hw = &parsed["SPHardwareDataType"][0];
    json!({"model": hw["machine_model"], "family": hw["machine_name"], "chip": hw["chip_type"]})
}

#[cfg(any(target_os = "macos", test))]
fn mac_proxy_enabled(text: &str) -> bool {
    text.lines().any(|line| {
        line.split_once(':').is_some_and(|(name, flag)| {
            flag.trim() == "1"
                && matches!(
                    name.trim(),
                    "HTTPEnable"
                        | "HTTPSEnable"
                        | "SOCKSEnable"
                        | "ProxyAutoConfigEnable"
                        | "ProxyAutoDiscoveryEnable"
                )
        })
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn defaults_and_denial_exclude_optional_data() {
        let share = Sharing::default();
        assert!(share.basic && !share.ip && !share.hardware && !share.proxy);
        let none = Sharing {
            basic: false,
            ..share
        };
        assert_eq!(collect(none), json!({"share": none}));
    }

    #[test]
    fn mac_fields_are_allowlisted() {
        let result = mac_hardware(
            r#"{"SPHardwareDataType":[{"machine_name":"MacBook Pro","machine_model":"Mac17,2","chip_type":"Apple M5","serial_number":"secret","platform_UUID":"private"}]}"#,
        );
        assert_eq!(
            result,
            json!({"family":"MacBook Pro","model":"Mac17,2","chip":"Apple M5"})
        );
        assert!(mac_proxy_enabled("  ProxyAutoConfigEnable : 1"));
        assert!(!mac_proxy_enabled(
            "  HTTPEnable : 0\n  HTTPProxy : hidden\n  Other : 1"
        ));
    }
}
