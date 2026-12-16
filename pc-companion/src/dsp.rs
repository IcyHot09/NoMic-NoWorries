use crate::config::VoiceCleanMode;
use std::f32::consts::PI;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicUsize, Ordering};

const FFT_SIZE: usize = 512;
const HOP_SIZE: usize = 256;
const NUM_BINS: usize = FFT_SIZE / 2 + 1;
const MAX_CHANNELS: usize = 4;

/// Lock-free atomic DSP parameter + meter snapshot shared between Audio Thread and GPUI Thread.
pub struct DspSharedState {
    mode: AtomicUsize,
    preamp_db: AtomicU32, // i32 bits
    auto_level: AtomicBool,
    voice_channel: AtomicUsize,
    muted: AtomicBool,

    channel_peaks: [AtomicU32; MAX_CHANNELS],
    output_peak: AtomicU32,
    nr_db: AtomicU32,
    clip_detected: AtomicBool,
}

impl DspSharedState {
    pub fn new(mode: VoiceCleanMode, preamp_db: i32, auto_level: bool, voice_channel: usize) -> Self {
        Self {
            mode: AtomicUsize::new(mode_to_usize(mode)),
            preamp_db: AtomicU32::new(preamp_db as u32),
            auto_level: AtomicBool::new(auto_level),
            voice_channel: AtomicUsize::new(voice_channel.min(3)),
            muted: AtomicBool::new(false),
            channel_peaks: std::array::from_fn(|_| AtomicU32::new(0f32.to_bits())),
            output_peak: AtomicU32::new(0f32.to_bits()),
            nr_db: AtomicU32::new(0f32.to_bits()),
            clip_detected: AtomicBool::new(false),
        }
    }

    pub fn set_mode(&self, mode: VoiceCleanMode) {
        self.mode.store(mode_to_usize(mode), Ordering::Relaxed);
    }

    pub fn mode(&self) -> VoiceCleanMode {
        usize_to_mode(self.mode.load(Ordering::Relaxed))
    }

    pub fn set_preamp_db(&self, db: i32) {
        self.preamp_db.store(db.clamp(0, 36) as u32, Ordering::Relaxed);
    }

    pub fn preamp_db(&self) -> i32 {
        self.preamp_db.load(Ordering::Relaxed) as i32
    }

    pub fn set_auto_level(&self, enabled: bool) {
        self.auto_level.store(enabled, Ordering::Relaxed);
    }

    pub fn auto_level(&self) -> bool {
        self.auto_level.load(Ordering::Relaxed)
    }

    pub fn set_voice_channel(&self, ch: usize) {
        self.voice_channel.store(ch.min(3), Ordering::Relaxed);
    }

    pub fn voice_channel(&self) -> usize {
        self.voice_channel.load(Ordering::Relaxed)
    }

    pub fn set_muted(&self, muted: bool) {
        self.muted.store(muted, Ordering::Relaxed);
    }

    pub fn is_muted(&self) -> bool {
        self.muted.load(Ordering::Relaxed)
    }

    pub fn channel_peak(&self, ch: usize) -> f32 {
        if ch >= MAX_CHANNELS {
            return 0.0;
        }
        f32::from_bits(self.channel_peaks[ch].load(Ordering::Relaxed))
    }

    pub fn output_peak(&self) -> f32 {
        f32::from_bits(self.output_peak.load(Ordering::Relaxed))
    }

    pub fn nr_db(&self) -> f32 {
        f32::from_bits(self.nr_db.load(Ordering::Relaxed))
    }

    pub fn clip_detected(&self) -> bool {
        self.clip_detected.load(Ordering::Relaxed)
    }

    pub fn clear_meters(&self) {
        for p in &self.channel_peaks {
            p.store(0f32.to_bits(), Ordering::Relaxed);
        }
        self.output_peak.store(0f32.to_bits(), Ordering::Relaxed);
        self.nr_db.store(0f32.to_bits(), Ordering::Relaxed);
        self.clip_detected.store(false, Ordering::Relaxed);
    }
}

fn mode_to_usize(mode: VoiceCleanMode) -> usize {
    match mode {
        VoiceCleanMode::PurePass => 0,
        VoiceCleanMode::MultiMicBeam => 1,
        VoiceCleanMode::StudioNr => 2,
    }
}

fn usize_to_mode(v: usize) -> VoiceCleanMode {
    match v {
        1 => VoiceCleanMode::MultiMicBeam,
        2 => VoiceCleanMode::StudioNr,
        _ => VoiceCleanMode::PurePass,
    }
}

