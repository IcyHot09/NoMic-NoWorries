//! Native Windows System Tray (Status Bar) + Win32 Window Hide/Show + Window Icon manager.
//! Runs its own tiny Win32 message pump on a background thread so GPUI stays 100% decoupled.

use std::sync::atomic::{AtomicBool, Ordering};

pub static SHOW_WINDOW_REQ: AtomicBool = AtomicBool::new(false);
pub static TOGGLE_MUTE_REQ: AtomicBool = AtomicBool::new(false);
pub static QUIT_APP_REQ: AtomicBool = AtomicBool::new(false);

pub fn spawn_system_tray(window_title: &'static str) {
    #[cfg(windows)]
    {
        std::thread::Builder::new()
            .name("NoMic-Win32-Tray".to_string())
            .spawn(move || {
                run_windows_tray_loop(window_title);
            })
            .ok();
    }
    #[cfg(not(windows))]
    {
        let _ = window_title;
    }
}

/// Applies the embedded PE executable icon (`assets/app_icon.ico`) directly to the GPUI Win32
/// window titlebar & taskbar button so Windows Explorer, Taskbar, Alt+Tab, and Tray all match.
#[cfg(windows)]
pub fn apply_window_icon(window_title: &str) {
    use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        FindWindowW, LoadImageW, SendMessageW, ICON_BIG, ICON_SMALL, IMAGE_ICON, LR_DEFAULTSIZE,
        LR_SHARED, WM_SETICON,
    };

    let wide = to_wide_null(window_title);
    unsafe {
        let hwnd = FindWindowW(std::ptr::null(), wide.as_ptr());
        if hwnd.is_null() {
            return;
        }
        let hinst = GetModuleHandleW(std::ptr::null());
        // winresource registers the primary application icon under resource ordinal #1
        let res_id = 1usize as *const u16;
        let big = LoadImageW(hinst, res_id, IMAGE_ICON, 48, 48, LR_SHARED);
        let small = LoadImageW(hinst, res_id, IMAGE_ICON, 16, 16, LR_SHARED);
        let fallback = LoadImageW(hinst, res_id, IMAGE_ICON, 0, 0, LR_DEFAULTSIZE | LR_SHARED);
        if !big.is_null() {
            SendMessageW(hwnd, WM_SETICON, ICON_BIG as usize, big as isize);
        } else if !fallback.is_null() {
            SendMessageW(hwnd, WM_SETICON, ICON_BIG as usize, fallback as isize);
        }
        if !small.is_null() {
            SendMessageW(hwnd, WM_SETICON, ICON_SMALL as usize, small as isize);
        } else if !fallback.is_null() {
            SendMessageW(hwnd, WM_SETICON, ICON_SMALL as usize, fallback as isize);
        }
    }
}

#[cfg(not(windows))]
pub fn apply_window_icon(_window_title: &str) {}

#[cfg(windows)]
pub fn hide_main_window(window_title: &str) {
    use windows_sys::Win32::UI::WindowsAndMessaging::{FindWindowW, ShowWindow, SW_HIDE};
    let wide = to_wide_null(window_title);
    unsafe {
        let hwnd = FindWindowW(std::ptr::null(), wide.as_ptr());
        if !hwnd.is_null() {
            ShowWindow(hwnd, SW_HIDE);
        }
    }
}

#[cfg(windows)]
pub fn show_main_window(window_title: &str) {
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        FindWindowW, SetForegroundWindow, ShowWindow, SW_RESTORE, SW_SHOW,
    };
    let wide = to_wide_null(window_title);
    unsafe {
        let hwnd = FindWindowW(std::ptr::null(), wide.as_ptr());
        if !hwnd.is_null() {
            ShowWindow(hwnd, SW_SHOW);
            ShowWindow(hwnd, SW_RESTORE);
            SetForegroundWindow(hwnd);
        }
    }
}

#[cfg(not(windows))]
pub fn hide_main_window(_window_title: &str) {}

#[cfg(not(windows))]
pub fn show_main_window(_window_title: &str) {}

#[cfg(windows)]
fn run_windows_tray_loop(window_title: &'static str) {
    use tray_icon::menu::{Menu, MenuEvent, MenuItem, PredefinedMenuItem};
    use tray_icon::{MouseButton, TrayIconBuilder, TrayIconEvent};
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        DispatchMessageW, PeekMessageW, TranslateMessage, MSG, PM_REMOVE,
    };

    let menu = Menu::new();
    let open_item = MenuItem::new("Open NoMic", true, None);
    let mute_item = MenuItem::new("Mute / Unmute", true, None);
    let sep = PredefinedMenuItem::separator();
    let quit_item = MenuItem::new("Quit", true, None);

    let _ = menu.append(&open_item);
    let _ = menu.append(&mute_item);
    let _ = menu.append(&sep);
    let _ = menu.append(&quit_item);

    let icon = build_embedded_mic_tray_icon();
    let _tray = match TrayIconBuilder::new()
        .with_menu(Box::new(menu))
        .with_tooltip("NoMic NoWorries")
        .with_icon(icon)
        .build()
    {
        Ok(t) => t,
        Err(_) => return,
    };

    let open_id = open_item.id().clone();
    let mute_id = mute_item.id().clone();
    let quit_id = quit_item.id().clone();

    let mut msg: MSG = unsafe { std::mem::zeroed() };
    loop {
        if QUIT_APP_REQ.load(Ordering::Relaxed) {
            break;
        }

        unsafe {
            while PeekMessageW(&mut msg, std::ptr::null_mut(), 0, 0, PM_REMOVE) != 0 {
                TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }
        }

        while let Ok(ev) = TrayIconEvent::receiver().try_recv() {
            match ev {
                TrayIconEvent::DoubleClick {
                    button: MouseButton::Left,
                    ..
                }
                | TrayIconEvent::Click {
                    button: MouseButton::Left,
                    ..
                } => {
                    show_main_window(window_title);
                    SHOW_WINDOW_REQ.store(true, Ordering::Relaxed);
                }
                _ => {}
            }
        }

        while let Ok(ev) = MenuEvent::receiver().try_recv() {
            if ev.id == open_id {
                show_main_window(window_title);
                SHOW_WINDOW_REQ.store(true, Ordering::Relaxed);
            } else if ev.id == mute_id {
                TOGGLE_MUTE_REQ.store(true, Ordering::Relaxed);
            } else if ev.id == quit_id {
                QUIT_APP_REQ.store(true, Ordering::Relaxed);
                break;
            }
        }

        std::thread::sleep(std::time::Duration::from_millis(25));
    }
}

#[cfg(windows)]
fn build_embedded_mic_tray_icon() -> tray_icon::Icon {
    // High-craft 32x32 rounded studio condenser mic icon matching the Android launcher icon 1:1
    const RAW_RGBA: &[u8] = include_bytes!("../assets/tray_icon_32.rgba");
    tray_icon::Icon::from_rgba(RAW_RGBA.to_vec(), 32, 32).expect("valid embedded 32x32 tray icon")
}

#[cfg(windows)]
fn to_wide_null(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}
