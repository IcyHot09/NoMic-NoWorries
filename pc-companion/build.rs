fn main() {
    println!("cargo:rerun-if-changed=assets/app_icon.ico");
    println!("cargo:rerun-if-changed=assets/tray_icon_32.rgba");
    println!("cargo:rerun-if-changed=assets/capsule_mesh.png");

    #[cfg(target_os = "windows")]
    {
        let mut res = winresource::WindowsResource::new();
        res.set_icon("assets/app_icon.ico");
        res.set("ProductName", "NoMic NoWorries PC Studio");
        res.set("FileDescription", "NoMic NoWorries — Pro Multi-Mic Wireless Audio Bridge");
        if let Err(e) = res.compile() {
            println!("cargo:warning=winresource icon embedding failed: {e}");
        }
    }
}