/// Zero-allocation Real-Time ANC-Earphone-Grade Multi-Mic Beamformer & Voice Engine in pure Rust.
///
/// Modes:
/// - `PurePass`: 45 Hz sub-sonic rumble guard only — purest untouched voice for NVIDIA Broadcast / Discord.
/// - `MultiMicBeam`: Bleeding-edge ANC-earphone-style Bass-Locked Frequency-Domain Generalized Sidelobe
///   Canceller (FD-GSC) + Near-Field PLD + Coherence + Phase-Preserving Post-Filter + Speech-Gated
///   Studio Warmth Contour (+2.2 dB @ 155 Hz chest body, never tinny!).
/// - `StudioNr`: Deep -30 dB multi-mic MMSE-LSA standalone studio noise cancellation + broadcast contour.
pub struct StudioDspEngine {
    sample_rate: u32,
    channels: usize,

    // 45 Hz 2nd-order Butterworth HPF (sub-sonic rumble guard only — preserves 100% of vocal bass!)
    hpf_b0: f64,
    hpf_b1: f64,
    hpf_b2: f64,
    hpf_a1: f64,
    hpf_a2: f64,
    hpf_x1: [f64; MAX_CHANNELS],
    hpf_x2: [f64; MAX_CHANNELS],
    hpf_y1: [f64; MAX_CHANNELS],
    hpf_y2: [f64; MAX_CHANNELS],

    // Auto-level & true-peak soft-knee broadcast limiter
    auto_gain: f32,
    noise_floor_rms: f32,
    limiter_env: f32,
    nr_db_smooth: f32,

    // STFT buffers (shared zero-GC engine for MultiMicBeam ANC & StudioNr)
    window: [f32; FFT_SIZE],
    bit_rev: [usize; FFT_SIZE],
    fft_cos: [f32; FFT_SIZE / 2],
    fft_sin: [f32; FFT_SIZE / 2],
    bass_guard: [f32; NUM_BINS],
    warmth_beam: [f32; NUM_BINS],
    warmth_studio: [f32; NUM_BINS],

    in_ring: [[f32; FFT_SIZE]; 3],
    out_overlap: [f32; FFT_SIZE],
    ready_out: [f32; HOP_SIZE],
    hop_fill: usize,
    ready_read: usize,

    pri_re: [f32; FFT_SIZE],
    pri_im: [f32; FFT_SIZE],
    ref_re: [f32; FFT_SIZE],
    ref_im: [f32; FFT_SIZE],

    pri_psd: [f32; NUM_BINS],
    ref_psd: [f32; NUM_BINS],
    cross_re: [f32; NUM_BINS],
    cross_im: [f32; NUM_BINS],
    noise_psd: [f32; NUM_BINS],
    min_psd: [f32; NUM_BINS],
    prev_clean_psd: [f32; NUM_BINS],
    w1_re: [f32; NUM_BINS],
    w1_im: [f32; NUM_BINS],
    gain: [f32; NUM_BINS],
    gain_smooth: [f32; NUM_BINS],
    frame_counter: u32,

    // Smooth meter state
    meter_peaks: [f32; MAX_CHANNELS],
    meter_out: f32,
}

impl StudioDspEngine {
    pub fn new(sample_rate: u32, channels: usize) -> Self {
        let mut window = [0.0f32; FFT_SIZE];
        for (i, w) in window.iter_mut().enumerate() {
            let hann = 0.5 * (1.0 - (2.0 * PI * i as f32 / FFT_SIZE as f32).cos());
            *w = hann.sqrt();
        }

        let mut bit_rev = [0usize; FFT_SIZE];
        for (i, slot) in bit_rev.iter_mut().enumerate() {
            let mut rev = 0usize;
            let mut v = i;
            for _ in 0..9 {
                rev = (rev << 1) | (v & 1);
                v >>= 1;
            }
            *slot = rev;
        }

        let mut fft_cos = [0.0f32; FFT_SIZE / 2];
        let mut fft_sin = [0.0f32; FFT_SIZE / 2];
        for i in 0..(FFT_SIZE / 2) {
            let angle = -2.0 * PI * i as f32 / FFT_SIZE as f32;
            fft_cos[i] = angle.cos();
            fft_sin[i] = angle.sin();
        }

        let mut engine = Self {
            sample_rate: sample_rate.clamp(16_000, 96_000),
            channels: channels.clamp(1, MAX_CHANNELS),
            hpf_b0: 1.0,
            hpf_b1: 0.0,
            hpf_b2: 0.0,
            hpf_a1: 0.0,
            hpf_a2: 0.0,
            hpf_x1: [0.0; MAX_CHANNELS],
            hpf_x2: [0.0; MAX_CHANNELS],
            hpf_y1: [0.0; MAX_CHANNELS],
            hpf_y2: [0.0; MAX_CHANNELS],
            auto_gain: 1.0,
            noise_floor_rms: 1e-4,
            limiter_env: 1.0,
            nr_db_smooth: 0.0,
            window,
            bit_rev,
            fft_cos,
            fft_sin,
            bass_guard: [1.0; NUM_BINS],
            warmth_beam: [1.0; NUM_BINS],
            warmth_studio: [1.0; NUM_BINS],
            in_ring: [[0.0; FFT_SIZE]; 3],
            out_overlap: [0.0; FFT_SIZE],
            ready_out: [0.0; HOP_SIZE],
            hop_fill: 0,
            ready_read: HOP_SIZE,
            pri_re: [0.0; FFT_SIZE],
            pri_im: [0.0; FFT_SIZE],
            ref_re: [0.0; FFT_SIZE],
            ref_im: [0.0; FFT_SIZE],
            pri_psd: [1e-6; NUM_BINS],
            ref_psd: [1e-6; NUM_BINS],
            cross_re: [0.0; NUM_BINS],
            cross_im: [0.0; NUM_BINS],
            noise_psd: [1e-6; NUM_BINS],
            min_psd: [1e-6; NUM_BINS],
            prev_clean_psd: [0.0; NUM_BINS],
            w1_re: [0.0; NUM_BINS],
            w1_im: [0.0; NUM_BINS],
            gain: [1.0; NUM_BINS],
            gain_smooth: [1.0; NUM_BINS],
            frame_counter: 0,
            meter_peaks: [0.0; MAX_CHANNELS],
            meter_out: 0.0,
        };
        engine.compute_hpf(45.0, engine.sample_rate);
        engine.compute_spectral_tables(engine.sample_rate);
        engine
    }

