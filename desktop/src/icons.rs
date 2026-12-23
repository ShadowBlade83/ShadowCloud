use eframe::egui::{self, pos2, vec2, Color32, Painter, Pos2, Rect, Stroke};

pub fn draw_home(p: &Painter, c: Pos2, s: f32, color: Color32) {
    let r = s * 0.44;
    let st = Stroke::new(1.8_f32, color);
    let pts = vec![
        pos2(c.x, c.y - r),
        pos2(c.x + r, c.y - r * 0.1),
        pos2(c.x + r * 0.78, c.y - r * 0.1),
        pos2(c.x + r * 0.78, c.y + r * 0.85),
        pos2(c.x + r * 0.24, c.y + r * 0.85),
        pos2(c.x + r * 0.24, c.y + r * 0.25),
        pos2(c.x - r * 0.24, c.y + r * 0.25),
        pos2(c.x - r * 0.24, c.y + r * 0.85),
        pos2(c.x - r * 0.78, c.y + r * 0.85),
        pos2(c.x - r * 0.78, c.y - r * 0.1),
        pos2(c.x - r, c.y - r * 0.1),
    ];
    p.add(egui::Shape::closed_line(pts, st));
}

pub fn draw_search(p: &Painter, c: Pos2, s: f32, color: Color32) {
    let r = s * 0.3;
    let st = Stroke::new(1.9_f32, color);
    let cc = pos2(c.x - r * 0.25, c.y - r * 0.25);
    p.circle_stroke(cc, r, st);
    p.line_segment(
        [
            pos2(cc.x + r * 0.72, cc.y + r * 0.72),
            pos2(c.x + s * 0.38, c.y + s * 0.38),
        ],
        st,
    );
}

pub fn draw_library(p: &Painter, c: Pos2, s: f32, color: Color32) {
    let st = Stroke::new(1.8_f32, color);
    let x0 = c.x - s * 0.36;
    let y0 = c.y - s * 0.36;
    let r = Rect::from_min_size(pos2(x0 + 2.0, y0), vec2(s * 0.68, s * 0.68));
    p.rect_stroke(r, 3.0, st);
    // Little music note inside
    let nc = r.center();
    p.circle_filled(pos2(nc.x - 2.0, nc.y + 3.0), 2.3, color);
    p.line_segment([pos2(nc.x + 0.2, nc.y + 3.0), pos2(nc.x + 0.2, nc.y - 4.0)], st);
    p.line_segment([pos2(nc.x + 0.2, nc.y - 4.0), pos2(nc.x + 4.5, nc.y - 2.5)], st);
    // Back L-line
    p.line_segment(
        [pos2(x0 - 2.0, y0 + 4.0), pos2(x0 - 2.0, c.y + s * 0.42)],
        st,
    );
    p.line_segment(
        [pos2(x0 - 2.0, c.y + s * 0.42), pos2(c.x + s * 0.24, c.y + s * 0.42)],
        st,
    );
}

pub fn draw_settings(p: &Painter, c: Pos2, s: f32, color: Color32) {
    let st = Stroke::new(1.8_f32, color);
    p.circle_stroke(c, s * 0.18, st);
    p.circle_stroke(c, s * 0.34, Stroke::new(2.2_f32, color));
    for i in 0..8 {
        let a = (i as f32) * std::f32::consts::TAU / 8.0;
        let p1 = pos2(c.x + a.cos() * s * 0.32, c.y + a.sin() * s * 0.32);
        let p2 = pos2(c.x + a.cos() * s * 0.44, c.y + a.sin() * s * 0.44);
        p.line_segment([p1, p2], Stroke::new(2.6_f32, color));
    }
}

pub fn draw_play(p: &Painter, c: Pos2, s: f32, color: Color32) {
    let r = s * 0.38;
    let pts = vec![
        pos2(c.x - r * 0.58, c.y - r * 0.85),
        pos2(c.x + r * 0.92, c.y),
        pos2(c.x - r * 0.58, c.y + r * 0.85),
    ];
    p.add(egui::Shape::convex_polygon(pts, color, Stroke::NONE));
}

