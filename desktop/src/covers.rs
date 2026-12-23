use crate::soundcloud::SoundCloudClient;
use eframe::egui::{self, ColorImage, TextureHandle, TextureOptions};
use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Mutex};

#[derive(Default)]
pub struct CoverCache {
    textures: HashMap<String, TextureHandle>,
    pending: Arc<Mutex<Vec<(String, ColorImage)>>>,
    requested: HashSet<String>,
    failed: Arc<Mutex<HashSet<String>>>,
}

impl CoverCache {
    pub fn drain_ready(&mut self, ctx: &egui::Context) {
        let items: Vec<(String, ColorImage)> = {
            let mut p = self.pending.lock().unwrap();
            if p.is_empty() {
                return;
            }
            p.drain(..).collect()
        };
        for (url, img) in items {
            let handle = ctx.load_texture(url.clone(), img, TextureOptions::LINEAR);
            self.textures.insert(url, handle);
        }
    }

    pub fn get_or_fetch(
        &mut self,
        url: &str,
        client: &SoundCloudClient,
        rt: &tokio::runtime::Handle,
        ctx: &egui::Context,
    ) -> Option<&TextureHandle> {
        if self.textures.contains_key(url) {
            return self.textures.get(url);
        }
        if !self.requested.contains(url) && !self.failed.lock().unwrap().contains(url) {
            self.requested.insert(url.to_owned());
            let c = client.clone();
            let u = url.to_owned();
            let pending = self.pending.clone();
            let failed = self.failed.clone();
            let ctx = ctx.clone();
            rt.spawn(async move {
                match c.download_bytes(&u).await {
                    Ok(bytes) => {
                        if let Ok(img) = image::load_from_memory(&bytes) {
                            let rgba = img.to_rgba8();
                            let (w, h) = rgba.dimensions();
                            let color_img =
                                ColorImage::from_rgba_unmultiplied([w as usize, h as usize], rgba.as_raw());
                            pending.lock().unwrap().push((u, color_img));
                            ctx.request_repaint();
                            return;
                        }
                        failed.lock().unwrap().insert(u);
                    }
                    Err(_) => {
                        failed.lock().unwrap().insert(u);
                    }
                }
            });
        }
        None
    }

    pub fn clear(&mut self) {
        self.textures.clear();
        self.requested.clear();
        self.failed.lock().unwrap().clear();
    }
}
