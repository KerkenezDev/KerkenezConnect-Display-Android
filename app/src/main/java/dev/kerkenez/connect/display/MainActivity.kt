package dev.kerkenez.connect.display

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import dev.kerkenez.connect.display.crypto.DisplayIdentityStore
import dev.kerkenez.connect.display.crypto.PairedPc
import dev.kerkenez.connect.display.display.DisplayMetricsHelper
import dev.kerkenez.connect.display.display.DisplayPrefs
import dev.kerkenez.connect.display.net.ActiveSessionContext
import dev.kerkenez.connect.display.net.ActiveSessionHolder
import dev.kerkenez.connect.display.net.DisplayReadinessServer
import dev.kerkenez.connect.display.net.DisplayReadinessService
import dev.kerkenez.connect.display.net.DisplayTlsFactory
import dev.kerkenez.connect.display.protocol.DisplayMessageTypes
import dev.kerkenez.connect.display.protocol.DisplayProtocolCodec
import dev.kerkenez.connect.display.ui.DisplayDarkTheme as DT
import org.json.JSONObject
import java.net.InetSocketAddress
import javax.net.ssl.SSLSocket

class MainActivity : AppCompatActivity() {
    private lateinit var identityStore: DisplayIdentityStore
    private lateinit var prefs: DisplayPrefs
    private var readinessServer: DisplayReadinessServer? = null
    private lateinit var statusLabel: TextView
    private lateinit var pairedContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Free rotation pre-connection (KT-60)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        identityStore = DisplayIdentityStore(this)
        prefs = DisplayPrefs(this)

        buildUi()
        startReadinessListener()

        if (intent?.getBooleanExtra("auto_connect", false) == true) {
            setStatus("Ready for USB connection from PC...", "info")
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPairedPcs()
    }

    override fun onDestroy() {
        readinessServer?.stop()
        readinessServer = null
        super.onDestroy()
    }

    private fun startReadinessListener() {
        readinessServer?.stop()
        readinessServer = DisplayReadinessServer(this, identityStore, prefs) { msg ->
            runOnUiThread {
                setStatus(msg, "ready")
                refreshPairedPcs()
            }
        }.also { it.start() }
    }

    private fun setStatus(text: String, kind: String) {
        DT.applyStatusPill(this, statusLabel, text, kind)
    }

    private fun friendlyDeviceName(): String = DisplayMetricsHelper.getFriendlyDeviceName(this)

    private fun buildUi() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(DT.BG_CANVAS)
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        DT.applySystemBarInsets(root, extraHorizDp = 24, extraVertDp = 20)
        scroll.addView(root)

        val panel = DisplayMetricsHelper.queryPanelCapabilities(this)