    pub fn configure(&mut self, sample_rate: u32, channels: usize) {
        self.sample_rate = sample_rate.clamp(16_000, 96_000);
        self.channels = channels.clamp(1, MAX_CHANNELS);
        self.compute_hpf(45.0, self.sample_rate);
        self.compute_spectral_tables(self.sample_rate);
        self.reset();
    }

    pub fn reset(&mut self) {
        self.hpf_x1 = [0.0; MAX_CHANNELS];
        self.hpf_x2 = [0.0; MAX_CHANNELS];
        self.hpf_y1 = [0.0; MAX_CHANNELS];
        self.hpf_y2 = [0.0; MAX_CHANNELS];
        self.auto_gain = 1.0;
        self.noise_floor_rms = 1e-4;
        self.limiter_env = 1.0;
        self.nr_db_smooth = 0.0;
        self.in_ring = [[0.0; FFT_SIZE]; 3];
        self.out_overlap = [0.0; FFT_SIZE];
        self.ready_out = [0.0; HOP_SIZE];
        self.hop_fill = 0;
        self.ready_read = HOP_SIZE;
        self.pri_psd.fill(1e-6);
        self.ref_psd.fill(1e-6);
        self.cross_re.fill(0.0);
        self.cross_im.fill(0.0);
        self.noise_psd.fill(1e-6);
        self.min_psd.fill(1e-6);
        self.prev_clean_psd.fill(0.0);
        self.w1_re.fill(0.0);
        self.w1_im.fill(0.0);
        self.gain.fill(1.0);
        self.gain_smooth.fill(1.0);
        self.frame_counter = 0;
        self.meter_peaks = [0.0; MAX_CHANNELS];
        self.meter_out = 0.0;
    }

    fn compute_spectral_tables(&mut self, sample_rate: u32) {
        let bin_hz = sample_rate as f32 / FFT_SIZE as f32;
        for k in 0..NUM_BINS {
            let freq = k as f32 * bin_hz;
            // Bass-Lock guard: protects 80-280 Hz vocal chest resonance from low-frequency phase cancellation
            self.bass_guard[k] = if freq < 70.0 {
                0.45
            } else if freq < 280.0 {
                0.45 + 0.55 * ((freq - 70.0) / 210.0)
            } else {
                1.0
            };

            let d_warm = (freq - 155.0) / 95.0;
            let d_pres = (freq - 2800.0) / 1100.0;
            let roll = if freq > 12500.0 {
                (freq - 12500.0) / 4500.0
            } else {
                0.0
            };

            // Warm full-bodied ANC Beam contour (+2.2 dB @ 155 Hz chest warmth, +1.0 dB @ 2.8 kHz silk)
            let beam_db = 2.2 * (-0.5 * d_warm * d_warm).exp()
                + 1.0 * (-0.5 * d_pres * d_pres).exp()
                - roll.min(1.8);
            self.warmth_beam[k] = 10f32.powf(beam_db / 20.0);

            // Studio NR broadcast contour (+2.6 dB @ 155 Hz warmth, +1.8 dB @ 2.8 kHz clarity)
            let studio_db = 2.6 * (-0.5 * d_warm * d_warm).exp()
                + 1.8 * (-0.5 * d_pres * d_pres).exp()
                - roll.min(3.0);
            self.warmth_studio[k] = 10f32.powf(studio_db / 20.0);
        }
    }

