package dev.kerkenez.connect.display.net

import java.net.ServerSocket
import java.net.Socket
import javax.net.ssl.SSLSocket

data class ActiveSessionContext(
    val controlSocket: SSLSocket,
    val sessionId: String?,
    val width: Int,
    val height: Int,
    val refreshHz: Int,
    val isHevc: Boolean,
    val mediaMode: String,
    val pcIp: String,
    val videoPort: Int,
    val inputPort: Int,
    val sessionToken: String = "",
    val transport: String = "usb",
    val videoTransport: String = "tcp",
    val videoServerSocket: ServerSocket? = null,
    val inputServerSocket: ServerSocket? = null,
    val onOrientationListener: ((width: Int, height: Int, refreshHz: Int) -> Unit)? = null
)

object ActiveSessionHolder {
    @Volatile
    var current: ActiveSessionContext? = null

    fun clear() {
        val ctx = current
        current = null
        try { ctx?.videoServerSocket?.close() } catch (_: Exception) {}
        try { ctx?.inputServerSocket?.close() } catch (_: Exception) {}
        try { ctx?.controlSocket?.close() } catch (_: Exception) {}
    }
}
