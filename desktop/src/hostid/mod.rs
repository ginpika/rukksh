//! HostID 会话、登录、登出和远程实例的认证入口。

mod login;
mod session;
#[cfg(target_os = "macos")]
mod wk_cookie;

use crate::{
    backend, config, current_instance_session, emit_status, emit_users, enter_instance,
    main_webview, navigate, return_to_launcher, set_choice, set_instance_session,
};
use session::{Profile, SessionClient, Site};
use std::sync::atomic::{AtomicBool, Ordering};
use tauri::{AppHandle, Manager, Url};

pub(super) const LOGOUT_PATH: &str = "/__rukksh_desktop_logout";

#[derive(Default)]
pub(super) struct State {
    busy: AtomicBool,
    cancel: AtomicBool,
}

struct Operation<'a>(&'a AtomicBool);

impl Drop for Operation<'_> {
    fn drop(&mut self) {
        self.0.store(false, Ordering::Release);
    }
}

pub(super) fn ensure_idle(app: &AppHandle) -> Result<(), String> {
    if app.state::<State>().busy.load(Ordering::Acquire) {
        return Err("HostID 操作正在进行，请稍后再试".into());
    }
    Ok(())
}

fn start(
    app: AppHandle,
    work: impl FnOnce(&AppHandle) -> Result<(), String> + Send + 'static,
) -> Result<(), String> {
    if app.state::<State>().busy.swap(true, Ordering::AcqRel) {
        return Err("HostID 操作正在进行，请稍后再试".into());
    }
    app.state::<State>().cancel.store(false, Ordering::Release);
    // WebView2 在同步命令和窗口回调中读取 Cookie 或创建新窗口会死锁。
    std::thread::spawn(move || {
        let state = app.state::<State>();
        let _operation = Operation(&state.busy);
        if let Err(err) = work(&app) {
            emit_status(&app, "error", &err);
        }
    });
    Ok(())
}

fn client(app: &AppHandle, site: &Site) -> Result<SessionClient, String> {
    SessionClient::new(main_webview(app).ok_or("主窗口已关闭")?, site)
}

fn remembered(app: &AppHandle, site: &Site) -> Option<String> {
    config::load(app)
        .remote_accounts
        .into_iter()
        .find(|a| a.url == site.base())
        .map(|a| a.cookie)
}

fn forget(app: &AppHandle, site: &Site) -> Result<(), String> {
    config::update(app, |cfg| {
        cfg.remote_accounts.retain(|a| a.url != site.base());
        Ok(())
    })
}

#[tauri::command]
pub(super) async fn desktop_remote_user(
    app: AppHandle,
    url: String,
) -> Result<Option<Profile>, String> {
    tauri::async_runtime::spawn_blocking(move || {
        let site = Site::parse(&url)?;
        let Some(name) = remembered(&app, &site) else {
            return Ok(None);
        };
        client(&app, &site)?.profile(&site, &name)
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
pub(super) fn desktop_logout_remote(app: AppHandle, url: String) -> Result<(), String> {
    let site = Site::parse(&url)?;
    start(app, move |app| {
        emit_status(app, "boot", "正在退出远程实例…");
        let result = logout(app, &site);
        emit_users(app);
        if config::load(app).remote_base_url == site.base()
            && current_instance_session(app).is_some_and(|i| i.mode == "remote")
        {
            set_instance_session(app, None);
        }
        result?;
        emit_status(app, "idle", "");
        Ok(())
    })
}

fn logout(app: &AppHandle, site: &Site) -> Result<(), String> {
    let Some(name) = remembered(app, site) else {
        return Ok(());
    };
    let result = client(app, site)?.logout(site, &name);
    forget(app, site)?;
    result
}

#[tauri::command]
pub(super) fn desktop_cancel_login(app: AppHandle) {
    app.state::<State>().cancel.store(true, Ordering::Release);
}

#[tauri::command]
pub(super) fn desktop_choose_remote(app: AppHandle, url: String) -> Result<(), String> {
    let site = Site::parse(&url)?;
    start(app, move |app| connect(app, &site, None))
}

pub(super) fn resume_remote(app: AppHandle, url: String) -> Result<(), String> {
    let site = Site::parse(&config::load(&app).remote_base_url)?;
    let target = Url::parse(&url).map_err(|err| format!("实例地址无效：{err}"))?;
    if target.origin() != site.url("").origin() || !target.path().starts_with(site.url("").path()) {
        return Err("实例地址已变更，请重新连接".into());
    }
    start(app, move |app| connect(app, &site, Some(&url)))
}

fn connect(app: &AppHandle, site: &Site, resume: Option<&str>) -> Result<(), String> {
    emit_status(app, "boot", "正在校验远程实例会话…");
    let client = client(app, site)?;
    let cookie = client.remote_auth(site)?;
    let mut fresh = false;
    if let Some(name) = &cookie {
        site.check_transport()?;
        if remembered(app, site).as_ref() != Some(name) || client.profile(site, name)?.is_none() {
            if !login::authenticate(app, &client, site, name, &app.state::<State>().cancel)? {
                emit_status(app, "idle", "已取消登录");
                return Ok(());
            }
            fresh = true;
        }
    }
    if let Some(target) = resume.filter(|_| !fresh) {
        emit_status(app, "remote", "已校验远程实例会话");
        if !navigate(app, target) {
            set_instance_session(app, None);
        }
        return Ok(());
    }
    // 在新实例验证成功之后再切换，取消或连接失败不打断原来的实例。
    config::update(app, |cfg| {
        cfg.mode = config::Mode::Remote;
        cfg.remote_base_url = site.base().to_owned();
        cfg.remote_accounts.retain(|a| a.url != site.base());
        if let Some(cookie) = cookie {
            cfg.remote_accounts.insert(
                0,
                config::RemoteAccount {
                    url: site.base().to_owned(),
                    cookie,
                },
            );
        }
        Ok(())
    })?;
    set_choice(app, config::Mode::Remote, site.base());
    backend::stop(app);
    if fresh {
        if let Some(window) = app.get_webview_window(crate::WINDOW_LABEL) {
            let _ = window.show();
            let _ = window.unminimize();
            let _ = window.set_focus();
        }
    }
    enter_instance(app, resume.unwrap_or(site.url("").as_str()), "remote");
    Ok(())
}

pub(super) fn intercept_navigation(app: &AppHandle, nav: &Url) -> bool {
    let Some(instance) = current_instance_session(app).filter(|i| i.mode == "remote") else {
        return true;
    };
    let Ok(target) = Url::parse(&instance.url) else {
        return true;
    };
    let exiting = nav.path() == LOGOUT_PATH && nav.origin() == target.origin();
    let expired = nav.path().ends_with("/sso/login")
        && nav.query_pairs().any(|(k, v)| {
            k == "redirect" && Url::parse(&v).is_ok_and(|u| u.origin() == target.origin())
        });
    if !exiting && !expired {
        return true;
    }
    let _ = start(app.clone(), move |app| {
        let site = Site::parse(&config::load(app).remote_base_url)?;
        let result = if exiting {
            logout(app, &site)
        } else {
            forget(app, &site)
        };
        return_to_launcher(
            app,
            Some(if exiting {
                "已退出远程实例"
            } else {
                "登录已失效，请重新连接远程实例"
            }),
        );
        result
    });
    false
}
