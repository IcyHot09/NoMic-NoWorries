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
        assertEquals(0, config.preampGainDb)
        assertEquals(false, config.autoLevelBoost)
        assertEquals(192, config.samplesPerPacket)
        assertEquals(com.example.model.AudioSourceOption.VOICE_RECOGNITION, config.audioSource)
        assertEquals(com.example.model.BitDepthOption.PCM_24_PACKED, config.bitDepth)
        assertEquals(3, ChannelModeOption.MULTI_MIC_PROBE.requestedChannels)
        assertEquals(1, config.copy(phoneDspMode = PhoneDspMode.NATURAL).effectiveTxChannels(3))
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
    fun ancBeam_cancelsFarFieldNoisePreservesWarmBassAndPacksMono() {
        val processor = StudioAudioProcessor(
            sampleRateHz = 48_000,
            channels = 3,
            channelPermutation = intArrayOf(0, 1, 2),
            basePreampGainDb = 0,
            autoLevelBoost = false,
            dspMode = PhoneDspMode.NATURAL // ANC BEAM
        )
        val rng = Random(99)
        val blockFrames = 192
        val inBuf = java.nio.ByteBuffer.allocateDirect(blockFrames * 3 * 4)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val monoOut = java.nio.ByteBuffer.allocateDirect(blockFrames * 4)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)

        // Phase 1: Train & measure correlated far-field room noise across all 3 capsules (~320 ms)
        var noiseInSq = 0.0
        var noiseOutSq = 0.0
        var noiseCount = 0
        for (b in 0 until 80) {
            for (f in 0 until blockFrames) {
                val room = (rng.nextDouble() * 2.0 - 1.0).toFloat() * 0.08f
                val m0 = room + (rng.nextDouble() * 2.0 - 1.0).toFloat() * 0.008f
                val m1 = room * 1.02f + (rng.nextDouble() * 2.0 - 1.0).toFloat() * 0.008f
                val m2 = room * 0.98f + (rng.nextDouble() * 2.0 - 1.0).toFloat() * 0.008f
                val base = f * 12
                inBuf.putFloat(base, m0)
                inBuf.putFloat(base + 4, m1)
                inBuf.putFloat(base + 8, m2)
                if (b >= 60) {
                    noiseInSq += m0 * m0
                    noiseCount++
                }
            }
            processor.processFloatBufferInPlace(inBuf, blockFrames, monoOut)
            if (b >= 60) {
                for (f in 0 until blockFrames) {
                    val o = monoOut.getFloat(f * 4)
                    noiseOutSq += o * o
                }
            }
        }
        val noiseInRms = sqrt(noiseInSq / noiseCount)
        val noiseOutRms = sqrt(noiseOutSq / noiseCount)
        assertTrue(
            "Expected ANC Beam far-field suppression (out < 0.45 * in), in=$noiseInRms out=$noiseOutRms",
            noiseOutRms < noiseInRms * 0.45
        )

        // Phase 2: Speak near-field warm vocal chest fundamental (160 Hz) + harmonic (480 Hz)
        // Voice arrives loud at bottom mic (Ch0) and ~12 dB quieter at top/rear mics (Ch1/Ch2)
        var voiceInSq = 0.0
        var voiceOutSq = 0.0
        var voiceCount = 0
        var sampleIdx = 0
        for (b in 0 until 45) {
            for (f in 0 until blockFrames) {
                val t = sampleIdx.toDouble() / 48_000.0
                sampleIdx++
                val voice = (0.22 * sin(2.0 * PI * 160.0 * t) + 0.08 * sin(2.0 * PI * 480.0 * t)).toFloat()
                val m0 = voice
                val m1 = voice * 0.25f
                val m2 = voice * 0.20f
                val base = f * 12
                inBuf.putFloat(base, m0)
                inBuf.putFloat(base + 4, m1)
                inBuf.putFloat(base + 8, m2)
                if (b >= 20) {
                    voiceInSq += m0 * m0
                    voiceCount++
                }
            }
            processor.processFloatBufferInPlace(inBuf, blockFrames, monoOut)
            if (b >= 20) {
                for (f in 0 until blockFrames) {
                    val o = monoOut.getFloat(f * 4)
                    voiceOutSq += o * o
                }
            }
        }
        val voiceInRms = sqrt(voiceInSq / voiceCount)
        val voiceOutRms = sqrt(voiceOutSq / voiceCount)
        assertTrue(
            "Expected warm 160 Hz vocal bass preserved (out >= 0.85 * in), in=$voiceInRms out=$voiceOutRms",
            voiceOutRms >= voiceInRms * 0.85
        )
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
