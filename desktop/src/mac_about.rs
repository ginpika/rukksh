//! macOS 原生「关于」窗口：居中图标、应用名、版本与提交号、发布日期及可点击的 Powered by ginpika 链接。
//! 窗口元数据由 `build.rs` 在编译期注入（支持环境变量手动覆盖，缺省自动从 git 与构建日期读取）。

use objc2::rc::Retained;
use objc2::runtime::AnyObject;
use objc2::{define_class, msg_send, sel, AnyThread, DefinedClass, MainThreadOnly};
use objc2_app_kit::{
    NSBackingStoreType, NSButton, NSButtonType, NSColor, NSCursor, NSEvent, NSFocusRingType,
    NSFont, NSFontAttributeName, NSForegroundColorAttributeName, NSImage, NSImageScaling,
    NSImageView, NSLayoutAttribute, NSLayoutConstraint, NSStackView, NSStackViewDistribution,
    NSTextAlignment, NSTextField, NSTrackingArea, NSTrackingAreaOptions,
    NSUnderlineColorAttributeName, NSUnderlineStyle, NSUnderlineStyleAttributeName,
    NSUserInterfaceLayoutOrientation, NSView, NSWindow, NSWindowStyleMask, NSWindowTitleVisibility,
    NSWorkspace,
};
use objc2_foundation::{
    ns_string, MainThreadMarker, NSArray, NSAttributedString, NSAttributedStringKey, NSData,
    NSDictionary, NSEdgeInsets, NSNumber, NSPoint, NSRect, NSSize, NSString, NSURL,
};
use std::cell::{Cell, RefCell};
use tauri::AppHandle;

const APP_ICON_PNG: &[u8] = include_bytes!("../icons/128x128@2x.png");
const POWERED_BY_PREFIX: &str = "Powered by";
const POWERED_BY_LINK_TEXT: &str = "ginpika";
const POWERED_BY_URL: &str = "https://github.com/ginpika";

const MIN_WINDOW_WIDTH: f64 = 296.0;
const MIN_WINDOW_HEIGHT: f64 = 240.0;
const ICON_SIZE: f64 = 68.0;

thread_local! {
    static ABOUT_WINDOW: RefCell<Option<Retained<AboutWindow>>> = const { RefCell::new(None) };
}

fn format_version_line(version: &str, commit: &str) -> Option<String> {
    let version = version.trim();
    let commit = commit.trim();
    match (version.is_empty(), commit.is_empty()) {
        (true, true) => None,
        (false, true) => Some(format!("版本 {version}")),
        (true, false) => Some(format!("版本 {commit}")),
        (false, false) => Some(format!("版本 {version} · {commit}")),
    }
}

fn format_release_date_line(date: &str) -> Option<String> {
    let date = date.trim();
    if date.is_empty() {
        None
    } else {
        Some(format!("发布于 {date}"))
    }
}

fn build_link_title(hovered: bool) -> Retained<NSAttributedString> {
    let font = NSFont::systemFontOfSize(12.0);
    let fg = if hovered {
        NSColor::labelColor()
    } else {
        NSColor::secondaryLabelColor()
    };
    let underline_color = if hovered {
        NSColor::labelColor()
    } else {
        NSColor::secondaryLabelColor().colorWithAlphaComponent(0.32)
    };
    let underline_style = NSNumber::numberWithInteger(NSUnderlineStyle::Single.0);
    let keys: &[&NSAttributedStringKey] = unsafe {
        &[
            NSFontAttributeName,
            NSForegroundColorAttributeName,
            NSUnderlineStyleAttributeName,
            NSUnderlineColorAttributeName,
        ]
    };
    let values: &[&AnyObject] = &[
        font.as_ref(),
        fg.as_ref(),
        underline_style.as_ref(),
        underline_color.as_ref(),
    ];
    let attrs: Retained<NSDictionary<NSAttributedStringKey, AnyObject>> =
        NSDictionary::from_slices(keys, values);
    let text = NSString::from_str(POWERED_BY_LINK_TEXT);
    unsafe { NSAttributedString::initWithString_attributes(NSAttributedString::alloc(), &text, Some(&attrs)) }
}

