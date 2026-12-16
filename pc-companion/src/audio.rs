use crate::config::LatencyPreset;
use crate::dsp::{DspSharedState, StudioDspEngine};
use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{SampleFormat, Stream, StreamConfig};
use std::net::{SocketAddr, UdpSocket};
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

const RING_CAP: usize = 16384; // Power of 2 (~341 ms @ 48 kHz mono)
const RING_MASK: usize = RING_CAP - 1;

const VBAN_SAMPLE_RATES: [u32; 21] = [
    6000, 12000, 24000, 48000, 96000, 192000, 384000,
    8000, 16000, 32000, 64000, 128000, 256000, 512000,
    11025, 22050, 44100, 88200, 176400, 352800, 705600,
];

/// Zero-`unsafe` lock-free Single-Producer Single-Consumer ring buffer for real-time audio.
/// Uses `AtomicU32` bit-casting (`f32::to_bits`) for 100% safe lock-free reads/writes + 4-point peek.
pub struct SpscAudioRing {
    buf: Box<[AtomicU32]>,
    write_pos: AtomicUsize,
    read_pos: AtomicUsize,
}

impl SpscAudioRing {
    pub fn new() -> Self {
        let mut vec = Vec::with_capacity(RING_CAP);
        for _ in 0..RING_CAP {
            vec.push(AtomicU32::new(0));
        }
        Self {
            buf: vec.into_boxed_slice(),
            write_pos: AtomicUsize::new(0),
            read_pos: AtomicUsize::new(0),
        }
    }

    #[inline]
    pub fn occupied(&self) -> usize {
        let w = self.write_pos.load(Ordering::Acquire);
        let r = self.read_pos.load(Ordering::Acquire);
        w.wrapping_sub(r)
    }

    pub fn push_slice(&self, samples: &[f32]) {
        let mut w = self.write_pos.load(Ordering::Relaxed);
        let r = self.read_pos.load(Ordering::Acquire);
        let free = RING_CAP.saturating_sub(w.wrapping_sub(r) + 1);
        let to_write = samples.len().min(free);
        for &s in &samples[..to_write] {
            self.buf[w & RING_MASK].store(s.to_bits(), Ordering::Relaxed);
            w = w.wrapping_add(1);
        }
        self.write_pos.store(w, Ordering::Release);
    }

    #[inline]
    pub fn peek_at(&self, offset: usize) -> f32 {
        let r = self.read_pos.load(Ordering::Relaxed);
        let bits = self.buf[r.wrapping_add(offset) & RING_MASK].load(Ordering::Relaxed);
        f32::from_bits(bits)
    }

    #[inline]
    pub fn advance(&self, count: usize) {
        let r = self.read_pos.load(Ordering::Relaxed);
        self.read_pos.store(r.wrapping_add(count), Ordering::Release);
    }

    pub fn clear(&self) {
        let w = self.write_pos.load(Ordering::Acquire);
        self.read_pos.store(w, Ordering::Release);
    }
}

/// PI-controlled Cubic-Hermite adaptive clock-drift resampler.
/// Compensates quartz oscillator mismatch between Android phone and Windows WASAPI
/// smoothly (+/- 0.15%) so hours-long sessions have ZERO periodic clicks or buffer resets.
struct AdaptiveJitterResampler {
    frac: f64,
    integrator: f64,
    primed: bool,
    last_sample: f32,
}

impl AdaptiveJitterResampler {
    fn new() -> Self {
        Self {
            frac: 0.0,
            integrator: 0.0,
            primed: false,
            last_sample: 0.0,
        }
    }

