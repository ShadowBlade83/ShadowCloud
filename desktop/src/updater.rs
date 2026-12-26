use serde::{Deserialize, Serialize};
use std::path::PathBuf;
use std::time::Duration;

pub const CURRENT_VERSION: &str = match option_env!("SHADOWCLOUD_VERSION") {
    Some(v) if !v.is_empty() => v,
    _ => env!("CARGO_PKG_VERSION"),
};
const RELEASES_API: &str =
    "https://api.github.com/repos/ShadowBlade83/ShadowCloud/releases/latest";

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct UpdateInfo {
    pub version: String,
    pub tag_name: String,
    pub notes: String,
    pub download_url: String,
    pub asset_name: String,
}

#[derive(Deserialize)]
struct GhRelease {
    tag_name: String,
    #[serde(default)]
    body: String,
    #[serde(default)]
    assets: Vec<GhAsset>,
}

#[derive(Deserialize)]
struct GhAsset {
    name: String,
    browser_download_url: String,
}

/// Returns true if the app was installed via the Windows Inno Setup installer
/// (which places `installed.flag` next to the executable).
pub fn is_installer_build() -> bool {
    std::env::current_exe()
        .ok()
        .and_then(|p| p.parent().map(|d| d.join("installed.flag").exists()))
        .unwrap_or(false)
}

fn parse_semver(s: &str) -> Vec<u32> {
    s.trim()
        .trim_start_matches(['v', 'V'])
        .split('.')
        .filter_map(|p| p.chars().take_while(|c| c.is_ascii_digit()).collect::<String>().parse().ok())
        .collect()
}

pub fn is_newer(remote_tag: &str, current: &str) -> bool {
    let r = parse_semver(remote_tag);
    let c = parse_semver(current);
    let max_len = r.len().max(c.len());
    for i in 0..max_len {
        let rv = *r.get(i).unwrap_or(&0);
        let cv = *c.get(i).unwrap_or(&0);
        if rv != cv {
            return rv > cv;
        }
    }
    false
}

fn preferred_asset_names() -> Vec<&'static str> {
    if cfg!(target_os = "windows") {
        if is_installer_build() {
            vec![
                "ShadowCloud-windows-setup.exe",
                "ShadowCloud-windows-portable.exe",
                "ShadowCloud-windows-x64.exe",
            ]
        } else {
            vec![
                "ShadowCloud-windows-portable.exe",
                "ShadowCloud-windows-x64.exe",
                "ShadowCloud-windows-setup.exe",
            ]
        }
    } else if cfg!(target_os = "macos") {
        vec!["ShadowCloud-macos-arm64"]
    } else {
        vec!["ShadowCloud-linux-x64"]
    }
}

pub async fn check_for_update() -> Result<Option<UpdateInfo>, String> {
    let http = reqwest::Client::builder()
        .user_agent("ShadowCloud-Updater/1.0")
        .timeout(Duration::from_secs(12))
        .build()
        .map_err(|e| e.to_string())?;

    let resp = http
        .get(RELEASES_API)
        .send()
        .await
        .map_err(|e| e.to_string())?;
    if !resp.status().is_success() {
        return Err(format!("GitHub API HTTP {}", resp.status().as_u16()));
    }
    let rel: GhRelease = resp.json().await.map_err(|e| e.to_string())?;
    if !is_newer(&rel.tag_name, CURRENT_VERSION) {
        return Ok(None);
    }

    let wanted = preferred_asset_names();
    let asset = wanted
        .iter()
        .find_map(|name| rel.assets.iter().find(|a| a.name.eq_ignore_ascii_case(name)));
    let Some(asset) = asset else {
        return Ok(None);
    };

    Ok(Some(UpdateInfo {
        version: rel.tag_name.trim_start_matches(['v', 'V']).to_owned(),
        tag_name: rel.tag_name,
        notes: rel.body,
        download_url: asset.browser_download_url.clone(),
        asset_name: asset.name.clone(),
    }))
}

pub async fn download_and_launch_update<F>(info: &UpdateInfo, mut on_progress: F) -> Result<PathBuf, String>
where
    F: FnMut(u64, u64),
{
    let http = reqwest::Client::builder()
        .user_agent("ShadowCloud-Updater/1.0")
        .timeout(Duration::from_secs(180))
        .build()
        .map_err(|e| e.to_string())?;

    let mut resp = http
        .get(&info.download_url)
        .send()
        .await
        .map_err(|e| e.to_string())?;
    if !resp.status().is_success() {
        return Err(format!("Download HTTP {}", resp.status().as_u16()));
    }
    let total = resp.content_length().unwrap_or(0);
    on_progress(0, total);
    let mut bytes: Vec<u8> = Vec::with_capacity(if total > 0 { total as usize } else { 8 * 1024 * 1024 });
    while let Some(chunk) = resp.chunk().await.map_err(|e| e.to_string())? {
        bytes.extend_from_slice(&chunk);
        on_progress(bytes.len() as u64, total);
    }
    if bytes.len() < 100_000 {
        return Err("Скачанный файл повреждён или слишком мал".into());
    }

    let dest = std::env::temp_dir().join(&info.asset_name);
    std::fs::write(&dest, &bytes).map_err(|e| e.to_string())?;

    #[cfg(target_os = "windows")]
    {
        if info.asset_name.to_lowercase().contains("setup") {
            let _ = std::process::Command::new(&dest)
                .args(["/SILENT", "/CLOSEAPPLICATIONS", "/RESTARTAPPLICATIONS"])
                .spawn()
                .map_err(|e| e.to_string())?;
        } else {
            // Portable self-replace after exit
            let cur = std::env::current_exe().map_err(|e| e.to_string())?;
            let script = format!(
                "Start-Sleep -Milliseconds 900; Copy-Item -Force '{}' '{}'; Start-Process '{}'",
                dest.display(),
                cur.display(),
                cur.display()
            );
            let _ = std::process::Command::new("powershell")
                .args(["-NoProfile", "-WindowStyle", "Hidden", "-Command", &script])
                .spawn()
                .map_err(|e| e.to_string())?;
        }
    }

    #[cfg(not(target_os = "windows"))]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(&dest, std::fs::Permissions::from_mode(0o755));
        let _ = std::process::Command::new(&dest).spawn();
    }

    Ok(dest)
}
