use base64::engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD};
use base64::Engine;
use rand::RngCore;
use reqwest::Client;
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

pub const AUTH_API: &str = "https://api-auth.soundcloud.com";
pub const MOBILE_API: &str = "https://api-mobile.soundcloud.com";
pub const AUTH_WEB: &str = "https://secure.soundcloud.com/web-auth";
pub const ANDROID_CLIENT_ID: &str = "SSdQ80vM8nLPhbDBylHl2JFK6ElhBr9B";
pub const ANDROID_APP_ID: u32 = 384050;
pub const REDIRECT_URI: &str = "sc://auth";

const OBFUSCATED_CLIENT_SECRET: &str = "Pg0bIiANHi88RxlgQWAnFAcyAR4kMgYlMGMYL20eMGs=";
const OBFUSCATOR_KEY: &str = "VkIjYfvMq2U4v0IdSD1vtjuncSVbXnhZtOloUMiR773TMhx1yeYhN8YLnkrx";

#[derive(Clone, Debug)]
pub struct PkcePair {
    pub verifier: String,
    pub challenge: String,
}

#[derive(Clone, Debug)]
pub struct TokenPair {
    pub access_token: String,
    pub refresh_token: Option<String>,
    pub expires_at_ms: u64,
}

fn deobfuscate_secret() -> String {
    let raw = STANDARD.decode(OBFUSCATED_CLIENT_SECRET).unwrap_or_default();
    let decoded = String::from_utf8_lossy(&raw);
    decoded
        .chars()
        .zip(OBFUSCATOR_KEY.chars())
        .map(|(a, b)| ((a as u8) ^ (b as u8)) as char)
        .collect()
}

fn auth_signature_header(client_id: &str, secret: &str) -> String {
    let mut hasher = Sha256::new();
    hasher.update(format!("{client_id}:{secret}").as_bytes());
    URL_SAFE_NO_PAD.encode(hasher.finalize())
}

pub fn generate_pkce_pair() -> PkcePair {
    let mut bytes = [0u8; 32];
    rand::thread_rng().fill_bytes(&mut bytes);
    let verifier = URL_SAFE_NO_PAD.encode(bytes);
    let mut hasher = Sha256::new();
    hasher.update(verifier.as_bytes());
    let challenge = URL_SAFE_NO_PAD.encode(hasher.finalize());
    PkcePair { verifier, challenge }
}

