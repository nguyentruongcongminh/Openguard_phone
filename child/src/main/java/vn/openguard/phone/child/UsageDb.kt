package vn.openguard.phone.child

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Luu ben du lieu dem gio + trang thai ngay (kien truc v0.2 muc 4/8, dung SQLite cua framework).
 * usage_daily(date, package, seconds) - tong thoi gian foreground theo app theo ngay.
 * day_state(date, used_total_sec, extra_min, locked, lock_reason) - trang thai tung ngay;
 * ngay moi la mot dong moi nen khoi dong lai / qua ngay khong reset du lieu ngay truoc.
 * date theo dinh dang yyyy-MM-dd (gio dia phuong).
 */
class UsageDb(context: Context) : SQLiteOpenHelper(context, "ogphone.db", null, 2) {

    data class DayState(
        val date: String,
        val usedTotalSec: Long,
        val extraMin: Int,
        val locked: Boolean,
        val lockReason: String?
    )

    data class Event(val tsEpochSec: Long, val type: String, val detail: String)

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        // WAL cho phep AgentService (tick), LanServer va UI doc/ghi dong thoi
        // ma khong bi SQLiteDatabaseLockedException.
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE usage_daily(" +
                "date TEXT NOT NULL, package TEXT NOT NULL, seconds INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY(date, package))"
        )
        db.execSQL(
            "CREATE TABLE day_state(" +
                "date TEXT PRIMARY KEY, used_total_sec INTEGER NOT NULL DEFAULT 0, " +
                "extra_min INTEGER NOT NULL DEFAULT 0, locked INTEGER NOT NULL DEFAULT 0, " +
                "lock_reason TEXT)"
        )
        db.execSQL(CREATE_EVENTS)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // Module 3: them bang nhat ky su kien (paired / command_received / lock_state_changed).
            db.execSQL(CREATE_EVENTS)
        }
    }

    /** Lay trang thai ngay; chua co thi tao dong moi (used=0, extra=0, chua khoa). */
    fun ensureDay(date: String): DayState {
        val db = readableDatabase
        db.rawQuery(
            "SELECT used_total_sec, extra_min, locked, lock_reason FROM day_state WHERE date = ?",
            arrayOf(date)
        ).use { c ->
            if (c.moveToFirst()) {
                return DayState(date, c.getLong(0), c.getInt(1), c.getInt(2) != 0, c.getString(3))
            }
        }
        writableDatabase.execSQL(
            "INSERT OR IGNORE INTO day_state(date) VALUES (?)", arrayOf<Any>(date)
        )
        return DayState(date, 0, 0, false, null)
    }

    /** Cong thoi gian foreground cua mot app vao ngay chi dinh + cap nhat tong ngay. */
    fun addUsage(date: String, pkg: String, seconds: Long) {
        if (seconds <= 0) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL(
                "INSERT OR IGNORE INTO day_state(date) VALUES (?)", arrayOf<Any>(date)
            )
            db.execSQL(
                "INSERT INTO usage_daily(date, package, seconds) VALUES (?, ?, ?) " +
                    "ON CONFLICT(date, package) DO UPDATE SET seconds = seconds + excluded.seconds",
                arrayOf<Any>(date, pkg, seconds)
            )
            db.execSQL(
                "UPDATE day_state SET used_total_sec = used_total_sec + ? WHERE date = ?",
                arrayOf<Any>(seconds, date)
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun addExtra(date: String, minutes: Int) {
        ensureDay(date)
        writableDatabase.execSQL(
            "UPDATE day_state SET extra_min = extra_min + ? WHERE date = ?",
            arrayOf<Any>(minutes, date)
        )
    }

    /**
     * Xoa gio cong them cua ngay ve 0 (0.3.13): khi phu huynh DAT LAI gioi han
     * ngay bang lenh set_policy, con so vua dat la han muc toi da cua ngay -
     * phan cong them tich luy truoc do bi thu hoi het. Sau do add_time van
     * cong them binh thuong cho toi lan dat lai tiep theo.
     */
    fun resetExtra(date: String) {
        ensureDay(date)
        writableDatabase.execSQL(
            "UPDATE day_state SET extra_min = 0 WHERE date = ?",
            arrayOf<Any>(date)
        )
    }

    fun setLocked(date: String, locked: Boolean, reason: String?) {
        ensureDay(date)
        writableDatabase.execSQL(
            "UPDATE day_state SET locked = ?, lock_reason = ? WHERE date = ?",
            arrayOf<Any?>(if (locked) 1 else 0, reason, date)
        )
    }

    // --- Module 3: bao cao + nhat ky su kien (cho LanServer) ---

    /** Tong gio dung theo ngay ke tu sinceDate (yyyy-MM-dd) tro ve sau, tang dan theo ngay. */
    fun dailyTotals(sinceDate: String): List<Pair<String, Long>> {
        val out = mutableListOf<Pair<String, Long>>()
        readableDatabase.rawQuery(
            "SELECT date, used_total_sec FROM day_state WHERE date >= ? ORDER BY date ASC",
            arrayOf(sinceDate)
        ).use { c ->
            while (c.moveToNext()) out.add(c.getString(0) to c.getLong(1))
        }
        return out
    }

    /** Gio dung theo tung app trong mot ngay, giam dan theo thoi gian dung. */
    fun usageForDate(date: String): List<Pair<String, Long>> {
        val out = mutableListOf<Pair<String, Long>>()
        readableDatabase.rawQuery(
            "SELECT package, seconds FROM usage_daily WHERE date = ? ORDER BY seconds DESC",
            arrayOf(date)
        ).use { c ->
            while (c.moveToNext()) out.add(c.getString(0) to c.getLong(1))
        }
        return out
    }

    fun addEvent(tsEpochSec: Long, type: String, detail: String) {
        writableDatabase.execSQL(
            "INSERT INTO events(ts, type, detail) VALUES (?, ?, ?)",
            arrayOf<Any>(tsEpochSec, type, detail)
        )
    }

    /** Toi da [limit] su kien moi nhat (moi -> cu). */
    fun recentEvents(limit: Int): List<Event> {
        val out = mutableListOf<Event>()
        readableDatabase.rawQuery(
            "SELECT ts, type, detail FROM events ORDER BY ts DESC, rowid DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(Event(c.getLong(0), c.getString(1), c.getString(2) ?: ""))
        }
        return out
    }

    companion object {
        private const val CREATE_EVENTS =
            "CREATE TABLE IF NOT EXISTS events(" +
                "ts INTEGER NOT NULL, type TEXT NOT NULL, detail TEXT)"
    }
}
