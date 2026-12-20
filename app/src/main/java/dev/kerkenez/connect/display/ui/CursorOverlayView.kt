package dev.kerkenez.connect.display.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/**
 * Lightweight hardware cursor overlay drawing received Windows cursor shape & hotspot
 * independently of the video SurfaceView at native panel refresh rate.
 */
class CursorOverlayView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var cursorBitmap: Bitmap? = null
    private var hotX: Int = 0
    private var hotY: Int = 0
    private var cursorX: Int = 0
    private var cursorY: Int = 0
    private var cursorVisible: Boolean = false
    private var remoteWidth: Int = 1920
    private var remoteHeight: Int = 1080
    var showCursorEnabled: Boolean = true

    init {
        isFocusable = false
        isClickable = false
        setWillNotDraw(false)
    }

    fun setRemoteResolution(w: Int, h: Int) {
        remoteWidth = w.coerceAtLeast(1)
        remoteHeight = h.coerceAtLeast(1)
    }

    fun updateCursorPos(x: Int, y: Int, visible: Boolean) {
        cursorX = x
        cursorY = y
        cursorVisible = visible
        postInvalidateOnAnimation()
    }

    fun updateCursorShape(w: Int, h: Int, hx: Int, hy: Int, shapeType: Int, pitch: Int, pixels: ByteArray) {
        if (w <= 0 || h <= 0) return
        val bmp = try {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        } catch (_: Exception) {
            return
        }

        if (shapeType == 2 || shapeType == 4) {
            // Color BGRA or MaskedColor
            val argb = IntArray(w * h)
            for (y in 0 until h) {
                val rowOff = y * pitch
                for (x in 0 until w) {
                    val idx = rowOff + x * 4
                    if (idx + 3 < pixels.size) {
                        val b = pixels[idx].toInt() and 0xFF
                        val g = pixels[idx + 1].toInt() and 0xFF
                        val r = pixels[idx + 2].toInt() and 0xFF
                        val a = if (shapeType == 4) 0xFF else (pixels[idx + 3].toInt() and 0xFF)
                        argb[y * w + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
            }
            bmp.setPixels(argb, 0, w, 0, 0, w, h)
        } else {
            // Monochrome AND/XOR mask (height is half of mask buffer height)
            val realH = (h / 2).coerceAtLeast(1)
            val argb = IntArray(w * realH)
            for (y in 0 until realH) {
                for (x in 0 until w) {
                    val byteIdx = y * pitch + (x / 8)
                    val bit = 7 - (x % 8)
                    val andBit = if (byteIdx < pixels.size) ((pixels[byteIdx].toInt() shr bit) and 1) else 1
                    val xorIdx = (y + realH) * pitch + (x / 8)
                    val xorBit = if (xorIdx < pixels.size) ((pixels[xorIdx].toInt() shr bit) and 1) else 0
                    argb[y * w + x] = when {
                        andBit == 0 && xorBit == 0 -> Color.BLACK
                        andBit == 0 && xorBit == 1 -> Color.WHITE
                        else -> Color.TRANSPARENT
                    }
                }
            }
            val monoBmp = Bitmap.createBitmap(w, realH, Bitmap.Config.ARGB_8888)
            monoBmp.setPixels(argb, 0, w, 0, 0, w, realH)
            bmp.recycle()
            replaceBitmap(monoBmp, hx, hy)
            return
        }

        replaceBitmap(bmp, hx, hy)
    }

    private fun replaceBitmap(next: Bitmap, hx: Int, hy: Int) {
        post {
            cursorBitmap?.recycle()
            cursorBitmap = next
            hotX = hx
            hotY = hy
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (!showCursorEnabled || !cursorVisible) return
        val bmp = cursorBitmap ?: return
        val sx = width.toFloat() / remoteWidth.toFloat()
        val sy = height.toFloat() / remoteHeight.toFloat()
        val drawX = cursorX * sx - hotX * sx
        val drawY = cursorY * sy - hotY * sy
        canvas.drawBitmap(bmp, drawX, drawY, paint)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cursorBitmap?.recycle()
        cursorBitmap = null
    }
}