pub fn draw_pause(p: &Painter, c: Pos2, s: f32, color: Color32) {
    let w = (s * 0.19).max(3.0);
    let h = s * 0.62;
    let gap = s * 0.12;
    p.rect_filled(
        Rect::from_center_size(pos2(c.x - gap - w * 0.5, c.y), vec2(w, h)),
        2.0,
        color,
    );
    p.rect_filled(
        Rect::from_center_size(pos2(c.x + gap + w * 0.5, c.y), vec2(w, h)),
        2.0,
        color,
    );
}

pub fn draw_next(p: &Painter, c: Pos2, s: f32, color: Color32) {
    let r = s * 0.34;
    let pts = vec![
        pos2(c.x - r * 0.85, c.y - r * 0.82),
        pos2(c.x + r * 0.45, c.y),
        pos2(c.x - r * 0.85, c.y + r * 0.82),
    ];
    p.add(egui::Shape::convex_polygon(pts, color, Stroke::NONE));
    p.rect_filled(
        Rect::from_center_size(pos2(c.x + r * 0.72, c.y), vec2(2.6, r * 1.6)),
        1.2,
        color,
    );
}

pub fn draw_prev(p: &Painter, c: Pos2, s: f32, color: Color32) {
    let r = s * 0.34;
    let pts = vec![
        pos2(c.x + r * 0.85, c.y - r * 0.82),
        pos2(c.x - r * 0.45, c.y),
        pos2(c.x + r * 0.85, c.y + r * 0.82),
    ];
    p.add(egui::Shape::convex_polygon(pts, color, Stroke::NONE));
    p.rect_filled(
        Rect::from_center_size(pos2(c.x - r * 0.72, c.y), vec2(2.6, r * 1.6)),
        1.2,
        color,
    );
}

pub fn draw_shuffle(p: &Painter, c: Pos2, s: f32, color: Color32) {
    let st = Stroke::new(1.8_f32, color);
    let r = s * 0.36;
    p.line_segment([pos2(c.x - r, c.y - r * 0.55), pos2(c.x - r * 0.2, c.y - r * 0.55)], st);
    p.line_segment([pos2(c.x - r * 0.2, c.y - r * 0.55), pos2(c.x + r * 0.2, c.y + r * 0.55)], st);
    p.line_segment([pos2(c.x + r * 0.2, c.y + r * 0.55), pos2(c.x + r, c.y + r * 0.55)], st);

    p.line_segment([pos2(c.x - r, c.y + r * 0.55), pos2(c.x - r * 0.2, c.y + r * 0.55)], st);
    p.line_segment([pos2(c.x - r * 0.2, c.y + r * 0.55), pos2(c.x + r * 0.2, c.y - r * 0.55)], st);
    p.line_segment([pos2(c.x + r * 0.2, c.y - r * 0.55), pos2(c.x + r, c.y - r * 0.55)], st);
    // Tiny arrow tips
    p.line_segment([pos2(c.x + r - 3.5, c.y - r * 0.55 - 3.0), pos2(c.x + r, c.y - r * 0.55)], st);
    p.line_segment([pos2(c.x + r - 3.5, c.y + r * 0.55 + 3.0), pos2(c.x + r, c.y + r * 0.55)], st);
}

pub fn draw_heart(p: &Painter, c: Pos2, s: f32, color: Color32, filled: bool) {
    let r = s * 0.38;
    let pts: Vec<Pos2> = (0..=24)
        .map(|i| {
            let t = (i as f32) / 24.0 * std::f32::consts::TAU;
            let x = 16.0 * t.sin().powi(3);
            let y = -(13.0 * t.cos() - 5.0 * (2.0 * t).cos() - 2.0 * (3.0 * t).cos() - (4.0 * t).cos());
            pos2(c.x + x / 17.0 * r, c.y + (y - 1.5) / 17.0 * r)
        })
        .collect();
    if filled {
        p.add(egui::Shape::convex_polygon(pts, color, Stroke::NONE));
    } else {
        p.add(egui::Shape::closed_line(pts, Stroke::new(1.7_f32, color)));
    }
}

pub fn draw_shield(p: &Painter, c: Pos2, s: f32, color: Color32) {
    let r = s * 0.4;
    let pts = vec![
        pos2(c.x, c.y - r),
        pos2(c.x + r * 0.82, c.y - r * 0.56),
        pos2(c.x + r * 0.72, c.y + r * 0.25),
        pos2(c.x, c.y + r * 0.96),
        pos2(c.x - r * 0.72, c.y + r * 0.25),
        pos2(c.x - r * 0.82, c.y - r * 0.56),
    ];
    p.add(egui::Shape::closed_line(pts, Stroke::new(1.8_f32, color)));
    p.circle_filled(c, s * 0.12, color);
}

