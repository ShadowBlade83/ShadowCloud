use eframe::egui;

// Exact Expressive Material You Purple (Dark) tokens from Android Theme.kt
pub const PRIMARY: egui::Color32 = egui::Color32::from_rgb(0xCF, 0xBC, 0xFF);
pub const ON_PRIMARY: egui::Color32 = egui::Color32::from_rgb(0x38, 0x1E, 0x72);
pub const PRIMARY_CONTAINER: egui::Color32 = egui::Color32::from_rgb(0x4F, 0x37, 0x8A);
pub const ON_PRIMARY_CONTAINER: egui::Color32 = egui::Color32::from_rgb(0xE9, 0xDD, 0xFF);

pub const SECONDARY: egui::Color32 = egui::Color32::from_rgb(0xCB, 0xC2, 0xDB);
pub const SECONDARY_CONTAINER: egui::Color32 = egui::Color32::from_rgb(0x4A, 0x44, 0x58);

pub const BG: egui::Color32 = egui::Color32::from_rgb(0x14, 0x12, 0x18);
pub const SURFACE_LOWEST: egui::Color32 = egui::Color32::from_rgb(0x0F, 0x0D, 0x13);
pub const SURFACE_LOW: egui::Color32 = egui::Color32::from_rgb(0x1D, 0x1B, 0x20);
pub const SURFACE: egui::Color32 = egui::Color32::from_rgb(0x21, 0x1F, 0x26);
pub const SURFACE_HIGH: egui::Color32 = egui::Color32::from_rgb(0x2B, 0x29, 0x30);
pub const SURFACE_HIGHEST: egui::Color32 = egui::Color32::from_rgb(0x36, 0x34, 0x3B);

pub const ON_SURFACE: egui::Color32 = egui::Color32::from_rgb(0xE6, 0xE0, 0xE9);
pub const ON_SURFACE_VARIANT: egui::Color32 = egui::Color32::from_rgb(0xCA, 0xC4, 0xCF);
pub const OUTLINE_VARIANT: egui::Color32 = egui::Color32::from_rgb(0x49, 0x45, 0x4E);

pub const HEART_RED: egui::Color32 = egui::Color32::from_rgb(0xEF, 0xB8, 0xC8);
pub const SUCCESS: egui::Color32 = egui::Color32::from_rgb(0xA6, 0xE3, 0xA1);
pub const ERROR_RED: egui::Color32 = egui::Color32::from_rgb(0xF2, 0xB8, 0xB5);

pub fn apply_m3_theme(ctx: &egui::Context) {
    install_system_fonts(ctx);

    let mut style = (*ctx.style()).clone();
    style.spacing.item_spacing = egui::vec2(8.0, 8.0);
    style.spacing.button_padding = egui::vec2(14.0, 8.0);
    style.spacing.interact_size = egui::vec2(32.0, 32.0);
    style.spacing.scroll.bar_width = 6.0;
    style.spacing.scroll.handle_min_length = 32.0;

    style.text_styles.insert(
        egui::TextStyle::Heading,
        egui::FontId::new(26.0, egui::FontFamily::Proportional),
    );
    style.text_styles.insert(
        egui::TextStyle::Body,
        egui::FontId::new(14.0, egui::FontFamily::Proportional),
    );
    style.text_styles.insert(
        egui::TextStyle::Button,
        egui::FontId::new(13.5, egui::FontFamily::Proportional),
    );
    style.text_styles.insert(
        egui::TextStyle::Small,
        egui::FontId::new(12.0, egui::FontFamily::Proportional),
    );

    let mut visuals = egui::Visuals::dark();
    visuals.dark_mode = true;
    visuals.panel_fill = BG;
    visuals.window_fill = SURFACE_LOW;
    visuals.extreme_bg_color = SURFACE_HIGH;
    visuals.faint_bg_color = SURFACE;
    visuals.hyperlink_color = PRIMARY;
    visuals.override_text_color = Some(ON_SURFACE);

    visuals.window_rounding = egui::Rounding::same(20.0);
    visuals.window_stroke = egui::Stroke::new(1.0_f32, OUTLINE_VARIANT);
    visuals.menu_rounding = egui::Rounding::same(16.0);

    visuals.selection.bg_fill = PRIMARY_CONTAINER;
    visuals.selection.stroke = egui::Stroke::new(1.0_f32, PRIMARY);

    visuals.widgets.noninteractive.bg_fill = SURFACE_LOW;
    visuals.widgets.noninteractive.bg_stroke = egui::Stroke::new(1.0_f32, OUTLINE_VARIANT);
    visuals.widgets.noninteractive.fg_stroke = egui::Stroke::new(1.0_f32, ON_SURFACE);
    visuals.widgets.noninteractive.rounding = egui::Rounding::same(14.0);

    visuals.widgets.inactive.bg_fill = SURFACE_HIGH;
    visuals.widgets.inactive.weak_bg_fill = SURFACE_HIGH;
    visuals.widgets.inactive.bg_stroke = egui::Stroke::NONE;
    visuals.widgets.inactive.fg_stroke = egui::Stroke::new(1.0_f32, ON_SURFACE);
    visuals.widgets.inactive.rounding = egui::Rounding::same(16.0);

    visuals.widgets.hovered.bg_fill = SURFACE_HIGHEST;
    visuals.widgets.hovered.weak_bg_fill = PRIMARY_CONTAINER;
    visuals.widgets.hovered.bg_stroke = egui::Stroke::new(1.0_f32, PRIMARY.linear_multiply(0.35));
    visuals.widgets.hovered.fg_stroke = egui::Stroke::new(1.0_f32, ON_PRIMARY_CONTAINER);
    visuals.widgets.hovered.rounding = egui::Rounding::same(16.0);

    visuals.widgets.active.bg_fill = PRIMARY_CONTAINER;
    visuals.widgets.active.weak_bg_fill = PRIMARY_CONTAINER;
    visuals.widgets.active.bg_stroke = egui::Stroke::new(1.0_f32, PRIMARY);
    visuals.widgets.active.fg_stroke = egui::Stroke::new(1.0_f32, ON_PRIMARY_CONTAINER);
    visuals.widgets.active.rounding = egui::Rounding::same(16.0);

    visuals.slider_trailing_fill = true;

    style.visuals = visuals;
    ctx.set_style(style);
}