        // Header
        root.addView(TextView(this).apply {
            text = "Kerkenez Display"
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DT.TEXT_PRIMARY)
        })
        root.addView(TextView(this).apply {
            val hzList = panel.supportedRefreshRatesHz.joinToString(", ") { "${it} Hz" }
            text = "${friendlyDeviceName()} • ${panel.landscapeWidth}×${panel.landscapeHeight} • $hzList"
            textSize = 13.5f
            setTextColor(DT.TEXT_SECONDARY)
            setPadding(0, DT.dp(this@MainActivity, 4), 0, DT.dp(this@MainActivity, 16))
        })

        // Status pill
        statusLabel = TextView(this).apply {
            textSize = 13.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DT.dp(this@MainActivity, 18) }
        }
        setStatus("Listening on port ${prefs.controlPort} for USB & Wi-Fi", "ready")
        root.addView(statusLabel)

        // Action row
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DT.dp(this@MainActivity, 16) }
        }
        val btnPair = Button(this).apply {
            DT.stylePrimaryButton(this@MainActivity, this, "Pair with PC")
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = DT.dp(this@MainActivity, 10) }
            setOnClickListener { showPairDialog() }
        }
        val btnSettings = Button(this).apply {
            DT.styleSecondaryButton(this@MainActivity, this, "Display Settings")
            setOnClickListener { startActivity(Intent(this@MainActivity, DisplaySettingsActivity::class.java)) }
        }
        btnRow.addView(btnPair)
        btnRow.addView(btnSettings)
        root.addView(btnRow)

        // Background service toggle card
        val readyCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = DT.roundedRect(this@MainActivity, DT.BG_CARD, DT.BORDER, 14)
            setPadding(DT.dp(this@MainActivity, 18), DT.dp(this@MainActivity, 14), DT.dp(this@MainActivity, 18), DT.dp(this@MainActivity, 14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DT.dp(this@MainActivity, 22) }
        }
        val readySwitch = Switch(this).apply {
            DT.styleSwitch(this, "Keep ready in background", prefs.readyServiceEnabled)
            setOnCheckedChangeListener { _, checked ->
                prefs.readyServiceEnabled = checked
                val svcIntent = Intent(this@MainActivity, DisplayReadinessService::class.java)
                if (checked) {
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(svcIntent) else startService(svcIntent)
                } else {
                    stopService(svcIntent)
                }
            }
        }
        readyCard.addView(readySwitch)
        readyCard.addView(TextView(this).apply {
            text = "Keeps a lightweight notification active so Windows can connect anytime."
            textSize = 12f
            setTextColor(DT.TEXT_SECONDARY)
            setPadding(0, DT.dp(this@MainActivity, 4), 0, 0)
        })
        root.addView(readyCard)

        // Paired PCs section
        root.addView(TextView(this).apply {
            text = "PAIRED PCS"
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DT.ACCENT_TEXT)
            setPadding(DT.dp(this@MainActivity, 2), 0, 0, DT.dp(this@MainActivity, 10))
        })

        pairedContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(pairedContainer)

        setContentView(scroll)
    }

    private fun refreshPairedPcs() {
        pairedContainer.removeAllViews()
        val pcs = identityStore.getPairedPcs()
        if (pcs.isEmpty()) {
            val empty = TextView(this).apply {
                text = "No PCs paired yet.\nPlug in via USB and pair from Kerkenez Connect on Windows, or tap \"Pair with PC\"."
                textSize = 13.5f
                setTextColor(DT.TEXT_SECONDARY)
                background = DT.roundedRect(this@MainActivity, DT.BG_CARD, DT.BORDER, 14)
                setPadding(DT.dp(this@MainActivity, 18), DT.dp(this@MainActivity, 18), DT.dp(this@MainActivity, 18), DT.dp(this@MainActivity, 18))
            }
            pairedContainer.addView(empty)
            return
        }

        for (pc in pcs) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = DT.roundedRect(this@MainActivity, DT.BG_CARD, DT.BORDER, 14)
                setPadding(DT.dp(this@MainActivity, 18), DT.dp(this@MainActivity, 16), DT.dp(this@MainActivity, 16), DT.dp(this@MainActivity, 16))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = DT.dp(this@MainActivity, 12) }
            }
            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = DT.dp(this@MainActivity, 12)
                }
            }
            info.addView(TextView(this).apply {
                text = pc.deviceName.ifBlank { pc.deviceModel }
                textSize = 16.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(DT.TEXT_PRIMARY)
            })
            val endpointSub = if (pc.lastIp.isNotBlank() && !DisplayIdentityStore.isLoopbackIp(pc.lastIp)) {
                "USB tunnel or Wi-Fi (${pc.lastIp}:${pc.controlPort})"
            } else {
                "USB tunnel ready • open on Windows for Wi-Fi"
            }
            info.addView(TextView(this).apply {
                text = endpointSub
                textSize = 12.5f
                setTextColor(DT.TEXT_SECONDARY)
                setPadding(0, DT.dp(this@MainActivity, 2), 0, 0)
            })

            val btnLaunch = Button(this).apply {
                DT.stylePrimaryButton(this@MainActivity, this, "Launch Display")
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = DT.dp(this@MainActivity, 8) }
                setOnClickListener { launchDisplayToPc(pc) }
            }
            val btnForget = Button(this).apply {
                DT.styleDangerButton(this@MainActivity, this, "Forget")
                setOnClickListener {
                    identityStore.removePairedPc(pc.deviceId)
                    refreshPairedPcs()
                }
            }
            card.addView(info)
            card.addView(btnLaunch)
            card.addView(btnForget)
            pairedContainer.addView(card)
        }
    }

    private fun showPairDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = DT.dp(this@MainActivity, 20)
            setPadding(p, DT.dp(this@MainActivity, 12), p, DT.dp(this@MainActivity, 4))
        }
        val gap = DT.dp(this, 10)
        fun makeInput(hint: String, initial: String = ""): EditText {
            return EditText(this).apply {
                DT.styleDarkEditText(this@MainActivity, this, hint)
                if (initial.isNotEmpty()) setText(initial)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = gap }
            }
        }

        val txtIp = makeInput("PC IP Address (e.g. 192.168.1.10)")
        val txtPort = makeInput("Port (1760)", prefs.controlPort.toString())
        val txtPin = makeInput("6-digit PIN")
        val txtUri = makeInput("Or paste pairing URI (optional)")
        layout.addView(txtIp)
        layout.addView(txtPort)
        layout.addView(txtPin)
        layout.addView(txtUri)

        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Pair with PC")
            .setView(layout)
            .setPositiveButton("Pair") { _, _ ->
                val uriParsed = DisplayProtocolCodec.parsePairingUri(txtUri.text.toString())
                val ip = uriParsed?.ip ?: txtIp.text.toString().trim()
                val port = uriParsed?.port ?: (txtPort.text.toString().toIntOrNull() ?: 1760)
                val pin = uriParsed?.pin ?: txtPin.text.toString().trim()
                val fp = uriParsed?.fingerprint
                if (ip.isNotEmpty() && pin.isNotEmpty()) {
                    pairWithPc(ip, port, pin, fp)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pairWithPc(ip: String, port: Int, pin: String, expectedFp: String?) {
        setStatus("Pairing with $ip:$port...", "info")
        Thread {
            try {
                val sslCtx = DisplayTlsFactory.createSslContext(identityStore, allowUnpairedForPairing = true, expectedFingerprint = expectedFp)
                val sock = sslCtx.socketFactory.createSocket() as SSLSocket
                DisplayTlsFactory.configureClientSocket(sock)
                sock.connect(InetSocketAddress(ip, port), 5000)
                sock.startHandshake()

                val req = JSONObject().apply {
                    put("deviceId", identityStore.deviceId)
                    put("deviceName", friendlyDeviceName())
                    put("deviceModel", Build.MODEL)
                    put("certFingerprint", identityStore.fingerprintSha256)
                    put("pin", pin)
                    put("transport", "lan")
                }
                DisplayProtocolCodec.writeEnvelope(sock.outputStream, DisplayMessageTypes.PAIR_REQUEST, req)
                val respEnv = DisplayProtocolCodec.readEnvelope(sock.inputStream)
                sock.close()

                val p = respEnv?.payload
                if (respEnv?.type == DisplayMessageTypes.PAIR_RESPONSE && p?.optBoolean("accepted") == true) {
                    val pc = PairedPc(
                        deviceId = p.optString("deviceId"),
                        deviceName = p.optString("deviceName", "Windows PC"),
                        deviceModel = p.optString("deviceModel", "PC"),
                        certFingerprint = p.optString("certFingerprint"),
                        lastIp = ip,
                        controlPort = port
                    )
                    identityStore.savePairedPc(pc)
                    runOnUiThread {
                        setStatus("Paired with ${pc.deviceName}!", "ready")
                        refreshPairedPcs()
                    }
                } else {
                    val msg = p?.optString("message") ?: "Pairing rejected."
                    runOnUiThread { setStatus("Pairing failed: $msg", "error") }
                }
            } catch (e: Exception) {
                runOnUiThread { setStatus("Pairing error: ${e.message}", "error") }
            }
        }.start()
    }

    private fun launchDisplayToPc(pc: PairedPc) {
        setStatus("Connecting to ${pc.deviceName}...", "info")
        Thread {
            var sock: SSLSocket? = null
            try {
                val sslCtx = DisplayTlsFactory.createSslContext(
                    identityStore,
                    allowUnpairedForPairing = false,
                    expectedFingerprint = pc.certFingerprint
                )

                // 1. Prefer USB reverse tunnel (127.0.0.1:1769 -> PC:1760)
                var connectedHost: String? = null
                var connectedTransport = "usb"
                var lastError: Exception? = null

                try {
                    val usbSock = sslCtx.socketFactory.createSocket() as SSLSocket
                    DisplayTlsFactory.configureClientSocket(usbSock)
                    usbSock.connect(InetSocketAddress("127.0.0.1", USB_REVERSE_CONTROL_PORT), 700)
                    usbSock.startHandshake()
                    sock = usbSock
                    connectedHost = "127.0.0.1"
                    connectedTransport = "usb"
                } catch (e: Exception) {
                    lastError = e
                    try { sock?.close() } catch (_: Exception) {}
                    sock = null
                }

                // 2. Fallback to Wi-Fi LAN IP (strictly non-loopback so we never dial Android's own server)
                if (sock == null && pc.lastIp.isNotBlank() && !DisplayIdentityStore.isLoopbackIp(pc.lastIp)) {
                    val lanSock = sslCtx.socketFactory.createSocket() as SSLSocket
                    DisplayTlsFactory.configureClientSocket(lanSock)
                    lanSock.connect(InetSocketAddress(pc.lastIp, pc.controlPort), 5000)
                    lanSock.startHandshake()
                    sock = lanSock
                    connectedHost = pc.lastIp
                    connectedTransport = "lan"
                }

                val activeSock = sock ?: run {
                    val msg = if (pc.lastIp.isBlank() || DisplayIdentityStore.isLoopbackIp(pc.lastIp)) {
                        "PC USB tunnel not ready. Make sure Kerkenez Connect is running on Windows with USB connected."
                    } else {
                        lastError?.message ?: "PC unreachable on USB or Wi-Fi."
                    }
                    runOnUiThread { setStatus(msg, "error") }
                    return@Thread
                }

                val hello = JSONObject().apply {
                    put("protocolVersion", DisplayMessageTypes.PROTOCOL_VERSION)
                    put("deviceId", identityStore.deviceId)
                    put("deviceName", friendlyDeviceName())
                    put("deviceModel", Build.MODEL)
                    put("transport", connectedTransport)
                    put("role", "android")
                }
                DisplayProtocolCodec.writeEnvelope(activeSock.outputStream, DisplayMessageTypes.HELLO, hello)

                // PC responds with DisplayHello -> we reply with DisplayCapabilities
                val pcHello = DisplayProtocolCodec.readEnvelope(activeSock.inputStream)
                if (pcHello == null || pcHello.type == DisplayMessageTypes.ERROR) {
                    val msg = pcHello?.payload?.optString("message") ?: "PC closed connection."
                    activeSock.close()
                    runOnUiThread { setStatus("Launch failed: $msg", "error") }
                    return@Thread
                }

                // Save real LAN IP reported by PC so Wi-Fi works next time too
                val reportedIp = pcHello.payload.optString("localIp").trim()
                val reportedPort = pcHello.payload.optInt("controlPort", pc.controlPort).takeIf { it > 0 } ?: pc.controlPort
                if (reportedIp.isNotEmpty() && !DisplayIdentityStore.isLoopbackIp(reportedIp)) {
                    identityStore.updatePcEndpoint(pc.deviceId, reportedIp, reportedPort)
                }

                val panel = DisplayMetricsHelper.queryPanelCapabilities(this)
                val reqW = prefs.requestedWidth.takeIf { it >= 320 } ?: panel.landscapeWidth
                val reqH = prefs.requestedHeight.takeIf { it >= 240 } ?: panel.landscapeHeight
                val reqHz = prefs.requestedRefreshHz.takeIf { it in panel.supportedRefreshRatesHz }
                    ?: panel.supportedRefreshRatesHz.first()
                val scale = prefs.dpiScalePercent.takeIf { it >= 100 } ?: panel.recommendedScalePercent
                val explicitScale = prefs.dpiScalePercent >= 100
                val codecs = buildList {
                    if (panel.supportsHevc && prefs.preferredCodec != "h264") add("hevc")
                    add("h264")
                }

                val caps = JSONObject().apply {
                    put("requestedWidth", reqW)
                    put("requestedHeight", reqH)
                    put("requestedRefreshHz", reqHz)
                    put("supportedRefreshRatesHz", DisplayProtocolCodec.jsonIntArray(panel.supportedRefreshRatesHz))
                    put("panelWidth", panel.landscapeWidth)
                    put("panelHeight", panel.landscapeHeight)
                    put("panelDensityDpi", panel.densityDpi)
                    put("recommendedScalePercent", scale)
                    put("dpiScaleExplicit", explicitScale)
                    put("orientation", if (reqW >= reqH) "landscape" else "portrait")
                    put("supportedCodecs", DisplayProtocolCodec.jsonStringArray(codecs))
                    put("supportedVideoTransports", DisplayProtocolCodec.jsonStringArray(listOf("udp", "tcp")))
                    put("supportsLowLatencyDecode", panel.supportsLowLatency)
                    put("maxBitrateKbps", if (connectedTransport == "usb") 50000 else 35000)
                    put("digitizer", JSONObject().apply {
                        put("hasStylus", true)
                        put("maxPressure", 4096)
                        put("supportsTilt", true)
                        put("supportsHover", true)
                        put("supportsEraser", true)
                        put("maxTouchContacts", 10)
                    })
                }
                DisplayProtocolCodec.writeEnvelope(activeSock.outputStream, DisplayMessageTypes.CAPABILITIES, caps, pcHello.sessionId)

                val offerEnv = DisplayProtocolCodec.readEnvelope(activeSock.inputStream) ?: run {
                    activeSock.close(); return@Thread
                }
                if (offerEnv.type != DisplayMessageTypes.SESSION_OFFER) {
                    val msg = offerEnv.payload.optString("message", "Handshake error.")
                    activeSock.close()
                    runOnUiThread { setStatus("Launch failed: $msg", "error") }
                    return@Thread
                }

                val offer = offerEnv.payload
                val videoTransport = offer.optString("videoTransport", "tcp")
                val sessionToken = offer.optString("sessionToken", "")
                val ready = JSONObject().apply {
                    put("sessionToken", sessionToken)
                    put("accepted", true)
                    put("videoPort", offer.optInt("videoPort"))
                    put("inputPort", offer.optInt("inputPort"))
                    put("videoTransport", videoTransport)
                }
                ActiveSessionHolder.current = ActiveSessionContext(
                    controlSocket = activeSock,
                    sessionId = offerEnv.sessionId,
                    width = offer.optInt("width", reqW),
                    height = offer.optInt("height", reqH),
                    refreshHz = offer.optInt("refreshHz", reqHz),
                    isHevc = offer.optString("codec", "h264").equals("hevc", true),
                    mediaMode = offer.optString("mediaMode", "pc_listen"),
                    pcIp = connectedHost ?: "127.0.0.1",
                    videoPort = offer.optInt("videoPort"),
                    inputPort = offer.optInt("inputPort"),
                    sessionToken = sessionToken,
                    transport = connectedTransport,
                    videoTransport = videoTransport
                )
                DisplayProtocolCodec.writeEnvelope(activeSock.outputStream, DisplayMessageTypes.SESSION_READY, ready, offerEnv.sessionId)
                runOnUiThread {
                    setStatus("Connected via ${if (connectedTransport == "usb") "USB" else "Wi-Fi"}", "ready")
                }
                startActivity(Intent(this, DisplaySessionActivity::class.java))
            } catch (e: Exception) {
                try { sock?.close() } catch (_: Exception) {}
                runOnUiThread { setStatus("Connection error: ${e.message}", "error") }
            }
        }.start()
    }

    companion object {
        const val USB_REVERSE_CONTROL_PORT = 1769
    }
}
