//! Lets someone in a call use this PC's mouse and keyboard, after the person
//! sitting here said yes (the app takes care of that part).
//!
//! What a guest can't do, whatever arrives over the network:
//! - touch Nectar itself: not its chats, nor the window that gives control away;
//! - reach outside the window you share, if it's only a window;
//! - carry on while you use the mouse or keyboard yourself, or after you
//!   press Ctrl+Shift+F12.
//!
//! Windows adds its own limits: programs running as administrator, the lock
//! screen and "do you want to allow this app" prompts ignore made-up input.

use std::cell::RefCell;
use std::collections::BTreeSet;
use std::mem::size_of;
use std::sync::mpsc;
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use windows::Win32::Foundation::{HINSTANCE, HWND, LPARAM, LRESULT, POINT, RECT, WPARAM};
use windows::Win32::Graphics::Dwm::{DWMWA_EXTENDED_FRAME_BOUNDS, DwmGetWindowAttribute};
use windows::Win32::Graphics::Gdi::{
    DEVMODEW, DISPLAY_DEVICE_ATTACHED_TO_DESKTOP, DISPLAY_DEVICEW, ENUM_CURRENT_SETTINGS,
    ENUM_DISPLAY_SETTINGS_FLAGS, EnumDisplayDevicesW, EnumDisplaySettingsExW,
};
use windows::Win32::System::LibraryLoader::GetModuleHandleW;
use windows::Win32::System::Threading::GetCurrentProcessId;
use windows::Win32::UI::HiDpi::{
    DPI_AWARENESS_CONTEXT, DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2, SetThreadDpiAwarenessContext,
};
use windows::Win32::UI::Input::KeyboardAndMouse::*;
use windows::Win32::UI::Input::{
    GetRawInputData, HRAWINPUT, RAWINPUT, RAWINPUTDEVICE, RAWINPUTHEADER, RID_INPUT,
    RIDEV_INPUTSINK, RIDEV_REMOVE, RegisterRawInputDevices,
};
use windows::Win32::UI::WindowsAndMessaging::*;
use windows::core::{PCWSTR, Result, w};

/// You pressed Ctrl+Shift+F12.
const EVENT_STOPPED: i32 = 1;

/// After you touch your own mouse or keyboard, the guest waits this long.
const YOURS_FOR: Duration = Duration::from_millis(1_500);
const STOP_HOTKEY: i32 = 1;
const PATIENCE_MS: u32 = 1_000;

const MSG_INPUT: u32 = WM_APP + 1;
const MSG_QUIT: u32 = WM_APP + 2;

pub type Callback = extern "C" fn(event: i32);

/// What is being shared, by the numbers Chromium gives it.
#[derive(Clone, Copy)]
pub enum Target {
    Screen(u32),
    Window(isize),
}

impl Target {
    pub fn new(window: bool, id: i64) -> Self {
        if window {
            Target::Window(id as isize)
        } else {
            Target::Screen(id as u32)
        }
    }

    /// Where it is, in real pixels. None once it's gone, or while it's minimised.
    pub fn area(self) -> Option<RECT> {
        let _aware = PixelsAsTheyAre::new();
        match self {
            Target::Screen(index) => unsafe { screen_area(index) },
            Target::Window(window) => unsafe { window_area(HWND(window as _)) },
        }
    }
}

/// Real pixels, whatever scaling the calling thread works with.
struct PixelsAsTheyAre(DPI_AWARENESS_CONTEXT);

impl PixelsAsTheyAre {
    fn new() -> Self {
        Self(unsafe { SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2) })
    }
}

impl Drop for PixelsAsTheyAre {
    fn drop(&mut self) {
        unsafe { SetThreadDpiAwarenessContext(self.0) };
    }
}

/// Chromium counts screens the way EnumDisplayDevices does.
unsafe fn screen_area(index: u32) -> Option<RECT> {
    unsafe {
        let mut device = DISPLAY_DEVICEW {
            cb: size_of::<DISPLAY_DEVICEW>() as u32,
            ..Default::default()
        };
        if !EnumDisplayDevicesW(None, index, &mut device, 0).as_bool()
            || !device
                .StateFlags
                .contains(DISPLAY_DEVICE_ATTACHED_TO_DESKTOP)
        {
            return None;
        }
        let mut mode = DEVMODEW {
            dmSize: size_of::<DEVMODEW>() as u16,
            ..Default::default()
        };
        let name = PCWSTR(device.DeviceName.as_ptr());
        if !EnumDisplaySettingsExW(
            name,
            ENUM_CURRENT_SETTINGS,
            &mut mode,
            ENUM_DISPLAY_SETTINGS_FLAGS(0),
        )
        .as_bool()
        {
            return None;
        }
        let at = mode.Anonymous1.Anonymous2.dmPosition;
        Some(RECT {
            left: at.x,
            top: at.y,
            right: at.x + mode.dmPelsWidth as i32,
            bottom: at.y + mode.dmPelsHeight as i32,
        })
    }
}

