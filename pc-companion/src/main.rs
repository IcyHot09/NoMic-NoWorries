#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod audio;
mod autostart;
mod config;
mod discovery;
mod dsp;
mod tray;

use audio::AudioEngine;
use config::{AppSettings, LatencyPreset, VoiceCleanMode};
use discovery::DiscoveryService;
use dsp::DspSharedState;
use gpui::{
    div, img, linear_color_stop, linear_gradient, prelude::*, px, rgb, rgba, size, App,
    Application, AsyncApp, Bounds, ClickEvent, Context, FontWeight, Image, ImageFormat, ObjectFit,
    SharedString, TitlebarOptions, WeakEntity, Window, WindowBounds, WindowOptions,
};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::Duration;

const WINDOW_TITLE: &str = "NoMic NoWorries";
const CAPSULE_MESH_PNG: &[u8] = include_bytes!("../assets/capsule_mesh.png");

// Unified Apple Space Black × Nothing Industrial Hardware Palette (1:1 parity with Android!)
const VOID_OBSIDIAN: u32 = 0x060709;
const GLASS_WELL: u32 = 0x0A0C10;
const TITANIUM_DARK: u32 = 0x111318;
const TITANIUM_RAISED: u32 = 0x181B22;
const TITANIUM_SPECULAR: u32 = 0x353B48;
const BORDER_ETCHED: u32 = 0x252A35;
const LED_OFF: u32 = 0x181C24;

const GLYPH_WHITE: u32 = 0xF5F7FA;
const INK_SECONDARY: u32 = 0x8C94A3;
const INK_MUTED: u32 = 0x525A69;

const NOTHING_RED: u32 = 0xFF2D3B;
const NOTHING_RED_DARK: u32 = 0x2D0B10;
const SIGNAL_MINT: u32 = 0x1FE690;
const SIGNAL_MINT_DARK: u32 = 0x0A2A1C;
const ICE_CYAN: u32 = 0x56CCF2;
const ICE_CYAN_DARK: u32 = 0x0C2330;
const TUNGSTEN_GOLD: u32 = 0xE8B86D;

#[derive(Clone, Copy, PartialEq, Eq)]
enum ActiveTab {
    Mic,
    Qr,
    Sys,
}

struct StudioApp {
    settings: AppSettings,
    close_to_tray_flag: Arc<AtomicBool>,
    dsp_shared: Arc<DspSharedState>,
    audio: AudioEngine,
    discovery: DiscoveryService,
    qr_matrix: Vec<Vec<bool>>,
    capsule_image: Arc<Image>,
    output_devices: Vec<String>,
    active_tab: ActiveTab,
    status_notice: Option<String>,
    pending_initial_hide: bool,
    window_icon_applied: bool,

    // 60 FPS GPU animation state (fluid spring-like ballistics + peak-hold LEDs + breathing halo)
    anim_tick: u64,
    smooth_peaks: [f32; 4],
    peak_holds: [f32; 4],
    smooth_out: f32,
    out_hold: f32,
}

impl StudioApp {
    fn new(cx: &mut Context<Self>, start_minimized: bool, close_to_tray_flag: Arc<AtomicBool>) -> Self {
        let mut settings = AppSettings::load();
        let output_devices = AudioEngine::list_output_devices();

        if settings.output_device.is_none() {
            settings.output_device = AudioEngine::find_vb_cable_device(&output_devices)
                .or_else(|| output_devices.first().cloned());
            let _ = settings.save();
        }

        let dsp_shared = Arc::new(DspSharedState::new(
            settings.voice_mode,
            settings.preamp_db,
            settings.auto_level,
            settings.voice_channel,
        ));
        let mut audio = AudioEngine::new(dsp_shared.clone(), settings.latency_preset);
        let discovery = DiscoveryService::start(&settings);
        let qr_matrix = discovery.build_qr_matrix();
        let capsule_image = Arc::new(Image::from_bytes(
            ImageFormat::Png,
            CAPSULE_MESH_PNG.to_vec(),
        ));

        let status_notice = match audio.start(
            settings.udp_port,
            settings.output_device.clone(),
            settings.monitor_device.clone(),
        ) {
            Ok(()) => None,
            Err(err) => Some(err),
        };

        let should_hide = start_minimized || settings.start_minimized;

        // Fluid 60 FPS GPU animation & telemetry timer
        cx.spawn(async move |this: WeakEntity<Self>, cx: &mut AsyncApp| {
            loop {
                cx.background_executor()
                    .timer(Duration::from_millis(16))
                    .await;

                let keep_going = this
                    .update(cx, |view, cx| {
                        if !view.window_icon_applied {
                            view.window_icon_applied = true;
                            tray::apply_window_icon(WINDOW_TITLE);
                        }
                        if view.pending_initial_hide {
                            view.pending_initial_hide = false;
                            tray::hide_main_window(WINDOW_TITLE);
                        }

                        if tray::QUIT_APP_REQ.load(Ordering::Relaxed) {
                            view.audio.stop();
                            cx.quit();
                            return;
                        }
                        if tray::TOGGLE_MUTE_REQ.swap(false, Ordering::Relaxed) {
                            let next = !view.dsp_shared.is_muted();
                            view.dsp_shared.set_muted(next);
                        }
                        if tray::SHOW_WINDOW_REQ.swap(false, Ordering::Relaxed) {
                            tray::show_main_window(WINDOW_TITLE);
                            tray::apply_window_icon(WINDOW_TITLE);
                        }

                        let newly = view.discovery.drain_newly_paired();
                        for (pid, pname, pip) in newly {
                            view.settings.upsert_paired_phone(pid, pname.clone(), pip);
                            view.status_notice = Some(format!("PAIRED · {pname}"));
                        }

                        // Smooth 60 FPS fluid ballistics + peak-hold decay
                        view.anim_tick = view.anim_tick.wrapping_add(1);
                        let tel = view.audio.telemetry();
                        for c in 0..4 {
                            let target = if tel.connected {
                                peak_to_norm(view.dsp_shared.channel_peak(c))
                            } else {
                                0.0
                            };
                            let alpha = if target > view.smooth_peaks[c] { 0.42 } else { 0.14 };
                            view.smooth_peaks[c] += alpha * (target - view.smooth_peaks[c]);
                            if view.smooth_peaks[c] > view.peak_holds[c] {
                                view.peak_holds[c] = view.smooth_peaks[c];
                            } else {
                                view.peak_holds[c] = (view.peak_holds[c] - 0.008).max(0.0);
                            }
                        }
                        let out_target = if tel.connected {
                            peak_to_norm(view.dsp_shared.output_peak())
                        } else {
                            0.0
                        };
                        let out_alpha = if out_target > view.smooth_out { 0.42 } else { 0.14 };
                        view.smooth_out += out_alpha * (out_target - view.smooth_out);
                        if view.smooth_out > view.out_hold {
                            view.out_hold = view.smooth_out;
                        } else {
                            view.out_hold = (view.out_hold - 0.008).max(0.0);
                        }

                        cx.notify();
                    })
                    .is_ok();

                if !keep_going {
                    break;
                }
            }
        })
        .detach();

        Self {
            settings,
            close_to_tray_flag,
            dsp_shared,
            audio,
            discovery,
            qr_matrix,
            capsule_image,
            output_devices,
            active_tab: ActiveTab::Mic,
            status_notice,
            pending_initial_hide: should_hide,
            window_icon_applied: false,
            anim_tick: 0,
            smooth_peaks: [0.0; 4],
            peak_holds: [0.0; 4],
            smooth_out: 0.0,
            out_hold: 0.0,
        }
    }

