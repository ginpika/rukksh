use reqwest::blocking::{Client, Response};
use reqwest::header::{ACCEPT, CACHE_CONTROL, COOKIE};
use reqwest::{redirect, StatusCode};
use serde::{Deserialize, Serialize};
use std::net::IpAddr;
use std::time::Duration;
use tauri::webview::{
    cookie::{time::OffsetDateTime, SameSite},
    Cookie,
};
use tauri::{Url, Webview};

#[derive(Clone)]
pub(super) struct Site(Url);

impl Site {
    pub(super) fn parse(raw: &str) -> Result<Self, String> {
        let mut url = Url::parse(raw.trim()).map_err(|err| format!("地址无效：{err}"))?;
        if !matches!(url.scheme(), "http" | "https")
            || url.host_str().is_none()
            || !url.username().is_empty()
            || url.password().is_some()
            || url.query().is_some()
            || url.fragment().is_some()
        {
            return Err("请输入无凭据、查询参数和片段的 HTTP 或 HTTPS 站点地址".into());
        }
        if !url.path().ends_with('/') {
            url.set_path(&format!("{}/", url.path()));
        }
        Ok(Self(url))
    }

    pub(super) fn base(&self) -> &str {
        self.0.as_str().trim_end_matches('/')
    }

    pub(super) fn url(&self, path: &str) -> Url {
        self.0.join(path).expect("固定的相对 API 路径")
    }

