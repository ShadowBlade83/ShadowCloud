#![cfg_attr(all(not(debug_assertions), target_os = "windows"), windows_subsystem = "windows")]

mod app_icon;
mod auth;
mod bypass;
mod config;
mod covers;
mod i18n;
mod icons;
mod player;
mod soundcloud;
mod strategy;
mod theme;
mod updater;

use bypass::{BypassProxy, BypassState};
use config::AppConfig;
use covers::CoverCache;
use eframe::egui::{self, pos2, vec2, Align, Color32, Layout, Margin, Rect, RichText, Rounding, Stroke};
use player::AudioPlayer;
use rand::seq::SliceRandom;
use soundcloud::{clean_token, Playlist, SoundCloudClient, Track};
use std::collections::HashSet;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use theme::{
    apply_m3_theme, bold_font, m3_switch, BG, ERROR_RED, HEART_RED, ON_PRIMARY,
    ON_PRIMARY_CONTAINER, ON_SURFACE, ON_SURFACE_VARIANT, OUTLINE_VARIANT, PRIMARY,
    PRIMARY_CONTAINER, SECONDARY_CONTAINER, SUCCESS, SURFACE_HIGH, SURFACE_HIGHEST,
    SURFACE_LOW, SURFACE_LOWEST,
};

#[derive(Clone, Copy, PartialEq, Eq)]
enum Tab {
    Home,
    Search,
    Library,
    Settings,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum LibTab {
    Likes,
    Playlists,
    Downloads,
}

#[derive(Default)]
struct SharedData {
    status: String,
    charts: Vec<Track>,
    stream_tracks: Vec<Track>,
    search_results: Vec<Track>,
    likes: Vec<Track>,
    liked_ids: HashSet<u64>,
    playlists: Vec<Playlist>,
    selected_playlist_tracks: Vec<Track>,
    selected_playlist: Option<Playlist>,
    loading: bool,
    username: Option<String>,
    diag_log: Vec<String>,
    playing_track: Option<Track>,
    queue: Vec<Track>,
    unshuffled_queue: Vec<Track>,
    queue_idx: usize,
    pending_audio: Option<(Track, Vec<u8>)>,
    pending_stream: Option<(Track, Arc<player::StreamBuffer>, bool)>,
    active_stream: Option<Arc<player::StreamBuffer>>,
    shuffle: bool,
    auth_result: Option<(String, Option<String>, u64, String)>,
    update_available: Option<updater::UpdateInfo>,
    update_status: String,
    update_busy: bool,
    update_downloaded: u64,
    update_total: u64,
    should_exit_for_update: bool,
    incoming_auth_uri: Option<String>,
    download_done: Option<(Track, String, String)>,
    downloading_ids: HashSet<u64>,
}

struct ShadowCloudDesktop {
    rt: tokio::runtime::Runtime,
    proxy: Arc<BypassProxy>,
    cfg: AppConfig,
    player: AudioPlayer,
    shared: Arc<Mutex<SharedData>>,
    covers: CoverCache,
    logo: egui::TextureHandle,
    tab: Tab,
    lib_tab: LibTab,
    genre: String,
    search_query: String,
    token_input: String,
    pkce_verifier: Option<String>,
    auth_code_input: String,
    now_playing_open: bool,
    sc_registered: bool,
}

impl ShadowCloudDesktop {
    fn new(cc: &eframe::CreationContext<'_>) -> Self {
        apply_m3_theme(&cc.egui_ctx);
        let cfg = AppConfig::load();
        let rt = tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .build()
            .expect("tokio runtime");
        let proxy = BypassProxy::start(
            rt.handle(),
            BypassState {
                enabled: cfg.dpi_enabled,
                strategy: cfg.strategy.clone(),
                doh_enabled: cfg.doh_enabled,
            },
        )
        .expect("bypass proxy");
        let player = AudioPlayer::new(cfg.volume);
        // Pre-seed liked_ids from local likes so hearts stay lit offline / without account
        let mut init_liked: HashSet<u64> = cfg.local_likes.iter().map(|t| t.id).collect();
        init_liked.extend(std::iter::empty::<u64>());
        let shared = Arc::new(Mutex::new(SharedData {
            username: cfg.cached_username.clone(),
            liked_ids: init_liked,
            likes: cfg.local_likes.clone(),
            status: format!("DPI прокси 127.0.0.1:{}", proxy.port),
            ..Default::default()
        }));
        // Start local OAuth callback listener for `sc://auth?code=...` handoff
        let sh_cb = shared.clone();
        rt.spawn(async move {
            use tokio::io::AsyncReadExt;
            if let Ok(listener) =
                tokio::net::TcpListener::bind(("127.0.0.1", auth::OAUTH_HANDOFF_PORT)).await
            {
                loop {
                    if let Ok((mut sock, _)) = listener.accept().await {
                        let mut buf = Vec::new();
                        if sock.read_to_end(&mut buf).await.is_ok() {
                            let uri = String::from_utf8_lossy(&buf).trim().to_owned();
                            if !uri.is_empty() {
                                sh_cb.lock().unwrap().incoming_auth_uri = Some(uri);
                            }
                        }
                    }
                }
            }
        });

        let logo = app_icon::logo_texture(&cc.egui_ctx);
        let app = Self {
            rt,
            proxy,
            cfg,
            player,
            shared,
            covers: CoverCache::default(),
            logo,
            tab: Tab::Home,
            lib_tab: LibTab::Likes,
            genre: "all-music".into(),
            search_query: String::new(),
            token_input: String::new(),
            pkce_verifier: None,
            auth_code_input: String::new(),
            now_playing_open: false,
            sc_registered: auth::is_sc_scheme_registered(),
        };
        app.load_charts();
        if app.cfg.oauth_token.is_some() {
            app.maybe_refresh_token();
            app.load_likes();
            app.load_stream();
        }
        app.check_updates_async();
        app
    }

    fn client(&self) -> SoundCloudClient {
        let proxy_url = if !self.cfg.upstream_proxy.trim().is_empty() {
            Some(self.cfg.upstream_proxy.trim().to_owned())
        } else if self.cfg.dpi_enabled && !self.cfg.strategy.eq_ignore_ascii_case("plain") {
            Some(self.proxy.url())
        } else {
            None
        };
        SoundCloudClient::new(
            self.cfg.client_id.clone(),
            self.cfg.oauth_token.clone(),
            proxy_url,
        )
    }

    fn load_charts(&self) {
        let c = self.client();
        let genre = self.genre.clone();
        let sh = self.shared.clone();
        sh.lock().unwrap().loading = true;
        self.rt.spawn(async move {
            match c.charts(&genre, 30).await {
                Ok(tracks) => {
                    let mut s = sh.lock().unwrap();
                    s.charts = tracks;
                    s.status = format!("Загружено {} треков", s.charts.len());
                    s.loading = false;
                }
                Err(e) => {
                    let mut s = sh.lock().unwrap();
                    s.status = format!("Ошибка чартов: {e}");
                    s.loading = false;
                }
            }
        });
    }

    fn run_search(&self) {
        let q = self.search_query.trim().to_owned();
        if q.is_empty() {
            return;
        }
        let c = self.client();
        let sh = self.shared.clone();
        sh.lock().unwrap().loading = true;
        self.rt.spawn(async move {
            match c.search_tracks(&q, 30).await {
                Ok(tracks) => {
                    let mut s = sh.lock().unwrap();
                    s.search_results = tracks;
                    s.status = format!("Найдено: {}", s.search_results.len());
                    s.loading = false;
                }
                Err(e) => {
                    let mut s = sh.lock().unwrap();
                    s.status = format!("Ошибка поиска: {e}");
                    s.loading = false;
                }
            }
        });
    }

    fn load_likes(&self) {
        let c = self.client();
        let sh = self.shared.clone();
        sh.lock().unwrap().loading = true;
        self.rt.spawn(async move {
            match c.liked_tracks(100).await {
                Ok(tracks) => {
                    let mut s = sh.lock().unwrap();
                    s.liked_ids = tracks.iter().map(|t| t.id).collect();
                    s.likes = tracks;
                    s.status = format!("Лайки: {}", s.likes.len());
                    s.loading = false;
                }
                Err(e) => {
                    let mut s = sh.lock().unwrap();
                    s.status = format!("Ошибка лайков: {e}");
                    s.loading = false;
                }
            }
        });
    }

    fn load_playlists(&self) {
        let c = self.client();
        let sh = self.shared.clone();
        sh.lock().unwrap().loading = true;
        self.rt.spawn(async move {
            match c.my_playlists(50).await {
                Ok(pls) => {
                    let mut s = sh.lock().unwrap();
                    s.playlists = pls;
                    s.loading = false;
                }
                Err(e) => {
                    let mut s = sh.lock().unwrap();
                    s.status = format!("Ошибка плейлистов: {e}");
                    s.loading = false;
                }
            }
        });
    }

    fn play_track(&self, track: Track, queue: Vec<Track>) {
        let idx = queue.iter().position(|t| t.id == track.id).unwrap_or(0);
        // Cancel any previous in-flight HTTP/HLS stream immediately.
        {
            let mut s = self.shared.lock().unwrap();
            if let Some(prev_buf) = s.active_stream.take() {
                prev_buf.cancel();
            }
            s.pending_stream = None;
            s.pending_audio = None;
            s.queue = queue;
            s.queue_idx = idx;
            s.playing_track = Some(track.clone());
            s.status = format!("Загрузка: {} — {}", track.artist, track.title);
        }

        // Play offline file directly from disk if already downloaded!
        if let Some(dl) = self
            .cfg
            .downloads
            .iter()
            .find(|d| d.track.id == track.id && std::path::Path::new(&d.path).exists())
        {
            let path = dl.path.clone();
            let ext = dl.extension.to_uppercase();
            if let Ok(bytes) = std::fs::read(&path) {
                let mut s = self.shared.lock().unwrap();
                s.pending_audio = Some((track, bytes));
                s.status = format!("Офлайн ({ext})");
                return;
            }
        }

        let buf = Arc::new(player::StreamBuffer::new());
        {
            self.shared.lock().unwrap().active_stream = Some(buf.clone());
        }
        let c = self.client();
        let sh = self.shared.clone();
        self.rt.spawn(async move {
            let track_cb = track.clone();
            let buf_cb = buf.clone();
            let sh_cb = sh.clone();
            let res = c
                .stream_track_audio(&track, buf.clone(), move |is_mp4| {
                    if buf_cb.is_cancelled() {
                        return;
                    }
                    let mut s = sh_cb.lock().unwrap();
                    s.pending_stream = Some((track_cb.clone(), buf_cb.clone(), is_mp4));
                })
                .await;
            if let Err(e) = res {
                if !buf.is_cancelled() {
                    sh.lock().unwrap().status = format!("Ошибка аудио: {e}");
                }
            }
        });
    }

    fn toggle_shuffle_queue(s: &mut SharedData) {
        if !s.shuffle {
            s.unshuffled_queue = s.queue.clone();
            s.shuffle = true;
            if s.queue.len() > 1 {
                let cur = s.playing_track.as_ref().map(|t| t.id);
                s.queue.shuffle(&mut rand::thread_rng());
                if let Some(cid) = cur {
                    if let Some(pos) = s.queue.iter().position(|t| t.id == cid) {
                        s.queue.swap(0, pos);
                        s.queue_idx = 0;
                    }
                }
            }
        } else {
            s.shuffle = false;
            if !s.unshuffled_queue.is_empty() {
                let cur = s.playing_track.as_ref().map(|t| t.id);
                s.queue = std::mem::take(&mut s.unshuffled_queue);
                if let Some(cid) = cur {
                    if let Some(pos) = s.queue.iter().position(|t| t.id == cid) {
                        s.queue_idx = pos;
                    }
                }
            }
        }
    }

