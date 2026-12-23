use rodio::{OutputStream, OutputStreamHandle, Sink, Source};
use std::io::Cursor;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use symphonia::core::audio::SampleBuffer;
use symphonia::core::codecs::{DecoderOptions, CODEC_TYPE_NULL};
use symphonia::core::errors::Error as SymphoniaError;
use symphonia::core::formats::FormatOptions;
use symphonia::core::io::MediaSourceStream;
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;

struct PcmState {
    samples: Mutex<Vec<f32>>,
    cursor: AtomicUsize,
    done: AtomicBool,
    channels: u16,
    sample_rate: u32,
}

struct StreamingPcmSource {
    state: Arc<PcmState>,
}

impl Iterator for StreamingPcmSource {
    type Item = f32;

    fn next(&mut self) -> Option<f32> {
        loop {
            let idx = self.state.cursor.load(Ordering::Relaxed);
            {
                let guard = self.state.samples.lock().unwrap();
                if idx < guard.len() {
                    self.state.cursor.store(idx + 1, Ordering::Relaxed);
                    return Some(guard[idx]);
                }
            }
            if self.state.done.load(Ordering::Relaxed) {
                return None;
            }
            // Wait briefly for the background decoder thread to push more PCM samples
            std::thread::sleep(Duration::from_millis(2));
        }
    }
}

impl Source for StreamingPcmSource {
    fn current_frame_len(&self) -> Option<usize> {
        None
    }

    fn channels(&self) -> u16 {
        self.state.channels
    }

    fn sample_rate(&self) -> u32 {
        self.state.sample_rate
    }

    fn total_duration(&self) -> Option<Duration> {
        None
    }
}

