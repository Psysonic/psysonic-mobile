//! The phone layout's tab bar and mini player in the system's Liquid Glass (iOS 26 and
//! later). They are UIKit views over the web view, in Swift (`src-tauri/ios/bars/`); this
//! module only carries messages:
//!
//! - `bars:state` (web → native): what the bars show, whether they are folded or hidden, and
//!   the floating buttons of the page with their places,
//! - `bars:progress` (web → native): the playing position, 0 to 1,
//! - `bars:shown` (native → web): whether the native bars are on screen, and which of the
//!   buttons. What it does not name stays web: below iOS 26, or when anything here is missing.
//!   Also where the tabs lie,
//! - `bars:action` (native → web): a tap; the web layer runs what its own button runs.

use std::ffi::{c_char, CStr};
use std::sync::OnceLock;

use objc2::msg_send;
use objc2::runtime::AnyClass;
use objc2_foundation::NSString;
use tauri::webview::PageLoadEvent;
use tauri::{AppHandle, Emitter, Listener};

/// `GlassBars.swift` in the app target. Looked up at run time: the library is also linked as
/// a `cdylib`, where the app's Swift code is missing.
const BARS: &CStr = c"PsysonicGlassBars";

static APP: OnceLock<AppHandle> = OnceLock::new();

pub(crate) fn listen(app: &AppHandle) {
    if APP.set(app.clone()).is_err() {
        return;
    }
    // A page that starts to load shows its own bars until it asks for these again.
    let page_loads = tauri::plugin::Builder::<tauri::Wry, ()>::new("psysonic-bars-page")
        .on_page_load(|_, payload| {
            if payload.event() == PageLoadEvent::Started {
                hide();
            }
        })
        .build();
    if let Err(error) = app.plugin(page_loads) {
        crate::app_eprintln!("[bars] page load watch not added: {error}");
    }

    app.listen_any("bars:state", |event| {
        let Some(bars) = AnyClass::get(BARS) else {
            crate::app_eprintln!("[bars] PsysonicGlassBars missing");
            return;
        };
        let state = NSString::from_str(event.payload());
        // SAFETY: `@objc(apply:) static func apply(_: String)`, from any thread.
        let () = unsafe { msg_send![bars, apply: &*state] };
    });

    app.listen_any("bars:progress", |event| {
        let Ok(value) = event.payload().trim().parse::<f64>() else {
            return;
        };
        if let Some(bars) = AnyClass::get(BARS) {
            // SAFETY: `@objc static func setProgress(_: Double)`, from any thread.
            let () = unsafe { msg_send![bars, setProgress: value] };
        }
    });
}

fn hide() {
    if let Some(bars) = AnyClass::get(BARS) {
        // SAFETY: `@objc static func hide()`, from any thread.
        let () = unsafe { msg_send![bars, hide] };
    }
}

/// The answer to a `bars:state` (`GlassBars.swift`), on the main thread: the bars, and the ids
/// of the buttons on screen, separated by commas; `tabs` has the left edge and the width of
/// each tab in turn.
///
/// # Safety
/// Both strings are null or NUL-terminated UTF-8 that stays valid for the call.
#[no_mangle]
pub unsafe extern "C" fn psysonic_bars_shown(
    bars: bool,
    controls: *const c_char,
    tabs: *const c_char,
) {
    let text = |list: *const c_char| {
        if list.is_null() {
            String::new()
        } else {
            CStr::from_ptr(list).to_string_lossy().into_owned()
        }
    };
    let ids = text(controls);
    let controls: Vec<&str> = ids.split(',').filter(|id| !id.is_empty()).collect();
    let tabs: Vec<f64> = text(tabs)
        .split(',')
        .filter_map(|n| n.parse().ok())
        .collect();
    if let Some(app) = APP.get() {
        let _ = app.emit(
            "bars:shown",
            serde_json::json!({ "bars": bars, "controls": controls, "tabs": tabs }),
        );
    }
}

/// A native bar was tapped (`GlassBars.swift`).
///
/// # Safety
/// `action` is null or a NUL-terminated UTF-8 string that stays valid for the call.
#[no_mangle]
pub unsafe extern "C" fn psysonic_bars_action(action: *const c_char) {
    if action.is_null() {
        return;
    }
    let action = CStr::from_ptr(action).to_string_lossy().into_owned();
    if let Some(app) = APP.get() {
        let _ = app.emit("bars:action", action);
    }
}
