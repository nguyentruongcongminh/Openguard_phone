package vn.openguard.phone.parent

import java.security.MessageDigest

/**
 * Van tay chung chi TLS: SHA-256 tren cert.encoded, hex thuong - phai khop dinh dang
 * LanCert.fingerprintSha256Hex() cua phia be (MessageDigest SHA-256 + hex %02x).
 * THUAN JVM de test truc tiep.
 */
object Fingerprint {

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) sb.append("%02x".format(b.toInt() and 0xFF))
        return sb.toString()
    }
}
