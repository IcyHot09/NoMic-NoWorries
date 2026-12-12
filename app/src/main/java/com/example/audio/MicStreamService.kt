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
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
                    errorMessage = "Microphone permission not granted."
                )
            }
            stopSelf()
            return
        }

        // Stop any existing stream before restarting cleanly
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
                    errorMessage = "Failed to start foreground microphone service: ${e.message}"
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
            runCaptureAndDispatchLoop(config, endpointLabel)
        }, "RawMic-AudioEngine").apply {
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
    private fun runCaptureAndDispatchLoop(config: StreamConfig, endpointLabel: String) {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        var audioRecord: AudioRecord? = null
        var udpSocket: DatagramSocket? = null
        var audioTrack: AudioTrack? = null

        try {
            // 1. Validate Wired Line-Out safety before opening mic
            val wiredOutputDevice: AudioDeviceInfo? = if (config.outputMode == OutputMode.WIRED_LINE_OUT) {
                val found = HardwareMicProber.findWiredOutputDevice(audioManager)
                if (found == null) {
                    failStream("No wired 3.5mm or USB-C DAC detected. Plug in a cable to prevent loudspeaker feedback.")
                    return
                }
                registerWiredDisconnectGuard(audioManager, found.id)
                found
            } else {
                null
            }

            // 2. Open AudioRecord via graceful HAL fallback ladder
            val captureSetup = openAudioRecordWithFallback(config, audioManager)
            if (captureSetup == null) {
                failStream("Unable to initialize Android AudioRecord on this device HAL.")
                return
            }
            audioRecord = captureSetup.record

            val actualChannels = captureSetup.channels
            val actualBitDepth = captureSetup.outputBitDepth
            val captureEncoding = captureSetup.captureEncoding
            val actualRate = captureSetup.sampleRateHz
            val samplesPerPacket = config.samplesPerPacket.coerceIn(64, 256)
            val isUnprocessed = captureSetup.sourceLabel == AudioSourceOption.UNPROCESSED.label

            // 3. Configure active output sink
            var targetAddress: InetAddress? = null
            var targetPort = config.port
            when (config.outputMode) {
                OutputMode.VBAN_WIFI, OutputMode.RMIC_STUDIO_WIFI -> {
                    targetAddress = InetAddress.getByName(config.targetIp.trim())
                    targetPort = config.port.coerceIn(1024, 65535)
                    udpSocket = DatagramSocket().apply {
                        trafficClass = 0xB8 // DSCP EF (Expedited Forwarding for real-time audio)
                        sendBufferSize = 65536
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

            // 4. Pre-allocate zero-GC buffers
            val captureBytesPerSample = if (captureEncoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
            val readPayloadBytes = samplesPerPacket * actualChannels * captureBytesPerSample
            val directCaptureBuf = ByteBuffer.allocateDirect(readPayloadBytes)

            val headerBytes = when (config.outputMode) {
                OutputMode.VBAN_WIFI -> PacketFramers.VBAN_HEADER_SIZE
                OutputMode.RMIC_STUDIO_WIFI -> PacketFramers.RMIC_HEADER_SIZE
                OutputMode.WEB_OBS_LINK -> PacketFramers.WEB_HEADER_SIZE
                OutputMode.WIRED_LINE_OUT -> 0
            }
            val outputPayloadBytes = samplesPerPacket * actualChannels * actualBitDepth.bytesPerSample
            val packetBuffer = ByteArray(headerBytes + outputPayloadBytes)
            val streamNameBytes = config.streamName.take(16).ifBlank { "RawMic" }.toByteArray(Charsets.US_ASCII)
            val datagramPacket = if (targetAddress != null) {
                DatagramPacket(packetBuffer, packetBuffer.size, targetAddress, targetPort)
            } else {
                null
            }

            val peakDb = FloatArray(actualChannels.coerceAtLeast(2)) { -60f }
            val rmsDb = FloatArray(actualChannels.coerceAtLeast(2)) { -60f }
            val clipped = BooleanArray(actualChannels.coerceAtLeast(2)) { false }

            val startNs = System.nanoTime()
            var frameCounter = 0
            var packetsSent = 0L
            var packetsDropped = 0L
            var lastUiPushNs = startNs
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
                    packetIntervalMs = frameDurationMs,
                    channelPeakDb = List(actualChannels.coerceAtLeast(2)) { -60f },
                    channelRmsDb = List(actualChannels.coerceAtLeast(2)) { -60f },
                    channelClipped = List(actualChannels.coerceAtLeast(2)) { false }
                )
            }

            audioRecord.startRecording()

            // 5. Tight real-time zero-DSP passthrough hot loop
            while (isStreaming.get()) {
                directCaptureBuf.clear()
                val readBytes = audioRecord.read(
                    directCaptureBuf,
                    readPayloadBytes,
                    AudioRecord.READ_BLOCKING
                )
                if (readBytes <= 0) {
                    packetsDropped++
                    continue
                }

                // Move / pack captured bytes directly into output payload slice
                val actualOutPayloadBytes: Int = if (actualBitDepth == BitDepthOption.PCM_24_PACKED &&
                    captureEncoding == AudioFormat.ENCODING_PCM_FLOAT
                ) {
                    val sampleTotal = readBytes / 4
                    PacketFramers.packFloatToInt24LE(
                        src = directCaptureBuf,
                        sampleCountTotal = sampleTotal,
                        dest = packetBuffer,
                        destOffset = headerBytes
                    )
                } else {
                    directCaptureBuf.position(0)
                    directCaptureBuf.get(packetBuffer, headerBytes, readBytes)
                    readBytes
                }

                val samplesInThisPacket = actualOutPayloadBytes / (actualChannels * actualBitDepth.bytesPerSample)
                if (samplesInThisPacket <= 0) continue

                when (config.outputMode) {
                    OutputMode.VBAN_WIFI -> {
                        PacketFramers.writeVbanHeader(
                            dest = packetBuffer,
                            sampleRateHz = actualRate,
                            samplesPerFrame = samplesInThisPacket,
                            channels = actualChannels,
                            bitDepth = actualBitDepth,
                            streamNameBytes = streamNameBytes,
                            frameCounter = frameCounter++
                        )
                        try {
                            datagramPacket!!.length = headerBytes + actualOutPayloadBytes
                            udpSocket!!.send(datagramPacket)
                            packetsSent++
                        } catch (_: Exception) {
                            packetsDropped++
                        }
                    }
                    OutputMode.RMIC_STUDIO_WIFI -> {
                        val tsUs = ((System.nanoTime() - startNs) / 1000L).toInt()
                        PacketFramers.writeRmicHeader(
                            dest = packetBuffer,
                            sampleRateHz = actualRate,
                            samplesPerFrame = samplesInThisPacket,
                            channels = actualChannels,
                            bitDepth = actualBitDepth,
                            isUnprocessed = isUnprocessed,
                            sequenceNumber = frameCounter++,
                            timestampUs = tsUs
                        )
                        try {
                            datagramPacket!!.length = headerBytes + actualOutPayloadBytes
                            udpSocket!!.send(datagramPacket)
                            packetsSent++
                        } catch (_: Exception) {
                            packetsDropped++
                        }
                    }
                    OutputMode.WEB_OBS_LINK -> {
                        PacketFramers.writeWebFrameHeader(
                            dest = packetBuffer,
                            sampleRateHz = actualRate,
                            samplesPerFrame = samplesInThisPacket,
                            channels = actualChannels,
                            bitDepth = actualBitDepth,
                            sequenceNumber = frameCounter++
                        )
                        webServer?.broadcastBinaryFrame(packetBuffer, headerBytes + actualOutPayloadBytes)
                        packetsSent++
                    }
                    OutputMode.WIRED_LINE_OUT -> {
                        directCaptureBuf.position(0)
                        directCaptureBuf.limit(readBytes)
                        val written = audioTrack!!.write(
                            directCaptureBuf,
                            readBytes,
                            AudioTrack.WRITE_BLOCKING
                        )
                        if (written > 0) packetsSent++ else packetsDropped++
                    }
                }

                // Throttled UI telemetry push (~30 Hz) ONLY when UI is foregrounded.
                // When screen is off / backgrounded, skip peak scanning completely (zero extra CPU).
                val nowNs = System.nanoTime()
                val uiVisible = StreamSessionState.isUiForegrounded.get()
                val pushIntervalNs = if (uiVisible) 33_000_000L else 2_000_000_000L

                if (nowNs - lastUiPushNs >= pushIntervalNs) {
                    lastUiPushNs = nowNs
                    if (StreamSessionState.clipResetRequested.compareAndSet(true, false)) {
                        clipped.fill(false)
                    }
                    if (uiVisible) {
                        PacketFramers.computeMeters(
                            payload = packetBuffer,
                            offset = headerBytes,
                            lengthBytes = actualOutPayloadBytes,
                            channels = actualChannels,
                            bitDepth = actualBitDepth,
                            outPeakDb = peakDb,
                            outRmsDb = rmsDb,
                            outClipped = clipped
                        )
                    }
                    val uptimeSec = (nowNs - startNs) / 1_000_000_000L
                    val peakList = peakDb.toList()
                    val rmsList = rmsDb.toList()
                    val clipList = clipped.toList()
                    StreamSessionState.updateTelemetry {
                        it.copy(
                            packetsSent = packetsSent,
                            packetsDropped = packetsDropped,
                            uptimeSeconds = uptimeSec,
                            channelPeakDb = peakList,
                            channelRmsDb = rmsList,
                            channelClipped = clipList,
                            connectedWebClients = connectedWebClients.get(),
                            isMeteringSuspended = !uiVisible
                        )
                    }
                }
            }
        } catch (e: Exception) {
            if (isStreaming.get()) {
                failStream("Stream error: ${e.message ?: e.javaClass.simpleName}")
            }
        } finally {
            runCatching { audioRecord?.stop() }
            runCatching { audioRecord?.release() }
            runCatching { audioTrack?.stop() }
            runCatching { audioTrack?.release() }
            runCatching { udpSocket?.close() }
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

        // Wired Line-Out uses direct AudioRecord -> AudioTrack encoding (16-bit or 32-bit float)
        val requestedBitDepth = if (config.outputMode == OutputMode.WIRED_LINE_OUT &&
            config.bitDepth == BitDepthOption.PCM_24_PACKED
        ) {
            BitDepthOption.PCM_16
        } else {
            config.bitDepth
        }

        val sourceAttempts = buildList {
            add(config.audioSource)
            if (config.audioSource != AudioSourceOption.VOICE_RECOGNITION) {
                add(AudioSourceOption.VOICE_RECOGNITION)
            }
            if (config.audioSource != AudioSourceOption.CAMCORDER) {
                add(AudioSourceOption.CAMCORDER)
            }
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
                        BitDepthOption.PCM_24_PACKED -> AudioFormat.ENCODING_PCM_FLOAT
                        BitDepthOption.PCM_32_FLOAT -> AudioFormat.ENCODING_PCM_FLOAT
                    }
                    for (rate in rateAttempts) {
                        val record = tryBuildAudioRecord(
                            androidSource = androidSource,
                            sampleRate = rate,
                            channels = channels,
                            encoding = captureEncoding,
                            preferredDevice = preferredDevice
                        )
                        if (record != null) {
                            if (source != config.audioSource) {
                                notes.add("HAL fell back from ${config.audioSource.label} to ${source.label}")
                            }
                            if (channels != config.channelMode.requestedChannels) {
                                notes.add("HAL capped channels to ${channels}ch")
                            }
                            if (bitDepth != config.bitDepth) {
                                notes.add("Using ${bitDepth.label}")
                            }
                            if (rate != config.sampleRateHz) {
                                notes.add("Sample rate adjusted to ${rate / 1000}kHz")
                            }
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
        preferredDevice: AudioDeviceInfo?
    ): AudioRecord? {
        return runCatching {
            val formatBuilder = AudioFormat.Builder()
                .setEncoding(encoding)
                .setSampleRate(sampleRate)

            val minBuf = if (channels > 2) {
                val indexMask = (1 shl channels) - 1 // e.g. 0x0F for 4 channels
                formatBuilder.setChannelIndexMask(indexMask)
                val bytesPerSample = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                maxOf(sampleRate / 25 * channels * bytesPerSample, 8192)
            } else {
                val mask = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
                formatBuilder.setChannelMask(mask)
                val m = AudioRecord.getMinBufferSize(sampleRate, mask, encoding)
                if (m <= 0) return null
                maxOf(m * 2, 4096)
            }

            val record = AudioRecord.Builder()
                .setAudioSource(androidSource)
                .setAudioFormat(formatBuilder.build())
                .setBufferSizeInBytes(minBuf)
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
        val minBuf = AudioTrack.getMinBufferSize(sampleRateHz, outMask, captureEncoding)
            .coerceAtLeast(2048)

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
                            errorMessage = "Wired cable unplugged — Line-Out stopped immediately to prevent speaker feedback."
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
            acquire(8 * 60 * 60 * 1000L) // Up to 8h safety timeout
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
        OutputMode.VBAN_WIFI -> "VBAN -> ${config.targetIp}:${config.port} (${config.streamName})"
        OutputMode.RMIC_STUDIO_WIFI -> "RMIC -> ${config.targetIp}:${config.port}"
        OutputMode.WEB_OBS_LINK -> {
            val ip = HardwareMicProber.findLocalWifiIpv4() ?: "phone-ip"
            "http://$ip:${config.port}"
        }
        OutputMode.WIRED_LINE_OUT -> "Wired 3.5mm / USB-C DAC"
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
            .setContentText("Screen-off passthrough active · $endpoint")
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

        fun createStopIntent(context: Context): Intent {
            return Intent(context, MicStreamService::class.java).apply {
                action = ACTION_STOP
            }
        }
    }
}
