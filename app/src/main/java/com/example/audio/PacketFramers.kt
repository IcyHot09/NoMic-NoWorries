package com.example.audio

import com.example.model.BitDepthOption
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Zero-allocation, direct-ByteBuffer packet framers and strided read-only meter scanner.
 *
 * Optimization strategy:
 * - Static header bytes are pre-stamped ONCE before the capture loop begins.
 * - Per-packet hot-loop framing writes ONLY the 4-byte sequence counter (VBAN/Web) or
 *   8-byte sequence + timestamp (RMIC) directly into off-heap ByteBuffer memory.
 * - Metering reads directly from off-heap ByteBuffer with zero heap allocations and 2x striding.
 */
object PacketFramers {

    const val VBAN_HEADER_SIZE = 28
    const val RMIC_HEADER_SIZE = 24
    const val WEB_HEADER_SIZE = 12

    /** Reusable scratch buffers for zero-GC live metering. */
    class MeterScratch(maxChannels: Int = 4) {
        val peaks = FloatArray(maxChannels)
        val sumSq = DoubleArray(maxChannels)
        val peakDb = FloatArray(maxChannels) { -60f }
        val rmsDb = FloatArray(maxChannels) { -60f }
        val clipped = BooleanArray(maxChannels)

        fun resetClip() {
            clipped.fill(false)
        }
    }

    /** Official VB-Audio VBAN_SRList indices (vban.h). */
    fun vbanSampleRateIndex(sampleRateHz: Int): Int = when (sampleRateHz) {
        6000 -> 0
        12000 -> 1
        24000 -> 2
        48000 -> 3
        96000 -> 4
        192000 -> 5
        384000 -> 6
        8000 -> 7
        16000 -> 8
        32000 -> 9
        64000 -> 10
        128000 -> 11
        256000 -> 12
        512000 -> 13
        11025 -> 14
        22050 -> 15
        44100 -> 16
        88200 -> 17
        176400 -> 18
        else -> 3
    }

    /** Pre-stamps static VBAN bytes 0..23 ONCE directly into off-heap direct ByteBuffer. */
    fun initVbanHeaderDirect(
        dest: ByteBuffer,
        sampleRateHz: Int,
        samplesPerFrame: Int,
        channels: Int,
        bitDepth: BitDepthOption,
        streamNameBytes: ByteArray
    ) {
        dest.order(ByteOrder.LITTLE_ENDIAN)
        dest.put(0, 'V'.code.toByte())
        dest.put(1, 'B'.code.toByte())
        dest.put(2, 'A'.code.toByte())
        dest.put(3, 'N'.code.toByte())
        dest.put(4, (vbanSampleRateIndex(sampleRateHz) and 0x1F).toByte())
        dest.put(5, ((samplesPerFrame - 1).coerceIn(0, 255)).toByte())
        dest.put(6, ((channels - 1).coerceIn(0, 255)).toByte())
        dest.put(7, (bitDepth.vbanDataType and 0x07).toByte())
        for (i in 0 until 16) {
            dest.put(8 + i, if (i < streamNameBytes.size) streamNameBytes[i] else 0)
        }
        dest.putInt(24, 0)
    }

    /** Hot-loop VBAN update: updates nbs (if changed) + 4-byte little-endian frame counter only. */
    inline fun stampVbanCounterDirect(dest: ByteBuffer, samplesPerFrame: Int, frameCounter: Int) {
        dest.put(5, ((samplesPerFrame - 1).coerceIn(0, 255)).toByte())
        dest.putInt(24, frameCounter)
    }

    /** Pre-stamps static RMIC v1 bytes 0..15 ONCE directly into off-heap direct ByteBuffer. */
    fun initRmicHeaderDirect(
        dest: ByteBuffer,
        sampleRateHz: Int,
        samplesPerFrame: Int,
        channels: Int,
        bitDepth: BitDepthOption,
        isUnprocessed: Boolean
    ) {
        dest.order(ByteOrder.LITTLE_ENDIAN)
        dest.put(0, 'R'.code.toByte())
        dest.put(1, 'M'.code.toByte())
        dest.put(2, 'I'.code.toByte())
        dest.put(3, 'C'.code.toByte())
        dest.put(4, 1)
        dest.put(5, channels.toByte())
        dest.put(6, bitDepth.rmicFormatCode.toByte())
        val flags = (if (channels >= 2) 0x01 else 0x00) or (if (isUnprocessed) 0x02 else 0x00)
        dest.put(7, flags.toByte())
        dest.putInt(8, sampleRateHz)
        dest.putShort(12, samplesPerFrame.toShort())
        dest.putShort(14, 0)
        dest.putInt(16, 0)
        dest.putInt(20, 0)
    }

