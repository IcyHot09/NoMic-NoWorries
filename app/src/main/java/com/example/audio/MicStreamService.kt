package com.example.audio

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.MicrophoneDirection
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.model.AudioSourceOption
import com.example.model.BitDepthOption
import com.example.model.ChannelModeOption
import com.example.model.OutputMode
import com.example.model.PhoneDspMode
import com.example.model.PrimaryMicChoice
import com.example.model.StreamConfig
import com.example.model.StreamStatus
import com.example.model.StreamTelemetry
import java.net.InetSocketAddress
import java.net.PortUnreachableException
import java.net.StandardSocketOptions
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.DatagramChannel
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Ultra-optimized zero-copy foreground audio passthrough service.
 *
 * Key optimizations:
 * 1. Single off-heap Direct ByteBuffer shared between AudioRecord.read() (payload slice)
 *    and connected NIO DatagramChannel.write() — zero Java heap copies per packet.
 * 2. Connected UDP DatagramChannel with DSCP EF (0xB8 -> Wi-Fi WMM AC_VO priority) skips
 *    per-packet kernel routing lookups.
 * 3. Pre-stamped VBAN/RMIC headers: hot loop writes only 4 bytes (VBAN) or 8 bytes (RMIC).
 * 4. Decoupled 30Hz Canvas meter stream vs 1Hz telemetry counter; zero work when screen is off.
 */
class MicStreamService : Service() {