    fn download_track(&mut self, track: Track) {
        // Toggle: if already downloaded, delete local file
        if let Some(pos) = self.cfg.downloads.iter().position(|d| d.track.id == track.id) {
            let entry = self.cfg.downloads.remove(pos);
            let _ = std::fs::remove_file(&entry.path);
            self.cfg.save();
            self.shared.lock().unwrap().status = format!("Загрузка удалена: {}", track.title);
            return;
        }
        {
            let mut s = self.shared.lock().unwrap();
            if s.downloading_ids.contains(&track.id) {
                return;
            }
            s.downloading_ids.insert(track.id);
            s.status = format!("Скачиваю «{}»...", track.title);
        }
        let c = self.client();
        let sh = self.shared.clone();
        self.rt.spawn(async move {
            match c.download_track_audio(&track).await {
                Ok(bytes) => {
                    let is_mp4 = bytes.len() >= 12 && &bytes[4..8] == b"ftyp";
                    let ext = if is_mp4 { "m4a" } else { "mp3" };
                    let raw_name = format!("{} - {}", track.artist, track.title);
                    let safe: String = raw_name
                        .chars()
                        .map(|ch| {
                            if matches!(ch, '\\' | '/' | ':' | '*' | '?' | '"' | '<' | '>' | '|') {
                                '_'
                            } else {
                                ch
                            }
                        })
                        .take(90)
                        .collect();
                    let dest = config::AppConfig::downloads_dir().join(format!("{safe}.{ext}"));
                    match std::fs::write(&dest, &bytes) {
                        Ok(()) => {
                            let mut s = sh.lock().unwrap();
                            s.downloading_ids.remove(&track.id);
                            s.download_done = Some((
                                track,
                                dest.display().to_string(),
                                ext.to_owned(),
                            ));
                        }
                        Err(e) => {
                            let mut s = sh.lock().unwrap();
                            s.downloading_ids.remove(&track.id);
                            s.status = format!("Ошибка сохранения: {e}");
                        }
                    }
                }
                Err(e) => {
                    let mut s = sh.lock().unwrap();
                    s.downloading_ids.remove(&track.id);
                    s.status = format!("Ошибка скачивания: {e}");
                }
            }
        });
    }

    fn play_offset(&self, delta: isize) {
        let next = {
            let s = self.shared.lock().unwrap();
            if s.queue.is_empty() {
                None
            } else {
                let len = s.queue.len() as isize;
                let idx = (s.queue_idx as isize + delta).rem_euclid(len) as usize;
                Some((s.queue[idx].clone(), s.queue.clone()))
            }
        };
        if let Some((t, q)) = next {
            self.play_track(t, q);
        }
    }

    fn maybe_refresh_token(&self) {
        let Some(ref_tok) = self.cfg.refresh_token.clone() else {
            return;
        };
        let now_ms = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap_or_default()
            .as_millis() as u64;
        if self.cfg.expires_at_ms > 0 && now_ms + 120_000 < self.cfg.expires_at_ms {
            return;
        }
        let proxy_opt = if !self.cfg.upstream_proxy.trim().is_empty() {
            Some(self.cfg.upstream_proxy.trim().to_owned())
        } else if self.cfg.dpi_enabled && !self.cfg.strategy.eq_ignore_ascii_case("plain") {
            Some(self.proxy.url())
        } else {
            None
        };
        let sh = self.shared.clone();
        let cid = self.cfg.client_id.clone();
        self.rt.spawn(async move {
            if let Ok(pair) = auth::refresh_access_token(&ref_tok, proxy_opt.as_deref()).await {
                let sc = SoundCloudClient::new(cid, Some(pair.access_token.clone()), proxy_opt);
                let name = sc
                    .get_me()
                    .await
                    .map(|(_, u)| u)
                    .unwrap_or_else(|_| "User".into());
                sh.lock().unwrap().auth_result = Some((
                    pair.access_token,
                    pair.refresh_token,
                    pair.expires_at_ms,
                    name,
                ));
            }
        });
    }

    fn complete_pkce_login(&self, raw_input: &str) {
        let Some(code) = auth::extract_auth_code(raw_input) else {
            self.shared.lock().unwrap().status = "Не найден параметр code= в ссылке".into();
            return;
        };
        let Some(verifier) = self.pkce_verifier.clone() else {
            self.shared.lock().unwrap().status = "Сначала нажмите «Войти через SoundCloud»".into();
            return;
        };
        let proxy_opt = if !self.cfg.upstream_proxy.trim().is_empty() {
            Some(self.cfg.upstream_proxy.trim().to_owned())
        } else if self.cfg.dpi_enabled && !self.cfg.strategy.eq_ignore_ascii_case("plain") {
            Some(self.proxy.url())
        } else {
            None
        };
        let sh = self.shared.clone();
        let cid = self.cfg.client_id.clone();
        sh.lock().unwrap().status = "Обмениваю код на токен...".into();
        self.rt.spawn(async move {
            match auth::exchange_auth_code(&code, &verifier, proxy_opt.as_deref()).await {
                Ok(pair) => {
                    let sc = SoundCloudClient::new(cid, Some(pair.access_token.clone()), proxy_opt);
                    let name = sc
                        .get_me()
                        .await
                        .map(|(_, u)| u)
                        .unwrap_or_else(|_| "User".into());
                    sh.lock().unwrap().auth_result = Some((
                        pair.access_token,
                        pair.refresh_token,
                        pair.expires_at_ms,
                        name,
                    ));
                }
                Err(e) => {
                    sh.lock().unwrap().status = format!("Ошибка OAuth обмена: {e}");
                }
            }
        });
    }

    fn check_updates_async(&self) {
        let sh = self.shared.clone();
        self.rt.spawn(async move {
            match updater::check_for_update().await {
                Ok(Some(info)) => {
                    let mut s = sh.lock().unwrap();
                    s.update_status = format!("Доступно обновление v{}", info.version);
                    s.update_available = Some(info);
                }
                Ok(None) => {
                    let mut s = sh.lock().unwrap();
                    s.update_status = format!("Установлена последняя версия (v{})", updater::CURRENT_VERSION);
                }
                Err(e) => {
                    sh.lock().unwrap().update_status = format!("Не удалось проверить обновления: {e}");
                }
            }
        });
    }

    fn install_update_async(&self, info: updater::UpdateInfo) {
        let sh = self.shared.clone();
        {
            let mut s = sh.lock().unwrap();
            s.update_busy = true;
            s.update_downloaded = 0;
            s.update_total = 0;
            s.update_status = format!("Скачиваю {}...", info.asset_name);
        }
        let sh_prog = sh.clone();
        let asset_name = info.asset_name.clone();
        self.rt.spawn(async move {
            let res = updater::download_and_launch_update(&info, move |done, total| {
                let mut s = sh_prog.lock().unwrap();
                s.update_downloaded = done;
                s.update_total = total;
                let done_mb = done as f64 / (1024.0 * 1024.0);
                if total > 0 {
                    let total_mb = total as f64 / (1024.0 * 1024.0);
                    let pct = (done as f64 / total as f64 * 100.0).clamp(0.0, 100.0);
                    s.update_status = format!(
                        "Скачиваю {asset_name}: {done_mb:.1} / {total_mb:.1} МБ ({pct:.0}%)"
                    );
                } else {
                    s.update_status = format!("Скачиваю {asset_name}: {done_mb:.1} МБ");
                }
            })
            .await;
            match res {
                Ok(_) => {
                    let mut s = sh.lock().unwrap();
                    s.update_busy = false;
                    if s.update_total > 0 {
                        s.update_downloaded = s.update_total;
                    }
                    s.update_status = "Обновление запущено — перезапуск...".into();
                    s.should_exit_for_update = true;
                }
                Err(e) => {
                    let mut s = sh.lock().unwrap();
                    s.update_busy = false;
                    s.update_status = format!("Ошибка обновления: {e}");
                }
            }
        });
    }

    fn load_stream(&self) {
        let c = self.client();
        let sh = self.shared.clone();
        self.rt.spawn(async move {
            if let Ok(tracks) = c.stream_feed(15).await {
                sh.lock().unwrap().stream_tracks = tracks;
            }
        });
    }

    fn toggle_like(&mut self, track_id: u64) {
        let already = self.cfg.local_likes.iter().any(|t| t.id == track_id);
        let maybe_track = {
            let s = self.shared.lock().unwrap();
            s.charts
                .iter()
                .chain(s.search_results.iter())
                .chain(s.stream_tracks.iter())
                .chain(s.likes.iter())
                .chain(s.selected_playlist_tracks.iter())
                .chain(s.playing_track.iter())
                .find(|t| t.id == track_id)
                .cloned()
        };
        if already {
            self.cfg.local_likes.retain(|t| t.id != track_id);
            let mut s = self.shared.lock().unwrap();
            s.liked_ids.remove(&track_id);
            s.likes.retain(|t| t.id != track_id);
            s.status = "Удалено из локальных лайков".into();
        } else if let Some(t) = maybe_track {
            self.cfg.local_likes.insert(0, t.clone());
            let mut s = self.shared.lock().unwrap();
            s.liked_ids.insert(track_id);
            if !s.likes.iter().any(|x| x.id == track_id) {
                s.likes.insert(0, t);
            }
            s.status = "Добавлено в локальные лайки".into();
        }
        self.cfg.save();

        if self.cfg.oauth_token.is_none() {
            return;
        }
        let c = self.client();
        let sh = self.shared.clone();
        self.rt.spawn(async move {
            let res = if already {
                c.unlike_track(track_id).await
            } else {
                c.like_track(track_id).await
            };
            if let Err(e) = res {
                sh.lock().unwrap().status = format!("Сохранено локально ({e})");
            }
        });
    }

    fn run_diag(&self) {
        let c = self.client();
        let sh = self.shared.clone();
        let enabled = self.cfg.dpi_enabled;
        let strat = self.cfg.strategy.clone();
        let port = self.proxy.port;
        self.rt.spawn(async move {
            let mut lines = vec![format!(
                "DPI: {}  |  стратегия: {}  |  порт: {}",
                if enabled { "ВКЛ" } else { "ВЫКЛ" },
                strat,
                port
            )];
            match c.search_tracks("ambient", 3).await {
                Ok(t) => lines.push(format!("API v2 поиск: OK ({} треков)", t.len())),
                Err(e) => lines.push(format!("API v2 поиск: ОШИБКА ({e})")),
            }
            if c.oauth_token.is_some() {
                match c.get_me().await {
                    Ok((_, u)) => lines.push(format!("Аккаунт: OK ({u})")),
                    Err(e) => lines.push(format!("Аккаунт: ОШИБКА ({e})")),
                }
            } else {
                lines.push("Аккаунт: анонимный режим".into());
            }
            sh.lock().unwrap().diag_log = lines;
        });
    }

