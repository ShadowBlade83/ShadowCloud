use rodio::{OutputStream, OutputStreamHandle, Sink, Source};
use std::io::{self, Read, Seek, SeekFrom};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::time::Duration;
use symphonia::core::audio::SampleBuffer;
use symphonia::core::codecs::{DecoderOptions, CODEC_TYPE_NULL};
use symphonia::core::errors::Error as SymphoniaError;
use symphonia::core::formats::FormatOptions;
use symphonia::core::io::{MediaSource, MediaSourceStream};
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;

/// Shared progressive buffer populated by an async HTTP/HLS streamer and read
/// incrementally by symphonia so Desktop playback starts after the first chunk.
pub struct StreamBuffer {
    data: Mutex<Vec<u8>>,
    condvar: Condvar,
    eof: AtomicBool,
    cancelled: AtomicBool,
    total_len: AtomicU64,
    error: Mutex<Option<String>>,
}

impl StreamBuffer {
    pub fn new() -> Self {
        Self {
            data: Mutex::new(Vec::with_capacity(512 * 1024)),
            condvar: Condvar::new(),
            eof: AtomicBool::new(false),
            cancelled: AtomicBool::new(false),
            total_len: AtomicU64::new(0),
            error: Mutex::new(None),
        }
    }

    pub fn set_total_len(&self, len: u64) {
        self.total_len.store(len, Ordering::Relaxed);
    }

    pub fn push(&self, chunk: &[u8]) {
        if self.cancelled.load(Ordering::Relaxed) || chunk.is_empty() {
            return;
        }
        {
            let mut g = self.data.lock().unwrap();
            g.extend_from_slice(chunk);
        }
        self.condvar.notify_all();
    }

    pub fn len(&self) -> usize {
        self.data.lock().unwrap().len()
    }

    pub fn finish(&self) {
        self.eof.store(true, Ordering::Release);
        self.condvar.notify_all();
    }

    pub fn fail(&self, msg: String) {
        *self.error.lock().unwrap() = Some(msg);
        self.eof.store(true, Ordering::Release);
        self.condvar.notify_all();
    }

    pub fn cancel(&self) {
        self.cancelled.store(true, Ordering::Release);
        self.eof.store(true, Ordering::Release);
        self.condvar.notify_all();
    }

    pub fn is_cancelled(&self) -> bool {
        self.cancelled.load(Ordering::Acquire)
    }

    pub fn first_bytes(&self, n: usize) -> Vec<u8> {
        let g = self.data.lock().unwrap();
        g[..g.len().min(n)].to_vec()
    }
}

struct StreamReader {
    buf: Arc<StreamBuffer>,
    pos: u64,
}

impl Read for StreamReader {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        if out.is_empty() {
            return Ok(0);
        }
        let mut guard = self.buf.data.lock().unwrap();
        loop {
            if self.buf.cancelled.load(Ordering::Acquire) {
                return Ok(0);
            }
            let p = self.pos as usize;
            if p < guard.len() {
                let avail = guard.len() - p;
                let n = avail.min(out.len());
                out[..n].copy_from_slice(&guard[p..p + n]);
                self.pos += n as u64;
                return Ok(n);
            }
            if let Some(err) = self.buf.error.lock().unwrap().clone() {
                return Err(io::Error::new(io::ErrorKind::Other, err));
            }
            if self.buf.eof.load(Ordering::Acquire) {
                return Ok(0);
            }
            let (g, _) = self
                .buf
                .condvar
                .wait_timeout(guard, Duration::from_millis(120))
                .unwrap();
            guard = g;
        }
    }
}

impl Seek for StreamReader {
    fn seek(&mut self, style: SeekFrom) -> io::Result<u64> {
        match style {
            SeekFrom::Start(p) => {
                self.pos = p;
                Ok(self.pos)
            }
            SeekFrom::Current(delta) => {
                if delta == 0 {
                    return Ok(self.pos);
                }
                let next = if delta >= 0 {
                    self.pos.saturating_add(delta as u64)
                } else {
                    self.pos.saturating_sub((-delta) as u64)
                };
                self.pos = next;
                Ok(self.pos)
            }
            SeekFrom::End(_) => Err(io::Error::new(
                io::ErrorKind::Unsupported,
                "seek from end unsupported on live stream",
            )),
        }
    }
}

impl MediaSource for StreamReader {
    fn is_seekable(&self) -> bool {
        false
    }