    private val isStreaming = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var webServer: LocalWebObsServer? = null
    private val connectedWebClients = AtomicInteger(0)
    private var audioDeviceCallback: AudioDeviceCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopStreamingAndSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val config = extractConfig(intent)
                startStreaming(config)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopInternalResources()
        val current = StreamSessionState.telemetry.value
        if (current.status != StreamStatus.ERROR && current.autoShutdownMessage == null) {
            StreamSessionState.resetToStandby()
        }
        super.onDestroy()
    }

    private fun startStreaming(config: StreamConfig) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            StreamSessionState.updateTelemetry {
                it.copy(
                    status = StreamStatus.ERROR,
                    errorMessage = "Microphone permission required."
                )
            }
            stopSelf()
            return
        }

        if (isStreaming.get()) {
            stopInternalResources()
        }

        ensureNotificationChannel()
        val endpointLabel = resolveEndpointLabel(config)
        val notification = buildNotification(config.outputMode.fullTitle, endpointLabel)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            StreamSessionState.updateTelemetry {
                it.copy(
                    status = StreamStatus.ERROR,
                    errorMessage = "Foreground service failed: ${e.message}"
                )
            }
            stopSelf()
            return
        }

        isStreaming.set(true)
        StreamSessionState.updateTelemetry {
            StreamTelemetry(
                status = StreamStatus.STARTING,
                activeMode = config.outputMode,
                activeEndpointLabel = endpointLabel,
                activeSourceLabel = config.audioSource.label,
                activeChannelCount = config.channelMode.requestedChannels,
                activeSampleRateHz = config.sampleRateHz,
                activeBitDepth = config.bitDepth,
                activeSamplesPerPacket = config.samplesPerPacket,
                isMeteringSuspended = !StreamSessionState.isUiForegrounded.get()
            )
        }

        acquireLocks(config.outputMode)

        workerThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            runZeroCopyCaptureLoop(config, endpointLabel)
        }, "NoMic-ZeroCopyEngine").apply {
            isDaemon = true
            start()
        }
    }

    private fun stopStreamingAndSelf() {
        stopInternalResources()
        StreamSessionState.resetToStandby()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopInternalResources() {
        isStreaming.set(false)
        unregisterWiredCallback()
        runCatching { webServer?.stop() }
        webServer = null
        connectedWebClients.set(0)
        runCatching { workerThread?.join(500) }
        workerThread = null
        releaseLocks()
    }

    @SuppressLint("MissingPermission")
    private fun runZeroCopyCaptureLoop(config: StreamConfig, endpointLabel: String) {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        var audioRecord: AudioRecord? = null
        var udpChannel: DatagramChannel? = null
        var audioTrack: AudioTrack? = null

        try {
            val wiredOutputDevice: AudioDeviceInfo? = if (config.outputMode == OutputMode.WIRED_LINE_OUT) {
                val found = HardwareMicProber.findWiredOutputDevice(audioManager)
                if (found == null) {
                    failStream("Plug in a 3.5mm or USB-C DAC cable first.")
                    return
                }
                registerWiredDisconnectGuard(audioManager, found.id)
                found
            } else {
                null
            }

            val captureSetup = openAudioRecordWithFallback(config, audioManager)
            if (captureSetup == null) {
                failStream("Audio HAL failed to open microphone.")
                return
            }
            audioRecord = captureSetup.record

            val actualChannels = captureSetup.channels
            val actualBitDepth = captureSetup.outputBitDepth
            val captureEncoding = captureSetup.captureEncoding
            val actualRate = captureSetup.sampleRateHz
            val samplesPerPacket = config.samplesPerPacket.coerceIn(64, 256)
            val isUnprocessed = captureSetup.sourceLabel == AudioSourceOption.UNPROCESSED.label

            // Connected NIO DatagramChannel (non-blocking for zero-stall writes + ACK reads)
            val helloPacketBytes: ByteBuffer? = if (config.outputMode == OutputMode.RMIC_STUDIO_WIFI) {
                val phoneId = config.phoneDeviceId.ifBlank { "android" }
                val phoneName = com.example.network.LanDiscoveryManager.friendlyPhoneName().replace("|", " ")
                val matchedToken = config.pairedPcs.firstOrNull { it.lastIp == config.targetIp }?.pairToken ?: ""
                val msg = "NOMIC_HELLO|$phoneId|$phoneName|$matchedToken".toByteArray(Charsets.UTF_8)
                ByteBuffer.allocateDirect(msg.size).apply {
                    put(msg)
                    flip()
                }
            } else {
                null
            }
            var lastHelloNs = 0L

            when (config.outputMode) {
                OutputMode.VBAN_WIFI, OutputMode.RMIC_STUDIO_WIFI -> {
                    val targetPort = config.port.coerceIn(1024, 65535)
                    udpChannel = DatagramChannel.open().apply {
                        configureBlocking(false)
                        runCatching { setOption(StandardSocketOptions.IP_TOS, 0xB8) }
                        runCatching { setOption(StandardSocketOptions.SO_SNDBUF, 32768) }
                        connect(InetSocketAddress(config.targetIp.trim(), targetPort))
                    }
                    if (helloPacketBytes != null) {
                        helloPacketBytes.rewind()
                        runCatching { udpChannel.write(helloPacketBytes) }
                        lastHelloNs = System.nanoTime()
                    }
                }
                OutputMode.WEB_OBS_LINK -> {
                    val webPort = config.port.coerceIn(1024, 65535)
                    webServer = LocalWebObsServer(webPort) { count ->
                        connectedWebClients.set(count)
                        StreamSessionState.updateTelemetry { it.copy(connectedWebClients = count) }
                    }.also { it.start() }
                }
                OutputMode.WIRED_LINE_OUT -> {
                    val outTrackChannels = minOf(actualChannels, 2)
                    audioTrack = buildLowLatencyAudioTrack(
                        sampleRateHz = actualRate,
                        channels = outTrackChannels,
                        captureEncoding = AudioFormat.ENCODING_PCM_16BIT,
                        wiredDevice = wiredOutputDevice!!
                    )
                    audioTrack.play()
                }
            }

            val headerBytes = when (config.outputMode) {
                OutputMode.VBAN_WIFI -> PacketFramers.VBAN_HEADER_SIZE
                OutputMode.RMIC_STUDIO_WIFI -> PacketFramers.RMIC_HEADER_SIZE
                OutputMode.WEB_OBS_LINK -> PacketFramers.WEB_HEADER_SIZE
                OutputMode.WIRED_LINE_OUT -> 0
            }

            val captureIsFloat = captureEncoding == AudioFormat.ENCODING_PCM_FLOAT
            val captureBytesPerSample = if (captureIsFloat) 4 else 2
            // When on-phone ANC Beam / Studio Pro is active, capture all hardware mics (2-3ch) for spatial
            // cancellation but transmit ONLY 1 clean mono channel over Wi-Fi (cuts Wi-Fi TX airtime 50-67%!)
            val txChannels = if (config.phoneDspMode != PhoneDspMode.OFF) 1 else actualChannels
            val readPayloadBytes = samplesPerPacket * actualChannels * captureBytesPerSample
            val outPayloadBytes = samplesPerPacket * txChannels * actualBitDepth.bytesPerSample

            // Single off-heap Direct ByteBuffer for header + outgoing payload (zero heap GC)
            val packetDirectBuf = ByteBuffer.allocateDirect(headerBytes + maxOf(readPayloadBytes, outPayloadBytes))
                .order(ByteOrder.LITTLE_ENDIAN)

            // Dedicated 32-bit float processing buffer (allows float preamp + STFT ANC DSP for ALL bit depths)
            val floatWorkBuf = ByteBuffer.allocateDirect(samplesPerPacket * actualChannels * 4)
                .order(ByteOrder.LITTLE_ENDIAN)
            // Optional zero-GC 1ch off-heap output buffer when multi-mic ANC Beam collapses 2-3 mics -> 1ch Wi-Fi TX
            val txMonoFloatBuf = if (txChannels == 1 && actualChannels > 1) {
                ByteBuffer.allocateDirect(samplesPerPacket * 4).order(ByteOrder.LITTLE_ENDIAN)
            } else {
                null
            }
            val int16ReadBuf = if (!captureIsFloat) {
                ByteBuffer.allocateDirect(readPayloadBytes).order(ByteOrder.LITTLE_ENDIAN)
            } else {
                null
            }
            val wiredStereoOutBuf = if (config.outputMode == OutputMode.WIRED_LINE_OUT) {
                ByteBuffer.allocateDirect(samplesPerPacket * minOf(actualChannels, 2) * 2)
                    .order(ByteOrder.LITTLE_ENDIAN)
            } else {
                null
            }

            // Pre-stamp invariant header bytes ONCE outside the hot loop!
            val streamNameBytes = config.streamName.take(16).ifBlank { "NoMic" }.toByteArray(Charsets.US_ASCII)
            when (config.outputMode) {
                OutputMode.VBAN_WIFI -> PacketFramers.initVbanHeaderDirect(
                    dest = packetDirectBuf,
                    sampleRateHz = actualRate,
                    samplesPerFrame = samplesPerPacket,
                    channels = txChannels,
                    bitDepth = actualBitDepth,
                    streamNameBytes = streamNameBytes
                )
                OutputMode.RMIC_STUDIO_WIFI -> PacketFramers.initRmicHeaderDirect(
                    dest = packetDirectBuf,
                    sampleRateHz = actualRate,
                    samplesPerFrame = samplesPerPacket,
                    channels = txChannels,
                    bitDepth = actualBitDepth,
                    isUnprocessed = isUnprocessed
                )
                OutputMode.WEB_OBS_LINK -> PacketFramers.initWebHeaderDirect(
                    dest = packetDirectBuf,
                    sampleRateHz = actualRate,
                    samplesPerFrame = samplesPerPacket,
                    channels = txChannels,
                    bitDepth = actualBitDepth
                )
                OutputMode.WIRED_LINE_OUT -> Unit
            }

            if (!captureSetup.alreadyStarted) {
                audioRecord.startRecording()
            }

            // Inspect REAL active physical microphones & channel mapping after startRecording()!
            val routing = HardwareMicProber.resolveActiveChannelRouting(
                audioRecord = audioRecord,
                actualChannels = actualChannels,
                preferredPrimary = config.primaryMicChoice
            )

            val studioProcessor = StudioAudioProcessor(
                sampleRateHz = actualRate,
                channels = actualChannels,
                channelPermutation = routing.permutation,
                basePreampGainDb = config.preampGainDb,
                autoLevelBoost = config.autoLevelBoost,
                dspMode = config.phoneDspMode
            )

            val meterScratch = PacketFramers.MeterScratch(actualChannels.coerceAtLeast(2))
            val ackScratchBuf = ByteBuffer.allocateDirect(32)
            val startNs = System.nanoTime()
            var frameCounter = 0
            var packetsSent = 0L
            var packetsDropped = 0L
            var lastMeterPushNs = startNs
            var lastWatchdogTickNs = startNs
            var lastUiTelemetryPushNs = startNs
            var lastWifiCheckNs = startNs
            var lastAckNs = 0L
            var lastPortUnreachableNs = 0L
            var lastIoErrorNs = 0L
            var lastReportedPcConnected: Boolean? = null
            var wifiUp = true
            var idleDisconnectSeconds = 0L
            var autoShutdownTriggered = false
            val autoShutdownLimitSec = config.autoShutdownMinutes.coerceAtLeast(0) * 60L
            val bitrateKbps = ((actualRate.toLong() * txChannels * actualBitDepth.bytesPerSample * 8L) / 1000L).toInt()
            val frameDurationMs = (samplesPerPacket.toFloat() / actualRate.toFloat()) * 1000f

            val combinedNotice = listOfNotNull(
                captureSetup.fallbackNotice,
                if (routing.swapCorrected) "Auto-fixed swapped Top/Bottom mics" else null
            ).joinToString(" · ").ifBlank { null }

            StreamSessionState.updateTelemetry {
                it.copy(
                    status = StreamStatus.STREAMING,
                    activeMode = config.outputMode,
                    activeEndpointLabel = endpointLabel,
                    activeSourceLabel = captureSetup.sourceLabel,
                    activeChannelCount = actualChannels,
                    activeSampleRateHz = actualRate,
                    activeBitDepth = actualBitDepth,
                    activeSamplesPerPacket = samplesPerPacket,
                    fallbackNotice = combinedNotice,
                    errorMessage = null,
                    autoShutdownMessage = null,
                    activeChannelRoles = routing.channelLabels,
                    channelSwapCorrected = routing.swapCorrected,
                    activeGainDb = config.preampGainDb.toFloat(),
                    noiseReductionDb = 0f,
                    currentBitrateKbps = bitrateKbps,
                    packetIntervalMs = frameDurationMs,
                    isPcConnected = config.outputMode == OutputMode.WIRED_LINE_OUT,
                    idleDisconnectSeconds = 0L
                )
            }

            // === ULTRA-TIGHT ZERO-GC FLOAT PREAMP + DSP HOT LOOP ===
            while (isStreaming.get()) {
                val samplesInPacket: Int
                if (captureIsFloat) {
                    floatWorkBuf.clear()
                    val readBytes = audioRecord.read(floatWorkBuf, readPayloadBytes, AudioRecord.READ_BLOCKING)
                    if (readBytes <= 0) {
                        packetsDropped++
                        continue
                    }
                    samplesInPacket = (readBytes ushr 2) / actualChannels
                } else {
                    val i16Buf = int16ReadBuf!!
                    i16Buf.clear()
                    val readBytes = audioRecord.read(i16Buf, readPayloadBytes, AudioRecord.READ_BLOCKING)
                    if (readBytes <= 0) {
                        packetsDropped++
                        continue
                    }
                    val totalSamples = readBytes ushr 1
                    samplesInPacket = totalSamples / actualChannels
                    var pIn = 0
                    var pOut = 0
                    for (s in 0 until totalSamples) {
                        floatWorkBuf.putFloat(pOut, i16Buf.getShort(pIn) * (1f / 32768f))
                        pIn += 2
                        pOut += 4
                    }
                }
                if (samplesInPacket <= 0) continue

                // Apply physical channel routing + 45Hz HPF + float preamp + optional multi-mic ANC Beamformer
                studioProcessor.processFloatBufferInPlace(floatWorkBuf, samplesInPacket, txMonoFloatBuf)

                val packSrc = txMonoFloatBuf ?: floatWorkBuf
                val totalSamples = samplesInPacket * txChannels
                val actualOutPayloadBytes: Int = when (actualBitDepth) {
                    BitDepthOption.PCM_16 -> PacketFramers.packFloatToInt16Direct(
                        src = packSrc,
                        sampleCountTotal = totalSamples,
                        dest = packetDirectBuf,
                        destOffset = headerBytes
                    )
                    BitDepthOption.PCM_24_PACKED -> PacketFramers.packFloatToInt24Direct(
                        src = packSrc,
                        sampleCountTotal = totalSamples,
                        dest = packetDirectBuf,
                        destOffset = headerBytes
                    )
                    BitDepthOption.PCM_32_FLOAT -> {
                        val byteLen = totalSamples * 4
                        packSrc.position(0)
                        packSrc.limit(byteLen)
                        packetDirectBuf.position(headerBytes)
                        packetDirectBuf.limit(headerBytes + byteLen)
                        packetDirectBuf.put(packSrc)
                        byteLen
                    }
                }

                val totalPacketLen = headerBytes + actualOutPayloadBytes

                when (config.outputMode) {
                    OutputMode.VBAN_WIFI -> {
                        PacketFramers.stampVbanCounterDirect(packetDirectBuf, samplesInPacket, frameCounter++)
                        packetDirectBuf.position(0)
                        packetDirectBuf.limit(totalPacketLen)
                        try {
                            udpChannel!!.write(packetDirectBuf)
                            packetsSent++
                        } catch (_: PortUnreachableException) {
                            lastPortUnreachableNs = System.nanoTime()
                            packetsDropped++
                        } catch (_: Exception) {
                            lastIoErrorNs = System.nanoTime()
                            packetsDropped++
                        }
                    }
                    OutputMode.RMIC_STUDIO_WIFI -> {
                        val tsUs = ((System.nanoTime() - startNs) / 1000L).toInt()
                        PacketFramers.stampRmicCounterDirect(packetDirectBuf, samplesInPacket, frameCounter++, tsUs)
                        packetDirectBuf.position(0)
                        packetDirectBuf.limit(totalPacketLen)
                        try {
                            udpChannel!!.write(packetDirectBuf)
                            packetsSent++
                        } catch (_: PortUnreachableException) {
                            lastPortUnreachableNs = System.nanoTime()
                            packetsDropped++
                        } catch (_: Exception) {
                            lastIoErrorNs = System.nanoTime()
                            packetsDropped++
                        }
                    }
                    OutputMode.WEB_OBS_LINK -> {
                        if (connectedWebClients.get() > 0) {
                            PacketFramers.stampWebCounterDirect(packetDirectBuf, samplesInPacket, frameCounter++)
                            webServer?.broadcastDirectFrame(packetDirectBuf, totalPacketLen)
                        } else {
                            frameCounter++
                        }
                        packetsSent++
                    }
                    OutputMode.WIRED_LINE_OUT -> {
                        val outTrackChannels = minOf(actualChannels, 2)
                        val wBuf = wiredStereoOutBuf!!
                        val srcStride = txChannels * 4
                        var outPos = 0
                        for (f in 0 until samplesInPacket) {
                            val base = f * srcStride
                            val ch0 = (packSrc.getFloat(base).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                            wBuf.putShort(outPos, ch0)
                            outPos += 2
                            if (outTrackChannels >= 2) {
                                // Send primary voice to both L/R when wired to PC mic-in
                                wBuf.putShort(outPos, ch0)
                                outPos += 2
                            }
                        }
                        wBuf.position(0)
                        wBuf.limit(outPos)
                        val written = audioTrack!!.write(wBuf, outPos, AudioTrack.WRITE_BLOCKING)
                        if (written > 0) packetsSent++ else packetsDropped++
                    }
                }

                val nowNs = System.nanoTime()

                // Fast 30Hz meter scan ONLY when UI is visible (zero extra CPU when screen is off)
                val uiVisible = StreamSessionState.isUiForegrounded.get()
                if (uiVisible && nowNs - lastMeterPushNs >= 33_000_000L) {
                    lastMeterPushNs = nowNs
                    if (StreamSessionState.clipResetRequested.compareAndSet(true, false)) {
                        meterScratch.resetClip()
                    }
                    PacketFramers.computeMetersDirect(
                        buf = packetDirectBuf,
                        offset = headerBytes,
                        lengthBytes = actualOutPayloadBytes,
                        channels = txChannels,
                        bitDepth = actualBitDepth,
                        scratch = meterScratch
                    )
                    StreamSessionState.publishMeters(
                        ch1PeakDb = meterScratch.peakDb[0],
                        ch2PeakDb = if (txChannels >= 2) meterScratch.peakDb[1] else meterScratch.peakDb[0],
                        ch1RmsDb = meterScratch.rmsDb[0],
                        ch2RmsDb = if (txChannels >= 2) meterScratch.rmsDb[1] else meterScratch.rmsDb[0],
                        ch1Clip = meterScratch.clipped[0],
                        ch2Clip = if (txChannels >= 2) meterScratch.clipped[1] else false
                    )
                }

                // 1Hz PC connection watchdog & auto-shutdown check (runs even when screen is OFF!)
                if (nowNs - lastWatchdogTickNs >= 1_000_000_000L) {
                    val elapsedSec = ((nowNs - lastWatchdogTickNs) / 1_000_000_000L).coerceAtLeast(1L)
                    lastWatchdogTickNs = nowNs

                    // Periodically re-send NOMIC_HELLO identity packet + drain NOMIC_ACK heartbeats from Windows PC
                    if (config.outputMode == OutputMode.RMIC_STUDIO_WIFI && udpChannel != null) {
                        if (helloPacketBytes != null && nowNs - lastHelloNs >= 5_000_000_000L) {
                            lastHelloNs = nowNs
                            helloPacketBytes.rewind()
                            runCatching { udpChannel.write(helloPacketBytes) }
                        }
                        try {
                            while (true) {
                                ackScratchBuf.clear()
                                val n = udpChannel.read(ackScratchBuf)
                                if (n > 0) {
                                    lastAckNs = nowNs
                                } else {
                                    break
                                }
                            }
                        } catch (_: PortUnreachableException) {
                            lastPortUnreachableNs = nowNs
                        } catch (_: Exception) {
                            // Ignore transient read errors
                        }
                    }

                    // Check Wi-Fi presence every 10s on wireless modes
                    if (config.outputMode != OutputMode.WIRED_LINE_OUT &&
                        nowNs - lastWifiCheckNs >= 10_000_000_000L
                    ) {
                        lastWifiCheckNs = nowNs
                        wifiUp = HardwareMicProber.findLocalWifiIpv4() != null
                    }

                    val recentPortUnreachable = lastPortUnreachableNs > 0L && (nowNs - lastPortUnreachableNs) < 12_000_000_000L
                    val recentIoError = lastIoErrorNs > 0L && (nowNs - lastIoErrorNs) < 12_000_000_000L

                    val pcConnected = when (config.outputMode) {
                        OutputMode.WEB_OBS_LINK -> wifiUp && connectedWebClients.get() > 0
                        OutputMode.RMIC_STUDIO_WIFI -> {
                            wifiUp && !recentPortUnreachable && !recentIoError &&
                                lastAckNs > 0L && (nowNs - lastAckNs) < 15_000_000_000L
                        }
                        OutputMode.VBAN_WIFI -> wifiUp && !recentPortUnreachable && !recentIoError
                        OutputMode.WIRED_LINE_OUT -> true
                    }

                    if (pcConnected) {
                        idleDisconnectSeconds = 0L
                    } else if (autoShutdownLimitSec > 0L) {
                        idleDisconnectSeconds += elapsedSec
                        if (idleDisconnectSeconds >= autoShutdownLimitSec) {
                            autoShutdownTriggered = true
                            isStreaming.set(false)
                            break
                        }
                    }

                    val shouldPushTelemetry = uiVisible ||
                        pcConnected != lastReportedPcConnected ||
                        (nowNs - lastUiTelemetryPushNs) >= 5_000_000_000L
                    if (shouldPushTelemetry) {
                        lastUiTelemetryPushNs = nowNs
                        lastReportedPcConnected = pcConnected
                        val uptimeSec = (nowNs - startNs) / 1_000_000_000L
                        StreamSessionState.updateTelemetry {
                            it.copy(
                                packetsSent = packetsSent,
                                packetsDropped = packetsDropped,
                                uptimeSeconds = uptimeSec,
                                connectedWebClients = connectedWebClients.get(),
                                isMeteringSuspended = !uiVisible,
                                isPcConnected = pcConnected,
                                idleDisconnectSeconds = idleDisconnectSeconds,
                                activeGainDb = studioProcessor.effectiveGainDb,
                                noiseReductionDb = studioProcessor.measuredNoiseReductionDb
                            )
                        }
                    }
                }
            }

            if (autoShutdownTriggered) {
                StreamSessionState.triggerAutoShutdown(
                    "Auto-shutdown: no PC connected for ${config.autoShutdownMinutes}m"
                )
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        } catch (e: Exception) {
            if (isStreaming.get()) {
                failStream("Link fault: ${e.message ?: e.javaClass.simpleName}")
            }
        } finally {
            runCatching { audioRecord?.stop() }
            runCatching { audioRecord?.release() }
            runCatching { audioTrack?.stop() }
            runCatching { audioTrack?.release() }
            runCatching { udpChannel?.close() }
        }
    }

    private data class CaptureSetup(
        val record: AudioRecord,
        val sourceLabel: String,
        val channels: Int,
        val sampleRateHz: Int,
        val captureEncoding: Int,
        val outputBitDepth: BitDepthOption,
        val fallbackNotice: String?,
        val alreadyStarted: Boolean = false
    )

    @SuppressLint("MissingPermission")
    private fun openAudioRecordWithFallback(
        config: StreamConfig,
        audioManager: AudioManager
    ): CaptureSetup? {
        val explicitDevice = config.preferredInputDeviceId?.let { id ->
            audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == id }
        }
        val preferredDevice = explicitDevice ?: if (config.primaryMicChoice == PrimaryMicChoice.REAR_CAM) {
            HardwareMicProber.findBuiltInInputDeviceForRole(
                audioManager,
                com.example.model.MicPhysicalRole.REAR_CAMERA
            )
        } else {
            null
        }
        val nativeFrames = audioManager
            .getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)
            ?.toIntOrNull() ?: 192

        val requestedBitDepth = if (config.outputMode == OutputMode.WIRED_LINE_OUT &&
            config.bitDepth == BitDepthOption.PCM_24_PACKED
        ) {
            BitDepthOption.PCM_16
        } else {
            config.bitDepth
        }

        val sourceAttempts = buildList {
            // Android OEM HALs typically only power on the rear camera mic under CAMCORDER
            if (config.primaryMicChoice == PrimaryMicChoice.REAR_CAM) {
                add(AudioSourceOption.CAMCORDER)
            }
            if (config.audioSource !in this) add(config.audioSource)
            if (AudioSourceOption.VOICE_RECOGNITION !in this) add(AudioSourceOption.VOICE_RECOGNITION)
            if (AudioSourceOption.CAMCORDER !in this) add(AudioSourceOption.CAMCORDER)
        }
        // Dynamically detect how many physical microphones this phone exposes (1..4)
        val detectedMicCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { audioManager.microphones.size }.getOrDefault(2).coerceIn(1, 4)
        } else {
            2
        }
        val channelAttempts = when (config.channelMode) {
            ChannelModeOption.MULTI_MIC_PROBE -> buildList {
                // Start from the device's actual detected mic count (e.g., 4->3->2->1 on 4-mic phones)
                for (c in detectedMicCount downTo 1) add(c)
                if (3 !in this) add(3)
                if (2 !in this) add(2)
                if (1 !in this) add(1)
            }
            ChannelModeOption.DUAL_MIC_STEREO -> listOf(2, 1)
            ChannelModeOption.MONO_PRIMARY -> listOf(1)
        }
        val bitDepthAttempts = buildList {
            add(requestedBitDepth)
            if (requestedBitDepth != BitDepthOption.PCM_16) add(BitDepthOption.PCM_16)
        }
        val rateAttempts = buildList {
            add(config.sampleRateHz)
            if (config.sampleRateHz != 48000) add(48000)
            if (config.sampleRateHz != 44100) add(44100)
        }

        val notes = mutableListOf<String>()
        for (source in sourceAttempts) {
            val androidSource = when (source) {
                AudioSourceOption.UNPROCESSED -> MediaRecorder.AudioSource.UNPROCESSED
                AudioSourceOption.VOICE_RECOGNITION -> MediaRecorder.AudioSource.VOICE_RECOGNITION
                AudioSourceOption.CAMCORDER -> MediaRecorder.AudioSource.CAMCORDER
            }
            channelLoop@ for (channels in channelAttempts) {
                for (bitDepth in bitDepthAttempts) {
                    // Always prefer 32-bit float capture FIRST so digital headroom has zero quantization noise
                    val encodingAttempts = if (bitDepth == BitDepthOption.PCM_16) {
                        listOf(AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_16BIT)
                    } else {
                        listOf(AudioFormat.ENCODING_PCM_FLOAT)
                    }
                    for (captureEncoding in encodingAttempts) {
                        for (rate in rateAttempts) {
                            val record = tryBuildAudioRecord(
                                androidSource = androidSource,
                                sampleRate = rate,
                                channels = channels,
                                encoding = captureEncoding,
                                nativeFrames = nativeFrames,
                                preferredDevice = preferredDevice,
                                primaryMicChoice = config.primaryMicChoice
                            )
                            if (record != null) {
                                var startedForProbe = false
                                if (channels >= 3) {
                                    // Verify the OEM HAL actually delivers live signal on Ch3+ instead of zero-filling it (-∞ dB)
                                    startedForProbe = true
                                    val thirdMicAlive = probeHighChannelsAlive(record, channels, captureEncoding)
                                    if (!thirdMicAlive) {
                                        runCatching { record.stop() }
                                        runCatching { record.release() }
                                        if ("HAL muted 3rd mic" !in notes) {
                                            notes.add("HAL muted 3rd mic")
                                        }
                                        // Skip trying other rates/depths at this dead channel count; fall back to 2ch immediately
                                        continue@channelLoop
                                    }
                                }
                                if (source != config.audioSource) notes.add("HAL -> ${source.label}")
                                if (channels != config.channelMode.requestedChannels) notes.add("${channels}ch")
                                if (bitDepth != config.bitDepth) notes.add(bitDepth.label)
                                if (rate != config.sampleRateHz) notes.add("${rate / 1000}kHz")
                                return CaptureSetup(
                                    record = record,
                                    sourceLabel = source.label,
                                    channels = channels,
                                    sampleRateHz = rate,
                                    captureEncoding = captureEncoding,
                                    outputBitDepth = bitDepth,
                                    fallbackNotice = notes.takeIf { it.isNotEmpty() }?.joinToString(" · "),
                                    alreadyStarted = startedForProbe
                                )
                            }
                        }
                    }
                }
            }
        }
        return null
    }

    /**
     * Reads ~60 ms of warm-up audio on 3ch+ streams to confirm the OEM HAL actually routes a real
     * ADC capsule into channel index 2+ (many Android HALs accept 3ch open but zero-fill Ch3 as 0.0f).
     */
    private fun probeHighChannelsAlive(
        record: AudioRecord,
        channels: Int,
        encoding: Int
    ): Boolean {
        return runCatching {
            record.startRecording()
            val isFloat = encoding == AudioFormat.ENCODING_PCM_FLOAT
            val probeFrames = 512
            val probeBytes = probeFrames * channels * (if (isFloat) 4 else 2)
            val probeBuf = ByteBuffer.allocateDirect(probeBytes).order(ByteOrder.LITTLE_ENDIAN)
            var ch0Max = 0f
            var hiChMax = 0f

            // Sample ~64 ms (6 x 512 frames @ 48 kHz) so ADC startup settle completes
            repeat(6) {
                probeBuf.clear()
                val n = record.read(probeBuf, probeBytes, AudioRecord.READ_BLOCKING)
                if (n > 0) {
                    val frames = if (isFloat) (n ushr 2) / channels else (n ushr 1) / channels
                    for (f in 0 until frames) {
                        for (c in 0 until channels) {
                            val v = if (isFloat) {
                                kotlin.math.abs(probeBuf.getFloat((f * channels + c) * 4))
                            } else {
                                kotlin.math.abs(probeBuf.getShort((f * channels + c) * 2) / 32768f)
                            }
                            if (c == 0 && v > ch0Max) ch0Max = v
                            if (c >= 2 && v > hiChMax) hiChMax = v
                        }
                    }
                    if (hiChMax > 1e-6f) return@runCatching true
                }
            }
            // Alive if Ch3+ has any non-zero ADC signal (even pure thermal floor is > 1e-5)
            hiChMax > 1e-6f || ch0Max <= 1e-7f
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    private fun tryBuildAudioRecord(
        androidSource: Int,
        sampleRate: Int,
        channels: Int,
        encoding: Int,
        nativeFrames: Int,
        preferredDevice: AudioDeviceInfo?,
        primaryMicChoice: PrimaryMicChoice
    ): AudioRecord? {
        return runCatching {
            val formatBuilder = AudioFormat.Builder()
                .setEncoding(encoding)
                .setSampleRate(sampleRate)

            val bytesPerFrame = channels * (if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2)
            val burstAlignedBuf = nativeFrames * bytesPerFrame * 4

            val bufSize = if (channels > 2) {
                formatBuilder.setChannelIndexMask((1 shl channels) - 1)
                maxOf(burstAlignedBuf, 8192)
            } else {
                val mask = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
                formatBuilder.setChannelMask(mask)
                val minBuf = AudioRecord.getMinBufferSize(sampleRate, mask, encoding)
                if (minBuf <= 0) return null
                maxOf(minBuf * 2, burstAlignedBuf)
            }

            val record = AudioRecord.Builder()
                .setAudioSource(androidSource)
                .setAudioFormat(formatBuilder.build())
                .setBufferSizeInBytes(bufSize)
                .build()

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                return null
            }
            if (preferredDevice != null) {
                record.preferredDevice = preferredDevice
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val dir = when (primaryMicChoice) {
                    PrimaryMicChoice.REAR_CAM -> MicrophoneDirection.MIC_DIRECTION_AWAY_FROM_USER
                    PrimaryMicChoice.BOTTOM, PrimaryMicChoice.AUTO -> MicrophoneDirection.MIC_DIRECTION_TOWARDS_USER
                    PrimaryMicChoice.TOP -> MicrophoneDirection.MIC_DIRECTION_UNSPECIFIED
                }
                runCatching { record.setPreferredMicrophoneDirection(dir) }
            }
            record
        }.getOrNull()
    }

    private fun buildLowLatencyAudioTrack(
        sampleRateHz: Int,
        channels: Int,
        captureEncoding: Int,
        wiredDevice: AudioDeviceInfo
    ): AudioTrack {
        val outMask = if (channels >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val minBuf = AudioTrack.getMinBufferSize(sampleRateHz, outMask, captureEncoding).coerceAtLeast(2048)

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(sampleRateHz)
            .setEncoding(captureEncoding)
            .setChannelMask(outMask)
            .build()

        val builder = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }
        return builder.build().apply {
            preferredDevice = wiredDevice
        }
    }

    private fun registerWiredDisconnectGuard(audioManager: AudioManager, expectedDeviceId: Int) {
        unregisterWiredCallback()
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (removedDevices.any { it.id == expectedDeviceId }) {
                    isStreaming.set(false)
                    StreamSessionState.updateTelemetry {
                        it.copy(
                            status = StreamStatus.ERROR,
                            errorMessage = "Cable unplugged — stopped to prevent speaker feedback."
                        )
                    }
                    stopSelf()
                }
            }
        }
        audioDeviceCallback = cb
        audioManager.registerAudioDeviceCallback(cb, null)
    }

    private fun unregisterWiredCallback() {
        val cb = audioDeviceCallback ?: return
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        runCatching { audioManager.unregisterAudioDeviceCallback(cb) }
        audioDeviceCallback = null
    }

    private fun failStream(message: String) {
        isStreaming.set(false)
        StreamSessionState.updateTelemetry {
            it.copy(
                status = StreamStatus.ERROR,
                errorMessage = message
            )
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks(mode: OutputMode) {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NoMicNoWorries::AudioPassthrough").apply {
            setReferenceCounted(false)
            acquire(8 * 60 * 60 * 1000L)
        }

        if (mode != OutputMode.WIRED_LINE_OUT) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(lockMode, "NoMicNoWorries::LowLatencyWifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wifiLock = null
        wakeLock = null
    }

    private fun resolveEndpointLabel(config: StreamConfig): String = when (config.outputMode) {
        OutputMode.VBAN_WIFI -> "${config.targetIp}:${config.port}"
        OutputMode.RMIC_STUDIO_WIFI -> "${config.targetIp}:${config.port}"
        OutputMode.WEB_OBS_LINK -> {
            val ip = HardwareMicProber.findLocalWifiIpv4() ?: "phone-ip"
            "http://$ip:${config.port}"
        }
        OutputMode.WIRED_LINE_OUT -> "Wired Line-Out"
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            mgr.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(modeTitle: String, endpoint: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, MicStreamService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("NoMic NoWorries · ON AIR ($modeTitle)")
            .setContentText(endpoint)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openIntent)
            .addAction(
                android.R.drawable.ic_media_pause,
                getString(R.string.notification_stop_action),
                stopIntent
            )
            .build()
    }

    private fun extractConfig(intent: Intent): StreamConfig {
        val mode = intent.getStringExtra(EXTRA_MODE)
            ?.let { runCatching { OutputMode.valueOf(it) }.getOrNull() }
            ?: OutputMode.VBAN_WIFI
        val source = intent.getStringExtra(EXTRA_SOURCE)
            ?.let { runCatching { AudioSourceOption.valueOf(it) }.getOrNull() }
            ?: AudioSourceOption.VOICE_RECOGNITION
        val chMode = intent.getStringExtra(EXTRA_CHANNEL_MODE)
            ?.let { runCatching { ChannelModeOption.valueOf(it) }.getOrNull() }
            ?: ChannelModeOption.DUAL_MIC_STEREO
        val bitDepth = intent.getStringExtra(EXTRA_BIT_DEPTH)
            ?.let { runCatching { BitDepthOption.valueOf(it) }.getOrNull() }
            ?: BitDepthOption.PCM_24_PACKED
        val deviceId = intent.getIntExtra(EXTRA_DEVICE_ID, -1).takeIf { it >= 0 }
        val primaryMic = intent.getStringExtra(EXTRA_PRIMARY_MIC)
            ?.let { runCatching { PrimaryMicChoice.valueOf(it) }.getOrNull() }
            ?: PrimaryMicChoice.AUTO
        val phoneDsp = intent.getStringExtra(EXTRA_PHONE_DSP_MODE)
            ?.let { runCatching { PhoneDspMode.valueOf(it) }.getOrNull() }
            ?: PhoneDspMode.OFF

        return StreamConfig(
            outputMode = mode,
            targetIp = intent.getStringExtra(EXTRA_TARGET_IP) ?: "192.168.1.100",
            port = intent.getIntExtra(EXTRA_PORT, mode.defaultPort),
            streamName = intent.getStringExtra(EXTRA_STREAM_NAME) ?: "NoMic",
            audioSource = source,
            channelMode = chMode,
            sampleRateHz = intent.getIntExtra(EXTRA_SAMPLE_RATE, 48000),
            bitDepth = bitDepth,
            samplesPerPacket = intent.getIntExtra(EXTRA_SAMPLES_PER_PACKET, 192),
            preferredInputDeviceId = deviceId,
            preampGainDb = intent.getIntExtra(EXTRA_PREAMP_GAIN_DB, 0),
            autoLevelBoost = intent.getBooleanExtra(EXTRA_AUTO_LEVEL, false),
            primaryMicChoice = primaryMic,
            phoneDspMode = phoneDsp,
            autoShutdownMinutes = intent.getIntExtra(EXTRA_AUTO_SHUTDOWN_MINUTES, 30),
            phoneDeviceId = intent.getStringExtra(EXTRA_PHONE_DEVICE_ID) ?: ""
        )
    }

    companion object {
        private const val CHANNEL_ID = "nomic_noworries_stream_channel"
        private const val NOTIFICATION_ID = 4801

        const val ACTION_START = "com.example.audio.ACTION_START"
        const val ACTION_STOP = "com.example.audio.ACTION_STOP"

        private const val EXTRA_MODE = "extra_mode"
        private const val EXTRA_TARGET_IP = "extra_target_ip"
        private const val EXTRA_PORT = "extra_port"
        private const val EXTRA_STREAM_NAME = "extra_stream_name"
        private const val EXTRA_SOURCE = "extra_source"
        private const val EXTRA_CHANNEL_MODE = "extra_channel_mode"
        private const val EXTRA_SAMPLE_RATE = "extra_sample_rate"
        private const val EXTRA_BIT_DEPTH = "extra_bit_depth"
        private const val EXTRA_SAMPLES_PER_PACKET = "extra_samples_per_packet"
        private const val EXTRA_DEVICE_ID = "extra_device_id"
        private const val EXTRA_PREAMP_GAIN_DB = "extra_preamp_gain_db"
        private const val EXTRA_AUTO_LEVEL = "extra_auto_level"
        private const val EXTRA_PRIMARY_MIC = "extra_primary_mic"
        private const val EXTRA_PHONE_DSP_MODE = "extra_phone_dsp_mode"
        private const val EXTRA_AUTO_SHUTDOWN_MINUTES = "extra_auto_shutdown_minutes"
        private const val EXTRA_PHONE_DEVICE_ID = "extra_phone_device_id"

        fun createStartIntent(context: Context, config: StreamConfig): Intent {
            return Intent(context, MicStreamService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_MODE, config.outputMode.name)
                putExtra(EXTRA_TARGET_IP, config.targetIp)
                putExtra(EXTRA_PORT, config.port)
                putExtra(EXTRA_STREAM_NAME, config.streamName)
                putExtra(EXTRA_SOURCE, config.audioSource.name)
                putExtra(EXTRA_CHANNEL_MODE, config.channelMode.name)
                putExtra(EXTRA_SAMPLE_RATE, config.sampleRateHz)
                putExtra(EXTRA_BIT_DEPTH, config.bitDepth.name)
                putExtra(EXTRA_SAMPLES_PER_PACKET, config.samplesPerPacket)
                putExtra(EXTRA_DEVICE_ID, config.preferredInputDeviceId ?: -1)
                putExtra(EXTRA_PREAMP_GAIN_DB, config.preampGainDb)
                putExtra(EXTRA_AUTO_LEVEL, config.autoLevelBoost)
                putExtra(EXTRA_PRIMARY_MIC, config.primaryMicChoice.name)
                putExtra(EXTRA_PHONE_DSP_MODE, config.phoneDspMode.name)
                putExtra(EXTRA_AUTO_SHUTDOWN_MINUTES, config.autoShutdownMinutes)
                putExtra(EXTRA_PHONE_DEVICE_ID, config.phoneDeviceId)
            }
        }
    }
}