    fn draw_artwork(
        &mut self,
        ui: &mut egui::Ui,
        url: Option<&str>,
        size: f32,
        rounding: f32,
        client: &SoundCloudClient,
        ctx: &egui::Context,
    ) -> Rect {
        let (rect, _) = ui.allocate_exact_size(vec2(size, size), egui::Sense::hover());
        let tex_id = url.and_then(|u| self.covers.get_or_fetch(u, client, self.rt.handle(), ctx).map(|t| t.id()));
        if let Some(tid) = tex_id {
            ui.painter().image(
                tid,
                rect,
                Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0)),
                Color32::WHITE,
            );
            // Soft rounded border mask using panel stroke
            ui.painter()
                .rect_stroke(rect, rounding, Stroke::new(1.0_f32, OUTLINE_VARIANT.linear_multiply(0.3)));
        } else {
            ui.painter().rect_filled(rect, rounding, SURFACE_HIGH);
            icons::draw_music_note(
                ui.painter(),
                rect.center(),
                size * 0.45,
                PRIMARY.linear_multiply(0.55),
            );
        }
        rect
    }
}

impl eframe::App for ShadowCloudDesktop {
    fn update(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        self.covers.drain_ready(ctx);

        // Auto-consume `sc://auth?code=...` forwarded from browser via registered handler
        let incoming_uri = {
            let mut s = self.shared.lock().unwrap();
            s.incoming_auth_uri.take()
        }
        .or_else(|| {
            let p = auth::handoff_file_path();
            if p.exists() {
                let txt = std::fs::read_to_string(&p).ok();
                let _ = std::fs::remove_file(&p);
                txt
            } else {
                None
            }
        });
        if let Some(uri) = incoming_uri {
            self.auth_code_input = uri.clone();
            if self.pkce_verifier.is_some() {
                self.complete_pkce_login(&uri);
            }
        }

        let dl_done = { self.shared.lock().unwrap().download_done.take() };
        if let Some((track, path, ext)) = dl_done {
            self.cfg.downloads.retain(|d| d.track.id != track.id);
            self.cfg.downloads.insert(
                0,
                config::DownloadedTrack {
                    track: track.clone(),
                    path,
                    extension: ext.clone(),
                },
            );
            self.cfg.save();
            self.shared.lock().unwrap().status =
                format!("Скачано ({}): {}", ext.to_uppercase(), track.title);
        }

        let auth_res = { self.shared.lock().unwrap().auth_result.take() };
        if let Some((access, refresh, expires_at, name)) = auth_res {
            self.cfg.oauth_token = Some(access);
            self.cfg.refresh_token = refresh;
            self.cfg.expires_at_ms = expires_at;
            self.cfg.cached_username = Some(name.clone());
            self.cfg.save();
            self.pkce_verifier = None;
            self.auth_code_input.clear();
            {
                let mut s = self.shared.lock().unwrap();
                s.username = Some(name.clone());
                s.status = format!("Вы вошли как {name}");
            }
            self.load_likes();
            self.load_stream();
        }

        let (pending_audio, pending_stream, upd_busy_now) = {
            let mut s = self.shared.lock().unwrap();
            (s.pending_audio.take(), s.pending_stream.take(), s.update_busy)
        };
        if let Some((track, bytes)) = pending_audio {
            match self.player.play_bytes(bytes) {
                Ok(()) => {
                    self.shared.lock().unwrap().status =
                        format!("Играет: {} — {}", track.artist, track.title);
                }
                Err(e) => {
                    self.shared.lock().unwrap().status = e;
                }
            }
        }
        if let Some((track, buf, is_mp4)) = pending_stream {
            match self.player.play_stream(buf, is_mp4) {
                Ok(()) => {
                    self.shared.lock().unwrap().status =
                        format!("Играет: {} — {}", track.artist, track.title);
                }
                Err(e) => {
                    self.shared.lock().unwrap().status = e;
                }
            }
        }
        if upd_busy_now {
            ctx.request_repaint_after(Duration::from_millis(80));
        }

        // Auto-advance ONCE when current track finishes (never spam on every frame)
        if self.player.has_track() && self.player.is_finished() {
            self.player.stop();
            self.play_offset(1);
        }

        if self.player.has_track() && !self.player.is_paused() {
            ctx.request_repaint_after(Duration::from_millis(250));
        }

        let client = self.client();

        // Sidebar Navigation (Material 3 Navigation Drawer)
        egui::SidePanel::left("sidebar")
            .exact_width(232.0)
            .frame(
                egui::Frame::none()
                    .fill(SURFACE_LOW)
                    .inner_margin(Margin::symmetric(14.0, 18.0)),
            )
            .show(ctx, |ui| {
                // Brand Header (exact Android ShadowCloud launcher icon)
                ui.horizontal(|ui| {
                    let (badge, _) = ui.allocate_exact_size(vec2(40.0, 40.0), egui::Sense::hover());
                    ui.painter().image(
                        self.logo.id(),
                        badge,
                        Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0)),
                        Color32::WHITE,
                    );
                    ui.add_space(6.0);
                    ui.vertical(|ui| {
                        ui.label(
                            RichText::new("ShadowCloud")
                                .font(bold_font(19.0))
                                .color(ON_SURFACE),
                        );
                        ui.label(
                            RichText::new("Material You • DPI")
                                .size(11.0)
                                .color(PRIMARY),
                        );
                    });
                });

                ui.add_space(24.0);

                let is_ru = i18n::resolve_is_ru(&self.cfg.language);
                for (t, label) in [
                    (Tab::Home, i18n::tr(is_ru, "Главная", "Home")),
                    (Tab::Search, i18n::tr(is_ru, "Поиск", "Search")),
                    (Tab::Library, i18n::tr(is_ru, "Медиатека", "Library")),
                    (Tab::Settings, i18n::tr(is_ru, "Настройки", "Settings")),
                ] {
                    let selected = self.tab == t;
                    let (rect, resp) =
                        ui.allocate_exact_size(vec2(ui.available_width(), 44.0), egui::Sense::click());
                    let bg = if selected {
                        PRIMARY_CONTAINER
                    } else if resp.hovered() {
                        SURFACE_HIGH
                    } else {
                        Color32::TRANSPARENT
                    };
                    ui.painter().rect_filled(rect, 22.0, bg);
                    let fg = if selected { ON_PRIMARY_CONTAINER } else { ON_SURFACE_VARIANT };
                    let icon_c = pos2(rect.left() + 24.0, rect.center().y);
                    match t {
                        Tab::Home => icons::draw_home(ui.painter(), icon_c, 19.0, fg),
                        Tab::Search => icons::draw_search(ui.painter(), icon_c, 19.0, fg),
                        Tab::Library => icons::draw_library(ui.painter(), icon_c, 19.0, fg),
                        Tab::Settings => icons::draw_settings(ui.painter(), icon_c, 19.0, fg),
                    }
                    ui.painter().text(
                        pos2(rect.left() + 48.0, rect.center().y),
                        egui::Align2::LEFT_CENTER,
                        label,
                        if selected { bold_font(14.5) } else { egui::FontId::proportional(14.5) },
                        fg,
                    );
                    if resp.clicked() {
                        self.tab = t;
                        if t == Tab::Library && self.cfg.oauth_token.is_some() {
                            if self.lib_tab == LibTab::Likes {
                                self.load_likes();
                            } else {
                                self.load_playlists();
                            }
                        }
                    }
                    ui.add_space(4.0);
                }

                // Bottom DPI status pill
                ui.with_layout(Layout::bottom_up(Align::LEFT), |ui| {
                    let (pill, resp) =
                        ui.allocate_exact_size(vec2(ui.available_width(), 42.0), egui::Sense::click());
                    let bg = if self.cfg.dpi_enabled {
                        PRIMARY_CONTAINER.linear_multiply(0.55)
                    } else {
                        SURFACE_HIGH
                    };
                    ui.painter().rect_filled(pill, 16.0, bg);
                    let ic = if self.cfg.dpi_enabled { PRIMARY } else { ON_SURFACE_VARIANT };
                    icons::draw_shield(ui.painter(), pos2(pill.left() + 22.0, pill.center().y), 18.0, ic);
                    let txt = if self.cfg.dpi_enabled {
                        format!("DPI: {}", self.cfg.strategy)
                    } else {
                        "DPI выключен".into()
                    };
                    ui.painter().text(
                        pos2(pill.left() + 40.0, pill.center().y - 6.0),
                        egui::Align2::LEFT_CENTER,
                        txt,
                        bold_font(12.5),
                        ON_SURFACE,
                    );
                    ui.painter().text(
                        pos2(pill.left() + 40.0, pill.center().y + 8.0),
                        egui::Align2::LEFT_CENTER,
                        format!("127.0.0.1:{}", self.proxy.port),
                        egui::FontId::proportional(10.5),
                        ON_SURFACE_VARIANT,
                    );
                    if resp.clicked() {
                        self.tab = Tab::Settings;
                    }
                });
            });

        // Bottom Expressive Player Bar (3-column fixed layout, pixel-perfect alignment)
        egui::TopBottomPanel::bottom("player_bar")
            .exact_height(104.0)
            .frame(
                egui::Frame::none()
                    .fill(SURFACE_LOWEST)
                    .inner_margin(Margin::symmetric(14.0, 10.0)),
            )
            .show(ctx, |ui| {
                let (playing_track, status, liked_ids, shuffle) = {
                    let s = self.shared.lock().unwrap();
                    (
                        s.playing_track.clone(),
                        s.status.clone(),
                        s.liked_ids.clone(),
                        s.shuffle,
                    )
                };

                egui::Frame::none()
                    .fill(SURFACE_HIGH)
                    .rounding(Rounding::same(22.0))
                    .inner_margin(Margin::symmetric(16.0, 10.0))
                    .show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        let total_w = ui.available_width();
                        let bar_h = 64.0;
                        let left_w = (total_w * 0.28).clamp(200.0, 320.0);
                        let right_w = 188.0;
                        let center_w = (total_w - left_w - right_w - 16.0).max(200.0);

                        ui.horizontal_centered(|ui| {
                            ui.spacing_mut().item_spacing.x = 8.0;

                            // 1) Left: Cover + Title/Artist (clickable to expand full player!) + Like
                            ui.allocate_ui_with_layout(
                                vec2(left_w, bar_h),
                                Layout::left_to_right(Align::Center),
                                |ui| {
                                    let art = playing_track.as_ref().and_then(|t| t.artwork_url.as_deref());
                                    let art_rect = self.draw_artwork(ui, art, 48.0, 12.0, &client, ctx);
                                    if playing_track.is_some()
                                        && ui
                                            .interact(art_rect, ui.id().with("expand_art"), egui::Sense::click())
                                            .clicked()
                                    {
                                        self.now_playing_open = !self.now_playing_open;
                                    }
                                    ui.add_space(4.0);
                                    let text_w = (left_w - 94.0).max(60.0);
                                    let text_resp = ui.allocate_ui_with_layout(
                                        vec2(text_w, 46.0),
                                        Layout::top_down(Align::LEFT),
                                        |ui| {
                                            ui.add_space(4.0);
                                            if let Some(t) = &playing_track {
                                                ui.add(
                                                    egui::Label::new(
                                                        RichText::new(&t.title)
                                                            .font(bold_font(13.5))
                                                            .color(ON_SURFACE),
                                                    )
                                                    .truncate(),
                                                );
                                                let sub_text = if status.starts_with("Ошибка")
                                                    || status.starts_with("Загрузка")
                                                {
                                                    &status
                                                } else {
                                                    &t.artist
                                                };
                                                let sub_col = if status.starts_with("Ошибка") {
                                                    ERROR_RED
                                                } else if status.starts_with("Загрузка") {
                                                    PRIMARY
                                                } else {
                                                    ON_SURFACE_VARIANT
                                                };
                                                ui.add(
                                                    egui::Label::new(
                                                        RichText::new(sub_text)
                                                            .size(12.0)
                                                            .color(sub_col),
                                                    )
                                                    .truncate(),
                                                );
                                            } else {
                                                ui.add(
                                                    egui::Label::new(
                                                        RichText::new(&status)
                                                            .size(12.5)
                                                            .color(ON_SURFACE_VARIANT),
                                                    )
                                                    .truncate(),
                                                );
                                            }
                                        },
                                    );
                                    if playing_track.is_some()
                                        && ui
                                            .interact(
                                                text_resp.response.rect,
                                                ui.id().with("expand_txt"),
                                                egui::Sense::click(),
                                            )
                                            .clicked()
                                    {
                                        self.now_playing_open = !self.now_playing_open;
                                    }
                                    if let Some(t) = &playing_track {
                                        let liked = liked_ids.contains(&t.id);
                                        if icons::icon_button(
                                            ui,
                                            28.0,
                                            Color32::TRANSPARENT,
                                            SURFACE_HIGHEST,
                                            |p, c, s, col| icons::draw_heart(p, c, s, col, liked),
                                            if liked { HEART_RED } else { ON_SURFACE_VARIANT },
                                        )
                                        .clicked()
                                        {
                                            self.toggle_like(t.id);
                                        }
                                    }
                                },
                            );

                            // 2) Center: Transport buttons + sleek progress bar
                            ui.allocate_ui_with_layout(
                                vec2(center_w, bar_h),
                                Layout::top_down(Align::Center),
                                |ui| {
                                    ui.spacing_mut().item_spacing.y = 4.0;
                                    // Centered transport row
                                    let btns_w = 30.0 + 32.0 + 38.0 + 32.0 + 24.0;
                                    let pad = ((center_w - btns_w) * 0.5).max(0.0);
                                    ui.horizontal(|ui| {
                                        ui.add_space(pad);
                                        let shuf_col = if shuffle { PRIMARY } else { ON_SURFACE_VARIANT };
                                        if icons::icon_button(
                                            ui,
                                            30.0,
                                            Color32::TRANSPARENT,
                                            SURFACE_HIGHEST,
                                            icons::draw_shuffle,
                                            shuf_col,
                                        )
                                        .clicked()
                                        {
                                            let mut s = self.shared.lock().unwrap();
                                            Self::toggle_shuffle_queue(&mut s);
                                        }
                                        if icons::icon_button(
                                            ui,
                                            32.0,
                                            Color32::TRANSPARENT,
                                            SURFACE_HIGHEST,
                                            icons::draw_prev,
                                            ON_SURFACE,
                                        )
                                        .clicked()
                                        {
                                            self.play_offset(-1);
                                        }
                                        let paused = self.player.is_paused();
                                        if icons::icon_button(
                                            ui,
                                            38.0,
                                            PRIMARY,
                                            ON_PRIMARY_CONTAINER,
                                            if paused { icons::draw_play } else { icons::draw_pause },
                                            ON_PRIMARY,
                                        )
                                        .clicked()
                                        {
                                            self.player.toggle_pause();
                                        }
                                        if icons::icon_button(
                                            ui,
                                            32.0,
                                            Color32::TRANSPARENT,
                                            SURFACE_HIGHEST,
                                            icons::draw_next,
                                            ON_SURFACE,
                                        )
                                        .clicked()
                                        {
                                            self.play_offset(1);
                                        }
                                    });

                                    // Centered progress bar row
                                    if let Some(t) = &playing_track {
                                        let total_s = (t.duration_ms as f32 / 1000.0).max(1.0);
                                        let pos_s = self.player.position().as_secs_f32().min(total_s);
                                        let bar_w = (center_w - 92.0).clamp(100.0, 380.0);
                                        let row_w = bar_w + 76.0;
                                        let rpad = ((center_w - row_w) * 0.5).max(0.0);
                                        ui.horizontal(|ui| {
                                            ui.add_space(rpad);
                                            ui.allocate_ui_with_layout(
                                                vec2(32.0, 14.0),
                                                Layout::right_to_left(Align::Center),
                                                |ui| {
                                                    ui.label(
                                                        RichText::new(fmt_sec(pos_s as u64))
                                                            .size(11.0)
                                                            .color(ON_SURFACE_VARIANT),
                                                    );
                                                },
                                            );
                                            if let Some(new_val) = m3_bar(ui, bar_w, pos_s / total_s) {
                                                self.player
                                                    .try_seek(Duration::from_secs_f32(new_val * total_s));
                                            }
                                            ui.allocate_ui_with_layout(
                                                vec2(32.0, 14.0),
                                                Layout::left_to_right(Align::Center),
                                                |ui| {
                                                    ui.label(
                                                        RichText::new(fmt_sec(total_s as u64))
                                                            .size(11.0)
                                                            .color(ON_SURFACE_VARIANT),
                                                    );
                                                },
                                            );
                                        });
                                    }
                                },
                            );

                            // 3) Right: Expand button + Volume icon + sleek M3 volume bar
                            ui.allocate_ui_with_layout(
                                vec2(right_w, bar_h),
                                Layout::right_to_left(Align::Center),
                                |ui| {
                                    if playing_track.is_some() {
                                        let open = self.now_playing_open;
                                        if icons::icon_button(
                                            ui,
                                            28.0,
                                            SURFACE_HIGHEST,
                                            PRIMARY_CONTAINER,
                                            if open {
                                                icons::draw_chevron_down
                                            } else {
                                                icons::draw_chevron_up
                                            },
                                            PRIMARY,
                                        )
                                        .on_hover_text(if open {
                                            "Свернуть плеер"
                                        } else {
                                            "Развернуть плеер"
                                        })
                                        .clicked()
                                        {
                                            self.now_playing_open = !self.now_playing_open;
                                        }
                                    }
                                    ui.add_space(2.0);
                                    if let Some(v) = m3_bar(ui, 92.0, self.player.volume) {
                                        self.player.set_volume(v);
                                        self.cfg.volume = v;
                                        self.cfg.save();
                                    }
                                    ui.add_space(2.0);
                                    let (vr, _) = ui.allocate_exact_size(vec2(22.0, 22.0), egui::Sense::hover());
                                    icons::draw_volume(ui.painter(), vr.center(), 18.0, ON_SURFACE_VARIANT);
                                },
                            );
                        });
                    });
            });

        // Exit cleanly if updater launched an installer/replacement script
        if self.shared.lock().unwrap().should_exit_for_update {
            ctx.send_viewport_cmd(egui::ViewportCommand::Close);
            return;
        }

        // Main Content Area (or Full-Window Now Playing overlay)
        egui::CentralPanel::default()
            .frame(egui::Frame::none().fill(BG).inner_margin(Margin::symmetric(24.0, 20.0)))
            .show(ctx, |ui| {
                // Sleek update banner if a newer GitHub Release exists
                let (upd_opt, upd_busy, upd_done, upd_total) = {
                    let s = self.shared.lock().unwrap();
                    (
                        s.update_available.clone(),
                        s.update_busy,
                        s.update_downloaded,
                        s.update_total,
                    )
                };
                if let Some(upd) = upd_opt {
                    egui::Frame::none()
                        .fill(PRIMARY_CONTAINER)
                        .rounding(Rounding::same(16.0))
                        .inner_margin(Margin::symmetric(16.0, 10.0))
                        .show(ui, |ui| {
                            ui.set_width(ui.available_width());
                            ui.horizontal(|ui| {
                                let title_txt = if upd_busy && upd_total > 0 {
                                    let pct = (upd_done as f64 / upd_total as f64 * 100.0).clamp(0.0, 100.0);
                                    format!(
                                        "Обновление v{} — {:.1} / {:.1} МБ ({:.0}%)",
                                        upd.version,
                                        upd_done as f64 / (1024.0 * 1024.0),
                                        upd_total as f64 / (1024.0 * 1024.0),
                                        pct
                                    )
                                } else if upd_busy {
                                    format!(
                                        "Обновление v{} — {:.1} МБ...",
                                        upd.version,
                                        upd_done as f64 / (1024.0 * 1024.0)
                                    )
                                } else {
                                    format!("Доступно обновление v{}", upd.version)
                                };
                                ui.label(
                                    RichText::new(title_txt)
                                        .font(bold_font(13.5))
                                        .color(ON_PRIMARY_CONTAINER),
                                );
                                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                                    let lbl = if upd_busy { "Скачиваю..." } else { "Обновить" };
                                    if ui
                                        .add_enabled(
                                            !upd_busy,
                                            egui::Button::new(RichText::new(lbl).font(bold_font(13.0)).color(ON_PRIMARY))
                                                .fill(PRIMARY)
                                                .rounding(Rounding::same(16.0)),
                                        )
                                        .clicked()
                                    {
                                        self.install_update_async(upd);
                                    }
                                });
                            });
                            if upd_busy {
                                ui.add_space(6.0);
                                let frac = if upd_total > 0 {
                                    (upd_done as f32 / upd_total as f32).clamp(0.0, 1.0)
                                } else {
                                    0.0
                                };
                                let mut bar = egui::ProgressBar::new(frac)
                                    .desired_height(6.0)
                                    .rounding(Rounding::same(3.0))
                                    .fill(PRIMARY);
                                if upd_total == 0 {
                                    bar = bar.animate(true);
                                }
                                ui.add(bar);
                            }
                        });
                    ui.add_space(10.0);
                }

                if self.now_playing_open {
                    self.render_now_playing_fullscreen(ui, &client, ctx);
                } else {
                    egui::ScrollArea::vertical().auto_shrink([false, false]).show(ui, |ui| match self.tab {
                        Tab::Home => self.render_home(ui, &client, ctx),
                        Tab::Search => self.render_search(ui, &client, ctx),
                        Tab::Library => self.render_library(ui, &client, ctx),
                        Tab::Settings => self.render_settings(ui),
                    });
                }
            });
    }
}