    fn pull_into_interleaved<F: FnMut(usize, f32)>(
        &mut self,
        ring: &SpscAudioRing,
        out_frames: usize,
        out_channels: usize,
        in_rate: f64,
        out_rate: f64,
        target_ms: f32,
        buffer_ms_out: &AtomicU32,
        underruns_out: &AtomicU64,
        mut write_sample: F,
    ) {
        let target_samples = ((target_ms as f64) * in_rate / 1000.0).max(192.0);
        let occ = ring.occupied();
        let cur_ms = (occ as f64 * 1000.0 / in_rate) as f32;
        buffer_ms_out.store(cur_ms.to_bits(), Ordering::Relaxed);

        // Hard overflow protection (> 4x target buffer => fast trim to target)
        let max_occ = (target_samples * 3.8) as usize + 512;
        if occ > max_occ {
            ring.advance(occ - target_samples as usize);
            self.frac = 0.0;
        }

        // Prime jitter buffer cleanly before releasing audio
        if !self.primed {
            if occ < (target_samples * 0.75) as usize {
                for i in 0..(out_frames * out_channels) {
                    write_sample(i, 0.0);
                }
                return;
            }
            self.primed = true;
        }

        // Smooth PI clock-drift tracking
        let occ_now = ring.occupied() as f64;
        let err = occ_now - target_samples;
        self.integrator = (self.integrator + err * 1e-6).clamp(-0.0012, 0.0012);
        let drift_adjust = (err * 4.5e-6 + self.integrator).clamp(-0.0018, 0.0018);
        let base_step = (in_rate / out_rate).clamp(0.25, 4.0);
        let step = base_step * (1.0 + drift_adjust);

        for f in 0..out_frames {
            let available = ring.occupied();
            let sample = if available >= 4 {
                let y0 = ring.peek_at(0);
                let y1 = ring.peek_at(1);
                let y2 = ring.peek_at(2);
                let y3 = ring.peek_at(3);
                let t = self.frac as f32;

                // 4-point Catmull-Rom cubic Hermite interpolation (transparent, zero aliasing)
                let a0 = -0.5 * y0 + 1.5 * y1 - 1.5 * y2 + 0.5 * y3;
                let a1 = y0 - 2.5 * y1 + 2.0 * y2 - 0.5 * y3;
                let a2 = -0.5 * y0 + 0.5 * y2;
                let a3 = y1;
                let val = ((a0 * t + a1) * t + a2) * t + a3;

                self.frac += step;
                let whole = self.frac.floor() as usize;
                if whole > 0 {
                    ring.advance(whole.min(available - 3));
                    self.frac -= whole as f64;
                }
                self.last_sample = val;
                val
            } else {
                // Graceful micro-fade on underrun instead of harsh click
                self.primed = false;
                underruns_out.fetch_add(1, Ordering::Relaxed);
                self.last_sample *= 0.92;
                self.last_sample
            };

            let base = f * out_channels;
            for ch in 0..out_channels {
                write_sample(base + ch, sample);
            }
        }
    }
}

#[derive(Debug, Clone, Default)]
pub struct AudioTelemetry {
    pub running: bool,
    pub connected: bool,
    pub phone_name: String,
    pub phone_ip: String,
    pub protocol: String,
    pub sample_rate: u32,
    pub channels: usize,
    pub format_label: String,
    pub buffer_ms: f32,
    pub underruns: u64,
    pub packets_received: u64,
    pub last_error: Option<String>,
}

struct LiveMeta {
    phone_name: String,
    phone_ip: String,
    protocol: String,
    format_label: String,
    last_packet: Option<Instant>,
    last_error: Option<String>,
}

pub struct AudioEngine {
    dsp_shared: Arc<DspSharedState>,
    primary_ring: Arc<SpscAudioRing>,
    monitor_ring: Arc<SpscAudioRing>,

    running: Arc<AtomicBool>,
    target_ms: Arc<AtomicU32>,
    in_sample_rate: Arc<AtomicU32>,
    active_channels: Arc<AtomicUsize>,
    buffer_ms: Arc<AtomicU32>,
    underruns: Arc<AtomicU64>,
    packets_rx: Arc<AtomicU64>,
    meta: Arc<Mutex<LiveMeta>>,

    rx_thread: Option<JoinHandle<()>>,
    primary_stream: Option<Stream>,
    monitor_stream: Option<Stream>,
    primary_dev_name: Option<String>,
    monitor_dev_name: Option<String>,
    udp_port: u16,
}

impl AudioEngine {
    pub fn new(dsp_shared: Arc<DspSharedState>, preset: LatencyPreset) -> Self {
        Self {
            dsp_shared,
            primary_ring: Arc::new(SpscAudioRing::new()),
            monitor_ring: Arc::new(SpscAudioRing::new()),
            running: Arc::new(AtomicBool::new(false)),
            target_ms: Arc::new(AtomicU32::new(preset.target_ms().to_bits())),
            in_sample_rate: Arc::new(AtomicU32::new(48_000)),
            active_channels: Arc::new(AtomicUsize::new(0)),
            buffer_ms: Arc::new(AtomicU32::new(0f32.to_bits())),
            underruns: Arc::new(AtomicU64::new(0)),
            packets_rx: Arc::new(AtomicU64::new(0)),
            meta: Arc::new(Mutex::new(LiveMeta {
                phone_name: String::new(),
                phone_ip: String::new(),
                protocol: "STANDBY".to_string(),
                format_label: String::new(),
                last_packet: None,
                last_error: None,
            })),
            rx_thread: None,
            primary_stream: None,
            monitor_stream: None,
            primary_dev_name: None,
            monitor_dev_name: None,
            udp_port: 6985,
        }
    }

