//! 屏蔽 macOS 主窗口 WKWebView 右键菜单中的浏览器导航/刷新项，保留文本编辑、复制粘贴与应用自定义右键菜单。
use objc2::ffi::{
    class_addMethod, class_getInstanceMethod, class_getSuperclass, method_getImplementation,
    method_setImplementation, objc_getAssociatedObject, objc_setAssociatedObject, object_getClass,
    OBJC_ASSOCIATION_RETAIN_NONATOMIC,
};
use objc2::runtime::{AnyClass, AnyObject, Bool, Imp, Sel};
use objc2::{sel, ClassType};
use objc2_app_kit::{NSEvent, NSMenu, NSUserInterfaceItemIdentification, NSView};
use objc2_foundation::{ns_string, NSString};
use objc2_web_kit::WKWebView;
use std::collections::HashMap;
use std::ffi::c_void;
use std::sync::{Mutex, OnceLock};
use tauri::WebviewWindow;

const BLOCKED_MENU_IDS: &[&str] = &[
    "WKMenuItemIdentifierGoBack",
    "WKMenuItemIdentifierGoForward",
    "WKMenuItemIdentifierReload",
    "WKMenuItemIdentifierReloadFromOrigin",
];

type WillOpenMenuFn = unsafe extern "C-unwind" fn(*mut AnyObject, Sel, *mut NSMenu, *mut NSEvent);

static FILTER_KEY: u8 = 0;
static ORIGINAL_IMPS: OnceLock<Mutex<HashMap<usize, Option<Imp>>>> = OnceLock::new();

#[derive(Debug, PartialEq, Eq)]
struct MenuEntry {
    hidden: bool,
    separator: bool,
    identifier: Option<String>,
}

fn original_imps() -> &'static Mutex<HashMap<usize, Option<Imp>>> {
    ORIGINAL_IMPS.get_or_init(|| Mutex::new(HashMap::new()))
}

fn filter_key() -> *const c_void {
    (&FILTER_KEY as *const u8).cast()
}

fn is_blocked_identifier(identifier: &str) -> bool {
    BLOCKED_MENU_IDS.contains(&identifier)
}

/// 计算需要移除的菜单项下标（按升序返回）及过滤后是否仍有可见非分隔线项。
/// 仅在确实移除了导航/刷新项时清理孤立或连续分隔线，避免改动原生文本编辑菜单。
fn plan_menu_removals(entries: &[MenuEntry]) -> (Vec<usize>, bool) {
    let mut removed = vec![false; entries.len()];
    let mut removed_any = false;
    for (idx, entry) in entries.iter().enumerate() {
        if entry
            .identifier
            .as_deref()
            .is_some_and(is_blocked_identifier)
        {
            removed[idx] = true;
            removed_any = true;
        }
    }

    if removed_any {
        let mut saw_visible_item = false;
        let mut last_separator_idx: Option<usize> = None;
        for (idx, entry) in entries.iter().enumerate() {
            if removed[idx] || entry.hidden {
                continue;
            }
            if entry.separator {
                if !saw_visible_item || last_separator_idx.is_some() {
                    removed[idx] = true;
                } else {
                    last_separator_idx = Some(idx);
                }
            } else {
                saw_visible_item = true;
                last_separator_idx = None;
            }
        }
        if let Some(tail_sep) = last_separator_idx {
            removed[tail_sep] = true;
        }
    }

    let indices: Vec<usize> = removed
        .iter()
        .enumerate()
        .filter_map(|(idx, drop)| drop.then_some(idx))
        .collect();
    let has_visible = entries
        .iter()
        .enumerate()
        .any(|(idx, entry)| !removed[idx] && !entry.hidden && !entry.separator);
    (indices, has_visible)
}

/// 从 WKWebView 原生右键菜单中移除导航与刷新项。
/// 返回 `true` 表示菜单仍有可见非分隔线项；返回 `false` 表示已空，调用方可取消弹出。
pub(crate) fn filter_menu(menu: &NSMenu) -> bool {
    let count = menu.numberOfItems();
    let entries: Vec<MenuEntry> = (0..count)
        .filter_map(|idx| menu.itemAtIndex(idx))
        .map(|item| MenuEntry {
            hidden: item.isHidden(),
            separator: item.isSeparatorItem(),
            identifier: item.identifier().map(|id| id.to_string()),
        })
        .collect();
    let (to_remove, has_visible) = plan_menu_removals(&entries);
    for idx in to_remove.into_iter().rev() {
        menu.removeItemAtIndex(idx as isize);
    }
    has_visible
}

unsafe fn find_original_imp(mut cls: *const AnyClass) -> Option<Imp> {
    let map = original_imps().lock().ok()?;
    while !cls.is_null() {
        if let Some(orig) = map.get(&(cls as usize)) {
            return *orig;
        }
        cls = class_getSuperclass(cls);
    }
    None
}

unsafe extern "C-unwind" fn will_open_menu(
    this: *mut AnyObject,
    cmd: Sel,
    menu: *mut NSMenu,
    event: *mut NSEvent,
) {
    if this.is_null() {
        return;
    }
    if let Some(imp) = find_original_imp(object_getClass(this)) {
        let func: WillOpenMenuFn = std::mem::transmute(imp);
        func(this, cmd, menu, event);
    }

    if menu.is_null() {
        return;
    }
    if objc_getAssociatedObject(this, filter_key()).is_null() {
        return;
    }
    let menu_ref = &*menu;
    if !filter_menu(menu_ref) {
        menu_ref.cancelTrackingWithoutAnimation();
    }
}