    /** Hot-loop RMIC update: writes ONLY sequence + monotonic microsecond timestamp (8 bytes). */
    inline fun stampRmicCounterDirect(
        dest: ByteBuffer,
        samplesPerFrame: Int,
        sequenceNumber: Int,
        timestampUs: Int
    ) {
        dest.putShort(12, samplesPerFrame.toShort())
        dest.putInt(16, sequenceNumber)
        dest.putInt(20, timestampUs)
    }

    /** Pre-stamps static Web/OBS 12-byte header ONCE directly into off-heap direct ByteBuffer. */
    fun initWebHeaderDirect(
        dest: ByteBuffer,
        sampleRateHz: Int,
        samplesPerFrame: Int,
        channels: Int,
        bitDepth: BitDepthOption
    ) {
        dest.order(ByteOrder.LITTLE_ENDIAN)
        dest.putInt(0, sampleRateHz)
        dest.put(4, channels.toByte())
        dest.put(5, bitDepth.rmicFormatCode.toByte())
        dest.putShort(6, samplesPerFrame.toShort())
        dest.putInt(8, 0)
    }

    inline fun stampWebCounterDirect(dest: ByteBuffer, samplesPerFrame: Int, sequenceNumber: Int) {
        dest.putShort(6, samplesPerFrame.toShort())
        dest.putInt(8, sequenceNumber)
    }

    /**
     * Packs 32-bit IEEE float PCM from [src] directly into 24-bit signed LE PCM inside [dest]
     * starting at [destOffset]. Both buffers are off-heap direct ByteBuffers — zero heap GC.
     */
    fun packFloatToInt24Direct(
        src: ByteBuffer,
        sampleCountTotal: Int,
        dest: ByteBuffer,
        destOffset: Int
    ): Int {
        src.order(ByteOrder.LITTLE_ENDIAN)
        var outPos = destOffset
        var inPos = 0
        for (i in 0 until sampleCountTotal) {
            val f = src.getFloat(inPos).coerceIn(-1.0f, 1.0f)
            inPos += 4
            val scaled = (f * 8388607.0f).toInt().coerceIn(-8388608, 8388607)
            dest.put(outPos++, (scaled and 0xFF).toByte())
            dest.put(outPos++, ((scaled ushr 8) and 0xFF).toByte())
            dest.put(outPos++, ((scaled ushr 16) and 0xFF).toByte())
        }
        return sampleCountTotal * 3
    }

    /**
     * Packs 32-bit IEEE float PCM from [src] directly into 16-bit signed LE PCM inside [dest]
     * starting at [destOffset]. Allows capturing UNPROCESSED in 32-bit float (preserving full
     * dynamic range for +24..+42 dB preamp makeup gain) before transmitting 16-bit PCM.
     */
    fun packFloatToInt16Direct(
        src: ByteBuffer,
        sampleCountTotal: Int,
        dest: ByteBuffer,
        destOffset: Int
    ): Int {
        src.order(ByteOrder.LITTLE_ENDIAN)
        dest.order(ByteOrder.LITTLE_ENDIAN)
        var outPos = destOffset
        var inPos = 0
        for (i in 0 until sampleCountTotal) {
            val f = src.getFloat(inPos).coerceIn(-1.0f, 1.0f)
            inPos += 4
            val s = (f * 32767.0f).toInt().coerceIn(-32768, 32767).toShort()
            dest.putShort(outPos, s)
            outPos += 2
        }
        return sampleCountTotal * 2
    }

