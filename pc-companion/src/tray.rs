//! Native Windows System Tray (Status Bar) + Win32 Window Hide/Show manager.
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
    let open_item = MenuItem::new("Open NoMic NoWorries", true, None);
    let mute_item = MenuItem::new("Toggle Mute Mic", true, None);
    let sep = PredefinedMenuItem::separator();
    let quit_item = MenuItem::new("Quit", true, None);

    let _ = menu.append(&open_item);
    let _ = menu.append(&mute_item);
    let _ = menu.append(&sep);
    let _ = menu.append(&quit_item);

    let icon = build_procedural_mic_icon();
    let _tray = match TrayIconBuilder::new()
        .with_menu(Box::new(menu))
        .with_tooltip("NoMic NoWorries — PC Studio")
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

        // Pump Win32 tray window messages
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
fn build_procedural_mic_icon() -> tray_icon::Icon {
    // Crisp 32x32 Mint-on-Obsidian studio condenser capsule icon (zero external asset files!)
    const SIZE: usize = 32;
    let mut rgba = vec![0u8; SIZE * SIZE * 4];
    for y in 0..SIZE {
        for x in 0..SIZE {
            let dx = x as f32 - 15.5;
            let dy = y as f32 - 15.5;
            let dist = (dx * dx + dy * dy).sqrt();

            let (r, g, b, a) = if dist > 15.2 {
                (0, 0, 0, 0)
            } else if dist > 13.6 {
                // Emerald ring border (#22E58B)
                (0x22, 0xE5, 0x8B, 0xFF)
            } else {
                // Inner obsidian circle + studio mic silhouette
                let in_capsule = dx.abs() <= 4.0 && y >= 7 && y <= 18;
                let in_arc = dist >= 5.8 && dist <= 7.4 && y >= 14 && y <= 22;
                let in_stem = dx.abs() <= 1.2 && y >= 21 && y <= 25;
                let in_base = dx.abs() <= 4.5 && y >= 25 && y <= 26;
                if in_capsule || in_arc || in_stem || in_base {
                    (0x22, 0xE5, 0x8B, 0xFF)
                } else {
                    (0x0D, 0x11, 0x17, 0xFF)
                }
            };

            let i = (y * SIZE + x) * 4;
            rgba[i] = r;
            rgba[i + 1] = g;
            rgba[i + 2] = b;
            rgba[i + 3] = a;
        }
    }
    tray_icon::Icon::from_rgba(rgba, SIZE as u32, SIZE as u32).expect("valid procedural tray icon")
}

#[cfg(windows)]
fn to_wide_null(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}