/// The part of the window you can see, which is what gets shared: without the
/// invisible border Windows adds for resizing.
unsafe fn window_area(window: HWND) -> Option<RECT> {
    unsafe {
        if !IsWindow(Some(window)).as_bool() || IsIconic(window).as_bool() {
            return None;
        }
        let mut area = RECT::default();
        DwmGetWindowAttribute(
            window,
            DWMWA_EXTENDED_FRAME_BOUNDS,
            (&raw mut area).cast(),
            size_of::<RECT>() as u32,
        )
        .or_else(|_| GetWindowRect(window, &mut area))
        .ok()?;
        (area.right > area.left && area.bottom > area.top).then_some(area)
    }
}

pub enum Input {
    Move {
        x: f64,
        y: f64,
    },
    Press {
        button: i32,
        down: bool,
        x: f64,
        y: f64,
    },
    Wheel {
        across: i32,
        up: i32,
        x: f64,
        y: f64,
    },
    Key {
        key: u16,
        extended: bool,
        down: bool,
    },
    Text(Vec<u16>),
    LetGo,
}

/// The app's side of someone being in control.
pub struct Control {
    window: isize,
    thread: JoinHandle<()>,
}

impl Control {
    pub fn open(target: Target, callback: Callback) -> Option<Self> {
        let (tell, told) = mpsc::channel();
        let thread = thread::Builder::new()
            .name("nectar-control".into())
            .spawn(move || run(target, callback, tell))
            .ok()?;
        let window = told.recv().ok()?;
        Some(Self { window, thread })
    }

    /// Returns once it has been done, or left undone.
    pub fn input(&self, input: Input) {
        unsafe {
            // The input lives until the answer is in; a hung thread only ever
            // means this process is on its way out.
            let input = Box::new(Some(input));
            let at = Box::into_raw(input);
            let mut taken = 0usize;
            let answered = SendMessageTimeoutW(
                HWND(self.window as _),
                MSG_INPUT,
                WPARAM(0),
                LPARAM(at as isize),
                SMTO_NORMAL,
                PATIENCE_MS,
                Some(&mut taken),
            );
            // Left alone if the thread might still read it.
            if answered.0 != 0 {
                drop(Box::from_raw(at));
            }
        }
    }

    pub fn close(self) {
        let window = HWND(self.window as _);
        let _ = unsafe { PostMessageW(Some(window), MSG_QUIT, WPARAM(0), LPARAM(0)) };
        let _ = self.thread.join();
    }
}

struct State {
    target: Target,
    callback: Callback,
    /// Until when the mouse and keyboard are yours alone.
    yours_until: Option<Instant>,
    stopped: bool,
    /// What the guest holds down now.
    buttons: BTreeSet<i32>,
    keys: BTreeSet<(u16, bool)>,
}

thread_local! {
    static STATE: RefCell<Option<State>> = const { RefCell::new(None) };
}

fn run(target: Target, callback: Callback, tell: mpsc::Sender<isize>) {
    let _aware = PixelsAsTheyAre::new();
    unsafe {
        let Ok(window) = window() else { return };
        STATE.set(Some(State {
            target,
            callback,
            yours_until: None,
            stopped: false,
            buttons: BTreeSet::new(),
            keys: BTreeSet::new(),
        }));
        listen_to_devices(window, true);
        let modifiers = MOD_CONTROL | MOD_SHIFT | MOD_NOREPEAT;
        let _ = RegisterHotKey(Some(window), STOP_HOTKEY, modifiers, u32::from(VK_F12.0));
        let _ = tell.send(window.0 as isize);
        let mut message = MSG::default();
        while GetMessageW(&mut message, None, 0, 0).0 > 0 {
            DispatchMessageW(&message);
        }
        with_state(let_go);
        let _ = UnregisterHotKey(Some(window), STOP_HOTKEY);
        listen_to_devices(window, false);
        STATE.set(None);
        let _ = DestroyWindow(window);
    }
}

