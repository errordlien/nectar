//! The view's thread, windows and WebView2 set-up.

use std::cell::RefCell;
use std::sync::Once;
use std::sync::mpsc;
use std::thread::{self, JoinHandle};

use webview2_com::Microsoft::Web::WebView2::Win32::*;
use webview2_com::{
    CoreWebView2EnvironmentOptions, CreateCoreWebView2ControllerCompletedHandler,
    CreateCoreWebView2EnvironmentCompletedHandler, NavigationStartingEventHandler,
    NewWindowRequestedEventHandler, PermissionRequestedEventHandler, ProcessFailedEventHandler,
    take_pwstr,
};
use windows::Win32::Foundation::{E_POINTER, HINSTANCE, HWND, LPARAM, LRESULT, RECT, WPARAM};
use windows::Win32::Graphics::Gdi::{BLACK_BRUSH, GetStockObject, HBRUSH};
use windows::Win32::System::Com::{COINIT_APARTMENTTHREADED, CoInitializeEx, CoUninitialize};
use windows::Win32::System::LibraryLoader::GetModuleHandleW;
use windows::Win32::UI::WindowsAndMessaging::*;
use windows::core::{Error, HSTRING, Interface, PCWSTR, PWSTR, Result, w};

use crate::Callback;

/// The page is loading; text: empty.
const EVENT_READY: i32 = 1;
/// The view couldn't be created; text: why.
const EVENT_FAILED: i32 = 2;
/// The page crashed for good; text: why.
const EVENT_GONE: i32 = 3;
/// A link leads out of the page; text: the address to open in the browser.
const EVENT_LINK: i32 = 4;

const MSG_ATTACH: u32 = WM_APP + 1;
const MSG_DETACH: u32 = WM_APP + 2;
const MSG_LAYOUT: u32 = WM_APP + 3;
const MSG_QUIT: u32 = WM_APP + 4;

/// Longest the app's UI waits for the view, should it ever hang.
const PATIENCE_MS: u32 = 3_000;

pub struct Page {
    pub data_dir: String,
    pub url: String,
    pub origin: String,
}

/// The app's side of a view.
pub struct Handle {
    host: isize,
    thread: JoinHandle<()>,
}

impl Handle {
    fn host(&self) -> HWND {
        HWND(self.host as _)
    }

    /// Waits until the view has dealt with it.
    fn send(&self, message: u32, parent: HWND) {
        let parent = WPARAM(parent.0 as usize);
        unsafe {
            SendMessageTimeoutW(
                self.host(),
                message,
                parent,
                LPARAM(0),
                SMTO_NORMAL,
                PATIENCE_MS,
                None,
            );
        }
    }

    pub fn attach(&self, parent: HWND) {
        self.send(MSG_ATTACH, parent);
    }

    pub fn detach(&self, parent: HWND) {
        self.send(MSG_DETACH, parent);
    }

    pub fn layout(&self) {
        // Many of these arrive while a window is being resized; no need to wait.
        let _ = unsafe { PostMessageW(Some(self.host()), MSG_LAYOUT, WPARAM(0), LPARAM(0)) };
    }

    pub fn close(self) {
        let _ = unsafe { PostMessageW(Some(self.host()), MSG_QUIT, WPARAM(0), LPARAM(0)) };
        let _ = self.thread.join();
    }
}

pub fn open(page: Page, callback: Callback) -> Option<Handle> {
    let (tell, told) = mpsc::channel();
    let thread = thread::Builder::new()
        .name("nectar-webview".into())
        .spawn(move || run(page, callback, tell))
        .ok()?;
    // The thread ends without telling if it couldn't make its windows.
    let host = told.recv().ok()?;
    Some(Handle { host, thread })
}

/// What the view's thread keeps, for the window procedure to find.
struct State {
    /// Never shown; holds the host while no app window does.
    shelf: HWND,
    controller: Option<ICoreWebView2Controller>,
    callback: Callback,
}

