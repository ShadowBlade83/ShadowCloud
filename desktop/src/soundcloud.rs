use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::time::Duration;

const API: &str = "https://api-v2.soundcloud.com";
const MOBILE_API: &str = "https://api-mobile.soundcloud.com";
const AGENT: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Transcoding {
    pub url: String,
    pub protocol: String,
    pub mime: String,
    pub preset: String,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Track {
    pub id: u64,
    pub title: String,
    pub artist: String,
    pub duration_ms: u64,
    pub artwork_url: Option<String>,
    pub authorization: String,
    pub transcodings: Vec<Transcoding>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Playlist {
    pub id: u64,
    pub title: String,
    pub artist: String,
    pub track_count: usize,
    pub artwork_url: Option<String>,
    pub urn: String,
}

#[derive(Clone)]
pub struct SoundCloudClient {
    pub client_id: String,
    pub oauth_token: Option<String>,
    pub proxy_url: Option<String>,
}

impl SoundCloudClient {
    pub fn new(client_id: String, oauth_token: Option<String>, proxy_url: Option<String>) -> Self {
        Self {
            client_id,
            oauth_token,
            proxy_url,
        }
    }

    fn build_http(&self, timeout_sec: u64) -> Result<reqwest::Client, String> {
        let mut b = reqwest::Client::builder()
            .user_agent(AGENT)
            .connect_timeout(Duration::from_secs(12))
            .timeout(Duration::from_secs(timeout_sec));
        if let Some(p) = self.proxy_url.as_deref().filter(|s| !s.trim().is_empty()) {
            b = b.proxy(reqwest::Proxy::all(p).map_err(|e| e.to_string())?);
        } else {
            b = b.no_proxy();
        }
        b.build().map_err(|e| e.to_string())
    }

    pub async fn get_json(&self, url: &str, params: &[(&str, &str)], auth: bool) -> Result<Value, String> {
        let http = self.build_http(20)?;
        let mut req = http
            .get(url)
            .query(&[("client_id", self.client_id.as_str())])
            .query(params);
        if let Some(tok) = self.oauth_token.as_deref().filter(|_| auth || self.oauth_token.is_some()) {
            req = req.header("Authorization", format!("OAuth {tok}"));
        }
        let resp = req.send().await.map_err(|e| e.to_string())?;
        if !resp.status().is_success() {
            return Err(format!("HTTP {}", resp.status().as_u16()));
        }
        resp.json::<Value>().await.map_err(|e| e.to_string())
    }

    pub async fn get_me(&self) -> Result<(u64, String), String> {
        let v = self.get_json(&format!("{API}/me"), &[], true).await?;
        let id = v["id"].as_u64().ok_or("Токен отклонён")?;
        let name = v["username"].as_str().unwrap_or("User").to_owned();
        Ok((id, name))
    }

    pub async fn charts(&self, genre: &str, limit: usize) -> Result<Vec<Track>, String> {
        let lim = limit.to_string();
        if genre == "all-music" {
            let v = self
                .get_json(
                    &format!("{API}/charts"),
                    &[("kind", "trending"), ("genre", "soundcloud:genres:all-music"), ("limit", &lim)],
                    false,
                )
                .await?;
            let items: Vec<Value> = v["collection"]
                .as_array()
                .into_iter()
                .flatten()
                .map(|item| if item["track"].is_object() { item["track"].clone() } else { item.clone() })
                .collect();
            return Ok(self.parse_tracks(&items));
        }
        let v = self
            .get_json(
                &format!("{API}/search/tracks"),
                &[("q", genre), ("filter.genre_or_tag", genre), ("filter.created_at", "last_week"), ("limit", &lim)],
                false,
            )
            .await?;
        let items: Vec<Value> = v["collection"].as_array().cloned().unwrap_or_default();
        Ok(self.parse_tracks(&items))
    }

    pub async fn search_tracks(&self, query: &str, limit: usize) -> Result<Vec<Track>, String> {
        let lim = limit.to_string();
        let v = self
            .get_json(&format!("{API}/search/tracks"), &[("q", query), ("limit", &lim)], false)
            .await?;
        let items: Vec<Value> = v["collection"].as_array().cloned().unwrap_or_default();
        Ok(self.parse_tracks(&items))
    }

    pub async fn unlike_track(&self, track_id: u64) -> Result<(), String> {
        let tok = self.oauth_token.as_deref().ok_or("Требуется вход")?;
        let http = self.build_http(15)?;
        let body = json!({ "likes": [{ "target_urn": format!("soundcloud:tracks:{track_id}") }] });
        let resp = http
            .post(format!("{MOBILE_API}/likes/tracks/delete"))
            .header("Authorization", format!("OAuth {tok}"))
            .header("Content-Type", "application/json")
            .json(&body)
            .send()
            .await
            .map_err(|e| e.to_string())?;
        if resp.status().is_success() {
            Ok(())
        } else {
            Err(format!("HTTP {}", resp.status().as_u16()))
        }
    }

    pub async fn stream_feed(&self, limit: usize) -> Result<Vec<Track>, String> {
        let lim = limit.to_string();
        let v = self
            .get_json(&format!("{API}/stream"), &[("limit", &lim)], true)
            .await?;
        let items: Vec<Value> = v["collection"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|item| {
                let t = &item["track"];
                if t.is_object() {
                    Some(t.clone())
                } else {
                    None
                }
            })
            .collect();
        Ok(self.parse_tracks(&items))
    }

    pub async fn related(&self, track_id: u64, limit: usize) -> Result<Vec<Track>, String> {
        let lim = limit.to_string();
        let v = self
            .get_json(&format!("{API}/tracks/{track_id}/related"), &[("limit", &lim)], false)
            .await?;
        let items: Vec<Value> = v["collection"].as_array().cloned().unwrap_or_default();
        Ok(self.parse_tracks(&items))
    }

    pub async fn liked_tracks(&self, limit: usize) -> Result<Vec<Track>, String> {
        let (uid, _) = self.get_me().await?;
        let lim = limit.to_string();
        let v = self
            .get_json(&format!("{API}/users/{uid}/track_likes"), &[("limit", &lim)], true)
            .await?;
        let items: Vec<Value> = v["collection"]
            .as_array()
            .into_iter()
            .flatten()
            .map(|x| x["track"].clone())
            .collect();
        Ok(self.parse_tracks(&items))
    }

    pub async fn my_playlists(&self, limit: usize) -> Result<Vec<Playlist>, String> {
        let (uid, _) = self.get_me().await?;
        let lim = limit.to_string();
        let v = self
            .get_json(&format!("{API}/users/{uid}/playlists/liked_and_owned"), &[("limit", &lim)], true)
            .await?;
        Ok(v["collection"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|item| {
                let p = if item["playlist"].is_object() { &item["playlist"] } else { item };
                let id = p["id"].as_u64()?;
                let artwork_url = p["artwork_url"]
                    .as_str()
                    .or_else(|| p["calculated_artwork_url"].as_str())
                    .or_else(|| p["user"]["avatar_url"].as_str())
                    .map(upscale_artwork);
                Some(Playlist {
                    id,
                    title: p["title"].as_str().unwrap_or("Playlist").to_owned(),
                    artist: p["user"]["username"].as_str().unwrap_or("Unknown").to_owned(),
                    track_count: p["track_count"].as_u64().unwrap_or(0) as usize,
                    artwork_url,
                    urn: p["urn"].as_str().map(str::to_owned).unwrap_or_else(|| format!("soundcloud:playlists:{id}")),
                })
            })
            .collect())
    }

    pub async fn playlist_tracks(&self, playlist_id: u64) -> Result<Vec<Track>, String> {
        let v = self
            .get_json(&format!("{API}/playlists/{playlist_id}"), &[], true)
            .await?;
        let items: Vec<Value> = v["tracks"].as_array().cloned().unwrap_or_default();
        self.complete_tracks(&items).await
    }

    /// Completes bare track stubs (`{ "id": ... }` returned by `/playlists/{id}` after the first ~5 tracks)
    /// in batches of 50 via `GET /tracks?ids=...`, matching Android's `completeTracks()`.
    async fn complete_tracks(&self, items: &[Value]) -> Result<Vec<Track>, String> {
        let mut full_map: std::collections::HashMap<u64, Value> = std::collections::HashMap::new();
        let mut missing_ids: Vec<u64> = Vec::new();
        let mut ordered_ids: Vec<u64> = Vec::new();

        for item in items {
            let Some(id) = item["id"].as_u64() else {
                continue;
            };
            ordered_ids.push(id);
            if item["media"]["transcodings"].is_array() {
                full_map.insert(id, item.clone());
            } else {
                missing_ids.push(id);
            }
        }

        for chunk in missing_ids.chunks(50) {
            let ids_str = chunk
                .iter()
                .map(|id| id.to_string())
                .collect::<Vec<_>>()
                .join(",");
            if let Ok(v) = self
                .get_json(&format!("{API}/tracks"), &[("ids", &ids_str)], true)
                .await
            {
                if let Some(arr) = v.as_array() {
                    for obj in arr {
                        if let Some(id) = obj["id"].as_u64() {
                            full_map.insert(id, obj.clone());
                        }
                    }
                }
            }
        }

        let ordered_values: Vec<Value> = ordered_ids
            .into_iter()
            .filter_map(|id| full_map.remove(&id))
            .collect();
        Ok(self.parse_tracks(&ordered_values))
    }

    pub async fn like_track(&self, track_id: u64) -> Result<(), String> {
        let tok = self.oauth_token.as_deref().ok_or("Требуется вход")?;
        let http = self.build_http(15)?;
        let body = json!({ "likes": [{ "target_urn": format!("soundcloud:tracks:{track_id}") }] });
        let resp = http
            .post(format!("{MOBILE_API}/likes/tracks/create"))
            .query(&[("client_id", self.client_id.as_str())])
            .header("Authorization", format!("OAuth {tok}"))
            .json(&body)
            .send()
            .await
            .map_err(|e| e.to_string())?;
        if resp.status().is_success() {
            Ok(())
        } else {
            Err(format!("HTTP {}", resp.status().as_u16()))
        }
    }

    pub async fn add_to_playlist(&self, playlist_id: u64, track_id: u64) -> Result<(), String> {
        let tok = self.oauth_token.as_deref().ok_or("Требуется вход")?;
        let http = self.build_http(15)?;
        let body = json!({ "track_urn": format!("soundcloud:tracks:{track_id}") });
        let resp = http
            .post(format!("{MOBILE_API}/playlists/soundcloud:playlists:{playlist_id}/tracks"))
            .query(&[("client_id", self.client_id.as_str())])
            .header("Authorization", format!("OAuth {tok}"))
            .json(&body)
            .send()
            .await
            .map_err(|e| e.to_string())?;
        if resp.status().is_success() {
            Ok(())
        } else {
            Err(format!("HTTP {}", resp.status().as_u16()))
        }
    }

    pub async fn remove_from_playlist(&self, playlist_id: u64, track_id: u64) -> Result<(), String> {
        let tok = self.oauth_token.as_deref().ok_or("Требуется вход")?;
        let http = self.build_http(15)?;
        let resp = http
            .delete(format!("{MOBILE_API}/playlists/soundcloud:playlists:{playlist_id}/tracks/soundcloud:tracks:{track_id}"))
            .query(&[("client_id", self.client_id.as_str())])
            .header("Authorization", format!("OAuth {tok}"))
            .send()
            .await
            .map_err(|e| e.to_string())?;
        if resp.status().is_success() {
            Ok(())
        } else {
            Err(format!("HTTP {}", resp.status().as_u16()))
        }
    }

    /// Resolves the best playable unencrypted stream URL, matching Android's `resolveStream()`.
    /// Ranks all transcodings and skips DRM-encrypted (`*-encrypted-hls`) and `audio/mpegurl` (404).
    pub async fn stream_url(&self, track: &Track) -> Result<(String, bool), String> {
        let mut ranked: Vec<(i32, &Transcoding)> = track
            .transcodings
            .iter()
            .filter_map(|t| {
                let p = t.protocol.to_ascii_lowercase();
                let m = t.mime.to_ascii_lowercase();
                if p.contains("encrypted") || m.contains("mpegurl") {
                    return None;
                }
                let score = if p == "progressive" && m.starts_with("audio/mpeg") {
                    100
                } else if p == "hls" && m.starts_with("audio/mpeg") {
                    80
                } else if p == "hls" && m.starts_with("audio/mp4") && t.preset.contains("160") {
                    75
                } else if p == "hls" && m.starts_with("audio/mp4") {
                    70
                } else if p == "progressive" {
                    50
                } else {
                    return None;
                };
                Some((score, t))
            })
            .collect();
        ranked.sort_by(|a, b| b.0.cmp(&a.0));

        if ranked.is_empty() {
            if track.transcodings.iter().any(|t| t.protocol.contains("encrypted")) {
                return Err("Трек защищён DRM (Go+)".into());
            }
            return Err("Нет доступного аудиопотока".into());
        }

        let mut last_err = String::new();
        for (_, pick) in ranked {
            let params: Vec<(&str, &str)> = if track.authorization.is_empty() {
                vec![]
            } else {
                vec![("track_authorization", track.authorization.as_str())]
            };
            match self.get_json(&pick.url, &params, false).await {
                Ok(v) => {
                    if let Some(url) = v["url"].as_str().filter(|s| !s.is_empty()) {
                        return Ok((url.to_owned(), pick.protocol == "hls"));
                    }
                    last_err = "Пустой URL потока".into();
                }
                Err(e) => {
                    last_err = e;
                }
            }
        }
        Err(if last_err.is_empty() {
            "Не удалось получить ссылку на поток".into()
        } else {
            last_err
        })
    }

    /// Streams audio chunks progressively into `buf` (just like ExoPlayer on Android).
    /// Calls `on_ready(is_mp4)` as soon as the initial chunk / first HLS segment arrives
    /// so playback starts immediately while the rest of the track downloads in background.
    pub async fn stream_track_audio<F>(
        &self,
        track: &Track,
        buf: std::sync::Arc<crate::player::StreamBuffer>,
        mut on_ready: F,
    ) -> Result<(), String>
    where
        F: FnMut(bool),
    {
        let (url, is_hls) = self.stream_url(track).await?;
        let http = self.build_http(90)?;

        if !is_hls && !url.contains(".m3u8") {
            let mut resp = http
                .get(&url)
                .send()
                .await
                .map_err(|e| e.to_string())?
                .error_for_status()
                .map_err(|e| format!("HTTP {}", e.status().map(|s| s.as_u16()).unwrap_or(0)))?;
            if let Some(len) = resp.content_length() {
                buf.set_total_len(len);
            }
            let mut started = false;
            loop {
                if buf.is_cancelled() {
                    return Ok(());
                }
                match resp.chunk().await {
                    Ok(Some(chunk)) => {
                        buf.push(&chunk);
                        if !started && buf.len() >= 48 * 1024 {
                            let hdr = buf.first_bytes(12);
                            let is_mp4 = hdr.len() >= 12 && &hdr[4..8] == b"ftyp";
                            on_ready(is_mp4);
                            started = true;
                        }
                    }
                    Ok(None) => break,
                    Err(e) => {
                        if !started {
                            let msg = e.to_string();
                            buf.fail(msg.clone());
                            return Err(msg);
                        }
                        break;
                    }
                }
            }
            if !started && buf.len() > 0 {
                let hdr = buf.first_bytes(12);
                let is_mp4 = hdr.len() >= 12 && &hdr[4..8] == b"ftyp";
                on_ready(is_mp4);
            }
            buf.finish();
            return Ok(());
        }

        // Progressive HLS segment streaming: fetch init map + first segment, start playback,
        // then stream remaining segments in background with retry backoff.
        let m3u8 = http
            .get(&url)
            .send()
            .await
            .map_err(|e| e.to_string())?
            .error_for_status()
            .map_err(|e| e.to_string())?
            .text()
            .await
            .map_err(|e| e.to_string())?;

        let base_dir = url.rfind('/').map(|i| &url[..=i]).unwrap_or(&url);
        let resolve_seg = |seg: &str| -> String {
            if seg.starts_with("http://") || seg.starts_with("https://") {
                seg.to_owned()
            } else {
                format!("{base_dir}{seg}")
            }
        };

        let mut init_seg: Option<String> = None;
        let mut seg_urls: Vec<String> = Vec::new();
        for line in m3u8.lines() {
            let trimmed = line.trim();
            if trimmed.is_empty() {
                continue;
            }
            if let Some(rest) = trimmed.strip_prefix("#EXT-X-MAP:") {
                if let Some(u_start) = rest.find("URI=\"") {
                    let after = &rest[u_start + 5..];
                    if let Some(u_end) = after.find('"') {
                        init_seg = Some(resolve_seg(&after[..u_end]));
                    }
                }
                continue;
            }
            if trimmed.starts_with('#') {
                continue;
            }
            seg_urls.push(resolve_seg(trimmed));
        }

        if seg_urls.is_empty() {
            let msg = "HLS плейлист пуст".to_owned();
            buf.fail(msg.clone());
            return Err(msg);
        }

        let mut all_urls: Vec<String> = Vec::with_capacity(seg_urls.len() + 1);
        let has_init = init_seg.is_some();
        if let Some(init) = init_seg {
            all_urls.push(init);
        }
        all_urls.extend(seg_urls);

        let ready_after = if has_init { 2 } else { 1 };
        let mut started = false;
        for (idx, seg_url) in all_urls.into_iter().enumerate() {
            if buf.is_cancelled() {
                return Ok(());
            }
            let mut last_err = String::new();
            let mut fetched = None;
            for attempt in 0..4u32 {
                if buf.is_cancelled() {
                    return Ok(());
                }
                match http.get(&seg_url).send().await {
                    Ok(resp) if resp.status().is_success() => match resp.bytes().await {
                        Ok(chunk) => {
                            fetched = Some(chunk);
                            break;
                        }
                        Err(e) => last_err = e.to_string(),
                    },
                    Ok(resp) => {
                        let code = resp.status().as_u16();
                        last_err = format!("HLS сегмент HTTP {code}");
                        if code < 500 && code != 429 {
                            break;
                        }
                    }
                    Err(e) => last_err = e.to_string(),
                }
                if attempt < 3 {
                    tokio::time::sleep(Duration::from_millis(300 * (1u64 << attempt))).await;
                }
            }
            let Some(chunk) = fetched else {
                if !started {
                    buf.fail(last_err.clone());
                    return Err(last_err);
                }
                break;
            };
            buf.push(&chunk);
            if !started && idx + 1 >= ready_after {
                let hdr = buf.first_bytes(12);
                let is_mp4 = has_init || (hdr.len() >= 12 && &hdr[4..8] == b"ftyp");
                on_ready(is_mp4);
                started = true;
            }
        }
        if !started && buf.len() > 0 {
            let hdr = buf.first_bytes(12);
            let is_mp4 = has_init || (hdr.len() >= 12 && &hdr[4..8] == b"ftyp");
            on_ready(is_mp4);
        }
        buf.finish();
        Ok(())
    }

    /// Downloads complete playable audio bytes for a track, transparently
    /// fetching & concatenating HLS (`.m3u8`) segments when progressive MP3 is unavailable.
    pub async fn download_track_audio(&self, track: &Track) -> Result<Vec<u8>, String> {
        let (url, is_hls) = self.stream_url(track).await?;
        if !is_hls && !url.contains(".m3u8") {
            return self.download_bytes(&url).await;
        }
        let http = self.build_http(60)?;
        let m3u8 = http
            .get(&url)
            .send()
            .await
            .map_err(|e| e.to_string())?
            .error_for_status()
            .map_err(|e| e.to_string())?
            .text()
            .await
            .map_err(|e| e.to_string())?;

        let base_dir = url
            .rfind('/')
            .map(|i| &url[..=i])
            .unwrap_or(&url);

        let resolve_seg = |seg: &str| -> String {
            if seg.starts_with("http://") || seg.starts_with("https://") {
                seg.to_owned()
            } else {
                format!("{base_dir}{seg}")
            }
        };

        let mut seg_urls: Vec<String> = Vec::new();
        for line in m3u8.lines() {
            let trimmed = line.trim();
            if trimmed.is_empty() {
                continue;
            }
            if let Some(rest) = trimmed.strip_prefix("#EXT-X-MAP:") {
                if let Some(u_start) = rest.find("URI=\"") {
                    let after = &rest[u_start + 5..];
                    if let Some(u_end) = after.find('"') {
                        seg_urls.push(resolve_seg(&after[..u_end]));
                    }
                }
                continue;
            }
            if trimmed.starts_with('#') {
                continue;
            }
            seg_urls.push(resolve_seg(trimmed));
        }

        if seg_urls.is_empty() {
            return Err("HLS плейлист пуст".into());
        }

        let mut out: Vec<u8> = Vec::with_capacity(1024 * 1024);
        for seg_url in seg_urls {
            let mut last_err = String::new();
            let mut fetched = None;
            for attempt in 0..4u32 {
                match http.get(&seg_url).send().await {
                    Ok(resp) if resp.status().is_success() => match resp.bytes().await {
                        Ok(chunk) => {
                            fetched = Some(chunk);
                            break;
                        }
                        Err(e) => last_err = e.to_string(),
                    },
                    Ok(resp) => {
                        let code = resp.status().as_u16();
                        last_err = format!("HLS сегмент HTTP {code}");
                        if code < 500 && code != 429 {
                            break;
                        }
                    }
                    Err(e) => last_err = e.to_string(),
                }
                if attempt < 3 {
                    tokio::time::sleep(Duration::from_millis(300 * (1u64 << attempt))).await;
                }
            }
            let chunk = fetched.ok_or(last_err)?;
            out.extend_from_slice(&chunk);
        }
        if out.is_empty() {
            return Err("Пустые аудиоданные".into());
        }
        Ok(out)
    }

    pub async fn download_bytes(&self, url: &str) -> Result<Vec<u8>, String> {
        let http = self.build_http(60)?;
        let resp = http.get(url).send().await.map_err(|e| e.to_string())?;
        if !resp.status().is_success() {
            return Err(format!("HTTP {}", resp.status().as_u16()));
        }
        let bytes = resp.bytes().await.map_err(|e| e.to_string())?;
        Ok(bytes.to_vec())
    }

    fn parse_tracks(&self, items: &[Value]) -> Vec<Track> {
        items
            .iter()
            .filter_map(|v| {
                let id = v["id"].as_u64()?;
                let policy = v["policy"].as_str().unwrap_or("");
                if policy == "BLOCK" || policy == "SNIP" {
                    return None;
                }
                let transcodings: Vec<Transcoding> = v["media"]["transcodings"]
                    .as_array()?
                    .iter()
                    .filter_map(|t| {
                        Some(Transcoding {
                            url: t["url"].as_str()?.to_owned(),
                            protocol: t["format"]["protocol"].as_str()?.to_owned(),
                            mime: t["format"]["mime_type"].as_str()?.to_owned(),
                            preset: t["preset"].as_str().unwrap_or("").to_owned(),
                        })
                    })
                    .collect();
                let has_playable = transcodings.iter().any(|t| {
                    let p = t.protocol.to_ascii_lowercase();
                    let m = t.mime.to_ascii_lowercase();
                    !p.contains("encrypted") && !m.contains("mpegurl") && (p == "progressive" || p == "hls")
                });
                if !has_playable {
                    return None;
                }
                let artwork_url = v["artwork_url"]
                    .as_str()
                    .or_else(|| v["user"]["avatar_url"].as_str())
                    .map(upscale_artwork);
                Some(Track {
                    id,
                    title: v["title"].as_str().unwrap_or("Unknown").to_owned(),
                    artist: v["user"]["username"].as_str().unwrap_or("Unknown").to_owned(),
                    duration_ms: v["full_duration"]
                        .as_u64()
                        .or_else(|| v["duration"].as_u64())
                        .unwrap_or(0),
                    artwork_url,
                    authorization: v["track_authorization"].as_str().unwrap_or("").to_owned(),
                    transcodings,
                })
            })
            .collect()
    }
}

pub fn upscale_artwork(url: &str) -> String {
    url.replace("-large.", "-t500x500.")
        .replace("-small.", "-t300x300.")
        .replace("-tiny.", "-t300x300.")
}

pub fn clean_token(input: &str) -> Option<String> {
    let flat: String = input
        .chars()
        .map(|c| if matches!(c, ';' | '=' | '"' | '\'' | ',' | ':' | '\\' | '^') { ' ' } else { c })
        .collect();
    flat.split_whitespace()
        .find(|p| {
            let parts: Vec<&str> = p.split('-').collect();
            parts.len() >= 4 && parts[..3].iter().all(|s| !s.is_empty() && s.chars().all(|c| c.is_ascii_digit()))
        })
        .or_else(|| {
            flat.split_whitespace().find(|p| {
                let parts: Vec<&str> = p.split('.').collect();
                p.starts_with("eyJ") && p.len() >= 40 && parts.len() == 3
            })
        })
        .map(str::to_owned)
}
