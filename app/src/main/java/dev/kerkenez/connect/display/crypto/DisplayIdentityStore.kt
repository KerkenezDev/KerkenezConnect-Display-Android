package dev.kerkenez.connect.display.crypto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

data class PairedPc(
    val deviceId: String,
    val deviceName: String,
    val deviceModel: String,
    val certFingerprint: String,
    val lastIp: String,
    val controlPort: Int
)

/**
 * Generates and persists an RSA-2048 identity & self-signed X.509 certificate
 * with zero external crypto dependencies, plus the paired PC trust store.
 */
class DisplayIdentityStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("kdisp_identity", Context.MODE_PRIVATE)
    private val certFile = File(context.filesDir, "display_cert.der")
    private val keyFile = File(context.filesDir, "display_key.pk8")
    private val pairedFile = File(context.filesDir, "paired_pcs.json")

    val deviceId: String by lazy {
        prefs.getString("device_id", null) ?: UUID.randomUUID().toString().replace("-", "").also {
            prefs.edit().putString("device_id", it).apply()
        }
    }

    lateinit var certificate: X509Certificate
        private set
    lateinit var privateKey: PrivateKey
        private set

    val fingerprintSha256: String
        get() = computeSha256(certificate)

    init {
        loadOrCreateIdentity()
    }

    private fun loadOrCreateIdentity() {
        if (certFile.exists() && keyFile.exists()) {
            try {
                val certBytes = certFile.readBytes()
                val keyBytes = keyFile.readBytes()
                val cf = CertificateFactory.getInstance("X.509")
                certificate = cf.generateCertificate(ByteArrayInputStream(certBytes)) as X509Certificate
                privateKey = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyBytes))
                return
            } catch (_: Exception) {
            }
        }

        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val kp = kpg.generateKeyPair()
        val certDer = SelfSignedX509Builder.build(
            commonName = deviceId,
            publicKeySpkiDer = kp.public.encoded,
            privateKey = kp.private
        )
        certFile.writeBytes(certDer)
        keyFile.writeBytes(kp.private.encoded)
        val cf = CertificateFactory.getInstance("X.509")
        certificate = cf.generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
        privateKey = kp.private
    }

    @Synchronized
    fun getPairedPcs(): List<PairedPc> {
        if (!pairedFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(pairedFile.readText(Charsets.UTF_8))
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val rawIp = o.optString("lastIp")
                    add(
                        PairedPc(
                            deviceId = o.optString("deviceId"),
                            deviceName = o.optString("deviceName"),
                            deviceModel = o.optString("deviceModel"),
                            certFingerprint = normalizeFingerprint(o.optString("certFingerprint")),
                            lastIp = if (isLoopbackIp(rawIp)) "" else rawIp,
                            controlPort = o.optInt("controlPort", 1760)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun savePairedPc(pc: PairedPc) {
        val cleanIp = if (isLoopbackIp(pc.lastIp)) "" else pc.lastIp.trim()
        val norm = pc.copy(certFingerprint = normalizeFingerprint(pc.certFingerprint), lastIp = cleanIp)
        val existing = getPairedPcs().firstOrNull { it.deviceId.equals(norm.deviceId, ignoreCase = true) }
        val finalPc = if (norm.lastIp.isBlank() && existing != null && existing.lastIp.isNotBlank()) {
            norm.copy(lastIp = existing.lastIp)
        } else {
            norm
        }
        val list = getPairedPcs().filterNot { it.deviceId.equals(finalPc.deviceId, ignoreCase = true) }.toMutableList()
        list.add(0, finalPc)
        writePairedList(list)
    }

    @Synchronized
    fun updatePcEndpoint(deviceIdOrFp: String, ip: String?, port: Int) {
        val cleanIp = ip?.trim().orEmpty()
        if (cleanIp.isEmpty() || isLoopbackIp(cleanIp)) return
        val key = normalizeFingerprint(deviceIdOrFp)
        val current = getPairedPcs()
        var changed = false
        val updated = current.map { p ->
            val matches = p.deviceId.equals(deviceIdOrFp, ignoreCase = true) ||
                (key.isNotEmpty() && p.certFingerprint.equals(key, ignoreCase = true))
            if (matches && (p.lastIp != cleanIp || (port > 0 && p.controlPort != port))) {
                changed = true
                p.copy(lastIp = cleanIp, controlPort = if (port > 0) port else p.controlPort)
            } else {
                p
            }
        }
        if (changed) writePairedList(updated)
    }

    @Synchronized
    fun removePairedPc(deviceId: String) {
        val list = getPairedPcs().filterNot { it.deviceId.equals(deviceId, ignoreCase = true) }
        writePairedList(list)
    }

    private fun writePairedList(list: List<PairedPc>) {
        val arr = JSONArray()
        for (p in list) {
            arr.put(JSONObject().apply {
                put("deviceId", p.deviceId)
                put("deviceName", p.deviceName)
                put("deviceModel", p.deviceModel)
                put("certFingerprint", p.certFingerprint)
                put("lastIp", p.lastIp)
                put("controlPort", p.controlPort)
            })
        }
        pairedFile.writeText(arr.toString(), Charsets.UTF_8)
    }

    fun isFingerprintTrusted(fp: String?): Boolean {
        val n = normalizeFingerprint(fp)
        if (n.isEmpty()) return false
        return getPairedPcs().any { it.certFingerprint.equals(n, ignoreCase = true) }
    }

    fun findByFingerprint(fp: String?): PairedPc? {
        val n = normalizeFingerprint(fp)
        if (n.isEmpty()) return null
        return getPairedPcs().firstOrNull { it.certFingerprint.equals(n, ignoreCase = true) }
    }

    companion object {
        fun isLoopbackIp(ip: String?): Boolean {
            val s = ip?.trim().orEmpty()
            return s == "127.0.0.1" || s == "::1" || s.equals("localhost", ignoreCase = true) || s.startsWith("127.")
        }

        fun normalizeFingerprint(fp: String?): String =
            (fp ?: "").replace(":", "").replace("-", "").replace(" ", "").trim().uppercase(Locale.US)

        fun computeSha256(cert: X509Certificate): String {
            val md = MessageDigest.getInstance("SHA-256")
            val digest = md.digest(cert.encoded)
            return digest.joinToString("") { "%02X".format(it) }
        }
    }
}

/**
 * Minimal pure-JDK DER encoder creating a valid SHA256withRSA X.509 v3 self-signed certificate.
 */
internal object SelfSignedX509Builder {
    private val OID_SHA256_RSA = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)
    private val OID_CN = byteArrayOf(0x55, 0x04, 0x03)

    fun build(commonName: String, publicKeySpkiDer: ByteArray, privateKey: PrivateKey): ByteArray {
        val algId = seq(oid(OID_SHA256_RSA) + byteArrayOf(0x05, 0x00))
        val serial = derInt(BigInteger(128, SecureRandom()).abs().max(BigInteger.ONE))
        val name = seq(set(seq(oid(OID_CN) + utf8(commonName))))

        val now = Date(System.currentTimeMillis() - 86_400_000L)
        val expiry = Date(System.currentTimeMillis() + 25L * 365 * 86_400_000L)
        val validity = seq(utcTime(now) + generalizedTime(expiry))

        val version = tlv(0xA0, derInt(BigInteger.valueOf(2))) // v3
        val tbs = seq(version + serial + algId + name + validity + name + publicKeySpkiDer)

        val sig = Signature.getInstance("SHA256withRSA").apply {
            initSign(privateKey)
            update(tbs)
        }.sign()

        return seq(tbs + algId + bitString(sig))
    }

    private fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 128 -> out.write(len)
            len < 256 -> {
                out.write(0x81)
                out.write(len)
            }
            else -> {
                out.write(0x82)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun seq(c: ByteArray) = tlv(0x30, c)
    private fun set(c: ByteArray) = tlv(0x31, c)
    private fun oid(c: ByteArray) = tlv(0x06, c)
    private fun utf8(s: String) = tlv(0x0C, s.toByteArray(Charsets.UTF_8))
    private fun derInt(v: BigInteger) = tlv(0x02, v.toByteArray())
    private fun bitString(c: ByteArray) = tlv(0x03, byteArrayOf(0x00) + c)

    private fun utcTime(d: Date): ByteArray {
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return tlv(0x17, fmt.format(d).toByteArray(Charsets.US_ASCII))
    }

    private fun generalizedTime(d: Date): ByteArray {
        val fmt = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return tlv(0x18, fmt.format(d).toByteArray(Charsets.US_ASCII))
    }
}
