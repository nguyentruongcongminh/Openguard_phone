package vn.openguard.phone.parent

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Ban MIRROR cua HmacAuth phia be (vn.openguard.phone.child.HmacAuth) - phai giong
 * HE THONG tung byte, neu khong chu ky se bi agent tu choi (401):
 * Chuoi ky: "<timestampEpochSec>.<METHOD>.<requestTarget>.<body>"
 * requestTarget la path + query nguyen van trong request line (vd "/report?days=7").
 * Chu ky dang hex thuong, gui o header X-OGP-Signature; timestamp o X-OGP-Timestamp.
 * File THUAN JVM (chi javax.crypto/java.security) de test bang test vector co dinh
 * duoc tao tu chinh HmacAuth cua phia be (xem ParentHmacTest).
 */
object ParentHmac {

    fun sign(secretHex: String, timestampEpochSec: Long, method: String, target: String, body: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(hexToBytes(secretHex), "HmacSHA256"))
        val msg = "$timestampEpochSec.$method.$target.$body"
        return bytesToHex(mac.doFinal(msg.toByteArray(Charsets.UTF_8)))
    }

    /** Xac thuc phia client (dung trong test / tu kiem tra); agent moi la phia quyet dinh. */
    fun verify(
        secretHex: String,
        timestampEpochSec: Long,
        method: String,
        target: String,
        body: String,
        signatureHex: String,
        nowEpochSec: Long
    ): Boolean {
        if (kotlin.math.abs(nowEpochSec - timestampEpochSec) > 120L) return false
        val expected = sign(secretHex, timestampEpochSec, method, target, body)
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