thread_local! {
    static STATE: RefCell<Option<State>> = const { RefCell::new(None) };
}

fn controller() -> Option<ICoreWebView2Controller> {
    // A copy, so nothing is borrowed while Windows calls back into us.
    STATE.with_borrow(|s| s.as_ref().and_then(|s| s.controller.clone()))
}

fn emit(callback: Callback, event: i32, text: &str) {
    let text: Vec<u16> = text.encode_utf16().chain([0]).collect();
    callback(event, text.as_ptr());
}

fn run(page: Page, callback: Callback, tell: mpsc::Sender<isize>) {
    unsafe {
        if CoInitializeEx(None, COINIT_APARTMENTTHREADED).is_err() {
            return;
        }
        if let Ok((shelf, host)) = windows() {
            STATE.set(Some(State {
                shelf,
                controller: None,
                callback,
            }));
            let _ = tell.send(host.0 as isize);
            if let Err(e) = create(host, page, callback) {
                emit(callback, EVENT_FAILED, &describe(&e));
            }
            let mut message = MSG::default();
            while GetMessageW(&mut message, None, 0, 0).0 > 0 {
                let _ = TranslateMessage(&message);
                DispatchMessageW(&message);
            }
            if let Some(controller) = controller() {
                let _ = controller.Close();
            }
            STATE.set(None);
            let _ = DestroyWindow(host);
            let _ = DestroyWindow(shelf);
        }
        CoUninitialize();
    }
}

fn describe(error: &Error) -> String {
    format!("{} ({:#010x})", error.message(), error.code().0)
}

unsafe fn windows() -> Result<(HWND, HWND)> {
    const CLASS: PCWSTR = w!("NectarWebView");
    static REGISTER: Once = Once::new();
    unsafe {
        let instance: HINSTANCE = GetModuleHandleW(None)?.into();
        REGISTER.call_once(|| {
            RegisterClassW(&WNDCLASSW {
                lpfnWndProc: Some(window_proc),
                hInstance: instance,
                lpszClassName: CLASS,
                hbrBackground: HBRUSH(GetStockObject(BLACK_BRUSH).0),
                ..Default::default()
            });
        });
        let window = |style, parent| {
            CreateWindowExW(
                WINDOW_EX_STYLE(0),
                CLASS,
                w!(""),
                style,
                0,
                0,
                // Something to lay the page out in until it's shown.
                1000,
                640,
                parent,
                None,
                Some(instance),
                None,
            )
        };
        let shelf = window(WS_POPUP, None)?;
        let host = window(WS_CHILD | WS_CLIPCHILDREN | WS_CLIPSIBLINGS, Some(shelf))?;
        Ok((shelf, host))
    }
}

unsafe extern "system" fn window_proc(window: HWND, message: u32, w: WPARAM, l: LPARAM) -> LRESULT {
    unsafe {
        match message {
            MSG_ATTACH => {
                if SetParent(window, Some(HWND(w.0 as _))).is_ok() {
                    fill_parent(window);
                    let _ = ShowWindow(window, SW_SHOWNA);
                    if let Some(controller) = controller() {
                        let _ = controller.SetIsVisible(true);
                    }
                }
            }
            MSG_DETACH => {
                // Shown somewhere else already: leave it there.
                if GetAncestor(window, GA_PARENT) == HWND(w.0 as _) {
                    let _ = ShowWindow(window, SW_HIDE);
                    if let Some(shelf) = STATE.with_borrow(|s| s.as_ref().map(|s| s.shelf)) {
                        let _ = SetParent(window, Some(shelf));
                    }
                    if let Some(controller) = controller() {
                        let _ = controller.SetIsVisible(false);
                    }
                }
            }
            MSG_LAYOUT => fill_parent(window),
            MSG_QUIT => PostQuitMessage(0),
            // Its parent went away and took it along; `run` clears the state
            // before it destroys the windows itself.
            WM_DESTROY => {
                if let Some(callback) = STATE.with_borrow(|s| s.as_ref().map(|s| s.callback)) {
                    emit(callback, EVENT_GONE, "The call's window was closed.");
                    PostQuitMessage(0);
                }
            }
            WM_SIZE => {
                if let Some(controller) = controller() {
                    let _ = fill(window, &controller);
                }
            }
            _ => return DefWindowProcW(window, message, w, l),
        }
        LRESULT(0)
    }
}

