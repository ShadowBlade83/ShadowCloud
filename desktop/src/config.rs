use serde::{Deserialize, Serialize};
use std::path::PathBuf;

pub const DEFAULT_DOMAINS: &[&str] = &[
    "soundcloud.com",
    "soundcloud.cloud",
    "playback.media-streaming.soundcloud.cloud",
    "api-v2.soundcloud.com",
    "api-mobile.soundcloud.com",
    "api-auth.soundcloud.com",
    "api.soundcloud.com",
    "secure.soundcloud.com",
    "a-v2.sndcdn.com",
    "a1.sndcdn.com",
    "i1.sndcdn.com",
    "cf-media.sndcdn.com",
    "cf-hls-media.sndcdn.com",
    "cf-hls-opus-media.sndcdn.com",
    "sndcdn.com",
];

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct AppConfig {
    pub dpi_enabled: bool,
    pub strategy: String,
    pub doh_enabled: bool,
    pub upstream_proxy: String,
    pub oauth_token: Option<String>,
    #[serde(default)]
    pub refresh_token: Option<String>,
    #[serde(default)]
    pub expires_at_ms: u64,
    #[serde(default)]
    pub device_id: String,
    pub cached_username: Option<String>,
    pub client_id: String,
    pub volume: f32,
    #[serde(default = "default_ui_style")]
    pub ui_style: String,
    #[serde(default)]
    pub local_likes: Vec<crate::soundcloud::Track>,
}

fn default_ui_style() -> String {
    "material".into()
}

impl Default for AppConfig {
    fn default() -> Self {
        Self {
            dpi_enabled: true,
            strategy: "auto".into(),
            doh_enabled: true,
            upstream_proxy: String::new(),
            oauth_token: None,
            refresh_token: None,
            expires_at_ms: 0,
            device_id: uuid::Uuid::new_v4().to_string(),
            cached_username: None,
            client_id: "SSdQ80vM8nLPhbDBylHl2JFK6ElhBr9B".into(),
            volume: 0.85,
            ui_style: default_ui_style(),
            local_likes: Vec::new(),
        }
    }
}

impl AppConfig {
    pub fn path() -> PathBuf {
        let base = dirs::config_dir().unwrap_or_else(|| PathBuf::from("."));
        let dir = base.join("ShadowCloud");
        let _ = std::fs::create_dir_all(&dir);
        dir.join("config.json")
    }

    pub fn load() -> Self {
        let path = Self::path();
        std::fs::read_to_string(&path)
            .ok()
            .and_then(|s| serde_json::from_str(&s).ok())
            .unwrap_or_default()
    }

    pub fn save(&self) {
        if let Ok(json) = serde_json::to_string_pretty(self) {
            let _ = std::fs::write(Self::path(), json);
        }
    }
}
