//! Windows Registry Auto-Start manager (`HKCU\Software\Microsoft\Windows\CurrentVersion\Run`).

#[cfg(windows)]
pub fn set_start_with_windows(enable: bool, start_minimized: bool) -> Result<(), String> {
    use winreg::enums::*;
    use winreg::RegKey;

    let hkcu = RegKey::predef(HKEY_CURRENT_USER);
    let (key, _) = hkcu
        .create_subkey("Software\\Microsoft\\Windows\\CurrentVersion\\Run")
        .map_err(|e| format!("Registry open failed: {e}"))?;

    const APP_REG_NAME: &str = "NoMicNoWorriesPC";

    if enable {
        let exe = std::env::current_exe().map_err(|e| format!("Executable path error: {e}"))?;
        let cmd = if start_minimized {
            format!("\"{}\" --minimized", exe.display())
        } else {
            format!("\"{}\"", exe.display())
        };
        key.set_value(APP_REG_NAME, &cmd)
            .map_err(|e| format!("Registry write failed: {e}"))?;
    } else {
        let _ = key.delete_value(APP_REG_NAME);
    }

    Ok(())
}

#[cfg(not(windows))]
pub fn set_start_with_windows(_enable: bool, _start_minimized: bool) -> Result<(), String> {
    Ok(())
}