struct LinkButtonIvars {
    hovered: Cell<bool>,
}

define_class!(
    #[unsafe(super(NSButton))]
    #[thread_kind = MainThreadOnly]
    #[ivars = LinkButtonIvars]
    struct AboutLinkButton;

    impl AboutLinkButton {
        #[unsafe(method(resetCursorRects))]
        fn reset_cursor_rects(&self) {
            let cursor = NSCursor::pointingHandCursor();
            self.addCursorRect_cursor(self.bounds(), &cursor);
        }

        #[unsafe(method(updateTrackingAreas))]
        fn update_tracking_areas(&self) {
            let _: () = unsafe { msg_send![super(self), updateTrackingAreas] };
            let existing = self.trackingAreas();
            for area in existing.iter() {
                self.removeTrackingArea(&area);
            }
            let options = NSTrackingAreaOptions::MouseEnteredAndExited
                | NSTrackingAreaOptions::ActiveAlways
                | NSTrackingAreaOptions::InVisibleRect;
            let area = unsafe {
                NSTrackingArea::initWithRect_options_owner_userInfo(
                    NSTrackingArea::alloc(),
                    NSRect::ZERO,
                    options,
                    Some(self),
                    None,
                )
            };
            self.addTrackingArea(&area);
        }

        #[unsafe(method(mouseEntered:))]
        fn mouse_entered(&self, _event: &NSEvent) {
            self.ivars().hovered.set(true);
            self.refresh_title();
        }

        #[unsafe(method(mouseExited:))]
        fn mouse_exited(&self, _event: &NSEvent) {
            self.ivars().hovered.set(false);
            self.refresh_title();
        }

        #[unsafe(method(viewDidChangeEffectiveAppearance))]
        fn view_did_change_effective_appearance(&self) {
            let _: () = unsafe { msg_send![super(self), viewDidChangeEffectiveAppearance] };
            self.refresh_title();
        }

        #[unsafe(method(openLink:))]
        fn open_link(&self, _sender: Option<&AnyObject>) {
            let url_text = ns_string!(POWERED_BY_URL);
            if let Some(url) = NSURL::URLWithString(url_text) {
                NSWorkspace::sharedWorkspace().openURL(&url);
            }
        }
    }
);

impl AboutLinkButton {
    fn new(mtm: MainThreadMarker) -> Retained<Self> {
        let this = Self::alloc(mtm).set_ivars(LinkButtonIvars {
            hovered: Cell::new(false),
        });
        let button: Retained<Self> = unsafe { msg_send![super(this), initWithFrame: NSRect::ZERO] };
        button.setButtonType(NSButtonType::MomentaryChange);
        button.setBordered(false);
        button.setFocusRingType(NSFocusRingType::None);
        button.setAlignment(NSTextAlignment::Left);
        button.setToolTip(Some(ns_string!(POWERED_BY_URL)));
        button.refresh_title();
        unsafe {
            button.setTarget(Some(button.as_ref()));
            button.setAction(Some(sel!(openLink:)));
        }
        button
    }

    fn refresh_title(&self) {
        let title = build_link_title(self.ivars().hovered.get());
        self.setAttributedTitle(&title);
    }
}

define_class!(
    #[unsafe(super(NSWindow))]
    #[thread_kind = MainThreadOnly]
    struct AboutWindow;

    impl AboutWindow {
        #[unsafe(method(cancelOperation:))]
        fn cancel_operation(&self, _sender: Option<&AnyObject>) {
            self.performClose(None);
        }
    }
);

