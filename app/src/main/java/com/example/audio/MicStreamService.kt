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
import com.example.model.StreamConfig
import com.example.model.StreamStatus
import com.example.model.StreamTelemetry
import java.net.InetSocketAddress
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
        if (StreamSessionState.telemetry.value.status != StreamStatus.ERROR) {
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
        }, "RawMic-ZeroCopyEngine").apply {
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

            // Connected NIO DatagramChannel with WMM AC_VO (DSCP EF 0xB8) QoS priority
            when (config.outputMode) {
                OutputMode.VBAN_WIFI, OutputMode.RMIC_STUDIO_WIFI -> {
                    val targetPort = config.port.coerceIn(1024, 65535)
                    udpChannel = DatagramChannel.open().apply {
                        configureBlocking(true)
                        runCatching { setOption(StandardSocketOptions.IP_TOS, 0xB8) }
                        runCatching { setOption(StandardSocketOptions.SO_SNDBUF, 32768) }
                        connect(InetSocketAddress(config.targetIp.trim(), targetPort))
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
                    audioTrack = buildLowLatencyAudioTrack(
                        sampleRateHz = actualRate,
                        channels = actualChannels,
                        captureEncoding = captureEncoding,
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

            val captureBytesPerSample = if (captureEncoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
            val readPayloadBytes = samplesPerPacket * actualChannels * captureBytesPerSample
            val outPayloadBytes = samplesPerPacket * actualChannels * actualBitDepth.bytesPerSample
            val needsPack24 = actualBitDepth == BitDepthOption.PCM_24_PACKED &&
                captureEncoding == AudioFormat.ENCODING_PCM_FLOAT

            // Single off-heap Direct ByteBuffer for header + payload (zero heap copy!)
            val packetDirectBuf = ByteBuffer.allocateDirect(headerBytes + maxOf(readPayloadBytes, outPayloadBytes))
                .order(ByteOrder.LITTLE_ENDIAN)

            // Direct slice pointing right after headerBytes so AudioRecord writes straight into packet payload
            packetDirectBuf.position(headerBytes)
            val payloadSlice = packetDirectBuf.slice().order(ByteOrder.LITTLE_ENDIAN)
            packetDirectBuf.position(0)

            // Only allocated if packing 32-bit float -> 24-bit int
            val floatScratchBuf = if (needsPack24) {
                ByteBuffer.allocateDirect(readPayloadBytes).order(ByteOrder.LITTLE_ENDIAN)
            } else {
                null
            }

            // Pre-stamp invariant header bytes ONCE outside the hot loop!
            val streamNameBytes = config.streamName.take(16).ifBlank { "RawMic" }.toByteArray(Charsets.US_ASCII)
            when (config.outputMode) {
                OutputMode.VBAN_WIFI -> PacketFramers.initVbanHeaderDirect(
                    dest = packetDirectBuf,
                    sampleRateHz = actualRate,
                    samplesPerFrame = samplesPerPacket,
                    channels = actualChannels,
                    bitDepth = actualBitDepth,
                    streamNameBytes = streamNameBytes
                )
                OutputMode.RMIC_STUDIO_WIFI -> PacketFramers.initRmicHeaderDirect(
                    dest = packetDirectBuf,
                    sampleRateHz = actualRate,
                    samplesPerFrame = samplesPerPacket,
                    channels = actualChannels,
                    bitDepth = actualBitDepth,
                    isUnprocessed = isUnprocessed
                )
                OutputMode.WEB_OBS_LINK -> PacketFramers.initWebHeaderDirect(
                    dest = packetDirectBuf,
                    sampleRateHz = actualRate,
                    samplesPerFrame = samplesPerPacket,
                    channels = actualChannels,
                    bitDepth = actualBitDepth
                )
                OutputMode.WIRED_LINE_OUT -> Unit
            }

            val meterScratch = PacketFramers.MeterScratch(actualChannels.coerceAtLeast(2))
            val startNs = System.nanoTime()
            var frameCounter = 0
            var packetsSent = 0L
            var packetsDropped = 0L
            var lastMeterPushNs = startNs
            var lastStatsPushNs = startNs
            val bitrateKbps = ((actualRate.toLong() * actualChannels * actualBitDepth.bytesPerSample * 8L) / 1000L).toInt()
            val frameDurationMs = (samplesPerPacket.toFloat() / actualRate.toFloat()) * 1000f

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
                    fallbackNotice = captureSetup.fallbackNotice,
                    errorMessage = null,
                    currentBitrateKbps = bitrateKbps,
                    packetIntervalMs = frameDurationMs
                )
            }

            audioRecord.startRecording()

            // === ULTRA-TIGHT ZERO-COPY HOT LOOP ===
            while (isStreaming.get()) {
                val actualOutPayloadBytes: Int
                if (needsPack24) {
                    val fBuf = floatScratchBuf!!
                    fBuf.clear()
                    val readBytes = audioRecord.read(fBuf, readPayloadBytes, AudioRecord.READ_BLOCKING)
                    if (readBytes <= 0) {
                        packetsDropped++
                        continue
                    }
                    actualOutPayloadBytes = PacketFramers.packFloatToInt24Direct(
                        src = fBuf,
                        sampleCountTotal = readBytes ushr 2,
                        dest = packetDirectBuf,
                        destOffset = headerBytes
                    )
                } else {
                    payloadSlice.clear()
                    val readBytes = audioRecord.read(payloadSlice, readPayloadBytes, AudioRecord.READ_BLOCKING)
                    if (readBytes <= 0) {
                        packetsDropped++
                        continue
                    }
                    actualOutPayloadBytes = readBytes
                }

                val samplesInPacket = actualOutPayloadBytes / (actualChannels * actualBitDepth.bytesPerSample)
                if (samplesInPacket <= 0) continue
                val totalPacketLen = headerBytes + actualOutPayloadBytes

                when (config.outputMode) {
                    OutputMode.VBAN_WIFI -> {
                        PacketFramers.stampVbanCounterDirect(packetDirectBuf, samplesInPacket, frameCounter++)
                        packetDirectBuf.position(0)
                        packetDirectBuf.limit(totalPacketLen)
                        try {
                            udpChannel!!.write(packetDirectBuf)
                            packetsSent++
                        } catch (_: Exception) {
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
                        } catch (_: Exception) {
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
                        payloadSlice.position(0)
                        payloadSlice.limit(actualOutPayloadBytes)
                        val written = audioTrack!!.write(payloadSlice, actualOutPayloadBytes, AudioTrack.WRITE_BLOCKING)
                        if (written > 0) packetsSent++ else packetsDropped++
                    }
                }

                // Decoupled UI updates:
                // - Fast meter stream (~30 Hz) ONLY when screen is ON (skipped completely when screen off!)
                // - Slow telemetry counters (1 Hz) so main UI never recomposes unnecessarily
                val nowNs = System.nanoTime()
                if (StreamSessionState.isUiForegrounded.get()) {
                    if (nowNs - lastMeterPushNs >= 33_000_000L) {
                        lastMeterPushNs = nowNs
                        if (StreamSessionState.clipResetRequested.compareAndSet(true, false)) {
                            meterScratch.resetClip()
                        }
                        PacketFramers.computeMetersDirect(
                            buf = packetDirectBuf,
                            offset = headerBytes,
                            lengthBytes = actualOutPayloadBytes,
                            channels = actualChannels,
                            bitDepth = actualBitDepth,
                            scratch = meterScratch
                        )
                        StreamSessionState.publishMeters(
                            ch1PeakDb = meterScratch.peakDb[0],
                            ch2PeakDb = if (actualChannels >= 2) meterScratch.peakDb[1] else meterScratch.peakDb[0],
                            ch1RmsDb = meterScratch.rmsDb[0],
                            ch2RmsDb = if (actualChannels >= 2) meterScratch.rmsDb[1] else meterScratch.rmsDb[0],
                            ch1Clip = meterScratch.clipped[0],
                            ch2Clip = if (actualChannels >= 2) meterScratch.clipped[1] else false
                        )
                    }
                    if (nowNs - lastStatsPushNs >= 1_000_000_000L) {
                        lastStatsPushNs = nowNs
                        val uptimeSec = (nowNs - startNs) / 1_000_000_000L
                        StreamSessionState.updateTelemetry {
                            it.copy(
                                packetsSent = packetsSent,
                                packetsDropped = packetsDropped,
                                uptimeSeconds = uptimeSec,
                                connectedWebClients = connectedWebClients.get(),
                                isMeteringSuspended = false
                            )
                        }
                    }
                }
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
        val fallbackNotice: String?
    )

    @SuppressLint("MissingPermission")
    private fun openAudioRecordWithFallback(
        config: StreamConfig,
        audioManager: AudioManager
    ): CaptureSetup? {
        val preferredDevice = config.preferredInputDeviceId?.let { id ->
            audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == id }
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
            add(config.audioSource)
            if (config.audioSource != AudioSourceOption.VOICE_RECOGNITION) add(AudioSourceOption.VOICE_RECOGNITION)
            if (config.audioSource != AudioSourceOption.CAMCORDER) add(AudioSourceOption.CAMCORDER)
        }
        val channelAttempts = when (config.channelMode) {
            ChannelModeOption.MULTI_MIC_PROBE -> listOf(4, 2, 1)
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
            for (channels in channelAttempts) {
                for (bitDepth in bitDepthAttempts) {
                    val captureEncoding = when (bitDepth) {
                        BitDepthOption.PCM_16 -> AudioFormat.ENCODING_PCM_16BIT
                        BitDepthOption.PCM_24_PACKED, BitDepthOption.PCM_32_FLOAT -> AudioFormat.ENCODING_PCM_FLOAT
                    }
                    for (rate in rateAttempts) {
                        val record = tryBuildAudioRecord(
                            androidSource = androidSource,
                            sampleRate = rate,
                            channels = channels,
                            encoding = captureEncoding,
                            nativeFrames = nativeFrames,
                            preferredDevice = preferredDevice
                        )
                        if (record != null) {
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
                                fallbackNotice = notes.takeIf { it.isNotEmpty() }?.joinToString(" · ")
                            )
                        }
                    }
                }
            }
        }
        return null
    }

    @SuppressLint("MissingPermission")
    private fun tryBuildAudioRecord(
        androidSource: Int,
        sampleRate: Int,
        channels: Int,
        encoding: Int,
        nativeFrames: Int,
        preferredDevice: AudioDeviceInfo?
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
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RawMicLink::AudioPassthrough").apply {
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
            wifiLock = wm.createWifiLock(lockMode, "RawMicLink::LowLatencyWifi").apply {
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
            .setContentTitle("RawMic Link · ON AIR ($modeTitle)")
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
            ?: AudioSourceOption.UNPROCESSED
        val chMode = intent.getStringExtra(EXTRA_CHANNEL_MODE)
            ?.let { runCatching { ChannelModeOption.valueOf(it) }.getOrNull() }
            ?: ChannelModeOption.DUAL_MIC_STEREO
        val bitDepth = intent.getStringExtra(EXTRA_BIT_DEPTH)
            ?.let { runCatching { BitDepthOption.valueOf(it) }.getOrNull() }
            ?: BitDepthOption.PCM_16
        val deviceId = intent.getIntExtra(EXTRA_DEVICE_ID, -1).takeIf { it >= 0 }

        return StreamConfig(
            outputMode = mode,
            targetIp = intent.getStringExtra(EXTRA_TARGET_IP) ?: "192.168.1.100",
            port = intent.getIntExtra(EXTRA_PORT, mode.defaultPort),
            streamName = intent.getStringExtra(EXTRA_STREAM_NAME) ?: "RawMic",
            audioSource = source,
            channelMode = chMode,
            sampleRateHz = intent.getIntExtra(EXTRA_SAMPLE_RATE, 48000),
            bitDepth = bitDepth,
            samplesPerPacket = intent.getIntExtra(EXTRA_SAMPLES_PER_PACKET, 128),
            preferredInputDeviceId = deviceId
        )
    }

    companion object {
        private const val CHANNEL_ID = "rawmic_link_stream_channel"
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
            }
        }
    }
}
