package vn.openguard.phone.parent

import android.content.Context

/**
 * Luu ben phia phu huynh (SharedPreferences):
 * - secretHex / certFingerprint / deviceName / serviceName / deviceId4: sau ghep noi.
 *   certFingerprint la van tay DA GHIM - moi ket noi sau deu doi chieu, lech la tu choi.
 * - lastHost / lastPort: dia chi lan gap gan nhat (du phong khi NSD chua resolve kip).
 * - lastStatusJson / lastStatusAtMs: ban sao trang thai gan nhat de hien thi ngoai tuyen.
 * - bedtimeStartMin / bedtimeEndMin: cua so gio di ngu ca tuan do CHINH app nay dat
 *   (-1 = chua dat) - dung de thay the dung cua so do khi luu chinh sach moi,
 *   khong dung vao cac cua so khac trong Policy cua agent.
 */
object ParentStore {
    private const val PREFS = "ogphone_parent"
    private const val K_SECRET = "secret_hex"
    private const val K_FP = "cert_fingerprint"
    private const val K_DEVICE_NAME = "device_name"
    private const val K_SERVICE_NAME = "service_name"
    private const val K_DEVICE_ID4 = "device_id4"
    private const val K_LAST_HOST = "last_host"
    private const val K_LAST_PORT = "last_port"
    private const val K_LAST_STATUS = "last_status_json"
    private const val K_LAST_STATUS_AT = "last_status_at_ms"
    private const val K_BED_S = "bedtime_start_min"
    private const val K_BED_E = "bedtime_end_min"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isPaired(context: Context): Boolean =
        prefs(context).getString(K_SECRET, null) != null

    fun secretHex(context: Context): String? = prefs(context).getString(K_SECRET, null)

    fun certFingerprint(context: Context): String? = prefs(context).getString(K_FP, null)

    fun deviceName(context: Context): String? = prefs(context).getString(K_DEVICE_NAME, null)

    fun serviceName(context: Context): String? = prefs(context).getString(K_SERVICE_NAME, null)

    fun deviceId4(context: Context): String? = prefs(context).getString(K_DEVICE_ID4, null)

    fun savePairing(
        context: Context,
        secretHex: String,
        certFingerprint: String,
        deviceName: String,
        serviceName: String,
        deviceId4: String?,
        host: String,
        port: Int
    ) {
        prefs(context).edit()
            .putString(K_SECRET, secretHex)
            .putString(K_FP, certFingerprint)
            .putString(K_DEVICE_NAME, deviceName)
            .putString(K_SERVICE_NAME, serviceName)
            .putString(K_DEVICE_ID4, deviceId4)
            .putString(K_LAST_HOST, host)
            .putInt(K_LAST_PORT, port)
            .apply()
    }

    /** Huy ghep noi phia phu huynh: xoa khoa bi mat + van tay da ghim + ban sao trang thai. */
    fun clearPairing(context: Context) {
        prefs(context).edit()
            .remove(K_SECRET)
            .remove(K_FP)
            .remove(K_DEVICE_NAME)
            .remove(K_SERVICE_NAME)
            .remove(K_DEVICE_ID4)
            .remove(K_LAST_STATUS)
            .remove(K_LAST_STATUS_AT)
            .apply()
    }

    fun lastHost(context: Context): String? = prefs(context).getString(K_LAST_HOST, null)

    fun lastPort(context: Context): Int = prefs(context).getInt(K_LAST_PORT, 8471)

    fun saveLastEndpoint(context: Context, host: String, port: Int) {
        prefs(context).edit().putString(K_LAST_HOST, host).putInt(K_LAST_PORT, port).apply()
    }

    fun saveLastStatus(context: Context, json: String, atMs: Long) {
        prefs(context).edit()
            .putString(K_LAST_STATUS, json)
            .putLong(K_LAST_STATUS_AT, atMs)
            .apply()
    }

    fun lastStatusJson(context: Context): String? = prefs(context).getString(K_LAST_STATUS, null)

    fun lastStatusAtMs(context: Context): Long = prefs(context).getLong(K_LAST_STATUS_AT, 0L)

    /** Cua so di ngu ca tuan do app nay dat; null neu chua dat/bi tat. */
    fun bedtime(context: Context): Pair<Int, Int>? {
        val p = prefs(context)
        val s = p.getInt(K_BED_S, -1)
        val e = p.getInt(K_BED_E, -1)
        return if (s >= 0 && e >= 0) s to e else null
    }

    fun setBedtime(context: Context, startMin: Int, endMin: Int) {
        prefs(context).edit().putInt(K_BED_S, startMin).putInt(K_BED_E, endMin).apply()
    }

    fun clearBedtime(context: Context) {
        prefs(context).edit().remove(K_BED_S).remove(K_BED_E).apply()
    }
}
