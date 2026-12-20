package dev.kerkenez.connect.display.net

import dev.kerkenez.connect.display.crypto.DisplayIdentityStore
import java.net.Socket
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

object DisplayTlsFactory {
    fun createSslContext(
        store: DisplayIdentityStore,
        allowUnpairedForPairing: Boolean,
        expectedFingerprint: String? = null
    ): SSLContext {
        val keyManager = object : X509ExtendedKeyManager() {
            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf("kdisp")
            override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = "kdisp"
            override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf("kdisp")
            override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) = "kdisp"
            override fun getCertificateChain(alias: String?): Array<X509Certificate> = arrayOf(store.certificate)
            override fun getPrivateKey(alias: String?): PrivateKey = store.privateKey
        }

        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                verify(chain)
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                verify(chain)
            }

            private fun verify(chain: Array<out X509Certificate>?) {
                val leaf = chain?.firstOrNull() ?: throw CertificateException("No peer certificate.")
                val fp = DisplayIdentityStore.computeSha256(leaf)
                if (!expectedFingerprint.isNullOrBlank()) {
                    if (!fp.equals(DisplayIdentityStore.normalizeFingerprint(expectedFingerprint), ignoreCase = true)) {
                        throw CertificateException("Certificate fingerprint mismatch.")
                    }
                    return
                }
                if (store.isFingerprintTrusted(fp)) return
                if (allowUnpairedForPairing) return
                throw CertificateException("Peer PC is not paired for Second Display.")
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }

        return SSLContext.getInstance("TLS").apply {
            init(arrayOf(keyManager), arrayOf<TrustManager>(trustManager), SecureRandom())
        }
    }

    fun configureServerSocket(server: SSLServerSocket) {
        server.needClientAuth = true
        server.enabledProtocols = server.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
    }

    fun configureClientSocket(socket: SSLSocket) {
        socket.tcpNoDelay = true
        socket.enabledProtocols = socket.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
    }
}