pub fn draw_music_note(p: &Painter, c: Pos2, s: f32, color: Color32) {
    let r = s * 0.34;
    let st = Stroke::new((s * 0.08).max(1.8), color);
    p.circle_filled(pos2(c.x - r * 0.42, c.y + r * 0.55), r * 0.26, color);
    p.circle_filled(pos2(c.x + r * 0.45, c.y + r * 0.38), r * 0.26, color);
    p.line_segment([pos2(c.x - r * 0.18, c.y + r * 0.55), pos2(c.x - r * 0.18, c.y - r * 0.6)], st);
    p.line_segment([pos2(c.x + r * 0.68, c.y + r * 0.38), pos2(c.x + r * 0.68, c.y - r * 0.78)], st);
    p.line_segment([pos2(c.x - r * 0.18, c.y - r * 0.6), pos2(c.x + r * 0.68, c.y - r * 0.78)], st);
}

pub fn draw_refresh(p: &Painter, c: Pos2, s: f32, color: Color32) {
    let r = s * 0.33;
    let st = Stroke::new(1.9_f32, color);
    let pts: Vec<Pos2> = (0..=18)
        .map(|i| {
            let a = -0.3 + (i as f32) / 18.0 * std::f32::consts::TAU * 0.8;
            pos2(c.x + a.cos() * r, c.y + a.sin() * r)
        })
        .collect();
    if let Some(&end) = pts.last() {
        p.add(egui::Shape::line(pts, st));
        p.line_segment([end, pos2(end.x - 4.0, end.y - 2.0)], st);
        p.line_segment([end, pos2(end.x + 1.0, end.y - 4.5)], st);
    }
}

pub fn draw_volume(p: &Painter, c: Pos2, s: f32, color: Color32) {
    let r = s * 0.36;
    let pts = vec![
        pos2(c.x - r * 0.8, c.y - r * 0.3),
        pos2(c.x - r * 0.35, c.y - r * 0.3),
        pos2(c.x + r * 0.15, c.y - r * 0.75),
        pos2(c.x + r * 0.15, c.y + r * 0.75),
        pos2(c.x - r * 0.35, c.y + r * 0.3),
        pos2(c.x - r * 0.8, c.y + r * 0.3),
    ];
    p.add(egui::Shape::convex_polygon(pts, color, Stroke::NONE));
    let st = Stroke::new(1.7_f32, color);
    p.line_segment([pos2(c.x + r * 0.45, c.y - r * 0.3), pos2(c.x + r * 0.55, c.y)], st);
    p.line_segment([pos2(c.x + r * 0.55, c.y), pos2(c.x + r * 0.45, c.y + r * 0.3)], st);
}

pub fn draw_back(p: &Painter, c: Pos2, s: f32, color: Color32) {
    let r = s * 0.34;
    let st = Stroke::new(2.0_f32, color);
    p.line_segment([pos2(c.x + r * 0.8, c.y), pos2(c.x - r * 0.65, c.y)], st);
    p.line_segment([pos2(c.x - r * 0.65, c.y), pos2(c.x, c.y - r * 0.65)], st);
    p.line_segment([pos2(c.x - r * 0.65, c.y), pos2(c.x, c.y + r * 0.65)], st);
}

pub fn draw_chevron_up(p: &Painter, c: Pos2, s: f32, color: Color32) {
    let r = s * 0.34;
    let st = Stroke::new(2.1_f32, color);
    p.line_segment([pos2(c.x - r, c.y + r * 0.42), pos2(c.x, c.y - r * 0.48)], st);
    p.line_segment([pos2(c.x, c.y - r * 0.48), pos2(c.x + r, c.y + r * 0.42)], st);
}

pub fn draw_chevron_down(p: &Painter, c: Pos2, s: f32, color: Color32) {
    let r = s * 0.34;
    let st = Stroke::new(2.1_f32, color);
    p.line_segment([pos2(c.x - r, c.y - r * 0.42), pos2(c.x, c.y + r * 0.48)], st);
    p.line_segment([pos2(c.x, c.y + r * 0.48), pos2(c.x + r, c.y - r * 0.42)], st);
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
