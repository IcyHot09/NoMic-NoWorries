package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.audio.PacketFramers
import com.example.model.BitDepthOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read app name from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("NoMic NoWorries", appName)
    }

    @Test
    fun `vban header matches official 28-byte spec`() {
        val packet = ByteArray(28)
        PacketFramers.writeVbanHeader(
            dest = packet,
            sampleRateHz = 48000,
            samplesPerFrame = 128,
            channels = 2,
            bitDepth = BitDepthOption.PCM_16,
            streamNameBytes = "NoMic".toByteArray(Charsets.US_ASCII),
            frameCounter = 42
        )
        assertEquals('V'.code.toByte(), packet[0])
        assertEquals('B'.code.toByte(), packet[1])
        assertEquals('A'.code.toByte(), packet[2])
        assertEquals('N'.code.toByte(), packet[3])
        assertEquals(3.toByte(), packet[4]) // 48000 Hz = index 3 in VBAN_SRList
        assertEquals(127.toByte(), packet[5]) // 128 - 1
        assertEquals(1.toByte(), packet[6]) // 2 - 1
        assertEquals(1.toByte(), packet[7]) // VBAN_DATATYPE_INT16 = 0x01
        assertEquals(42.toByte(), packet[24])
    }

    @Test
    fun `rmic header and 24-bit packer produce valid payload`() {
        val packet = ByteArray(24 + 6)
        PacketFramers.writeRmicHeader(
            dest = packet,
            sampleRateHz = 48000,
            samplesPerFrame = 1,
            channels = 2,
            bitDepth = BitDepthOption.PCM_24_PACKED,
            isUnprocessed = true,
            sequenceNumber = 7,
            timestampUs = 1000
        )
        assertEquals('R'.code.toByte(), packet[0])
        assertEquals(1.toByte(), packet[4])
        assertEquals(2.toByte(), packet[5])
        assertEquals(2.toByte(), packet[6]) // 24-bit packed
        assertEquals(0x03.toByte(), packet[7]) // dual-mic + unprocessed flags

        val src = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN)
        src.putFloat(0, 0.5f)
        src.putFloat(4, -0.5f)
        val packedBytes = PacketFramers.packFloatToInt24LE(src, 2, packet, 24)
        assertEquals(6, packedBytes)

        val peaks = FloatArray(2) { -60f }
        val rms = FloatArray(2) { -60f }
        val clip = BooleanArray(2)
        PacketFramers.computeMeters(packet, 24, 6, 2, BitDepthOption.PCM_24_PACKED, peaks, rms, clip)
        assertTrue(peaks[0] in -7.0f..-5.5f)
        assertTrue(peaks[1] in -7.0f..-5.5f)
    }
}
