//! 只在等待授权期间监听回环地址。浏览器永远拿不到换票用的 verifier。
use super::session::{valid_secret, SessionClient, Site};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use sha2::{Digest, Sha256};
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};
use tauri::AppHandle;
use tauri_plugin_shell::ShellExt;

fn random() -> Result<String, String> {
    let mut bytes = [0u8; 32];
    getrandom::fill(&mut bytes).map_err(|_| "无法生成登录凭据")?;
    Ok(URL_SAFE_NO_PAD.encode(bytes))
}

fn parse_callback(buf: &[u8], host: &str, state: &str) -> Option<String> {
    let mut headers = [httparse::EMPTY_HEADER; 64];
    let mut request = httparse::Request::new(&mut headers);
    if !request.parse(buf).ok()?.is_complete() || request.method != Some("GET") {
        return None;
    }
    let mut hosts = request
        .headers
        .iter()
        .filter(|h| h.name.eq_ignore_ascii_case("host"));
    if hosts.next()?.value != host.as_bytes() || hosts.next().is_some() {
        return None;
    }
    let code = request
        .path?
        .strip_prefix(&format!("/callback?state={state}&code="))?;
    valid_secret(code).then(|| code.to_owned())
}

fn read_callback(stream: &mut TcpStream, host: &str, state: &str) -> Option<String> {
    stream.set_nonblocking(false).ok()?;
    let timeout = Duration::from_millis(800);
    stream.set_read_timeout(Some(timeout)).ok()?;
    let mut buf = [0; 16384];
    let mut len = 0;
    let start = Instant::now();
    while len < buf.len() && start.elapsed() < timeout {
        let n = stream.read(&mut buf[len..]).ok()?;
        if n == 0 {
            break;
        }
        len += n;
        if buf[..len].windows(4).any(|w| w == b"\r\n\r\n") {
            return parse_callback(&buf[..len], host, state);
        }
    }
    None
}

fn reply(stream: &mut TcpStream, ok: bool) {
    let (status, title, hint) = if ok {
        ("200 OK", "已连接桌面端", "可以关闭此页，返回应用继续使用。")
    } else {
        ("400 Bad Request", "未能完成登录", "请返回桌面端重新连接。")
    };
    let _ = stream.set_write_timeout(Some(Duration::from_secs(1)));
    let _ = write!(
        stream,
        "HTTP/1.1 {status}\r\n\
         Content-Type: text/html; charset=utf-8\r\n\
         Cache-Control: no-store\r\n\
         Referrer-Policy: no-referrer\r\n\
         Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'\r\n\
         Connection: close\r\n\r\n\
         <!doctype html><html lang='zh-CN'><title>{title}</title><style>\
         :root{{color-scheme:light dark;font:15px system-ui}}\
         body{{display:grid;place-content:center;text-align:center;margin:0;min-height:100vh}}\
         h1{{font-size:24px;margin:0}}p{{opacity:.7}}</style>\
         <h1>{title}</h1><p>{hint}</p></html>"
    );
}