    pub(super) fn check_transport(&self) -> Result<(), String> {
        if self.0.scheme() != "https" && !is_loopback_url(&self.0) {
            return Err("浏览器登录需要 HTTPS 实例地址（本机回环地址除外）".into());
        }
        Ok(())
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct User {
    id: String,
    username: String,
    nickname: Option<String>,
    avatar_url: Option<String>,
}

#[derive(Serialize)]
pub(crate) struct Profile {
    name: String,
    avatar: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Metadata {
    enabled: bool,
    desktop_login: Option<u32>,
    desktop_cookie: Option<String>,
}

pub(super) struct SessionClient {
    pub(super) http: Client,
    webview: Webview,
}

pub(super) fn valid_secret(value: &str) -> bool {
    value.len() == 43
        && value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

fn check_name(name: &str) -> Result<(), String> {
    if name
        .strip_prefix("rukksh_desktop_")
        .is_some_and(valid_secret)
    {
        Ok(())
    } else {
        Err("实例会话名称无效".into())
    }
}

const UPGRADE: &str = "此实例尚不支持浏览器登录，请先升级远程实例。";

fn classify(status: StatusCode, body: &[u8], local: bool) -> Result<Option<String>, String> {
    match status {
        StatusCode::OK => match serde_json::from_slice::<Metadata>(body) {
            Ok(metadata) if !metadata.enabled => Ok(None),
            Ok(metadata) if metadata.desktop_login == Some(1) => {
                let name = metadata.desktop_cookie.ok_or(UPGRADE)?;
                check_name(&name)?;
                Ok(Some(name))
            }
            Ok(_) => Err(UPGRADE.into()),
            Err(_) if local => Ok(None), // Vite 开发站点可能返回 SPA
            Err(_) => Err("远程实例 SSO 配置响应格式无效".into()),
        },
        StatusCode::UNAUTHORIZED => Err(UPGRADE.into()),
        _ if local && status.is_server_error() => Ok(None),
        _ => Err(format!("无法获取远程实例 SSO 配置（HTTP {status}）")),
    }
}

impl SessionClient {
    pub(super) fn new(webview: Webview, site: &Site) -> Result<Self, String> {
        Ok(Self {
            http: build_http_client(is_loopback_url(&site.0))?,
            webview,
        })
    }

    pub(super) fn remote_auth(&self, site: &Site) -> Result<Option<String>, String> {
        let response = get_with(&self.http, site.url("api/auth/sso"), None)?;
        let local = is_loopback_url(&site.0);
        if matches!(
            response.status(),
            StatusCode::NOT_FOUND | StatusCode::METHOD_NOT_ALLOWED
        ) {
            let me = get_with(&self.http, site.url("api/auth/me"), None)?;
            if me.status().is_success() && (local || me.json::<User>().is_ok()) {
                return Ok(None);
            }
            return Err(UPGRADE.into());
        }
        classify(response.status(), &read_body_bytes(response)?, local)
    }

    pub(super) fn save(&self, site: &Site, name: &str, value: String) -> Result<(), String> {
        site.check_transport()?;
        check_name(name)?;
        if !valid_secret(&value) {
            return Err("远程实例会话响应无效".into());
        }
        let cookie = Cookie::build((name.to_owned(), value))
            .domain(site.0.host_str().unwrap().to_owned())
            .path(site.0.path().to_owned())
            .secure(site.0.scheme() == "https")
            .http_only(true)
            .same_site(SameSite::Lax)
            .expires(OffsetDateTime::now_utc() + tauri::webview::cookie::time::Duration::days(7))
            .build();
        self.update_cookie(cookie, false)
    }

    fn update_cookie(&self, cookie: Cookie<'static>, delete: bool) -> Result<(), String> {
        #[cfg(target_os = "macos")]
        {
            super::wk_cookie::update_cookie(&self.webview, &cookie, delete)
        }
        #[cfg(not(target_os = "macos"))]
        {
            let result = if delete {
                self.webview.delete_cookie(cookie)
            } else {
                self.webview.set_cookie(cookie)
            };
            result.map_err(|err| format!("更新桌面会话 Cookie 失败：{err}"))
        }
    }

    fn cookie(&self, site: &Site, name: &str) -> Result<Option<Cookie<'static>>, String> {
        check_name(name)?;
        site.check_transport()?;
        #[cfg(target_os = "macos")]
        let cookies = super::wk_cookie::read_cookies(&self.webview)?;
        #[cfg(not(target_os = "macos"))]
        let cookies = self
            .webview
            .cookies_for_url(site.url("api/auth/me"))
            .map_err(|e| format!("无法读取实例会话：{e}"))?;
        Ok(cookies.into_iter().find(|c| matches_session(c, site, name)))
    }

    pub(super) fn profile(&self, site: &Site, name: &str) -> Result<Option<Profile>, String> {
        let Some(cookie) = self.cookie(site, name)? else {
            return Ok(None);
        };
        let response = get_with(&self.http, site.url("api/auth/me"), Some(&cookie))?;
        match response.status() {
            // 面板中的旧请求可能晚于重新登录返回。读取资料时不能据此删除同名的新凭据。
            // 权限被收回时也允许在浏览器里改用另一个有权限的账号。
            StatusCode::UNAUTHORIZED | StatusCode::FORBIDDEN => Ok(None),
            StatusCode::OK => {
                let user = read_json::<User>(response, "远程实例用户")?;
                if user.id.trim().is_empty()
                    || user.username.trim().is_empty()
                    || user.id == "local-dev"
                {
                    return Err("会话响应缺少远程用户身份".into());
                }
                Ok(Some(Profile {
                    name: user
                        .nickname
                        .filter(|s| !s.trim().is_empty())
                        .unwrap_or(user.username),
                    avatar: avatar_url(site, user.avatar_url.as_deref()),
                }))
            }
            code => Err(format!("远程实例无法校验会话（HTTP {code}）")),
        }
    }

    pub(super) fn logout(&self, site: &Site, name: &str) -> Result<(), String> {
        if let Some(cookie) = self.cookie(site, name)? {
            self.update_cookie(cookie.clone(), true)?;
            let result = self
                .http
                .post(site.url("api/auth/logout"))
                .header(COOKIE, cookie_pair(&cookie))
                .send();
            if !result.is_ok_and(|r| r.status().is_success()) {
                return Err("本机已退出，但无法确认远程会话已撤销".into());
            }
        }
        Ok(())
    }
}

fn avatar_url(site: &Site, raw: Option<&str>) -> String {
    let Some(raw) = raw.map(str::trim).filter(|s| !s.is_empty()) else {
        return String::new();
    };
    if ["png", "jpeg", "webp", "gif", "avif"]
        .iter()
        .any(|fmt| raw.starts_with(&format!("data:image/{fmt};base64,")))
    {
        return raw.to_owned();
    }
    site.0
        .join(raw)
        .ok()
        .filter(|url| {
            url.username().is_empty()
                && url.password().is_none()
                && (url.scheme() == "https"
                    || (url.scheme() == "http"
                        && is_loopback_url(url)
                        && url.origin() == site.0.origin()))
        })
        .map(|url| url.to_string())
        .unwrap_or_default()
}

fn build_http_client(no_proxy: bool) -> Result<Client, String> {
    let mut builder = Client::builder()
        .redirect(redirect::Policy::none())
        .connect_timeout(Duration::from_secs(5))
        .timeout(Duration::from_secs(12));
    if no_proxy {
        builder = builder.no_proxy();
    }
    builder
        .build()
        .map_err(|err| format!("无法初始化会话客户端：{err}"))
}

fn read_body_bytes(response: Response) -> Result<Vec<u8>, String> {
    response
        .bytes()
        .map(|bytes| bytes.to_vec())
        .map_err(|err| format!("读取响应失败：{err}"))
}

fn get_with(http: &Client, url: Url, cookie: Option<&Cookie<'_>>) -> Result<Response, String> {
    let mut request = http
        .get(url)
        .header(ACCEPT, "application/json")
        .header(CACHE_CONTROL, "no-cache");
    if let Some(cookie) = cookie {
        request = request.header(COOKIE, cookie_pair(cookie));
    }
    request.send().map_err(|err| {
        if err.is_timeout() {
            "会话校验请求超时，请重试".to_string()
        } else {
            format!("会话校验请求失败：{err}")
        }
    })
}

fn matches_session(c: &Cookie<'_>, site: &Site, name: &str) -> bool {
    c.name() == name
        && valid_secret(c.value())
        && is_exact_host_cookie(c, &site.0)
        && c.path() == Some(site.0.path())
        && c.secure().unwrap_or(false) == (site.0.scheme() == "https")
        && c.expires_datetime()
            .is_none_or(|t| t > OffsetDateTime::now_utc())
        && c.max_age().is_none_or(|age| age.is_positive())
}

fn read_json<T: serde::de::DeserializeOwned>(
    response: Response,
    context: &str,
) -> Result<T, String> {
    response
        .json()
        .map_err(|_| format!("{context}响应格式无效"))
}

fn cookie_pair(cookie: &Cookie<'_>) -> String {
    format!("{}={}", cookie.name(), cookie.value())
}

fn normalize_host(raw: &str) -> String {
    raw.trim_start_matches('[')
        .trim_end_matches(']')
        .trim_end_matches('.')
        .to_ascii_lowercase()
}

fn normalize_domain(raw: &str) -> String {
    normalize_host(raw.trim_start_matches('.'))
}

fn is_exact_host_cookie(cookie: &Cookie<'_>, url: &Url) -> bool {
    let (Some(raw_domain), Some(raw_host)) = (cookie.domain(), url.host_str()) else {
        return false;
    };
    let domain = normalize_domain(raw_domain);
    let host = normalize_host(raw_host);
    !domain.is_empty() && domain == host
}

fn is_loopback_host(host: &str) -> bool {
    host == "localhost"
        || host.ends_with(".localhost")
        || host.parse::<IpAddr>().is_ok_and(|ip| ip.is_loopback())
}

fn is_loopback_url(url: &Url) -> bool {
    url.host_str()
        .is_some_and(|raw| is_loopback_host(&normalize_host(raw)))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn avatar_sources_follow_instance_and_never_resolve_to_launcher_assets() {
        let site = Site::parse("https://app.example.com/team").unwrap();
        assert_eq!(
            avatar_url(&site, Some("user.png")),
            "https://app.example.com/team/user.png"
        );
        assert_eq!(
            avatar_url(&site, Some("https://id.example.com/me")),
            "https://id.example.com/me"
        );
        for raw in [
            "",
            "tauri://localhost/index.html",
            "file:///tmp/icon",
            "data:text/html,hello",
            "https://name:pw@example.com",
        ] {
            assert!(avatar_url(&site, Some(raw)).is_empty());
        }
    }

    #[test]
    fn only_current_instance_cookies_are_read() {
        let site = Site::parse("https://app.example.com/test").unwrap();
        let mut c = Cookie::build(("desktop", "a".repeat(43)))
            .domain("app.example.com")
            .path("/test/")
            .secure(true)
            .build();
        assert!(matches_session(&c, &site, "desktop"));
        assert!(!matches_session(&c, &site, "wrong"));
        for other in [
            "https://app.example.com",
            "https://other.app.example.com/test",
            "http://app.example.com/test",
        ] {
            assert!(!matches_session(
                &c,
                &Site::parse(other).unwrap(),
                "desktop"
            ));
        }
        c.set_expires(OffsetDateTime::now_utc() - tauri::webview::cookie::time::Duration::days(1));
        assert!(!matches_session(&c, &site, "desktop"));
    }

    #[test]
    fn protocol_probe_does_not_downgrade_hostid() {
        let name = format!("rukksh_desktop_{}", "a".repeat(43));
        let meta = serde_json::json!({"enabled":true,"desktopLogin":1,"desktopCookie":name});
        assert_eq!(
            classify(StatusCode::OK, meta.to_string().as_bytes(), false).unwrap(),
            Some(name)
        );
        assert!(classify(StatusCode::OK, br#"{"enabled":true}"#, true).is_err());
        assert!(classify(StatusCode::UNAUTHORIZED, b"", true).is_err());
        assert!(classify(StatusCode::OK, br#"{"enabled":false}"#, false)
            .unwrap()
            .is_none());
        assert!(classify(StatusCode::OK, b"<html>", true).unwrap().is_none());
        assert!(classify(StatusCode::OK, b"<html>", false).is_err());
        assert!(check_name("sso_token").is_err());
    }

    #[test]
    fn login_uses_secure_instance_urls_and_preserves_base_path() {
        for raw in [
            "https://u:p@example.com",
            "file:///tmp",
            "https://example.com/?token=x",
        ] {
            assert!(Site::parse(raw).is_err());
        }
        assert!(Site::parse("http://example.com")
            .unwrap()
            .check_transport()
            .is_err());
        assert!(Site::parse("http://127.0.0.1:9876")
            .unwrap()
            .check_transport()
            .is_ok());
        assert_eq!(
            Site::parse("https://example.com/a")
                .unwrap()
                .url("api/auth/desktop/login")
                .path(),
            "/a/api/auth/desktop/login"
        );
    }
}
