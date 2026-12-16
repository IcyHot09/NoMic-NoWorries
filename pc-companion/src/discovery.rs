use crate::config::AppSettings;
use qrcode::{Color, QrCode};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::net::{IpAddr, SocketAddr, UdpSocket};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

pub const DISCOVERY_PORT: u16 = 6986;

#[derive(Debug, Clone)]
pub struct DiscoveredPhone {
    pub phone_id: String,
    pub phone_name: String,
    pub ip: String,
    pub mics: u32,
    pub last_seen: Instant,
}

#[derive(Serialize)]
struct PcBeacon<'a> {
    t: &'static str,
    id: &'a str,
    name: &'a str,
    ip: &'a str,
    port: u16,
    tok: &'a str,
}

#[derive(Deserialize)]
struct IncomingMsg {
    t: Option<String>,
    id: Option<String>,
    name: Option<String>,
    ip: Option<String>,
    mics: Option<u32>,
    #[serde(rename = "phoneId")]
    phone_id: Option<String>,
    #[serde(rename = "phoneName")]
    phone_name: Option<String>,
    tok: Option<String>,
}

pub struct DiscoveryService {
    running: Arc<AtomicBool>,
    phones: Arc<Mutex<HashMap<String, DiscoveredPhone>>>,
    newly_paired: Arc<Mutex<Vec<(String, String, String)>>>,
    local_ip: String,
    pc_id: String,
    pc_name: String,
    pair_token: String,
    audio_port: u16,
    thread: Option<JoinHandle<()>>,
}

impl DiscoveryService {
    pub fn start(settings: &AppSettings) -> Self {
        let local_ip = detect_local_ipv4();
        let running = Arc::new(AtomicBool::new(true));
        let phones = Arc::new(Mutex::new(HashMap::new()));
        let newly_paired = Arc::new(Mutex::new(Vec::new()));

        let r_clone = running.clone();
        let p_clone = phones.clone();
        let np_clone = newly_paired.clone();
        let pc_id = settings.pc_id.clone();
        let pc_name = settings.pc_name.clone();
        let pair_token = settings.pair_token.clone();
        let audio_port = settings.udp_port;
        let ip_clone = local_ip.clone();
        let auto_accept = settings.auto_accept_paired;

        let handle = thread::Builder::new()
            .name("NoMic-LAN-Discovery".to_string())
            .spawn(move || {
                discovery_loop(
                    r_clone,
                    p_clone,
                    np_clone,
                    pc_id,
                    pc_name,
                    ip_clone,
                    audio_port,
                    pair_token,
                    auto_accept,
                );
            })
            .ok();

        Self {
            running,
            phones,
            newly_paired,
            local_ip,
            pc_id: settings.pc_id.clone(),
            pc_name: settings.pc_name.clone(),
            pair_token: settings.pair_token.clone(),
            audio_port: settings.udp_port,
            thread: handle,
        }
    }

    pub fn local_ip(&self) -> &str {
        &self.local_ip
    }

    pub fn discovered_phones(&self) -> Vec<DiscoveredPhone> {
        let mut map = self.phones.lock().unwrap();
        let now = Instant::now();
        map.retain(|_, p| now.duration_since(p.last_seen) < Duration::from_secs(10));
        let mut list: Vec<DiscoveredPhone> = map.values().cloned().collect();
        list.sort_by(|a, b| a.phone_name.to_lowercase().cmp(&b.phone_name.to_lowercase()));
        list
    }

    pub fn drain_newly_paired(&self) -> Vec<(String, String, String)> {
        let mut guard = self.newly_paired.lock().unwrap();
        std::mem::take(&mut *guard)
    }

    /// PC-initiated 1-click pairing: sends `pair_ok` directly to the phone's discovery port.
    pub fn send_pair_confirm(&self, phone_ip: &str) {
        let msg = PcBeacon {
            t: "pair_ok",
            id: &self.pc_id,
            name: &self.pc_name,
            ip: &self.local_ip,
            port: self.audio_port,
            tok: &self.pair_token,
        };
        if let Ok(json) = serde_json::to_vec(&msg) {
            if let Ok(sock) = UdpSocket::bind("0.0.0.0:0") {
                let _ = sock.send_to(&json, format!("{phone_ip}:{DISCOVERY_PORT}"));
            }
        }
    }

    pub fn pairing_qr_uri(&self) -> String {
        let encoded_name = url_encode(&self.pc_name);
        format!(
            "nomic://pair?id={}&name={}&ip={}&port={}&tok={}",
            self.pc_id, encoded_name, self.local_ip, self.audio_port, self.pair_token
        )
    }