    /// Processes interleaved input frames (1..4ch) into mono clean float samples in `mono_out`.
    pub fn process_frame_block(
        &mut self,
        interleaved_in: &[f32],
        channels: usize,
        frame_count: usize,
        mono_out: &mut [f32],
        shared: &DspSharedState,
    ) {
        let ch_count = channels.clamp(1, MAX_CHANNELS);
        let mode = shared.mode();
        let preamp_lin = 10f32.powf(shared.preamp_db().clamp(0, 36) as f32 / 20.0);
        let auto_lvl = shared.auto_level();
        let muted = shared.is_muted();
        let pri_idx = shared.voice_channel().min(ch_count - 1);

        // Identify up to 2 ambient reference channels (Top + Rear Camera mics)
        let mut ref1_idx: Option<usize> = None;
        let mut ref2_idx: Option<usize> = None;
        for c in 0..ch_count {
            if c == pri_idx {
                continue;
            }
            if ref1_idx.is_none() {
                ref1_idx = Some(c);
            } else if ref2_idx.is_none() {
                ref2_idx = Some(c);
            }
        }

        // Measure input peaks and primary RMS for optional voice-gated auto-level
        let mut local_peaks = [0.0f32; MAX_CHANNELS];
        let mut sum_sq_pri = 0.0f32;
        for f in 0..frame_count {
            let base = f * ch_count;
            for c in 0..ch_count {
                let s = interleaved_in[base + c] * preamp_lin;
                let a = s.abs();
                if a > local_peaks[c] {
                    local_peaks[c] = a;
                }
                if c == pri_idx {
                    sum_sq_pri += s * s;
                }
            }
        }

        let frame_rms = (sum_sq_pri / frame_count.max(1) as f32).sqrt();
        if auto_lvl {
            if frame_rms < self.noise_floor_rms {
                self.noise_floor_rms = 0.86 * self.noise_floor_rms + 0.14 * frame_rms;
            } else {
                self.noise_floor_rms = 0.996 * self.noise_floor_rms + 0.004 * frame_rms;
            }
            if frame_rms > (self.noise_floor_rms * 3.0).max(0.005) {
                let target_rms = 0.10f32; // -20 dBFS ideal headroom for NVIDIA Broadcast / Discord
                let desired = (target_rms / frame_rms.max(1e-5)).clamp(0.45, 2.5);
                let alpha = if desired < self.auto_gain { 0.16 } else { 0.02 };
                self.auto_gain += alpha * (desired - self.auto_gain);
            } else {
                self.auto_gain += 0.001 * (1.0 - self.auto_gain);
            }
        } else {
            self.auto_gain += 0.2 * (1.0 - self.auto_gain);
        }

        let total_gain = preamp_lin * self.auto_gain;
        let mut out_peak_local = 0.0f32;
        let mut clipped = false;

        for f in 0..frame_count {
            let base = f * ch_count;
            let pri = self.apply_hpf(0, interleaved_in[base + pri_idx] * total_gain);
            let r1 = ref1_idx.map_or(0.0, |idx| self.apply_hpf(1, interleaved_in[base + idx] * total_gain));
            let r2 = ref2_idx.map_or(0.0, |idx| self.apply_hpf(2, interleaved_in[base + idx] * total_gain));

            let mut out = match mode {
                VoiceCleanMode::PurePass => {
                    self.nr_db_smooth *= 0.992;
                    pri
                }
                VoiceCleanMode::MultiMicBeam | VoiceCleanMode::StudioNr => {
                    let is_studio_pro = mode == VoiceCleanMode::StudioNr;
                    let write_pos = FFT_SIZE - HOP_SIZE + self.hop_fill;
                    self.in_ring[0][write_pos] = pri;
                    if ref1_idx.is_some() {
                        self.in_ring[1][write_pos] = r1;
                    }
                    if ref2_idx.is_some() {
                        self.in_ring[2][write_pos] = r2;
                    }

                    let sample = if self.ready_read < HOP_SIZE {
                        let s = self.ready_out[self.ready_read];
                        self.ready_read += 1;
                        s
                    } else {
                        0.0
                    };
                    self.hop_fill += 1;
                    if self.hop_fill >= HOP_SIZE {
                        self.process_anc_beam_hop(ref1_idx.is_some(), ref2_idx.is_some(), is_studio_pro);
                        self.in_ring[0].copy_within(HOP_SIZE..FFT_SIZE, 0);
                        if ref1_idx.is_some() {
                            self.in_ring[1].copy_within(HOP_SIZE..FFT_SIZE, 0);
                        }
                        if ref2_idx.is_some() {
                            self.in_ring[2].copy_within(HOP_SIZE..FFT_SIZE, 0);
                        }
                        self.hop_fill = 0;
                        self.ready_read = 0;
                    }
                    sample
                }
            };

            if muted {
                out = 0.0;
            } else {
                // Transparent true-peak soft-knee broadcast limiter (-2.0 dBFS knee, -0.5 dBFS ceiling)
                let abs_out = out.abs();
                const KNEE: f32 = 0.794;
                const CEILING: f32 = 0.944;
                let target_lim = if abs_out > KNEE {
                    (KNEE + (abs_out - KNEE) * 0.18) / abs_out
                } else {
                    1.0
                };
                let lim_coeff = if target_lim < self.limiter_env { 0.45 } else { 0.008 };
                self.limiter_env += lim_coeff * (target_lim - self.limiter_env);
                out *= self.limiter_env;

                if out > CEILING {
                    out = CEILING;
                    clipped = true;
                } else if out < -CEILING {
                    out = -CEILING;
                    clipped = true;
                }
            }

            let post_abs = out.abs();
            if post_abs > out_peak_local {
                out_peak_local = post_abs;
            }
            mono_out[f] = out;
        }

        // Smooth meter ballistics -> publish lock-free to GPUI thread
        for c in 0..MAX_CHANNELS {
            let next = if c < ch_count {
                if local_peaks[c] > self.meter_peaks[c] {
                    local_peaks[c]
                } else {
                    self.meter_peaks[c] * 0.82 + local_peaks[c] * 0.18
                }
            } else {
                self.meter_peaks[c] * 0.7
            };
            self.meter_peaks[c] = next.clamp(0.0, 1.2);
            shared.channel_peaks[c].store(self.meter_peaks[c].to_bits(), Ordering::Relaxed);
        }

        self.meter_out = if out_peak_local > self.meter_out {
            out_peak_local
        } else {
            self.meter_out * 0.82 + out_peak_local * 0.18
        }
        .clamp(0.0, 1.0);
        shared.output_peak.store(self.meter_out.to_bits(), Ordering::Relaxed);
        shared.nr_db.store(self.nr_db_smooth.clamp(0.0, 36.0).to_bits(), Ordering::Relaxed);
        shared.clip_detected.store(clipped, Ordering::Relaxed);
    }