pub(super) fn authenticate(
    app: &AppHandle,
    client: &SessionClient,
    site: &Site,
    name: &str,
    cancel: &AtomicBool,
) -> Result<bool, String> {
    site.check_transport()?;
    let listener =
        TcpListener::bind(("127.0.0.1", 0)).map_err(|e| format!("无法监听本机登录回调：{e}"))?;
    listener.set_nonblocking(true).map_err(|e| e.to_string())?;
    let addr = listener.local_addr().map_err(|e| e.to_string())?;
    let state = random()?;
    let verifier = random()?;
    let challenge = URL_SAFE_NO_PAD.encode(Sha256::digest(verifier.as_bytes()));
    let mut login = site.url("api/auth/desktop/login");
    login
        .query_pairs_mut()
        .append_pair("port", &addr.port().to_string())
        .append_pair("state", &state)
        .append_pair("challenge", &challenge);
    #[allow(deprecated)]
    app.shell()
        .open(login.to_string(), None)
        .map_err(|_| "无法打开系统默认浏览器")?;
    crate::emit_status(app, "browser", "请在浏览器中完成登录并确认连接");
    let deadline = Instant::now() + Duration::from_secs(300);
    while Instant::now() < deadline {
        if cancel.load(Ordering::Acquire) {
            return Ok(false);
        }
        let mut stream = match listener.accept() {
            Ok((stream, _)) => stream,
            Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                std::thread::sleep(Duration::from_millis(80));
                continue;
            }
            Err(e) => return Err(format!("无法接收登录回调：{e}")),
        };
        let Some(code) = read_callback(&mut stream, &addr.to_string(), &state) else {
            reply(&mut stream, false);
            continue;
        };
        drop(listener);
        crate::emit_status(app, "boot", "正在确认远程账号…");
        if cancel.load(Ordering::Acquire) {
            reply(&mut stream, false);
            return Ok(false);
        }
        let result = exchange(client, site, name, &code, &verifier);
        reply(&mut stream, result.is_ok());
        return result.map(|_| true);
    }
    Err("登录等待已超时，请重新连接".into())
}

fn exchange(
    client: &SessionClient,
    site: &Site,
    name: &str,
    code: &str,
    verifier: &str,
) -> Result<(), String> {
    #[derive(serde::Deserialize)]
    struct Grant {
        session: String,
    }
    let response = client
        .http
        .post(site.url("api/auth/desktop/exchange"))
        .json(&serde_json::json!({"code":code, "verifier":verifier}))
        .send()
        .map_err(|_| "无法连接实例完成登录")?;
    if !response.status().is_success() {
        return Err("登录授权已失效，请重新连接".into());
    }
    let grant: Grant = response.json().map_err(|_| "实例授权响应无效")?;
    client.save(site, name, grant.session)?;
    client
        .profile(site, name)?
        .ok_or("未能验证桌面会话，请重新连接")?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn loopback_handles_fragmented_headers_and_shows_success_only_after_verification() {
        let listener = TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let addr = listener.local_addr().unwrap();
        let state = random().unwrap();
        let code = random().unwrap();
        let req = format!("GET /callback?state={state}&code={code} HTTP/1.1\r\nHost: {addr}\r\n");
        let browser = std::thread::spawn(move || {
            let mut client = TcpStream::connect(addr).unwrap();
            client
                .set_read_timeout(Some(Duration::from_secs(3)))
                .unwrap();
            client.write_all(req.as_bytes()).unwrap();
            client.write_all(b"\r\n").unwrap();
            let mut html = String::new();
            client.read_to_string(&mut html).unwrap();
            assert!(html.starts_with("HTTP/1.1 200 OK"));
            assert!(html.contains("已连接桌面端"));
            assert!(!html.contains("code="));
        });
        let (mut stream, _) = listener.accept().unwrap();
        assert_eq!(
            read_callback(&mut stream, &addr.to_string(), &state),
            Some(code)
        );
        reply(&mut stream, true);
        drop(stream);
        browser.join().unwrap();
    }

    #[test]
    fn callback_checks_host_method_path_state_and_code() {
        let state = random().unwrap();
        let code = random().unwrap();
        let host = "127.0.0.1:41755";
        let req =
            format!("GET /callback?state={state}&code={code} HTTP/1.1\r\nHost: {host}\r\n\r\n");
        assert_eq!(
            parse_callback(req.as_bytes(), host, &state).as_ref(),
            Some(&code)
        );
        for invalid in [
            req.replace("GET", "POST"),
            req.replace(host, "example.com"),
            req.replace(&state, &random().unwrap()),
            req.replace("/callback", "/"),
            req.replace(&code, "short"),
            req.replace(&code, &format!("{code}&code={code}")),
        ] {
            assert!(parse_callback(invalid.as_bytes(), host, &state).is_none());
        }
    }
}
