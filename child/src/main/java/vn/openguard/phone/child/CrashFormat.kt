package vn.openguard.phone.child

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dinh dang ban ghi crash (THUAN JVM - khong cham API Android de test duoc).
 *
 * SUA VONG 6 (0.3.9): tren may that, AgentService sap ngay tren duong khoi
 * dong ("nhan khoi dong agent, app vang ra lien tuc") nhung moi chan doan
 * truoc day deu nam trong RAM (LanStatus) nen chet cung tien trinh - khoi
 * dong lai la trang sach, khong con ten loi. CrashLog (vo Android) dung
 * dinh dang nay de ghi crash gan nhat XUONG DIA truoc khi tien trinh chet;
 * MainActivity doc lai va hien trong muc Chan doan TLS.
 *
 * Dinh dang ban ghi (nhieu dong):
 *   dong 1: "yyyy-MM-dd HH:mm:ss · app <phien ban> · thread <ten thread>"
 *   dong 2: "<class ngoai le>: <message>"
 *   tiep theo: toi da MAX_STACK_LINES dong stack "at <class>.<method>(<File>:<line>)"
 *   cuoi: moi cause mot dong "<- cause: <class>: <message>" (toi da 3 tang).
 */
object CrashFormat {

    /** So dong stack toi da giu lai - du de thay diem nem ma khong tran man hinh. */
    const val MAX_STACK_LINES = 15

    private const val MAX_CAUSES = 3

    fun format(atEpochMs: Long, threadName: String, error: Throwable, appVersion: String): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(atEpochMs))
        val sb = StringBuilder()
        sb.append(time).append(" · app ").append(appVersion)
            .append(" · thread ").append(threadName).append('\n')
        sb.append(error.javaClass.name).append(": ")
            .append(error.message ?: "(khong co thong diep)").append('\n')
        val frames = error.stackTrace
        val shown = minOf(frames.size, MAX_STACK_LINES)
        for (i in 0 until shown) {
            sb.append("at ").append(frames[i].toString()).append('\n')
        }
        if (frames.size > shown) {
            sb.append("… (cat ").append(frames.size - shown).append(" dong stack con lai)\n")
        }
        var cause = error.cause
        var depth = 0
        while (cause != null && depth < MAX_CAUSES) {
            sb.append("<- cause: ").append(cause.javaClass.name).append(": ")
                .append(cause.message ?: "(khong co thong diep)").append('\n')
            cause = cause.cause
            depth++
        }
        return sb.toString().trimEnd()
    }
}
