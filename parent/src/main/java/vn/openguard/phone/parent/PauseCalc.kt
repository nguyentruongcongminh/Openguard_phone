package vn.openguard.phone.parent

import java.util.Calendar

/**
 * Tinh moc pauseUntil cho lenh pause_until (module 4) - THUAN JVM de test truc tiep.
 * - "+30 phut" / "+1 gio": cong thang vao moc hien tai.
 * - "Den 21:00 hom nay": 21:00:00 gio dia phuong cua CHINH NGAY HOM NAY.
 *   LUA CHON DA CHOT (ghi ro theo yeu cau): neu da qua 21:00 thi tra null -
 *   nut nay vo hieu hom nay (UI bao ro cho phu huynh), KHONG tu nhay sang 21:00
 *   ngay mai, vi tam dung xuyen dem khac han y nghia "cho dung den gio di ngu".
 */
object PauseCalc {

    fun plusMinutes(nowEpochSec: Long, minutes: Int): Long =
        nowEpochSec + minutes.toLong() * 60L

    /** Epoch giay cua 21:00:00 hom nay (gio may); null neu moc do <= bay gio. */
    fun untilToday2100(nowEpochSec: Long): Long? {
        val cal = Calendar.getInstance()
        cal.timeInMillis = nowEpochSec * 1000L
        cal.set(Calendar.HOUR_OF_DAY, 21)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val target = cal.timeInMillis / 1000L
        return if (target > nowEpochSec) target else null
    }
}
