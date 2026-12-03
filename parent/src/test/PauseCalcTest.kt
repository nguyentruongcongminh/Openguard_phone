package vn.openguard.phone.parent

import java.util.Calendar
import java.util.TimeZone
import kotlin.system.exitProcess

/**
 * Test JVM cho PauseCalc (module 4). Co dinh mui gio Asia/Ho_Chi_Minh de xac dinh;
 * ngay mau 2026-11-20. Cac moc ky vong duoc tinh doc lap tu Calendar trong test,
 * con assert kiem tra THUOC TINH that (dung 21:00:00, chenh lech giay, null khi qua).
 */
private var pass = 0
private var fail = 0

private fun check(name: String, cond: Boolean) {
    if (cond) { pass++; println("PASS: $name") }
    else { fail++; println("FAIL: $name") }
}

/** Epoch giay cua mot moc gio dia phuong trong ngay mau 2026-11-20. */
private fun epochAt(hour: Int, minute: Int, second: Int = 0): Long {
    val cal = Calendar.getInstance()
    cal.set(2026, Calendar.NOVEMBER, 20, hour, minute, second)
    cal.set(Calendar.MILLISECOND, 0)
    return cal.timeInMillis / 1000L
}

fun main() {
    TimeZone.setDefault(TimeZone.getTimeZone("Asia/Ho_Chi_Minh"))

    val t = epochAt(15, 0)
    check("plusMinutes +30p = +1800 giay", PauseCalc.plusMinutes(t, 30) == t + 1800L)
    check("plusMinutes +60p = +3600 giay", PauseCalc.plusMinutes(t, 60) == t + 3600L)

    val at20 = epochAt(20, 0)
    val until20 = PauseCalc.untilToday2100(at20)
    check("20:00 -> den 21:00 con dung 3600 giay", until20 != null && until20 - at20 == 3600L)
    check("moc tra ve dung la 21:00:00 hom nay", until20 == epochAt(21, 0))

    val at0815 = epochAt(8, 15)
    val until0815 = PauseCalc.untilToday2100(at0815)
    check(
        "08:15 -> chenh 12h45 = 45900 giay",
        until0815 != null && until0815 - at0815 == 45900L
    )

    check(
        "20:59:59 -> con 1 giay",
        PauseCalc.untilToday2100(epochAt(20, 59, 59))?.let { it - epochAt(20, 59, 59) == 1L } == true
    )
    check("dung 21:00:00 -> null (da toi moc)", PauseCalc.untilToday2100(epochAt(21, 0)) == null)
    check("22:30 (da qua) -> null, khong nhay sang ngay mai", PauseCalc.untilToday2100(epochAt(22, 30)) == null)

    println("TONG: ${pass + fail} case, PASS=$pass, FAIL=$fail")
    if (fail > 0) exitProcess(1)
}