    fn byte_len(&self) -> Option<u64> {
        let l = self.buf.total_len.load(Ordering::Relaxed);
        if l > 0 { Some(l) } else { None }
    }
}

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
        if data.is_empty() {
            return Err("Пустые аудиоданные".into());
        }
        let is_mp4 = data.len() >= 12 && &data[4..8] == b"ftyp";
        let buf = Arc::new(StreamBuffer::new());
        buf.set_total_len(data.len() as u64);
        buf.push(&data);
        buf.finish();
        self.play_stream(buf, is_mp4)
    }

    /// Begins decoding and playing immediately from a live `StreamBuffer` while
    /// HTTP/HLS chunks keep arriving in the background.
    pub fn play_stream(&self, stream_buf: Arc<StreamBuffer>, is_mp4: bool) -> Result<(), String> {
        let handle = self.handle.as_ref().ok_or("Аудиоустройство недоступно")?;
        let mut hint = Hint::new();
        hint.with_extension(if is_mp4 { "mp4" } else { "mp3" });

        let pcm_state = Arc::new(PcmState {
            samples: Mutex::new(Vec::with_capacity(44_100 * 2 * 30)),
            cursor: AtomicUsize::new(0),
            done: AtomicBool::new(false),
            channels: 2,
            sample_rate: 44_100,
        });

        let my_gen = self.gen.fetch_add(1, Ordering::SeqCst) + 1;
        let gen_arc = self.gen.clone();
        let handle_clone = handle.clone();
        let sink_arc = self.sink.clone();
        let pcm_arc = self.pcm.clone();
        let volume = self.volume;

        // Replace any previous sink immediately so old audio stops right away.
        {
            *pcm_arc.lock().unwrap() = Some(pcm_state.clone());
        }
        if let Some(old) = sink_arc.lock().unwrap().take() {
            old.stop();
        }

        // Probe + decode on a background thread so UI never blocks waiting for stream headers.
        std::thread::spawn(move || {
            let reader = StreamReader {
                buf: stream_buf.clone(),
                pos: 0,
            };
            let mss = MediaSourceStream::new(Box::new(reader), Default::default());
            let probed = match symphonia::default::get_probe().format(
                &hint,
                mss,
                &FormatOptions {
                    enable_gapless: true,
                    ..Default::default()
                },
                &MetadataOptions::default(),
            ) {
                Ok(p) => p,
                Err(e) => {
                    log::warn!("symphonia probe failed: {e}");
                    pcm_state.done.store(true, Ordering::Relaxed);
                    return;
                }
            };

            if gen_arc.load(Ordering::SeqCst) != my_gen || stream_buf.is_cancelled() {
                pcm_state.done.store(true, Ordering::Relaxed);
                return;
            }

            let mut format = probed.format;
            let Some(track) = format
                .tracks()
                .iter()
                .find(|t| t.codec_params.codec != CODEC_TYPE_NULL)
            else {
                pcm_state.done.store(true, Ordering::Relaxed);
                return;
            };
            let track_id = track.id;
            let codec_params = track.codec_params.clone();
            let channels = codec_params.channels.map(|c| c.count()).unwrap_or(2) as u16;
            let sample_rate = codec_params.sample_rate.unwrap_or(44_100);

            let mut decoder = match symphonia::default::get_codecs()
                .make(&codec_params, &DecoderOptions::default())
            {
                Ok(d) => d,
                Err(e) => {
                    log::warn!("symphonia decoder init failed: {e}");
                    pcm_state.done.store(true, Ordering::Relaxed);
                    return;
                }
            };

            let live_state = Arc::new(PcmState {
                samples: Mutex::new(Vec::with_capacity(sample_rate as usize * channels as usize * 30)),
                cursor: AtomicUsize::new(0),
                done: AtomicBool::new(false),
                channels,
                sample_rate,
            });

            if gen_arc.load(Ordering::SeqCst) != my_gen || stream_buf.is_cancelled() {
                return;
            }

            if let Ok(sink) = Sink::try_new(&handle_clone) {
                sink.set_volume(volume);
                sink.append(StreamingPcmSource {
                    state: live_state.clone(),
                });
                sink.play();
                *pcm_arc.lock().unwrap() = Some(live_state.clone());
                let old = sink_arc.lock().unwrap().replace(sink);
                if let Some(old) = old {
                    old.stop();
                }
            } else {
                live_state.done.store(true, Ordering::Relaxed);
                return;
            }

            let mut sample_buf: Option<SampleBuffer<f32>> = None;
            loop {
                if gen_arc.load(Ordering::SeqCst) != my_gen || stream_buf.is_cancelled() {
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
                        let mut guard = live_state.samples.lock().unwrap();
                        guard.extend_from_slice(buf.samples());
                    }
                    Err(SymphoniaError::DecodeError(_)) => continue,
                    Err(_) => break,
                }
            }
            live_state.done.store(true, Ordering::Relaxed);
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