    fn toggle_engine(&mut self, _: &ClickEvent, _: &mut Window, cx: &mut Context<Self>) {
        if self.audio.telemetry().running {
            self.audio.stop();
            self.status_notice = None;
        } else {
            match self.audio.start(
                self.settings.udp_port,
                self.settings.output_device.clone(),
                self.settings.monitor_device.clone(),
            ) {
                Ok(()) => self.status_notice = None,
                Err(e) => self.status_notice = Some(e),
            }
        }
        cx.notify();
    }

    fn toggle_mute(&mut self, _: &ClickEvent, _: &mut Window, cx: &mut Context<Self>) {
        let next = !self.dsp_shared.is_muted();
        self.dsp_shared.set_muted(next);
        cx.notify();
    }

    fn set_voice_mode(&mut self, mode: VoiceCleanMode, cx: &mut Context<Self>) {
        self.settings.voice_mode = mode;
        self.dsp_shared.set_mode(mode);
        let _ = self.settings.save();
        cx.notify();
    }

    fn set_latency_preset(&mut self, preset: LatencyPreset, cx: &mut Context<Self>) {
        self.settings.latency_preset = preset;
        self.audio.set_latency_preset(preset);
        let _ = self.settings.save();
        cx.notify();
    }

    fn adjust_preamp(&mut self, delta: i32, cx: &mut Context<Self>) {
        let next = (self.settings.preamp_db + delta).clamp(0, 36);
        self.settings.preamp_db = next;
        self.dsp_shared.set_preamp_db(next);
        let _ = self.settings.save();
        cx.notify();
    }

    fn toggle_auto_level(&mut self, _: &ClickEvent, _: &mut Window, cx: &mut Context<Self>) {
        self.settings.auto_level = !self.settings.auto_level;
        self.dsp_shared.set_auto_level(self.settings.auto_level);
        let _ = self.settings.save();
        cx.notify();
    }

    fn set_voice_channel(&mut self, ch: usize, cx: &mut Context<Self>) {
        self.settings.voice_channel = ch.min(3);
        self.dsp_shared.set_voice_channel(ch);
        let _ = self.settings.save();
        cx.notify();
    }

    fn cycle_output_device(&mut self, _: &ClickEvent, _: &mut Window, cx: &mut Context<Self>) {
        self.output_devices = AudioEngine::list_output_devices();
        if self.output_devices.is_empty() {
            return;
        }
        let cur_idx = self
            .settings
            .output_device
            .as_ref()
            .and_then(|c| self.output_devices.iter().position(|d| d == c))
            .unwrap_or(0);
        let next = self.output_devices[(cur_idx + 1) % self.output_devices.len()].clone();
        self.settings.output_device = Some(next);
        let _ = self.settings.save();
        if let Err(e) = self
            .audio
            .update_devices(self.settings.output_device.clone(), self.settings.monitor_device.clone())
        {
            self.status_notice = Some(e);
        }
        cx.notify();
    }

    fn cycle_monitor_device(&mut self, _: &ClickEvent, _: &mut Window, cx: &mut Context<Self>) {
        self.output_devices = AudioEngine::list_output_devices();
        let next = match &self.settings.monitor_device {
            None => self.output_devices.first().cloned(),
            Some(cur) => {
                let idx = self.output_devices.iter().position(|d| d == cur);
                match idx {
                    Some(i) if i + 1 < self.output_devices.len() => Some(self.output_devices[i + 1].clone()),
                    _ => None,
                }
            }
        };
        self.settings.monitor_device = next;
        let _ = self.settings.save();
        let _ = self
            .audio
            .update_devices(self.settings.output_device.clone(), self.settings.monitor_device.clone());
        cx.notify();
    }

    fn toggle_start_with_windows(&mut self, _: &ClickEvent, _: &mut Window, cx: &mut Context<Self>) {
        self.settings.start_with_windows = !self.settings.start_with_windows;
        match autostart::set_start_with_windows(
            self.settings.start_with_windows,
            self.settings.start_minimized,
        ) {
            Ok(()) => {
                let _ = self.settings.save();
            }
            Err(e) => self.status_notice = Some(e),
        }
        cx.notify();
    }

    fn toggle_start_minimized(&mut self, _: &ClickEvent, _: &mut Window, cx: &mut Context<Self>) {
        self.settings.start_minimized = !self.settings.start_minimized;
        let _ = self.settings.save();
        if self.settings.start_with_windows {
            let _ = autostart::set_start_with_windows(true, self.settings.start_minimized);
        }
        cx.notify();
    }

    fn toggle_close_to_tray(&mut self, _: &ClickEvent, _: &mut Window, cx: &mut Context<Self>) {
        self.settings.close_to_tray = !self.settings.close_to_tray;
        self.close_to_tray_flag
            .store(self.settings.close_to_tray, Ordering::Relaxed);
        let _ = self.settings.save();
        cx.notify();
    }

    fn toggle_auto_accept(&mut self, _: &ClickEvent, _: &mut Window, cx: &mut Context<Self>) {
        self.settings.auto_accept_paired = !self.settings.auto_accept_paired;
        let _ = self.settings.save();
        cx.notify();
    }

