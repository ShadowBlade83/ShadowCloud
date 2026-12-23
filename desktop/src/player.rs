use rodio::{Decoder, OutputStream, OutputStreamHandle, Sink};
use std::io::Cursor;
use std::sync::{Arc, Mutex};

pub struct AudioPlayer {
    _stream: Option<OutputStream>,
    handle: Option<OutputStreamHandle>,
    sink: Arc<Mutex<Option<Sink>>>,
    pub volume: f32,
}

use std::time::Duration;

impl AudioPlayer {
    pub fn new(volume: f32) -> Self {
        let (stream, handle) = match OutputStream::try_default() {
            Ok((s, h)) => (Some(s), Some(h)),
            Err(e) => {
                log::warn!("Audio output unavailable: {e}");
                (None, None)
            }
        };
        Self {
            _stream: stream,
            handle,
            sink: Arc::new(Mutex::new(None)),
            volume,
        }
    }

    pub fn play_bytes(&self, data: Vec<u8>) -> Result<(), String> {
        let handle = self.handle.as_ref().ok_or("Аудиоустройство недоступно")?;
        let cursor = Cursor::new(data);
        let source = Decoder::new(cursor).map_err(|e| format!("Ошибка декодера: {e}"))?;
        let sink = Sink::try_new(handle).map_err(|e| e.to_string())?;
        sink.set_volume(self.volume);
        sink.append(source);
        sink.play();
        let old = { self.sink.lock().unwrap().replace(sink) };
        if let Some(old) = old {
            old.stop();
        }
        Ok(())
    }

    pub fn toggle_pause(&self) -> bool {
        if let Some(sink) = self.sink.lock().unwrap().as_ref() {
            if sink.is_paused() {
                sink.play();
                return true;
            } else {
                sink.pause();
                return false;
            }
        }
        false
    }

    pub fn is_paused(&self) -> bool {
        self.sink
            .lock()
            .unwrap()
            .as_ref()
            .map(|s| s.is_paused())
            .unwrap_or(true)
    }

    pub fn set_volume(&mut self, v: f32) {
        self.volume = v.clamp(0.0, 1.0);
        if let Some(sink) = self.sink.lock().unwrap().as_ref() {
            sink.set_volume(self.volume);
        }
    }

    pub fn stop(&self) {
        let old = { self.sink.lock().unwrap().take() };
        if let Some(old) = old {
            old.stop();
        }
    }

    pub fn position(&self) -> Duration {
        self.sink
            .lock()
            .unwrap()
            .as_ref()
            .map(|s| s.get_pos())
            .unwrap_or(Duration::ZERO)
    }

    pub fn has_track(&self) -> bool {
        self.sink.lock().unwrap().is_some()
    }

    pub fn is_finished(&self) -> bool {
        self.sink
            .lock()
            .unwrap()
            .as_ref()
            .map(|s| s.empty())
            .unwrap_or(false)
    }

    pub fn try_seek(&self, pos: Duration) {
        if let Some(sink) = self.sink.lock().unwrap().as_ref() {
            let _ = sink.try_seek(pos);
        }
    }
}
