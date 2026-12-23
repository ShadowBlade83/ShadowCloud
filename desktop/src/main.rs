mod bypass;
mod config;
mod player;
mod soundcloud;
mod strategy;

use bypass::{BypassProxy, BypassState};
use config::AppConfig;
use eframe::egui;
use player::AudioPlayer;
use rand::seq::SliceRandom;
use soundcloud::{clean_token, Playlist, SoundCloudClient, Track};
use std::sync::{Arc, Mutex};

// Material You Purple (Dark)
const BG: egui::Color32 = egui::Color32::from_rgb(20, 18, 24);
const SURFACE_HIGH: egui::Color32 = egui::Color32::from_rgb(43, 41, 48);
const SURFACE_LOW: egui::Color32 = egui::Color32::from_rgb(29, 27, 32);
const PRIMARY: egui::Color32 = egui::Color32::from_rgb(207, 188, 255);
const PRIMARY_CONTAINER: egui::Color32 = egui::Color32::from_rgb(79, 55, 138);
const ON_SURFACE: egui::Color32 = egui::Color32::from_rgb(230, 224, 233);
const ON_SURFACE_VARIANT: egui::Color32 = egui::Color32::from_rgb(202, 196, 207);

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
}

#[derive(Default)]
struct SharedData {
    status: String,
    charts: Vec<Track>,
    search_results: Vec<Track>,
    likes: Vec<Track>,
    playlists: Vec<Playlist>,
    selected_playlist_tracks: Vec<Track>,
    selected_playlist: Option<Playlist>,
    loading: bool,
    username: Option<String>,
    diag_log: Vec<String>,
    playing_track: Option<Track>,
    queue: Vec<Track>,
    queue_idx: usize,
    pending_audio: Option<(Track, Vec<u8>)>,
}

struct ShadowCloudDesktop {
    rt: tokio::runtime::Runtime,
    proxy: Arc<BypassProxy>,
    cfg: AppConfig,
    player: AudioPlayer,
    shared: Arc<Mutex<SharedData>>,
    tab: Tab,
    lib_tab: LibTab,
    genre: String,
    search_query: String,
    token_input: String,
}

impl ShadowCloudDesktop {
    fn new(cc: &eframe::CreationContext<'_>) -> Self {
        Self::apply_m3_purple(&cc.egui_ctx);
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
        let shared = Arc::new(Mutex::new(SharedData {
            username: cfg.cached_username.clone(),
            status: format!("DPI прокси 127.0.0.1:{}", proxy.port),
            ..Default::default()
        }));
        let app = Self {
            rt,
            proxy,
            cfg,
            player,
            shared,
            tab: Tab::Home,
            lib_tab: LibTab::Likes,
            genre: "all-music".into(),
            search_query: String::new(),
            token_input: String::new(),
        };
        app.load_charts();
        if app.cfg.oauth_token.is_some() {
            app.load_likes();
        }
        app
    }

