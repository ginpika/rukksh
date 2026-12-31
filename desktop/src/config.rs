use serde::{Deserialize, Serialize};
use std::path::PathBuf;
use std::sync::Mutex;
use tauri::{AppHandle, Manager};

static CONFIG_LOCK: Mutex<()> = Mutex::new(());

/// 后端来源：本机（壳拉起 sidecar）/ 远程（连服务端部署）
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Mode {
    Local,
    Remote,
}

impl Default for Mode {
    fn default() -> Self {
        Mode::Local
    }
}

/// 只记站点与凭据的名称。会话值由系统 WebView 保管。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RemoteAccount {
    pub url: String,
    pub cookie: String,
}

/// 壳的持久化配置（{AppConfigDir}/config.json）
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Config {
    /// 本地实例使用随机端口，按本地 / 远程站点分别保存共享选择。
    #[serde(default, rename = "clientSharing")]
    pub client_sharing: std::collections::BTreeMap<String, crate::client_info::Sharing>,
    /// 上次使用的模式（引导页不自动连接）
    #[serde(default)]
    pub mode: Mode,
    /// 远程模式的服务端地址（形如 https://rukksh.example.com，不带结尾斜杠）
    #[serde(default, rename = "remoteBaseUrl")]
    pub remote_base_url: String,
    /// 本地用户：进入本机模式后顶替后端的 local-dev 用户名（空 = 用后端默认）
    #[serde(default, rename = "localUserName")]
    pub local_user_name: String,
    /// 本地用户头像：data:image/...;base64,... 的小图（引导页压到 128px）；空 = 用首字母兜底
    #[serde(default, rename = "localUserAvatar")]
    pub local_user_avatar: String,
    #[serde(default, rename = "remoteAccounts")]
    pub remote_accounts: Vec<RemoteAccount>,
}

impl Default for Config {
    fn default() -> Self {
        Config {
            client_sharing: Default::default(),
            mode: Mode::default(),
            remote_base_url: String::new(),
            local_user_name: String::new(),
            local_user_avatar: String::new(),
            remote_accounts: Vec::new(),
        }
    }
}

fn path(app: &AppHandle) -> Result<PathBuf, String> {
    let dir = app.path().app_config_dir().map_err(|e| e.to_string())?;
    Ok(dir.join("config.json"))
}

/// 读取配置；文件缺失或损坏时回落到默认（本机模式）
pub fn load(app: &AppHandle) -> Config {
    let _lock = CONFIG_LOCK.lock().unwrap();
    read(app)
}

pub fn update(
    app: &AppHandle,
    change: impl FnOnce(&mut Config) -> Result<(), String>,
) -> Result<(), String> {
    let _lock = CONFIG_LOCK.lock().unwrap();
    let previous = read(app);
    let mut cfg = previous.clone();
    change(&mut cfg)?;
    if cfg != previous {
        save(app, &cfg)?;
    }
    Ok(())
}

fn read(app: &AppHandle) -> Config {
    let Ok(p) = path(app) else {
        return Config::default();
    };
    std::fs::read_to_string(p)
        .ok()
        .and_then(|s| serde_json::from_str::<Config>(&s).ok())
        .unwrap_or_default()
}

/// 写回配置（目录不存在时创建）
fn save(app: &AppHandle, cfg: &Config) -> Result<(), String> {
    let p = path(app)?;
    if let Some(parent) = p.parent() {
        std::fs::create_dir_all(parent).map_err(|e| e.to_string())?;
    }
    let json = serde_json::to_string_pretty(cfg).map_err(|e| e.to_string())?;
    std::fs::write(p, json).map_err(|e| e.to_string())
}