/// Makes the host as big as its parent; the page follows on WM_SIZE.
unsafe fn fill_parent(host: HWND) {
    unsafe {
        let mut area = RECT::default();
        if GetClientRect(GetAncestor(host, GA_PARENT), &mut area).is_ok() {
            let flags = SWP_NOZORDER | SWP_NOACTIVATE;
            let _ = SetWindowPos(host, None, 0, 0, area.right, area.bottom, flags);
        }
        // Lets the page place its menus and dialogs, such as the screen picker.
        if let Some(controller) = controller() {
            let _ = controller.NotifyParentWindowPositionChanged();
        }
    }
}

unsafe fn fill(host: HWND, controller: &ICoreWebView2Controller) -> Result<()> {
    unsafe {
        let mut area = RECT::default();
        GetClientRect(host, &mut area)?;
        controller.SetBounds(area)
    }
}

/// Starts WebView2. It finishes in the background, from the message loop.
unsafe fn create(host: HWND, page: Page, callback: Callback) -> Result<()> {
    let data_dir = HSTRING::from(&page.data_dir);
    let options = CoreWebView2EnvironmentOptions::default();
    // The call starts on its own, so it may make sound before you click in it.
    let mut arguments = String::from("--autoplay-policy=no-user-gesture-required");
    // WebView2 ignores its own variable once arguments are set here. The tests
    // use it for a pretend camera.
    if let Ok(more) = std::env::var("WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS") {
        arguments.push(' ');
        arguments.push_str(&more);
    }
    unsafe { options.set_additional_browser_arguments(arguments) };
    let options: ICoreWebView2EnvironmentOptions = options.into();

    let made_environment = CreateCoreWebView2EnvironmentCompletedHandler::create(Box::new(
        move |result, environment: Option<ICoreWebView2Environment>| {
            let started = result.and_then(|()| {
                let environment = environment.ok_or(Error::from(E_POINTER))?;
                let made_controller = CreateCoreWebView2ControllerCompletedHandler::create(
                    Box::new(move |result, controller: Option<ICoreWebView2Controller>| {
                        let shown = result.and_then(|()| {
                            let controller = controller.ok_or(Error::from(E_POINTER))?;
                            unsafe { show(host, controller, page, callback) }
                        });
                        report(shown, callback)
                    }),
                );
                unsafe { environment.CreateCoreWebView2Controller(host, &made_controller) }
            });
            report(started, callback)
        },
    ));
    unsafe {
        CreateCoreWebView2EnvironmentWithOptions(
            PCWSTR::null(),
            &data_dir,
            &options,
            &made_environment,
        )
    }
}

fn report(result: Result<()>, callback: Callback) -> Result<()> {
    if let Err(e) = &result {
        emit(callback, EVENT_FAILED, &describe(e));
    }
    result
}

unsafe fn show(
    host: HWND,
    controller: ICoreWebView2Controller,
    page: Page,
    callback: Callback,
) -> Result<()> {
    unsafe {
        // Closing overtook us: leave nothing behind.
        let kept = STATE.with_borrow_mut(|s| {
            s.as_mut()
                .map(|s| s.controller = Some(controller.clone()))
                .is_some()
        });
        if !kept {
            return controller.Close();
        }
        let view = controller.CoreWebView2()?;
        configure(&view.Settings()?)?;
        listen(&view, page.origin, callback)?;
        fill(host, &controller)?;
        controller.SetIsVisible(IsWindowVisible(host).as_bool())?;
        view.Navigate(&HSTRING::from(&page.url))?;
        emit(callback, EVENT_READY, "");
    }
    Ok(())
}