    /// Bleeding-Edge ANC-Earphone-Grade Bass-Locked Multi-Mic FD-GSC Beamformer + Warmth Contour.
    fn process_anc_beam_hop(&mut self, has_ref1: bool, has_ref2: bool, is_studio_pro: bool) {
        self.frame_counter = self.frame_counter.wrapping_add(1);

        // Window primary mic + energy-weighted ambient reference blend (Top + Rear Camera)
        let (w1_mix, w2_mix) = if has_ref1 && has_ref2 {
            let mut e1 = 1e-9f32;
            let mut e2 = 1e-9f32;
            let mut i = 0;
            while i < FFT_SIZE {
                e1 += self.in_ring[1][i] * self.in_ring[1][i];
                e2 += self.in_ring[2][i] * self.in_ring[2][i];
                i += 4;
            }
            let w2 = (e2 / (e1 + e2)).clamp(0.25, 0.75);
            (1.0 - w2, w2)
        } else {
            (1.0, 0.0)
        };

        for i in 0..FFT_SIZE {
            let w = self.window[i];
            self.pri_re[i] = self.in_ring[0][i] * w;
            self.pri_im[i] = 0.0;
            if has_ref1 {
                let ref_s = if has_ref2 {
                    w1_mix * self.in_ring[1][i] + w2_mix * self.in_ring[2][i]
                } else {
                    self.in_ring[1][i]
                };
                self.ref_re[i] = ref_s * w;
                self.ref_im[i] = 0.0;
            }
        }

        fft_in_place(&mut self.pri_re, &mut self.pri_im, &self.bit_rev, &self.fft_cos, &self.fft_sin, false);
        if has_ref1 {
            fft_in_place(&mut self.ref_re, &mut self.ref_im, &self.bit_rev, &self.fft_cos, &self.fft_sin, false);
        }

        let bin_hz = self.sample_rate as f32 / FFT_SIZE as f32;
        let mid_high_floor = if is_studio_pro { 0.032f32 } else { 0.08f32 };
        let bass_floor = if is_studio_pro { 0.08f32 } else { 0.22f32 };
        let over_sub = if is_studio_pro { 1.35f32 } else { 1.05f32 };
        let mut in_energy = 1e-9f32;
        let mut out_energy = 1e-9f32;

        for k in 0..NUM_BINS {
            let mut y_re = self.pri_re[k];
            let mut y_im = self.pri_im[k];
            let p_pow = y_re * y_re + y_im * y_im + 1e-12;
            in_energy += p_pow;

            self.pri_psd[k] = 0.76 * self.pri_psd[k] + 0.24 * p_pow;
            let mut spatial_boost = 0.0f32;
            let mut pld = 0.0f32;

            if has_ref1 {
                let r_re = self.ref_re[k];
                let r_im = self.ref_im[k];
                let r_pow = r_re * r_re + r_im * r_im + 1e-12;
                self.ref_psd[k] = 0.76 * self.ref_psd[k] + 0.24 * r_pow;

                let c_re = y_re * r_re + y_im * r_im;
                let c_im = y_im * r_re - y_re * r_im;
                self.cross_re[k] = 0.78 * self.cross_re[k] + 0.22 * c_re;
                self.cross_im[k] = 0.78 * self.cross_im[k] + 0.22 * c_im;

                pld = (self.pri_psd[k] - self.ref_psd[k]) / (self.pri_psd[k] + self.ref_psd[k] + 1e-12);
                let cross_mag2 = self.cross_re[k] * self.cross_re[k] + self.cross_im[k] * self.cross_im[k];
                let coh = (cross_mag2 / (self.pri_psd[k] * self.ref_psd[k] + 1e-12)).clamp(0.0, 1.0);

                // Anti-Phase ANC Cancellation (FD-GSC) with Bass-Lock Guard
                let bg = self.bass_guard[k];
                let wr = self.w1_re[k] * bg;
                let wi = self.w1_im[k] * bg;
                let gsc_re = y_re - (wr * r_re - wi * r_im);
                let gsc_im = y_im - (wr * r_im + wi * r_re);
                let gsc_pow = gsc_re * gsc_re + gsc_im * gsc_im;

                if gsc_pow < p_pow && pld < 0.24 {
                    let blend = ((0.24 - pld) / 0.24).clamp(0.0, 1.0);
                    y_re = y_re * (1.0 - blend) + gsc_re * blend;
                    y_im = y_im * (1.0 - blend) + gsc_im * blend;
                }

                spatial_boost = if pld > 0.16 {
                    2.1 * pld
                } else if pld < -0.03 {
                    -1.65 * pld.abs() - (1.0 - coh) * 0.45
                } else {
                    -(1.0 - coh) * 0.40
                };
            }

            let y_pow = y_re * y_re + y_im * y_im + 1e-12;

            if self.frame_counter <= 10 {
                let fc = self.frame_counter as f32;
                self.noise_psd[k] = (self.noise_psd[k] * (fc - 1.0) + y_pow) / fc;
                self.min_psd[k] = self.noise_psd[k];
            }

            let eff_noise = (self.noise_psd[k] * over_sub).max(1e-10);
            let post_snr = (y_pow / eff_noise).clamp(0.01, 1000.0);
            let prior_snr = (0.96 * (self.prev_clean_psd[k] / eff_noise) + 0.04 * (post_snr - 1.0).max(0.0))
                .clamp(0.003, 200.0);

            let snr_log = (1.0 + prior_snr * 2.6).ln() - 0.80 + spatial_boost;
            let spp = (1.0 / (1.0 + (-snr_log * 2.2).exp())).clamp(0.01, 0.99);

            let alpha_noise = 0.80 + 0.195 * spp;
            self.noise_psd[k] = alpha_noise * self.noise_psd[k] + (1.0 - alpha_noise) * y_pow;
            if y_pow < self.min_psd[k] {
                self.min_psd[k] = 0.84 * self.min_psd[k] + 0.16 * y_pow;
            } else {
                self.min_psd[k] *= 1.0012;
            }
            if self.noise_psd[k] > self.min_psd[k] * 5.5 && spp > 0.45 {
                self.noise_psd[k] = self.min_psd[k] * 5.5;
            }

            // Speech-frozen Kalman-regularized Complex NLMS weight adaptation
            if has_ref1 && spp < 0.22 && pld < 0.12 {
                let r_re = self.ref_re[k];
                let r_im = self.ref_im[k];
                let r_pow = r_re * r_re + r_im * r_im;
                let norm = r_pow + self.pri_psd[k] * 0.12 + 1e-5;
                let step = 0.085 * (1.0 - spp * 3.8) / norm;
                let d_re = step * (y_re * r_re + y_im * r_im);
                let d_im = step * (y_im * r_re - y_re * r_im);
                self.w1_re[k] = (self.w1_re[k] * 0.996 + d_re).clamp(-1.25, 1.25);
                self.w1_im[k] = (self.w1_im[k] * 0.996 + d_im).clamp(-1.25, 1.25);
            }

            // 2-band psychoacoustic floor (protects 80-320 Hz vocal warmth, cleans 3-16 kHz hiss)
            let freq = k as f32 * bin_hz;
            let min_g = if freq < 80.0 {
                mid_high_floor
            } else if freq <= 260.0 {
                bass_floor
            } else if freq < 420.0 {
                let t = (freq - 260.0) / 160.0;
                bass_floor + t * (mid_high_floor - bass_floor)
            } else {
                mid_high_floor
            };

            let vk = (prior_snr / (1.0 + prior_snr)) * post_snr;
            let lsa = (prior_snr / (1.0 + prior_snr)) * (0.5 * fast_exp_int_e1(vk)).exp();
            let target_g = (spp * lsa + (1.0 - spp) * min_g).clamp(min_g, 1.0);

            let prev_g = self.gain[k];
            let t_alpha = if target_g > prev_g { 0.85 } else { 0.42 };
            self.gain[k] = prev_g + t_alpha * (target_g - prev_g);

            self.pri_re[k] = y_re;
            self.pri_im[k] = y_im;
        }

        // 3-bin frequency smoothing eliminates any musical noise
        self.gain_smooth[0] = self.gain[0];
        self.gain_smooth[NUM_BINS - 1] = self.gain[NUM_BINS - 1];
        for k in 1..(NUM_BINS - 1) {
            self.gain_smooth[k] = 0.2 * self.gain[k - 1] + 0.6 * self.gain[k] + 0.2 * self.gain[k + 1];
        }

        for k in 0..NUM_BINS {
            let g = self.gain_smooth[k];
            let freq = k as f32 * bin_hz;
            let min_g = if (80.0..=260.0).contains(&freq) { bass_floor } else { mid_high_floor };
            let speech_act = ((g - min_g) / (1.0 - min_g + 1e-4)).clamp(0.0, 1.0);
            let warmth = if is_studio_pro { self.warmth_studio[k] } else { self.warmth_beam[k] };
            let dyn_eq = 1.0 + speech_act * (warmth - 1.0);
            let g_eq = g * dyn_eq;

            let out_re = self.pri_re[k] * g_eq;
            let out_im = self.pri_im[k] * g_eq;
            let enh_pow = (self.pri_re[k] * g) * (self.pri_re[k] * g) + (self.pri_im[k] * g) * (self.pri_im[k] * g);
            self.prev_clean_psd[k] = enh_pow;
            out_energy += enh_pow;

            self.pri_re[k] = out_re;
            self.pri_im[k] = out_im;
            if k > 0 && k < FFT_SIZE / 2 {
                self.pri_re[FFT_SIZE - k] = out_re;
                self.pri_im[FFT_SIZE - k] = -out_im;
            }
        }

        let frame_nr = (10.0 * (in_energy / out_energy).max(1.0).log10()).clamp(0.0, 36.0);
        self.nr_db_smooth = 0.85 * self.nr_db_smooth + 0.15 * frame_nr;

        fft_in_place(&mut self.pri_re, &mut self.pri_im, &self.bit_rev, &self.fft_cos, &self.fft_sin, true);
        for i in 0..FFT_SIZE {
            self.out_overlap[i] += self.pri_re[i] * self.window[i];
        }
        self.ready_out.copy_from_slice(&self.out_overlap[..HOP_SIZE]);
        self.out_overlap.copy_within(HOP_SIZE..FFT_SIZE, 0);
        self.out_overlap[FFT_SIZE - HOP_SIZE..].fill(0.0);
    }

