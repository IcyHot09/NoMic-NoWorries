package com.example.audio

import com.example.model.BitDepthOption
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Zero-allocation packet framers for:
 * 1) Official VB-Audio VBAN UDP Audio Protocol (28-byte little-endian header)
 * 2) RMIC v1 Studio Multi-Mic UDP Protocol (24-byte little-endian header)
 * 3) Web/OBS Binary Frame (12-byte little-endian header)
 */
object PacketFramers {

    const val VBAN_HEADER_SIZE = 28
    const val RMIC_HEADER_SIZE = 24
    const val WEB_HEADER_SIZE = 12

    /**
     * Official VB-Audio VBAN_SRList indices (vban.h):
     * 0..6: 6000, 12000, 24000, 48000, 96000, 192000, 384000
     * 7..13: 8000, 16000, 32000, 64000, 128000, 256000, 512000
     * 14..20: 11025, 22050, 44100, 88200, 176400, 352800, 705600
     */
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
        else -> 3 // Default 48000 Hz
    }

    fun writeVbanHeader(
        dest: ByteArray,
        sampleRateHz: Int,
        samplesPerFrame: Int,
        channels: Int,
        bitDepth: BitDepthOption,
        streamNameBytes: ByteArray,
        frameCounter: Int
    ) {
        // Bytes 0..3: "VBAN"
        dest[0] = 'V'.code.toByte()
        dest[1] = 'B'.code.toByte()
        dest[2] = 'A'.code.toByte()
        dest[3] = 'N'.code.toByte()
        // Byte 4: format_SR (bits 0..4 = SR index, bits 5..7 = VBAN_PROTOCOL_AUDIO = 0x00)
        dest[4] = (vbanSampleRateIndex(sampleRateHz) and 0x1F).toByte()
        // Byte 5: format_nbs (samples per frame - 1, range 0..255)
        dest[5] = ((samplesPerFrame - 1).coerceIn(0, 255)).toByte()
        // Byte 6: format_nbc (channels - 1, range 0..255)
        dest[6] = ((channels - 1).coerceIn(0, 255)).toByte()
        // Byte 7: format_bit (bits 0..2 = datatype, bits 4..7 = VBAN_CODEC_PCM = 0x00)
        dest[7] = (bitDepth.vbanDataType and 0x07).toByte()
        // Bytes 8..23: 16-byte null-padded ASCII stream name
        for (i in 0 until 16) {
            dest[8 + i] = if (i < streamNameBytes.size) streamNameBytes[i] else 0
        }
        // Bytes 24..27: uint32 little-endian nuFrame
        dest[24] = (frameCounter and 0xFF).toByte()
        dest[25] = ((frameCounter ushr 8) and 0xFF).toByte()
        dest[26] = ((frameCounter ushr 16) and 0xFF).toByte()
        dest[27] = ((frameCounter ushr 24) and 0xFF).toByte()
    }

    /**
     * RMIC v1 24-byte studio multi-mic UDP header (Little-Endian):
     * 0..3: "RMIC" magic
     * 4: version (1)
     * 5: channels (1..8)
     * 6: formatCode (1=INT16, 2=INT24_PACKED, 4=FLOAT32)
     * 7: flags (bit 0 = dual-mic ambient reference on CH2, bit 1 = UNPROCESSED source)
     * 8..11: uint32 sampleRateHz
     * 12..13: uint16 samplesPerFrame
     * 14..15: uint16 reserved (0)
     * 16..19: uint32 sequenceNumber
     * 20..23: uint32 monotonicTimestampUs (low 32 bits of System.nanoTime() / 1000)
     */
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
        dest[0] = 'R'.code.toByte()
        dest[1] = 'M'.code.toByte()
        dest[2] = 'I'.code.toByte()
        dest[3] = 'C'.code.toByte()
        dest[4] = 1
        dest[5] = channels.toByte()
        dest[6] = bitDepth.rmicFormatCode.toByte()
        val flags = (if (channels >= 2) 0x01 else 0x00) or (if (isUnprocessed) 0x02 else 0x00)
        dest[7] = flags.toByte()

        putIntLE(dest, 8, sampleRateHz)
        dest[12] = (samplesPerFrame and 0xFF).toByte()
        dest[13] = ((samplesPerFrame ushr 8) and 0xFF).toByte()
        dest[14] = 0
        dest[15] = 0
        putIntLE(dest, 16, sequenceNumber)
        putIntLE(dest, 20, timestampUs)
    }

    /**
     * Compact 12-byte binary frame header for WebSocket browser/OBS receiver:
     * 0..3: uint32 sampleRateHz
     * 4: channels
     * 5: formatCode (1=INT16, 2=INT24, 4=FLOAT32)
     * 6..7: uint16 samplesPerFrame
     * 8..11: uint32 sequenceNumber
     */
    fun writeWebFrameHeader(
        dest: ByteArray,
        sampleRateHz: Int,
        samplesPerFrame: Int,
        channels: Int,
        bitDepth: BitDepthOption,
        sequenceNumber: Int
    ) {
        putIntLE(dest, 0, sampleRateHz)
        dest[4] = channels.toByte()
        dest[5] = bitDepth.rmicFormatCode.toByte()
        dest[6] = (samplesPerFrame and 0xFF).toByte()
        dest[7] = ((samplesPerFrame ushr 8) and 0xFF).toByte()
        putIntLE(dest, 8, sequenceNumber)
    }

    /**
     * Converts a 32-bit IEEE float PCM direct buffer into packed 24-bit signed little-endian PCM
     * directly inside [dest] starting at [destOffset]. Zero heap allocation.
     */
    fun packFloatToInt24LE(
        src: ByteBuffer,
        sampleCountTotal: Int,
        dest: ByteArray,
        destOffset: Int
    ): Int {
        src.order(ByteOrder.LITTLE_ENDIAN)
        var outPos = destOffset
        for (i in 0 until sampleCountTotal) {
            val f = src.getFloat(i * 4).coerceIn(-1.0f, 1.0f)
            val scaled = (f * 8388607.0f).toInt().coerceIn(-8388608, 8388607)
            dest[outPos++] = (scaled and 0xFF).toByte()
            dest[outPos++] = ((scaled ushr 8) and 0xFF).toByte()
            dest[outPos++] = ((scaled ushr 16) and 0xFF).toByte()
        }
        return sampleCountTotal * 3
    }

    /**
     * Read-only peak/RMS scanner executed ONLY when the UI is foregrounded.
     * Writes per-channel peak dBFS and RMS dBFS into caller-supplied arrays to avoid allocation.
     */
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
        val bytesPerSample = bitDepth.bytesPerSample
        val frameSize = channels * bytesPerSample
        if (frameSize <= 0 || lengthBytes < frameSize) return
        val frameCount = lengthBytes / frameSize

        val peaks = FloatArray(channels)
        val sumSq = DoubleArray(channels)

        var pos = offset
        when (bitDepth) {
            BitDepthOption.PCM_16 -> {
                for (f in 0 until frameCount) {
                    for (c in 0 until channels) {
                        val lo = payload[pos++].toInt() and 0xFF
                        val hi = payload[pos++].toInt()
                        val sampleInt = (hi shl 8) or lo
                        val norm = abs(sampleInt / 32768f)
                        if (norm > peaks[c]) peaks[c] = norm
                        sumSq[c] += (norm * norm).toDouble()
                    }
                }
            }
            BitDepthOption.PCM_24_PACKED -> {
                for (f in 0 until frameCount) {
                    for (c in 0 until channels) {
                        val b0 = payload[pos++].toInt() and 0xFF
                        val b1 = payload[pos++].toInt() and 0xFF
                        val b2 = payload[pos++].toInt()
                        val sampleInt = (b2 shl 16) or (b1 shl 8) or b0
                        val norm = abs(sampleInt / 8388608f)
                        if (norm > peaks[c]) peaks[c] = norm
                        sumSq[c] += (norm * norm).toDouble()
                    }
                }
            }
            BitDepthOption.PCM_32_FLOAT -> {
                for (f in 0 until frameCount) {
                    for (c in 0 until channels) {
                        val bits = (payload[pos++].toInt() and 0xFF) or
                            ((payload[pos++].toInt() and 0xFF) shl 8) or
                            ((payload[pos++].toInt() and 0xFF) shl 16) or
                            ((payload[pos++].toInt() and 0xFF) shl 24)
                        val norm = abs(Float.fromBits(bits)).coerceAtMost(1.5f)
                        if (norm > peaks[c]) peaks[c] = norm
                        sumSq[c] += (norm * norm).toDouble()
                    }
                }
            }
        }

        val countOut = minOf(channels, outPeakDb.size)
        for (c in 0 until countOut) {
            val peak = peaks[c]
            val rms = sqrt(sumSq[c] / frameCount.coerceAtLeast(1)).toFloat()
            outPeakDb[c] = linearToDb(peak)
            outRmsDb[c] = linearToDb(rms)
            if (peak >= 0.985f) {
                outClipped[c] = true
            }
        }
    }

    private fun linearToDb(linear: Float): Float {
        if (linear <= 0.0001f) return -60f
        return (20f * log10(linear)).coerceIn(-60f, 0f)
    }

    private fun putIntLE(dest: ByteArray, offset: Int, value: Int) {
        dest[offset] = (value and 0xFF).toByte()
        dest[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dest[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dest[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