fn make_label(
    text: &str,
    font: &NSFont,
    color: &NSColor,
    mtm: MainThreadMarker,
) -> Retained<NSTextField> {
    let string = NSString::from_str(text);
    let label = NSTextField::labelWithString(&string, mtm);
    label.setFont(Some(font));
    label.setTextColor(Some(color));
    label.setAlignment(NSTextAlignment::Center);
    label.setDrawsBackground(false);
    label.setBezeled(false);
    label.setEditable(false);
    label.setSelectable(false);
    label
}

fn load_app_icon() -> Option<Retained<NSImage>> {
    let data = NSData::with_bytes(APP_ICON_PNG);
    let image = NSImage::initWithData(NSImage::alloc(), &data)?;
    image.setSize(NSSize::new(ICON_SIZE, ICON_SIZE));
    Some(image)
}

fn build_about_window(mtm: MainThreadMarker) -> Retained<AboutWindow> {
    let style = NSWindowStyleMask::Titled
        | NSWindowStyleMask::Closable
        | NSWindowStyleMask::FullSizeContentView;
    let rect = NSRect::new(
        NSPoint::new(0.0, 0.0),
        NSSize::new(MIN_WINDOW_WIDTH, MIN_WINDOW_HEIGHT),
    );
    let window: Retained<AboutWindow> = unsafe {
        msg_send![
            AboutWindow::alloc(mtm),
            initWithContentRect: rect,
            styleMask: style,
            backing: NSBackingStoreType::Buffered,
            defer: false,
        ]
    };
    window.setTitle(ns_string!(""));
    window.setTitleVisibility(NSWindowTitleVisibility::Hidden);
    window.setTitlebarAppearsTransparent(true);
    window.setMovableByWindowBackground(true);
    window.setBackgroundColor(Some(&NSColor::controlBackgroundColor()));
    unsafe {
        window.setReleasedWhenClosed(false);
    }

    let content = NSView::initWithFrame(NSView::alloc(mtm), rect);
    let stack = NSStackView::stackViewWithViews(&NSArray::new(), mtm);
    stack.setOrientation(NSUserInterfaceLayoutOrientation::Vertical);
    stack.setAlignment(NSLayoutAttribute::CenterX);
    stack.setDistribution(NSStackViewDistribution::GravityAreas);
    stack.setSpacing(0.0);
    stack.setEdgeInsets(NSEdgeInsets {
        top: 40.0,
        left: 28.0,
        bottom: 24.0,
        right: 28.0,
    });
    stack.setTranslatesAutoresizingMaskIntoConstraints(false);

    if let Some(icon) = load_app_icon() {
        let icon_view = NSImageView::imageViewWithImage(&icon, mtm);
        icon_view.setImageScaling(NSImageScaling::ScaleProportionallyUpOrDown);
        icon_view.setTranslatesAutoresizingMaskIntoConstraints(false);
        NSLayoutConstraint::activateConstraints(&NSArray::from_retained_slice(&[
            icon_view.widthAnchor().constraintEqualToConstant(ICON_SIZE),
            icon_view.heightAnchor().constraintEqualToConstant(ICON_SIZE),
        ]));
        stack.addArrangedSubview(&icon_view);
        stack.setCustomSpacing_afterView(7.0, &icon_view);
    }

    let title_label = make_label(
        env!("BRAND_NAME"),
        &NSFont::boldSystemFontOfSize(20.0),
        &NSColor::labelColor(),
        mtm,
    );
    stack.addArrangedSubview(&title_label);
    stack.setCustomSpacing_afterView(10.0, &title_label);

    let meta_font = NSFont::systemFontOfSize(12.5);
    let meta_color = NSColor::labelColor();
    let mut last_meta_view: Option<Retained<NSView>> = None;

    if let Some(version_line) = format_version_line(env!("ABOUT_VERSION"), env!("ABOUT_COMMIT")) {
        let version_label = make_label(&version_line, &meta_font, &meta_color, mtm);
        let version_view: Retained<NSView> =
            Retained::into_super(Retained::into_super(version_label));
        stack.addArrangedSubview(&version_view);
        last_meta_view = Some(version_view);
    }

    if let Some(date_line) = format_release_date_line(env!("ABOUT_DATE")) {
        if let Some(prev) = &last_meta_view {
            stack.setCustomSpacing_afterView(4.0, prev);
        }
        let date_label = make_label(&date_line, &meta_font, &meta_color, mtm);
        let date_view: Retained<NSView> = Retained::into_super(Retained::into_super(date_label));
        stack.addArrangedSubview(&date_view);
        last_meta_view = Some(date_view);
    }

    if let Some(prev) = &last_meta_view {
        stack.setCustomSpacing_afterView(14.0, prev);
    }

    let powered_prefix = make_label(
        POWERED_BY_PREFIX,
        &NSFont::systemFontOfSize(12.0),
        &NSColor::secondaryLabelColor(),
        mtm,
    );
    powered_prefix.setAlignment(NSTextAlignment::Right);
    let powered_link = AboutLinkButton::new(mtm);

    let powered_row = NSStackView::stackViewWithViews(&NSArray::new(), mtm);
    powered_row.setOrientation(NSUserInterfaceLayoutOrientation::Horizontal);
    powered_row.setAlignment(NSLayoutAttribute::FirstBaseline);
    powered_row.setSpacing(3.5);
    powered_row.addArrangedSubview(&powered_prefix);
    powered_row.addArrangedSubview(&powered_link);
    stack.addArrangedSubview(&powered_row);

    content.addSubview(&stack);
    NSLayoutConstraint::activateConstraints(&NSArray::from_retained_slice(&[
        stack.topAnchor().constraintEqualToAnchor(&content.topAnchor()),
        stack
            .bottomAnchor()
            .constraintEqualToAnchor(&content.bottomAnchor()),
        stack
            .leadingAnchor()
            .constraintEqualToAnchor(&content.leadingAnchor()),
        stack
            .trailingAnchor()
            .constraintEqualToAnchor(&content.trailingAnchor()),
        content
            .widthAnchor()
            .constraintGreaterThanOrEqualToConstant(MIN_WINDOW_WIDTH),
        content
            .heightAnchor()
            .constraintGreaterThanOrEqualToConstant(MIN_WINDOW_HEIGHT),
    ]));

    window.setContentView(Some(&content));
    window.layoutIfNeeded();
    window.center();
    window
}

