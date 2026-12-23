use eframe::egui::{self, ColorImage, IconData};

/// Renders the exact Android ShadowCloud launcher icon (`ic_launcher_background.xml`
/// + `ic_launcher_foreground.xml`) into RGBA pixels at `size x size`.
pub fn render_rgba(size: u32) -> Vec<u8> {
    let mut buf = vec![0u8; (size * size * 4) as usize];
    let s = size as f32;

    for py in 0..size {
        for px in 0..size {
            // Map to 108x108 Android vector viewport
            let x = (px as f32 + 0.5) / s * 108.0;
            let y = (py as f32 + 0.5) / s * 108.0;

            // Soft rounded-square mask (r = 22 in 108-space)
            let alpha = rounded_rect_alpha(x, y, 108.0, 108.0, 22.0);
            if alpha <= 0.0 {
                continue;
            }

            // Diagonal linear gradient: #141020 -> #381E72 (0.55) -> #8B5CF6 (1.0)
            let t = ((x + y) / 216.0).clamp(0.0, 1.0);
            let (mut r, mut g, mut b) = if t < 0.55 {
                let k = t / 0.55;
                lerp_rgb((0x14, 0x10, 0x20), (0x38, 0x1E, 0x72), k)
            } else {
                let k = (t - 0.55) / 0.45;
                lerp_rgb((0x38, 0x1E, 0x72), (0x8B, 0x5C, 0xF6), k)
            };

            // Stylized cloud silhouette (#F3EDFF) matching ic_launcher_foreground.xml
            if inside_cloud(x, y) {
                r = 0xF3 as f32;
                g = 0xED as f32;
                b = 0xFF as f32;
            }

            // 6 purple soundwave bars (#6750A4) inside the cloud
            if inside_bars(x, y) {
                r = 0x67 as f32;
                g = 0x50 as f32;
                b = 0xA4 as f32;
            }

            let idx = ((py * size + px) * 4) as usize;
            buf[idx] = r.round().clamp(0.0, 255.0) as u8;
            buf[idx + 1] = g.round().clamp(0.0, 255.0) as u8;
            buf[idx + 2] = b.round().clamp(0.0, 255.0) as u8;
            buf[idx + 3] = (alpha * 255.0).round().clamp(0.0, 255.0) as u8;
        }
    }
    buf
}

pub fn window_icon() -> IconData {
    let size = 128;
    IconData {
        rgba: render_rgba(size),
        width: size,
        height: size,
    }
}

pub fn logo_texture(ctx: &egui::Context) -> egui::TextureHandle {
    let size = 96;
    let rgba = render_rgba(size);
    let img = ColorImage::from_rgba_unmultiplied([size as usize, size as usize], &rgba);
    ctx.load_texture("shadowcloud_logo", img, egui::TextureOptions::LINEAR)
}

fn lerp_rgb(a: (u8, u8, u8), b: (u8, u8, u8), t: f32) -> (f32, f32, f32) {
    (
        a.0 as f32 + (b.0 as f32 - a.0 as f32) * t,
        a.1 as f32 + (b.1 as f32 - a.1 as f32) * t,
        a.2 as f32 + (b.2 as f32 - a.2 as f32) * t,
    )
}

fn rounded_rect_alpha(x: f32, y: f32, w: f32, h: f32, r: f32) -> f32 {
    let cx = x.clamp(r, w - r);
    let cy = y.clamp(r, h - r);
    let dx = x - cx;
    let dy = y - cy;
    let dist = (dx * dx + dy * dy).sqrt();
    if dist <= r - 0.8 {
        1.0
    } else if dist >= r + 0.8 {
        0.0
    } else {
        1.0 - (dist - (r - 0.8)) / 1.6
    }
}

fn in_circle(x: f32, y: f32, cx: f32, cy: f32, r: f32) -> bool {
    let dx = x - cx;
    let dy = y - cy;
    dx * dx + dy * dy <= r * r
}

fn inside_cloud(x: f32, y: f32) -> bool {
    // Base pill: (25, 47) .. (81, 67)
    let in_base = x >= 35.0 && x <= 72.5 && y >= 47.0 && y <= 67.0;
    let left_cap = in_circle(x, y, 35.0, 57.0, 10.0);
    let right_cap = in_circle(x, y, 71.5, 57.5, 9.5);
    let main_dome = in_circle(x, y, 47.0, 49.0, 14.5);
    let mid_dome = in_circle(x, y, 63.0, 49.0, 10.8);
    in_base || left_cap || right_cap || main_dome || mid_dome
}

fn inside_bars(x: f32, y: f32) -> bool {
    const BARS: &[(f32, f32, f32, f32)] = &[
        (36.0, 52.0, 39.0, 62.0),
        (42.0, 46.0, 45.0, 62.0),
        (48.0, 42.0, 51.0, 62.0),
        (54.0, 48.0, 57.0, 62.0),
        (60.0, 44.0, 63.0, 62.0),
        (66.0, 50.0, 69.0, 62.0),
    ];
    BARS.iter()
        .any(|&(x0, y0, x1, y1)| x >= x0 && x <= x1 && y >= y0 && y <= y1)
}