unsafe fn window() -> Result<HWND> {
    const CLASS: PCWSTR = w!("NectarControl");
    unsafe {
        let instance: HINSTANCE = GetModuleHandleW(None)?.into();
        // Fails harmlessly from the second time on.
        RegisterClassW(&WNDCLASSW {
            lpfnWndProc: Some(window_proc),
            hInstance: instance,
            lpszClassName: CLASS,
            ..Default::default()
        });
        CreateWindowExW(
            WINDOW_EX_STYLE(0),
            CLASS,
            w!(""),
            WINDOW_STYLE(0),
            0,
            0,
            0,
            0,
            Some(HWND_MESSAGE),
            None,
            Some(instance),
            None,
        )
    }
}

/// Hears of every use of a real mouse or keyboard. Made-up input comes without
/// a device, which is how the two are told apart.
unsafe fn listen_to_devices(window: HWND, on: bool) {
    const GENERIC_DESKTOP: u16 = 1;
    const MOUSE: u16 = 2;
    const KEYBOARD: u16 = 6;
    let devices = [MOUSE, KEYBOARD].map(|usage| RAWINPUTDEVICE {
        usUsagePage: GENERIC_DESKTOP,
        usUsage: usage,
        dwFlags: if on { RIDEV_INPUTSINK } else { RIDEV_REMOVE },
        hwndTarget: if on { window } else { HWND::default() },
    });
    let _ = unsafe { RegisterRawInputDevices(&devices, size_of::<RAWINPUTDEVICE>() as u32) };
}

fn with_state<R>(what: impl FnOnce(&mut State) -> R) -> Option<R> {
    STATE.with_borrow_mut(|s| s.as_mut().map(what))
}

unsafe extern "system" fn window_proc(window: HWND, message: u32, w: WPARAM, l: LPARAM) -> LRESULT {
    unsafe {
        match message {
            MSG_INPUT => {
                let input = (*(l.0 as *mut Option<Input>)).take();
                if let Some(input) = input {
                    with_state(|s| apply(s, input));
                }
                return LRESULT(1);
            }
            WM_INPUT => {
                if is_real(HRAWINPUT(l.0 as _)) {
                    with_state(|s| {
                        s.yours_until = Some(Instant::now() + YOURS_FOR);
                        // Your own key must not turn into theirs plus yours.
                        let_go(s);
                    });
                }
            }
            WM_HOTKEY => {
                let callback = with_state(|s| {
                    s.stopped = true;
                    let_go(s);
                    s.callback
                });
                if let Some(callback) = callback {
                    callback(EVENT_STOPPED);
                }
                return LRESULT(0);
            }
            MSG_QUIT => {
                PostQuitMessage(0);
                return LRESULT(0);
            }
            _ => {}
        }
        DefWindowProcW(window, message, w, l)
    }
}

unsafe fn is_real(input: HRAWINPUT) -> bool {
    let mut raw = RAWINPUT::default();
    let mut size = size_of::<RAWINPUT>() as u32;
    let read = unsafe {
        GetRawInputData(
            input,
            RID_INPUT,
            Some((&raw mut raw).cast()),
            &mut size,
            size_of::<RAWINPUTHEADER>() as u32,
        )
    };
    read != u32::MAX && !raw.header.hDevice.is_invalid()
}

fn apply(state: &mut State, input: Input) {
    let yours = state.yours_until.is_some_and(|t| Instant::now() < t);
    if state.stopped || yours {
        return;
    }
    match input {
        Input::Move { x, y } => {
            if let Some(at) = point(state, x, y) {
                // Dragging may leave the window; just moving there does no harm.
                move_to(at);
            }
        }
        Input::Press { button, down, x, y } => {
            let Some(at) = point(state, x, y) else { return };
            if down && !may_click(state, at) {
                return;
            }
            // Letting go of something that was never pressed would be odd.
            if !down && !state.buttons.remove(&button) {
                return;
            }
            move_to(at);
            if down {
                state.buttons.insert(button);
            }
            press(button, down);
        }
        Input::Wheel { across, up, x, y } => {
            let Some(at) = point(state, x, y) else { return };
            if !may_click(state, at) {
                return;
            }
            move_to(at);
            if up != 0 {
                mouse(0, 0, up, MOUSEEVENTF_WHEEL);
            }
            if across != 0 {
                mouse(0, 0, across, MOUSEEVENTF_HWHEEL);
            }
        }
        Input::Key {
            key: code,
            extended,
            down,
        } => {
            if down {
                if !may_type(state) || leads_away(state, code) {
                    return;
                }
                state.keys.insert((code, extended));
            } else if !state.keys.remove(&(code, extended)) {
                return;
            }
            key(code, extended, down);
        }
        Input::Text(text) => {
            if may_type(state) {
                for unit in text {
                    unicode(unit, true);
                    unicode(unit, false);
                }
            }
        }
        Input::LetGo => let_go(state),
    }
}

