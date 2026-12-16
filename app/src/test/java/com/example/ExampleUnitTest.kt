package com.example

import com.example.audio.StreamSessionState
import com.example.audio.StudioAudioProcessor
import com.example.model.ChannelModeOption
import com.example.model.PhoneDspMode
import com.example.model.StreamConfig
import com.example.model.StreamStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class ExampleUnitTest {

    @Test
    fun defaultConfig_hasExpectedStudioDefaults() {
        val config = StreamConfig()
        assertEquals(30, config.autoShutdownMinutes)
        assertEquals(24, config.preampGainDb)
        assertEquals(3, ChannelModeOption.MULTI_MIC_PROBE.requestedChannels)
    }

    @Test
    fun rawPreamp_boostsQuietUnprocessedSignalWithoutClipping() {
        // Android UNPROCESSED calibrates 94 dB SPL to -36 dBFS (~0.0158 peak)
        val processor = StudioAudioProcessor(
            sampleRateHz = 48_000,
            channels = 1,
            channelPermutation = intArrayOf(0),
            basePreampGainDb = 24,
            autoLevelBoost = false,
            dspMode = PhoneDspMode.OFF
        )
        val frames = 1024
        val buf = FloatArray(frames)
        for (i in 0 until frames) {
            buf[i] = (0.0158 * sin(2.0 * PI * 1000.0 * i / 48_000.0)).toFloat()
        }

        processor.processInterleavedFloatArray(buf, frames)

        var maxAbs = 0f
        for (i in 256 until frames) { // Skip initial HPF transient
            val a = abs(buf[i])
            if (a > maxAbs) maxAbs = a
        }
        // +24 dB = 15.85x => 0.0158 * 15.85 ≈ 0.25 peak
        assertTrue("Expected boosted RAW peak > 0.20, got $maxAbs", maxAbs > 0.20f)
        assertTrue("Expected no hard clipping (< 0.98), got $maxAbs", maxAbs < 0.98f)
    }

    @Test
    fun channelPermutation_fixesSwappedTopAndBottomMics() {
        // Simulate OEM HAL swap where physical Primary Voice mic arrives on raw channel 1
        val processor = StudioAudioProcessor(
            sampleRateHz = 48_000,
            channels = 2,
            channelPermutation = intArrayOf(1, 0),
            basePreampGainDb = 0,
            autoLevelBoost = false,
            dspMode = PhoneDspMode.OFF
        )
        val frames = 512
        val buf = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val tone = (0.25 * sin(2.0 * PI * 800.0 * i / 48_000.0)).toFloat()
            buf[i * 2] = 0f       // Raw Ch0 (quiet)
            buf[i * 2 + 1] = tone // Raw Ch1 (loud voice)
        }

        processor.processInterleavedFloatArray(buf, frames)

        var outCh0Peak = 0f
        var outCh1Peak = 0f
        for (i in 128 until frames) {
            outCh0Peak = maxOf(outCh0Peak, abs(buf[i * 2]))
            outCh1Peak = maxOf(outCh1Peak, abs(buf[i * 2 + 1]))
        }
        assertTrue("Expected swapped voice routed to Ch0 (> 0.20), got $outCh0Peak", outCh0Peak > 0.20f)
        assertTrue("Expected quiet ambient routed to Ch1 (< 0.02), got $outCh1Peak", outCh1Peak < 0.02f)
    }

    @Test
    fun studioNoiseCancel_suppressesStationaryThreeMicNoise() {
        val processor = StudioAudioProcessor(
            sampleRateHz = 48_000,
            channels = 3, // Bottom + Top + Rear Camera
            channelPermutation = intArrayOf(0, 1, 2),
            basePreampGainDb = 0,
            autoLevelBoost = false,
            dspMode = PhoneDspMode.STUDIO
        )
        val rng = Random(42)
        val blockFrames = 256
        var inputRmsSum = 0.0
        var outputRmsSum = 0.0
        val measureBlocks = 15

        // Feed 60 blocks (~320 ms) of correlated room/fan noise across all 3 mics
        for (b in 0 until 60) {
            val samples = FloatArray(blockFrames * 3)
            var inSq = 0.0
            for (f in 0 until blockFrames) {
                val roomFan = (rng.nextDouble() * 2.0 - 1.0).toFloat() * 0.08f
                val mic0 = roomFan + (rng.nextDouble() * 2.0 - 1.0).toFloat() * 0.01f
                val mic1 = roomFan * 1.05f + (rng.nextDouble() * 2.0 - 1.0).toFloat() * 0.01f
                val mic2 = roomFan * 0.95f + (rng.nextDouble() * 2.0 - 1.0).toFloat() * 0.01f
                samples[f * 3] = mic0
                samples[f * 3 + 1] = mic1
                samples[f * 3 + 2] = mic2
                inSq += mic0 * mic0
            }

            processor.processInterleavedFloatArray(samples, blockFrames)

            if (b >= 60 - measureBlocks) {
                var outSq = 0.0
                for (f in 0 until blockFrames) {
                    val o = samples[f * 3]
                    outSq += o * o
                }
                inputRmsSum += sqrt(inSq / blockFrames)
                outputRmsSum += sqrt(outSq / blockFrames)
            }
        }

        val avgInRms = inputRmsSum / measureBlocks
        val avgOutRms = outputRmsSum / measureBlocks
        assertTrue(
            "Expected strong noise suppression (outRms < 0.45 * inRms), in=$avgInRms out=$avgOutRms nrDb=${processor.measuredNoiseReductionDb}",
            avgOutRms < avgInRms * 0.45
        )
        assertTrue(
            "Expected positive measured NR > 5 dB, got ${processor.measuredNoiseReductionDb}",
            processor.measuredNoiseReductionDb > 5.0f
        )
    }

    @Test
    fun qrPairingUri_parsesRustPcQrPayloadAccurately() {
        val parsed = com.example.network.LanDiscoveryManager.parsePairingQr(
            "nomic://pair?id=a1b2c3d4e5f6&name=Gaming%20PC&ip=192.168.1.42&port=6985&tok=K7M9P2"
        )
        assertNotNull(parsed)
        assertEquals("a1b2c3d4e5f6", parsed!!.pcId)
        assertEquals("Gaming PC", parsed.pcName)
        assertEquals("192.168.1.42", parsed.ip)
        assertEquals(6985, parsed.port)
        assertEquals("K7M9P2", parsed.pairToken)
    }

    @Test
    fun triggerAutoShutdown_updatesStateAndEmitsEvent() {
        val before = StreamSessionState.autoShutdownEvents.value
        StreamSessionState.triggerAutoShutdown("Auto-shutdown: no PC connected for 30m")
        val after = StreamSessionState.autoShutdownEvents.value
        val telemetry = StreamSessionState.telemetry.value
        assertTrue(after >= before && after > 0L)
        assertEquals(StreamStatus.STANDBY, telemetry.status)
        assertNotNull(telemetry.autoShutdownMessage)
        StreamSessionState.resetToStandby()
    }
}
