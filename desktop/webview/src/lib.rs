//! Shows one web page inside another program's window, with Edge WebView2.
//!
//! The view lives on a thread of its own, because WebView2 needs a thread with
//! a message loop that nothing else blocks. The page sits in a plain child
//! window, the "host", that can be moved between parents: into the app's
//! window while the call is on screen, and into a hidden one while it isn't,
//! so the call goes on when you look at another chat.
//!
//! Kotlin calls these functions through JNA; see CallWebView.kt.

#![cfg(windows)]

mod view;

use std::ffi::c_void;
use std::ptr;

use windows::Win32::Foundation::HWND;

/// Tells the app something happened: one of the `EVENT_` codes and a text.
/// Called on the view's thread.
pub type Callback = extern "C" fn(event: i32, text: *const u16);

/// Opens `url`, out of sight until [`nectar_webview_attach`]. Returns null if
/// that failed outright; later failures arrive as `EVENT_FAILED`.
///
/// Only pages under `origin` load in the view, and only they get the
/// microphone and camera, without asking: you pressed "call" in the app.
///
/// # Safety
/// The strings are NUL-terminated UTF-16. `callback` stays valid until
/// [`nectar_webview_close`] returns.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn nectar_webview_open(
    data_dir: *const u16,
    url: *const u16,
    origin: *const u16,
    callback: Callback,
) -> *mut c_void {
    let (data_dir, url, origin) = unsafe { (text(data_dir), text(url), text(origin)) };
    match view::open(
        view::Page {
            data_dir,
            url,
            origin,
        },
        callback,
    ) {
        Some(handle) => Box::into_raw(Box::new(handle)).cast(),
        None => ptr::null_mut(),
    }
}

/// Shows the page inside `parent`, filling it.
///
/// # Safety
/// `view` is from [`nectar_webview_open`] and not closed yet.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn nectar_webview_attach(view: *mut c_void, parent: *mut c_void) {
    unsafe { handle(view) }.attach(HWND(parent));
}

/// Hides the page and takes it out of its parent, if that is still `parent`.
/// Must happen before the parent is destroyed, which would destroy the page too.
///
/// # Safety
/// `view` is from [`nectar_webview_open`] and not closed yet.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn nectar_webview_detach(view: *mut c_void, parent: *mut c_void) {
    unsafe { handle(view) }.detach(HWND(parent));
}

/// The parent moved or changed size.
///
/// # Safety
/// `view` is from [`nectar_webview_open`] and not closed yet.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn nectar_webview_layout(view: *mut c_void) {
    unsafe { handle(view) }.layout();
}

/// Closes the page. The callback isn't called after this returns.
///
/// # Safety
/// `view` is from [`nectar_webview_open`]; it's gone afterwards.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn nectar_webview_close(view: *mut c_void) {
    unsafe { Box::from_raw(view.cast::<view::Handle>()) }.close();
}

unsafe fn handle<'a>(view: *mut c_void) -> &'a view::Handle {
    unsafe { &*view.cast::<view::Handle>() }
}

unsafe fn text(from: *const u16) -> String {
    unsafe { windows::core::PCWSTR(from).to_string() }.unwrap_or_default()
}
