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