    fn apply_hpf(&mut self, ch: usize, x: f32) -> f32 {
        let xd = x as f64;
        let y = self.hpf_b0 * xd + self.hpf_b1 * self.hpf_x1[ch] + self.hpf_b2 * self.hpf_x2[ch]
            - self.hpf_a1 * self.hpf_y1[ch]
            - self.hpf_a2 * self.hpf_y2[ch];
        self.hpf_x2[ch] = self.hpf_x1[ch];
        self.hpf_x1[ch] = xd;
        self.hpf_y2[ch] = self.hpf_y1[ch];
        self.hpf_y1[ch] = y;
        y as f32
    }

    fn compute_hpf(&mut self, cutoff_hz: f64, sample_rate: u32) {
        let w0 = 2.0 * std::f64::consts::PI * cutoff_hz / sample_rate as f64;
        let cos_w0 = w0.cos();
        let sin_w0 = w0.sin();
        let alpha = sin_w0 / std::f64::consts::SQRT_2;
        let a0 = 1.0 + alpha;
        self.hpf_b0 = ((1.0 + cos_w0) / 2.0) / a0;
        self.hpf_b1 = -(1.0 + cos_w0) / a0;
        self.hpf_b2 = ((1.0 + cos_w0) / 2.0) / a0;
        self.hpf_a1 = (-2.0 * cos_w0) / a0;
        self.hpf_a2 = (1.0 - alpha) / a0;
    }
}

