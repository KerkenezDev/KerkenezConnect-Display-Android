package dev.kerkenez.connect.display

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.kerkenez.connect.display.display.DisplayMetricsHelper
import dev.kerkenez.connect.display.display.DisplayPrefs
import dev.kerkenez.connect.display.input.InputSender
import dev.kerkenez.connect.display.net.ActiveSessionContext
import dev.kerkenez.connect.display.net.ActiveSessionHolder
import dev.kerkenez.connect.display.protocol.DisplayErrorCodes
import dev.kerkenez.connect.display.protocol.DisplayMessageTypes
import dev.kerkenez.connect.display.protocol.DisplayProtocolCodec
import dev.kerkenez.connect.display.ui.CursorOverlayView
import dev.kerkenez.connect.display.ui.DisplayDarkTheme as DT
import dev.kerkenez.connect.display.video.VideoDecoderPipeline
import org.json.JSONObject
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket

class DisplaySessionActivity : AppCompatActivity(), SurfaceHolder.Callback {
    private lateinit var prefs: DisplayPrefs
    private lateinit var rootLayout: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var cursorOverlay: CursorOverlayView
    private lateinit var statsText: TextView
    private lateinit var pillHandle: TextView
    private lateinit var pillMenu: LinearLayout

    private var remoteWidth: Int = 1920
    private var remoteHeight: Int = 1080
    private var session: ActiveSessionContext? = null
    private var videoSocket: Socket? = null
    private var videoUdpSocket: DatagramSocket? = null
    private var inputSocket: Socket? = null
    private var decoder: VideoDecoderPipeline? = null
    private var inputSender: InputSender? = null
    @Volatile private var closing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = DisplayPrefs(this)
        session = ActiveSessionHolder.current
        val ctx = session ?: run {
            finish()
            return
        }

        if (prefs.keepScreenAwake) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        applyImmersiveFullscreen()
        applySmartOrientationLock(ctx.width, ctx.height)
        applyPreferredRefreshRate(ctx.refreshHz)

        remoteWidth = ctx.width.coerceAtLeast(1)
        remoteHeight = ctx.height.coerceAtLeast(1)

        rootLayout = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        surfaceView = SurfaceView(this).apply {
            holder.addCallback(this@DisplaySessionActivity)
        }
        cursorOverlay = CursorOverlayView(this).apply {
            showCursorEnabled = prefs.showHoverCursor
            setRemoteResolution(remoteWidth, remoteHeight)
        }

        rootLayout.addView(surfaceView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        rootLayout.addView(cursorOverlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        rootLayout.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateVideoSurfaceBounds() }

        buildEdgePill(rootLayout)
        setContentView(rootLayout)

        startControlReadLoop(ctx)
    }