fn let_go(state: &mut State) {
    for button in std::mem::take(&mut state.buttons) {
        press(button, false);
    }
    for (code, extended) in std::mem::take(&mut state.keys) {
        key(code, extended, false);
    }
}

fn point(state: &State, x: f64, y: f64) -> Option<POINT> {
    let area = state.target.area()?;
    let along = |part: f64, from: i32, to: i32| {
        from + ((part * f64::from(to - from)) as i32).clamp(0, to - from - 1)
    };
    Some(POINT {
        x: along(x, area.left, area.right),
        y: along(y, area.top, area.bottom),
    })
}

fn root(window: HWND) -> HWND {
    unsafe { GetAncestor(window, GA_ROOT) }
}

/// The window a dialog or picker belongs to, or the window itself.
fn owner(window: HWND) -> HWND {
    unsafe { GetAncestor(window, GA_ROOTOWNER) }
}

fn process_of(window: HWND) -> u32 {
    let mut process = 0;
    unsafe { GetWindowThreadProcessId(window, Some(&mut process)) };
    process
}

/// Nectar's own windows, the call in it included, are never a guest's to use.
fn is_ours(window: HWND) -> bool {
    let us = unsafe { GetCurrentProcessId() };
    // The browser engine's pop-ups run in a process of their own.
    process_of(root(window)) == us || process_of(owner(window)) == us
}

/// The shared window, or a menu or dialog of its own. Being the same program
/// isn't enough: a folder window and the whole taskbar are both Explorer.
fn belongs_to(target: HWND, window: HWND) -> bool {
    let thread = |window| unsafe { GetWindowThreadProcessId(window, None) };
    root(window) == target
        || owner(window) == target
        || (thread(target) != 0 && thread(root(window)) == thread(target))
}

fn may_click(state: &State, at: POINT) -> bool {
    let there = unsafe { WindowFromPoint(at) };
    if there.is_invalid() || is_ours(there) {
        return false;
    }
    let Target::Window(target) = state.target else {
        return true;
    };
    let target = HWND(target as _);
    if belongs_to(target, there) {
        return true;
    }
    // Something else covers it here on your screen, though not in the shared
    // picture. Bring the window up; if that doesn't work, don't click.
    unsafe {
        let _ = SetForegroundWindow(target);
        let there = WindowFromPoint(at);
        !is_ours(there) && belongs_to(target, there)
    }
}

fn may_type(state: &State) -> bool {
    let front = unsafe { GetForegroundWindow() };
    if front.is_invalid() || is_ours(front) {
        return false;
    }
    match state.target {
        Target::Screen(_) => true,
        Target::Window(target) => belongs_to(HWND(target as _), front),
    }
}

/// Alt+Tab and the like would leave the one window you share.
fn leads_away(state: &State, code: u16) -> bool {
    if matches!(state.target, Target::Screen(_)) {
        return false;
    }
    let holds = |codes: [VIRTUAL_KEY; 2]| {
        codes
            .iter()
            .any(|k| state.keys.iter().any(|(held, _)| *held == k.0))
    };
    let alt = holds([VK_LMENU, VK_RMENU]);
    let control = holds([VK_LCONTROL, VK_RCONTROL]);
    (code == VK_TAB.0 && alt) || (code == VK_ESCAPE.0 && (alt || control))
}

fn move_to(at: POINT) {
    let (left, top, width, height) = unsafe {
        (
            GetSystemMetrics(SM_XVIRTUALSCREEN),
            GetSystemMetrics(SM_YVIRTUALSCREEN),
            GetSystemMetrics(SM_CXVIRTUALSCREEN),
            GetSystemMetrics(SM_CYVIRTUALSCREEN),
        )
    };
    if width <= 0 || height <= 0 {
        return;
    }
    // The middle of the pixel, on Windows' scale of 65536 across all screens.
    let scale = |at: i32, from: i32, size: i32| {
        ((f64::from(at - from) + 0.5) * 65536.0 / f64::from(size)) as i32
    };
    mouse(
        scale(at.x, left, width),
        scale(at.y, top, height),
        0,
        MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK,
    );
}

