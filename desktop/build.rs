fn main() {
    println!("cargo:rerun-if-env-changed=SHADOWCLOUD_VERSION");
    #[cfg(target_os = "windows")]
    {
        if std::path::Path::new("installer/ShadowCloud.ico").exists() {
            let mut res = winresource::WindowsResource::new();
            res.set_icon("installer/ShadowCloud.ico");
            res.set("ProductName", "ShadowCloud");
            res.set("FileDescription", "ShadowCloud — SoundCloud Desktop Client");
            let _ = res.compile();
        }
    }
}