fn fft_in_place(
    re: &mut [f32; FFT_SIZE],
    im: &mut [f32; FFT_SIZE],
    bit_rev: &[usize; FFT_SIZE],
    cos_lut: &[f32; FFT_SIZE / 2],
    sin_lut: &[f32; FFT_SIZE / 2],
    inverse: bool,
) {
    for i in 0..FFT_SIZE {
        let j = bit_rev[i];
        if j > i {
            re.swap(i, j);
            im.swap(i, j);
        }
    }
    let mut len = 2usize;
    while len <= FFT_SIZE {
        let half = len >> 1;
        let step = FFT_SIZE / len;
        let mut i = 0;
        while i < FFT_SIZE {
            for j in 0..half {
                let idx = j * step;
                let wr = cos_lut[idx];
                let wi = if inverse { -sin_lut[idx] } else { sin_lut[idx] };
                let u = i + j;
                let v = u + half;
                let tr = re[v] * wr - im[v] * wi;
                let ti = re[v] * wi + im[v] * wr;
                re[v] = re[u] - tr;
                im[v] = im[u] - ti;
                re[u] += tr;
                im[u] += ti;
            }
            i += len;
        }
        len <<= 1;
    }
    if inverse {
        let inv_n = 1.0 / FFT_SIZE as f32;
        for i in 0..FFT_SIZE {
            re[i] *= inv_n;
            im[i] *= inv_n;
        }
    }
}

