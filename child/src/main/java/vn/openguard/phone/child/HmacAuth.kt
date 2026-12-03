package vn.openguard.phone.child

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Ky xac thuc HMAC-SHA256 cho kenh LAN (module 3, kien truc v0.2 muc 2) - THUAN JVM
 * (chi dung javax.crypto/java.security nen test JVM truc tiep duoc, khong android.*).
 * Chuoi ky: "<timestampEpochSec>.<METHOD>.<requestTarget>.<body>"
 * requestTarget la path + query nguyen van trong request line (vd "/report?days=7").
 * Chu ky truyen o header X-OGP-Signature dang hex thuong; timestamp o X-OGP-Timestamp.
 */
object HmacAuth {

    /** Do lech dong ho toi da chap nhan (giay); vuot qua -> tu choi (chong phat lai). */
    const val MAX_SKEW_SEC = 120L

    fun sign(secretHex: String, timestampEpochSec: Long, method: String, target: String, body: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(hexToBytes(secretHex), "HmacSHA256"))
        val msg = "$timestampEpochSec.$method.$target.$body"
        return bytesToHex(mac.doFinal(msg.toByteArray(Charsets.UTF_8)))
    }

    /** Kiem tra chu ky + cua so thoi gian. nowEpochSec truyen vao de test duoc. */
    fun verify(
        secretHex: String,
        timestampEpochSec: Long,
        method: String,
        target: String,
        body: String,
        signatureHex: String,
        nowEpochSec: Long
    ): Boolean {
        if (kotlin.math.abs(nowEpochSec - timestampEpochSec) > MAX_SKEW_SEC) return false
        val expected = sign(secretHex, timestampEpochSec, method, target, body)
        // So sanh thoi gian khong doi (tranh timing attack o muc co ban).
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            signatureHex.trim().lowercase().toByteArray(Charsets.UTF_8)
        )
    }

    fun bytesToHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append("%02x".format(b.toInt() and 0xFF))
        return sb.toString()
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        require(clean.length % 2 == 0) { "hex length le" }
        return ByteArray(clean.length / 2) {
            clean.substring(it * 2, it * 2 + 2).toInt(16).toByte()
        }
    }
}