/// 0 left, 1 middle, 2 right, by what they mean, not where they are.
fn press(button: i32, down: bool) {
    let swapped = unsafe { GetSystemMetrics(SM_SWAPBUTTON) } != 0;
    let button = match button {
        0 if swapped => 2,
        2 if swapped => 0,
        other => other,
    };
    mouse(
        0,
        0,
        0,
        match (button, down) {
            (0, true) => MOUSEEVENTF_LEFTDOWN,
            (0, false) => MOUSEEVENTF_LEFTUP,
            (1, true) => MOUSEEVENTF_MIDDLEDOWN,
            (1, false) => MOUSEEVENTF_MIDDLEUP,
            (_, true) => MOUSEEVENTF_RIGHTDOWN,
            (_, false) => MOUSEEVENTF_RIGHTUP,
        },
    );
}

fn mouse(dx: i32, dy: i32, data: i32, flags: MOUSE_EVENT_FLAGS) {
    send(INPUT {
        r#type: INPUT_MOUSE,
        Anonymous: INPUT_0 {
            mi: MOUSEINPUT {
                dx,
                dy,
                mouseData: data as u32,
                dwFlags: flags,
                ..Default::default()
            },
        },
    });
}

fn key(code: u16, extended: bool, down: bool) {
    let mut flags = KEYBD_EVENT_FLAGS(0);
    if extended {
        flags |= KEYEVENTF_EXTENDEDKEY;
    }
    if !down {
        flags |= KEYEVENTF_KEYUP;
    }
    // Some programs look at the scan code instead.
    let scan = unsafe { MapVirtualKeyW(u32::from(code), MAPVK_VK_TO_VSC) } as u16;
    keyboard(VIRTUAL_KEY(code), scan, flags);
}

fn unicode(unit: u16, down: bool) {
    let up = if down {
        KEYBD_EVENT_FLAGS(0)
    } else {
        KEYEVENTF_KEYUP
    };
    keyboard(VIRTUAL_KEY(0), unit, KEYEVENTF_UNICODE | up);
}

fn keyboard(code: VIRTUAL_KEY, scan: u16, flags: KEYBD_EVENT_FLAGS) {
    send(INPUT {
        r#type: INPUT_KEYBOARD,
        Anonymous: INPUT_0 {
            ki: KEYBDINPUT {
                wVk: code,
                wScan: scan,
                dwFlags: flags,
                ..Default::default()
            },
        },
    });
}

fn send(input: INPUT) {
    unsafe { SendInput(&[input], size_of::<INPUT>() as i32) };
}

/// Keeps one of the app's windows out of whatever is being shared.
pub fn leave_out_of_capture(window: HWND) -> bool {
    unsafe { SetWindowDisplayAffinity(window, WDA_EXCLUDEFROMCAPTURE) }.is_ok()
}

/// Lets clicks fall through one of the app's windows, or not any more.
pub fn click_through(window: HWND, on: bool) {
    unsafe {
        let style = GetWindowLongPtrW(window, GWL_EXSTYLE);
        // Never in the taskbar, never taking the keyboard from what's below.
        let always = (WS_EX_LAYERED | WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW).0 as isize;
        let through = WS_EX_TRANSPARENT.0 as isize;
        let new = if on {
            style | always | through
        } else {
            (style | always) & !through
        };
        if new != style {
            SetWindowLongPtrW(window, GWL_EXSTYLE, new);
        }
    }
}

/// Puts one of the app's windows exactly over what's shared.
pub fn cover(window: HWND, target: Target) -> bool {
    let Some(area) = target.area() else {
        return false;
    };
    let _aware = PixelsAsTheyAre::new();
    let mut now = RECT::default();
    unsafe {
        if GetWindowRect(window, &mut now).is_ok() && now == area {
            return true;
        }
        SetWindowPos(
            window,
            None,
            area.left,
            area.top,
            area.right - area.left,
            area.bottom - area.top,
            SWP_NOACTIVATE | SWP_NOZORDER,
        )
        .is_ok()
    }
}

/// The shared window's title.
pub fn title(window: HWND) -> Vec<u16> {
    let mut text = vec![0u16; 256];
    let length = unsafe { GetWindowTextW(window, &mut text) }.max(0) as usize;
    text.truncate(length);
    text
}
