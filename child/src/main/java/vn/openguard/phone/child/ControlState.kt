package vn.openguard.phone.child

import android.content.Context
import java.security.SecureRandom

/**
 * Trang thai dieu khien tu xa ben vung (module 3), luu trong SharedPreferences:
 * - manualLocked: phu huynh khoa tay tu xa (lock_now) cho den khi unlock.
 * - pauseUntilEpochSec: tam dung quan ly den moc nay (0 = khong tam dung).
 * - pairedSecretHex / pairedAtEpochSec: khoa bi mat chung sau khi ghep noi.
 * - certFingerprint: van tay SHA-256 cua chung chi TLS cua agent (hien cho phu huynh doi chieu).
 * - deviceId4: 4 ky tu dinh danh may, dung trong ten dich vu mDNS (_ogphone._tcp).
 * - pairCode / pairCodeExpiryEpochSec: ma ghep noi 6 so dung mot lan, han 10 phut.
 */
object ControlState {
    private const val PREFS = "ogphone_control"
    private const val K_MANUAL_LOCKED = "manual_locked"
    private const val K_PAUSE_UNTIL = "pause_until"
    private const val K_SECRET = "paired_secret_hex"
    private const val K_PAIRED_AT = "paired_at"
    private const val K_CERT_FP = "cert_fingerprint"
    private const val K_DEVICE_ID4 = "device_id4"
    private const val K_PAIR_CODE = "pair_code"
    private const val K_PAIR_EXPIRY = "pair_code_expiry"
    private const val K_PIN_SALT = "parent_pin_salt"
    private const val K_PIN_HASH = "parent_pin_hash"
    private const val K_TLS_SPEC = "tls_key_spec_version"
    private const val K_TLS_SOURCE = "tls_key_source"

    private const val PAIR_CODE_TTL_SEC = 600L

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isManualLocked(context: Context): Boolean =
        prefs(context).getBoolean(K_MANUAL_LOCKED, false)

    fun setManualLocked(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(K_MANUAL_LOCKED, value).apply()
    }

    fun pauseUntilEpochSec(context: Context): Long =
        prefs(context).getLong(K_PAUSE_UNTIL, 0L)

    fun setPauseUntilEpochSec(context: Context, value: Long) {
        prefs(context).edit().putLong(K_PAUSE_UNTIL, value).apply()
    }

    fun pairedSecretHex(context: Context): String? =
        prefs(context).getString(K_SECRET, null)

    fun pairedAtEpochSec(context: Context): Long =
        prefs(context).getLong(K_PAIRED_AT, 0L)

    fun isPaired(context: Context): Boolean = pairedSecretHex(context) != null

    /** Luu khoa bi mat moi sau khi ghep noi thanh cong. */
    fun savePairing(context: Context, secretHex: String, nowEpochSec: Long) {
        prefs(context).edit()
            .putString(K_SECRET, secretHex)
            .putLong(K_PAIRED_AT, nowEpochSec)
            .apply()
    }

    /** Huy ghep noi: xoa khoa bi mat (app phu huynh se khong con dieu khien duoc). */
    fun clearPairing(context: Context) {
        prefs(context).edit()
            .remove(K_SECRET)
            .remove(K_PAIRED_AT)
            .apply()
    }

    fun certFingerprint(context: Context): String? =
        prefs(context).getString(K_CERT_FP, null)

    fun setCertFingerprint(context: Context, fingerprint: String) {
        prefs(context).edit().putString(K_CERT_FP, fingerprint).apply()
    }

    /** 4 ky tu dinh danh may (sinh mot lan, giu on dinh cac lan chay sau). */
    fun deviceId4(context: Context): String {
        prefs(context).getString(K_DEVICE_ID4, null)?.let { return it }
        val alphabet = "abcdefghjkmnpqrstuvwxyz23456789"
        val rnd = SecureRandom()
        val id = buildString { repeat(4) { append(alphabet[rnd.nextInt(alphabet.length)]) } }
        prefs(context).edit().putString(K_DEVICE_ID4, id).apply()
        return id
    }

    /** Tao ma ghep noi 6 so moi, han 10 phut; tra ve ma de hien len man hinh. */
    fun newPairCode(context: Context, nowEpochSec: Long): String {
        val code = "%06d".format(SecureRandom().nextInt(1_000_000))
        prefs(context).edit()
            .putString(K_PAIR_CODE, code)
            .putLong(K_PAIR_EXPIRY, nowEpochSec + PAIR_CODE_TTL_SEC)
            .apply()
        return code
    }

    fun currentPairCode(context: Context): String? =
        prefs(context).getString(K_PAIR_CODE, null)

    fun pairCodeExpiryEpochSec(context: Context): Long =
        prefs(context).getLong(K_PAIR_EXPIRY, 0L)

    /**
     * Kiem tra ma ghep noi: dung ma + con han -> dung mot lan (xoa ngay) va tra true.
     * Sai ma hoac het han -> false (het han thi xoa ma luon).
     */
    fun consumePairCode(context: Context, code: String, nowEpochSec: Long): Boolean {
        val saved = currentPairCode(context) ?: return false
        val expiry = pairCodeExpiryEpochSec(context)
        if (nowEpochSec > expiry) {
            clearPairCode(context)
            return false
        }
        if (code.trim() != saved) return false
        clearPairCode(context)
        return true
    }

    fun clearPairCode(context: Context) {
        prefs(context).edit().remove(K_PAIR_CODE).remove(K_PAIR_EXPIRY).apply()
    }

    // --- PIN phu huynh (cua thoat tren man hinh chan; chi luu salt + hash) ---

    fun hasParentPin(context: Context): Boolean =
        prefs(context).getString(K_PIN_HASH, null) != null

    /** Dat/doi PIN: sinh salt moi va luu hash - khong luu plaintext. */
    fun setParentPin(context: Context, pin: String) {
        val salt = PinAuth.newSaltHex()
        prefs(context).edit()
            .putString(K_PIN_SALT, salt)
            .putString(K_PIN_HASH, PinAuth.hash(pin, salt))
            .apply()
    }

    fun verifyParentPin(context: Context, pin: String): Boolean {
        val salt = prefs(context).getString(K_PIN_SALT, null) ?: return false
        val hash = prefs(context).getString(K_PIN_HASH, null) ?: return false
        return PinAuth.verify(pin, salt, hash)
    }

    // --- Phien ban dac ta khoa TLS (LanCert tu sinh lai khoa khi lech ban) ---

    /** Moc ban dac ta khoa TLS da sinh; 0 = chua tung ghi (ban dac ta 1 cu). */
    fun tlsKeySpecVersion(context: Context): Int =
        prefs(context).getInt(K_TLS_SPEC, 0)

    fun setTlsKeySpecVersion(context: Context, version: Int) {
        prefs(context).edit().putInt(K_TLS_SPEC, version).apply()
    }

    // --- Marker nguon khoa TLS (vong 3: chuyen tu AndroidKeyStore sang khoa phan mem) ---

    /** Nguon khoa TLS da chuyen doi; null = chua chuyen (con o che do AndroidKeyStore cu). */
    fun tlsKeySource(context: Context): String? =
        prefs(context).getString(K_TLS_SOURCE, null)

    fun setTlsKeySource(context: Context, source: String) {
        prefs(context).edit().putString(K_TLS_SOURCE, source).apply()
    }
}
