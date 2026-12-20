package dev.kerkenez.connect.display.input

import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import dev.kerkenez.connect.display.protocol.DisplayProtocolCodec
import dev.kerkenez.connect.display.protocol.KeyInputAction
import dev.kerkenez.connect.display.protocol.PenInputAction
import dev.kerkenez.connect.display.protocol.PenInputFlags
import dev.kerkenez.connect.display.protocol.TouchInputAction
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Decoupled, high-frequency digitizer (S-Pen / USI / EMR) & multi-touch sender.
 * Iterates full event.historySize batches so 240 Hz stylus sampling is never throttled to 60 Hz,
 * decomposes polar AXIS_TILT + AXIS_ORIENTATION into Cartesian tiltX/tiltY (-90..+90 deg),
 * and writes fixed 32-byte KDI1 packets on a dedicated network thread.
 */
class InputSender(
    private val outputStream: OutputStream,
    @Volatile var inputMode: String = "pen_touch" // "pen_touch", "pen_only", "touch_only"
) {
    private val queue = LinkedBlockingQueue<ByteArray>(512)
    private val running = AtomicBoolean(false)
    private val seq = AtomicInteger(0)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var thread: Thread? = null
    @Volatile private var stylusInRange = false
    @Volatile private var lastStylusX = 0f
    @Volatile private var lastStylusY = 0f
    @Volatile private var lastStylusW = 1
    @Volatile private var lastStylusH = 1
    private val pendingHoverExit = Runnable {
        if (running.get() && stylusInRange) {
            stylusInRange = false
            emitPen(
                action = PenInputAction.HOVER_EXIT,
                flags = 0,
                x = lastStylusX,
                y = lastStylusY,
                pressure = 0f,
                tiltX = 0,
                tiltY = 0,
                viewW = lastStylusW,
                viewH = lastStylusH,
                tsUs = nowUs()
            )
        }
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        thread = Thread({ writerLoop() }, "KdispInputSender").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    fun stop() {
        running.set(false)
        mainHandler.removeCallbacks(pendingHoverExit)
        stylusInRange = false
        thread?.interrupt()
        try {
            outputStream.close()
        } catch (_: Exception) {
        }
    }

    fun handleMotionEvent(
        event: MotionEvent,
        viewWidth: Int,
        viewHeight: Int,
        offsetX: Float = 0f,
        offsetY: Float = 0f
    ): Boolean {
        if (viewWidth <= 0 || viewHeight <= 0) return false
        val toolType = event.getToolType(0)
        val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER

        if (isStylus) {
            if (inputMode == "touch_only") return false
            handleStylusEvent(event, viewWidth, viewHeight, offsetX, offsetY, toolType == MotionEvent.TOOL_TYPE_ERASER)
            return true
        }

        if (inputMode == "pen_only" || stylusInRange) {
            return true // Palm rejection
        }

        handleTouchEvent(event, viewWidth, viewHeight, offsetX, offsetY)
        return true
    }

    fun sendUnicodeChar(ch: Char) {
        val pkt = ByteArray(DisplayProtocolCodec.INPUT_PACKET_SIZE)
        DisplayProtocolCodec.writeKeyPacket(pkt, seq.incrementAndGet(), nowUs(), KeyInputAction.UNICODE_CHAR, 0, 0, ch.code)
        enqueue(pkt)
    }

    fun sendVirtualKey(vkCode: Int, isDown: Boolean) {
        val pkt = ByteArray(DisplayProtocolCodec.INPUT_PACKET_SIZE)
        DisplayProtocolCodec.writeKeyPacket(pkt, seq.incrementAndGet(), nowUs(), if (isDown) KeyInputAction.DOWN else KeyInputAction.UP, 0, vkCode, 0)
        enqueue(pkt)
    }

    private fun handleStylusEvent(
        event: MotionEvent,
        w: Int,
        h: Int,
        offsetX: Float,
        offsetY: Float,
        isEraser: Boolean
    ) {
        val action = when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER -> {
                mainHandler.removeCallbacks(pendingHoverExit)
                stylusInRange = true
                PenInputAction.HOVER_ENTER
            }
            MotionEvent.ACTION_HOVER_MOVE -> {
                mainHandler.removeCallbacks(pendingHoverExit)
                stylusInRange = true
                PenInputAction.HOVER_MOVE
            }
            MotionEvent.ACTION_HOVER_EXIT -> {
                mainHandler.removeCallbacks(pendingHoverExit)
                stylusInRange = false
                PenInputAction.HOVER_EXIT
            }
            MotionEvent.ACTION_DOWN -> {
                mainHandler.removeCallbacks(pendingHoverExit)
                stylusInRange = true
                PenInputAction.DOWN
            }
            MotionEvent.ACTION_MOVE -> {
                mainHandler.removeCallbacks(pendingHoverExit)
                stylusInRange = true
                PenInputAction.MOVE
            }
            MotionEvent.ACTION_UP -> {
                mainHandler.removeCallbacks(pendingHoverExit)
                PenInputAction.UP
            }
            MotionEvent.ACTION_CANCEL -> {
                mainHandler.removeCallbacks(pendingHoverExit)
                stylusInRange = false
                PenInputAction.CANCEL
            }
            else -> return
        }

        val localX = event.getX(0) - offsetX
        val localY = event.getY(0) - offsetY
        lastStylusX = localX
        lastStylusY = localY
        lastStylusW = w
        lastStylusH = h

        var flags = 0
        if ((event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0) flags = flags or PenInputFlags.BARREL_BUTTON
        if ((event.buttonState and MotionEvent.BUTTON_STYLUS_SECONDARY) != 0) flags = flags or PenInputFlags.SECONDARY_BUTTON
        if (isEraser) flags = flags or PenInputFlags.ERASER_INVERTED

        // Stream all batched historical samples first (preserves 240 Hz EMR sampling!)
        if (action == PenInputAction.MOVE || action == PenInputAction.HOVER_MOVE) {
            for (i in 0 until event.historySize) {
                val (tx, ty) = decomposeTilt(
                    event.getHistoricalAxisValue(MotionEvent.AXIS_TILT, 0, i),
                    event.getHistoricalAxisValue(MotionEvent.AXIS_ORIENTATION, 0, i)
                )
                emitPen(
                    action = action,
                    flags = flags.toByte(),
                    x = event.getHistoricalX(0, i) - offsetX,
                    y = event.getHistoricalY(0, i) - offsetY,
                    pressure = event.getHistoricalPressure(0, i),
                    tiltX = tx,
                    tiltY = ty,
                    viewW = w,
                    viewH = h,
                    tsUs = event.getHistoricalEventTime(i) * 1000L
                )
            }
        }

        val (tx, ty) = decomposeTilt(
            event.getAxisValue(MotionEvent.AXIS_TILT, 0),
            event.getAxisValue(MotionEvent.AXIS_ORIENTATION, 0)
        )
        val penPressure = if (action == PenInputAction.UP || action == PenInputAction.CANCEL || action == PenInputAction.HOVER_EXIT) {
            0f
        } else {
            event.getPressure(0)
        }
        emitPen(
            action = action,
            flags = flags.toByte(),
            x = localX,
            y = localY,
            pressure = penPressure,
            tiltX = tx,
            tiltY = ty,
            viewW = w,
            viewH = h,
            tsUs = event.eventTime * 1000L
        )
        if (action == PenInputAction.UP) {
            mainHandler.postDelayed(pendingHoverExit, 120L)
        }
    }

    private fun handleTouchEvent(event: MotionEvent, w: Int, h: Int, offsetX: Float, offsetY: Float) {
        val count = event.pointerCount.coerceAtMost(10)
        val masked = event.actionMasked
        val actionIdx = event.actionIndex

        when (masked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                emitTouch(TouchInputAction.DOWN, event, actionIdx, count, w, h, offsetX, offsetY)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                emitTouch(TouchInputAction.UP, event, actionIdx, count, w, h, offsetX, offsetY)
            }
            MotionEvent.ACTION_CANCEL -> {
                for (p in 0 until count) {
                    emitTouch(TouchInputAction.CANCEL, event, p, count, w, h, offsetX, offsetY)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                for (p in 0 until count) {
                    emitTouch(TouchInputAction.MOVE, event, p, count, w, h, offsetX, offsetY)
                }
            }
        }
    }

    private fun emitPen(
        action: Byte,
        flags: Byte,
        x: Float,
        y: Float,
        pressure: Float,
        tiltX: Int,
        tiltY: Int,
        viewW: Int,
        viewH: Int,
        tsUs: Long
    ) {
        val nx = normalize(x, viewW)
        val ny = normalize(y, viewH)
        val pVal = (pressure.coerceIn(0f, 1f) * 1024f).roundToInt()
        val pkt = ByteArray(DisplayProtocolCodec.INPUT_PACKET_SIZE)
        DisplayProtocolCodec.writePenPacket(pkt, seq.incrementAndGet(), tsUs, action, flags, nx, ny, pVal, tiltX, tiltY, 0)
        enqueue(pkt)
    }

    private fun emitTouch(
        action: Byte,
        event: MotionEvent,
        index: Int,
        count: Int,
        viewW: Int,
        viewH: Int,
        offsetX: Float,
        offsetY: Float
    ) {
        val nx = normalize(event.getX(index) - offsetX, viewW)
        val ny = normalize(event.getY(index) - offsetY, viewH)
        val pVal = (event.getPressure(index).coerceIn(0f, 1f) * 1024f).roundToInt()
        val major = event.getTouchMajor(index).roundToInt().coerceIn(4, 120)
        val minor = event.getTouchMinor(index).roundToInt().coerceIn(4, 120)
        val pkt = ByteArray(DisplayProtocolCodec.INPUT_PACKET_SIZE)
        DisplayProtocolCodec.writeTouchPacket(
            pkt, seq.incrementAndGet(), event.eventTime * 1000L, action,
            event.getPointerId(index), count, index, nx, ny, major, minor, pVal
        )
        enqueue(pkt)
    }

    private fun enqueue(pkt: ByteArray) {
        if (!queue.offer(pkt)) {
            queue.poll()
            queue.offer(pkt)
        }
    }

    private fun writerLoop() {
        try {
            while (running.get()) {
                val pkt = queue.take()
                outputStream.write(pkt)
                // Flush immediately for lowest possible stylus latency
                if (queue.isEmpty()) outputStream.flush()
            }
        } catch (_: InterruptedException) {
        } catch (_: Exception) {
        }
    }

    companion object {
        fun normalize(coord: Float, maxSize: Int): Int {
            if (maxSize <= 1) return 0
            return ((coord / (maxSize - 1).toFloat()).coerceIn(0f, 1f) * 65535f).roundToInt()
        }

        /**
         * Decomposes Android polar AXIS_TILT (radians from vertical) and AXIS_ORIENTATION
         * into Windows Ink Cartesian tiltX / tiltY in degrees (-90..+90).
         */
        fun decomposeTilt(tiltRad: Float, orientationRad: Float): Pair<Int, Int> {
            if (tiltRad <= 0.001f) return 0 to 0
            val tiltDeg = Math.toDegrees(tiltRad.toDouble()).coerceIn(0.0, 90.0)
            val tx = (sin(orientationRad.toDouble()) * tiltDeg).roundToInt().coerceIn(-90, 90)
            val ty = (-cos(orientationRad.toDouble()) * tiltDeg).roundToInt().coerceIn(-90, 90)
            return tx to ty
        }

        private fun nowUs(): Long = System.nanoTime() / 1000L
    }
}