pub struct AudioPlayer {
    _stream: Option<OutputStream>,
    handle: Option<OutputStreamHandle>,
    sink: Arc<Mutex<Option<Sink>>>,
    pcm: Arc<Mutex<Option<Arc<PcmState>>>>,
    gen: Arc<AtomicU64>,
    pub volume: f32,
}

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
            pcm: Arc::new(Mutex::new(None)),
            gen: Arc::new(AtomicU64::new(0)),
            volume,
        }
    }

    pub fn play_bytes(&self, data: Vec<u8>) -> Result<(), String> {
        let handle = self.handle.as_ref().ok_or("Аудиоустройство недоступно")?;
        if data.is_empty() {
            return Err("Пустые аудиоданные".into());
        }

        let is_mp4 = data.len() >= 12 && &data[4..8] == b"ftyp";
        let mut hint = Hint::new();
        hint.with_extension(if is_mp4 { "mp4" } else { "mp3" });

        let mss = MediaSourceStream::new(Box::new(Cursor::new(data)), Default::default());
        let probed = symphonia::default::get_probe()
            .format(
                &hint,
                mss,
                &FormatOptions {
                    enable_gapless: true,
                    ..Default::default()
                },
                &MetadataOptions::default(),
            )
            .map_err(|e| format!("Формат не распознан: {e}"))?;

        let mut format = probed.format;
        let track = format
            .tracks()
            .iter()
            .find(|t| t.codec_params.codec != CODEC_TYPE_NULL)
            .ok_or("Аудиодорожка не найдена")?;
        let track_id = track.id;
        let codec_params = track.codec_params.clone();
        let channels = codec_params.channels.map(|c| c.count()).unwrap_or(2) as u16;
        let sample_rate = codec_params.sample_rate.unwrap_or(44_100);

        let mut decoder = symphonia::default::get_codecs()
            .make(&codec_params, &DecoderOptions::default())
            .map_err(|e| format!("Ошибка кодека: {e}"))?;

        let pcm_state = Arc::new(PcmState {
            samples: Mutex::new(Vec::with_capacity(sample_rate as usize * channels as usize * 30)),
            cursor: AtomicUsize::new(0),
            done: AtomicBool::new(false),
            channels,
            sample_rate,
        });

        let sink = Sink::try_new(handle).map_err(|e| e.to_string())?;
        sink.set_volume(self.volume);
        sink.append(StreamingPcmSource {
            state: pcm_state.clone(),
        });
        sink.play();

        let my_gen = self.gen.fetch_add(1, Ordering::SeqCst) + 1;
        let gen_arc = self.gen.clone();
        {
            *self.pcm.lock().unwrap() = Some(pcm_state.clone());
        }
        let old = { self.sink.lock().unwrap().replace(sink) };
        if let Some(old) = old {
            old.stop();
        }

        // Background decode thread pushing PCM into `pcm_state.samples`
        std::thread::spawn(move || {
            let mut sample_buf: Option<SampleBuffer<f32>> = None;
            loop {
                if gen_arc.load(Ordering::SeqCst) != my_gen {
                    break;
                }
                let packet = match format.next_packet() {
                    Ok(p) => p,
                    Err(SymphoniaError::IoError(e))
                        if e.kind() == std::io::ErrorKind::UnexpectedEof =>
                    {
                        break;
                    }
                    Err(SymphoniaError::ResetRequired) => {
                        decoder.reset();
                        continue;
                    }
                    Err(_) => break,
                };
                if packet.track_id() != track_id {
                    continue;
                }
                match decoder.decode(&packet) {
                    Ok(decoded) => {
                        let spec = *decoded.spec();
                        let frames = decoded.frames() as u64;
                        if frames == 0 {
                            continue;
                        }
                        let buf = sample_buf.get_or_insert_with(|| {
                            SampleBuffer::<f32>::new(frames.max(4096), spec)
                        });
                        if buf.capacity() < frames as usize * spec.channels.count() {
                            *buf = SampleBuffer::<f32>::new(frames, spec);
                        }
                        buf.copy_interleaved_ref(decoded);
                        let mut guard = pcm_state.samples.lock().unwrap();
                        guard.extend_from_slice(buf.samples());
                    }
                    Err(SymphoniaError::DecodeError(_)) => continue,
                    Err(_) => break,
                }
            }
            pcm_state.done.store(true, Ordering::Relaxed);
        });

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
        self.gen.fetch_add(1, Ordering::SeqCst);
        if let Some(state) = self.pcm.lock().unwrap().take() {
            state.done.store(true, Ordering::Relaxed);
        }
        let old = { self.sink.lock().unwrap().take() };
        if let Some(old) = old {
            old.stop();
        }
    }

    pub fn position(&self) -> Duration {
        let guard = self.pcm.lock().unwrap();
        let Some(state) = guard.as_ref() else {
            return Duration::ZERO;
        };
        let per_sec = (state.sample_rate as u64 * state.channels as u64).max(1);
        let idx = state.cursor.load(Ordering::Relaxed) as u64;
        Duration::from_secs_f64(idx as f64 / per_sec as f64)
    }

    pub fn has_track(&self) -> bool {
        self.pcm.lock().unwrap().is_some()
    }

    pub fn is_finished(&self) -> bool {
        let guard = self.pcm.lock().unwrap();
        let Some(state) = guard.as_ref() else {
            return false;
        };
        if !state.done.load(Ordering::Relaxed) {
            return false;
        }
        let len = state.samples.lock().unwrap().len();
        state.cursor.load(Ordering::Relaxed) >= len && len > 0
    }

    pub fn try_seek(&self, pos: Duration) {
        let guard = self.pcm.lock().unwrap();
        let Some(state) = guard.as_ref() else {
            return;
        };
        let per_sec = state.sample_rate as f64 * state.channels as f64;
        let channels = state.channels as usize;
        let target = ((pos.as_secs_f64() * per_sec) as usize / channels) * channels;
        let len = state.samples.lock().unwrap().len();
        if len == 0 {
            return;
        }
        let clamped = (target.min(len.saturating_sub(channels)) / channels) * channels;
        state.cursor.store(clamped, Ordering::Relaxed);
    }
}