fn url_encode(s: &str) -> String {
    let mut out = String::with_capacity(s.len() * 2);
    for b in s.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

pub fn build_pkce_auth_url(code_challenge: &str, device_id: &str, locale: &str) -> String {
    format!(
        "{AUTH_WEB}?client_id={}&app_id={ANDROID_APP_ID}&device_id={}&start_view=sign_in&redirect_uri={}&response_type=code&code_challenge={}&code_challenge_method=S256&ui_evo=true&stand_alone=true&tracking=local&show_confirmation=true&theme=dark&locale={}",
        url_encode(ANDROID_CLIENT_ID),
        url_encode(device_id),
        url_encode(REDIRECT_URI),
        url_encode(code_challenge),
        url_encode(locale),
    )
}

/// Extracts `code` from either a full `sc://auth?code=...` URL or a bare code string.
pub fn extract_auth_code(input: &str) -> Option<String> {
    let trimmed = input.trim();
    if trimmed.is_empty() {
        return None;
    }
    if let Some(idx) = trimmed.find("code=") {
        let rest = &trimmed[idx + 5..];
        let code = rest.split('&').next().unwrap_or(rest).trim();
        if !code.is_empty() {
            return Some(code.to_owned());
        }
    }
    if !trimmed.contains(' ') && !trimmed.contains(':') && trimmed.len() >= 8 {
        return Some(trimmed.to_owned());
    }
    None
}

fn build_http(proxy_url: Option<&str>) -> Result<Client, String> {
    let mut b = Client::builder()
        .connect_timeout(Duration::from_secs(12))
        .timeout(Duration::from_secs(20));
    if let Some(p) = proxy_url.filter(|s| !s.trim().is_empty()) {
        b = b.proxy(reqwest::Proxy::all(p).map_err(|e| e.to_string())?);
    } else {
        b = b.no_proxy();
    }
    b.build().map_err(|e| e.to_string())
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64
}

/// Exact Android OAuth 2.0 + PKCE code exchange (`SoundCloudClient.kt`).
pub async fn exchange_auth_code(
    code: &str,
    code_verifier: &str,
    proxy_url: Option<&str>,
) -> Result<TokenPair, String> {
    let http = build_http(proxy_url)?;
    let secret = deobfuscate_secret();
    let auth_header = auth_signature_header(ANDROID_CLIENT_ID, &secret);
    let endpoints = [
        format!("{AUTH_API}/oauth/token"),
        "https://secure.soundcloud.com/oauth/token".into(),
        format!("{MOBILE_API}/oauth/token"),
    ];
    let form = [
        ("grant_type", "authorization_code"),
        ("client_id", ANDROID_CLIENT_ID),
        ("code", code),
        ("redirect_uri", REDIRECT_URI),
        ("code_verifier", code_verifier),
    ];
    let mut last_err = String::new();
    for ep in endpoints {
        match http
            .post(&ep)
            .header("Accept-Charset", "UTF-8")
            .header("Authorization", &auth_header)
            .form(&form)
            .send()
            .await
        {
            Ok(resp) => {
                let status = resp.status();
                let raw = resp.text().await.unwrap_or_default();
                if status.is_success() {
                    let v: Value = serde_json::from_str(&raw).map_err(|e| e.to_string())?;
                    let access = v["access_token"]
                        .as_str()
                        .filter(|s| !s.is_empty())
                        .ok_or("Ответ /oauth/token не содержит access_token")?
                        .to_owned();
                    let refresh = v["refresh_token"]
                        .as_str()
                        .filter(|s| !s.is_empty())
                        .map(str::to_owned);
                    let expires_in = v["expires_in"].as_u64().unwrap_or(3600);
                    return Ok(TokenPair {
                        access_token: access,
                        refresh_token: refresh,
                        expires_at_ms: now_ms() + expires_in * 1000,
                    });
                }
                last_err = format!("HTTP {} ({ep})", status.as_u16());
            }
            Err(e) => last_err = format!("{e} ({ep})"),
        }
    }
    Err(last_err)
}

pub const OAUTH_HANDOFF_PORT: u16 = 43829;

pub fn handoff_file_path() -> std::path::PathBuf {
    std::env::temp_dir().join("shadowcloud-oauth-code.txt")
}

/// Called early in `main()`. If launched via `sc://auth?code=...`, forwards the URI
/// to the running instance (or writes it to a temp file) and returns `true` to exit.
pub fn maybe_handle_sc_callback_arg() -> bool {
    let Some(arg) = std::env::args().skip(1).find(|a| a.starts_with("sc://")) else {
        return false;
    };
    use std::io::Write;
    if let Ok(mut stream) = std::net::TcpStream::connect(("127.0.0.1", OAUTH_HANDOFF_PORT)) {
        let _ = stream.write_all(arg.as_bytes());
        let _ = stream.flush();
    } else {
        let _ = std::fs::write(handoff_file_path(), arg.as_bytes());
    }
    true
}

#[cfg(target_os = "windows")]
fn run_reg(args: &[&str]) -> Result<(), String> {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    let out = std::process::Command::new("reg")
        .args(args)
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .map_err(|e| e.to_string())?;
    if !out.status.success() {
        return Err(String::from_utf8_lossy(&out.stderr).trim().to_owned());
    }
    Ok(())
}

#[cfg(target_os = "windows")]
pub fn is_sc_scheme_registered() -> bool {
    run_reg(&["query", r"HKCU\Software\Classes\sc\shell\open\command"]).is_ok()
}

#[cfg(target_os = "windows")]
pub fn register_sc_scheme() -> Result<(), String> {
    let exe = std::env::current_exe().map_err(|e| e.to_string())?;
    let cmd_val = format!("\"{}\" \"%1\"", exe.display());
    run_reg(&["add", r"HKCU\Software\Classes\sc", "/ve", "/d", "URL:SoundCloud OAuth", "/f"])?;
    run_reg(&["add", r"HKCU\Software\Classes\sc", "/v", "URL Protocol", "/d", "", "/f"])?;
    run_reg(&[
        "add",
        r"HKCU\Software\Classes\sc\shell\open\command",
        "/ve",
        "/d",
        &cmd_val,
        "/f",
    ])
}

#[cfg(target_os = "windows")]
pub fn unregister_sc_scheme() -> Result<(), String> {
    run_reg(&["delete", r"HKCU\Software\Classes\sc", "/f"])
}

#[cfg(target_os = "linux")]
fn linux_desktop_file() -> Option<std::path::PathBuf> {
    let base = dirs::data_local_dir()?;
    Some(base.join("applications").join("shadowcloud.desktop"))
}

#[cfg(target_os = "linux")]
pub fn is_sc_scheme_registered() -> bool {
    linux_desktop_file().map(|p| p.exists()).unwrap_or(false)
}

#[cfg(target_os = "linux")]
pub fn register_sc_scheme() -> Result<(), String> {
    let exe = std::env::current_exe().map_err(|e| e.to_string())?;
    let path = linux_desktop_file().ok_or("Не найден ~/.local/share")?;
    if let Some(parent) = path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let content = format!(
        "[Desktop Entry]\nType=Application\nName=ShadowCloud\nExec=\"{}\" %u\nTerminal=false\nNoDisplay=true\nMimeType=x-scheme-handler/sc;\n",
        exe.display()
    );
    std::fs::write(&path, content).map_err(|e| e.to_string())?;
    let _ = std::process::Command::new("xdg-mime")
        .args(["default", "shadowcloud.desktop", "x-scheme-handler/sc"])
        .output();
    Ok(())
}

#[cfg(target_os = "linux")]
pub fn unregister_sc_scheme() -> Result<(), String> {
    if let Some(path) = linux_desktop_file() {
        let _ = std::fs::remove_file(path);
    }
    Ok(())
}

#[cfg(not(any(target_os = "windows", target_os = "linux")))]
pub fn is_sc_scheme_registered() -> bool {
    false
}

#[cfg(not(any(target_os = "windows", target_os = "linux")))]
pub fn register_sc_scheme() -> Result<(), String> {
    Err("На macOS для sc:// нужен .app bundle — вставьте ссылку sc://auth?code=... вручную".into())
}

#[cfg(not(any(target_os = "windows", target_os = "linux")))]
pub fn unregister_sc_scheme() -> Result<(), String> {
    Ok(())
}

pub async fn refresh_access_token(
    refresh_token: &str,
    proxy_url: Option<&str>,
) -> Result<TokenPair, String> {
    let http = build_http(proxy_url)?;
    let secret = deobfuscate_secret();
    let auth_header = auth_signature_header(ANDROID_CLIENT_ID, &secret);
    let form = [
        ("grant_type", "refresh_token"),
        ("client_id", ANDROID_CLIENT_ID),
        ("refresh_token", refresh_token),
    ];
    let resp = http
        .post(format!("{AUTH_API}/oauth/token"))
        .header("Accept-Charset", "UTF-8")
        .header("Authorization", &auth_header)
        .form(&form)
        .send()
        .await
        .map_err(|e| e.to_string())?;
    if !resp.status().is_success() {
        return Err(format!("HTTP {}", resp.status().as_u16()));
    }
    let v: Value = resp.json().await.map_err(|e| e.to_string())?;
    let access = v["access_token"]
        .as_str()
        .filter(|s| !s.is_empty())
        .ok_or("Пустой access_token")?
        .to_owned();
    let refresh = v["refresh_token"]
        .as_str()
        .filter(|s| !s.is_empty())
        .map(str::to_owned)
        .or_else(|| Some(refresh_token.to_owned()));
    let expires_in = v["expires_in"].as_u64().unwrap_or(3600);
    Ok(TokenPair {
        access_token: access,
        refresh_token: refresh,
        expires_at_ms: now_ms() + expires_in * 1000,
    })
}
