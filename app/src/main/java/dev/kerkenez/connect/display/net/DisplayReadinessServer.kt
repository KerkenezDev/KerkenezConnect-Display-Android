package dev.kerkenez.connect.display.net

import android.content.Context
import android.content.Intent
import android.util.Log
import dev.kerkenez.connect.display.DisplaySessionActivity
import dev.kerkenez.connect.display.crypto.DisplayIdentityStore
import dev.kerkenez.connect.display.crypto.PairedPc
import dev.kerkenez.connect.display.display.DisplayMetricsHelper
import dev.kerkenez.connect.display.display.DisplayPrefs
import dev.kerkenez.connect.display.protocol.DisplayErrorCodes
import dev.kerkenez.connect.display.protocol.DisplayMessageTypes
import dev.kerkenez.connect.display.protocol.DisplayProtocolCodec
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * Listens on TCP 1760 (USB adb forward + LAN) and UDP 1760 (LAN readiness probes)
 * so Windows's "Connect Display" button enables automatically and can launch sessions directly (KT-59).
 */
class DisplayReadinessServer(
    private val context: Context,
    private val identityStore: DisplayIdentityStore,
    private val prefs: DisplayPrefs,
    private val onStatusMessage: ((String) -> Unit)? = null
) {
    private val running = AtomicBoolean(false)
    private var tcpServer: SSLServerSocket? = null
    private var udpSocket: DatagramSocket? = null
    private var tcpThread: Thread? = null
    private var udpThread: Thread? = null
    private var beaconThread: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val port = prefs.controlPort

        tcpThread = Thread({ runTcpServer(port) }, "KdispTcpServer").apply { start() }
        udpThread = Thread({ runUdpServer(port) }, "KdispUdpServer").apply { start() }
        beaconThread = Thread({ runUdpBeaconLoop(port) }, "KdispUdpBeacon").apply { start() }
    }

    fun stop() {
        running.set(false)
        try { tcpServer?.close() } catch (_: Exception) {}
        try { udpSocket?.close() } catch (_: Exception) {}
        tcpServer = null
        udpSocket = null
    }

    private fun runTcpServer(port: Int) {
        try {
            val sslCtx = DisplayTlsFactory.createSslContext(identityStore, allowUnpairedForPairing = true)
            val srv = sslCtx.serverSocketFactory.createServerSocket(port) as SSLServerSocket
            DisplayTlsFactory.configureServerSocket(srv)
            tcpServer = srv
            Log.i(TAG, "TCP control listening on port $port")

            while (running.get()) {
                val client = srv.accept() as SSLSocket
                Thread({ handleClient(client) }, "KdispControlClient").start()
            }
        } catch (e: Exception) {
            if (running.get()) Log.w(TAG, "TCP server error: ${e.message}")
        }
    }

    private fun handleClient(socket: SSLSocket) {
        var keepOpen = false
        try {
            socket.tcpNoDelay = true
            socket.startHandshake()
            val peerCert = socket.session.peerCertificates.firstOrNull() as? java.security.cert.X509Certificate
                ?: return
            val peerFp = DisplayIdentityStore.computeSha256(peerCert)
            val input = socket.inputStream
            val out = socket.outputStream

            val firstEnv = DisplayProtocolCodec.readEnvelope(input) ?: return
            when (firstEnv.type) {
                DisplayMessageTypes.PAIR_REQUEST -> {
                    val p = firstEnv.payload
                    val reportedIp = p.optString("localIp").trim()
                    val remoteIp = socket.inetAddress?.hostAddress.orEmpty()
                    val resolvedIp = when {
                        reportedIp.isNotEmpty() && !DisplayIdentityStore.isLoopbackIp(reportedIp) -> reportedIp
                        remoteIp.isNotEmpty() && !DisplayIdentityStore.isLoopbackIp(remoteIp) -> remoteIp
                        else -> ""
                    }
                    val reportedPort = p.optInt("controlPort", prefs.controlPort).takeIf { it > 0 } ?: prefs.controlPort
                    val pc = PairedPc(
                        deviceId = p.optString("deviceId"),
                        deviceName = p.optString("deviceName", "Windows PC"),
                        deviceModel = p.optString("deviceModel", "PC"),
                        certFingerprint = peerFp,
                        lastIp = resolvedIp,
                        controlPort = reportedPort
                    )
                    identityStore.savePairedPc(pc)
                    val resp = JSONObject().apply {
                        put("accepted", true)
                        put("deviceId", identityStore.deviceId)
                        put("deviceName", DisplayMetricsHelper.getFriendlyDeviceName(context))
                        put("deviceModel", android.os.Build.MODEL)
                        put("certFingerprint", identityStore.fingerprintSha256)
                    }
                    DisplayProtocolCodec.writeEnvelope(out, DisplayMessageTypes.PAIR_RESPONSE, resp, firstEnv.sessionId)
                    onStatusMessage?.invoke("Paired with ${pc.deviceName}")
                }

                DisplayMessageTypes.HELLO -> {
                    if (!identityStore.isFingerprintTrusted(peerFp)) {
                        val err = JSONObject().apply {
                            put("code", DisplayErrorCodes.UNPAIRED)
                            put("message", "PC is not paired for Second Display.")
                        }
                        DisplayProtocolCodec.writeEnvelope(out, DisplayMessageTypes.ERROR, err, firstEnv.sessionId)
                        return
                    }
                    val p = firstEnv.payload
                    val reportedIp = p.optString("localIp").trim()
                    val remoteIp = socket.inetAddress?.hostAddress.orEmpty()
                    val resolvedPort = p.optInt("controlPort", prefs.controlPort).takeIf { it > 0 } ?: prefs.controlPort
                    val bestIp = if (reportedIp.isNotEmpty() && !DisplayIdentityStore.isLoopbackIp(reportedIp)) reportedIp else remoteIp
                    val resolvedTransport = p.optString("transport", if (DisplayIdentityStore.isLoopbackIp(remoteIp)) "usb" else "lan")
                    identityStore.updatePcEndpoint(peerFp, bestIp, resolvedPort)
                    keepOpen = handleNegotiation(
                        socket,
                        firstEnv.sessionId,
                        bestIp.ifBlank { socket.inetAddress?.hostAddress ?: "127.0.0.1" },
                        resolvedTransport
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Client error: ${e.message}")
        } finally {
            if (!keepOpen) {
                try { socket.close() } catch (_: Exception) {}
            }
        }
    }

    private fun handleNegotiation(socket: SSLSocket, sessionId: String?, pcIp: String, transport: String): Boolean {
        val input = socket.inputStream
        val out = socket.outputStream
        val panel = DisplayMetricsHelper.queryPanelCapabilities(context)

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

        // Pre-bind ephemeral video/input server sockets for USB adb forward mode
        val videoSrv = ServerSocket(0)
        val inputSrv = ServerSocket(0)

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
            put("maxBitrateKbps", 50000)
            put("videoListenPort", videoSrv.localPort)
            put("inputListenPort", inputSrv.localPort)
            put("digitizer", JSONObject().apply {
                put("hasStylus", true)
                put("maxPressure", 4096)
                put("supportsTilt", true)
                put("supportsHover", true)
                put("supportsEraser", true)
                put("maxTouchContacts", 10)
            })
        }

        DisplayProtocolCodec.writeEnvelope(out, DisplayMessageTypes.CAPABILITIES, caps, sessionId)

        val offerEnv = DisplayProtocolCodec.readEnvelope(input) ?: run {
            videoSrv.close(); inputSrv.close(); return false
        }
        if (offerEnv.type != DisplayMessageTypes.SESSION_OFFER) {
            videoSrv.close(); inputSrv.close(); return false
        }

        val offer = offerEnv.payload
        val mediaMode = offer.optString("mediaMode", "android_listen")
        val useAndroidListen = mediaMode == "android_listen"
        val videoTransport = if (useAndroidListen) "tcp" else offer.optString("videoTransport", "tcp")
        val sessionToken = offer.optString("sessionToken", "")

        val ready = JSONObject().apply {
            put("sessionToken", sessionToken)
            put("accepted", true)
            put("videoPort", if (useAndroidListen) videoSrv.localPort else offer.optInt("videoPort"))
            put("inputPort", if (useAndroidListen) inputSrv.localPort else offer.optInt("inputPort"))
            put("videoTransport", videoTransport)
        }

        if (!useAndroidListen) {
            videoSrv.close()
            inputSrv.close()
        }

        ActiveSessionHolder.current = ActiveSessionContext(
            controlSocket = socket,
            sessionId = sessionId,
            width = offer.optInt("width", reqW),
            height = offer.optInt("height", reqH),
            refreshHz = offer.optInt("refreshHz", reqHz),
            isHevc = offer.optString("codec", "h264").equals("hevc", ignoreCase = true),
            mediaMode = mediaMode,
            pcIp = pcIp,
            videoPort = if (useAndroidListen) videoSrv.localPort else offer.optInt("videoPort"),
            inputPort = if (useAndroidListen) inputSrv.localPort else offer.optInt("inputPort"),
            sessionToken = sessionToken,
            transport = transport,
            videoTransport = videoTransport,
            videoServerSocket = if (useAndroidListen) videoSrv else null,
            inputServerSocket = if (useAndroidListen) inputSrv else null
        )

        DisplayProtocolCodec.writeEnvelope(out, DisplayMessageTypes.SESSION_READY, ready, sessionId)

        val intent = Intent(context, DisplaySessionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        context.startActivity(intent)
        return true
    }

    private fun runUdpServer(port: Int) {
        try {
            val sock = DatagramSocket(port).apply { broadcast = true }
            udpSocket = sock
            val buf = ByteArray(2048)

            while (running.get()) {
                val pkt = DatagramPacket(buf, buf.size)
                sock.receive(pkt)
                val text = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                val obj = try { JSONObject(text) } catch (_: Exception) { continue }
                if (obj.optString("protocol") != DisplayMessageTypes.PROTOCOL_VERSION) continue
                if (!obj.optString("role").equals("pc", ignoreCase = true)) continue

                val pcFp = obj.optString("certFingerprint")
                if (!identityStore.isFingerprintTrusted(pcFp)) continue

                val pcPort = obj.optInt("controlPort", port).takeIf { it > 0 } ?: port
                identityStore.updatePcEndpoint(pcFp, pkt.address?.hostAddress, pcPort)

                // Answer directly to PC's listening control port so Windows enables Connect Display
                val reply = buildReadyBeaconBytes(port)
                val addr = pkt.address ?: continue
                sock.send(DatagramPacket(reply, reply.size, addr, pcPort))
            }
        } catch (e: Exception) {
            if (running.get()) Log.w(TAG, "UDP server error: ${e.message}")
        }
    }

    private fun buildReadyBeaconBytes(port: Int): ByteArray {
        return JSONObject().apply {
            put("protocol", DisplayMessageTypes.PROTOCOL_VERSION)
            put("role", "android")
            put("deviceId", identityStore.deviceId)
            put("deviceName", DisplayMetricsHelper.getFriendlyDeviceName(context))
            put("deviceModel", android.os.Build.MODEL)
            put("controlPort", port)
            put("certFingerprint", identityStore.fingerprintSha256)
            put("ready", true)
        }.toString().toByteArray(Charsets.UTF_8)
    }

    private fun runUdpBeaconLoop(port: Int) {
        while (running.get()) {
            try {
                val sock = udpSocket
                if (sock != null && !sock.isClosed) {
                    val payload = buildReadyBeaconBytes(port)
                    val pcs = identityStore.getPairedPcs()
                    if (pcs.isNotEmpty()) {
                        for (pc in pcs) {
                            if (pc.lastIp.isNotBlank() && !DisplayIdentityStore.isLoopbackIp(pc.lastIp)) {
                                try {
                                    val targetPort = pc.controlPort.takeIf { it > 0 } ?: port
                                    val targetAddr = InetAddress.getByName(pc.lastIp)
                                    sock.send(DatagramPacket(payload, payload.size, targetAddr, targetPort))
                                } catch (_: Exception) {}
                            }
                        }
                        try {
                            val bcast = InetAddress.getByName("255.255.255.255")
                            sock.send(DatagramPacket(payload, payload.size, bcast, port))
                        } catch (_: Exception) {}
                    }
                }
            } catch (_: Exception) {
            }
            try {
                Thread.sleep(4_000L)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    companion object {
        private const val TAG = "KdispServer"
    }
}
