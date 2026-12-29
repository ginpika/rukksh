//! 默认本地工作空间（macOS `~/Documents/Rukksh`）初始化与读写权限探测。
//!
//! 仅创建缺失目录并写入/删除唯一的临时探针文件，绝不覆盖或删除目录内任何已有文件。

use serde::Serialize;
use std::fs::{self, OpenOptions};
use std::io::{ErrorKind, Write};
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct WorkspaceAccess {
    pub path: String,
    /// "granted" | "denied" | "not_configured" | "unavailable"
    pub status: String,
    pub detail: String,
}

pub fn default_dir() -> Option<PathBuf> {
    let home = if cfg!(windows) {
        std::env::var_os("USERPROFILE")
    } else {
        std::env::var_os("HOME")
    }?;
    if home.is_empty() {
        return None;
    }
    Some(PathBuf::from(home).join("Documents").join("Rukksh"))
}

/// 首次初始化或复用默认目录并校验读写权限（仅在启动本机后端时调用）。
pub fn ensure_and_check() -> WorkspaceAccess {
    match default_dir() {
        Some(dir) => ensure_and_check_at(&dir),
        None => WorkspaceAccess {
            path: String::new(),
            status: "unavailable".into(),
            detail: "无法定位用户文稿目录。".into(),
        },
    }
}

/// 检查默认目录状态但不主动创建目录（供设置页权限列表安全轮询）。
pub fn check_existing_status() -> WorkspaceAccess {
    match default_dir() {
        Some(dir) => check_existing_at(&dir),
        None => WorkspaceAccess {
            path: String::new(),
            status: "unavailable".into(),
            detail: "无法定位用户文稿目录。".into(),
        },
    }
}

pub fn ensure_and_check_at(dir: &Path) -> WorkspaceAccess {
    if !dir.exists() {
        if let Err(err) = fs::create_dir_all(dir) {
            return classify_io_error(dir, "创建目录", &err);
        }
    }
    probe_dir(dir)
}

pub fn check_existing_at(dir: &Path) -> WorkspaceAccess {
    if !dir.exists() {
        return WorkspaceAccess {
            path: dir.to_string_lossy().into_owned(),
            status: "not_configured".into(),
            detail: "尚未创建，启动本机模式时会自动初始化 ~/Documents/Rukksh".into(),
        };
    }
    probe_dir(dir)
}

/// 非破坏性地验证指定目录的读写权限。
pub fn probe_dir(dir: &Path) -> WorkspaceAccess {
    let raw_path = dir.to_string_lossy().into_owned();
    if !dir.is_dir() {
        return WorkspaceAccess {
            path: raw_path,
            status: "unavailable".into(),
            detail: "目标路径不是目录，请检查后重试。".into(),
        };
    }
    if let Err(err) = fs::read_dir(dir).and_then(|mut entries| entries.next().transpose().map(|_| ())) {
        return classify_io_error(dir, "读取目录", &err);
    }
    let probe_path = dir.join(format!(
        ".rukksh-access-probe-{}-{}",
        std::process::id(),
        uuid::Uuid::new_v4().simple()
    ));
    let write_result = OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&probe_path)
        .and_then(|mut file| file.write_all(b"ok"));
    let _ = fs::remove_file(&probe_path);
    if let Err(err) = write_result {
        return classify_io_error(dir, "写入测试文件", &err);
    }
    let resolved = fs::canonicalize(dir).unwrap_or_else(|_| dir.to_path_buf());
    WorkspaceAccess {
        path: resolved.to_string_lossy().into_owned(),
        status: "granted".into(),
        detail: format!("已获得读写权限（{}）", resolved.display()),
    }
}

fn is_permission_error(err: &std::io::Error) -> bool {
    if err.kind() == ErrorKind::PermissionDenied {
        return true;
    }
    matches!(err.raw_os_error(), Some(1) | Some(13))
}

fn classify_io_error(dir: &Path, action: &str, err: &std::io::Error) -> WorkspaceAccess {
    let path = dir.to_string_lossy().into_owned();
    if is_permission_error(err) {
        WorkspaceAccess {
            path,
            status: "denied".into(),
            detail: format!(
                "无法{action}，请前往「系统设置 → 隐私与安全性 → 文件与文件夹」授权 Rukksh 访问文稿文件夹后重启。"
            ),
        }
    } else {
        WorkspaceAccess {
            path,
            status: "unavailable".into(),
            detail: format!("{action}失败：{err}"),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_root(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "rukksh-local-ws-{name}-{}-{}",
            std::process::id(),
            uuid::Uuid::new_v4().simple()
        ));
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn creates_reuses_and_preserves_existing_files() {
        let root = temp_root("preserve");
        let target = root.join("Documents").join("Rukksh");

        let first = check_existing_at(&target);
        assert_eq!(first.status, "not_configured");
        assert!(!target.exists());

        let created = ensure_and_check_at(&target);
        assert_eq!(created.status, "granted");
        assert!(target.is_dir());

        let sentinel = target.join("existing.txt");
        fs::write(&sentinel, "keep-me").unwrap();

        let reused = ensure_and_check_at(&target);
        assert_eq!(reused.status, "granted");
        assert_eq!(fs::read_to_string(&sentinel).unwrap(), "keep-me");
        let entries: Vec<_> = fs::read_dir(&target).unwrap().collect();
        assert_eq!(entries.len(), 1, "probe file must be removed after check");

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn detects_non_directory_and_read_only_targets() {
        let root = temp_root("file");
        let file = root.join("Rukksh");
        fs::write(&file, "not a dir").unwrap();
        assert_eq!(ensure_and_check_at(&file).status, "unavailable");

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let locked = root.join("locked");
            fs::create_dir_all(&locked).unwrap();
            let mut perms = fs::metadata(&locked).unwrap().permissions();
            perms.set_mode(0o555);
            fs::set_permissions(&locked, perms).unwrap();
            let access = probe_dir(&locked);
            let mut restore = fs::metadata(&locked).unwrap().permissions();
            restore.set_mode(0o755);
            let _ = fs::set_permissions(&locked, restore);
            // root 用户可能仍可写入；非 root 下必须判定为 denied。
            if std::env::var_os("USER").is_some_and(|u| u != "root") {
                assert_eq!(access.status, "denied");
            }
        }

        let _ = fs::remove_dir_all(&root);
    }
}
