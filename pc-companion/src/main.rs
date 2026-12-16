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
    div, prelude::*, px, rgb, size, App, Application, AsyncApp, Bounds, ClickEvent, Context,
    FontWeight, SharedString, TitlebarOptions, WeakEntity, Window, WindowBounds, WindowOptions,
};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::Duration;

const WINDOW_TITLE: &str = "NoMic NoWorries — PC Studio";

// Obsidian Hardware Console Palette
const BG_OBSIDIAN: u32 = 0x090B0E;
const BG_RACK: u32 = 0x13161C;
const BG_RAISED: u32 = 0x1A1E26;
const BORDER_LINE: u32 = 0x272D38;
const TEXT_PRIMARY: u32 = 0xEEF1F6;
const TEXT_MUTED: u32 = 0x8892A2;
const ACCENT_MINT: u32 = 0x22E58B;
const ACCENT_MINT_DARK: u32 = 0x123025;
const ACCENT_SKY: u32 = 0x38BDF8;
const ACCENT_SKY_DARK: u32 = 0x122736;
const ACCENT_AMBER: u32 = 0xFFB020;
const ACCENT_CRIMSON: u32 = 0xFF3B5C;
const ACCENT_CRIMSON_DARK: u32 = 0x36151D;

#[derive(Clone, Copy, PartialEq, Eq)]
enum ActiveTab {
    Console,
    PairQr,
    Settings,
}

struct StudioApp {
    settings: AppSettings,
    close_to_tray_flag: Arc<AtomicBool>,
    dsp_shared: Arc<DspSharedState>,
    audio: AudioEngine,
    discovery: DiscoveryService,
    qr_matrix: Vec<Vec<bool>>,
    output_devices: Vec<String>,
    active_tab: ActiveTab,
    status_notice: Option<String>,
    pending_initial_hide: bool,
}