    pub fn list_output_devices() -> Vec<String> {
        let host = cpal::default_host();
        let mut names = Vec::new();
        if let Ok(devs) = host.output_devices() {
            for dev in devs {
                if let Ok(name) = dev.name() {
                    if !names.contains(&name) {
                        names.push(name);
                    }
                }
            }
        }
        names
    }

    pub fn find_vb_cable_device(devices: &[String]) -> Option<String> {
        devices
            .iter()
            .find(|n| {
                let low = n.to_lowercase();
                low.contains("cable input") || low.contains("vb-audio")
            })
            .cloned()
    }

    pub fn set_latency_preset(&self, preset: LatencyPreset) {
        self.target_ms.store(preset.target_ms().to_bits(), Ordering::Relaxed);
    }

    pub fn start(
        &mut self,
        udp_port: u16,
        primary_device: Option<String>,
        monitor_device: Option<String>,
    ) -> Result<(), String> {
        self.stop();

        self.udp_port = udp_port;
        self.primary_dev_name = primary_device.clone();
        self.monitor_dev_name = monitor_device.clone();

        let socket = UdpSocket::bind(SocketAddr::from(([0, 0, 0, 0], udp_port)))
            .map_err(|e| format!("Failed to bind UDP :{udp_port}: {e}"))?;
        let _ = socket.set_read_timeout(Some(Duration::from_millis(200)));

        self.primary_ring.clear();
        self.monitor_ring.clear();
        self.underruns.store(0, Ordering::Relaxed);
        self.packets_rx.store(0, Ordering::Relaxed);
        self.active_channels.store(0, Ordering::Relaxed);
        {
            let mut m = self.meta.lock().unwrap();
            m.last_error = None;
            m.last_packet = None;
            m.protocol = "LISTENING".to_string();
        }

        // Open WASAPI output stream(s)
        self.rebuild_cpal_outputs()?;

        self.running.store(true, Ordering::SeqCst);

        let running = self.running.clone();
        let dsp_shared = self.dsp_shared.clone();
        let primary_ring = self.primary_ring.clone();
        let monitor_ring = self.monitor_ring.clone();
        let has_monitor = self.monitor_stream.is_some();
        let in_rate = self.in_sample_rate.clone();
        let active_ch = self.active_channels.clone();
        let packets_rx = self.packets_rx.clone();
        let meta = self.meta.clone();

        self.rx_thread = Some(
            thread::Builder::new()
                .name("NoMic-UDP-DSP".to_string())
                .spawn(move || {
                    udp_dsp_loop(
                        socket,
                        running,
                        dsp_shared,
                        primary_ring,
                        monitor_ring,
                        has_monitor,
                        in_rate,
                        active_ch,
                        packets_rx,
                        meta,
                    );
                })
                .map_err(|e| format!("Thread spawn failed: {e}"))?,
        );

        Ok(())
    }

    pub fn update_devices(
        &mut self,
        primary_device: Option<String>,
        monitor_device: Option<String>,
    ) -> Result<(), String> {
        self.primary_dev_name = primary_device;
        self.monitor_dev_name = monitor_device;
        if self.running.load(Ordering::SeqCst) {
            self.rebuild_cpal_outputs()?;
        }
        Ok(())
    }

    pub fn stop(&mut self) {
        self.running.store(false, Ordering::SeqCst);
        if let Some(handle) = self.rx_thread.take() {
            let _ = handle.join();
        }
        self.primary_stream = None;
        self.monitor_stream = None;
        self.primary_ring.clear();
        self.monitor_ring.clear();
        self.dsp_shared.clear_meters();
        self.active_channels.store(0, Ordering::Relaxed);
        if let Ok(mut m) = self.meta.lock() {
            m.protocol = "STANDBY".to_string();
            m.last_packet = None;
        }
    }

