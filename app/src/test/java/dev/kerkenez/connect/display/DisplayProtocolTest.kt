package dev.kerkenez.connect.display

import dev.kerkenez.connect.display.display.DisplayMetricsHelper
import dev.kerkenez.connect.display.input.InputSender
import dev.kerkenez.connect.display.protocol.DisplayProtocolCodec
import dev.kerkenez.connect.display.protocol.InputPacketType
import dev.kerkenez.connect.display.protocol.PenInputAction
import dev.kerkenez.connect.display.protocol.VideoPacketFlags
import dev.kerkenez.connect.display.protocol.VideoPacketType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI

class DisplayProtocolTest {
    @Test
    fun kdv1HeaderParsesExactWindowsLayout() {
        val buf = ByteBuffer.allocate(DisplayProtocolCodec.VIDEO_HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(DisplayProtocolCodec.VIDEO_MAGIC)
        buf.put(VideoPacketType.VIDEO_FRAME)
        buf.put((VideoPacketFlags.KEYFRAME or VideoPacketFlags.HEVC).toByte())
        buf.putShort(0)
        buf.putInt(42)
        buf.putLong(123456789L)
        buf.putInt(4096)

        val hdr = DisplayProtocolCodec.parseVideoHeader(buf.array())
        assertNotNull(hdr)
        assertEquals(VideoPacketType.VIDEO_FRAME, hdr!!.type)
        assertTrue((hdr.flags and VideoPacketFlags.KEYFRAME) != 0)
        assertTrue((hdr.flags and VideoPacketFlags.HEVC) != 0)
        assertEquals(42L, hdr.sequence)
        assertEquals(123456789L, hdr.timestampUs)
        assertEquals(4096, hdr.payloadLength)
    }

    @Test
    fun kdi1PenPacketEncodesExact32Bytes() {
        val dest = ByteArray(DisplayProtocolCodec.INPUT_PACKET_SIZE)
        DisplayProtocolCodec.writePenPacket(dest, 7, 999L, PenInputAction.MOVE, 1, 32768, 16384, 512, -30, 15, 0)
        val bb = ByteBuffer.wrap(dest).order(ByteOrder.BIG_ENDIAN)
        assertEquals(DisplayProtocolCodec.INPUT_MAGIC, bb.int)
        assertEquals(InputPacketType.PEN, bb.get())
        bb.get()
        assertEquals(7.toShort(), bb.short)
        assertEquals(999L, bb.long)
        assertEquals(PenInputAction.MOVE, bb.get())
        assertEquals(1.toByte(), bb.get())
        assertEquals(32768, bb.short.toInt() and 0xFFFF)
        assertEquals(16384, bb.short.toInt() and 0xFFFF)
        assertEquals(512, bb.short.toInt() and 0xFFFF)
        assertEquals((-30).toShort(), bb.short)
        assertEquals(15.toShort(), bb.short)
    }

    @Test
    fun polarTiltDecomposesToCartesianDegrees() {
        val (tx0, ty0) = InputSender.decomposeTilt(0f, 0f)
        assertEquals(0, tx0)
        assertEquals(0, ty0)

        val tilt30 = (PI / 6.0).toFloat()
        val (txR, tyR) = InputSender.decomposeTilt(tilt30, (PI / 2.0).toFloat())
        assertEquals(30, txR)
        assertEquals(0, tyR)
    }

    @Test
    fun resolutionPresetsAndHzLabelsAreGenericAndNumeric() {
        val presets = DisplayMetricsHelper.buildResolutionPresets(2560, 1600)
        assertEquals(2560, presets[0].width)
        assertEquals(1600, presets[0].height)
        assertEquals("120 Hz", DisplayMetricsHelper.formatHzLabel(120))
        assertEquals("60 Hz", DisplayMetricsHelper.formatHzLabel(60))
    }

    @Test
    fun pairingUriParsesAllFields() {
        val data = DisplayProtocolCodec.parsePairingUri(
            "kdisp1://pair?id=pc1&name=My+PC&fp=aa:bb:cc&ip=192.168.1.20&port=1760&pin=654321"
        )
        assertNotNull(data)
        assertEquals("pc1", data!!.pcId)
        assertEquals("My PC", data.pcName)
        assertEquals("AABBCC", data.fingerprint)
        assertEquals("192.168.1.20", data.ip)
        assertEquals(1760, data.port)
        assertEquals("654321", data.pin)
    }
}
