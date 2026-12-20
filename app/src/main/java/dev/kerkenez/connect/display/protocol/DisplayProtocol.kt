package dev.kerkenez.connect.display.protocol

import org.json.JSONArray
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

object DisplayMessageTypes {
    const val PROTOCOL_VERSION = "kdisp/1"
    const val PAIR_REQUEST = "DisplayPairRequest"
    const val PAIR_RESPONSE = "DisplayPairResponse"
    const val HELLO = "DisplayHello"
    const val CAPABILITIES = "DisplayCapabilities"
    const val SESSION_OFFER = "DisplaySessionOffer"
    const val SESSION_READY = "DisplaySessionReady"
    const val HEARTBEAT_PING = "HeartbeatPing"
    const val HEARTBEAT_PONG = "HeartbeatPong"
    const val ORIENTATION_CHANGED = "DisplayOrientationChanged"
    const val REQUEST_KEY_FRAME = "DisplayRequestKeyFrame"
    const val STATS = "DisplayStats"
    const val STOP = "DisplayStop"
    const val ERROR = "DisplayError"
}

object DisplayErrorCodes {
    const val PAIR_REJECTED = "PAIR_REJECTED"
    const val CERT_MISMATCH = "CERT_MISMATCH"
    const val UNPAIRED = "UNPAIRED"
    const val APP_NOT_READY = "APP_NOT_READY"
    const val TIMEOUT = "TIMEOUT"
    const val UNSUPPORTED_MODE = "UNSUPPORTED_MODE"
    const val USER_STOPPED = "USER_STOPPED"
    const val INTERNAL_ERROR = "INTERNAL_ERROR"
}

object VideoPacketType {
    const val VIDEO_FRAME: Byte = 1
    const val CODEC_CONFIG: Byte = 2
    const val CURSOR_SHAPE: Byte = 3
    const val CURSOR_POS: Byte = 4
}

object VideoPacketFlags {
    const val KEYFRAME: Int = 1 shl 0
    const val HEVC: Int = 1 shl 1
    const val CURSOR_VISIBLE: Int = 1 shl 2
}

object InputPacketType {
    const val PEN: Byte = 1
    const val TOUCH: Byte = 2
    const val KEY: Byte = 3
    const val SCROLL: Byte = 4
}

object PenInputAction {
    const val HOVER_ENTER: Byte = 1
    const val HOVER_MOVE: Byte = 2
    const val HOVER_EXIT: Byte = 3
    const val DOWN: Byte = 4
    const val MOVE: Byte = 5
    const val UP: Byte = 6
    const val CANCEL: Byte = 7
}

object PenInputFlags {
    const val NONE: Byte = 0
    const val BARREL_BUTTON: Int = 1 shl 0
    const val SECONDARY_BUTTON: Int = 1 shl 1
    const val ERASER_INVERTED: Int = 1 shl 2
}

object TouchInputAction {
    const val DOWN: Byte = 1
    const val MOVE: Byte = 2
    const val UP: Byte = 3
    const val CANCEL: Byte = 4
}

object KeyInputAction {
    const val DOWN: Byte = 1
    const val UP: Byte = 2
    const val UNICODE_CHAR: Byte = 3
}

data class ControlEnvelope(
    val protocolVersion: String,
    val type: String,
    val sessionId: String?,
    val payload: JSONObject
)

data class VideoHeader(
    val type: Byte,
    val flags: Int,
    val sequence: Long,
    val timestampUs: Long,
    val payloadLength: Int
)

data class UdpVideoFragmentHeader(
    val type: Byte,
    val flags: Int,
    val fragIndex: Int,
    val fragCount: Int,
    val frameSeq: Long,
    val timestampUs: Long
)

data class PairingUriData(
    val pcId: String,
    val pcName: String,
    val fingerprint: String,
    val ip: String,
    val port: Int,
    val pin: String
)

object DisplayProtocolCodec {
    const val VIDEO_MAGIC = 0x4B445631 // "KDV1"
    const val INPUT_MAGIC = 0x4B444931 // "KDI1"
    const val UDP_VIDEO_MAGIC = 0x4B445531 // "KDU1"
    const val UDP_HELLO_MAGIC = 0x4B445548 // "KDUH"
    const val VIDEO_HEADER_SIZE = 24
    const val UDP_VIDEO_HEADER_SIZE = 24
    const val INPUT_PACKET_SIZE = 32
    const val CURSOR_POS_SIZE = 12
    const val CURSOR_SHAPE_HEADER_SIZE = 16
    const val MAX_CONTROL_FRAME_BYTES = 1024 * 1024
    const val MAX_VIDEO_PAYLOAD_BYTES = 16 * 1024 * 1024