    fn apply_m3_purple(ctx: &egui::Context) {
        let mut visuals = egui::Visuals::dark();
        visuals.panel_fill = BG;
        visuals.window_fill = SURFACE_LOW;
        visuals.extreme_bg_color = SURFACE_HIGH;
        visuals.selection.bg_fill = PRIMARY_CONTAINER;
        visuals.selection.stroke = egui::Stroke::new(1.0_f32, PRIMARY);
        visuals.widgets.inactive.bg_fill = SURFACE_HIGH;
        visuals.widgets.inactive.rounding = egui::Rounding::same(12.0);
        visuals.widgets.hovered.bg_fill = PRIMARY_CONTAINER;
        visuals.widgets.hovered.rounding = egui::Rounding::same(12.0);
        visuals.widgets.active.bg_fill = PRIMARY_CONTAINER;
        visuals.widgets.active.rounding = egui::Rounding::same(12.0);
        ctx.set_visuals(visuals);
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
            match c.liked_tracks(50).await {
                Ok(tracks) => {
                    let mut s = sh.lock().unwrap();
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
        {
            let mut s = self.shared.lock().unwrap();
            s.queue = queue;
            s.queue_idx = idx;
            s.playing_track = Some(track.clone());
            s.status = format!("Загрузка: {} - {}...", track.artist, track.title);
        }
        let c = self.client();
        let sh = self.shared.clone();
        self.rt.spawn(async move {
            match c.stream_url(&track).await {
                Ok(url) => match c.download_bytes(&url).await {
                    Ok(bytes) => {
                        let mut s = sh.lock().unwrap();
                        s.pending_audio = Some((track, bytes));
                    }
                    Err(e) => sh.lock().unwrap().status = format!("Ошибка загрузки аудио: {e}"),
                },
                Err(e) => sh.lock().unwrap().status = format!("Ошибка ссылки потока: {e}"),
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

    fn run_diag(&self) {
        let c = self.client();
        let sh = self.shared.clone();
        let enabled = self.cfg.dpi_enabled;
        let strat = self.cfg.strategy.clone();
        let port = self.proxy.port;
        self.rt.spawn(async move {
            let mut lines = vec![format!(
                "DPI: {} | стратегия: {} | порт: {}",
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
}

impl eframe::App for ShadowCloudDesktop {
    fn update(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        // Consume any downloaded audio bytes on main thread for rodio.
        if let Some((track, bytes)) = self.shared.lock().unwrap().pending_audio.take() {
            match self.player.play_bytes(bytes) {
                Ok(()) => self.shared.lock().unwrap().status = format!("Играет: {} - {}", track.artist, track.title),
                Err(e) => self.shared.lock().unwrap().status = e,
            }
        }

        // Sidebar navigation
        egui::SidePanel::left("sidebar")
            .exact_width(210.0)
            .frame(egui::Frame::none().fill(SURFACE_LOW).inner_margin(egui::Margin::same(14.0)))
            .show(ctx, |ui| {
                ui.heading(egui::RichText::new("ShadowCloud").color(PRIMARY).strong().size(22.0));
                ui.label(egui::RichText::new("Material Design 3 • DPI").color(ON_SURFACE_VARIANT).size(11.0));
                ui.add_space(16.0);

                for (t, label) in [
                    (Tab::Home, "🏠  Главная"),
                    (Tab::Search, "🔍  Поиск"),
                    (Tab::Library, "🎵  Медиатека"),
                    (Tab::Settings, "⚙  Настройки"),
                ] {
                    let selected = self.tab == t;
                    let btn = egui::Button::new(
                        egui::RichText::new(label)
                            .color(if selected { PRIMARY } else { ON_SURFACE })
                            .size(14.0),
                    )
                    .fill(if selected { PRIMARY_CONTAINER } else { egui::Color32::TRANSPARENT })
                    .min_size(egui::vec2(180.0, 38.0));
                    if ui.add(btn).clicked() {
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

                ui.with_layout(egui::Layout::bottom_up(egui::Align::LEFT), |ui| {
                    let dpi_txt = if self.cfg.dpi_enabled {
                        format!("🛡 DPI: {}", self.cfg.strategy)
                    } else {
                        "🛡 DPI: выкл".into()
                    };
                    ui.label(egui::RichText::new(dpi_txt).color(PRIMARY).size(12.0));
                });
            });

        // Bottom player bar
        egui::TopBottomPanel::bottom("player_bar")
            .exact_height(68.0)
            .frame(egui::Frame::none().fill(SURFACE_HIGH).inner_margin(egui::Margin::symmetric(16.0, 10.0)))
            .show(ctx, |ui| {
                let (playing_track, status) = {
                    let s = self.shared.lock().unwrap();
                    (s.playing_track.clone(), s.status.clone())
                };
                ui.horizontal_centered(|ui| {
                    ui.vertical(|ui| {
                        if let Some(t) = playing_track {
                            ui.label(egui::RichText::new(&t.title).color(ON_SURFACE).strong());
                            ui.label(egui::RichText::new(&t.artist).color(ON_SURFACE_VARIANT).size(12.0));
                        } else {
                            ui.label(egui::RichText::new(&status).color(ON_SURFACE_VARIANT).size(12.0));
                        }
                    });
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        let mut vol = self.player.volume;
                        if ui.add(egui::Slider::new(&mut vol, 0.0..=1.0).show_value(false)).changed() {
                            self.player.set_volume(vol);
                            self.cfg.volume = vol;
                            self.cfg.save();
                        }
                        ui.label("🔊");
                        if ui.button("⏭").clicked() {
                            self.play_offset(1);
                        }
                        let pp = if self.player.is_paused() { "▶" } else { "⏸" };
                        if ui.button(pp).clicked() {
                            self.player.toggle_pause();
                        }
                        if ui.button("⏮").clicked() {
                            self.play_offset(-1);
                        }
                    });
                });
            });

        // Main content
        egui::CentralPanel::default()
            .frame(egui::Frame::none().fill(BG).inner_margin(egui::Margin::same(18.0)))
            .show(ctx, |ui| {
                egui::ScrollArea::vertical().show(ui, |ui| match self.tab {
                    Tab::Home => self.render_home(ui),
                    Tab::Search => self.render_search(ui),
                    Tab::Library => self.render_library(ui),
                    Tab::Settings => self.render_settings(ui),
                });
            });
    }
}

impl ShadowCloudDesktop {
    fn render_track_row(&self, ui: &mut egui::Ui, track: &Track, queue: &[Track]) {
        egui::Frame::none()
            .fill(SURFACE_LOW)
            .rounding(egui::Rounding::same(12.0))
            .inner_margin(egui::Margin::symmetric(12.0, 8.0))
            .show(ui, |ui| {
                ui.horizontal(|ui| {
                    if ui.button("▶").clicked() {
                        self.play_track(track.clone(), queue.to_vec());
                    }
                    ui.vertical(|ui| {
                        ui.label(egui::RichText::new(&track.title).color(ON_SURFACE).strong());
                        let mins = track.duration_ms / 60_000;
                        let secs = (track.duration_ms / 1000) % 60;
                        ui.label(
                            egui::RichText::new(format!("{} • {}:{:02}", track.artist, mins, secs))
                                .color(ON_SURFACE_VARIANT)
                                .size(12.0),
                        );
                    });
                    if self.cfg.oauth_token.is_some() {
                        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                            if ui.button("❤").clicked() {
                                let c = self.client();
                                let tid = track.id;
                                let sh = self.shared.clone();
                                self.rt.spawn(async move {
                                    let msg = match c.like_track(tid).await {
                                        Ok(()) => "Лайк поставлен".into(),
                                        Err(e) => format!("Ошибка лайка: {e}"),
                                    };
                                    sh.lock().unwrap().status = msg;
                                });
                            }
                        });
                    }
                });
            });
        ui.add_space(6.0);
    }

    fn render_home(&mut self, ui: &mut egui::Ui) {
        ui.heading(egui::RichText::new("В тренде SoundCloud").color(ON_SURFACE));
        ui.add_space(8.0);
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
                if ui.selectable_label(active, label).clicked() && !active {
                    self.genre = g.into();
                    self.load_charts();
                }
            }
            if ui.button("↻ Обновить").clicked() {
                self.load_charts();
            }
        });
        ui.add_space(12.0);
        let (tracks, loading) = {
            let s = self.shared.lock().unwrap();
            (s.charts.clone(), s.loading)
        };
        if loading && tracks.is_empty() {
            ui.label("Загрузка треков...");
        }
        for t in &tracks {
            self.render_track_row(ui, t, &tracks);
        }
    }

    fn render_search(&mut self, ui: &mut egui::Ui) {
        ui.heading(egui::RichText::new("Поиск").color(ON_SURFACE));
        ui.add_space(8.0);
        ui.horizontal(|ui| {
            let resp = ui.add(
                egui::TextEdit::singleline(&mut self.search_query)
                    .hint_text("Трек или исполнитель...")
                    .desired_width(360.0),
            );
            if (resp.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter)))
                || ui.button("Найти").clicked()
            {
                self.run_search();
            }
        });
        ui.add_space(12.0);
        let tracks = self.shared.lock().unwrap().search_results.clone();
        for t in &tracks {
            self.render_track_row(ui, t, &tracks);
        }
    }

    fn render_library(&mut self, ui: &mut egui::Ui) {
        ui.heading(egui::RichText::new("Медиатека").color(ON_SURFACE));
        ui.add_space(8.0);
        if self.cfg.oauth_token.is_none() {
            ui.label("Войдите по OAuth-токену во вкладке «Настройки», чтобы видеть лайки и плейлисты.");
            return;
        }
        ui.horizontal(|ui| {
            if ui.selectable_label(self.lib_tab == LibTab::Likes, "Лайки").clicked() {
                self.lib_tab = LibTab::Likes;
                self.load_likes();
            }
            if ui.selectable_label(self.lib_tab == LibTab::Playlists, "Плейлисты").clicked() {
                self.lib_tab = LibTab::Playlists;
                self.load_playlists();
            }
        });
        ui.add_space(10.0);
        match self.lib_tab {
            LibTab::Likes => {
                let likes = self.shared.lock().unwrap().likes.clone();
                if !likes.is_empty() {
                    ui.horizontal(|ui| {
                        if ui.button("▶ Слушать всё").clicked() {
                            self.play_track(likes[0].clone(), likes.clone());
                        }
                        if ui.button("🔀 Перемешать").clicked() {
                            let mut shuffled = likes.clone();
                            shuffled.shuffle(&mut rand::thread_rng());
                            self.play_track(shuffled[0].clone(), shuffled);
                        }
                    });
                    ui.add_space(8.0);
                }
                for t in &likes {
                    self.render_track_row(ui, t, &likes);
                }
            }
            LibTab::Playlists => {
                let (pls, selected, sel_tracks) = {
                    let s = self.shared.lock().unwrap();
                    (s.playlists.clone(), s.selected_playlist.clone(), s.selected_playlist_tracks.clone())
                };
                if let Some(p) = selected {
                    ui.horizontal(|ui| {
                        if ui.button("← Назад").clicked() {
                            self.shared.lock().unwrap().selected_playlist = None;
                        }
                        ui.label(egui::RichText::new(&p.title).strong().color(PRIMARY));
                    });
                    ui.add_space(8.0);
                    for t in &sel_tracks {
                        self.render_track_row(ui, t, &sel_tracks);
                    }
                } else {
                    for p in &pls {
                        if ui.button(format!("📁 {} ({} тр.)", p.title, p.track_count)).clicked() {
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
                        ui.add_space(4.0);
                    }
                }
            }
        }
    }

    fn render_settings(&mut self, ui: &mut egui::Ui) {
        ui.heading(egui::RichText::new("Настройки").color(ON_SURFACE));
        ui.add_space(10.0);

        // DPI Bypass Card
        egui::Frame::none()
            .fill(SURFACE_LOW)
            .rounding(egui::Rounding::same(16.0))
            .inner_margin(egui::Margin::same(16.0))
            .show(ui, |ui| {
                ui.label(egui::RichText::new("Обход DPI (все 22 стратегии soundiya)").color(PRIMARY).strong());
                ui.add_space(6.0);
                if ui.checkbox(&mut self.cfg.dpi_enabled, "Включить встроенный обход DPI").changed() {
                    self.proxy.update_state(self.cfg.dpi_enabled, self.cfg.strategy.clone(), self.cfg.doh_enabled);
                    self.cfg.save();
                }
                if ui.checkbox(&mut self.cfg.doh_enabled, "DNS-over-HTTPS (1.1.1.1 / 8.8.8.8)").changed() {
                    self.proxy.update_state(self.cfg.dpi_enabled, self.cfg.strategy.clone(), self.cfg.doh_enabled);
                    self.cfg.save();
                }
                ui.add_space(6.0);
                egui::ComboBox::from_label("Стратегия")
                    .selected_text(&self.cfg.strategy)
                    .show_ui(ui, |ui| {
                        for (k, desc) in strategy::all_strategy_names() {
                            if ui.selectable_value(&mut self.cfg.strategy, k.to_owned(), format!("{k} — {desc}")).changed() {
                                self.proxy.update_state(self.cfg.dpi_enabled, self.cfg.strategy.clone(), self.cfg.doh_enabled);
                                self.cfg.save();
                            }
                        }
                    });
                ui.add_space(6.0);
                ui.label("Внешний прокси (socks5:// или http://):");
                if ui.text_edit_singleline(&mut self.cfg.upstream_proxy).changed() {
                    self.cfg.save();
                }
                ui.add_space(8.0);
                ui.horizontal(|ui| {
                    if ui.button("Проверить соединение").clicked() {
                        self.run_diag();
                    }
                    if ui.button("Сбросить кэш").clicked() {
                        self.proxy.clear_cache();
                    }
                });
                let diag = self.shared.lock().unwrap().diag_log.clone();
                for line in diag {
                    ui.label(egui::RichText::new(line).color(ON_SURFACE_VARIANT).size(12.0));
                }
            });

        ui.add_space(12.0);

        // Account Card
        egui::Frame::none()
            .fill(SURFACE_LOW)
            .rounding(egui::Rounding::same(16.0))
            .inner_margin(egui::Margin::same(16.0))
            .show(ui, |ui| {
                ui.label(egui::RichText::new("Аккаунт SoundCloud").color(PRIMARY).strong());
                ui.add_space(6.0);
                if let Some(u) = self.cfg.cached_username.clone() {
                    ui.label(format!("Вы вошли как: {u}"));
                    if ui.button("Выйти").clicked() {
                        self.cfg.oauth_token = None;
                        self.cfg.cached_username = None;
                        self.cfg.save();
                    }
                } else {
                    ui.label("Вставьте OAuth-токен (2-... или eyJ...) или cURL:");
                    ui.text_edit_singleline(&mut self.token_input);
                    ui.horizontal(|ui| {
                        if ui.button("Войти").clicked() {
                            if let Some(tok) = clean_token(&self.token_input) {
                                self.cfg.oauth_token = Some(tok);
                                self.cfg.save();
                                let c = self.client();
                                let sh = self.shared.clone();
                                self.rt.spawn(async move {
                                    match c.get_me().await {
                                        Ok((_, name)) => {
                                            let mut s = sh.lock().unwrap();
                                            s.username = Some(name.clone());
                                            s.status = format!("Вы вошли как {name}");
                                        }
                                        Err(e) => sh.lock().unwrap().status = format!("Токен отклонён: {e}"),
                                    }
                                });
                            }
                        }
                        if ui.button("Открыть SoundCloud").clicked() {
                            let _ = open::that("https://soundcloud.com/");
                        }
                    });
                }
            });
    }
}

fn main() -> eframe::Result<()> {
    env_logger::init();
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("ShadowCloud")
            .with_inner_size([1080.0, 720.0]),
        ..Default::default()
    };
    eframe::run_native(
        "ShadowCloud",
        options,
        Box::new(|cc| Ok(Box::new(ShadowCloudDesktop::new(cc)))),
    )
}