    /// Renders a Nothing-style 24-segment discrete Glyph LED bar with peak-hold indicator.
    fn render_glyph_meter(
        &self,
        label: &str,
        norm: f32,
        hold: f32,
        peak_lin: f32,
        active: bool,
        mid_color: u32,
    ) -> impl IntoElement {
        const SEGMENTS: usize = 24;
        let lit_count = if active {
            (norm * SEGMENTS as f32).round() as usize
        } else {
            0
        };
        let hold_idx = if active && hold > 0.04 {
            ((hold * (SEGMENTS - 1) as f32).round() as usize).min(SEGMENTS - 1)
        } else {
            SEGMENTS
        };
        let db_text = if !active {
            "--".to_string()
        } else if peak_lin <= 1e-5 {
            "-∞".to_string()
        } else {
            let db = (20.0 * peak_lin.log10()).clamp(-60.0, 0.0);
            format!("{db:.0}")
        };

        div()
            .flex()
            .flex_row()
            .items_center()
            .gap(px(10.0))
            .child(
                div()
                    .w(px(36.0))
                    .text_size(px(10.0))
                    .font_weight(FontWeight::BOLD)
                    .text_color(rgb(if active { GLYPH_WHITE } else { INK_MUTED }))
                    .child(label.to_string()),
            )
            .child(
                div()
                    .flex_1()
                    .flex()
                    .flex_row()
                    .items_center()
                    .gap(px(3.0))
                    .children((0..SEGMENTS).map(|i| {
                        let is_lit = i < lit_count;
                        let is_hold = i == hold_idx;
                        let frac = i as f32 / (SEGMENTS - 1) as f32;
                        let color = if !is_lit && !is_hold {
                            LED_OFF
                        } else if frac > 0.86 {
                            NOTHING_RED
                        } else if frac > 0.68 {
                            TUNGSTEN_GOLD
                        } else if frac > 0.34 {
                            mid_color
                        } else {
                            GLYPH_WHITE
                        };
                        div()
                            .flex_1()
                            .h(px(if is_lit || is_hold { 9.0 } else { 7.0 }))
                            .rounded(px(3.0))
                            .bg(rgb(color))
                    })),
            )
            .child(
                div()
                    .w(px(28.0))
                    .flex()
                    .justify_end()
                    .text_size(px(10.0))
                    .font_weight(FontWeight::BOLD)
                    .text_color(rgb(if active { INK_SECONDARY } else { INK_MUTED }))
                    .child(db_text),
            )
    }