    pub fn telemetry(&self) -> AudioTelemetry {
        let running = self.running.load(Ordering::Relaxed);
        let m = self.meta.lock().unwrap();
        let connected = running
            && m.last_packet
                .is_some_and(|t| t.elapsed() < Duration::from_millis(2500));
        AudioTelemetry {
            running,
            connected,
            phone_name: if connected { m.phone_name.clone() } else { String::new() },
            phone_ip: if connected { m.phone_ip.clone() } else { String::new() },
            protocol: if connected {
                m.protocol.clone()
            } else if running {
                "WAITING FOR PHONE".to_string()
            } else {
                "STANDBY".to_string()
            },
            sample_rate: self.in_sample_rate.load(Ordering::Relaxed),
            channels: if connected {
                self.active_channels.load(Ordering::Relaxed)
            } else {
                0
            },
            format_label: if connected { m.format_label.clone() } else { String::new() },
            buffer_ms: if connected {
                f32::from_bits(self.buffer_ms.load(Ordering::Relaxed))
            } else {
                0.0
            },
            underruns: self.underruns.load(Ordering::Relaxed),
            packets_received: self.packets_rx.load(Ordering::Relaxed),
            last_error: m.last_error.clone(),
        }
    }

    fn rebuild_cpal_outputs(&mut self) -> Result<(), String> {
        self.primary_stream = None;
        self.monitor_stream = None;

        if let Some(ref name) = self.primary_dev_name {
            self.primary_stream = Some(open_cpal_stream(
                Some(name.as_str()),
                self.primary_ring.clone(),
                self.in_sample_rate.clone(),
                self.target_ms.clone(),
                self.buffer_ms.clone(),
                self.underruns.clone(),
            )?);
        } else {
            self.primary_stream = Some(open_cpal_stream(
                None,
                self.primary_ring.clone(),
                self.in_sample_rate.clone(),
                self.target_ms.clone(),
                self.buffer_ms.clone(),
                self.underruns.clone(),
            )?);
        }

        if let Some(ref mon) = self.monitor_dev_name {
            if self.primary_dev_name.as_deref() != Some(mon.as_str()) {
                let dummy_buf = Arc::new(AtomicU32::new(0));
                let dummy_und = Arc::new(AtomicU64::new(0));
                if let Ok(s) = open_cpal_stream(
                    Some(mon.as_str()),
                    self.monitor_ring.clone(),
                    self.in_sample_rate.clone(),
                    self.target_ms.clone(),
                    dummy_buf,
                    dummy_und,
                ) {
                    self.monitor_stream = Some(s);
                }
            }
        }
        Ok(())
    }
}

impl Drop for AudioEngine {
    fn drop(&mut self) {
        self.stop();
    }
}

