<div align="center">

# NoMic NoWorries

### Your phone is already a studio microphone. Use it on your PC.

**Zero clutter. Zero IP typing. Native Rust + GPUI Windows app built for NVIDIA Broadcast & Discord.**

<br />

[Download APK & Windows App](../../releases/latest) · [Quick Start](#ready-in-30-seconds) · [Connection Modes](#4-ways-to-connect) · [FAQ](#questions-answered)

</div>

---

## Why buy a $150 desk mic?

You already carry up to four high-grade microphones in your pocket — bottom voice mic, top ambient mic, and rear camera mic. **NoMic NoWorries** turns your Android phone into a crystal-clear, ultra-low-latency microphone for your Windows PC — engineered from the ground up to feed ultra-clean audio straight into **NVIDIA Broadcast**, **Discord**, **Zoom**, and **OBS**.

No ads. No accounts. No subscriptions. Everything stays privately on your home Wi-Fi.

<br />

| | What you get |
| :--- | :--- |
| **Auto-Detect & 1-Second QR Pair** | Your phone and Windows PC automatically discover each other on Wi-Fi — or just point your phone at the QR code on your PC screen. |
| **Auto-Connect Paired Devices** | Pair once and forget it. Even if your Wi-Fi IP changes, your phone finds your PC and reconnects automatically. |
| **Blazing-Fast Rust + GPUI PC App** | Rewritten in native Rust with GPU-accelerated rendering, adaptive clock-drift jitter smoothing *(zero clicks over multi-hour sessions)*, **Start with Windows**, and **Start Minimized in System Tray**. |
| **Pure Voice for NVIDIA Broadcast & Discord** | Choose **PURE PASS** for zero-artifact raw voice, or **MULTI-MIC BEAM** to use your phone's extra mics to reject room noise *before* NVIDIA Broadcast or Discord Krisp even runs. |
| **Loud, Clean RAW Audio** | 32-bit float capture with automatic **+24 dB preamp**, dynamic multi-mic detection, and smart mic position routing. |
| **Smart Auto-Shutdown** | Forgot to turn it off? Automatically shuts down after **30 minutes** with no PC connected *(adjustable to 15m, 30m, 60m, or Off)*. |

---

## Ready in 30 seconds

1. **Install on your phone**
   Download `NoMicNoWorries.apk` from [**Releases**](../../releases/latest), tap to install, and allow **Microphone** permission.

2. **Launch the Windows Studio App**
   Download and double-click `NoMicNoWorries-PC.exe` from [**Releases**](../../releases/latest). *(Install free [VB-Cable](https://vb-audio.com/Cable/) once so NVIDIA Broadcast, Discord, and games see **CABLE Output** as your microphone.)*

3. **Pair once — auto-connect forever**
   Tap the **Link icon** on your phone: your PC appears automatically under **Nearby PCs** (or tap **SCAN QR** and point at the **PAIR / QR CODE** tab on your PC). Done — next time you open the app, it connects by itself.

---

## Built to feed NVIDIA Broadcast & Discord

Most wireless mic apps add heavy, robotic audio filters that confuse AI noise cancellers. **NoMic NoWorries** gives you three studio-grade modes inside the Rust Windows app:

- **`PURE PASS` *(Default — Best for NVIDIA Broadcast & Discord Krisp)*** — Zero spectral artifacts, zero phase distortion. Pure 32-bit float audio with a gentle 65 Hz rumble cut and true-peak protection so NVIDIA Broadcast / Discord gets the cleanest possible voice signal.
- **`MULTI-MIC BEAM`** — Uses your phone's 2nd (Top) and 3rd (Rear Camera) microphones for phase-safe spatial voice focus, trimming room fan and keyboard bleed *before* your PC noise canceller runs.
- **`STUDIO NR`** — Full built-in multi-mic STFT noise cancellation for apps that don't have their own noise suppressor.

---

## 4 ways to connect

Turn the dial at the bottom of the mic on your phone to switch modes anytime:

1. **`RMIC` *(Recommended)*** — Streams straight to **`NoMicNoWorries-PC.exe`** with auto-discovery, QR pairing, adaptive latency (`ULTRA 8ms` / `LOW 16ms` / `STABLE 32ms`), and zero phone battery drain.
2. **`WEB`** — Zero PC downloads. Open the link shown on your phone in Chrome, Edge, or OBS Browser Source and press **Listen**.
3. **`VBAN`** — Native Voicemeeter protocol (`NoMic` on port `6980`).
4. **`AUX`** — Direct 3.5mm or USB-C audio cable into your PC's Mic-In jack *(zero Wi-Fi needed, auto-stops if unplugged)*.

---

## Questions, answered

<details>
<summary><strong>Can the Windows app start automatically in the system tray?</strong></summary>
<br />
Yes! Open the <strong>STARTUP &amp; TRAY</strong> tab in <code>NoMicNoWorries-PC.exe</code> and turn on <strong>Start with Windows</strong>, <strong>Start Minimized in Status Bar</strong>, and <strong>Close Window to Status Bar</strong>. It will boot silently into your Windows system tray ready for your phone to auto-connect.
</details>

<details>
<summary><strong>Does my audio go through the internet or any cloud server?</strong></summary>
<br />
Never. Auto-discovery, QR pairing, and audio streaming happen strictly over your local home Wi-Fi (or cable). Nothing is recorded, uploaded, or tracked.
</details>

<details>
<summary><strong>Can I lock my phone screen while talking?</strong></summary>
<br />
Yes. Once live, lock your phone and set it on your desk — visual meters automatically pause to save battery while streaming continues uninterrupted.
</details>

<details>
<summary><strong>Will it drain my battery if I walk away?</strong></summary>
<br />
No. If your PC disconnects or shuts down, <strong>NoMic NoWorries</strong> starts a quiet countdown and automatically shuts itself off after 30 minutes (customizable to 15m, 60m, or Off).
</details>

---

<div align="center">

**NoMic NoWorries** — *Talk freely. Sound like a studio.*

</div>