    fn render_mic_tab(&self, cx: &mut Context<Self>) -> impl IntoElement {
        let tel = self.audio.telemetry();
        let muted = self.dsp_shared.is_muted();
        let has_vb_cable = AudioEngine::find_vb_cable_device(&self.output_devices).is_some();

        let breath = (((self.anim_tick as f32) * 0.055).sin() * 0.5 + 0.5).clamp(0.0, 1.0);
        let voice_energy = if tel.connected && !muted { self.smooth_out } else { 0.0 };

        // Dynamic voice-reactive acoustic halo ring color + alpha around the 3D woven capsule
        let halo_alpha = if muted {
            (0x28 + (breath * 38.0) as u32).min(0xFF)
        } else if tel.connected {
            (0x24 + (voice_energy * 115.0 + breath * 20.0) as u32).min(0xB8)
        } else {
            (0x0E + (breath * 18.0) as u32).min(0x40)
        };
        let halo_rgb = if muted {
            NOTHING_RED
        } else if tel.connected && self.dsp_shared.clip_detected() {
            NOTHING_RED
        } else if tel.connected && voice_energy > 0.72 {
            TUNGSTEN_GOLD
        } else if tel.connected {
            SIGNAL_MINT
        } else {
            GLYPH_WHITE
        };
        let halo_rgba = (halo_rgb << 8) | halo_alpha;
        let ring_border = if muted {
            NOTHING_RED
        } else if tel.connected {
            NOTHING_RED
        } else {
            TITANIUM_SPECULAR
        };

        let oled_primary = if tel.connected {
            format!("{}K · {}CH · {:.0}MS", tel.sample_rate / 1000, tel.channels, tel.buffer_ms)
        } else {
            format!("{} :{}", self.discovery.local_ip(), self.settings.udp_port)
        };
        let oled_secondary = if muted {
            "MUTED".to_string()
        } else if tel.connected {
            tel.phone_name.clone()
        } else {
            "STANDBY".to_string()
        };

        let out_dev_short = shorten_device_name(
            self.settings
                .output_device
                .as_deref()
                .unwrap_or("Default"),
        );
        let mon_dev_short = self
            .settings
            .monitor_device
            .as_deref()
            .map(shorten_device_name)
            .unwrap_or_else(|| "OFF".to_string());

        div()
            .flex()
            .flex_col()
            .gap(px(12.0))
            // === 1. HERO SCULPTED 3D TITANIUM MONOLITH + PHOTO-MESH CAPSULE ===
            .child(
                div()
                    .flex()
                    .flex_row()
                    .items_center()
                    .gap(px(16.0))
                    .p(px(16.0))
                    .bg(linear_gradient(
                        180.0,
                        linear_color_stop(rgb(0x181B23), 0.0),
                        linear_color_stop(rgb(0x0E1015), 1.0),
                    ))
                    .border_1()
                    .border_color(rgb(BORDER_ETCHED))
                    .border_t_1()
                    .rounded(px(22.0))
                    .shadow_lg()
                    // LEFT: Living 3D Photorealistic Woven Condenser Capsule (click -> MUTE / LIVE)
                    .child(
                        div()
                            .id("hero_capsule_mute")
                            .w(px(138.0))
                            .h(px(138.0))
                            .rounded_full()
                            .bg(rgba(halo_rgba))
                            .flex()
                            .items_center()
                            .justify_center()
                            .cursor_pointer()
                            .on_click(cx.listener(Self::toggle_mute))
                            .child(
                                // Machined Titanium 3D Bezel
                                div()
                                    .w(px(122.0))
                                    .h(px(122.0))
                                    .rounded_full()
                                    .p(px(4.0))
                                    .bg(linear_gradient(
                                        145.0,
                                        linear_color_stop(rgb(0x3F4655), 0.0),
                                        linear_color_stop(rgb(0x090B0E), 1.0),
                                    ))
                                    .shadow_lg()
                                    .flex()
                                    .items_center()
                                    .justify_center()
                                    .child(
                                        div()
                                            .relative()
                                            .w(px(114.0))
                                            .h(px(114.0))
                                            .rounded_full()
                                            .border_2()
                                            .border_color(rgb(ring_border))
                                            .overflow_hidden()
                                            .child(
                                                img(self.capsule_image.clone())
                                                    .w(px(114.0))
                                                    .h(px(114.0))
                                                    .rounded_full()
                                                    .object_fit(ObjectFit::Cover),
                                            )
                                            // Minimal Bottom Tally Pill overlaid on mesh
                                            .child(
                                                div()
                                                    .absolute()
                                                    .bottom(px(8.0))
                                                    .left(px(30.0))
                                                    .right(px(30.0))
                                                    .py(px(2.0))
                                                    .rounded_full()
                                                    .bg(rgba(0x060709CC))
                                                    .border_1()
                                                    .border_color(rgb(if muted || tel.connected {
                                                        NOTHING_RED
                                                    } else {
                                                        TITANIUM_SPECULAR
                                                    }))
                                                    .flex()
                                                    .justify_center()
                                                    .items_center()
                                                    .text_size(px(9.0))
                                                    .font_weight(FontWeight::BOLD)
                                                    .text_color(rgb(if muted {
                                                        NOTHING_RED
                                                    } else if tel.connected {
                                                        GLYPH_WHITE
                                                    } else {
                                                        INK_SECONDARY
                                                    }))
                                                    .child(if muted {
                                                        "MUTE"
                                                    } else if tel.connected {
                                                        "LIVE"
                                                    } else {
                                                        "IDLE"
                                                    }),
                                            ),
                                    ),
                            ),
                    )
                    // RIGHT: Sapphire-Glass OLED Well + Compact ANC Readout
                    .child(
                        div()
                            .flex_1()
                            .flex()
                            .flex_col()
                            .gap(px(10.0))
                            .child(
                                div()
                                    .p(px(12.0))
                                    .bg(rgb(GLASS_WELL))
                                    .border_1()
                                    .border_color(rgb(if tel.connected { 0x164431 } else { 0x1C2029 }))
                                    .rounded(px(14.0))
                                    .flex()
                                    .flex_col()
                                    .gap(px(4.0))
                                    .child(
                                        div()
                                            .text_size(px(12.5))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(if tel.connected { SIGNAL_MINT } else { GLYPH_WHITE }))
                                            .child(oled_primary),
                                    )
                                    .child(
                                        div()
                                            .text_size(px(11.0))
                                            .text_color(rgb(if muted { NOTHING_RED } else { INK_SECONDARY }))
                                            .child(oled_secondary),
                                    ),
                            )
                            // Compact Live ANC + Mode Badges
                            .child(
                                div()
                                    .flex()
                                    .flex_row()
                                    .gap(px(6.0))
                                    .child(
                                        div()
                                            .flex_1()
                                            .py(px(6.0))
                                            .bg(rgb(GLASS_WELL))
                                            .border_1()
                                            .border_color(rgb(BORDER_ETCHED))
                                            .rounded(px(10.0))
                                            .flex()
                                            .justify_center()
                                            .text_size(px(10.0))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(if self.dsp_shared.nr_db() > 0.5 {
                                                ICE_CYAN
                                            } else {
                                                INK_MUTED
                                            }))
                                            .child(if self.dsp_shared.nr_db() > 0.5 {
                                                format!("-{:.0} dB ANC", self.dsp_shared.nr_db())
                                            } else {
                                                "RAW PASS".to_string()
                                            }),
                                    )
                                    .child(
                                        div()
                                            .px(px(10.0))
                                            .py(px(6.0))
                                            .bg(rgb(GLASS_WELL))
                                            .border_1()
                                            .border_color(rgb(if tel.underruns == 0 {
                                                BORDER_ETCHED
                                            } else {
                                                TUNGSTEN_GOLD
                                            }))
                                            .rounded(px(10.0))
                                            .text_size(px(10.0))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(if tel.underruns == 0 {
                                                SIGNAL_MINT
                                            } else {
                                                TUNGSTEN_GOLD
                                            }))
                                            .child(if tel.connected {
                                                format!("{} DROP", tel.underruns)
                                            } else {
                                                "READY".to_string()
                                            }),
                                    ),
                            ),
                    ),
            )
            // === 2. NOTHING-STYLE 24-LED GLYPH METER MATRIX ===
            .child(
                div()
                    .flex()
                    .flex_col()
                    .gap(px(8.0))
                    .p(px(14.0))
                    .bg(rgb(GLASS_WELL))
                    .border_1()
                    .border_color(rgb(BORDER_ETCHED))
                    .rounded(px(18.0))
                    .child(self.render_glyph_meter(
                        "VOX",
                        self.smooth_peaks[0],
                        self.peak_holds[0],
                        self.dsp_shared.channel_peak(0),
                        tel.connected,
                        SIGNAL_MINT,
                    ))
                    .child(self.render_glyph_meter(
                        "TOP",
                        self.smooth_peaks[1],
                        self.peak_holds[1],
                        self.dsp_shared.channel_peak(1),
                        tel.connected && tel.channels >= 2,
                        ICE_CYAN,
                    ))
                    .child(self.render_glyph_meter(
                        "CAM",
                        self.smooth_peaks[2],
                        self.peak_holds[2],
                        self.dsp_shared.channel_peak(2),
                        tel.connected && tel.channels >= 3,
                        TUNGSTEN_GOLD,
                    ))
                    .child(div().h(px(1.0)).w_full().bg(rgb(0x181C24)).my(px(1.0)))
                    .child(self.render_glyph_meter(
                        "OUT",
                        self.smooth_out,
                        self.out_hold,
                        self.dsp_shared.output_peak(),
                        tel.connected && !muted,
                        SIGNAL_MINT,
                    )),
            )
            // === 3. TACTILE TITANIUM CONTROL DECK (ZERO PARAGRAPHS!) ===
            .child(
                div()
                    .flex()
                    .flex_col()
                    .gap(px(10.0))
                    .p(px(14.0))
                    .bg(linear_gradient(
                        180.0,
                        linear_color_stop(rgb(0x161920), 0.0),
                        linear_color_stop(rgb(0x0F1117), 1.0),
                    ))
                    .border_1()
                    .border_color(rgb(BORDER_ETCHED))
                    .rounded(px(18.0))
                    // Mode selector: PURE / ANC / PRO
                    .child(
                        div()
                            .flex()
                            .flex_row()
                            .gap(px(8.0))
                            .children(
                                [
                                    (VoiceCleanMode::PurePass, "PURE"),
                                    (VoiceCleanMode::MultiMicBeam, "ANC"),
                                    (VoiceCleanMode::StudioNr, "PRO"),
                                ]
                                .into_iter()
                                .map(|(mode, label)| {
                                    let active = self.settings.voice_mode == mode;
                                    div()
                                        .id(SharedString::from(format!("mode_{label}")))
                                        .flex_1()
                                        .py(px(9.0))
                                        .flex()
                                        .justify_center()
                                        .items_center()
                                        .bg(rgb(if active { SIGNAL_MINT_DARK } else { GLASS_WELL }))
                                        .border_1()
                                        .border_color(rgb(if active { SIGNAL_MINT } else { BORDER_ETCHED }))
                                        .rounded(px(12.0))
                                        .cursor_pointer()
                                        .text_size(px(11.0))
                                        .font_weight(FontWeight::BOLD)
                                        .text_color(rgb(if active { SIGNAL_MINT } else { INK_SECONDARY }))
                                        .child(label)
                                        .on_click(cx.listener(move |this, _: &ClickEvent, _, cx| {
                                            this.set_voice_mode(mode, cx);
                                        }))
                                }),
                            ),
                    )
                    // Latency pills: 8ms / 16ms / 32ms + Gain + Channel
                    .child(
                        div()
                            .flex()
                            .flex_row()
                            .gap(px(6.0))
                            .items_center()
                            .children(
                                [
                                    (LatencyPreset::Ultra8ms, "8ms"),
                                    (LatencyPreset::Low16ms, "16ms"),
                                    (LatencyPreset::Stable32ms, "32ms"),
                                ]
                                .into_iter()
                                .map(|(preset, label)| {
                                    let active = self.settings.latency_preset == preset;
                                    div()
                                        .id(SharedString::from(format!("lat_{label}")))
                                        .flex_1()
                                        .py(px(6.0))
                                        .flex()
                                        .justify_center()
                                        .bg(rgb(if active { ICE_CYAN_DARK } else { GLASS_WELL }))
                                        .border_1()
                                        .border_color(rgb(if active { ICE_CYAN } else { BORDER_ETCHED }))
                                        .rounded(px(10.0))
                                        .cursor_pointer()
                                        .text_size(px(10.0))
                                        .font_weight(FontWeight::BOLD)
                                        .text_color(rgb(if active { ICE_CYAN } else { INK_MUTED }))
                                        .child(label)
                                        .on_click(cx.listener(move |this, _: &ClickEvent, _, cx| {
                                            this.set_latency_preset(preset, cx);
                                        }))
                                }),
                            ),
                    )
                    // Gain stepper + Auto + Primary Mic 1/2/3
                    .child(
                        div()
                            .flex()
                            .flex_row()
                            .justify_between()
                            .items_center()
                            .gap(px(8.0))
                            .child(
                                div()
                                    .flex()
                                    .flex_row()
                                    .items_center()
                                    .gap(px(5.0))
                                    .child(
                                        div()
                                            .id("preamp_minus")
                                            .w(px(28.0))
                                            .h(px(28.0))
                                            .flex()
                                            .justify_center()
                                            .items_center()
                                            .bg(rgb(TITANIUM_RAISED))
                                            .border_1()
                                            .border_color(rgb(BORDER_ETCHED))
                                            .rounded(px(8.0))
                                            .cursor_pointer()
                                            .text_size(px(12.0))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(GLYPH_WHITE))
                                            .child("-")
                                            .on_click(cx.listener(|this, _: &ClickEvent, _, cx| this.adjust_preamp(-3, cx))),
                                    )
                                    .child(
                                        div()
                                            .w(px(46.0))
                                            .flex()
                                            .justify_center()
                                            .text_size(px(11.0))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(TUNGSTEN_GOLD))
                                            .child(format!("+{}dB", self.settings.preamp_db)),
                                    )
                                    .child(
                                        div()
                                            .id("preamp_plus")
                                            .w(px(28.0))
                                            .h(px(28.0))
                                            .flex()
                                            .justify_center()
                                            .items_center()
                                            .bg(rgb(TITANIUM_RAISED))
                                            .border_1()
                                            .border_color(rgb(BORDER_ETCHED))
                                            .rounded(px(8.0))
                                            .cursor_pointer()
                                            .text_size(px(12.0))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(GLYPH_WHITE))
                                            .child("+")
                                            .on_click(cx.listener(|this, _: &ClickEvent, _, cx| this.adjust_preamp(3, cx))),
                                    )
                                    .child(
                                        div()
                                            .id("auto_lvl_toggle")
                                            .px(px(10.0))
                                            .h(px(28.0))
                                            .flex()
                                            .items_center()
                                            .bg(rgb(if self.settings.auto_level { ICE_CYAN_DARK } else { GLASS_WELL }))
                                            .border_1()
                                            .border_color(rgb(if self.settings.auto_level { ICE_CYAN } else { BORDER_ETCHED }))
                                            .rounded(px(8.0))
                                            .cursor_pointer()
                                            .text_size(px(10.0))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(if self.settings.auto_level { ICE_CYAN } else { INK_MUTED }))
                                            .child("AUTO")
                                            .on_click(cx.listener(Self::toggle_auto_level)),
                                    ),
                            )
                            .child(
                                div()
                                    .flex()
                                    .flex_row()
                                    .items_center()
                                    .gap(px(4.0))
                                    .children((0..3).map(|ch| {
                                        let active = self.settings.voice_channel == ch;
                                        div()
                                            .id(SharedString::from(format!("vch_{ch}")))
                                            .w(px(28.0))
                                            .h(px(28.0))
                                            .flex()
                                            .justify_center()
                                            .items_center()
                                            .bg(rgb(if active { SIGNAL_MINT_DARK } else { GLASS_WELL }))
                                            .border_1()
                                            .border_color(rgb(if active { SIGNAL_MINT } else { BORDER_ETCHED }))
                                            .rounded(px(8.0))
                                            .cursor_pointer()
                                            .text_size(px(10.5))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(if active { SIGNAL_MINT } else { INK_MUTED }))
                                            .child(format!("{}", ch + 1))
                                            .on_click(cx.listener(move |this, _: &ClickEvent, _, cx| {
                                                this.set_voice_channel(ch, cx);
                                            }))
                                    })),
                            ),
                    ),
            )
            // === 4. COMPACT 2-SLOT OUTPUT / MONITOR DEVICE PILLS ===
            .child(
                div()
                    .flex()
                    .flex_row()
                    .gap(px(8.0))
                    .child(
                        div()
                            .id("cycle_output_btn")
                            .flex_1()
                            .px(px(12.0))
                            .py(px(10.0))
                            .bg(rgb(TITANIUM_DARK))
                            .border_1()
                            .border_color(rgb(if has_vb_cable { SIGNAL_MINT } else { TUNGSTEN_GOLD }))
                            .rounded(px(14.0))
                            .cursor_pointer()
                            .on_click(cx.listener(Self::cycle_output_device))
                            .flex()
                            .flex_col()
                            .gap(px(2.0))
                            .child(
                                div()
                                    .text_size(px(9.0))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(if has_vb_cable { SIGNAL_MINT } else { TUNGSTEN_GOLD }))
                                    .child(if has_vb_cable { "OUT · CABLE" } else { "OUT · INSTALL VB-CABLE" }),
                            )
                            .child(
                                div()
                                    .text_size(px(11.0))
                                    .font_weight(FontWeight::SEMIBOLD)
                                    .text_color(rgb(GLYPH_WHITE))
                                    .child(out_dev_short),
                            ),
                    )
                    .child(
                        div()
                            .id("cycle_monitor_btn")
                            .flex_1()
                            .px(px(12.0))
                            .py(px(10.0))
                            .bg(rgb(TITANIUM_DARK))
                            .border_1()
                            .border_color(rgb(BORDER_ETCHED))
                            .rounded(px(14.0))
                            .cursor_pointer()
                            .on_click(cx.listener(Self::cycle_monitor_device))
                            .flex()
                            .flex_col()
                            .gap(px(2.0))
                            .child(
                                div()
                                    .text_size(px(9.0))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(INK_MUTED))
                                    .child("MONITOR"),
                            )
                            .child(
                                div()
                                    .text_size(px(11.0))
                                    .text_color(rgb(INK_SECONDARY))
                                    .child(mon_dev_short),
                            ),
                    ),
            )
    }

    fn render_qr_tab(&self, cx: &mut Context<Self>) -> impl IntoElement {
        let nearby = self.discovery.discovered_phones();
        let qr_size = self.qr_matrix.len();
        let cell_px = if qr_size > 0 { (180.0 / qr_size as f32).clamp(3.0, 6.0) } else { 4.0 };
        let pulse = (((self.anim_tick as f32) * 0.08).sin() * 0.5 + 0.5).clamp(0.0, 1.0);
        let radar_alpha = (0x40 + (pulse * 180.0) as u32).min(0xFF);

        div()
            .flex()
            .flex_col()
            .gap(px(12.0))
            // QR MONOLITH
            .child(
                div()
                    .flex()
                    .flex_col()
                    .items_center()
                    .gap(px(12.0))
                    .p(px(18.0))
                    .bg(linear_gradient(
                        180.0,
                        linear_color_stop(rgb(0x161920), 0.0),
                        linear_color_stop(rgb(0x0D0F14), 1.0),
                    ))
                    .border_1()
                    .border_color(rgb(BORDER_ETCHED))
                    .rounded(px(22.0))
                    .shadow_lg()
                    .child(
                        div()
                            .p(px(10.0))
                            .bg(rgb(0xFFFFFF))
                            .rounded(px(14.0))
                            .flex()
                            .flex_col()
                            .children(self.qr_matrix.iter().map(|row| {
                                div()
                                    .flex()
                                    .flex_row()
                                    .children(row.iter().map(|&dark| {
                                        div()
                                            .w(px(cell_px))
                                            .h(px(cell_px))
                                            .bg(rgb(if dark { VOID_OBSIDIAN } else { 0xFFFFFF }))
                                    }))
                            })),
                    )
                    .child(
                        div()
                            .px(px(14.0))
                            .py(px(6.0))
                            .bg(rgb(GLASS_WELL))
                            .border_1()
                            .border_color(rgb(BORDER_ETCHED))
                            .rounded_full()
                            .text_size(px(11.0))
                            .font_weight(FontWeight::BOLD)
                            .text_color(rgb(ICE_CYAN))
                            .child(format!("{} : {}", self.discovery.local_ip(), self.settings.udp_port)),
                    ),
            )
            // NEARBY RADAR WELL
            .child(
                div()
                    .flex()
                    .flex_col()
                    .gap(px(8.0))
                    .p(px(14.0))
                    .bg(rgb(GLASS_WELL))
                    .border_1()
                    .border_color(rgb(BORDER_ETCHED))
                    .rounded(px(18.0))
                    .child(
                        div()
                            .flex()
                            .flex_row()
                            .justify_between()
                            .items_center()
                            .child(
                                div()
                                    .flex()
                                    .flex_row()
                                    .items_center()
                                    .gap(px(8.0))
                                    .child(
                                        div()
                                            .w(px(8.0))
                                            .h(px(8.0))
                                            .rounded_full()
                                            .bg(rgba((SIGNAL_MINT << 8) | radar_alpha)),
                                    )
                                    .child(
                                        div()
                                            .text_size(px(10.5))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(SIGNAL_MINT))
                                            .child("RADAR"),
                                    ),
                            )
                            .child(
                                div()
                                    .text_size(px(10.0))
                                    .text_color(rgb(INK_MUTED))
                                    .child(if nearby.is_empty() {
                                        "SCAN".to_string()
                                    } else {
                                        format!("{} FOUND", nearby.len())
                                    }),
                            ),
                    )
                    .children(nearby.into_iter().map(|phone| {
                        let is_paired = self.settings.paired_phones.iter().any(|p| p.phone_id == phone.phone_id);
                        let pid = phone.phone_id.clone();
                        let pname = phone.phone_name.clone();
                        let pip = phone.ip.clone();
                        div()
                            .flex()
                            .flex_row()
                            .justify_between()
                            .items_center()
                            .px(px(12.0))
                            .py(px(8.0))
                            .bg(rgb(TITANIUM_DARK))
                            .border_1()
                            .border_color(rgb(if is_paired { SIGNAL_MINT } else { BORDER_ETCHED }))
                            .rounded(px(12.0))
                            .child(
                                div()
                                    .flex()
                                    .flex_col()
                                    .child(
                                        div()
                                            .text_size(px(11.5))
                                            .font_weight(FontWeight::SEMIBOLD)
                                            .text_color(rgb(GLYPH_WHITE))
                                            .child(phone.phone_name),
                                    )
                                    .child(
                                        div()
                                            .text_size(px(10.0))
                                            .text_color(rgb(INK_MUTED))
                                            .child(format!("{} · {}M", phone.ip, phone.mics)),
                                    ),
                            )
                            .child(
                                div()
                                    .id(SharedString::from(format!("pair_phone_{pid}")))
                                    .px(px(12.0))
                                    .py(px(5.0))
                                    .bg(rgb(if is_paired { SIGNAL_MINT_DARK } else { ICE_CYAN_DARK }))
                                    .border_1()
                                    .border_color(rgb(if is_paired { SIGNAL_MINT } else { ICE_CYAN }))
                                    .rounded_full()
                                    .cursor_pointer()
                                    .text_size(px(10.0))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(if is_paired { SIGNAL_MINT } else { ICE_CYAN }))
                                    .child(if is_paired { "LINKED" } else { "PAIR" })
                                    .on_click(cx.listener(move |this, _: &ClickEvent, _, cx| {
                                        this.discovery.send_pair_confirm(&pip);
                                        this.settings.upsert_paired_phone(pid.clone(), pname.clone(), pip.clone());
                                        this.status_notice = Some(format!("PAIRED · {pname}"));
                                        cx.notify();
                                    })),
                            )
                    })),
            )
            // PAIRED PHONES CHIPS
            .when(!self.settings.paired_phones.is_empty(), |el| {
                el.child(
                    div()
                        .flex()
                        .flex_col()
                        .gap(px(6.0))
                        .children(self.settings.paired_phones.clone().into_iter().map(|p| {
                            let pid = p.phone_id.clone();
                            div()
                                .flex()
                                .flex_row()
                                .justify_between()
                                .items_center()
                                .px(px(12.0))
                                .py(px(7.0))
                                .bg(rgb(TITANIUM_DARK))
                                .border_1()
                                .border_color(rgb(BORDER_ETCHED))
                                .rounded(px(12.0))
                                .child(
                                    div()
                                        .text_size(px(11.0))
                                        .text_color(rgb(GLYPH_WHITE))
                                        .child(format!("{} · {}", p.phone_name, p.last_ip)),
                                )
                                .child(
                                    div()
                                        .id(SharedString::from(format!("unpair_{pid}")))
                                        .px(px(9.0))
                                        .py(px(3.0))
                                        .bg(rgb(NOTHING_RED_DARK))
                                        .rounded_full()
                                        .cursor_pointer()
                                        .text_size(px(9.5))
                                        .font_weight(FontWeight::BOLD)
                                        .text_color(rgb(NOTHING_RED))
                                        .child("×")
                                        .on_click(cx.listener(move |this, _: &ClickEvent, _, cx| {
                                            this.settings.remove_paired_phone(&pid);
                                            cx.notify();
                                        })),
                                )
                        })),
                )
            })
    }

    /// Apple / Nothing tactile sliding pill switch row (zero explanatory sentences).
    fn render_switch_row(
        &self,
        id: &'static str,
        label: &'static str,
        enabled: bool,
        on_click: impl Fn(&mut Self, &ClickEvent, &mut Window, &mut Context<Self>) + 'static,
        cx: &mut Context<Self>,
    ) -> impl IntoElement {
        div()
            .id(id)
            .flex()
            .flex_row()
            .justify_between()
            .items_center()
            .px(px(14.0))
            .py(px(12.0))
            .bg(rgb(TITANIUM_DARK))
            .border_1()
            .border_color(rgb(if enabled { 0x1D5C3F } else { BORDER_ETCHED }))
            .rounded(px(16.0))
            .cursor_pointer()
            .on_click(cx.listener(on_click))
            .child(
                div()
                    .text_size(px(12.0))
                    .font_weight(FontWeight::SEMIBOLD)
                    .text_color(rgb(GLYPH_WHITE))
                    .child(label),
            )
            // Tactile Apple/Nothing Pill Toggle Track + Glowing Thumb
            .child(
                div()
                    .w(px(44.0))
                    .h(px(24.0))
                    .p(px(3.0))
                    .rounded_full()
                    .bg(rgb(if enabled { SIGNAL_MINT_DARK } else { GLASS_WELL }))
                    .border_1()
                    .border_color(rgb(if enabled { SIGNAL_MINT } else { BORDER_ETCHED }))
                    .flex()
                    .flex_row()
                    .items_center()
                    .when(enabled, |d| d.justify_end())
                    .when(!enabled, |d| d.justify_start())
                    .child(
                        div()
                            .w(px(16.0))
                            .h(px(16.0))
                            .rounded_full()
                            .bg(rgb(if enabled { SIGNAL_MINT } else { INK_MUTED })),
                    ),
            )
    }

    fn render_sys_tab(&self, cx: &mut Context<Self>) -> impl IntoElement {
        div()
            .flex()
            .flex_col()
            .gap(px(10.0))
            .child(self.render_switch_row(
                "set_autostart",
                "START WITH WINDOWS",
                self.settings.start_with_windows,
                Self::toggle_start_with_windows,
                cx,
            ))
            .child(self.render_switch_row(
                "set_start_min",
                "START IN TRAY",
                self.settings.start_minimized,
                Self::toggle_start_minimized,
                cx,
            ))
            .child(self.render_switch_row(
                "set_close_tray",
                "CLOSE TO TRAY",
                self.settings.close_to_tray,
                Self::toggle_close_to_tray,
                cx,
            ))
            .child(self.render_switch_row(
                "set_auto_accept",
                "AUTO-ACCEPT PAIRED",
                self.settings.auto_accept_paired,
                Self::toggle_auto_accept,
                cx,
            ))
            .child(
                div()
                    .mt(px(6.0))
                    .flex()
                    .flex_row()
                    .justify_between()
                    .items_center()
                    .px(px(14.0))
                    .py(px(11.0))
                    .bg(rgb(GLASS_WELL))
                    .border_1()
                    .border_color(rgb(BORDER_ETCHED))
                    .rounded(px(14.0))
                    .child(
                        div()
                            .text_size(px(10.5))
                            .text_color(rgb(INK_SECONDARY))
                            .child(format!(
                                "{} · {}:{}",
                                self.settings.pc_name,
                                self.discovery.local_ip(),
                                self.settings.udp_port
                            )),
                    )
                    .child(
                        div()
                            .id("minimize_now_btn")
                            .px(px(12.0))
                            .py(px(5.0))
                            .bg(rgb(TITANIUM_RAISED))
                            .border_1()
                            .border_color(rgb(TITANIUM_SPECULAR))
                            .rounded_full()
                            .cursor_pointer()
                            .text_size(px(10.0))
                            .font_weight(FontWeight::BOLD)
                            .text_color(rgb(GLYPH_WHITE))
                            .child("TRAY")
                            .on_click(cx.listener(|_, _: &ClickEvent, _, _| {
                                tray::hide_main_window(WINDOW_TITLE);
                            })),
                    ),
            )
    }
}

