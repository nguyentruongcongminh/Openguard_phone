package vn.openguard.phone.child

import android.content.Context

/**
 * Bo ghi crash gan nhat XUONG DIA (SUA VONG 6, 0.3.9).
 *
 * Cai Thread.setDefaultUncaughtExceptionHandler SOM NHAT co the
 * (OgApplication.attachBaseContext, va cai lai phong thu o onCreate cua
 * AgentService/MainActivity - install() la idempotent). Khi bat ky thread
 * nao sap vi ngoai le khong bat duoc, handler:
 *   1) ghi ban ghi crash (CrashFormat) vao SharedPreferences bang commit()
 *      DONG BO - tien trinh sap chet nen apply() co the chua kip xuong dia;
 *   2) chuyen tiep cho handler mac dinh truoc do (hanh vi ket thuc tien
 *      trinh GIU NGUYEN - khong nuot crash, khong doi cach app chet).
 * Ban ghi song sot qua cai chet cua tien trinh nen lan mo app sau,
 * MainActivity doc lai duoc ten crash that trong muc Chan doan TLS - thay
 * vi mot trang chan doan trang nhu cac vong truoc.
 */
object CrashLog {

    private const val PREFS = "ogphone_crashlog"
    private const val KEY_LAST_CRASH = "last_crash"

    @Volatile
    private var installed = false

    /** Cai handler (idempotent - goi nhieu lan tu nhieu diem vao deu an toan). */
    fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            installed = true
        }
        val appContext = context.applicationContext ?: context
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Ghi truoc, chet sau. Moi loi trong chinh viec ghi (het dia,
            // prefs hong...) deu bi nuot o day de khong che lap crash goc.
            runCatching {
                val text = CrashFormat.format(
                    System.currentTimeMillis(),
                    thread.name,
                    error,
                    LanServer.agentVersion(appContext)
                )
                appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_LAST_CRASH, text).commit()
            }
            // Giu nguyen hanh vi ket thuc mac dinh cua he thong.
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }

    /** Ban ghi crash gan nhat (da dinh dang san de hien); null neu chua tung crash. */
    fun lastCrashText(context: Context): String? = runCatching {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LAST_CRASH, null)
    }.getOrNull()

    /** Xoa ban ghi crash (nut bam trong muc Chan doan TLS). */
    fun clear(context: Context) {
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_LAST_CRASH).apply()
        }
    }
}