    /**
     * Zero-allocation strided read-only peak/RMS meter directly on off-heap ByteBuffer.
     * Invoked ONLY when UI is visible (~30 Hz).
     */
    fun computeMetersDirect(
        buf: ByteBuffer,
        offset: Int,
        lengthBytes: Int,
        channels: Int,
        bitDepth: BitDepthOption,
        scratch: MeterScratch
    ) {
        val bytesPerSample = bitDepth.bytesPerSample
        val frameSize = channels * bytesPerSample
        if (frameSize <= 0 || lengthBytes < frameSize) return
        val frameCount = lengthBytes / frameSize
        val stride = if (frameCount >= 96) 2 else 1
        val sampledFrames = (frameCount + stride - 1) / stride

        val chCount = minOf(channels, scratch.peaks.size)
        for (c in 0 until chCount) {
            scratch.peaks[c] = 0f
            scratch.sumSq[c] = 0.0
        }

        buf.order(ByteOrder.LITTLE_ENDIAN)
        val byteStep = frameSize * stride
        var framePos = offset

        when (bitDepth) {
            BitDepthOption.PCM_16 -> {
                var f = 0
                while (f < frameCount) {
                    var p = framePos
                    for (c in 0 until chCount) {
                        val norm = abs(buf.getShort(p) / 32768f)
                        p += 2
                        if (norm > scratch.peaks[c]) scratch.peaks[c] = norm
                        scratch.sumSq[c] += (norm * norm).toDouble()
                    }
                    framePos += byteStep
                    f += stride
                }
            }
            BitDepthOption.PCM_24_PACKED -> {
                var f = 0
                while (f < frameCount) {
                    var p = framePos
                    for (c in 0 until chCount) {
                        val b0 = buf.get(p).toInt() and 0xFF
                        val b1 = buf.get(p + 1).toInt() and 0xFF
                        val b2 = buf.get(p + 2).toInt()
                        p += 3
                        val sampleInt = (b2 shl 16) or (b1 shl 8) or b0
                        val norm = abs(sampleInt / 8388608f)
                        if (norm > scratch.peaks[c]) scratch.peaks[c] = norm
                        scratch.sumSq[c] += (norm * norm).toDouble()
                    }
                    framePos += byteStep
                    f += stride
                }
            }
            BitDepthOption.PCM_32_FLOAT -> {
                var f = 0
                while (f < frameCount) {
                    var p = framePos
                    for (c in 0 until chCount) {
                        val norm = abs(buf.getFloat(p)).coerceAtMost(1.5f)
                        p += 4
                        if (norm > scratch.peaks[c]) scratch.peaks[c] = norm
                        scratch.sumSq[c] += (norm * norm).toDouble()
                    }
                    framePos += byteStep
                    f += stride
                }
            }
        }

        for (c in 0 until chCount) {
            val peak = scratch.peaks[c]
            val rms = sqrt(scratch.sumSq[c] / sampledFrames.coerceAtLeast(1)).toFloat()
            scratch.peakDb[c] = linearToDb(peak)
            scratch.rmsDb[c] = linearToDb(rms)
            if (peak >= 0.985f) {
                scratch.clipped[c] = true
            }
        }
    }

    // --- ByteArray wrappers retained for unit test clarity ---

    fun writeVbanHeader(
        dest: ByteArray,
        sampleRateHz: Int,
        samplesPerFrame: Int,
        channels: Int,
        bitDepth: BitDepthOption,
        streamNameBytes: ByteArray,
        frameCounter: Int
    ) {
        val bb = ByteBuffer.wrap(dest).order(ByteOrder.LITTLE_ENDIAN)
        initVbanHeaderDirect(bb, sampleRateHz, samplesPerFrame, channels, bitDepth, streamNameBytes)
        stampVbanCounterDirect(bb, samplesPerFrame, frameCounter)
    }

    fun writeRmicHeader(
        dest: ByteArray,
        sampleRateHz: Int,
        samplesPerFrame: Int,
        channels: Int,
        bitDepth: BitDepthOption,
        isUnprocessed: Boolean,
        sequenceNumber: Int,
        timestampUs: Int
    ) {
        val bb = ByteBuffer.wrap(dest).order(ByteOrder.LITTLE_ENDIAN)
        initRmicHeaderDirect(bb, sampleRateHz, samplesPerFrame, channels, bitDepth, isUnprocessed)
        stampRmicCounterDirect(bb, samplesPerFrame, sequenceNumber, timestampUs)
    }

    fun packFloatToInt24LE(
        src: ByteBuffer,
        sampleCountTotal: Int,
        dest: ByteArray,
        destOffset: Int
    ): Int {
        return packFloatToInt24Direct(src, sampleCountTotal, ByteBuffer.wrap(dest), destOffset)
    }

    fun computeMeters(
        payload: ByteArray,
        offset: Int,
        lengthBytes: Int,
        channels: Int,
        bitDepth: BitDepthOption,
        outPeakDb: FloatArray,
        outRmsDb: FloatArray,
        outClipped: BooleanArray
    ) {
        val scratch = MeterScratch(maxOf(channels, outPeakDb.size))
        computeMetersDirect(ByteBuffer.wrap(payload), offset, lengthBytes, channels, bitDepth, scratch)
        for (i in outPeakDb.indices) {
            outPeakDb[i] = scratch.peakDb[i]
            outRmsDb[i] = scratch.rmsDb[i]
            if (scratch.clipped[i]) outClipped[i] = true
        }
    }

    private fun linearToDb(linear: Float): Float {
        if (linear <= 0.0001f) return -60f
        return (20f * log10(linear)).coerceIn(-60f, 0f)
    }
}