impl Render for StudioApp {
    fn render(&mut self, _window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let tel = self.audio.telemetry();
        let muted = self.dsp_shared.is_muted();
        let breath = (((self.anim_tick as f32) * 0.08).sin() * 0.5 + 0.5).clamp(0.0, 1.0);
        let tally_alpha = (0x66 + (breath * 150.0) as u32).min(0xFF);

        let dot_rgba = if muted {
            (NOTHING_RED << 8) | tally_alpha
        } else if tel.connected {
            (NOTHING_RED << 8) | tally_alpha
        } else if tel.running {
            (SIGNAL_MINT << 8) | 0xDD
        } else {
            (INK_MUTED << 8) | 0xFF
        };

        div()
            .size_full()
            .bg(rgb(VOID_OBSIDIAN))
            .text_color(rgb(GLYPH_WHITE))
            .p(px(16.0))
            .flex()
            .flex_col()
            .gap(px(14.0))
            // === MINIMAL NOTHING × APPLE TOP BAR (EXACT TWIN OF ANDROID) ===
            .child(
                div()
                    .flex()
                    .flex_row()
                    .justify_between()
                    .items_center()
                    // Left status pill
                    .child(
                        div()
                            .px(px(12.0))
                            .py(px(7.0))
                            .bg(rgb(GLASS_WELL))
                            .border_1()
                            .border_color(rgb(if tel.connected { NOTHING_RED } else { BORDER_ETCHED }))
                            .rounded_full()
                            .flex()
                            .flex_row()
                            .items_center()
                            .gap(px(8.0))
                            .child(div().w(px(7.0)).h(px(7.0)).rounded_full().bg(rgba(dot_rgba)))
                            .child(
                                div()
                                    .text_size(px(11.5))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(GLYPH_WHITE))
                                    .child(if tel.connected { "LIVE" } else { "NOMIC" }),
                            ),
                    )
                    // Center compact segmented pill switcher: MIC · QR · SYS
                    .child(
                        div()
                            .p(px(3.0))
                            .bg(rgb(GLASS_WELL))
                            .border_1()
                            .border_color(rgb(BORDER_ETCHED))
                            .rounded_full()
                            .flex()
                            .flex_row()
                            .gap(px(4.0))
                            .children(
                                [
                                    (ActiveTab::Mic, "MIC"),
                                    (ActiveTab::Qr, "QR"),
                                    (ActiveTab::Sys, "SYS"),
                                ]
                                .into_iter()
                                .map(|(tab, label)| {
                                    let active = self.active_tab == tab;
                                    div()
                                        .id(SharedString::from(format!("tab_{label}")))
                                        .px(px(14.0))
                                        .py(px(5.0))
                                        .rounded_full()
                                        .bg(rgb(if active { GLYPH_WHITE } else { GLASS_WELL }))
                                        .cursor_pointer()
                                        .text_size(px(10.5))
                                        .font_weight(FontWeight::BOLD)
                                        .text_color(rgb(if active { VOID_OBSIDIAN } else { INK_SECONDARY }))
                                        .child(label)
                                        .on_click(cx.listener(move |this, _: &ClickEvent, _, cx| {
                                            this.active_tab = tab;
                                            cx.notify();
                                        }))
                                }),
                            ),
                    )
                    // Right tactile Engine Power Key
                    .child(
                        div()
                            .id("start_stop_btn")
                            .px(px(12.0))
                            .py(px(7.0))
                            .bg(rgb(if tel.running { SIGNAL_MINT_DARK } else { NOTHING_RED_DARK }))
                            .border_1()
                            .border_color(rgb(if tel.running { SIGNAL_MINT } else { NOTHING_RED }))
                            .rounded_full()
                            .cursor_pointer()
                            .text_size(px(10.5))
                            .font_weight(FontWeight::BOLD)
                            .text_color(rgb(if tel.running { SIGNAL_MINT } else { NOTHING_RED }))
                            .child(if tel.running { "ON" } else { "OFF" })
                            .on_click(cx.listener(Self::toggle_engine)),
                    ),
            )
            // ACTIVE BODY
            .child(match self.active_tab {
                ActiveTab::Mic => self.render_mic_tab(cx).into_any_element(),
                ActiveTab::Qr => self.render_qr_tab(cx).into_any_element(),
                ActiveTab::Sys => self.render_sys_tab(cx).into_any_element(),
            })
            // Optional transient whisper notice
            .when_some(self.status_notice.clone(), |el, notice| {
                el.child(
                    div()
                        .flex()
                        .justify_center()
                        .text_size(px(10.0))
                        .text_color(rgb(TUNGSTEN_GOLD))
                        .child(notice),
                )
            })
    }
}

