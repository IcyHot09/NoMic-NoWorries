use rand::Rng;
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::PathBuf;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum VoiceCleanMode {
    /// Zero spectral/phase artifacts — purest 32-bit float voice pass for NVIDIA Broadcast & Discord Krisp
    PurePass,
    /// Uses phone's 2nd (Top) & 3rd (Rear Camera) mics for phase-safe near-field spatial voice focus
    MultiMicBeam,
    /// Full 512-pt STFT Multi-Mic PLD + FD-GSC + MMSE-LSA standalone noise cancellation
    StudioNr,
}

impl VoiceCleanMode {
    pub fn label(self) -> &'static str {
        match self {
            Self::PurePass => "PURE PASS",
            Self::MultiMicBeam => "ANC BEAM",
            Self::StudioNr => "STUDIO PRO",
        }
    }

    pub fn subtitle(self) -> &'static str {
        match self {
            Self::PurePass => "Zero-artifact 45Hz+ pure voice pass for NVIDIA Broadcast & Discord Krisp",
            Self::MultiMicBeam => "ANC-earphone dual/tri-mic anti-phase FD-GSC + Bass-Lock warmth (full voice, zero tinny loss)",
            Self::StudioNr => "Deep -30 dB multi-mic MMSE-LSA studio cancellation + broadcast warmth contour",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum LatencyPreset {
    Ultra8ms,
    Low16ms,
    Stable32ms,
}

impl LatencyPreset {
    pub fn target_ms(self) -> f32 {
        match self {
            Self::Ultra8ms => 8.0,
            Self::Low16ms => 16.0,
            Self::Stable32ms => 32.0,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::Ultra8ms => "ULTRA 8ms",
            Self::Low16ms => "LOW 16ms",
            Self::Stable32ms => "STABLE 32ms",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PairedPhone {
    pub phone_id: String,
    pub phone_name: String,
    pub last_ip: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct AppSettings {
    pub pc_id: String,
    pub pc_name: String,
    pub pair_token: String,
    pub udp_port: u16,
    pub start_with_windows: bool,
    pub start_minimized: bool,
    pub close_to_tray: bool,
    pub auto_accept_paired: bool,
    pub voice_mode: VoiceCleanMode,
    pub latency_preset: LatencyPreset,
    pub preamp_db: i32,
    pub auto_level: bool,
    pub voice_channel: usize,
    pub output_device: Option<String>,
    pub monitor_device: Option<String>,
    pub paired_phones: Vec<PairedPhone>,
}

impl Default for AppSettings {
    fn default() -> Self {
        Self {
            pc_id: random_hex(12),
            pc_name: detect_pc_name(),
            pair_token: random_token(6),
            udp_port: 6985,
            start_with_windows: false,
            start_minimized: false,
            close_to_tray: true,
            auto_accept_paired: true,
            voice_mode: VoiceCleanMode::PurePass,
            latency_preset: LatencyPreset::Low16ms,
            preamp_db: 0,
            auto_level: false,
            voice_channel: 0,
            output_device: None,
            monitor_device: None,
            paired_phones: Vec::new(),
        }
    }
}

impl AppSettings {
    pub fn load() -> Self {
        let path = settings_path();
        if let Ok(raw) = fs::read_to_string(&path) {
            if let Ok(mut parsed) = serde_json::from_str::<AppSettings>(&raw) {
                if parsed.pc_id.is_empty() {
                    parsed.pc_id = random_hex(12);
                }
                if parsed.pc_name.is_empty() {
                    parsed.pc_name = detect_pc_name();
                }
                if parsed.pair_token.is_empty() {
                    parsed.pair_token = random_token(6);
                }
                if parsed.udp_port < 1024 {
                    parsed.udp_port = 6985;
                }
                return parsed;
            }
        }
        let defaults = Self::default();
        let _ = defaults.save();
        defaults
    }

    pub fn save(&self) -> Result<(), String> {
        let path = settings_path();
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        }
        let json = serde_json::to_string_pretty(self).map_err(|e| e.to_string())?;
        fs::write(&path, json).map_err(|e| e.to_string())
    }

    pub fn upsert_paired_phone(&mut self, phone_id: String, phone_name: String, ip: String) {
        self.paired_phones.retain(|p| p.phone_id != phone_id);
        self.paired_phones.insert(
            0,
            PairedPhone {
                phone_id,
                phone_name,
                last_ip: ip,
            },
        );
        self.paired_phones.truncate(8);
        let _ = self.save();
    }

    pub fn remove_paired_phone(&mut self, phone_id: &str) {
        self.paired_phones.retain(|p| p.phone_id != phone_id);
        let _ = self.save();
    }
}

fn settings_path() -> PathBuf {
    if let Ok(appdata) = std::env::var("APPDATA") {
        PathBuf::from(appdata)
            .join("NoMicNoWorries")
            .join("settings.json")
    } else if let Ok(home) = std::env::var("HOME") {
        PathBuf::from(home)
            .join(".config")
            .join("NoMicNoWorries")
            .join("settings.json")
    } else {
        PathBuf::from("nomic_settings.json")
    }
}

fn detect_pc_name() -> String {
    hostname::get()
        .ok()
        .and_then(|s| s.into_string().ok())
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "Windows-PC".to_string())
}

fn random_hex(len: usize) -> String {
    const HEX: &[u8] = b"0123456789abcdef";
    let mut rng = rand::thread_rng();
    (0..len)
        .map(|_| HEX[rng.gen_range(0..HEX.len())] as char)
        .collect()
}

fn random_token(len: usize) -> String {
    const CHARS: &[u8] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    let mut rng = rand::thread_rng();
    (0..len)
        .map(|_| CHARS[rng.gen_range(0..CHARS.len())] as char)
        .collect()
}
