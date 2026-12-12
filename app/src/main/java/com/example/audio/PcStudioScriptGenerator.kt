package com.example.audio

import com.example.model.OutputMode
import com.example.model.StreamConfig

/**
 * Generates the Windows PC Studio DSP receiver script pre-populated with the user's active settings.
 * Performs dual-mic NLMS adaptive noise cancellation, 80 Hz HPF, broadcast presence EQ, and
 * soft-knee limiting on the PC, outputting directly to VB-Cable (or any Windows virtual mic).
 */
object PcStudioScriptGenerator {

    fun generatePythonReceiver(config: StreamConfig): String {
        val listenPort = if (config.outputMode == OutputMode.VBAN_WIFI || config.outputMode == OutputMode.RMIC_STUDIO_WIFI) {
            config.port
        } else {
            6985
        }
        return """
#!/usr/bin/env python3
\"\"\"
RawMic Link — Windows PC Dual-Mic Studio DSP Receiver (rawmic_pc_studio.py)
===========================================================================
Receives zero-DSP raw multi-mic UDP PCM (RMIC v1 or VBAN) from your Android
phone over local Wi-Fi, runs studio-grade dual-mic NLMS adaptive noise
cancellation + broadcast EQ/limiting on your PC CPU, and feeds VB-Cable so
Windows apps (Discord, OBS, Zoom, Teams, DAWs) see a pro studio microphone.

Quick Setup on Windows:
  1. Install free VB-Cable (https://vb-audio.com/Cable/) and reboot once.
  2. Install Python 3.10+ and run:
       pip install numpy scipy sounddevice
  3. Allow UDP port $listenPort in Windows Defender Firewall (Private network).
  4. Run:
       python rawmic_pc_studio.py
  5. In Discord / OBS / Windows Sound, pick "CABLE Output (VB-Audio Virtual Cable)" as your mic.
\"\"\"

import queue
import socket
import struct
import threading
import numpy as np
import sounddevice as sd
from scipy.signal import butter, sosfilt, sosfilt_zi

# --- Pre-filled from your RawMic Link Android Console ---
LISTEN_PORT = $listenPort
SAMPLE_RATE = ${config.sampleRateHz}
TARGET_OUTPUT_KEYWORD = "CABLE Input"  # VB-Cable virtual mic bridge
JITTER_BUFFER_PACKETS = 6              # ~16 ms at 128 samples/pkt

# --- Studio DSP Controls ---
ENABLE_DUAL_MIC_NLMS = True   # Uses CH2 (top ambient mic) to cancel room/fan noise from CH1
NLMS_TAPS = 32                # Adaptive FIR filter length
NLMS_STEP_MU = 0.12           # Adaptation speed (0.05 = gentle, 0.25 = aggressive)
HIGHPASS_HZ = 80.0            # Cuts desk rumble and plosive sub-bass
PREAMP_GAIN_DB = 10.0         # Compensates for quiet raw UNPROCESSED headroom
PRESENCE_BOOST_DB = 2.5       # Subtle broadcast vocal clarity (~3.2 kHz)
NOISE_GATE_DB = -52.0         # Soft downward expander floor

audio_q: "queue.Queue[np.ndarray]" = queue.Queue(maxsize=32)


def find_vbcable_device() -> int | None:
    devices = sd.query_devices()
    for idx, dev in enumerate(devices):
        if dev["max_output_channels"] >= 1 and TARGET_OUTPUT_KEYWORD.lower() in dev["name"].lower():
            print(f"[RawMic PC] Matched virtual cable output [{idx}]: {dev['name']}")
            return idx
    print("[RawMic PC] VB-Cable not found — falling back to default system output.")
    return None


def decode_pcm(payload: bytes, channels: int, fmt_code: int) -> np.ndarray:
    if fmt_code == 1:  # 16-bit signed LE
        arr = np.frombuffer(payload, dtype="<i2").astype(np.float32) / 32768.0
    elif fmt_code == 2:  # 24-bit packed signed LE
        raw = np.frombuffer(payload, dtype=np.uint8).reshape(-1, 3)
        vals = (raw[:, 0].astype(np.int32)
                | (raw[:, 1].astype(np.int32) << 8)
                | (raw[:, 2].astype(np.int8).astype(np.int32) << 16))
        arr = vals.astype(np.float32) / 8388608.0
    else:  # 32-bit IEEE float LE
        arr = np.frombuffer(payload, dtype="<f4").copy()
    frames = len(arr) // channels
    return arr[: frames * channels].reshape(frames, channels)


class DualMicStudioChain:
    def __init__(self, sr: int):
        self.sr = sr
        self.weights = np.zeros(NLMS_TAPS, dtype=np.float32)
        self.ref_hist = np.zeros(NLMS_TAPS, dtype=np.float32)
        self.hp_sos = butter(2, HIGHPASS_HZ / (0.5 * sr), btype="highpass", output="sos")
        self.hp_zi = sosfilt_zi(self.hp_sos) * 0.0
        self.bp_sos = butter(2, [2400.0 / (0.5 * sr), 4800.0 / (0.5 * sr)], btype="bandpass", output="sos")
        self.bp_zi = sosfilt_zi(self.bp_sos) * 0.0
        self.preamp = 10.0 ** (PREAMP_GAIN_DB / 20.0)
        self.presence_amt = (10.0 ** (PRESENCE_BOOST_DB / 20.0)) - 1.0
        self.gate_thresh = 10.0 ** (NOISE_GATE_DB / 20.0)
        self.gate_env = 0.0

    def process(self, block: np.ndarray) -> np.ndarray:
        primary = block[:, 0]
        if ENABLE_DUAL_MIC_NLMS and block.shape[1] >= 2:
            ambient = block[:, 1]
            cleaned = np.empty_like(primary)
            w = self.weights
            h = self.ref_hist
            for i in range(len(primary)):
                h = np.roll(h, 1)
                h[0] = ambient[i]
                est_noise = float(np.dot(w, h))
                err = primary[i] - est_noise
                power = float(np.dot(h, h)) + 1e-6
                # Gentle step update prevents vocal cancellation when speaking closely
                w += (NLMS_STEP_MU * err / power) * h
                w *= 0.9999  # Leaky stabilization
                cleaned[i] = err
            self.weights = w
            self.ref_hist = h
            sig = cleaned
        else:
            sig = primary

        # 1. 80 Hz rumble high-pass
        sig, self.hp_zi = sosfilt(self.hp_sos, sig, zi=self.hp_zi)
        # 2. Parallel broadcast presence sheen
        pres, self.bp_zi = sosfilt(self.bp_sos, sig, zi=self.bp_zi)
        sig = sig + pres * self.presence_amt
        # 3. Clean preamp gain + smooth soft-gate
        sig = sig * self.preamp
        rms = float(np.sqrt(np.mean(sig * sig) + 1e-12))
        target_gate = 1.0 if rms >= self.gate_thresh else max(0.15, rms / self.gate_thresh)
        self.gate_env = 0.85 * self.gate_env + 0.15 * target_gate
        sig = sig * self.gate_env
        # 4. Transparent soft-knee broadcast limiter (prevents digital clipping)
        return np.tanh(sig * 0.92).astype(np.float32)


def udp_listener(dsp: DualMicStudioChain):
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.bind(("0.0.0.0", LISTEN_PORT))
    print(f"[RawMic PC] Listening on UDP 0.0.0.0:{LISTEN_PORT} (RMIC v1 & VBAN auto-detect)...")
    while True:
        data, _ = sock.recvfrom(4096)
        if len(data) < 28:
            continue
        magic = data[:4]
        if magic == b"RMIC":
            _, ch, fmt_code, _flags, _sr, _nbs, _res, _seq, _ts = struct.unpack("<BBBBIHHII", data[4:24])
            pcm = decode_pcm(data[24:], max(1, ch), fmt_code)
        elif magic == b"VBAN":
            ch = (data[6] & 0xFF) + 1
            vban_dt = data[7] & 0x07
            fmt_code = 1 if vban_dt == 1 else (2 if vban_dt == 2 else 4)
            pcm = decode_pcm(data[28:], max(1, ch), fmt_code)
        else:
            continue

        mono_studio = dsp.process(pcm)
        if audio_q.full():
            try:
                audio_q.get_nowait()
            except queue.Empty:
                pass
        audio_q.put_nowait(mono_studio)


def main():
    dsp = DualMicStudioChain(SAMPLE_RATE)
    out_dev = find_vbcable_device()
    threading.Thread(target=udp_listener, args=(dsp,), daemon=True).start()

    leftover = np.zeros(0, dtype=np.float32)
    primed = False

    def callback(outdata, frames, _time, _status):
        nonlocal leftover, primed
        if not primed:
            if audio_q.qsize() < JITTER_BUFFER_PACKETS:
                outdata.fill(0)
                return
            primed = True
        while len(leftover) < frames:
            try:
                leftover = np.concatenate((leftover, audio_q.get_nowait()))
            except queue.Empty:
                break
        if len(leftover) >= frames:
            chunk = leftover[:frames]
            leftover = leftover[frames:]
            outdata[:, 0] = chunk
            if outdata.shape[1] > 1:
                outdata[:, 1] = chunk
        else:
            outdata.fill(0)

    with sd.OutputStream(
        samplerate=SAMPLE_RATE,
        channels=2,
        dtype="float32",
        blocksize=256,
        latency="low",
        device=out_dev,
        callback=callback,
    ):
        print("[RawMic PC] Studio DSP bridge active. Press Ctrl+C to stop.")
        threading.Event().wait()


if __name__ == "__main__":
    main()
""".trimIndent()
    }
}