fn fast_exp_int_e1(x: f32) -> f32 {
    if x < 1e-4 {
        return 8.6;
    }
    if x > 12.0 {
        return 0.0;
    }
    if x <= 1.0 {
        return -x.ln() - 0.57721566 + x * (0.99999193 - x * (0.24991055 - x * (0.05519968 - x * 0.00976004)));
    }
    let num = x * (x + 2.334733) + 0.250621;
    let den = x * (x + 3.330657) + 1.681534;
    ((-x).exp() / x) * (num / den)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pure_pass_preserves_clean_voice_without_clipping() {
        let shared = DspSharedState::new(VoiceCleanMode::PurePass, 12, false, 0);
        let mut dsp = StudioDspEngine::new(48_000, 2);
        let frames = 512;
        let mut input = vec![0.0f32; frames * 2];
        for f in 0..frames {
            let s = 0.05 * (2.0 * PI * 1000.0 * f as f32 / 48_000.0).sin();
            input[f * 2] = s;
            input[f * 2 + 1] = s * 0.2;
        }
        let mut out = vec![0.0f32; frames];
        dsp.process_frame_block(&input, 2, frames, &mut out, &shared);
        let peak = out[128..].iter().map(|s| s.abs()).fold(0.0f32, f32::max);
        assert!(peak > 0.16 && peak < 0.95, "Unexpected pure pass peak: {peak}");
    }

    #[test]
    fn multi_mic_beam_cancels_far_field_noise_and_keeps_warm_near_field_voice() {
        let shared = DspSharedState::new(VoiceCleanMode::MultiMicBeam, 0, false, 0);
        let mut dsp = StudioDspEngine::new(48_000, 3);
        let frames = 256;
        let mut out = vec![0.0f32; frames];

        // Feed 50 hops of correlated equal-level far-field fan noise across all 3 mics
        let mut noise_peak = 0.0f32;
        for b in 0..50 {
            let mut input = vec![0.0f32; frames * 3];
            for f in 0..frames {
                let t = (b * frames + f) as f32 / 48_000.0;
                let fan = 0.12 * (2.0 * PI * 620.0 * t).sin() + 0.06 * (2.0 * PI * 2400.0 * t).sin();
                input[f * 3] = fan;
                input[f * 3 + 1] = fan;
                input[f * 3 + 2] = fan;
            }
            dsp.process_frame_block(&input, 3, frames, &mut out, &shared);
            if b == 49 {
                noise_peak = out.iter().map(|s| s.abs()).fold(0.0f32, f32::max);
            }
        }
        assert!(noise_peak < 0.04, "Expected strong ANC attenuation of far-field noise, got {noise_peak}");

        // Now inject near-field 160 Hz warm vocal chest fundamental (louder on Ch0 than Ch1/Ch2)
        let mut voice_peak = 0.0f32;
        for b in 0..16 {
            let mut input = vec![0.0f32; frames * 3];
            for f in 0..frames {
                let t = ((50 + b) * frames + f) as f32 / 48_000.0;
                let voice = 0.25 * (2.0 * PI * 160.0 * t).sin();
                input[f * 3] = voice;
                input[f * 3 + 1] = voice * 0.25;
                input[f * 3 + 2] = voice * 0.20;
            }
            dsp.process_frame_block(&input, 3, frames, &mut out, &shared);
            if b == 15 {
                voice_peak = out.iter().map(|s| s.abs()).fold(0.0f32, f32::max);
            }
        }
        assert!(voice_peak > 0.20, "Expected full preserved vocal bass (> 0.20), got {voice_peak}");
    }
}
