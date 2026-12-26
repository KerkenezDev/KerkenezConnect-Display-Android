package dev.kerkenez.connect.display.video

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import dev.kerkenez.connect.display.protocol.DisplayProtocolCodec
import dev.kerkenez.connect.display.protocol.VideoPacketFlags
import dev.kerkenez.connect.display.protocol.VideoPacketType
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class VideoDecoderPipeline(
    private val inputStream: InputStream?,
    private val surface: Surface,
    @Volatile private var width: Int,
    @Volatile private var height: Int,
    @Volatile private var refreshHz: Int,
    private val isHevc: Boolean,
    private val onCursorPos: (x: Int, y: Int, visible: Boolean) -> Unit,
    private val onCursorShape: (w: Int, h: Int, hotX: Int, hotY: Int, shapeType: Int, pitch: Int, pixels: ByteArray) -> Unit,
    private val onRequestKeyFrame: (String) -> Unit,
    private val onStats: (fps: Double, mbps: Double, decodedFrames: Long) -> Unit,
    private val udpSocket: DatagramSocket? = null,
    private val udpPeer: InetSocketAddress? = null,
    private val sessionToken: String = ""
) {
    private val running = AtomicBoolean(false)
    private val decodedFrames = AtomicLong(0)
    private val framesInWindow = AtomicInteger(0)
    private val bytesReceived = AtomicLong(0)
    private var thread: Thread? = null
    private var outputThread: Thread? = null
    private var codec: MediaCodec? = null
    private val frameGate = VideoFrameGate()
    private var lastKeyFrameRequestMs: Long = 0
    private var cachedConfig: ByteArray? = null

    fun updateRemoteMode(newWidth: Int, newHeight: Int, newRefreshHz: Int) {
        if (newWidth > 0) width = newWidth
        if (newHeight > 0) height = newHeight
        if (newRefreshHz > 0) {
            refreshHz = newRefreshHz
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    surface.setFrameRate(refreshHz.toFloat(), Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                } catch (_: Exception) {
                }
            }
        }
        Log.i(TAG, "Remote mode updated: ${width}x${height}@${refreshHz}Hz")
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                surface.setFrameRate(refreshHz.toFloat(), Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            } catch (_: Exception) {
            }
        }
        thread = Thread({ runLoop() }, "KdispVideoDecoder").apply {
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
    }

    fun stop() {
        running.set(false)
        try {
            inputStream?.close()
        } catch (_: Exception) {
        }
        try {
            udpSocket?.close()
        } catch (_: Exception) {
        }
        try {
            thread?.join(600)
        } catch (_: Exception) {
        }
        try {
            outputThread?.join(600)
        } catch (_: Exception) {
        }
        releaseCodec()
    }

    private fun initCodec(): Boolean {
        releaseCodec()
        return try {
            val mime = if (isHevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
            val maxDim = maxOf(width, height)
            val format = MediaFormat.createVideoFormat(mime, width, height).apply {
                setInteger(MediaFormat.KEY_MAX_WIDTH, maxDim)
                setInteger(MediaFormat.KEY_MAX_HEIGHT, maxDim)
                setInteger(MediaFormat.KEY_PRIORITY, 0) // Real-time
                setInteger(MediaFormat.KEY_OPERATING_RATE, refreshHz)
                if (Build.VERSION.SDK_INT >= 30) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
            }
            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(format, surface, null, 0)
                start()
            }
            Log.i(TAG, "MediaCodec started: $mime ${width}x${height}@${refreshHz}Hz")
            true
        } catch (e: Exception) {
            Log.e(TAG, "MediaCodec init failed", e)
            false
        }
    }

    private fun runLoop() {
        if (!initCodec()) return
        outputThread = Thread({ outputLoop() }, "KdispVideoOutput").apply {
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
        val hdrBuf = ByteArray(DisplayProtocolCodec.VIDEO_HEADER_SIZE)
        var lastStatsMs = System.currentTimeMillis()

        try {
            if (udpSocket != null && udpPeer != null) {
                runUdpLoop(udpSocket, udpPeer, lastStatsMs)
            } else if (inputStream != null) {
                while (running.get()) {
                    if (!DisplayProtocolCodec.readExact(inputStream, hdrBuf, hdrBuf.size)) break
                    val hdr = DisplayProtocolCodec.parseVideoHeader(hdrBuf) ?: continue
                    bytesReceived.addAndGet(hdrBuf.size.toLong() + hdr.payloadLength)

                    val payload = ByteArray(hdr.payloadLength)
                    if (hdr.payloadLength > 0 && !DisplayProtocolCodec.readExact(inputStream, payload, hdr.payloadLength)) break

                    dispatchPacket(hdr.type, hdr.flags, hdr.sequence, hdr.timestampUs, payload)

                    val now = System.currentTimeMillis()
                    val elapsed = (now - lastStatsMs) / 1000.0
                    if (elapsed >= 1.0) {
                        val fps = framesInWindow.getAndSet(0) / elapsed
                        val mbps = (bytesReceived.getAndSet(0) * 8.0) / 1_000_000.0 / elapsed
                        onStats(fps, mbps, decodedFrames.get())
                        lastStatsMs = now
                    }
                }
            }
        } catch (e: Exception) {
            if (running.get()) {
                Log.w(TAG, "Video loop ended: ${e.message}")
            }
        } finally {
            running.set(false)
            try {
                outputThread?.join(500)
            } catch (_: Exception) {
            }
            outputThread = null
            releaseCodec()
        }
    }

    private fun runUdpLoop(sock: DatagramSocket, peer: InetSocketAddress, initialStatsMs: Long) {
        val helloBytes = DisplayProtocolCodec.buildUdpHelloPacket(sessionToken)
        val helloPkt = DatagramPacket(helloBytes, helloBytes.size, peer)
        val recvBuf = ByteArray(2048)
        val recvPkt = DatagramPacket(recvBuf, recvBuf.size)
        var lastStatsMs = initialStatsMs
        var gotFirstPacket = false
        val startMs = System.currentTimeMillis()
        var lastHelloMs = 0L

        var asmSeq: Long = -1L
        var asmType: Byte = 0
        var asmFlags = 0
        var asmTsUs = 0L
        var asmFragCount = 0
        var asmReceived = 0
        var asmParts: Array<ByteArray?> = emptyArray()
        var asmSeen: BooleanArray = BooleanArray(0)
        var asmTotalBytes = 0

        fun resetAssembly() {
            asmSeq = -1L
            asmFragCount = 0
            asmReceived = 0
            asmTotalBytes = 0
            asmParts = emptyArray()
            asmSeen = BooleanArray(0)
        }

        while (running.get()) {
            val now = System.currentTimeMillis()
            if (!gotFirstPacket) {
                if (now - startMs > 10_000L) {
                    Log.w(TAG, "Timed out waiting for UDP video stream from $peer")
                    break
                }
                if (now - lastHelloMs >= 120L) {
                    try { sock.send(helloPkt) } catch (_: Exception) {}
                    lastHelloMs = now
                }
            }

            try {
                recvPkt.length = recvBuf.size
                sock.receive(recvPkt)
            } catch (_: SocketTimeoutException) {
                continue
            }

            val len = recvPkt.length
            if (len < DisplayProtocolCodec.UDP_VIDEO_HEADER_SIZE) continue
            val hdr = DisplayProtocolCodec.parseUdpFragmentHeader(recvBuf, len) ?: continue
            gotFirstPacket = true
            bytesReceived.addAndGet(len.toLong())

            val payloadLen = len - DisplayProtocolCodec.UDP_VIDEO_HEADER_SIZE
            if (hdr.frameSeq < asmSeq && asmSeq >= 0 && hdr.type == VideoPacketType.VIDEO_FRAME) {
                continue
            }

            if (hdr.fragCount == 1) {
                val single = recvBuf.copyOfRange(DisplayProtocolCodec.UDP_VIDEO_HEADER_SIZE, len)
                if (hdr.type == VideoPacketType.VIDEO_FRAME && asmSeq >= 0 && hdr.frameSeq > asmSeq) {
                    resetAssembly()
                    frameGate.onTransportLoss()
                    requestKeyFrameThrottled("udp_loss")
                }
                dispatchPacket(hdr.type, hdr.flags, hdr.frameSeq, hdr.timestampUs, single)
            } else {
                if (asmSeq != hdr.frameSeq) {
                    if (asmSeq >= 0 && asmReceived < asmFragCount && asmType == VideoPacketType.VIDEO_FRAME) {
                        frameGate.onTransportLoss()
                        requestKeyFrameThrottled("udp_loss")
                    }
                    asmSeq = hdr.frameSeq
                    asmType = hdr.type
                    asmFlags = hdr.flags
                    asmTsUs = hdr.timestampUs
                    asmFragCount = hdr.fragCount
                    asmReceived = 0
                    asmTotalBytes = 0
                    asmParts = arrayOfNulls(hdr.fragCount)
                    asmSeen = BooleanArray(hdr.fragCount)
                }

                if (hdr.fragIndex < asmFragCount && !asmSeen[hdr.fragIndex]) {
                    val part = recvBuf.copyOfRange(DisplayProtocolCodec.UDP_VIDEO_HEADER_SIZE, len)
                    asmSeen[hdr.fragIndex] = true
                    asmParts[hdr.fragIndex] = part
                    asmReceived++
                    asmTotalBytes += payloadLen

                    if (asmReceived == asmFragCount) {
                        val assembled = ByteArray(asmTotalBytes)
                        var off = 0
                        for (i in 0 until asmFragCount) {
                            val p = asmParts[i] ?: continue
                            System.arraycopy(p, 0, assembled, off, p.size)
                            off += p.size
                        }
                        val t = asmType
                        val f = asmFlags
                        val s = asmSeq
                        val ts = asmTsUs
                        resetAssembly()
                        dispatchPacket(t, f, s, ts, assembled)
                    }
                }
            }

            val elapsed = (now - lastStatsMs) / 1000.0
            if (elapsed >= 1.0) {
                val fps = framesInWindow.getAndSet(0) / elapsed
                val mbps = (bytesReceived.getAndSet(0) * 8.0) / 1_000_000.0 / elapsed
                onStats(fps, mbps, decodedFrames.get())
                lastStatsMs = now
            }
        }
    }

    private fun requestKeyFrameThrottled(reason: String) {
        val now = System.currentTimeMillis()
        if (now - lastKeyFrameRequestMs >= 250L) {
            lastKeyFrameRequestMs = now
            onRequestKeyFrame(reason)
        }
    }

    private fun dispatchPacket(type: Byte, flags: Int, seq: Long, tsUs: Long, payload: ByteArray) {
        when (type) {
            VideoPacketType.CURSOR_POS -> {
                if (payload.size >= DisplayProtocolCodec.CURSOR_POS_SIZE) {
                    val bb = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
                    val cx = bb.int
                    val cy = bb.int
                    val vis = bb.get().toInt() != 0
                    onCursorPos(cx, cy, vis)
                }
            }

            VideoPacketType.CURSOR_SHAPE -> {
                if (payload.size >= DisplayProtocolCodec.CURSOR_SHAPE_HEADER_SIZE) {
                    val bb = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
                    val cw = bb.short.toInt() and 0xFFFF
                    val ch = bb.short.toInt() and 0xFFFF
                    val hx = bb.short.toInt() and 0xFFFF
                    val hy = bb.short.toInt() and 0xFFFF
                    val st = bb.get().toInt() and 0xFF
                    bb.get(); bb.get(); bb.get()
                    val pitch = bb.int
                    val px = payload.copyOfRange(DisplayProtocolCodec.CURSOR_SHAPE_HEADER_SIZE, payload.size)
                    onCursorShape(cw, ch, hx, hy, st, pitch, px)
                }
            }

            VideoPacketType.CODEC_CONFIG -> {
                cachedConfig = payload
                queueToDecoder(payload, tsUs, MediaCodec.BUFFER_FLAG_CODEC_CONFIG, isCritical = true)
            }

            VideoPacketType.VIDEO_FRAME -> {
                val isKey = (flags and VideoPacketFlags.KEYFRAME) != 0
                val decision = frameGate.evaluate(seq, isKey)
                if (!decision.shouldDecode) {
                    decision.keyFrameReason?.let { requestKeyFrameThrottled(it) }
                    return
                }
                if (decision.requeueCodecConfig) {
                    cachedConfig?.let { cfg ->
                        queueToDecoder(cfg, tsUs, MediaCodec.BUFFER_FLAG_CODEC_CONFIG, isCritical = true)
                    }
                }
                val mcFlags = if (isKey) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                queueToDecoder(payload, tsUs, mcFlags, isCritical = isKey)
            }
        }
    }

    private fun queueToDecoder(data: ByteArray, ptsUs: Long, flags: Int, isCritical: Boolean) {
        val dec = codec ?: return
        try {
            val attempts = if (isCritical) 4 else 1
            val timeoutUs = if (isCritical) 15_000L else 16_000L
            var inIdx = -1
            for (attempt in 0 until attempts) {
                if (!running.get()) return
                inIdx = dec.dequeueInputBuffer(timeoutUs)
                if (inIdx >= 0) break
            }
            if (inIdx >= 0) {
                val buf = dec.getInputBuffer(inIdx) ?: return
                buf.clear()
                if (data.size <= buf.remaining()) {
                    buf.put(data)
                    dec.queueInputBuffer(inIdx, 0, data.size, ptsUs, flags)
                } else {
                    dec.queueInputBuffer(inIdx, 0, 0, ptsUs, 0)
                    frameGate.onTransportLoss()
                    requestKeyFrameThrottled("oversize")
                }
            } else {
                // Never silently drop a frame without triggering keyframe recovery
                frameGate.onTransportLoss()
                requestKeyFrameThrottled("input_timeout")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Decode queue error: ${e.message}")
            frameGate.onTransportLoss()
            requestKeyFrameThrottled("decode_err")
        }
    }

    private fun outputLoop() {
        val info = MediaCodec.BufferInfo()
        try {
            while (running.get()) {
                val dec = codec ?: break
                val outIdx = dec.dequeueOutputBuffer(info, 10_000L)
                if (outIdx >= 0) {
                    // Render immediately to Surface for lowest possible glass-to-glass latency
                    dec.releaseOutputBuffer(outIdx, true)
                    framesInWindow.incrementAndGet()
                    decodedFrames.incrementAndGet()
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    Log.i(TAG, "Output format changed: ${dec.outputFormat}")
                }
            }
        } catch (_: IllegalStateException) {
            // Codec stopped/released during teardown
        } catch (e: Exception) {
            if (running.get()) {
                Log.w(TAG, "Video output loop ended: ${e.message}")
            }
        }
    }

    private fun releaseCodec() {
        try {
            codec?.stop()
        } catch (_: Exception) {
        }
        try {
            codec?.release()
        } catch (_: Exception) {
        }
        codec = null
    }

    companion object {
        private const val TAG = "KdispVideo"
    }
}

/**
 * Pure reference-safe frame gate preventing orphan P-frame decoding after sequence gaps,
 * UDP loss, or input buffer timeouts (KT-204 / KT-214).
 */
internal class VideoFrameGate {
    data class Decision(
        val shouldDecode: Boolean,
        val requeueCodecConfig: Boolean = false,
        val keyFrameReason: String? = null
    )

    @Volatile private var awaitingKeyframe: Boolean = false
    private var lastVideoSeq: Long = -1L

    fun isAwaitingKeyframe(): Boolean = awaitingKeyframe

    fun onTransportLoss() {
        awaitingKeyframe = true
    }

    fun evaluate(seq: Long, isKeyframe: Boolean): Decision {
        if (!isKeyframe && lastVideoSeq >= 0L && seq > lastVideoSeq + 1L) {
            awaitingKeyframe = true
            lastVideoSeq = seq
            return Decision(shouldDecode = false, keyFrameReason = "seq_gap")
        }

        if (awaitingKeyframe && !isKeyframe) {
            lastVideoSeq = seq
            return Decision(shouldDecode = false, keyFrameReason = "awaiting_keyframe")
        }

        val recovering = awaitingKeyframe && isKeyframe
        if (isKeyframe) {
            awaitingKeyframe = false
        }
        lastVideoSeq = seq
        return Decision(shouldDecode = true, requeueCodecConfig = recovering)
    }
}