impl ShadowCloudDesktop {
    fn render_track_card(
        &mut self,
        ui: &mut egui::Ui,
        track: &Track,
        queue: &[Track],
        client: &SoundCloudClient,
        ctx: &egui::Context,
    ) {
        let card_w = 166.0;
        let (rect, resp) = ui.allocate_exact_size(vec2(card_w, 224.0), egui::Sense::click());
        let bg = if resp.hovered() { SURFACE_HIGH } else { SURFACE_LOW };
        ui.painter().rect_filled(rect, 18.0, bg);
        if resp.hovered() {
            ui.painter()
                .rect_stroke(rect, 18.0, Stroke::new(1.0_f32, PRIMARY.linear_multiply(0.35)));
        }

        let art_rect = Rect::from_min_size(rect.min + vec2(10.0, 10.0), vec2(card_w - 20.0, card_w - 20.0));
        let tex_id = track
            .artwork_url
            .as_deref()
            .and_then(|u| self.covers.get_or_fetch(u, client, self.rt.handle(), ctx).map(|t| t.id()));
        if let Some(tid) = tex_id {
            ui.painter().image(
                tid,
                art_rect,
                Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0)),
                Color32::WHITE,
            );
        } else {
            ui.painter().rect_filled(art_rect, 14.0, SURFACE_HIGH);
            icons::draw_music_note(ui.painter(), art_rect.center(), 48.0, PRIMARY.linear_multiply(0.55));
        }

        if resp.hovered() {
            let btn_c = pos2(art_rect.right() - 24.0, art_rect.bottom() - 24.0);
            ui.painter().circle_filled(btn_c, 20.0, PRIMARY);
            icons::draw_play(ui.painter(), btn_c, 18.0, ON_PRIMARY);
        }

        let title = truncate_chars(&track.title, 20);
        let artist = truncate_chars(&track.artist, 22);
        ui.painter().text(
            pos2(rect.left() + 12.0, art_rect.bottom() + 16.0),
            egui::Align2::LEFT_CENTER,
            title,
            bold_font(13.5),
            ON_SURFACE,
        );
        ui.painter().text(
            pos2(rect.left() + 12.0, art_rect.bottom() + 36.0),
            egui::Align2::LEFT_CENTER,
            artist,
            egui::FontId::proportional(12.0),
            ON_SURFACE_VARIANT,
        );

        if resp.clicked() {
            self.play_track(track.clone(), queue.to_vec());
        }
    }

    fn render_track_row(
        &mut self,
        ui: &mut egui::Ui,
        track: &Track,
        queue: &[Track],
        client: &SoundCloudClient,
        ctx: &egui::Context,
        active_id: Option<u64>,
        liked_ids: &HashSet<u64>,
    ) {
        let is_active = active_id == Some(track.id);
        let liked = liked_ids.contains(&track.id);
        let w = ui.available_width();
        let (rect, resp) = ui.allocate_exact_size(vec2(w, 64.0), egui::Sense::click());
        let bg = if is_active {
            PRIMARY_CONTAINER.linear_multiply(0.45)
        } else if resp.hovered() {
            SURFACE_HIGH
        } else {
            SURFACE_LOW
        };
        ui.painter().rect_filled(rect, 16.0, bg);
        if is_active {
            ui.painter()
                .rect_stroke(rect, 16.0, Stroke::new(1.0_f32, PRIMARY.linear_multiply(0.5)));
        }

        // Cover art
        let art_rect = Rect::from_min_size(rect.min + vec2(10.0, 8.0), vec2(48.0, 48.0));
        let tex_id = track
            .artwork_url
            .as_deref()
            .and_then(|u| self.covers.get_or_fetch(u, client, self.rt.handle(), ctx).map(|t| t.id()));
        if let Some(tid) = tex_id {
            ui.painter().image(
                tid,
                art_rect,
                Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0)),
                Color32::WHITE,
            );
        } else {
            ui.painter().rect_filled(art_rect, 10.0, SURFACE_HIGH);
            icons::draw_music_note(ui.painter(), art_rect.center(), 20.0, PRIMARY.linear_multiply(0.55));
        }

        if resp.hovered() || is_active {
            ui.painter()
                .rect_filled(art_rect, 10.0, Color32::from_black_alpha(120));
            icons::draw_play(ui.painter(), art_rect.center(), 18.0, PRIMARY);
        }

        // Title & artist
        let title_col = if is_active { PRIMARY } else { ON_SURFACE };
        ui.painter().text(
            pos2(art_rect.right() + 14.0, rect.center().y - 9.0),
            egui::Align2::LEFT_CENTER,
            truncate_chars(&track.title, 62),
            bold_font(14.0),
            title_col,
        );
        let dur = fmt_sec(track.duration_ms / 1000);
        ui.painter().text(
            pos2(art_rect.right() + 14.0, rect.center().y + 10.0),
            egui::Align2::LEFT_CENTER,
            format!("{}  •  {}", truncate_chars(&track.artist, 40), dur),
            egui::FontId::proportional(12.0),
            ON_SURFACE_VARIANT,
        );

        // Heart button on the right (always visible — works locally even without account!)
        let heart_rect = Rect::from_center_size(pos2(rect.right() - 28.0, rect.center().y), vec2(32.0, 32.0));
        let mut clicked_heart = false;
        let h_resp = ui.interact(heart_rect, ui.id().with(("heart", track.id)), egui::Sense::click());
        if h_resp.hovered() {
            ui.painter().circle_filled(heart_rect.center(), 16.0, SURFACE_HIGHEST);
        }
        icons::draw_heart(
            ui.painter(),
            heart_rect.center(),
            17.0,
            if liked { HEART_RED } else { ON_SURFACE_VARIANT },
            liked,
        );
        if h_resp.clicked() {
            clicked_heart = true;
            self.toggle_like(track.id);
        }

        if resp.clicked() && !clicked_heart {
            self.play_track(track.clone(), queue.to_vec());
        }
        ui.add_space(6.0);
    }

    fn render_home(&mut self, ui: &mut egui::Ui, client: &SoundCloudClient, ctx: &egui::Context) {
        ui.horizontal(|ui| {
            ui.label(
                RichText::new(i18n::tr(i18n::resolve_is_ru(&self.cfg.language), "Главная", "Home"))
                    .font(bold_font(28.0))
                    .color(ON_SURFACE),
            );
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                if icons::icon_button(
                    ui,
                    36.0,
                    SURFACE_HIGH,
                    PRIMARY_CONTAINER,
                    icons::draw_refresh,
                    PRIMARY,
                )
                .clicked()
                {
                    self.load_charts();
                }
            });
        });

        ui.add_space(12.0);

        // Pill Genre Filter Chips
        ui.horizontal_wrapped(|ui| {
            for (g, label) in [
                ("all-music", "Все"),
                ("hiphoprap", "Hip-Hop"),
                ("danceedm", "Electronic"),
                ("phonk", "Phonk"),
                ("trap", "Trap"),
                ("rock", "Rock"),
                ("pop", "Pop"),
                ("ambient", "Ambient"),
            ] {
                let active = self.genre == g;
                let btn = egui::Button::new(
                    RichText::new(label)
                        .color(if active { ON_PRIMARY_CONTAINER } else { ON_SURFACE_VARIANT })
                        .font(if active { bold_font(13.0) } else { egui::FontId::proportional(13.0) }),
                )
                .fill(if active { PRIMARY_CONTAINER } else { SURFACE_HIGH })
                .rounding(Rounding::same(18.0))
                .stroke(if active {
                    Stroke::NONE
                } else {
                    Stroke::new(1.0_f32, OUTLINE_VARIANT.linear_multiply(0.5))
                })
                .min_size(vec2(0.0, 34.0));
                if ui.add(btn).clicked() && !active {
                    self.genre = g.into();
                    self.load_charts();
                }
            }
        });

        ui.add_space(20.0);

        let (tracks, loading, active_id, liked_ids) = {
            let s = self.shared.lock().unwrap();
            (
                s.charts.clone(),
                s.loading,
                s.playing_track.as_ref().map(|t| t.id),
                s.liked_ids.clone(),
            )
        };

        if loading && tracks.is_empty() {
            ui.label(RichText::new("Загрузка треков...").color(ON_SURFACE_VARIANT));
            return;
        }

        // Featured Horizontal Carousel
        ui.label(RichText::new("В тренде").font(bold_font(19.0)).color(ON_SURFACE));
        ui.add_space(10.0);
        egui::ScrollArea::horizontal()
            .id_salt("trending_carousel")
            .show(ui, |ui| {
                ui.horizontal(|ui| {
                    for t in tracks.iter().take(12) {
                        self.render_track_card(ui, t, &tracks, client, ctx);
                        ui.add_space(10.0);
                    }
                });
            });

        // Radio stations (like Android HomeScreen)
        ui.add_space(18.0);
        ui.label(RichText::new("Радиостанции").font(bold_font(19.0)).color(ON_SURFACE));
        ui.add_space(8.0);
        egui::ScrollArea::horizontal()
            .id_salt("radio_chips")
            .show(ui, |ui| {
                ui.horizontal(|ui| {
                    for (label, query) in [
                        ("Вечеринка", "party club"),
                        ("Deep House", "deep house"),
                        ("Hip-Hop Mix", "hip hop mix"),
                        ("Lo-Fi Chill", "lofi chill beats"),
                        ("Phonk", "phonk drift"),
                        ("Cyberpunk", "cyberpunk synthwave"),
                    ] {
                        let btn = egui::Button::new(
                            RichText::new(label).color(ON_PRIMARY_CONTAINER).font(bold_font(13.0)),
                        )
                        .fill(PRIMARY_CONTAINER.linear_multiply(0.7))
                        .rounding(Rounding::same(18.0))
                        .min_size(vec2(0.0, 34.0));
                        if ui.add(btn).clicked() {
                            self.search_query = query.into();
                            self.tab = Tab::Search;
                            self.run_search();
                        }
                    }
                });
            });

        let stream_tracks = self.shared.lock().unwrap().stream_tracks.clone();
        if !stream_tracks.is_empty() {
            ui.add_space(20.0);
            ui.label(
                RichText::new("Новинки из ваших подписок")
                    .font(bold_font(19.0))
                    .color(ON_SURFACE),
            );
            ui.add_space(8.0);
            for t in stream_tracks.iter().take(6) {
                self.render_track_row(ui, t, &stream_tracks, client, ctx, active_id, &liked_ids);
            }
        }

        ui.add_space(22.0);
        ui.label(RichText::new("Все треки чарта").font(bold_font(19.0)).color(ON_SURFACE));
        ui.add_space(10.0);
        for t in &tracks {
            self.render_track_row(ui, t, &tracks, client, ctx, active_id, &liked_ids);
        }
    }

    fn render_search(&mut self, ui: &mut egui::Ui, client: &SoundCloudClient, ctx: &egui::Context) {
        ui.label(
            RichText::new(i18n::tr(i18n::resolve_is_ru(&self.cfg.language), "Поиск", "Search"))
                .font(bold_font(28.0))
                .color(ON_SURFACE),
        );
        ui.add_space(14.0);

        egui::Frame::none()
            .fill(SURFACE_HIGH)
            .rounding(Rounding::same(26.0))
            .inner_margin(Margin::symmetric(16.0, 8.0))
            .show(ui, |ui| {
                ui.horizontal(|ui| {
                    let (sr, _) = ui.allocate_exact_size(vec2(22.0, 22.0), egui::Sense::hover());
                    icons::draw_search(ui.painter(), sr.center(), 18.0, PRIMARY);
                    let resp = ui.add(
                        egui::TextEdit::singleline(&mut self.search_query)
                            .hint_text("Трек, исполнитель или жанр...")
                            .frame(false)
                            .desired_width((ui.available_width() - 100.0).max(160.0)),
                    );
                    if (resp.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter)))
                        || ui
                            .add(
                                egui::Button::new(
                                    RichText::new("Найти").font(bold_font(13.5)).color(ON_PRIMARY),
                                )
                                .fill(PRIMARY)
                                .rounding(Rounding::same(18.0)),
                            )
                            .clicked()
                    {
                        self.run_search();
                    }
                });
            });

        ui.add_space(18.0);
        let (tracks, active_id, liked_ids) = {
            let s = self.shared.lock().unwrap();
            (
                s.search_results.clone(),
                s.playing_track.as_ref().map(|t| t.id),
                s.liked_ids.clone(),
            )
        };
        if tracks.is_empty() {
            ui.label(
                RichText::new("Введите запрос выше, чтобы найти музыку в SoundCloud.")
                    .color(ON_SURFACE_VARIANT),
            );
        }
        for t in &tracks {
            self.render_track_row(ui, t, &tracks, client, ctx, active_id, &liked_ids);
        }
    }

    fn render_library(&mut self, ui: &mut egui::Ui, client: &SoundCloudClient, ctx: &egui::Context) {
        ui.label(
            RichText::new(i18n::tr(i18n::resolve_is_ru(&self.cfg.language), "Медиатека", "Library"))
                .font(bold_font(28.0))
                .color(ON_SURFACE),
        );
        ui.add_space(12.0);

        // Segmented pills (Лайки and Скачанные work locally even without an account!)
        ui.horizontal(|ui| {
            for (lt, label) in [
                (LibTab::Likes, "Лайки"),
                (LibTab::Playlists, "Плейлисты"),
                (LibTab::Downloads, "Скачанные"),
            ] {
                let active = self.lib_tab == lt;
                let btn = egui::Button::new(
                    RichText::new(label)
                        .color(if active { ON_PRIMARY_CONTAINER } else { ON_SURFACE_VARIANT })
                        .font(if active { bold_font(13.5) } else { egui::FontId::proportional(13.5) }),
                )
                .fill(if active { PRIMARY_CONTAINER } else { SURFACE_HIGH })
                .rounding(Rounding::same(20.0))
                .min_size(vec2(120.0, 36.0));
                if ui.add(btn).clicked() && !active {
                    self.lib_tab = lt;
                    if self.cfg.oauth_token.is_some() {
                        if lt == LibTab::Likes {
                            self.load_likes();
                        } else {
                            self.load_playlists();
                        }
                    }
                }
            }
        });

        ui.add_space(14.0);
        let (active_id, liked_ids) = {
            let s = self.shared.lock().unwrap();
            (s.playing_track.as_ref().map(|t| t.id), s.liked_ids.clone())
        };

        match self.lib_tab {
            LibTab::Likes => {
                let likes = self.shared.lock().unwrap().likes.clone();
                if !likes.is_empty() {
                    ui.horizontal(|ui| {
                        if ui
                            .add(
                                egui::Button::new(
                                    RichText::new("Слушать всё").font(bold_font(13.5)).color(ON_PRIMARY),
                                )
                                .fill(PRIMARY)
                                .rounding(Rounding::same(20.0))
                                .min_size(vec2(140.0, 38.0)),
                            )
                            .clicked()
                        {
                            self.play_track(likes[0].clone(), likes.clone());
                        }
                        if ui
                            .add(
                                egui::Button::new(
                                    RichText::new("Перемешать").font(bold_font(13.5)).color(ON_PRIMARY_CONTAINER),
                                )
                                .fill(SECONDARY_CONTAINER)
                                .rounding(Rounding::same(20.0))
                                .min_size(vec2(140.0, 38.0)),
                            )
                            .clicked()
                        {
                            let mut shuffled = likes.clone();
                            shuffled.shuffle(&mut rand::thread_rng());
                            self.shared.lock().unwrap().shuffle = true;
                            self.play_track(shuffled[0].clone(), shuffled);
                        }
                    });
                    ui.add_space(12.0);
                }
                for t in &likes {
                    self.render_track_row(ui, t, &likes, client, ctx, active_id, &liked_ids);
                }
            }
            LibTab::Downloads => {
                let dls = self.cfg.downloads.clone();
                ui.horizontal(|ui| {
                    if !dls.is_empty() {
                        let tracks: Vec<Track> = dls.iter().map(|d| d.track.clone()).collect();
                        if ui
                            .add(
                                egui::Button::new(
                                    RichText::new("Слушать всё").font(bold_font(13.5)).color(ON_PRIMARY),
                                )
                                .fill(PRIMARY)
                                .rounding(Rounding::same(20.0))
                                .min_size(vec2(140.0, 38.0)),
                            )
                            .clicked()
                        {
                            self.play_track(tracks[0].clone(), tracks.clone());
                        }
                        if ui
                            .add(
                                egui::Button::new(
                                    RichText::new("Перемешать")
                                        .font(bold_font(13.5))
                                        .color(ON_PRIMARY_CONTAINER),
                                )
                                .fill(SECONDARY_CONTAINER)
                                .rounding(Rounding::same(20.0))
                                .min_size(vec2(140.0, 38.0)),
                            )
                            .clicked()
                        {
                            let mut shuffled = tracks.clone();
                            shuffled.shuffle(&mut rand::thread_rng());
                            {
                                let mut s = self.shared.lock().unwrap();
                                s.unshuffled_queue = tracks;
                                s.shuffle = true;
                            }
                            self.play_track(shuffled[0].clone(), shuffled);
                        }
                    }
                    if ui
                        .add(
                            egui::Button::new(
                                RichText::new("Открыть папку")
                                    .font(bold_font(13.0))
                                    .color(ON_PRIMARY_CONTAINER),
                            )
                            .fill(SURFACE_HIGH)
                            .rounding(Rounding::same(20.0))
                            .min_size(vec2(140.0, 38.0)),
                        )
                        .clicked()
                    {
                        let _ = open::that(config::AppConfig::downloads_dir());
                    }
                });
                ui.add_space(12.0);
                if dls.is_empty() {
                    ui.label(
                        RichText::new("Скачанных треков пока нет. Нажмите иконку загрузки в плеере, чтобы слушать офлайн.")
                            .color(ON_SURFACE_VARIANT),
                    );
                } else {
                    let tracks: Vec<Track> = dls.iter().map(|d| d.track.clone()).collect();
                    let mut remove_id: Option<u64> = None;
                    for dl in &dls {
                        ui.horizontal(|ui| {
                            ui.allocate_ui(vec2((ui.available_width() - 42.0).max(160.0), 66.0), |ui| {
                                self.render_track_row(ui, &dl.track, &tracks, client, ctx, active_id, &liked_ids);
                            });
                            if icons::icon_button(
                                ui,
                                32.0,
                                SURFACE_HIGH,
                                PRIMARY_CONTAINER,
                                icons::draw_delete,
                                ON_SURFACE_VARIANT,
                            )
                            .on_hover_text("Удалить загрузку")
                            .clicked()
                            {
                                remove_id = Some(dl.track.id);
                            }
                        });
                    }
                    if let Some(id) = remove_id {
                        if let Some(pos) = self.cfg.downloads.iter().position(|d| d.track.id == id) {
                            let entry = self.cfg.downloads.remove(pos);
                            let _ = std::fs::remove_file(&entry.path);
                            self.cfg.save();
                        }
                    }
                }
            }
            LibTab::Playlists => {
                let (pls, selected, sel_tracks) = {
                    let s = self.shared.lock().unwrap();
                    (
                        s.playlists.clone(),
                        s.selected_playlist.clone(),
                        s.selected_playlist_tracks.clone(),
                    )
                };
                if let Some(p) = selected {
                    ui.horizontal(|ui| {
                        if icons::icon_button(
                            ui,
                            36.0,
                            SURFACE_HIGH,
                            PRIMARY_CONTAINER,
                            icons::draw_back,
                            ON_SURFACE,
                        )
                        .clicked()
                        {
                            self.shared.lock().unwrap().selected_playlist = None;
                        }
                        ui.label(RichText::new(&p.title).font(bold_font(20.0)).color(PRIMARY));
                    });
                    ui.add_space(10.0);
                    if !sel_tracks.is_empty() {
                        ui.horizontal(|ui| {
                            if ui
                                .add(
                                    egui::Button::new(
                                        RichText::new("Слушать всё").font(bold_font(13.5)).color(ON_PRIMARY),
                                    )
                                    .fill(PRIMARY)
                                    .rounding(Rounding::same(20.0))
                                    .min_size(vec2(140.0, 38.0)),
                                )
                                .clicked()
                            {
                                self.play_track(sel_tracks[0].clone(), sel_tracks.clone());
                            }
                            if ui
                                .add(
                                    egui::Button::new(
                                        RichText::new("Перемешать")
                                            .font(bold_font(13.5))
                                            .color(ON_PRIMARY_CONTAINER),
                                    )
                                    .fill(SECONDARY_CONTAINER)
                                    .rounding(Rounding::same(20.0))
                                    .min_size(vec2(140.0, 38.0)),
                                )
                                .clicked()
                            {
                                let mut shuffled = sel_tracks.clone();
                                shuffled.shuffle(&mut rand::thread_rng());
                                self.shared.lock().unwrap().shuffle = true;
                                self.play_track(shuffled[0].clone(), shuffled);
                            }
                        });
                        ui.add_space(10.0);
                    }
                    ui.add_space(4.0);
                    for t in &sel_tracks {
                        self.render_track_row(ui, t, &sel_tracks, client, ctx, active_id, &liked_ids);
                    }
                } else {
                    ui.horizontal_wrapped(|ui| {
                        for p in &pls {
                            let (rect, resp) =
                                ui.allocate_exact_size(vec2(176.0, 224.0), egui::Sense::click());
                            ui.painter().rect_filled(
                                rect,
                                18.0,
                                if resp.hovered() { SURFACE_HIGH } else { SURFACE_LOW },
                            );
                            let art_rect = Rect::from_min_size(rect.min + vec2(10.0, 10.0), vec2(156.0, 156.0));
                            let tex_id = p.artwork_url.as_deref().and_then(|u| {
                                self.covers.get_or_fetch(u, client, self.rt.handle(), ctx).map(|t| t.id())
                            });
                            if let Some(tid) = tex_id {
                                ui.painter().image(
                                    tid,
                                    art_rect,
                                    Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0)),
                                    Color32::WHITE,
                                );
                            } else {
                                ui.painter().rect_filled(art_rect, 14.0, SURFACE_HIGH);
                                icons::draw_library(ui.painter(), art_rect.center(), 42.0, PRIMARY.linear_multiply(0.6));
                            }
                            ui.painter().text(
                                pos2(rect.left() + 12.0, art_rect.bottom() + 16.0),
                                egui::Align2::LEFT_CENTER,
                                truncate_chars(&p.title, 20),
                                bold_font(13.5),
                                ON_SURFACE,
                            );
                            ui.painter().text(
                                pos2(rect.left() + 12.0, art_rect.bottom() + 36.0),
                                egui::Align2::LEFT_CENTER,
                                format!("{} треков", p.track_count),
                                egui::FontId::proportional(12.0),
                                ON_SURFACE_VARIANT,
                            );
                            if resp.clicked() {
                                let c = self.client();
                                let sh = self.shared.clone();
                                let pc = p.clone();
                                sh.lock().unwrap().selected_playlist = Some(pc.clone());
                                self.rt.spawn(async move {
                                    if let Ok(tr) = c.playlist_tracks(pc.id).await {
                                        sh.lock().unwrap().selected_playlist_tracks = tr;
                                    }
                                });
                            }
                            ui.add_space(10.0);
                        }
                    });
                }
            }
        }
    }

    fn render_now_playing_fullscreen(
        &mut self,
        ui: &mut egui::Ui,
        client: &SoundCloudClient,
        ctx: &egui::Context,
    ) {
        let (playing_track, liked_ids, shuffle) = {
            let s = self.shared.lock().unwrap();
            (s.playing_track.clone(), s.liked_ids.clone(), s.shuffle)
        };
        let Some(track) = playing_track else {
            self.now_playing_open = false;
            return;
        };

        // Top bar with collapse button
        ui.horizontal(|ui| {
            if icons::icon_button(
                ui,
                38.0,
                SURFACE_HIGH,
                PRIMARY_CONTAINER,
                icons::draw_chevron_down,
                ON_SURFACE,
            )
            .clicked()
            {
                self.now_playing_open = false;
            }
            ui.add_space(8.0);
            ui.label(
                RichText::new("СЕЙЧАС ИГРАЕТ")
                    .font(bold_font(12.5))
                    .color(PRIMARY),
            );
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                let liked = liked_ids.contains(&track.id);
                if icons::icon_button(
                    ui,
                    38.0,
                    SURFACE_HIGH,
                    PRIMARY_CONTAINER,
                    |p, c, s, col| icons::draw_heart(p, c, s, col, liked),
                    if liked { HEART_RED } else { ON_SURFACE_VARIANT },
                )
                .clicked()
                {
                    self.toggle_like(track.id);
                }
                let is_dl = self.cfg.downloads.iter().any(|d| d.track.id == track.id);
                if icons::icon_button(
                    ui,
                    38.0,
                    SURFACE_HIGH,
                    PRIMARY_CONTAINER,
                    |p, c, s, col| icons::draw_download(p, c, s, col, is_dl),
                    if is_dl { PRIMARY } else { ON_SURFACE_VARIANT },
                )
                .on_hover_text(if is_dl { "Удалить загрузку" } else { "Скачать трек" })
                .clicked()
                {
                    self.download_track(track.clone());
                }
            });
        });

        let avail_h = ui.available_height();
        let art_size = (avail_h * 0.50).clamp(180.0, 340.0);
        ui.add_space(((avail_h - art_size - 210.0) * 0.35).max(12.0));

        ui.vertical_centered(|ui| {
            // Big centered album art with soft purple frame
            let art_rect = self.draw_artwork(ui, track.artwork_url.as_deref(), art_size, 24.0, client, ctx);
            ui.painter()
                .rect_stroke(art_rect, 24.0, Stroke::new(2.0_f32, PRIMARY.linear_multiply(0.35)));

            ui.add_space(20.0);
            ui.label(RichText::new(&track.title).font(bold_font(24.0)).color(ON_SURFACE));
            ui.add_space(4.0);
            ui.label(RichText::new(&track.artist).size(15.5).color(PRIMARY));

            ui.add_space(20.0);
            let total_s = (track.duration_ms as f32 / 1000.0).max(1.0);
            let pos_s = self.player.position().as_secs_f32().min(total_s);
            let bar_w = (ui.available_width() * 0.68).clamp(240.0, 560.0);
            if let Some(new_val) = m3_bar(ui, bar_w, pos_s / total_s) {
                self.player.try_seek(Duration::from_secs_f32(new_val * total_s));
            }
            ui.allocate_ui_with_layout(vec2(bar_w, 18.0), Layout::left_to_right(Align::Center), |ui| {
                ui.label(RichText::new(fmt_sec(pos_s as u64)).size(12.0).color(ON_SURFACE_VARIANT));
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    ui.label(RichText::new(fmt_sec(total_s as u64)).size(12.0).color(ON_SURFACE_VARIANT));
                });
            });

            ui.add_space(16.0);
            let row_w = 40.0 + 48.0 + 64.0 + 48.0 + 36.0;
            ui.allocate_ui_with_layout(vec2(row_w, 68.0), Layout::left_to_right(Align::Center), |ui| {
                ui.spacing_mut().item_spacing.x = 12.0;
                if icons::icon_button(
                    ui,
                    40.0,
                    Color32::TRANSPARENT,
                    SURFACE_HIGH,
                    icons::draw_shuffle,
                    if shuffle { PRIMARY } else { ON_SURFACE_VARIANT },
                )
                .clicked()
                {
                    let mut s = self.shared.lock().unwrap();
                    Self::toggle_shuffle_queue(&mut s);
                }
                if icons::icon_button(ui, 48.0, SURFACE_HIGH, PRIMARY_CONTAINER, icons::draw_prev, ON_SURFACE).clicked() {
                    self.play_offset(-1);
                }
                let paused = self.player.is_paused();
                if icons::icon_button(
                    ui,
                    64.0,
                    PRIMARY,
                    ON_PRIMARY_CONTAINER,
                    if paused { icons::draw_play } else { icons::draw_pause },
                    ON_PRIMARY,
                )
                .clicked()
                {
                    self.player.toggle_pause();
                }
                if icons::icon_button(ui, 48.0, SURFACE_HIGH, PRIMARY_CONTAINER, icons::draw_next, ON_SURFACE).clicked() {
                    self.play_offset(1);
                }
            });
        });
    }

    fn render_settings(&mut self, ui: &mut egui::Ui) {
        let is_ru = i18n::resolve_is_ru(&self.cfg.language);
        ui.label(
            RichText::new(i18n::tr(is_ru, "Настройки", "Settings"))
                .font(bold_font(28.0))
                .color(ON_SURFACE),
        );
        ui.add_space(14.0);

        // Language Card
        egui::Frame::none()
            .fill(SURFACE_LOW)
            .rounding(Rounding::same(22.0))
            .inner_margin(Margin::same(20.0))
            .show(ui, |ui| {
                ui.set_width(ui.available_width());
                ui.label(
                    RichText::new(i18n::tr(is_ru, "Язык интерфейса", "App Language"))
                        .font(bold_font(17.0))
                        .color(PRIMARY),
                );
                ui.add_space(4.0);
                ui.label(
                    RichText::new(i18n::tr(
                        is_ru,
                        "Авто: русский для RU, английский для остальных языков",
                        "Auto: Russian for RU system locale, English otherwise",
                    ))
                    .color(ON_SURFACE_VARIANT)
                    .size(12.5),
                );
                ui.add_space(8.0);
                ui.horizontal(|ui| {
                    for (code, label) in [
                        ("system", i18n::tr(is_ru, "Система", "System")),
                        ("ru", "Русский"),
                        ("en", "English"),
                    ] {
                        let active = self.cfg.language.eq_ignore_ascii_case(code);
                        let fill = if active { PRIMARY_CONTAINER } else { SURFACE_HIGH };
                        let fg = if active { ON_PRIMARY_CONTAINER } else { ON_SURFACE };
                        if ui
                            .add(egui::Button::new(RichText::new(label).color(fg)).fill(fill).rounding(16.0))
                            .clicked()
                        {
                            self.cfg.language = code.to_string();
                            self.cfg.save();
                        }
                    }
                });
            });
        ui.add_space(14.0);

        // Updates Card
        egui::Frame::none()
            .fill(SURFACE_LOW)
            .rounding(Rounding::same(22.0))
            .inner_margin(Margin::same(20.0))
            .show(ui, |ui| {
                ui.set_width(ui.available_width());
                let edition = if updater::is_installer_build() {
                    "Installer"
                } else {
                    "Portable"
                };
                ui.label(
                    RichText::new(format!(
                        "{} — v{} ({edition})",
                        i18n::tr(is_ru, "Обновления", "Updates"),
                        updater::CURRENT_VERSION
                    ))
                    .font(bold_font(17.0))
                    .color(PRIMARY),
                );
                ui.add_space(6.0);
                let (upd_opt, upd_status, upd_busy, upd_done, upd_total) = {
                    let s = self.shared.lock().unwrap();
                    (
                        s.update_available.clone(),
                        s.update_status.clone(),
                        s.update_busy,
                        s.update_downloaded,
                        s.update_total,
                    )
                };
                if !upd_status.is_empty() {
                    ui.label(RichText::new(&upd_status).color(ON_SURFACE_VARIANT).size(13.0));
                    ui.add_space(8.0);
                }
                if upd_busy {
                    let frac = if upd_total > 0 {
                        (upd_done as f32 / upd_total as f32).clamp(0.0, 1.0)
                    } else {
                        0.0
                    };
                    let mut bar = egui::ProgressBar::new(frac)
                        .desired_height(8.0)
                        .rounding(Rounding::same(4.0))
                        .fill(PRIMARY);
                    if upd_total > 0 {
                        bar = bar.text(format!("{:.0}%", frac * 100.0));
                    } else {
                        bar = bar.animate(true);
                    }
                    ui.add(bar);
                    ui.add_space(10.0);
                }
                ui.horizontal(|ui| {
                    if ui
                        .add(
                            egui::Button::new(
                                RichText::new("Проверить обновления").color(ON_PRIMARY_CONTAINER),
                            )
                            .fill(SURFACE_HIGH)
                            .rounding(Rounding::same(18.0)),
                        )
                        .clicked()
                    {
                        self.check_updates_async();
                    }
                    if let Some(upd) = upd_opt {
                        let lbl = if upd_busy {
                            "Скачиваю...".to_owned()
                        } else {
                            format!("Обновить до v{}", upd.version)
                        };
                        if ui
                            .add_enabled(
                                !upd_busy,
                                egui::Button::new(RichText::new(lbl).font(bold_font(13.5)).color(ON_PRIMARY))
                                    .fill(PRIMARY)
                                    .rounding(Rounding::same(18.0)),
                            )
                            .clicked()
                        {
                            self.install_update_async(upd);
                        }
                    }
                });
            });

        ui.add_space(14.0);

        // DPI Bypass Card
        egui::Frame::none()
            .fill(SURFACE_LOW)
            .rounding(Rounding::same(22.0))
            .inner_margin(Margin::same(20.0))
            .show(ui, |ui| {
                ui.horizontal(|ui| {
                    let (sr, _) = ui.allocate_exact_size(vec2(24.0, 24.0), egui::Sense::hover());
                    icons::draw_shield(ui.painter(), sr.center(), 20.0, PRIMARY);
                    ui.label(
                        RichText::new("Обход DPI (все 22 стратегии soundiya)")
                            .font(bold_font(17.0))
                            .color(PRIMARY),
                    );
                });
                ui.add_space(14.0);

                ui.horizontal(|ui| {
                    ui.label(RichText::new("Встроенный обход DPI").size(14.5));
                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        if m3_switch(ui, &mut self.cfg.dpi_enabled).changed() {
                            self.proxy.update_state(
                                self.cfg.dpi_enabled,
                                self.cfg.strategy.clone(),
                                self.cfg.doh_enabled,
                            );
                            self.cfg.save();
                        }
                    });
                });
                ui.add_space(8.0);
                ui.horizontal(|ui| {
                    ui.label(RichText::new("DNS-over-HTTPS (1.1.1.1 / 8.8.8.8)").size(14.5));
                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        if m3_switch(ui, &mut self.cfg.doh_enabled).changed() {
                            self.proxy.update_state(
                                self.cfg.dpi_enabled,
                                self.cfg.strategy.clone(),
                                self.cfg.doh_enabled,
                            );
                            self.cfg.save();
                        }
                    });
                });
                ui.add_space(12.0);
                ui.label(RichText::new("Стратегия Flowseal/zapret").size(12.5).color(ON_SURFACE_VARIANT));
                ui.add_space(4.0);
                egui::ComboBox::from_id_salt("strategy_combo")
                    .selected_text(&self.cfg.strategy)
                    .width(360.0)
                    .show_ui(ui, |ui| {
                        for (k, desc) in strategy::all_strategy_names() {
                            if ui
                                .selectable_value(
                                    &mut self.cfg.strategy,
                                    k.to_owned(),
                                    format!("{k} — {desc}"),
                                )
                                .changed()
                            {
                                self.proxy.update_state(
                                    self.cfg.dpi_enabled,
                                    self.cfg.strategy.clone(),
                                    self.cfg.doh_enabled,
                                );
                                self.cfg.save();
                            }
                        }
                    });
                ui.add_space(12.0);
                ui.label(
                    RichText::new("Внешний прокси (socks5:// или http://)")
                        .size(12.5)
                        .color(ON_SURFACE_VARIANT),
                );
                ui.add_space(4.0);
                if ui
                    .add(
                        egui::TextEdit::singleline(&mut self.cfg.upstream_proxy)
                            .hint_text("Например: socks5://127.0.0.1:1080")
                            .desired_width(360.0),
                    )
                    .changed()
                {
                    self.cfg.save();
                }
                ui.add_space(14.0);
                ui.horizontal(|ui| {
                    if ui
                        .add(
                            egui::Button::new(
                                RichText::new("Проверить соединение").font(bold_font(13.5)).color(ON_PRIMARY),
                            )
                            .fill(PRIMARY)
                            .rounding(Rounding::same(18.0)),
                        )
                        .clicked()
                    {
                        self.run_diag();
                    }
                    if ui
                        .add(
                            egui::Button::new(
                                RichText::new("Сбросить кэш").color(ON_PRIMARY_CONTAINER),
                            )
                            .fill(SURFACE_HIGH)
                            .rounding(Rounding::same(18.0)),
                        )
                        .clicked()
                    {
                        self.proxy.clear_cache();
                        self.covers.clear();
                    }
                });
                let diag = self.shared.lock().unwrap().diag_log.clone();
                if !diag.is_empty() {
                    ui.add_space(12.0);
                    egui::Frame::none()
                        .fill(SURFACE_LOWEST)
                        .rounding(Rounding::same(12.0))
                        .inner_margin(Margin::same(12.0))
                        .show(ui, |ui| {
                            for line in diag {
                                let col = if line.contains("OK") {
                                    SUCCESS
                                } else if line.contains("ОШИБКА") {
                                    ERROR_RED
                                } else {
                                    ON_SURFACE_VARIANT
                                };
                                ui.label(RichText::new(line).color(col).size(12.5).monospace());
                            }
                        });
                }
            });

        ui.add_space(14.0);

        // Account Card
        egui::Frame::none()
            .fill(SURFACE_LOW)
            .rounding(Rounding::same(22.0))
            .inner_margin(Margin::same(20.0))
            .show(ui, |ui| {
                ui.label(
                    RichText::new("Аккаунт SoundCloud")
                        .font(bold_font(17.0))
                        .color(PRIMARY),
                );
                ui.add_space(10.0);
                if let Some(u) = self.cfg.cached_username.clone() {
                    ui.label(RichText::new(format!("Вы вошли как: {u}")).size(14.5).color(ON_SURFACE));
                    ui.add_space(8.0);
                    if ui
                        .add(
                            egui::Button::new(RichText::new("Выйти").color(ERROR_RED))
                                .fill(SURFACE_HIGH)
                                .rounding(Rounding::same(18.0)),
                        )
                        .clicked()
                    {
                        self.cfg.oauth_token = None;
                        self.cfg.cached_username = None;
                        self.cfg.save();
                        self.shared.lock().unwrap().username = None;
                    }
                } else {
                    let registered = self.sc_registered;
                    ui.horizontal(|ui| {
                        let status_txt = if registered {
                            "Схема sc://: зарегистрирована"
                        } else {
                            "Схема sc://: не зарегистрирована"
                        };
                        ui.label(
                            RichText::new(status_txt)
                                .size(12.5)
                                .color(if registered { SUCCESS } else { ON_SURFACE_VARIANT }),
                        );
                        if ui
                            .add(
                                egui::Button::new(
                                    RichText::new(if registered {
                                        "Обновить регистрацию sc://"
                                    } else {
                                        "Зарегистрировать sc:// на ShadowCloud"
                                    })
                                    .color(ON_PRIMARY_CONTAINER),
                                )
                                .fill(SURFACE_HIGH)
                                .rounding(Rounding::same(16.0)),
                            )
                            .clicked()
                        {
                            match auth::register_sc_scheme() {
                                Ok(()) => {
                                    self.sc_registered = true;
                                    self.shared.lock().unwrap().status =
                                        "Схема sc:// успешно зарегистрирована".into();
                                }
                                Err(e) => {
                                    self.shared.lock().unwrap().status =
                                        format!("Ошибка регистрации sc://: {e}");
                                }
                            }
                        }
                        if registered
                            && ui
                                .add(
                                    egui::Button::new(RichText::new("Удалить").color(ERROR_RED))
                                        .fill(SURFACE_HIGH)
                                        .rounding(Rounding::same(16.0)),
                                )
                                .clicked()
                        {
                            if auth::unregister_sc_scheme().is_ok() {
                                self.sc_registered = false;
                            }
                        }
                    });
                    ui.add_space(8.0);
                    ui.label(
                        RichText::new("Официальный вход OAuth 2.0 + PKCE (с автообновлением токена):")
                            .font(bold_font(14.0))
                            .color(ON_SURFACE),
                    );
                    ui.add_space(6.0);
                    if ui
                        .add(
                            egui::Button::new(
                                RichText::new("Войти через SoundCloud (OAuth 2.0)")
                                    .font(bold_font(14.0))
                                    .color(ON_PRIMARY),
                            )
                            .fill(PRIMARY)
                            .rounding(Rounding::same(20.0))
                            .min_size(vec2(280.0, 40.0)),
                        )
                        .clicked()
                    {
                        let pkce = auth::generate_pkce_pair();
                        if self.cfg.device_id.is_empty() {
                            self.cfg.device_id = uuid::Uuid::new_v4().to_string();
                            self.cfg.save();
                        }
                        let url = auth::build_pkce_auth_url(&pkce.challenge, &self.cfg.device_id, "ru");
                        self.pkce_verifier = Some(pkce.verifier);
                        let _ = open::that(&url);
                        self.shared.lock().unwrap().status =
                            "Открыт браузер — после входа вставьте ссылку sc://auth?code=... ниже".into();
                    }

                    if self.pkce_verifier.is_some() {
                        ui.add_space(10.0);
                        ui.label(
                            RichText::new("После входа в браузере скопируйте ссылку (sc://auth?code=...) или сам code и вставьте сюда:")
                                .size(12.5)
                                .color(PRIMARY),
                        );
                        ui.add_space(4.0);
                        ui.horizontal(|ui| {
                            ui.add(
                                egui::TextEdit::singleline(&mut self.auth_code_input)
                                    .desired_width(360.0)
                                    .hint_text("sc://auth?code=..."),
                            );
                            if ui
                                .add(
                                    egui::Button::new(
                                        RichText::new("Завершить вход").font(bold_font(13.5)).color(ON_PRIMARY),
                                    )
                                    .fill(PRIMARY)
                                    .rounding(Rounding::same(18.0)),
                                )
                                .clicked()
                            {
                                let raw = self.auth_code_input.clone();
                                self.complete_pkce_login(&raw);
                            }
                        });
                    }

                    ui.add_space(12.0);
                    ui.collapsing("Или войти по готовому токену / cURL", |ui| {
                        ui.label(
                            RichText::new("Вставьте OAuth-токен (2-... или eyJ...) или cURL из браузера:")
                                .color(ON_SURFACE_VARIANT),
                        );
                        ui.add_space(4.0);
                        ui.add(
                            egui::TextEdit::singleline(&mut self.token_input)
                                .desired_width(440.0)
                                .hint_text("2-123456-7890..."),
                        );
                        ui.add_space(6.0);
                        if ui
                            .add(
                                egui::Button::new(
                                    RichText::new("Войти по токену").color(ON_PRIMARY_CONTAINER),
                                )
                                .fill(SURFACE_HIGH)
                                .rounding(Rounding::same(18.0)),
                            )
                            .clicked()
                        {
                            if let Some(tok) = clean_token(&self.token_input) {
                                self.cfg.oauth_token = Some(tok.clone());
                                self.cfg.save();
                                let c = self.client();
                                let sh = self.shared.clone();
                                self.rt.spawn(async move {
                                    match c.get_me().await {
                                        Ok((_, name)) => {
                                            sh.lock().unwrap().auth_result =
                                                Some((tok, None, 0, name));
                                        }
                                        Err(e) => {
                                            sh.lock().unwrap().status =
                                                format!("Токен отклонён: {e}");
                                        }
                                    }
                                });
                            }
                        }
                    });
                }
            });
    }
}