/// Turns off what makes a web page look and act like a browser.
unsafe fn configure(settings: &ICoreWebView2Settings) -> Result<()> {
    unsafe {
        settings.SetAreDefaultContextMenusEnabled(false)?;
        settings.SetAreDevToolsEnabled(false)?;
        settings.SetIsStatusBarEnabled(false)?;
        settings.SetIsZoomControlEnabled(false)?;
        // F5 would drop you out of the call.
        settings
            .cast::<ICoreWebView2Settings3>()?
            .SetAreBrowserAcceleratorKeysEnabled(false)?;
        let forms = settings.cast::<ICoreWebView2Settings4>()?;
        forms.SetIsPasswordAutosaveEnabled(false)?;
        forms.SetIsGeneralAutofillEnabled(false)
    }
}

unsafe fn listen(view: &ICoreWebView2, origin: String, callback: Callback) -> Result<()> {
    let mut token = 0;
    unsafe {
        let ours = origin.clone();
        view.add_PermissionRequested(
            &PermissionRequestedEventHandler::create(Box::new(move |_, args| {
                let Some(args) = args else { return Ok(()) };
                let uri = read(|p| args.Uri(p))?;
                let mut kind = COREWEBVIEW2_PERMISSION_KIND::default();
                args.PermissionKind(&mut kind)?;
                let needed = kind == COREWEBVIEW2_PERMISSION_KIND_MICROPHONE
                    || kind == COREWEBVIEW2_PERMISSION_KIND_CAMERA;
                args.SetState(if needed && is_under(&uri, &ours) {
                    COREWEBVIEW2_PERMISSION_STATE_ALLOW
                } else {
                    COREWEBVIEW2_PERMISSION_STATE_DENY
                })
            })),
            &mut token,
        )?;
        view.add_NavigationStarting(
            &NavigationStartingEventHandler::create(Box::new(move |_, args| {
                let Some(args) = args else { return Ok(()) };
                let uri = read(|p| args.Uri(p))?;
                if !is_under(&uri, &origin) {
                    args.SetCancel(true)?;
                    emit(callback, EVENT_LINK, &uri);
                }
                Ok(())
            })),
            &mut token,
        )?;
        view.add_NewWindowRequested(
            &NewWindowRequestedEventHandler::create(Box::new(move |_, args| {
                let Some(args) = args else { return Ok(()) };
                let uri = read(|p| args.Uri(p))?;
                args.SetHandled(true)?;
                emit(callback, EVENT_LINK, &uri);
                Ok(())
            })),
            &mut token,
        )?;
        view.add_ProcessFailed(
            &ProcessFailedEventHandler::create(Box::new(move |_, args| {
                let Some(args) = args else { return Ok(()) };
                let mut kind = COREWEBVIEW2_PROCESS_FAILED_KIND::default();
                args.ProcessFailedKind(&mut kind)?;
                // The other kinds (graphics, audio) restart by themselves.
                if kind == COREWEBVIEW2_PROCESS_FAILED_KIND_BROWSER_PROCESS_EXITED
                    || kind == COREWEBVIEW2_PROCESS_FAILED_KIND_RENDER_PROCESS_EXITED
                {
                    emit(callback, EVENT_GONE, "The call page crashed.");
                }
                Ok(())
            })),
            &mut token,
        )
    }
}

/// `origin` has no slash at the end, so check what follows it: `http://127.0.0.1:80`
/// must not match `http://127.0.0.1:8080`.
fn is_under(uri: &str, origin: &str) -> bool {
    uri.strip_prefix(origin)
        .is_some_and(|rest| rest.is_empty() || rest.starts_with('/'))
}

/// Reads a string WebView2 hands over for us to free.
fn read(from: impl FnOnce(*mut PWSTR) -> Result<()>) -> Result<String> {
    let mut text = PWSTR::null();
    from(&mut text)?;
    Ok(take_pwstr(text))
}
