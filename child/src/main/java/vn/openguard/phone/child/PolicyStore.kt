package vn.openguard.phone.child

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Luu Policy vao SharedPreferences duoi dang JSON tu serialize (khong dung thu vien).
 * Dinh dang: {"dailyLimitMin":120,"version":1,"windows":[{"d":1,"s":1260,"e":360}]}
 * Module 2: chinh sach thu cuc bo trong agent; module 3 se nhan policy tu app phu huynh.
 *
 * 0.3.14: save() la DIEM GHI CHINH SACH DUY NHAT cua agent va tu no XOA GIO
 * CONG THEM HOM NAY (UsageDb.resetExtra) - ngu nghia Minh chot "dat lai gioi
 * han thi xoa cong them" phai dung o MOI noi dat lai: handler LAN set_policy,
 * nut Luu han muc cuc bo tren may be, them/xoa cua so cam. Dot 0.3.13 chi
 * reset trong handler LAN nen duong local sot (Minh luu lai 60 ngay tren may
 * be, extra=135 van con -> van hien toi da 195). De reset ngay trong save()
 * thi khong duong luu nao sot duoc nua; add_time van cong them binh thuong
 * sau khi dat, qua ngay extra tu het nhu cu.
 */
object PolicyStore {
    private const val PREFS = "ogphone_policy"
    private const val KEY = "policy_json"

    val DEFAULT = Policy(dailyLimitMin = 120, windows = emptyList(), version = 0)

    fun load(context: Context): Policy {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return DEFAULT
        return parse(raw) ?: DEFAULT
    }

    fun save(context: Context, policy: Policy) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, serialize(policy)).apply()
        // 0.3.14: dat lai chinh sach = con so vua dat la toi da cua ngay ->
        // thu hoi toan bo gio cong them hom nay (xem ghi chu o dau file).
        val db = UsageDb(context.applicationContext)
        try {
            db.resetExtra(todayString())
        } finally {
            runCatching { db.close() }
        }
    }

    private fun todayString(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Calendar.getInstance().time)

    fun serialize(p: Policy): String = buildString {
        append("{\"dailyLimitMin\":").append(p.dailyLimitMin)
        append(",\"version\":").append(p.version)
        append(",\"windows\":[")
        p.windows.forEachIndexed { i, w ->
            if (i > 0) append(',')
            append("{\"d\":").append(w.dayOfWeek)
            append(",\"s\":").append(w.startMin)
            append(",\"e\":").append(w.endMin).append('}')
        }
        append("]}")
    }

    fun parse(raw: String): Policy? = runCatching {
        val limit = Regex("\"dailyLimitMin\"\\s*:\\s*(-?\\d+)").find(raw)?.groupValues?.get(1)?.toInt()
            ?: return null
        val version = Regex("\"version\"\\s*:\\s*(\\d+)").find(raw)?.groupValues?.get(1)?.toLong() ?: 0L
        val windows = Regex("\"d\"\\s*:\\s*(\\d+)\\s*,\\s*\"s\"\\s*:\\s*(\\d+)\\s*,\\s*\"e\"\\s*:\\s*(\\d+)")
            .findAll(raw)
            .map { Window(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt()) }
            .toList()
        Policy(limit, windows, version)
    }.getOrNull()
}