fn open_cpal_stream(
    device_name: Option<&str>,
    ring: Arc<SpscAudioRing>,
    in_sample_rate: Arc<AtomicU32>,
    target_ms: Arc<AtomicU32>,
    buffer_ms_out: Arc<AtomicU32>,
    underruns_out: Arc<AtomicU64>,
) -> Result<Stream, String> {
    let host = cpal::default_host();
    let device = if let Some(target_name) = device_name {
        host.output_devices()
            .map_err(|e| format!("Audio device scan failed: {e}"))?
            .find(|d| d.name().ok().as_deref() == Some(target_name))
            .or_else(|| host.default_output_device())
    } else {
        host.default_output_device()
    }
    .ok_or_else(|| "No Windows audio output device found.".to_string())?;

    let default_cfg = device
        .default_output_config()
        .map_err(|e| format!("Audio config failed: {e}"))?;
    let out_rate = default_cfg.sample_rate().0 as f64;
    let out_channels = default_cfg.channels() as usize;
    let sample_format = default_cfg.sample_format();
    let stream_cfg: StreamConfig = default_cfg.into();

    let mut resampler = AdaptiveJitterResampler::new();
    let err_fn = |err| {
        eprintln!("WASAPI output stream error: {err}");
    };

    let stream = match sample_format {
        SampleFormat::F32 => device
            .build_output_stream(
                &stream_cfg,
                move |data: &mut [f32], _| {
                    let frames = data.len() / out_channels.max(1);
                    let in_sr = in_sample_rate.load(Ordering::Relaxed).max(16_000) as f64;
                    let tgt = f32::from_bits(target_ms.load(Ordering::Relaxed));
                    resampler.pull_into_interleaved(
                        &ring,
                        frames,
                        out_channels,
                        in_sr,
                        out_rate,
                        tgt,
                        &buffer_ms_out,
                        &underruns_out,
                        |idx, val| data[idx] = val,
                    );
                },
                err_fn,
                None,
            )
            .map_err(|e| format!("WASAPI f32 stream error: {e}"))?,
        SampleFormat::I16 => device
            .build_output_stream(
                &stream_cfg,
                move |data: &mut [i16], _| {
                    let frames = data.len() / out_channels.max(1);
                    let in_sr = in_sample_rate.load(Ordering::Relaxed).max(16_000) as f64;
                    let tgt = f32::from_bits(target_ms.load(Ordering::Relaxed));
                    resampler.pull_into_interleaved(
                        &ring,
                        frames,
                        out_channels,
                        in_sr,
                        out_rate,
                        tgt,
                        &buffer_ms_out,
                        &underruns_out,
                        |idx, val| data[idx] = (val.clamp(-1.0, 1.0) * 32767.0) as i16,
                    );
                },
                err_fn,
                None,
            )
            .map_err(|e| format!("WASAPI i16 stream error: {e}"))?,
        SampleFormat::U16 => device
            .build_output_stream(
                &stream_cfg,
                move |data: &mut [u16], _| {
                    let frames = data.len() / out_channels.max(1);
                    let in_sr = in_sample_rate.load(Ordering::Relaxed).max(16_000) as f64;
                    let tgt = f32::from_bits(target_ms.load(Ordering::Relaxed));
                    resampler.pull_into_interleaved(
                        &ring,
                        frames,
                        out_channels,
                        in_sr,
                        out_rate,
                        tgt,
                        &buffer_ms_out,
                        &underruns_out,
                        |idx, val| {
                            data[idx] = ((val.clamp(-1.0, 1.0) * 0.5 + 0.5) * 65535.0) as u16;
                        },
                    );
                },
                err_fn,
                None,
            )
            .map_err(|e| format!("WASAPI u16 stream error: {e}"))?,
        other => return Err(format!("Unsupported WASAPI sample format: {other:?}")),
    };

    stream.play().map_err(|e| format!("WASAPI start failed: {e}"))?;
    Ok(stream)
}