/// 仅对传入的主窗口 WKWebView 启用菜单过滤；HostID 登录等附属窗口保持默认右键行为。
pub fn install(window: &WebviewWindow) {
    let _ = window.with_webview(|webview| unsafe {
        let ptr = webview.inner().cast::<AnyObject>();
        if ptr.is_null() {
            return;
        }
        let cls = object_getClass(ptr) as *mut AnyClass;
        if cls.is_null()
            || cls as *const AnyClass == WKWebView::class()
            || cls as *const AnyClass == NSView::class()
        {
            return;
        }

        // 用关联对象标记主窗口实例，避免维护裸指针且不影响其他 WKWebView。
        let marker: &NSString = ns_string!("1");
        objc_setAssociatedObject(
            ptr,
            filter_key(),
            (marker as *const NSString).cast_mut().cast(),
            OBJC_ASSOCIATION_RETAIN_NONATOMIC,
        );

        let mut map = match original_imps().lock() {
            Ok(guard) => guard,
            Err(_) => return,
        };
        let key = cls as usize;
        if map.contains_key(&key) {
            return;
        }

        let sel = sel!(willOpenMenu:withEvent:);
        let new_imp: Imp = std::mem::transmute::<WillOpenMenuFn, Imp>(will_open_menu);
        let super_cls = class_getSuperclass(cls);
        let added = class_addMethod(cls, sel, new_imp, c"v@:@@".as_ptr());
        let orig = if added == Bool::YES {
            if super_cls.is_null() {
                None
            } else {
                let super_method = class_getInstanceMethod(super_cls, sel);
                if super_method.is_null() {
                    None
                } else {
                    method_getImplementation(super_method)
                }
            }
        } else {
            let method = class_getInstanceMethod(cls, sel);
            if method.is_null() {
                None
            } else {
                method_setImplementation(method, new_imp)
            }
        };
        map.insert(key, orig);
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    fn item(id: &str) -> MenuEntry {
        MenuEntry {
            hidden: false,
            separator: false,
            identifier: Some(id.to_string()),
        }
    }

    fn sep() -> MenuEntry {
        MenuEntry {
            hidden: false,
            separator: true,
            identifier: None,
        }
    }

    fn hidden_item(id: &str) -> MenuEntry {
        MenuEntry {
            hidden: true,
            separator: false,
            identifier: Some(id.to_string()),
        }
    }

    fn apply_plan(entries: &[MenuEntry]) -> (Vec<&str>, bool) {
        let (remove, has_visible) = plan_menu_removals(entries);
        let kept = entries
            .iter()
            .enumerate()
            .filter(|(idx, _)| !remove.contains(idx))
            .map(|(_, entry)| {
                if entry.separator {
                    "---"
                } else {
                    entry.identifier.as_deref().unwrap_or("")
                }
            })
            .collect();
        (kept, has_visible)
    }

    #[test]
    fn blank_menu_removes_back_forward_reload_and_trailing_separator() {
        let entries = vec![
            item("WKMenuItemIdentifierGoBack"),
            item("WKMenuItemIdentifierGoForward"),
            item("WKMenuItemIdentifierReload"),
            sep(),
        ];
        assert_eq!(apply_plan(&entries), (Vec::<&str>::new(), false));
    }

    #[test]
    fn preserves_text_copy_and_input_editing_items() {
        let entries = vec![
            item("WKMenuItemIdentifierLookUp"),
            sep(),
            item("forwardContextMenuAction:"), // Cut in WKWebView on macOS
            item("WKMenuItemIdentifierCopy"),
            item("WKMenuItemIdentifierPaste"),
            sep(),
            item("WKMenuItemIdentifierShareMenu"),
        ];
        let (kept, has_visible) = apply_plan(&entries);
        assert!(has_visible);
        assert_eq!(
            kept,
            vec![
                "WKMenuItemIdentifierLookUp",
                "---",
                "forwardContextMenuAction:",
                "WKMenuItemIdentifierCopy",
                "WKMenuItemIdentifierPaste",
                "---",
                "WKMenuItemIdentifierShareMenu",
            ]
        );
    }

    #[test]
    fn removes_blocked_items_mixed_with_other_actions_and_collapses_separators() {
        let entries = vec![
            item("WKMenuItemIdentifierGoBack"),
            sep(),
            item("WKMenuItemIdentifierCopy"),
            sep(),
            item("WKMenuItemIdentifierReloadFromOrigin"),
            sep(),
            item("WKMenuItemIdentifierPaste"),
            sep(),
            item("WKMenuItemIdentifierReload"),
        ];
        let (kept, has_visible) = apply_plan(&entries);
        assert!(has_visible);
        assert_eq!(
            kept,
            vec![
                "WKMenuItemIdentifierCopy",
                "---",
                "WKMenuItemIdentifierPaste",
            ]
        );
    }

    #[test]
    fn untouched_native_menu_keeps_original_separators() {
        let entries = vec![
            item("WKMenuItemIdentifierShareMenu"),
            sep(),
            sep(),
            item("WKMenuItemIdentifierSpeechMenu"),
        ];
        let (kept, has_visible) = apply_plan(&entries);
        assert!(has_visible);
        assert_eq!(
            kept,
            vec![
                "WKMenuItemIdentifierShareMenu",
                "---",
                "---",
                "WKMenuItemIdentifierSpeechMenu",
            ]
        );
    }

    #[test]
    fn hidden_items_do_not_count_as_visible_or_keep_leading_separator() {
        let entries = vec![
            item("WKMenuItemIdentifierGoBack"),
            sep(),
            hidden_item("WKMenuItemIdentifierShareMenu"),
            sep(),
        ];
        let (kept, has_visible) = apply_plan(&entries);
        assert!(!has_visible);
        assert_eq!(kept, vec!["WKMenuItemIdentifierShareMenu"]);
    }
}
