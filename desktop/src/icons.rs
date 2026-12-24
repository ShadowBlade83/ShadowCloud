use eframe::egui::{self, vec2, Align2, Color32, FontFamily, FontId, Painter, Pos2};

// Official Google Material Icons Round codepoints (1-to-1 with Android `Icons.Rounded.*`)
pub const HOME: &str = "\u{e88a}";
pub const SEARCH: &str = "\u{e8b6}";
pub const LIBRARY_MUSIC: &str = "\u{e030}";
pub const SETTINGS: &str = "\u{e8b8}";
pub const PLAY_ARROW: &str = "\u{e037}";
pub const PAUSE: &str = "\u{e034}";
pub const SKIP_NEXT: &str = "\u{e044}";
pub const SKIP_PREVIOUS: &str = "\u{e045}";
pub const SHUFFLE: &str = "\u{e043}";
pub const FAVORITE: &str = "\u{e87d}";
pub const FAVORITE_BORDER: &str = "\u{e87e}";
pub const SHIELD: &str = "\u{e9e0}";
pub const MUSIC_NOTE: &str = "\u{e405}";
pub const REFRESH: &str = "\u{e5d5}";
pub const VOLUME_UP: &str = "\u{e050}";
pub const ARROW_BACK: &str = "\u{e5c4}";
pub const EXPAND_LESS: &str = "\u{e5ce}";
pub const EXPAND_MORE: &str = "\u{e5cf}";
pub const DOWNLOAD: &str = "\u{f090}";
pub const DOWNLOAD_DONE: &str = "\u{f091}";
pub const DELETE: &str = "\u{e872}";
#[allow(dead_code)]
pub const RADIO: &str = "\u{e03e}";
#[allow(dead_code)]
pub const LINK: &str = "\u{e157}";

fn icon_font(size: f32) -> FontId {
    FontId::new(size, FontFamily::Name("icons".into()))
}

fn draw_glyph(p: &Painter, c: Pos2, s: f32, color: Color32, glyph: &str) {
    p.text(c, Align2::CENTER_CENTER, glyph, icon_font(s), color);
}

pub fn draw_home(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.15, color, HOME);
}

pub fn draw_search(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.15, color, SEARCH);
}

pub fn draw_library(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.15, color, LIBRARY_MUSIC);
}

pub fn draw_settings(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.15, color, SETTINGS);
}

pub fn draw_play(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.35, color, PLAY_ARROW);
}

pub fn draw_pause(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.3, color, PAUSE);
}

pub fn draw_next(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.25, color, SKIP_NEXT);
}

pub fn draw_prev(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.25, color, SKIP_PREVIOUS);
}

pub fn draw_shuffle(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.15, color, SHUFFLE);
}

pub fn draw_heart(p: &Painter, c: Pos2, s: f32, color: Color32, filled: bool) {
    draw_glyph(
        p,
        c,
        s * 1.15,
        color,
        if filled { FAVORITE } else { FAVORITE_BORDER },
    );
}

pub fn draw_shield(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.15, color, SHIELD);
}

pub fn draw_music_note(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.15, color, MUSIC_NOTE);
}

pub fn draw_refresh(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.15, color, REFRESH);
}

pub fn draw_volume(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.15, color, VOLUME_UP);
}

pub fn draw_back(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.15, color, ARROW_BACK);
}

pub fn draw_chevron_up(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.35, color, EXPAND_LESS);
}

pub fn draw_chevron_down(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.35, color, EXPAND_MORE);
}

pub fn draw_download(p: &Painter, c: Pos2, s: f32, color: Color32, done: bool) {
    draw_glyph(
        p,
        c,
        s * 1.15,
        color,
        if done { DOWNLOAD_DONE } else { DOWNLOAD },
    );
}

pub fn draw_delete(p: &Painter, c: Pos2, s: f32, color: Color32) {
    draw_glyph(p, c, s * 1.12, color, DELETE);
}

pub fn icon_button(
    ui: &mut egui::Ui,
    size: f32,
    fill: Color32,
    hover_fill: Color32,
    draw_fn: impl FnOnce(&Painter, Pos2, f32, Color32),
    icon_color: Color32,
) -> egui::Response {
    let (rect, resp) = ui.allocate_exact_size(vec2(size, size), egui::Sense::click());
    let bg = if resp.hovered() { hover_fill } else { fill };
    if bg.a() > 0 {
        ui.painter().circle_filled(rect.center(), size * 0.5, bg);
    }
    draw_fn(ui.painter(), rect.center(), size * 0.56, icon_color);
    resp
}
