package vn.openguard.phone.child

import kotlin.system.exitProcess

/**
 * Test JVM thu cong cho SUA LOI LOCKOUT (2026-11-20):
 * - ExemptPackages: nguon su that duy nhat cho package mien tru thuc thi.
 * - PinAuth: bam PIN salted SHA-256 cho cua thoat tren man hinh chan.
 * - Co che mo khoa khan cap: pause 60 phut phai thang moi ly do khoa trong
 *   PolicyEngine.finalDecision (day la co che BlockActivity.emergencyUnlock dung).
 */
private var pass = 0
private var fail = 0

private fun check(name: String, cond: Boolean) {
    if (cond) { pass++; println("PASS: $name") }
    else { fail++; println("FAIL: $name") }
}

fun main() {
    val dialer = "com.google.android.dialer"

    // --- ExemptPackages ---
    check("mien tru: chinh app agent (ke ca khi dialer null)",
        ExemptPackages.isExempt("vn.openguard.phone.child", null))
    check("mien tru: systemui",
        ExemptPackages.isExempt("com.android.systemui", dialer))
    check("mien tru: incallui Samsung",
        ExemptPackages.isExempt("com.samsung.android.incallui", dialer))
    check("mien tru: app goi dien mac dinh cua may",
        ExemptPackages.isExempt(dialer, dialer))
    check("khong mien tru: game bat ky",
        !ExemptPackages.isExempt("com.example.game", dialer))
    check("khong mien tru: launcher",
        !ExemptPackages.isExempt("com.sec.android.app.launcher", dialer))
    check("khong mien tru: pkg null (khong ro foreground)",
        !ExemptPackages.isExempt(null, dialer))
    check("khong mien tru: app goi dien khac (khong phai mac dinh)",
        !ExemptPackages.isExempt("com.example.dialer", dialer))

    // --- PinAuth ---
    val salt1 = PinAuth.newSaltHex()
    val salt2 = PinAuth.newSaltHex()
    val hash1 = PinAuth.hash("2468", salt1)
    check("PIN: dung PIN -> verify true",
        PinAuth.verify("2468", salt1, hash1))
    check("PIN: sai PIN -> verify false",
        !PinAuth.verify("1357", salt1, hash1))
    check("PIN: salt khac nhau -> hash khac nhau",
        PinAuth.hash("2468", salt2) != hash1)
    check("PIN: cung PIN voi salt rieng van verify duoc",
        PinAuth.verify("2468", salt2, PinAuth.hash("2468", salt2)))
    check("PIN: salt ngau nhien moi lan (hai salt khac nhau)",
        salt1 != salt2)
    check("PIN: hash khong chua plaintext",
        !hash1.contains("2468"))

    // --- Co che mo khoa khan cap (pause +60 phut thang moi ly do) ---
    val now = 1_700_000_000L
    check("khan cap: dang khoa WINDOW + khoa tay, pause 60p -> Unlocked",
        PolicyEngine.finalDecision(
            LockDecision.Locked(LockReason.WINDOW), true, now + 3600, now
        ) == LockDecision.Unlocked)
    check("khan cap: het 60p pause, khoa tay van con -> khoa MANUAL tro lai",
        PolicyEngine.finalDecision(
            LockDecision.Unlocked, true, now + 3600, now + 3601
        ) == LockDecision.Locked(LockReason.MANUAL))

    println("TONG: ${pass + fail} case, PASS=$pass, FAIL=$fail")
    if (fail > 0) exitProcess(1)
}