fn peak_to_norm(peak: f32) -> f32 {
    if peak <= 1e-5 {
        return 0.0;
    }
    let db = 20.0 * peak.log10();
    ((db + 60.0) / 60.0).clamp(0.0, 1.0)
}

fn shorten_device_name(name: &str) -> String {
    let trimmed = name.trim();
    if trimmed.chars().count() <= 24 {
        trimmed.to_string()
    } else {
        let prefix: String = trimmed.chars().take(23).collect();
        format!("{prefix}…")
    }
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let cli_minimized = args.iter().any(|a| a == "--minimized" || a == "-m");

    tray::spawn_system_tray(WINDOW_TITLE);

    Application::new().run(move |cx: &mut App| {
        let bounds = Bounds::centered(None, size(px(500.0), px(620.0)), cx);
        let settings = AppSettings::load();
        let start_min = cli_minimized || settings.start_minimized;

        let options = WindowOptions {
            window_bounds: Some(WindowBounds::Windowed(bounds)),
            titlebar: Some(TitlebarOptions {
                title: Some(SharedString::from(WINDOW_TITLE)),
                appears_transparent: false,
                traffic_light_position: None,
            }),
            focus: !start_min,
            show: !start_min,
            is_resizable: true,
            is_movable: true,
            ..Default::default()
        };

        let close_to_tray_flag = Arc::new(AtomicBool::new(settings.close_to_tray));
        let close_flag_for_cb = close_to_tray_flag.clone();
        let _ = cx.open_window(options, |window, cx| {
            let entity = cx.new(|cx| StudioApp::new(cx, start_min, close_to_tray_flag));

            window.on_window_should_close(cx, move |_window, cx| {
                if tray::QUIT_APP_REQ.load(Ordering::Relaxed) {
                    return true;
                }
                if close_flag_for_cb.load(Ordering::Relaxed) {
                    tray::hide_main_window(WINDOW_TITLE);
                    false
                } else {
                    tray::QUIT_APP_REQ.store(true, Ordering::Relaxed);
                    cx.quit();
                    true
                }
            });

            entity
        });
    });
}