    private fun updateVideoSurfaceBounds() {
        if (!::rootLayout.isInitialized || !::surfaceView.isInitialized) return
        val availW = rootLayout.width
        val availH = rootLayout.height
        if (availW <= 0 || availH <= 0 || remoteWidth <= 0 || remoteHeight <= 0) return

        val srcAspect = remoteWidth.toDouble() / remoteHeight.toDouble()
        val dstAspect = availW.toDouble() / availH.toDouble()
        val fitW: Int
        val fitH: Int
        if (dstAspect > srcAspect) {
            fitH = availH
            fitW = (availH * srcAspect).toInt().coerceIn(1, availW)
        } else {
            fitW = availW
            fitH = (availW / srcAspect).toInt().coerceIn(1, availH)
        }

        val curLp = surfaceView.layoutParams as? FrameLayout.LayoutParams
        if (curLp == null || curLp.width != fitW || curLp.height != fitH || curLp.gravity != Gravity.CENTER) {
            surfaceView.layoutParams = FrameLayout.LayoutParams(fitW, fitH, Gravity.CENTER)
            cursorOverlay.layoutParams = FrameLayout.LayoutParams(fitW, fitH, Gravity.CENTER)
        }
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val sender = inputSender
        if (sender != null && sender.handleMotionEvent(event, surfaceView.width, surfaceView.height, surfaceView.left.toFloat(), surfaceView.top.toFloat())) {
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // Let the collapsible edge pill buttons handle their own taps
        if (isPointInsidePill(ev.rawX, ev.rawY)) {
            return super.dispatchTouchEvent(ev)
        }
        val sender = inputSender
        if (sender != null) {
            pillMenu.visibility = View.GONE
            sender.handleMotionEvent(ev, surfaceView.width, surfaceView.height, surfaceView.left.toFloat(), surfaceView.top.toFloat())
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun isPointInsidePill(rawX: Float, rawY: Float): Boolean {
        if (!::pillHandle.isInitialized || !::pillMenu.isInitialized) return false
        if (isInsideView(pillHandle, rawX, rawY)) return true
        if (pillMenu.visibility == View.VISIBLE && isInsideView(pillMenu, rawX, rawY)) return true
        return false
    }

    private fun isInsideView(view: View, rawX: Float, rawY: Float): Boolean {
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val slop = DT.dp(this, 8)
        return rawX >= loc[0] - slop &&
            rawX <= loc[0] + view.width + slop &&
            rawY >= loc[1] - slop &&
            rawY <= loc[1] + view.height + slop
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val ctx = session ?: return
        Thread({ connectMediaAndStart(ctx, holder) }, "KdispMediaConnect").start()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        teardown(sendStop = false)
    }

    private fun connectMediaAndStart(ctx: ActiveSessionContext, holder: SurfaceHolder) {
        try {
            val useUdpVideo = ctx.videoTransport.equals("udp", ignoreCase = true) && ctx.mediaMode == "pc_listen"
            val iSock: Socket
            val vSock: Socket?
            val vUdp: DatagramSocket?

            if (ctx.mediaMode == "android_listen" && ctx.videoServerSocket != null && ctx.inputServerSocket != null) {
                ctx.videoServerSocket.soTimeout = 10_000
                ctx.inputServerSocket.soTimeout = 10_000
                vSock = ctx.videoServerSocket.accept()
                iSock = ctx.inputServerSocket.accept()
                vUdp = null
            } else if (useUdpVideo) {
                vSock = null
                vUdp = DatagramSocket().apply {
                    receiveBufferSize = 2 * 1024 * 1024
                    soTimeout = 200
                }
                iSock = connectWithRetry(ctx.pcIp, ctx.inputPort, 12_000L)
            } else {
                vSock = connectWithRetry(ctx.pcIp, ctx.videoPort, 12_000L)
                iSock = connectWithRetry(ctx.pcIp, ctx.inputPort, 12_000L)
                vUdp = null
            }

            vSock?.tcpNoDelay = true
            iSock.tcpNoDelay = true
            videoSocket = vSock
            videoUdpSocket = vUdp
            inputSocket = iSock

            val linkLabel = when {
                ctx.transport.equals("usb", ignoreCase = true) -> "USB"
                useUdpVideo -> "Wi-Fi UDP"
                else -> "Wi-Fi TCP"
            }

            inputSender = InputSender(iSock.getOutputStream(), prefs.inputMode).also { it.start() }
            decoder = VideoDecoderPipeline(
                inputStream = vSock?.getInputStream(),
                surface = holder.surface,
                width = ctx.width,
                height = ctx.height,
                refreshHz = ctx.refreshHz,
                isHevc = ctx.isHevc,
                onCursorPos = { x, y, vis -> cursorOverlay.updateCursorPos(x, y, vis) },
                onCursorShape = { w, h, hx, hy, st, pitch, px -> cursorOverlay.updateCursorShape(w, h, hx, hy, st, pitch, px) },
                onRequestKeyFrame = { reason -> sendControlAsync(DisplayMessageTypes.REQUEST_KEY_FRAME, JSONObject().put("reason", reason)) },
                onStats = { fps, mbps, _ ->
                    runOnUiThread {
                        statsText.text = String.format("%s • %.1f FPS • %.1f Mbps • %dHz", linkLabel, fps, mbps, ctx.refreshHz)
                    }
                },
                udpSocket = vUdp,
                udpPeer = if (useUdpVideo) InetSocketAddress(ctx.pcIp, ctx.videoPort) else null,
                sessionToken = ctx.sessionToken
            ).also { it.start() }
        } catch (_: Exception) {
            teardown(sendStop = false)
            runOnUiThread { finish() }
        }
    }

    private fun connectWithRetry(host: String, port: Int, maxWaitMs: Long): Socket {
        val deadline = System.currentTimeMillis() + maxWaitMs
        var lastErr: Exception? = null
        while (!closing && System.currentTimeMillis() < deadline) {
            val s = Socket()
            try {
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(host, port), 1_000)
                return s
            } catch (e: Exception) {
                lastErr = e
                try { s.close() } catch (_: Exception) {}
                try { Thread.sleep(150) } catch (_: InterruptedException) {}
            }
        }
        throw lastErr ?: java.io.IOException("Timed out connecting to $host:$port")
    }

    private fun startControlReadLoop(ctx: ActiveSessionContext) {
        Thread({
            try {
                val input = ctx.controlSocket.inputStream
                while (!closing) {
                    val env = DisplayProtocolCodec.readEnvelope(input) ?: break
                    when (env.type) {
                        DisplayMessageTypes.HEARTBEAT_PING -> {
                            sendControlAsync(DisplayMessageTypes.HEARTBEAT_PONG, env.payload)
                        }
                        DisplayMessageTypes.ORIENTATION_CHANGED -> {
                            val w = env.payload.optInt("width", ctx.width)
                            val h = env.payload.optInt("height", ctx.height)
                            val hz = env.payload.optInt("refreshHz", ctx.refreshHz)
                            runOnUiThread {
                                remoteWidth = w.coerceAtLeast(1)
                                remoteHeight = h.coerceAtLeast(1)
                                updateVideoSurfaceBounds()
                                cursorOverlay.setRemoteResolution(w, h)
                                applySmartOrientationLock(w, h)
                                applyPreferredRefreshRate(hz)
                                decoder?.updateRemoteMode(w, h, hz)
                            }
                        }
                        DisplayMessageTypes.STOP, DisplayMessageTypes.ERROR -> {
                            break
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                if (!closing) {
                    teardown(sendStop = false)
                    runOnUiThread { finish() }
                }
            }
        }, "KdispControlRx").start()
    }

    private fun sendControlAsync(type: String, payload: JSONObject) {
        val ctx = session ?: return
        Thread {
            try {
                synchronized(ctx.controlSocket) {
                    DisplayProtocolCodec.writeEnvelope(ctx.controlSocket.outputStream, type, payload, ctx.sessionId)
                }
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun applyImmersiveFullscreen() {
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    /**
     * Smart orientation lock (KT-60): allows 0/180 flip matching Windows orientation
     * while strictly refusing sideways squishing.
     */
    private fun applySmartOrientationLock(width: Int, height: Int) {
        requestedOrientation = if (width >= height) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
    }

    private fun applyPreferredRefreshRate(targetHz: Int) {
        try {
            @Suppress("DEPRECATION")
            val display = if (Build.VERSION.SDK_INT >= 30) display ?: windowManager.defaultDisplay else windowManager.defaultDisplay
            val modeId = DisplayMetricsHelper.findBestDisplayModeId(display, targetHz)
            window.attributes = window.attributes.apply {
                preferredDisplayModeId = modeId
            }
        } catch (_: Exception) {
        }
    }

    private fun buildEdgePill(root: FrameLayout) {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            setPadding(0, DT.dp(this@DisplaySessionActivity, 12), DT.dp(this@DisplaySessionActivity, 12), 0)
        }

        pillHandle = TextView(this).apply {
            text = "⋯"
            textSize = 18f
            setTextColor(DT.TEXT_PRIMARY)
            alpha = 0.6f
            background = DT.roundedRect(
                this@DisplaySessionActivity, Color.parseColor("#CC141923"), Color.parseColor("#334155"), 10
            )
            setPadding(DT.dp(this@DisplaySessionActivity, 12), DT.dp(this@DisplaySessionActivity, 5), DT.dp(this@DisplaySessionActivity, 12), DT.dp(this@DisplaySessionActivity, 5))
        }

        pillMenu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = DT.roundedRect(
                this@DisplaySessionActivity, Color.parseColor("#E6141923"), DT.BORDER, 12
            )
            setPadding(DT.dp(this@DisplaySessionActivity, 14), DT.dp(this@DisplaySessionActivity, 12), DT.dp(this@DisplaySessionActivity, 14), DT.dp(this@DisplaySessionActivity, 12))
            visibility = View.GONE
        }

        statsText = TextView(this).apply {
            text = "Streaming..."
            textSize = 12f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, 0, 0, DT.dp(this@DisplaySessionActivity, 10))
        }

        val btnGap = DT.dp(this, 8)
        val btnMode = Button(this).apply {
            DT.styleSecondaryButton(this@DisplaySessionActivity, this, "Mode: ${prefs.inputMode}")
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = btnGap }
            setOnClickListener {
                val next = when (prefs.inputMode) {
                    "pen_touch" -> "pen_only"
                    "pen_only" -> "touch_only"
                    else -> "pen_touch"
                }
                prefs.inputMode = next
                inputSender?.inputMode = next
                text = "Mode: $next"
            }
        }

        val btnKeyboard = Button(this).apply {
            DT.styleSecondaryButton(this@DisplaySessionActivity, this, "Keyboard")
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = btnGap }
            setOnClickListener {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
                pillMenu.visibility = View.GONE
            }
        }

        val btnDisconnect = Button(this).apply {
            DT.styleDangerButton(this@DisplaySessionActivity, this, "Disconnect")
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            setOnClickListener {
                teardown(sendStop = true)
                finish()
            }
        }

        pillMenu.addView(statsText)
        pillMenu.addView(btnMode)
        pillMenu.addView(btnKeyboard)
        pillMenu.addView(btnDisconnect)

        pillHandle.setOnClickListener {
            pillMenu.visibility = if (pillMenu.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            pillHandle.alpha = if (pillMenu.visibility == View.VISIBLE) 0.95f else 0.45f
        }

        wrapper.addView(pillHandle)
        wrapper.addView(pillMenu)
        root.addView(
            wrapper,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
        )
    }

    private fun teardown(sendStop: Boolean) {
        if (closing) return
        closing = true
        if (sendStop) {
            sendControlAsync(DisplayMessageTypes.STOP, JSONObject().put("reason", DisplayErrorCodes.USER_STOPPED))
        }
        decoder?.stop(); decoder = null
        inputSender?.stop(); inputSender = null
        try { videoSocket?.close() } catch (_: Exception) {}
        try { videoUdpSocket?.close() } catch (_: Exception) {}
        try { inputSocket?.close() } catch (_: Exception) {}
        ActiveSessionHolder.clear()
    }

    override fun onDestroy() {
        teardown(sendStop = true)
        super.onDestroy()
    }
}
