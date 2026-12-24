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
pub struct DownloadedTrack {
    pub track: crate::soundcloud::Track,
    pub path: String,
    pub extension: String,
}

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
    #[serde(default)]
    pub local_likes: Vec<crate::soundcloud::Track>,
    #[serde(default)]
    pub downloads: Vec<DownloadedTrack>,
    #[serde(default = "default_language")]
    pub language: String,
}

fn default_language() -> String {
    "system".into()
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
            local_likes: Vec::new(),
            downloads: Vec::new(),
            language: default_language(),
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

    pub fn downloads_dir() -> PathBuf {
        let base = dirs::audio_dir()
            .or_else(dirs::home_dir)
            .unwrap_or_else(|| PathBuf::from("."));
        let dir = base.join("ShadowCloud");
        let _ = std::fs::create_dir_all(&dir);
        dir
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
