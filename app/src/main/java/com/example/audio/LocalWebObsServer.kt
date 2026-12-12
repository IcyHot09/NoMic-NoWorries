package com.example.audio

import android.util.Base64
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-allocation-hot-loop HTTP + RFC 6455 WebSocket server for Zero-Install Browser / OBS Link.
 * Reuses a single pre-allocated output frame buffer so streaming produces zero per-packet GC churn.
 */
class LocalWebObsServer(
    private val port: Int,
    private val onClientCountChanged: (Int) -> Unit
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val wsClients = CopyOnWriteArrayList<WsClient>()
    private var reusableWsFrame = ByteArray(4096)

    private data class WsClient(val socket: Socket, val out: OutputStream)

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port))
        serverSocket = ss

        acceptThread = Thread({
            while (running.get()) {
                try {
                    val client = ss.accept()
                    client.tcpNoDelay = true
                    Thread({ handleConnection(client) }, "NoMic-WebClient").start()
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }, "NoMic-WebServer").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        wsClients.forEach { runCatching { it.socket.close() } }
        wsClients.clear()
        onClientCountChanged(0)
        acceptThread = null
    }

    /**
     * Broadcasts a direct ByteBuffer slice [0..length) to connected WebSocket clients using a single
     * reusable frame buffer. Completely skips all work when zero browser clients are connected.
     */
    fun broadcastDirectFrame(src: ByteBuffer, length: Int) {
        if (wsClients.isEmpty()) return
        val headerSize = when {
            length < 126 -> 2
            length <= 65535 -> 4
            else -> 10
        }
        val totalLen = headerSize + length
        if (reusableWsFrame.size < totalLen) {
            reusableWsFrame = ByteArray(totalLen)
        }
        val frame = reusableWsFrame
        frame[0] = 0x82.toByte() // FIN + Binary
        when {
            length < 126 -> frame[1] = length.toByte()
            length <= 65535 -> {
                frame[1] = 126.toByte()
                frame[2] = ((length ushr 8) and 0xFF).toByte()
                frame[3] = (length and 0xFF).toByte()
            }
            else -> {
                frame[1] = 127.toByte()
                for (i in 0 until 8) {
                    frame[2 + i] = ((length.toLong() ushr (56 - i * 8)) and 0xFFL).toByte()
                }
            }
        }
        src.position(0)
        src.get(frame, headerSize, length)

        var removedAny = false
        for (client in wsClients) {
            try {
                synchronized(client.out) {
                    client.out.write(frame, 0, totalLen)
                }
            } catch (_: Exception) {
                wsClients.remove(client)
                runCatching { client.socket.close() }
                removedAny = true
            }
        }
        if (removedAny) {
            onClientCountChanged(wsClients.size)
        }
    }

    private fun handleConnection(socket: Socket) {
        try {
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val requestLine = reader.readLine() ?: return
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            val wsKey = headers["sec-websocket-key"]
            val out = socket.getOutputStream()
            if (wsKey != null && requestLine.contains("/ws")) {
                val acceptKey = computeWebSocketAccept(wsKey)
                val response = buildString {
                    append("HTTP/1.1 101 Switching Protocols\r\n")
                    append("Upgrade: websocket\r\n")
                    append("Connection: Upgrade\r\n")
                    append("Sec-WebSocket-Accept: $acceptKey\r\n\r\n")
                }
                out.write(response.toByteArray(Charsets.UTF_8))
                out.flush()

                val wsClient = WsClient(socket, out)
                wsClients.add(wsClient)
                onClientCountChanged(wsClients.size)

                val input = socket.getInputStream()
                val sink = ByteArray(64)
                while (running.get() && input.read(sink) != -1) {
                    // Drain client frames
                }
                wsClients.remove(wsClient)
                onClientCountChanged(wsClients.size)
                runCatching { socket.close() }
            } else {
                val htmlBytes = WEB_RECEIVER_HTML.toByteArray(Charsets.UTF_8)
                val header = buildString {
                    append("HTTP/1.1 200 OK\r\n")
                    append("Content-Type: text/html; charset=utf-8\r\n")
                    append("Content-Length: ${htmlBytes.size}\r\n")
                    append("Cache-Control: no-store\r\n")
                    append("Connection: close\r\n\r\n")
                }
                out.write(header.toByteArray(Charsets.UTF_8))
                out.write(htmlBytes)
                out.flush()
                socket.close()
            }
        } catch (_: Exception) {
            runCatching { socket.close() }
        }
    }

    private fun computeWebSocketAccept(key: String): String {
        val magic = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        val sha1 = MessageDigest.getInstance("SHA-1")
            .digest((key + magic).toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(sha1, Base64.NO_WRAP)
    }

    companion object {
        private val WEB_RECEIVER_HTML = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1" />
<title>NoMic NoWorries</title>
<style>
  body { margin:0; background:#090B0E; color:#F1F5F9; font-family:system-ui,-apple-system,sans-serif; display:flex; align-items:center; justify-content:center; min-height:100vh; }
  .unit { width:min(440px,92vw); background:#13161C; border:1px solid #262C36; border-radius:20px; padding:24px; }
  h1 { margin:0 0 14px; font-size:15px; letter-spacing:.14em; color:#22E58B; font-family:monospace; }
  .row { display:flex; gap:10px; align-items:center; margin-bottom:16px; }
  button { background:#22E58B; color:#090B0E; border:0; border-radius:10px; padding:11px 18px; font-weight:700; cursor:pointer; }
  button.sec { background:#1C212A; color:#F1F5F9; border:1px solid #2A3240; }
  .pill { font-family:monospace; font-size:11px; padding:6px 10px; border-radius:8px; background:#07090C; color:#38BDF8; margin-left:auto; }
  .bar-bg { height:10px; background:#07090C; border-radius:5px; overflow:hidden; margin:8px 0; }
  .bar { height:100%; width:0%; background:linear-gradient(90deg,#22E58B,#FFB020 75%,#FF3B5C); }
  label { display:flex; justify-content:space-between; font-size:11px; font-family:monospace; color:#8C98AB; margin-top:12px; }
  input[type=range] { width:100%; accent-color:#22E58B; }
</style>
</head>
<body>
<div class="unit">
  <h1>NOMIC NOWORRIES // LIVE</h1>
  <div class="row">
    <button id="btnStart">Listen</button>
    <button id="btnRec" class="sec">Rec WAV</button>
    <span id="status" class="pill">IDLE</span>
  </div>
  <div class="bar-bg"><div id="bar1" class="bar"></div></div>
  <div class="bar-bg"><div id="bar2" class="bar"></div></div>
  <label><span>AMBIENT CANCEL</span><span id="ncVal">0.35</span></label>
  <input id="nc" type="range" min="0" max="1" step="0.05" value="0.35" />
  <label><span>GAIN</span><span id="gainVal">1.5x</span></label>
  <input id="gain" type="range" min="0.5" max="4.0" step="0.1" value="1.5" />
</div>
<script>
let ctx, ws, nextTime = 0, recording = false, recChunks = [], recRate = 48000;
const st = document.getElementById('status'), bar1 = document.getElementById('bar1'), bar2 = document.getElementById('bar2');
const nc = document.getElementById('nc'), gain = document.getElementById('gain');
nc.oninput = () => document.getElementById('ncVal').textContent = nc.value;
gain.oninput = () => document.getElementById('gainVal').textContent = gain.value + 'x';
function connect() {
  if (!ctx) ctx = new (window.AudioContext || window.webkitAudioContext)({ latencyHint: 'interactive' });
  ctx.resume();
  if (ws) ws.close();
  ws = new WebSocket((location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws');
  ws.binaryType = 'arraybuffer';
  ws.onopen = () => { st.textContent = 'LIVE'; st.style.color = '#22E58B'; nextTime = ctx.currentTime + 0.03; };
  ws.onclose = () => { st.textContent = 'WAIT'; st.style.color = '#FFB020'; setTimeout(connect, 1000); };
  ws.onmessage = (ev) => {
    const dv = new DataView(ev.data);
    const sr = dv.getUint32(0, true), ch = dv.getUint8(4), code = dv.getUint8(5), nbs = dv.getUint16(6, true);
    recRate = sr;
    const out = new Float32Array(nbs);
    let off = 12, p1 = 0, p2 = 0, k = parseFloat(nc.value), g = parseFloat(gain.value);
    for (let i = 0; i < nbs; i++) {
      let s1 = 0, s2 = 0;
      for (let c = 0; c < ch; c++) {
        let v = 0;
        if (code === 1) { v = dv.getInt16(off, true) / 32768; off += 2; }
        else if (code === 2) { v = (dv.getUint8(off) | (dv.getUint8(off+1)<<8) | (dv.getInt8(off+2)<<16)) / 8388608; off += 3; }
        else { v = dv.getFloat32(off, true); off += 4; }
        if (c === 0) s1 = v; else if (c === 1) s2 = v;
      }
      const a1 = Math.abs(s1), a2 = ch >= 2 ? Math.abs(s2) : 0;
      if (a1 > p1) p1 = a1; if (a2 > p2) p2 = a2;
      out[i] = Math.tanh((ch >= 2 ? (s1 - k * s2) : s1) * g);
    }
    bar1.style.width = Math.min(100, p1 * 180) + '%';
    bar2.style.width = Math.min(100, p2 * 180) + '%';
    if (recording) recChunks.push(out);
    const buf = ctx.createBuffer(1, nbs, sr);
    buf.copyToChannel(out, 0);
    const src = ctx.createBufferSource();
    src.buffer = buf; src.connect(ctx.destination);
    if (nextTime < ctx.currentTime) nextTime = ctx.currentTime + 0.015;
    if (nextTime > ctx.currentTime + 0.09) nextTime = ctx.currentTime + 0.025;
    src.start(nextTime);
    nextTime += nbs / sr;
  };
}
document.getElementById('btnStart').onclick = connect;
document.getElementById('btnRec').onclick = () => {
  const btn = document.getElementById('btnRec');
  if (!recording) { recChunks = []; recording = true; btn.textContent = 'Save WAV'; btn.style.background = '#FF3B5C'; }
  else {
    recording = false; btn.textContent = 'Rec WAV'; btn.style.background = '#1C212A';
    const total = recChunks.reduce((a,b)=>a+b.length,0);
    const wav = new ArrayBuffer(44 + total * 2), dv = new DataView(wav);
    const wsStr = (o,s)=>{ for(let i=0;i<s.length;i++) dv.setUint8(o+i,s.charCodeAt(i)); };
    wsStr(0,'RIFF'); dv.setUint32(4,36+total*2,true); wsStr(8,'WAVEfmt ');
    dv.setUint32(16,16,true); dv.setUint16(20,1,true); dv.setUint16(22,1,true);
    dv.setUint32(24,recRate,true); dv.setUint32(28,recRate*2,true); dv.setUint16(32,2,true); dv.setUint16(34,16,true);
    wsStr(36,'data'); dv.setUint32(40,total*2,true);
    let idx = 44;
    for (const ch of recChunks) for (let i=0;i<ch.length;i++) { dv.setInt16(idx, Math.max(-1,Math.min(1,ch[i]))*32767, true); idx+=2; }
    const a = document.createElement('a'); a.href = URL.createObjectURL(new Blob([wav],{type:'audio/wav'}));
    a.download = 'nomic_studio.wav'; a.click();
  }
};
</script>
</body>
</html>
""".trimIndent()
    }
}
