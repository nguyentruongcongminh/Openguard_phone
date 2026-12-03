package vn.openguard.phone.child

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Bam PIN phu huynh bang SHA-256 co salt ngau nhien (sua loi lockout 2026-11-20:
 * cua thoat cua phu huynh ngay tren man hinh chan). THUAN JVM (chi java.security)
 * de test truc tiep. Khong bao gio luu PIN dang plaintext - chi luu (saltHex, hashHex).
 * hash = SHA-256( saltBytes || pinUtf8 ).
 */
object PinAuth {

    private const val SALT_BYTES = 16

    /** Salt moi dang hex (goi khi dat/doi PIN). */
    fun newSaltHex(): String {
        val bytes = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        return HmacAuth.bytesToHex(bytes)
    }

    fun hash(pin: String, saltHex: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(HmacAuth.hexToBytes(saltHex))
        return HmacAuth.bytesToHex(md.digest(pin.toByteArray(Charsets.UTF_8)))
    }

    /** Kiem tra PIN nhap vao voi (salt, hash) da luu; so sanh thoi gian khong doi. */
    fun verify(pin: String, saltHex: String, expectedHashHex: String): Boolean {
        val actual = hash(pin, saltHex)
        return MessageDigest.isEqual(
            actual.toByteArray(Charsets.UTF_8),
            expectedHashHex.trim().lowercase().toByteArray(Charsets.UTF_8)
        )
    }
}