fn install_system_fonts(ctx: &egui::Context) {
    let candidates: &[&str] = &[
        // Windows
        r"C:\Windows\Fonts\segoeuib.ttf",
        r"C:\Windows\Fonts\segoeui.ttf",
        // macOS
        "/System/Library/Fonts/SFNS.ttf",
        "/System/Library/Fonts/Supplemental/Arial.ttf",
        // Linux
        "/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf",
        "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    ];

    let mut fonts = egui::FontDefinitions::default();
    let mut loaded_regular = false;

    for path in candidates {
        if path.ends_with("segoeuib.ttf") {
            if let Ok(bytes) = std::fs::read(path) {
                fonts
                    .font_data
                    .insert("sys_bold".into(), egui::FontData::from_owned(bytes));
                fonts
                    .families
                    .entry(egui::FontFamily::Name("bold".into()))
                    .or_default()
                    .insert(0, "sys_bold".into());
            }
            continue;
        }
        if !loaded_regular {
            if let Ok(bytes) = std::fs::read(path) {
                fonts
                    .font_data
                    .insert("sys_regular".into(), egui::FontData::from_owned(bytes));
                fonts
                    .families
                    .entry(egui::FontFamily::Proportional)
                    .or_default()
                    .insert(0, "sys_regular".into());
                loaded_regular = true;
            }
        }
    }

    // Embed official Google Material Icons Round font for 1-to-1 Android icons
    fonts.font_data.insert(
        "material_round".into(),
        egui::FontData::from_static(include_bytes!("../assets/MaterialIconsRound-Regular.otf")),
    );
    fonts.families.insert(
        egui::FontFamily::Name("icons".into()),
        vec!["material_round".into()],
    );

    if loaded_regular {
        if !fonts.families.contains_key(&egui::FontFamily::Name("bold".into())) {
            fonts
                .families
                .insert(egui::FontFamily::Name("bold".into()), vec!["sys_regular".into()]);
        }
    }
    ctx.set_fonts(fonts);
}

pub fn bold_font(size: f32) -> egui::FontId {
    egui::FontId::new(size, egui::FontFamily::Name("bold".into()))
}

pub fn m3_switch(ui: &mut egui::Ui, on: &mut bool) -> egui::Response {
    let desired = egui::vec2(48.0, 28.0);
    let (rect, mut resp) = ui.allocate_exact_size(desired, egui::Sense::click());
    if resp.clicked() {
        *on = !*on;
        resp.mark_changed();
    }
    let how_on = ui.ctx().animate_bool(resp.id, *on);
    let p = ui.painter();

    let bg = egui::Color32::from_rgb(
        lerp_u8(SURFACE_HIGHEST.r(), PRIMARY.r(), how_on),
        lerp_u8(SURFACE_HIGHEST.g(), PRIMARY.g(), how_on),
        lerp_u8(SURFACE_HIGHEST.b(), PRIMARY.b(), how_on),
    );
    let stroke = if *on {
        egui::Stroke::NONE
    } else {
        egui::Stroke::new(1.5_f32, OUTLINE_VARIANT)
    };
    p.rect(rect, 14.0, bg, stroke);

    let radius = 8.0 + 3.0 * how_on;
    let cx = egui::lerp((rect.left() + 14.0)..=(rect.right() - 14.0), how_on);
    let thumb_color = if *on { ON_PRIMARY } else { ON_SURFACE_VARIANT };
    p.circle_filled(egui::pos2(cx, rect.center().y), radius, thumb_color);

    resp
}

fn lerp_u8(a: u8, b: u8, t: f32) -> u8 {
    (a as f32 + (b as f32 - a as f32) * t).round().clamp(0.0, 255.0) as u8
}
