//! Shows one web page inside another program's window, with Edge WebView2.
//!
//! The view lives on a thread of its own, because WebView2 needs a thread with
//! a message loop that nothing else blocks. The page sits in a plain child
//! window, the "host", that can be moved between parents: into the app's
//! window while the call is on screen, and into a hidden one while it isn't,
//! so the call goes on when you look at another chat.
//!
//! `control` is about sharing this PC's screen in a call: drawing over it and
//! letting someone else use it.
//!
//! Yes and no are 0 and not 0 here, as in C's `BOOL`, which is what JNA sends.
//!
//! Kotlin calls these functions through JNA; see CallWebView.kt
//! and ScreenControl.kt.

#![cfg(windows)]

mod control;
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

/// Hands the mouse and keyboard to the inputs that follow, within what's shared:
/// a window by its handle, or a screen by its number. `callback` hears when the
/// person at this PC stops it with the keyboard. Null if it couldn't be set up.
///
/// # Safety
/// `callback` stays valid until [`nectar_control_close`] returns.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn nectar_control_open(
    window: i32,
    id: i64,
    callback: control::Callback,
) -> *mut c_void {
    match control::Control::open(control::Target::new(window != 0, id), callback) {
        Some(control) => Box::into_raw(Box::new(control)).cast(),
        None => ptr::null_mut(),
    }
}

/// `action` 0 moves, 1 presses and 2 releases the button `a` (0 left, 1 middle,
/// 2 right), 3 turns the wheel by `a` across and `b` up. The place is a part of
/// the shared picture, from 0 to 1.
///
/// # Safety
/// `control` is from [`nectar_control_open`] and not closed yet.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn nectar_control_mouse(
    control: *mut c_void,
    action: i32,
    a: i32,
    b: i32,
    x: f64,
    y: f64,
) {
    use control::Input;
    unsafe { guest(control) }.input(match action {
        1 | 2 => Input::Press {
            button: a,
            down: action == 1,
            x,
            y,
        },
        3 => Input::Wheel {
            across: a,
            up: b,
            x,
            y,
        },
        _ => Input::Move { x, y },
    });
}

/// Presses or releases a key by its virtual key code. Key 0 lets go of
/// everything still down, mouse buttons too.
///
/// # Safety
/// `control` is from [`nectar_control_open`] and not closed yet.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn nectar_control_key(
    control: *mut c_void,
    key: i32,
    extended: i32,
    down: i32,
) {
    use control::Input;
    unsafe { guest(control) }.input(match u16::try_from(key) {
        Ok(key) if key != 0 => Input::Key {
            key,
            extended: extended != 0,
            down: down != 0,
        },
        _ => Input::LetGo,
    });
}

/// Types text.
///
/// # Safety
/// `control` is from [`nectar_control_open`] and not closed yet; `typed` is
/// NUL-terminated UTF-16.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn nectar_control_text(control: *mut c_void, typed: *const u16) {
    let typed = unsafe { text(typed) }.encode_utf16().collect();
    unsafe { guest(control) }.input(control::Input::Text(typed));
}

/// Takes the mouse and keyboard back. The callback isn't called after this returns.
///
/// # Safety
/// `control` is from [`nectar_control_open`]; it's gone afterwards.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn nectar_control_close(control: *mut c_void) {
    unsafe { Box::from_raw(control.cast::<control::Control>()) }.close();
}

/// Puts one of the app's own windows exactly over what's shared. False while
/// there's nothing to cover.
#[unsafe(no_mangle)]
pub extern "C" fn nectar_overlay_cover(overlay: *mut c_void, window: i32, id: i64) -> i32 {
    control::cover(HWND(overlay), control::Target::new(window != 0, id)).into()
}

/// Whether clicks fall through that window to what's below.
#[unsafe(no_mangle)]
pub extern "C" fn nectar_overlay_click_through(overlay: *mut c_void, on: i32) {
    control::click_through(HWND(overlay), on != 0);
}

/// Keeps one of the app's own windows out of what others see. Needs Windows 10
/// version 2004; false on older ones.
#[unsafe(no_mangle)]
pub extern "C" fn nectar_leave_out_of_capture(window: *mut c_void) -> i32 {
    control::leave_out_of_capture(HWND(window)).into()
}

/// Writes the title of a window to `into`, NUL-terminated and cut to fit `size`.
///
/// # Safety
/// `into` has room for `size` UTF-16 units.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn nectar_window_title(window: i64, into: *mut u16, size: i32) {
    let Ok(size @ 1..) = usize::try_from(size) else {
        return;
    };
    let mut title = control::title(HWND(window as isize as _));
    title.truncate(size - 1);
    title.push(0);
    unsafe { ptr::copy_nonoverlapping(title.as_ptr(), into, title.len()) };
}

unsafe fn guest<'a>(control: *mut c_void) -> &'a control::Control {
    unsafe { &*control.cast::<control::Control>() }
}

unsafe fn handle<'a>(view: *mut c_void) -> &'a view::Handle {
    unsafe { &*view.cast::<view::Handle>() }
}

unsafe fn text(from: *const u16) -> String {
    unsafe { windows::core::PCWSTR(from).to_string() }.unwrap_or_default()
}