fn show_on_main_thread(mtm: MainThreadMarker) {
    ABOUT_WINDOW.with(|slot| {
        let mut guard = slot.borrow_mut();
        let window = guard.get_or_insert_with(|| build_about_window(mtm));
        window.makeKeyAndOrderFront(None);
    });
}

pub fn show(app: &AppHandle) {
    if let Some(mtm) = MainThreadMarker::new() {
        show_on_main_thread(mtm);
        return;
    }
    let _ = app.run_on_main_thread(|| {
        if let Some(mtm) = MainThreadMarker::new() {
            show_on_main_thread(mtm);
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn formats_version_line_with_optional_commit() {
        assert_eq!(
            format_version_line("v1.0-beta.2", "85695f3").as_deref(),
            Some("版本 v1.0-beta.2 · 85695f3")
        );
        assert_eq!(
            format_version_line("v1.0-beta.2", "").as_deref(),
            Some("版本 v1.0-beta.2")
        );
        assert_eq!(
            format_version_line(" ", "85695f3").as_deref(),
            Some("版本 85695f3")
        );
        assert_eq!(format_version_line("", " "), None);
    }

    #[test]
    fn formats_release_date_line_when_present() {
        assert_eq!(
            format_release_date_line("2026 年 12 月 30 日").as_deref(),
            Some("发布于 2026 年 12 月 30 日")
        );
        assert_eq!(format_release_date_line("   "), None);
    }

    #[test]
    fn powered_by_points_to_expected_github_url() {
        assert_eq!(POWERED_BY_LINK_TEXT, "ginpika");
        assert_eq!(POWERED_BY_URL, "https://github.com/ginpika");
    }
}
