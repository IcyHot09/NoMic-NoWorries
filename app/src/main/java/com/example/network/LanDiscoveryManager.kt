package com.example.network

import android.net.Uri
import android.os.Build
import com.example.audio.HardwareMicProber
import com.example.model.DiscoveredPc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

/**
 * Bidirectional zero-config LAN discovery & instant pairing engine (UDP port 6986).
 * - Listens for Windows PC Studio beacons (`{"t":"pc",...}`) and updates [discoveredPcs] live.
 * - Broadcasts phone presence (`{"t":"phone",...}`) so the Windows Rust PC app also discovers the phone.
 * - Sends direct pair handshakes (`{"t":"pair_req",...}`) and parses QR codes (`nomic://pair?...`).
 */
class LanDiscoveryManager(
    private val scope: CoroutineScope,
    private val phoneIdProvider: () -> String,
    private val micCountProvider: () -> Int,
    private val pairedPcIdsProvider: () -> Set<String>,
    private val onPcBeaconSeen: (DiscoveredPc) -> Unit,
    private val onPairConfirmedByPc: (DiscoveredPc) -> Unit
) {
    private val _discoveredPcs = MutableStateFlow<List<DiscoveredPc>>(emptyList())
    val discoveredPcs: StateFlow<List<DiscoveredPc>> = _discoveredPcs.asStateFlow()

    private val seenMap = ConcurrentHashMap<String, DiscoveredPc>()
    private var listenJob: Job? = null
    private var broadcastJob: Job? = null
    @Volatile
    private var isStreamingActive: Boolean = false
    @Volatile
    private var isUiForegrounded: Boolean = true

    fun setPowerState(streaming: Boolean, foregrounded: Boolean) {
        isStreamingActive = streaming
        isUiForegrounded = foregrounded
    }

    fun start() {
        if (listenJob?.isActive == true) return

        listenJob = scope.launch(Dispatchers.IO) {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 2500
                    bind(InetSocketAddress(DISCOVERY_PORT))
                }
                val buf = ByteArray(1024)
                val packet = DatagramPacket(buf, buf.size)
                while (isActive) {
                    try {
                        packet.length = buf.size
                        socket.receive(packet)
                        val senderIp = packet.address?.hostAddress ?: continue
                        val raw = String(packet.data, packet.offset, packet.length, Charsets.UTF_8).trim()
                        handleIncomingJson(raw, senderIp)
                    } catch (_: SocketTimeoutException) {
                        pruneStalePcs()
                    } catch (_: Exception) {
                        delay(250)
                    }
                }
            } catch (_: Exception) {
                // Socket bind failed (e.g., restricted sandbox) — retry gracefully
            } finally {
                runCatching { socket?.close() }
            }
        }

        broadcastJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val streaming = isStreamingActive
                val foreground = isUiForegrounded
                if (streaming) {
                    // Pause UDP discovery broadcasts while audio stream is live (saves Wi-Fi radio battery)
                    pruneStalePcs()
                    delay(5_000L)
                } else if (!foreground) {
                    // Background standby: only emit a slow 15s keep-alive if paired PCs exist for auto-connect
                    if (pairedPcIdsProvider().isNotEmpty()) {
                        sendPhoneBeaconAndDiscover()
                    }
                    pruneStalePcs()
                    delay(15_000L)
                } else {
                    sendPhoneBeaconAndDiscover()
                    pruneStalePcs()
                    delay(2_500L)
                }
            }
        }
    }

    fun stop() {
        listenJob?.cancel()
        broadcastJob?.cancel()
        listenJob = null
        broadcastJob = null
    }

    fun triggerImmediateScan() {
        scope.launch(Dispatchers.IO) {
            sendPhoneBeaconAndDiscover()
        }
    }

    fun sendPairRequest(pcIp: String, pairToken: String) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val payload = JSONObject().apply {
                    put("t", "pair_req")
                    put("phoneId", phoneIdProvider())
                    put("phoneName", friendlyPhoneName())
                    put("tok", pairToken)
                }.toString().toByteArray(Charsets.UTF_8)

                DatagramSocket().use { sock ->
                    val addr = InetAddress.getByName(pcIp)
                    sock.send(DatagramPacket(payload, payload.size, addr, DISCOVERY_PORT))
                }
            }
        }
    }

    private fun sendPhoneBeaconAndDiscover() {
        val localIp = HardwareMicProber.findLocalWifiIpv4() ?: return
        val phoneId = phoneIdProvider().ifBlank { return }
        val pairedCsv = pairedPcIdsProvider().joinToString(",")
        val beaconBytes = JSONObject().apply {
            put("t", "phone")
            put("id", phoneId)
            put("name", friendlyPhoneName())
            put("ip", localIp)
            put("mics", micCountProvider().coerceAtLeast(1))
            put("paired", pairedCsv)
        }.toString().toByteArray(Charsets.UTF_8)

        runCatching {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                for (bcast in collectBroadcastAddresses()) {
                    runCatching {
                        sock.send(DatagramPacket(beaconBytes, beaconBytes.size, bcast, DISCOVERY_PORT))
                    }
                }
            }
        }
    }

    private fun handleIncomingJson(raw: String, senderIp: String) {
        if (!raw.startsWith("{")) return
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        when (json.optString("t")) {
            "pc" -> {
                val pcId = json.optString("id").ifBlank { return }
                val pcName = json.optString("name").ifBlank { "Windows PC" }
                val ip = json.optString("ip").ifBlank { senderIp }
                val port = json.optInt("port", 6985).coerceIn(1024, 65535)
                val token = json.optString("tok")
                val entry = DiscoveredPc(
                    pcId = pcId,
                    pcName = pcName,
                    ip = ip,
                    port = port,
                    pairToken = token,
                    lastSeenMs = System.currentTimeMillis()
                )
                seenMap[pcId] = entry
                publishSnapshot()
                onPcBeaconSeen(entry)
            }
            "pair_ok" -> {
                val pcId = json.optString("id").ifBlank { json.optString("pcId") }.ifBlank { return }
                val pcName = json.optString("name").ifBlank { json.optString("pcName").ifBlank { "Windows PC" } }
                val ip = json.optString("ip").ifBlank { senderIp }
                val port = json.optInt("port", 6985).coerceIn(1024, 65535)
                val token = json.optString("tok")
                val entry = DiscoveredPc(
                    pcId = pcId,
                    pcName = pcName,
                    ip = ip,
                    port = port,
                    pairToken = token,
                    lastSeenMs = System.currentTimeMillis()
                )
                seenMap[pcId] = entry
                publishSnapshot()
                onPairConfirmedByPc(entry)
            }
        }
    }

    private fun pruneStalePcs() {
        val cutoff = System.currentTimeMillis() - 9_000L
        var changed = false
        for ((id, pc) in seenMap.entries) {
            if (pc.lastSeenMs < cutoff) {
                seenMap.remove(id)
                changed = true
            }
        }
        if (changed) publishSnapshot()
    }

    private fun publishSnapshot() {
        _discoveredPcs.value = seenMap.values.sortedBy { it.pcName.lowercase() }
    }

    private fun collectBroadcastAddresses(): List<InetAddress> {
        val out = linkedSetOf<InetAddress>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (ia in iface.interfaceAddresses) {
                    val bcast = ia.broadcast
                    if (bcast is Inet4Address) {
                        out.add(bcast)
                    }
                }
            }
        }
        runCatching { out.add(InetAddress.getByName("255.255.255.255")) }
        return out.toList()
    }

    companion object {
        const val DISCOVERY_PORT = 6986

        fun friendlyPhoneName(): String {
            val mfg = Build.MANUFACTURER?.trim().orEmpty()
            val model = Build.MODEL?.trim().orEmpty()
            return when {
                model.isBlank() -> "Android Phone"
                mfg.isNotBlank() && !model.startsWith(mfg, ignoreCase = true) -> "$mfg $model"
                else -> model
            }.take(32)
        }

        /**
         * Parses QR code URI generated by the Rust GPUI Windows app:
         * `nomic://pair?id=<pcId>&name=<pcName>&ip=<ip>&port=<port>&tok=<pairToken>`
         */
        fun parsePairingQr(rawQr: String): DiscoveredPc? {
            val trimmed = rawQr.trim()
            if (!trimmed.startsWith("nomic://pair", ignoreCase = true)) return null
            val queryIdx = trimmed.indexOf('?')
            if (queryIdx < 0 || queryIdx >= trimmed.length - 1) return null
            val params = trimmed.substring(queryIdx + 1)
                .split('&')
                .mapNotNull { pair ->
                    val eq = pair.indexOf('=')
                    if (eq <= 0) return@mapNotNull null
                    val k = pair.substring(0, eq).lowercase()
                    val v = runCatching {
                        java.net.URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                    }.getOrDefault(pair.substring(eq + 1))
                    k to v
                }
                .toMap()
            val ip = params["ip"]?.trim().orEmpty()
            if (ip.isBlank()) return null
            val pcId = params["id"]?.trim().orEmpty().ifBlank { "pc_$ip" }
            val pcName = params["name"]?.trim().orEmpty().ifBlank { "Windows PC" }
            val port = params["port"]?.toIntOrNull()?.coerceIn(1024, 65535) ?: 6985
            val tok = params["tok"]?.trim().orEmpty()
            return DiscoveredPc(
                pcId = pcId,
                pcName = pcName,
                ip = ip,
                port = port,
                pairToken = tok,
                lastSeenMs = System.currentTimeMillis()
            )
        }
    }
}