fn m3_bar(ui: &mut egui::Ui, width: f32, value: f32) -> Option<f32> {
    let val = value.clamp(0.0, 1.0);
    let (rect, resp) = ui.allocate_exact_size(vec2(width, 16.0), egui::Sense::click_and_drag());
    let track_h = 4.0;
    let track_rect = Rect::from_center_size(rect.center(), vec2(width, track_h));
    ui.painter().rect_filled(track_rect, 2.0, OUTLINE_VARIANT);

    let fill_w = (width * val).max(0.0);
    let fill_rect = Rect::from_min_size(track_rect.min, vec2(fill_w, track_h));
    ui.painter().rect_filled(fill_rect, 2.0, PRIMARY);

    let knob_r = if resp.hovered() || resp.dragged() { 7.0 } else { 5.5 };
    let knob_x = rect.left() + fill_w;
    ui.painter().circle_filled(pos2(knob_x, rect.center().y), knob_r, PRIMARY);

    if resp.clicked() || resp.dragged() {
        if let Some(pos) = resp.interact_pointer_pos() {
            let new_val = ((pos.x - rect.left()) / width).clamp(0.0, 1.0);
            return Some(new_val);
        }
    }
    None
}

fn fmt_sec(sec: u64) -> String {
    format!("{}:{:02}", sec / 60, sec % 60)
}