    pub fn build_qr_matrix(&self) -> Vec<Vec<bool>> {
        let uri = self.pairing_qr_uri();
        match QrCode::new(uri.as_bytes()) {
            Ok(code) => {
                let w = code.width();
                let mut rows = Vec::with_capacity(w);
                for y in 0..w {
                    let mut row = Vec::with_capacity(w);
                    for x in 0..w {
                        row.push(code[(x, y)] == Color::Dark);
                    }
                    rows.push(row);
                }
                rows
            }
            Err(_) => Vec::new(),
        }
    }
}

impl Drop for DiscoveryService {
    fn drop(&mut self) {
        self.running.store(false, Ordering::SeqCst);
        if let Some(h) = self.thread.take() {
            let _ = h.join();
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn discovery_loop(
    running: Arc<AtomicBool>,
    phones: Arc<Mutex<HashMap<String, DiscoveredPhone>>>,
    newly_paired: Arc<Mutex<Vec<(String, String, String)>>>,
    pc_id: String,
    pc_name: String,
    local_ip: String,
    audio_port: u16,
    pair_token: String,
    auto_accept: bool,
) {
    let sock = match UdpSocket::bind(SocketAddr::from(([0, 0, 0, 0], DISCOVERY_PORT))) {
        Ok(s) => s,
        Err(_) => match UdpSocket::bind("0.0.0.0:0") {
            Ok(s) => s,
            Err(_) => return,
        },
    };
    let _ = sock.set_broadcast(true);
    let _ = sock.set_read_timeout(Some(Duration::from_millis(400)));

    let beacon_bytes = serde_json::to_vec(&PcBeacon {
        t: "pc",
        id: &pc_id,
        name: &pc_name,
        ip: &local_ip,
        port: audio_port,
        tok: &pair_token,
    })
    .unwrap_or_default();

    let pair_ok_bytes = serde_json::to_vec(&PcBeacon {
        t: "pair_ok",
        id: &pc_id,
        name: &pc_name,
        ip: &local_ip,
        port: audio_port,
        tok: &pair_token,
    })
    .unwrap_or_default();

    let mut last_bcast = Instant::now() - Duration::from_secs(10);
    let mut buf = [0u8; 1024];

    while running.load(Ordering::Relaxed) {
        if last_bcast.elapsed() >= Duration::from_secs(2) {
            last_bcast = Instant::now();
            let _ = sock.send_to(&beacon_bytes, SocketAddr::from(([255, 255, 255, 255], DISCOVERY_PORT)));
        }

        if let Ok((len, src)) = sock.recv_from(&mut buf) {
            let Ok(text) = std::str::from_utf8(&buf[..len]) else {
                continue;
            };
            let Ok(msg) = serde_json::from_str::<IncomingMsg>(text.trim()) else {
                continue;
            };

            match msg.t.as_deref() {
                Some("phone") => {
                    if let Some(id) = msg.id.filter(|s| !s.is_empty()) {
                        let name = msg.name.unwrap_or_else(|| "Android Phone".to_string());
                        let ip = msg.ip.unwrap_or_else(|| src.ip().to_string());
                        let mics = msg.mics.unwrap_or(2);
                        if let Ok(mut map) = phones.lock() {
                            map.insert(
                                id.clone(),
                                DiscoveredPhone {
                                    phone_id: id,
                                    phone_name: name,
                                    ip: ip.clone(),
                                    mics,
                                    last_seen: Instant::now(),
                                },
                            );
                        }
                        // Reply directly to the phone so it sees our PC immediately
                        let _ = sock.send_to(&beacon_bytes, SocketAddr::new(src.ip(), DISCOVERY_PORT));
                    }
                }
                Some("pair_req") => {
                    let token_ok = msg.tok.as_deref().unwrap_or("").is_empty()
                        || msg.tok.as_deref() == Some(pair_token.as_str());
                    if auto_accept && token_ok {
                        let pid = msg.phone_id.unwrap_or_else(|| format!("phone_{}", src.ip()));
                        let pname = msg.phone_name.unwrap_or_else(|| "Android Phone".to_string());
                        let ip = src.ip().to_string();
                        if let Ok(mut np) = newly_paired.lock() {
                            np.push((pid, pname, ip));
                        }
                        let _ = sock.send_to(&pair_ok_bytes, SocketAddr::new(src.ip(), DISCOVERY_PORT));
                    }
                }
                _ => {}
            }
        }
    }
}

pub fn detect_local_ipv4() -> String {
    if let Ok(IpAddr::V4(v4)) = local_ip_address::local_ip() {
        return v4.to_string();
    }
    "127.0.0.1".to_string()
}

fn url_encode(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for b in input.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' => out.push(b as char),
            b' ' => out.push_str("%20"),
            _ => out.push_str(&format!("%{:02X}", b)),
        }
    }
    out
}
