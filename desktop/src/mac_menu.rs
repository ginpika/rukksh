//! macOS 菜单沿用 Tauri 的原生命令、快捷键和系统窗口/帮助菜单标识。
use objc2_foundation::{ns_string, NSArray, NSBundle, NSString};
use tauri::menu::{
    Menu, MenuItem, MenuItemKind, PredefinedMenuItem as Item, Submenu, HELP_SUBMENU_ID,
    WINDOW_SUBMENU_ID,
};
use tauri::{AppHandle, Wry};

pub const ABOUT_MENU_ID: &str = "app-about";

// 与 macos/Info.plist 声明的语言一致。开发模式没有 .app，也交给系统匹配地区、文字和语言顺序。
fn preferred_language(preferences: Option<&NSArray<NSString>>) -> String {
    let supported = NSArray::from_slice(&[
        ns_string!("en"),
        ns_string!("zh-Hans"),
        ns_string!("zh-Hant"),
    ]);
    NSBundle::preferredLocalizationsFromArray_forPreferences(&supported, preferences)
        .firstObject()
        .map(|language| language.to_string())
        .unwrap_or_default()
}

pub fn build(app: &AppHandle) -> tauri::Result<Menu<Wry>> {
    let package = app.package_info();
    let name = &package.name;
    let traditional = match preferred_language(None).as_str() {
        "zh-Hans" => false,
        "zh-Hant" => true,
        _ => {
            let menu = Menu::default(app)?;
            if let Some(MenuItemKind::Submenu(app_submenu)) = menu.items()?.into_iter().next() {
                let about_item = MenuItem::with_id(
                    app,
                    ABOUT_MENU_ID,
                    format!("About {name}"),
                    true,
                    None::<&str>,
                )?;
                let _ = app_submenu.remove_at(0)?;
                app_submenu.insert(&about_item, 0)?;
            }
            return Ok(menu);
        }
    };
    let label = |simplified: &'static str, traditional_text: &'static str| {
        if traditional {
            traditional_text
        } else {
            simplified
        }
    };
    let about_item = MenuItem::with_id(
        app,
        ABOUT_MENU_ID,
        format!("{} {name}", label("关于", "關於")),
        true,
        None::<&str>,
    )?;
    let close = label("关闭窗口", "關閉視窗");
    let app_menu = Submenu::with_items(
        app,
        name,
        true,
        &[
            &about_item,
            &Item::separator(app)?,
            &Item::services(app, Some(label("服务", "服務")))?,
            &Item::separator(app)?,
            &Item::hide(app, Some(&format!("{} {name}", label("隐藏", "隱藏"))))?,
            &Item::hide_others(app, Some(label("隐藏其他", "隱藏其他")))?,
            &Item::separator(app)?,
            &Item::quit(app, Some(&format!("{} {name}", label("退出", "結束"))))?,
        ],
    )?;
    let file = Submenu::with_items(
        app,
        label("文件", "檔案"),
        true,
        &[&Item::close_window(app, Some(close))?],
    )?;
    let edit = Submenu::with_items(
        app,
        label("编辑", "編輯"),
        true,
        &[
            &Item::undo(app, Some(label("撤销", "還原")))?,
            &Item::redo(app, Some(label("重做", "重做")))?,
            &Item::separator(app)?,
            &Item::cut(app, Some(label("剪切", "剪下")))?,
            &Item::copy(app, Some(label("拷贝", "拷貝")))?,
            &Item::paste(app, Some(label("粘贴", "貼上")))?,
            &Item::select_all(app, Some(label("全选", "全選")))?,
        ],
    )?;
    let view = Submenu::with_items(
        app,
        label("显示", "顯示方式"),
        true,
        &[&Item::fullscreen(
            app,
            Some(label("切换全屏幕", "切換全螢幕")),
        )?],
    )?;
    let window = Submenu::with_id_and_items(
        app,
        WINDOW_SUBMENU_ID,
        label("窗口", "視窗"),
        true,
        &[
            &Item::minimize(app, Some(label("最小化", "縮到最小")))?,
            &Item::maximize(app, Some(label("缩放", "縮放")))?,
            &Item::separator(app)?,
            &Item::close_window(app, Some(close))?,
        ],
    )?;
    let help =
        Submenu::with_id_and_items(app, HELP_SUBMENU_ID, label("帮助", "輔助說明"), true, &[])?;
    Menu::with_items(app, &[&app_menu, &file, &edit, &view, &window, &help])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn system_matches_chinese_scripts_and_regions() {
        for (locale, expected) in [
            ("zh-Hans-CN", "zh-Hans"),
            ("zh-CN", "zh-Hans"),
            ("zh-TW", "zh-Hant"),
            ("zh-Hant-HK", "zh-Hant"),
            ("en-US", "en"),
            ("fr-FR", "en"),
        ] {
            let preferences = NSArray::from_slice(&[&*NSString::from_str(locale)]);
            assert_eq!(preferred_language(Some(&preferences)), expected, "{locale}");
        }
    }

    #[test]
    fn first_supported_language_wins() {
        let preferences =
            NSArray::from_slice(&[ns_string!("ja"), ns_string!("zh-Hans"), ns_string!("en")]);
        assert_eq!(preferred_language(Some(&preferences)), "zh-Hans");
        let preferences = NSArray::from_slice(&[ns_string!("en"), ns_string!("zh-Hans")]);
        assert_eq!(preferred_language(Some(&preferences)), "en");
    }
}