fn truncate_chars(s: &str, max: usize) -> String {
    let mut chars = s.chars();
    let out: String = chars.by_ref().take(max).collect();
    if chars.next().is_some() {
        format!("{out}…")
    } else {
        out
    }
}

#[cfg(target_os = "windows")]
fn maybe_alloc_debug_console() {
    if std::env::args().any(|a| a == "--debug") {
        extern "system" {
            fn AllocConsole() -> i32;
        }
        unsafe {
            let _ = AllocConsole();
        }
    }
}

#[cfg(not(target_os = "windows"))]
fn maybe_alloc_debug_console() {}

fn main() -> eframe::Result<()> {
    if auth::maybe_handle_sc_callback_arg() {
        return Ok(());
    }
    maybe_alloc_debug_console();
    std::panic::set_hook(Box::new(|info| {
        let log_path = std::env::temp_dir().join("shadowcloud-crash.log");
        let msg = format!("{info}\n");
        let _ = std::fs::write(&log_path, &msg);
        eprintln!("PANIC: {msg}");
    }));
    env_logger::init();
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("ShadowCloud")
            .with_icon(app_icon::window_icon())
            .with_inner_size([1180.0, 760.0])
            .with_min_inner_size([860.0, 560.0]),
        ..Default::default()
    };
    eframe::run_native(
        "ShadowCloud",
        options,
        Box::new(|cc| Ok(Box::new(ShadowCloudDesktop::new(cc)))),
    )
}