    fun writeEnvelope(out: OutputStream, type: String, payload: JSONObject, sessionId: String? = null) {
        val env = JSONObject().apply {
            put("protocolVersion", DisplayMessageTypes.PROTOCOL_VERSION)
            put("type", type)
            if (sessionId != null) put("sessionId", sessionId)
            put("payload", payload)
        }
        val bytes = env.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_CONTROL_FRAME_BYTES) {
            throw IOException("Control frame too large: ${bytes.size}")
        }
        val prefix = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(bytes.size).array()
        out.write(prefix)
        out.write(bytes)
        out.flush()
    }

    fun readEnvelope(input: InputStream): ControlEnvelope? {
        val prefix = ByteArray(4)
        if (!readExact(input, prefix, 4)) return null
        val len = ByteBuffer.wrap(prefix).order(ByteOrder.BIG_ENDIAN).int
        if (len <= 0 || len > MAX_CONTROL_FRAME_BYTES) {
            throw IOException("Invalid control frame length: $len")
        }
        val body = ByteArray(len)
        if (!readExact(input, body, len)) return null
        val obj = JSONObject(String(body, Charsets.UTF_8))
        return ControlEnvelope(
            protocolVersion = obj.optString("protocolVersion", DisplayMessageTypes.PROTOCOL_VERSION),
            type = obj.optString("type", ""),
            sessionId = if (obj.isNull("sessionId")) null else obj.optString("sessionId"),
            payload = obj.optJSONObject("payload") ?: JSONObject()
        )
    }

    fun readExact(input: InputStream, buf: ByteArray, count: Int): Boolean {
        var offset = 0
        while (offset < count) {
            val n = input.read(buf, offset, count - offset)
            if (n <= 0) {
                return if (offset == 0) false else throw EOFException("Unexpected EOF")
            }
            offset += n
        }
        return true
    }

    fun parseVideoHeader(headerBytes: ByteArray): VideoHeader? {
        if (headerBytes.size < VIDEO_HEADER_SIZE) return null
        val bb = ByteBuffer.wrap(headerBytes).order(ByteOrder.BIG_ENDIAN)
        if (bb.int != VIDEO_MAGIC) return null
        val type = bb.get()
        val flags = bb.get().toInt() and 0xFF
        bb.short // reserved
        val seq = bb.int.toLong() and 0xFFFFFFFFL
        val tsUs = bb.long
        val payloadLen = bb.int
        if (payloadLen < 0 || payloadLen > MAX_VIDEO_PAYLOAD_BYTES) return null
        return VideoHeader(type, flags, seq, tsUs, payloadLen)
    }

    fun parseUdpFragmentHeader(data: ByteArray, length: Int = data.size): UdpVideoFragmentHeader? {
        if (length < UDP_VIDEO_HEADER_SIZE) return null
        val bb = ByteBuffer.wrap(data, 0, UDP_VIDEO_HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
        if (bb.int != UDP_VIDEO_MAGIC) return null
        val type = bb.get()
        val flags = bb.get().toInt() and 0xFF
        val fragIndex = bb.short.toInt() and 0xFFFF
        val fragCount = bb.short.toInt() and 0xFFFF
        bb.short // reserved
        val frameSeq = bb.int.toLong() and 0xFFFFFFFFL
        val tsUs = bb.long
        if (fragCount <= 0 || fragIndex >= fragCount) return null
        return UdpVideoFragmentHeader(type, flags, fragIndex, fragCount, frameSeq, tsUs)
    }

    fun buildUdpHelloPacket(sessionToken: String): ByteArray {
        val tokenBytes = sessionToken.toByteArray(Charsets.UTF_8)
        val out = ByteArray(8 + tokenBytes.size)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(UDP_HELLO_MAGIC)
        bb.putShort(1) // version
        bb.putShort((tokenBytes.size and 0xFFFF).toShort())
        bb.put(tokenBytes)
        return out
    }

    fun writePenPacket(
        dest: ByteArray,
        seq: Int,
        timestampUs: Long,
        action: Byte,
        penFlags: Byte,
        normX: Int,
        normY: Int,
        pressure: Int,
        tiltX: Int,
        tiltY: Int,
        rotation: Int
    ) {
        val bb = ByteBuffer.wrap(dest, 0, INPUT_PACKET_SIZE).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(INPUT_MAGIC)
        bb.put(InputPacketType.PEN)
        bb.put(0)
        bb.putShort((seq and 0xFFFF).toShort())
        bb.putLong(timestampUs)
        bb.put(action)
        bb.put(penFlags)
        bb.putShort(normX.coerceIn(0, 65535).toShort())
        bb.putShort(normY.coerceIn(0, 65535).toShort())
        bb.putShort(pressure.coerceIn(0, 1024).toShort())
        bb.putShort(tiltX.coerceIn(-90, 90).toShort())
        bb.putShort(tiltY.coerceIn(-90, 90).toShort())
        bb.putShort(rotation.coerceIn(0, 359).toShort())
        bb.putShort(0)
    }

    fun writeTouchPacket(
        dest: ByteArray,
        seq: Int,
        timestampUs: Long,
        action: Byte,
        pointerId: Int,
        contactCount: Int,
        contactIndex: Int,
        normX: Int,
        normY: Int,
        contactWidth: Int,
        contactHeight: Int,
        pressure: Int
    ) {
        val bb = ByteBuffer.wrap(dest, 0, INPUT_PACKET_SIZE).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(INPUT_MAGIC)
        bb.put(InputPacketType.TOUCH)
        bb.put(0)
        bb.putShort((seq and 0xFFFF).toShort())
        bb.putLong(timestampUs)
        bb.put(action)
        bb.put((pointerId and 0xFF).toByte())
        bb.put(contactCount.coerceIn(1, 10).toByte())
        bb.put(contactIndex.coerceIn(0, 9).toByte())
        bb.putShort(normX.coerceIn(0, 65535).toShort())
        bb.putShort(normY.coerceIn(0, 65535).toShort())
        bb.putShort(contactWidth.coerceIn(0, 65535).toShort())
        bb.putShort(contactHeight.coerceIn(0, 65535).toShort())
        bb.putShort(pressure.coerceIn(0, 1024).toShort())
        bb.putShort(0)
    }

    fun writeKeyPacket(dest: ByteArray, seq: Int, timestampUs: Long, action: Byte, modifiers: Byte, vkCode: Int, unicodeChar: Int) {
        val bb = ByteBuffer.wrap(dest, 0, INPUT_PACKET_SIZE).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(INPUT_MAGIC)
        bb.put(InputPacketType.KEY)
        bb.put(0)
        bb.putShort((seq and 0xFFFF).toShort())
        bb.putLong(timestampUs)
        bb.put(action)
        bb.put(modifiers)
        bb.putShort((vkCode and 0xFFFF).toShort())
        bb.putInt(unicodeChar)
        bb.putLong(0L)
    }

    fun parsePairingUri(uri: String): PairingUriData? {
        val trimmed = uri.trim()
        if (!trimmed.startsWith("kdisp1://pair?", ignoreCase = true)) return null
        val query = trimmed.substringAfter("?", "")
        val map = mutableMapOf<String, String>()
        for (pair in query.split("&")) {
            val k = pair.substringBefore("=", "")
            val v = pair.substringAfter("=", "")
            if (k.isNotEmpty()) {
                map[k.lowercase()] = java.net.URLDecoder.decode(v, "UTF-8")
            }
        }
        val ip = map["ip"] ?: return null
        val pin = map["pin"] ?: return null
        val port = map["port"]?.toIntOrNull() ?: 1760
        return PairingUriData(
            pcId = map["id"] ?: "",
            pcName = map["name"] ?: "Windows PC",
            fingerprint = (map["fp"] ?: "").replace(":", "").uppercase(),
            ip = ip,
            port = port,
            pin = pin
        )
    }

    fun jsonIntArray(values: List<Int>): JSONArray = JSONArray().apply { values.forEach { put(it) } }
    fun jsonStringArray(values: List<String>): JSONArray = JSONArray().apply { values.forEach { put(it) } }
}