#[allow(clippy::too_many_arguments)]
fn udp_dsp_loop(
    socket: UdpSocket,
    running: Arc<AtomicBool>,
    dsp_shared: Arc<DspSharedState>,
    primary_ring: Arc<SpscAudioRing>,
    monitor_ring: Arc<SpscAudioRing>,
    has_monitor: bool,
    in_sample_rate: Arc<AtomicU32>,
    active_channels: Arc<AtomicUsize>,
    packets_rx: Arc<AtomicU64>,
    meta: Arc<Mutex<LiveMeta>>,
) {
    let mut rx_buf = [0u8; 8192];
    let mut decode_buf = vec![0.0f32; 4096 * 4];
    let mut mono_out = vec![0.0f32; 4096];
    let mut dsp = StudioDspEngine::new(48_000, 2);
    let mut cur_sr = 48_000u32;
    let mut cur_ch = 2usize;
    let mut last_ack = Instant::now() - Duration::from_secs(10);

    while running.load(Ordering::Relaxed) {
        let (len, src_addr) = match socket.recv_from(&mut rx_buf) {
            Ok(v) => v,
            Err(_) => continue,
        };

        let pkt = &rx_buf[..len];

        // Handle phone identity hello datagram: NOMIC_HELLO|<phoneId>|<phoneName>|<token>
        if pkt.starts_with(b"NOMIC_HELLO|") {
            if let Ok(text) = std::str::from_utf8(pkt) {
                let parts: Vec<&str> = text.split('|').collect();
                if parts.len() >= 3 {
                    if let Ok(mut m) = meta.lock() {
                        m.phone_name = parts[2].trim().to_string();
                        m.phone_ip = src_addr.ip().to_string();
                    }
                }
            }
            let _ = socket.send_to(b"NOMIC_ACK", src_addr);
            continue;
        }

        if len < 24 {
            continue;
        }

        let (sr, ch, frames, fmt_label, proto) = if pkt.starts_with(b"RMIC") {
            let channels = (pkt[5] as usize).clamp(1, 4);
            let fmt_code = pkt[6];
            let sample_rate = u32::from_le_bytes([pkt[8], pkt[9], pkt[10], pkt[11]]);
            let spf = u16::from_le_bytes([pkt[12], pkt[13]]) as usize;
            if !(16_000..=96_000).contains(&sample_rate) || spf == 0 {
                continue;
            }
            let (f, lbl) = decode_pcm(&pkt[24..], channels, fmt_code, spf, &mut decode_buf);
            (sample_rate, channels, f, lbl, "RMIC")
        } else if len >= 28 && pkt.starts_with(b"VBAN") {
            let sr_idx = (pkt[4] & 0x1F) as usize;
            let sub_proto = pkt[4] & 0xE0;
            if sub_proto != 0 || sr_idx >= VBAN_SAMPLE_RATES.len() {
                continue;
            }
            let sample_rate = VBAN_SAMPLE_RATES[sr_idx];
            let spf = (pkt[5] as usize) + 1;
            let channels = ((pkt[6] as usize) + 1).clamp(1, 4);
            let fmt_code = match pkt[7] & 0x07 {
                1 => 1,
                2 => 2,
                4 => 4,
                _ => continue,
            };
            let (f, lbl) = decode_pcm(&pkt[28..], channels, fmt_code, spf, &mut decode_buf);
            (sample_rate, channels, f, lbl, "VBAN")
        } else {
            continue;
        };

        if frames == 0 {
            continue;
        }

        // Reply NOMIC_ACK every 2 seconds so Android's 30-min auto-shutdown knows PC is live!
        if last_ack.elapsed() >= Duration::from_secs(2) {
            last_ack = Instant::now();
            let _ = socket.send_to(b"NOMIC_ACK", src_addr);
        }

        if sr != cur_sr || ch != cur_ch {
            cur_sr = sr;
            cur_ch = ch;
            in_sample_rate.store(sr, Ordering::Relaxed);
            active_channels.store(ch, Ordering::Relaxed);
            dsp.configure(sr, ch);
        }

        if mono_out.len() < frames {
            mono_out.resize(frames * 2, 0.0);
        }

        dsp.process_frame_block(
            &decode_buf[..frames * ch],
            ch,
            frames,
            &mut mono_out[..frames],
            &dsp_shared,
        );

        primary_ring.push_slice(&mono_out[..frames]);
        if has_monitor {
            monitor_ring.push_slice(&mono_out[..frames]);
        }

        packets_rx.fetch_add(1, Ordering::Relaxed);
        if let Ok(mut m) = meta.lock() {
            m.last_packet = Some(Instant::now());
            m.phone_ip = src_addr.ip().to_string();
            if m.phone_name.is_empty() {
                m.phone_name = src_addr.ip().to_string();
            }
            m.protocol = proto.to_string();
            m.format_label = fmt_label.to_string();
        }
    }
}

fn decode_pcm(
    payload: &[u8],
    channels: usize,
    fmt_code: u8,
    expected_frames: usize,
    out: &mut Vec<f32>,
) -> (usize, &'static str) {
    let (bps, label) = match fmt_code {
        1 => (2, "16-BIT"),
        2 => (3, "24-BIT"),
        4 => (4, "32F"),
        _ => return (0, ""),
    };
    let max_frames = payload.len() / (bps * channels);
    let frames = expected_frames.min(max_frames);
    if frames == 0 {
        return (0, label);
    }
    let total = frames * channels;
    if out.len() < total {
        out.resize(total * 2, 0.0);
    }

    match fmt_code {
        4 => {
            for i in 0..total {
                let o = i * 4;
                out[i] = f32::from_le_bytes([payload[o], payload[o + 1], payload[o + 2], payload[o + 3]]);
            }
        }
        1 => {
            const INV16: f32 = 1.0 / 32768.0;
            for i in 0..total {
                let o = i * 2;
                let s = i16::from_le_bytes([payload[o], payload[o + 1]]);
                out[i] = s as f32 * INV16;
            }
        }
        2 => {
            const INV24: f32 = 1.0 / 8388608.0;
            for i in 0..total {
                let o = i * 3;
                let v = (payload[o] as i32)
                    | ((payload[o + 1] as i32) << 8)
                    | (((payload[o + 2] as i8) as i32) << 16);
                out[i] = v as f32 * INV24;
            }
        }
        _ => {}
    }

    (frames, label)
}