impl StudioApp {
    fn new(cx: &mut Context<Self>, start_minimized: bool, close_to_tray_flag: Arc<AtomicBool>) -> Self {
        let mut settings = AppSettings::load();
        let output_devices = AudioEngine::list_output_devices();

        // Auto-select VB-Cable on first run if installed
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

        // Auto-start audio listener immediately so paired phones connect with ZERO clicks!
        let status_notice = match audio.start(
            settings.udp_port,
            settings.output_device.clone(),
            settings.monitor_device.clone(),
        ) {
            Ok(()) => None,
            Err(err) => Some(err),
        };

        let should_hide = start_minimized || settings.start_minimized;

        // 30 FPS foreground polling timer for live meters + tray actions + newly paired phones
        cx.spawn(async move |this: WeakEntity<Self>, cx: &mut AsyncApp| {
            loop {
                cx.background_executor()
                    .timer(Duration::from_millis(33))
                    .await;

                let keep_going = this
                    .update(cx, |view, cx| {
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
                        }

                        // Persist any phones that just paired via QR or LAN handshake
                        let newly = view.discovery.drain_newly_paired();
                        for (pid, pname, pip) in newly {
                            view.settings.upsert_paired_phone(pid, pname.clone(), pip);
                            view.status_notice = Some(format!("Paired with {pname}"));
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
            output_devices,
            active_tab: ActiveTab::Console,
            status_notice,
            pending_initial_hide: should_hide,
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
                self.status_notice = Some(if self.settings.start_with_windows {
                    "Added to Windows Startup".to_string()
                } else {
                    "Removed from Windows Startup".to_string()
                });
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

    fn render_meter_row(&self, label: &str, peak: f32, active: bool, bar_color: u32) -> impl IntoElement {
        let db = if active && peak > 1e-5 {
            20.0 * peak.log10()
        } else {
            -60.0
        };
        let norm = if active {
            ((db + 60.0) / 60.0).clamp(0.0, 1.0)
        } else {
            0.0
        };
        let db_text = if !active {
            "OFF".to_string()
        } else if db <= -59.5 {
            "-∞ dB".to_string()
        } else {
            format!("{db:.1} dB")
        };

        div()
            .flex()
            .flex_row()
            .items_center()
            .gap(px(10.0))
            .child(
                div()
                    .w(px(96.0))
                    .text_size(px(11.0))
                    .font_weight(FontWeight::SEMIBOLD)
                    .text_color(rgb(if active { TEXT_PRIMARY } else { TEXT_MUTED }))
                    .child(label.to_string()),
            )
            .child(
                div()
                    .flex_1()
                    .h(px(9.0))
                    .bg(rgb(0x0B0E13))
                    .rounded(px(4.0))
                    .overflow_hidden()
                    .child(
                        div()
                            .h(px(9.0))
                            .w(px(norm * 310.0))
                            .bg(rgb(bar_color))
                            .rounded(px(4.0)),
                    ),
            )
            .child(
                div()
                    .w(px(56.0))
                    .text_size(px(11.0))
                    .text_color(rgb(if active { bar_color } else { TEXT_MUTED }))
                    .child(db_text),
            )
    }

    fn render_console_tab(&self, cx: &mut Context<Self>) -> impl IntoElement {
        let tel = self.audio.telemetry();
        let has_vb_cable = AudioEngine::find_vb_cable_device(&self.output_devices).is_some();
        let out_dev_label = self
            .settings
            .output_device
            .clone()
            .unwrap_or_else(|| "System Default".to_string());
        let mon_dev_label = self
            .settings
            .monitor_device
            .clone()
            .unwrap_or_else(|| "Off (No headphone monitoring)".to_string());

        let out_peak = if tel.connected { self.dsp_shared.output_peak() } else { 0.0 };
        let out_color = if self.dsp_shared.clip_detected() {
            ACCENT_CRIMSON
        } else if out_peak > 0.85 {
            ACCENT_AMBER
        } else {
            ACCENT_MINT
        };

        let specs = if tel.connected {
            format!(
                "{} · {}CH · {}kHz · {} · {:.1}ms buf ({} drops)",
                tel.protocol,
                tel.channels,
                tel.sample_rate / 1000,
                tel.format_label,
                tel.buffer_ms,
                tel.underruns
            )
        } else {
            format!("LAN {} :{} · AUTO-DISCOVERY ACTIVE", self.discovery.local_ip(), self.settings.udp_port)
        };

        div()
            .flex()
            .flex_col()
            .gap(px(12.0))
            // CARD 1: MULTI-MIC METERS
            .child(
                div()
                    .flex()
                    .flex_col()
                    .gap(px(8.0))
                    .p(px(14.0))
                    .bg(rgb(BG_RACK))
                    .border_1()
                    .border_color(rgb(BORDER_LINE))
                    .rounded(px(12.0))
                    .child(
                        div()
                            .flex()
                            .flex_row()
                            .justify_between()
                            .items_center()
                            .child(
                                div()
                                    .text_size(px(10.5))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(TEXT_MUTED))
                                    .child("LIVE MULTI-MIC CONSOLE"),
                            )
                            .child(
                                div()
                                    .text_size(px(10.5))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(ACCENT_SKY))
                                    .child(specs),
                            ),
                    )
                    .child(self.render_meter_row(
                        "CH1 VOICE",
                        self.dsp_shared.channel_peak(0),
                        tel.connected,
                        ACCENT_MINT,
                    ))
                    .child(self.render_meter_row(
                        "CH2 TOP REF",
                        self.dsp_shared.channel_peak(1),
                        tel.connected && tel.channels >= 2,
                        ACCENT_SKY,
                    ))
                    .child(self.render_meter_row(
                        "CH3 REAR CAM",
                        self.dsp_shared.channel_peak(2),
                        tel.connected && tel.channels >= 3,
                        ACCENT_AMBER,
                    ))
                    .child(
                        div()
                            .h(px(1.0))
                            .w_full()
                            .bg(rgb(0x232934))
                            .my(px(2.0)),
                    )
                    .child(self.render_meter_row(
                        "STUDIO OUT",
                        out_peak,
                        tel.connected,
                        out_color,
                    )),
            )
            // CARD 2: VOICE EXTRACTION MODE (PURE PASS / MULTI-MIC BEAM / STUDIO NR)
            .child(
                div()
                    .flex()
                    .flex_col()
                    .gap(px(10.0))
                    .p(px(14.0))
                    .bg(rgb(BG_RACK))
                    .border_1()
                    .border_color(rgb(BORDER_LINE))
                    .rounded(px(12.0))
                    .child(
                        div()
                            .flex()
                            .flex_row()
                            .justify_between()
                            .items_center()
                            .child(
                                div()
                                    .text_size(px(10.5))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(TEXT_MUTED))
                                    .child("VOICE EXTRACTION ENGINE"),
                            )
                            .child(
                                div()
                                    .text_size(px(10.5))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(ACCENT_MINT))
                                    .child(if self.dsp_shared.nr_db() > 0.4 {
                                        format!("-{:.1} dB AMBIENT", self.dsp_shared.nr_db())
                                    } else {
                                        "ZERO ARTIFACT".to_string()
                                    }),
                            ),
                    )
                    .child(
                        div()
                            .flex()
                            .flex_row()
                            .gap(px(8.0))
                            .children(
                                [
                                    VoiceCleanMode::PurePass,
                                    VoiceCleanMode::MultiMicBeam,
                                    VoiceCleanMode::StudioNr,
                                ]
                                .into_iter()
                                .map(|mode| {
                                    let active = self.settings.voice_mode == mode;
                                    div()
                                        .id(SharedString::from(format!("mode_{}", mode.label())))
                                        .flex_1()
                                        .py(px(8.0))
                                        .flex()
                                        .justify_center()
                                        .items_center()
                                        .bg(rgb(if active { ACCENT_MINT_DARK } else { BG_RAISED }))
                                        .border_1()
                                        .border_color(rgb(if active { ACCENT_MINT } else { BORDER_LINE }))
                                        .rounded(px(8.0))
                                        .cursor_pointer()
                                        .text_size(px(11.0))
                                        .font_weight(FontWeight::BOLD)
                                        .text_color(rgb(if active { ACCENT_MINT } else { TEXT_MUTED }))
                                        .child(mode.label())
                                        .on_click(cx.listener(move |this, _: &ClickEvent, _, cx| {
                                            this.set_voice_mode(mode, cx);
                                        }))
                                }),
                            ),
                    )
                    .child(
                        div()
                            .text_size(px(11.0))
                            .text_color(rgb(TEXT_MUTED))
                            .child(self.settings.voice_mode.subtitle()),
                    )
                    // LATENCY JITTER BUFFER PRESET + PREAMP + VOICE CH
                    .child(
                        div()
                            .flex()
                            .flex_row()
                            .gap(px(8.0))
                            .children(
                                [
                                    LatencyPreset::Ultra8ms,
                                    LatencyPreset::Low16ms,
                                    LatencyPreset::Stable32ms,
                                ]
                                .into_iter()
                                .map(|preset| {
                                    let active = self.settings.latency_preset == preset;
                                    div()
                                        .id(SharedString::from(format!("lat_{}", preset.label())))
                                        .flex_1()
                                        .py(px(6.0))
                                        .flex()
                                        .justify_center()
                                        .items_center()
                                        .bg(rgb(if active { ACCENT_SKY_DARK } else { BG_RAISED }))
                                        .border_1()
                                        .border_color(rgb(if active { ACCENT_SKY } else { BORDER_LINE }))
                                        .rounded(px(7.0))
                                        .cursor_pointer()
                                        .text_size(px(10.5))
                                        .font_weight(FontWeight::BOLD)
                                        .text_color(rgb(if active { ACCENT_SKY } else { TEXT_MUTED }))
                                        .child(preset.label())
                                        .on_click(cx.listener(move |this, _: &ClickEvent, _, cx| {
                                            this.set_latency_preset(preset, cx);
                                        }))
                                }),
                            ),
                    )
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
                                    .gap(px(6.0))
                                    .child(
                                        div()
                                            .text_size(px(10.5))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(TEXT_MUTED))
                                            .child("PREAMP"),
                                    )
                                    .child(
                                        div()
                                            .id("preamp_minus")
                                            .px(px(10.0))
                                            .py(px(5.0))
                                            .bg(rgb(BG_RAISED))
                                            .border_1()
                                            .border_color(rgb(BORDER_LINE))
                                            .rounded(px(6.0))
                                            .cursor_pointer()
                                            .text_size(px(12.0))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(TEXT_PRIMARY))
                                            .child("-")
                                            .on_click(cx.listener(|this, _: &ClickEvent, _, cx| this.adjust_preamp(-3, cx))),
                                    )
                                    .child(
                                        div()
                                            .w(px(52.0))
                                            .flex()
                                            .justify_center()
                                            .text_size(px(11.5))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(ACCENT_AMBER))
                                            .child(format!("+{} dB", self.settings.preamp_db)),
                                    )
                                    .child(
                                        div()
                                            .id("preamp_plus")
                                            .px(px(10.0))
                                            .py(px(5.0))
                                            .bg(rgb(BG_RAISED))
                                            .border_1()
                                            .border_color(rgb(BORDER_LINE))
                                            .rounded(px(6.0))
                                            .cursor_pointer()
                                            .text_size(px(12.0))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(TEXT_PRIMARY))
                                            .child("+")
                                            .on_click(cx.listener(|this, _: &ClickEvent, _, cx| this.adjust_preamp(3, cx))),
                                    )
                                    .child(
                                        div()
                                            .id("auto_lvl_toggle")
                                            .px(px(10.0))
                                            .py(px(5.0))
                                            .bg(rgb(if self.settings.auto_level { ACCENT_SKY_DARK } else { BG_RAISED }))
                                            .border_1()
                                            .border_color(rgb(if self.settings.auto_level { ACCENT_SKY } else { BORDER_LINE }))
                                            .rounded(px(6.0))
                                            .cursor_pointer()
                                            .text_size(px(10.5))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(if self.settings.auto_level { ACCENT_SKY } else { TEXT_MUTED }))
                                            .child("AUTO LVL")
                                            .on_click(cx.listener(Self::toggle_auto_level)),
                                    ),
                            )
                            .child(
                                div()
                                    .flex()
                                    .flex_row()
                                    .items_center()
                                    .gap(px(4.0))
                                    .child(
                                        div()
                                            .text_size(px(10.0))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(TEXT_MUTED))
                                            .mr(px(4.0))
                                            .child("CH"),
                                    )
                                    .children((0..4).map(|ch| {
                                        let active = self.settings.voice_channel == ch;
                                        div()
                                            .id(SharedString::from(format!("vch_{ch}")))
                                            .w(px(26.0))
                                            .py(px(5.0))
                                            .flex()
                                            .justify_center()
                                            .bg(rgb(if active { ACCENT_MINT_DARK } else { BG_RAISED }))
                                            .border_1()
                                            .border_color(rgb(if active { ACCENT_MINT } else { BORDER_LINE }))
                                            .rounded(px(6.0))
                                            .cursor_pointer()
                                            .text_size(px(10.5))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(if active { ACCENT_MINT } else { TEXT_MUTED }))
                                            .child(format!("{}", ch + 1))
                                            .on_click(cx.listener(move |this, _: &ClickEvent, _, cx| {
                                                this.set_voice_channel(ch, cx);
                                            }))
                                    })),
                            ),
                    ),
            )
            // CARD 3: VIRTUAL MIC ROUTING (VB-CABLE -> NVIDIA BROADCAST / DISCORD)
            .child(
                div()
                    .flex()
                    .flex_col()
                    .gap(px(8.0))
                    .p(px(14.0))
                    .bg(rgb(BG_RACK))
                    .border_1()
                    .border_color(rgb(BORDER_LINE))
                    .rounded(px(12.0))
                    .child(
                        div()
                            .text_size(px(10.5))
                            .font_weight(FontWeight::BOLD)
                            .text_color(rgb(TEXT_MUTED))
                            .child("WINDOWS AUDIO ROUTING (CLICK TO CYCLE DEVICE)"),
                    )
                    .child(
                        div()
                            .id("cycle_output_btn")
                            .flex()
                            .flex_row()
                            .justify_between()
                            .items_center()
                            .px(px(12.0))
                            .py(px(9.0))
                            .bg(rgb(BG_RAISED))
                            .border_1()
                            .border_color(rgb(if has_vb_cable { ACCENT_MINT } else { BORDER_LINE }))
                            .rounded(px(8.0))
                            .cursor_pointer()
                            .on_click(cx.listener(Self::cycle_output_device))
                            .child(
                                div()
                                    .flex()
                                    .flex_col()
                                    .child(
                                        div()
                                            .text_size(px(9.5))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(TEXT_MUTED))
                                            .child("VIRTUAL MIC OUTPUT -> PICK 'CABLE Input' FOR NVIDIA BROADCAST / DISCORD"),
                                    )
                                    .child(
                                        div()
                                            .text_size(px(12.0))
                                            .font_weight(FontWeight::SEMIBOLD)
                                            .text_color(rgb(TEXT_PRIMARY))
                                            .child(out_dev_label),
                                    ),
                            )
                            .child(
                                div()
                                    .text_size(px(10.5))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(ACCENT_SKY))
                                    .child("SWITCH"),
                            ),
                    )
                    .child(
                        div()
                            .id("cycle_monitor_btn")
                            .flex()
                            .flex_row()
                            .justify_between()
                            .items_center()
                            .px(px(12.0))
                            .py(px(8.0))
                            .bg(rgb(BG_RAISED))
                            .border_1()
                            .border_color(rgb(BORDER_LINE))
                            .rounded(px(8.0))
                            .cursor_pointer()
                            .on_click(cx.listener(Self::cycle_monitor_device))
                            .child(
                                div()
                                    .flex()
                                    .flex_col()
                                    .child(
                                        div()
                                            .text_size(px(9.5))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(TEXT_MUTED))
                                            .child("HEADPHONE MONITOR (OPTIONAL)"),
                                    )
                                    .child(
                                        div()
                                            .text_size(px(11.5))
                                            .text_color(rgb(TEXT_MUTED))
                                            .child(mon_dev_label),
                                    ),
                            )
                            .child(
                                div()
                                    .text_size(px(10.5))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(TEXT_MUTED))
                                    .child("SWITCH"),
                            ),
                    )
                    .when(!has_vb_cable, |el| {
                        el.child(
                            div()
                                .text_size(px(10.5))
                                .text_color(rgb(ACCENT_AMBER))
                                .child("Tip: Install free VB-Cable (vb-audio.com/Cable) so NVIDIA Broadcast & Discord see 'CABLE Output' as your mic."),
                        )
                    }),
            )
    }

    fn render_pair_qr_tab(&self, cx: &mut Context<Self>) -> impl IntoElement {
        let nearby = self.discovery.discovered_phones();
        let qr_size = self.qr_matrix.len();
        let cell_px = if qr_size > 0 { (186.0 / qr_size as f32).clamp(3.0, 6.0) } else { 4.0 };

        div()
            .flex()
            .flex_col()
            .gap(px(12.0))
            // QR CODE PAIRING CARD (GPU-rendered vector matrix!)
            .child(
                div()
                    .flex()
                    .flex_row()
                    .gap(px(16.0))
                    .items_center()
                    .p(px(14.0))
                    .bg(rgb(BG_RACK))
                    .border_1()
                    .border_color(rgb(BORDER_LINE))
                    .rounded(px(12.0))
                    .child(
                        // White quiet-zone frame around crisp black QR pixels
                        div()
                            .p(px(10.0))
                            .bg(rgb(0xFFFFFF))
                            .rounded(px(10.0))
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
                                            .bg(rgb(if dark { 0x090B0E } else { 0xFFFFFF }))
                                    }))
                            })),
                    )
                    .child(
                        div()
                            .flex_1()
                            .flex()
                            .flex_col()
                            .gap(px(6.0))
                            .child(
                                div()
                                    .text_size(px(13.0))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(ACCENT_MINT))
                                    .child("1-SECOND QR PAIR"),
                            )
                            .child(
                                div()
                                    .text_size(px(11.5))
                                    .text_color(rgb(TEXT_PRIMARY))
                                    .child("Open NoMic NoWorries on Android -> PC Link -> tap SCAN QR."),
                            )
                            .child(
                                div()
                                    .text_size(px(11.0))
                                    .text_color(rgb(TEXT_MUTED))
                                    .child("Or do nothing: phones on the same Wi-Fi auto-detect this PC automatically."),
                            )
                            .child(
                                div()
                                    .mt(px(4.0))
                                    .px(px(10.0))
                                    .py(px(6.0))
                                    .bg(rgb(BG_RAISED))
                                    .rounded(px(7.0))
                                    .text_size(px(11.5))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(ACCENT_SKY))
                                    .child(format!("{} : {}", self.discovery.local_ip(), self.settings.udp_port)),
                            ),
                    ),
            )
            // AUTO-DETECTED PHONES ON WI-FI
            .child(
                div()
                    .flex()
                    .flex_col()
                    .gap(px(8.0))
                    .p(px(14.0))
                    .bg(rgb(BG_RACK))
                    .border_1()
                    .border_color(rgb(BORDER_LINE))
                    .rounded(px(12.0))
                    .child(
                        div()
                            .flex()
                            .flex_row()
                            .justify_between()
                            .child(
                                div()
                                    .text_size(px(10.5))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(ACCENT_MINT))
                                    .child("AUTO-DETECTED PHONES ON WI-FI"),
                            )
                            .child(
                                div()
                                    .text_size(px(10.5))
                                    .text_color(rgb(TEXT_MUTED))
                                    .child(if nearby.is_empty() {
                                        "SCANNING...".to_string()
                                    } else {
                                        format!("{} ONLINE", nearby.len())
                                    }),
                            ),
                    )
                    .when(nearby.is_empty(), |el| {
                        el.child(
                            div()
                                .text_size(px(11.0))
                                .text_color(rgb(TEXT_MUTED))
                                .child("Open NoMic NoWorries on your phone (same Wi-Fi) — it appears here automatically."),
                        )
                    })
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
                            .bg(rgb(BG_RAISED))
                            .border_1()
                            .border_color(rgb(if is_paired { ACCENT_MINT } else { BORDER_LINE }))
                            .rounded(px(8.0))
                            .child(
                                div()
                                    .flex()
                                    .flex_col()
                                    .child(
                                        div()
                                            .text_size(px(12.0))
                                            .font_weight(FontWeight::SEMIBOLD)
                                            .text_color(rgb(TEXT_PRIMARY))
                                            .child(phone.phone_name),
                                    )
                                    .child(
                                        div()
                                            .text_size(px(10.5))
                                            .text_color(rgb(TEXT_MUTED))
                                            .child(format!("{} · {} mics detected", phone.ip, phone.mics)),
                                    ),
                            )
                            .child(
                                div()
                                    .id(SharedString::from(format!("pair_phone_{pid}")))
                                    .px(px(12.0))
                                    .py(px(6.0))
                                    .bg(rgb(if is_paired { ACCENT_MINT_DARK } else { ACCENT_SKY_DARK }))
                                    .border_1()
                                    .border_color(rgb(if is_paired { ACCENT_MINT } else { ACCENT_SKY }))
                                    .rounded(px(7.0))
                                    .cursor_pointer()
                                    .text_size(px(10.5))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(if is_paired { ACCENT_MINT } else { ACCENT_SKY }))
                                    .child(if is_paired { "PAIRED" } else { "PAIR NOW" })
                                    .on_click(cx.listener(move |this, _: &ClickEvent, _, cx| {
                                        this.discovery.send_pair_confirm(&pip);
                                        this.settings.upsert_paired_phone(pid.clone(), pname.clone(), pip.clone());
                                        this.status_notice = Some(format!("Paired with {pname}"));
                                        cx.notify();
                                    })),
                            )
                    })),
            )
            // PAIRED PHONES LIST
            .child(
                div()
                    .flex()
                    .flex_col()
                    .gap(px(8.0))
                    .p(px(14.0))
                    .bg(rgb(BG_RACK))
                    .border_1()
                    .border_color(rgb(BORDER_LINE))
                    .rounded(px(12.0))
                    .child(
                        div()
                            .text_size(px(10.5))
                            .font_weight(FontWeight::BOLD)
                            .text_color(rgb(TEXT_MUTED))
                            .child("PAIRED PHONES (AUTO-CONNECT ENABLED)"),
                    )
                    .when(self.settings.paired_phones.is_empty(), |el| {
                        el.child(
                            div()
                                .text_size(px(11.0))
                                .text_color(rgb(TEXT_MUTED))
                                .child("No paired phones yet. Scan the QR code above or click PAIR NOW."),
                        )
                    })
                    .children(self.settings.paired_phones.clone().into_iter().map(|p| {
                        let pid = p.phone_id.clone();
                        div()
                            .flex()
                            .flex_row()
                            .justify_between()
                            .items_center()
                            .px(px(12.0))
                            .py(px(7.0))
                            .bg(rgb(BG_RAISED))
                            .rounded(px(8.0))
                            .child(
                                div()
                                    .text_size(px(11.5))
                                    .text_color(rgb(TEXT_PRIMARY))
                                    .child(format!("{}  ({})", p.phone_name, p.last_ip)),
                            )
                            .child(
                                div()
                                    .id(SharedString::from(format!("unpair_{pid}")))
                                    .px(px(10.0))
                                    .py(px(4.0))
                                    .bg(rgb(ACCENT_CRIMSON_DARK))
                                    .rounded(px(6.0))
                                    .cursor_pointer()
                                    .text_size(px(10.0))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(ACCENT_CRIMSON))
                                    .child("REMOVE")
                                    .on_click(cx.listener(move |this, _: &ClickEvent, _, cx| {
                                        this.settings.remove_paired_phone(&pid);
                                        cx.notify();
                                    })),
                            )
                    })),
            )
    }

    fn render_setting_row(
        &self,
        id: &'static str,
        title: &'static str,
        subtitle: &'static str,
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
            .p(px(12.0))
            .bg(rgb(BG_RAISED))
            .border_1()
            .border_color(rgb(if enabled { ACCENT_MINT } else { BORDER_LINE }))
            .rounded(px(10.0))
            .cursor_pointer()
            .on_click(cx.listener(on_click))
            .child(
                div()
                    .flex()
                    .flex_col()
                    .gap(px(2.0))
                    .child(
                        div()
                            .text_size(px(12.5))
                            .font_weight(FontWeight::SEMIBOLD)
                            .text_color(rgb(TEXT_PRIMARY))
                            .child(title),
                    )
                    .child(
                        div()
                            .text_size(px(10.5))
                            .text_color(rgb(TEXT_MUTED))
                            .child(subtitle),
                    ),
            )
            .child(
                div()
                    .px(px(12.0))
                    .py(px(5.0))
                    .bg(rgb(if enabled { ACCENT_MINT_DARK } else { BG_OBSIDIAN }))
                    .border_1()
                    .border_color(rgb(if enabled { ACCENT_MINT } else { BORDER_LINE }))
                    .rounded(px(7.0))
                    .text_size(px(10.5))
                    .font_weight(FontWeight::BOLD)
                    .text_color(rgb(if enabled { ACCENT_MINT } else { TEXT_MUTED }))
                    .child(if enabled { "ON" } else { "OFF" }),
            )
    }

    fn render_settings_tab(&self, cx: &mut Context<Self>) -> impl IntoElement {
        div()
            .flex()
            .flex_col()
            .gap(px(10.0))
            .p(px(14.0))
            .bg(rgb(BG_RACK))
            .border_1()
            .border_color(rgb(BORDER_LINE))
            .rounded(px(12.0))
            .child(
                div()
                    .text_size(px(10.5))
                    .font_weight(FontWeight::BOLD)
                    .text_color(rgb(TEXT_MUTED))
                    .child("WINDOWS STARTUP & STATUS BAR (SYSTEM TRAY)"),
            )
            .child(self.render_setting_row(
                "set_autostart",
                "Start with Windows",
                "Automatically launch NoMic NoWorries PC Studio when you sign into Windows",
                self.settings.start_with_windows,
                Self::toggle_start_with_windows,
                cx,
            ))
            .child(self.render_setting_row(
                "set_start_min",
                "Start Minimized in Status Bar",
                "Launch silently in the Windows system tray ready for auto-connecting phones",
                self.settings.start_minimized,
                Self::toggle_start_minimized,
                cx,
            ))
            .child(self.render_setting_row(
                "set_close_tray",
                "Close Window to Status Bar (Tray)",
                "Clicking X hides the window to the tray instead of cutting off your mic",
                self.settings.close_to_tray,
                Self::toggle_close_to_tray,
                cx,
            ))
            .child(self.render_setting_row(
                "set_auto_accept",
                "Auto-Accept Paired Phones",
                "Instantly pair and connect recognized Android devices on your home Wi-Fi",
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
                    .p(px(10.0))
                    .bg(rgb(BG_OBSIDIAN))
                    .rounded(px(8.0))
                    .child(
                        div()
                            .text_size(px(11.0))
                            .text_color(rgb(TEXT_MUTED))
                            .child(format!(
                                "PC: {}  ·  IP: {}  ·  UDP :{} / :{}",
                                self.settings.pc_name,
                                self.discovery.local_ip(),
                                self.settings.udp_port,
                                discovery::DISCOVERY_PORT
                            )),
                    )
                    .child(
                        div()
                            .id("minimize_now_btn")
                            .px(px(10.0))
                            .py(px(5.0))
                            .bg(rgb(BG_RAISED))
                            .border_1()
                            .border_color(rgb(BORDER_LINE))
                            .rounded(px(6.0))
                            .cursor_pointer()
                            .text_size(px(10.5))
                            .font_weight(FontWeight::BOLD)
                            .text_color(rgb(ACCENT_SKY))
                            .child("HIDE TO TRAY")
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

        let dot_color = if muted {
            ACCENT_CRIMSON
        } else if tel.connected {
            ACCENT_MINT
        } else if tel.running {
            ACCENT_AMBER
        } else {
            0x4B5563
        };

        let subtitle = if let Some(ref notice) = self.status_notice {
            notice.clone()
        } else if muted {
            "MUTED · Click UNMUTE or tray menu to resume".to_string()
        } else if tel.connected {
            format!("LIVE FROM {} ({}) · HEARTBEAT ACTIVE", tel.phone_name, tel.phone_ip)
        } else if tel.running {
            format!("READY ON {} :{} · Open app on phone to auto-connect", self.discovery.local_ip(), self.settings.udp_port)
        } else {
            "ENGINE STOPPED · Click START to listen".to_string()
        };

        div()
            .size_full()
            .bg(rgb(BG_OBSIDIAN))
            .text_color(rgb(TEXT_PRIMARY))
            .p(px(18.0))
            .flex()
            .flex_col()
            .gap(px(14.0))
            // HEADER BAR
            .child(
                div()
                    .flex()
                    .flex_row()
                    .justify_between()
                    .items_center()
                    .child(
                        div()
                            .flex()
                            .flex_col()
                            .gap(px(3.0))
                            .child(
                                div()
                                    .flex()
                                    .flex_row()
                                    .items_center()
                                    .gap(px(8.0))
                                    .child(div().w(px(10.0)).h(px(10.0)).rounded_full().bg(rgb(dot_color)))
                                    .child(
                                        div()
                                            .text_size(px(16.0))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(TEXT_PRIMARY))
                                            .child("NOMIC NOWORRIES"),
                                    )
                                    .child(
                                        div()
                                            .px(px(7.0))
                                            .py(px(2.0))
                                            .bg(rgb(ACCENT_SKY_DARK))
                                            .border_1()
                                            .border_color(rgb(ACCENT_SKY))
                                            .rounded(px(5.0))
                                            .text_size(px(9.5))
                                            .font_weight(FontWeight::BOLD)
                                            .text_color(rgb(ACCENT_SKY))
                                            .child("RUST GPUI"),
                                    ),
                            )
                            .child(
                                div()
                                    .text_size(px(11.0))
                                    .text_color(rgb(TEXT_MUTED))
                                    .child(subtitle),
                            ),
                    )
                    .child(
                        div()
                            .flex()
                            .flex_row()
                            .gap(px(8.0))
                            .child(
                                div()
                                    .id("mute_btn")
                                    .px(px(12.0))
                                    .py(px(8.0))
                                    .bg(rgb(if muted { ACCENT_CRIMSON_DARK } else { BG_RAISED }))
                                    .border_1()
                                    .border_color(rgb(if muted { ACCENT_CRIMSON } else { BORDER_LINE }))
                                    .rounded(px(8.0))
                                    .cursor_pointer()
                                    .text_size(px(11.0))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(if muted { ACCENT_CRIMSON } else { TEXT_PRIMARY }))
                                    .child(if muted { "UNMUTE" } else { "MUTE" })
                                    .on_click(cx.listener(Self::toggle_mute)),
                            )
                            .child(
                                div()
                                    .id("start_stop_btn")
                                    .px(px(14.0))
                                    .py(px(8.0))
                                    .bg(rgb(if tel.running { ACCENT_CRIMSON_DARK } else { ACCENT_MINT_DARK }))
                                    .border_1()
                                    .border_color(rgb(if tel.running { ACCENT_CRIMSON } else { ACCENT_MINT }))
                                    .rounded(px(8.0))
                                    .cursor_pointer()
                                    .text_size(px(11.0))
                                    .font_weight(FontWeight::BOLD)
                                    .text_color(rgb(if tel.running { ACCENT_CRIMSON } else { ACCENT_MINT }))
                                    .child(if tel.running { "STOP" } else { "START" })
                                    .on_click(cx.listener(Self::toggle_engine)),
                            ),
                    ),
            )
            // NAVIGATION SEGMENT TABS
            .child(
                div()
                    .flex()
                    .flex_row()
                    .gap(px(8.0))
                    .children(
                        [
                            (ActiveTab::Console, "STUDIO CONSOLE"),
                            (ActiveTab::PairQr, "PAIR / QR CODE"),
                            (ActiveTab::Settings, "STARTUP & TRAY"),
                        ]
                        .into_iter()
                        .map(|(tab, label)| {
                            let active = self.active_tab == tab;
                            div()
                                .id(SharedString::from(format!("tab_{label}")))
                                .flex_1()
                                .py(px(8.0))
                                .flex()
                                .justify_center()
                                .items_center()
                                .bg(rgb(if active { BG_RAISED } else { BG_RACK }))
                                .border_1()
                                .border_color(rgb(if active { ACCENT_MINT } else { BORDER_LINE }))
                                .rounded(px(8.0))
                                .cursor_pointer()
                                .text_size(px(11.0))
                                .font_weight(FontWeight::BOLD)
                                .text_color(rgb(if active { ACCENT_MINT } else { TEXT_MUTED }))
                                .child(label)
                                .on_click(cx.listener(move |this, _: &ClickEvent, _, cx| {
                                    this.active_tab = tab;
                                    cx.notify();
                                }))
                        }),
                    ),
            )
            // ACTIVE TAB BODY
            .child(match self.active_tab {
                ActiveTab::Console => self.render_console_tab(cx).into_any_element(),
                ActiveTab::PairQr => self.render_pair_qr_tab(cx).into_any_element(),
                ActiveTab::Settings => self.render_settings_tab(cx).into_any_element(),
            })
    }
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let cli_minimized = args.iter().any(|a| a == "--minimized" || a == "-m");

    // Spawn native Windows system tray icon + menu immediately
    tray::spawn_system_tray(WINDOW_TITLE);

    Application::new().run(move |cx: &mut App| {
        let bounds = Bounds::centered(None, size(px(580.0), px(710.0)), cx);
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
