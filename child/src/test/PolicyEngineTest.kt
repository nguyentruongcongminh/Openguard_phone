package vn.openguard.phone.child

import kotlin.system.exitProcess

/**
 * Test JVM thu cong cho PolicyEngine (khong JUnit): chay bang kotlinc + java.
 * Quy uoc: dayOfWeek 1=Thu 2 .. 7=Chu nhat; thoi gian tinh bang phut trong ngay.
 */
private var pass = 0
private var fail = 0

private fun check(name: String, cond: Boolean) {
    if (cond) { pass++; println("PASS: $name") }
    else { fail++; println("FAIL: $name") }
}

private fun hm(h: Int, m: Int): Int = h * 60 + m

fun main() {
    val noWin = Policy(dailyLimitMin = 60, windows = emptyList(), version = 1)
    val winMonEvening = Policy(60, listOf(Window(1, hm(21, 0), hm(22, 0))), 1) // Thu 2, 21:00-22:00
    val overnightFri = Policy(60, listOf(Window(5, hm(21, 0), hm(6, 0))), 1)   // Thu 6 21:00 -> Thu 7 06:00
    val overnightSun = Policy(60, listOf(Window(7, hm(22, 0), hm(6, 0))), 1)   // CN 22:00 -> Thu 2 06:00
    val twoWindows = Policy(
        60,
        listOf(Window(1, hm(12, 0), hm(13, 0)), Window(1, hm(21, 0), hm(22, 0))),
        1
    )

    // --- Han muc (quota) ---
    check("duoi han muc, khong cua so -> mo",
        PolicyEngine.evaluate(59 * 60L, 0, noWin, 1, hm(10, 0)) == LockDecision.Unlocked)
    check("cham dung moc han muc -> khoa QUOTA",
        PolicyEngine.evaluate(60 * 60L, 0, noWin, 1, hm(10, 0)) == LockDecision.Locked(LockReason.QUOTA))
    check("vuot han muc -> khoa QUOTA",
        PolicyEngine.evaluate(61 * 60L, 0, noWin, 1, hm(10, 0)) == LockDecision.Locked(LockReason.QUOTA))
    check("cong gio extra: used = han muc goc -> mo",
        PolicyEngine.evaluate(60 * 60L, 15, noWin, 1, hm(10, 0)) == LockDecision.Unlocked)
    check("cong gio extra: used = han muc goc + extra -> khoa QUOTA",
        PolicyEngine.evaluate(75 * 60L, 15, noWin, 1, hm(10, 0)) == LockDecision.Locked(LockReason.QUOTA))
    check("effectiveLimitSec(60 phut + 15 extra) = 4500 giay",
        PolicyEngine.effectiveLimitSec(noWin, 15) == 4500L)

    // --- Cua so cam thuong ---
    check("trong cua so Thu 2 21:30 (used=0) -> khoa WINDOW",
        PolicyEngine.evaluate(0, 0, winMonEvening, 1, hm(21, 30)) == LockDecision.Locked(LockReason.WINDOW))
    check("truoc cua so Thu 2 20:59 -> khong khoa boi window",
        !PolicyEngine.isInForbiddenWindow(winMonEvening, 1, hm(20, 59)))
    check("dung moc ket thuc 22:00 -> ngoai cua so",
        !PolicyEngine.isInForbiddenWindow(winMonEvening, 1, hm(22, 0)))
    check("cung gio nhung khac ngay (Thu 3 21:30) -> ngoai cua so",
        !PolicyEngine.isInForbiddenWindow(winMonEvening, 2, hm(21, 30)))

    // --- Cua so qua nua dem ---
    check("qua dem - phan toi Thu 6 23:00 -> trong cua so",
        PolicyEngine.isInForbiddenWindow(overnightFri, 5, hm(23, 0)))
    check("qua dem - phan sang Thu 7 05:59 -> trong cua so",
        PolicyEngine.isInForbiddenWindow(overnightFri, 6, hm(5, 59)))
    check("qua dem - phan sang Thu 7 06:00 -> ngoai cua so",
        !PolicyEngine.isInForbiddenWindow(overnightFri, 6, hm(6, 0)))
    check("qua dem - sang Thu 6 05:00 KHONG thuoc cua so cua Thu 6 (thuoc ve Thu 5)",
        !PolicyEngine.isInForbiddenWindow(overnightFri, 5, hm(5, 0)))
    check("qua dem - tuan vong: sang Thu 2 05:00 thuoc cua so CN 22:00",
        PolicyEngine.isInForbiddenWindow(overnightSun, 1, hm(5, 0)))

    // --- Nhieu cua so / uu tien ---
    check("nhieu cua so: cua so thu hai khop (Thu 2 21:15)",
        PolicyEngine.isInForbiddenWindow(twoWindows, 1, hm(21, 15)))
    check("nhieu cua so: giua hai cua so (Thu 2 15:00) -> ngoai",
        !PolicyEngine.isInForbiddenWindow(twoWindows, 1, hm(15, 0)))
    check("trong cua so + het han muc -> ly do WINDOW (uu tien)",
        PolicyEngine.evaluate(999 * 60L, 0, winMonEvening, 1, hm(21, 30)) ==
            LockDecision.Locked(LockReason.WINDOW))

    // --- minutesUntilWindowEnd ---
    check("con lai trong cua so thuong 21:30 -> 30 phut",
        PolicyEngine.minutesUntilWindowEnd(winMonEvening, 1, hm(21, 30)) == 30)
    check("con lai qua dem phan toi Thu 6 23:00 -> 420 phut",
        PolicyEngine.minutesUntilWindowEnd(overnightFri, 5, hm(23, 0)) == 420)
    check("con lai qua dem phan sang Thu 7 05:00 -> 60 phut",
        PolicyEngine.minutesUntilWindowEnd(overnightFri, 6, hm(5, 0)) == 60)
    check("ngoai cua so -> null",
        PolicyEngine.minutesUntilWindowEnd(winMonEvening, 1, hm(10, 0)) == null)

    // --- finalDecision (module 3): pause / khoa tay tu xa ---
    val now = 1_700_000_000L
    check("final: pause con han + het han muc -> MO (pause thang quota)",
        PolicyEngine.finalDecision(
            LockDecision.Locked(LockReason.QUOTA), false, now + 600, now
        ) == LockDecision.Unlocked)
    check("final: pause con han + manualLocked -> MO (pause thang ca khoa tay)",
        PolicyEngine.finalDecision(
            LockDecision.Unlocked, true, now + 600, now
        ) == LockDecision.Unlocked)
    check("final: pause dung moc het han (pauseUntil == now) + manualLocked -> khoa MANUAL",
        PolicyEngine.finalDecision(
            LockDecision.Unlocked, true, now, now
        ) == LockDecision.Locked(LockReason.MANUAL))
    check("final: pause da het han + trong cua so cam -> khoa WINDOW nhu engine",
        PolicyEngine.finalDecision(
            LockDecision.Locked(LockReason.WINDOW), false, now - 1, now
        ) == LockDecision.Locked(LockReason.WINDOW))
    check("final: khoa tay khi chua het gio, chua co pause -> khoa MANUAL",
        PolicyEngine.finalDecision(
            LockDecision.Unlocked, true, 0L, now
        ) == LockDecision.Locked(LockReason.MANUAL))
    check("final: unlock xoa khoa tay (manual=false) + engine mo -> MO",
        PolicyEngine.finalDecision(
            LockDecision.Unlocked, false, 0L, now
        ) == LockDecision.Unlocked)
    check("final: pause trong cua so cam -> MO; het pause -> khoa WINDOW tro lai",
        PolicyEngine.finalDecision(
            LockDecision.Locked(LockReason.WINDOW), false, now + 300, now
        ) == LockDecision.Unlocked &&
            PolicyEngine.finalDecision(
                LockDecision.Locked(LockReason.WINDOW), false, now + 300, now + 301
            ) == LockDecision.Locked(LockReason.WINDOW))
    check("final: khong pause (0), khong khoa tay, het han muc -> khoa QUOTA nhu engine",
        PolicyEngine.finalDecision(
            LockDecision.Locked(LockReason.QUOTA), false, 0L, now
        ) == LockDecision.Locked(LockReason.QUOTA))

    // --- SUA LOI 2026-11-21: khoa tay "hoi sinh" khi pause cua unlock het han ---
    // May that 2026-11-20/21: lock_now 23:31 dat co tay TRONG LUC pause cua lan
    // unlock PIN 23:30 con han; unlock PIN chi dat pause moi + cong extra ma
    // KHONG xoa co tay (BlockActivity.emergencyUnlock cu) -> pause het han
    // ~00:36 la khoa MANUAL tu hien lai, khong can lenh nao. Hai ca dau tai
    // hien dung co che loi o tang quyet dinh; hai ca sau khoa ngu nghia da sua
    // (unlock xoa co tay + xoa pause thi qua moc pause cu van MO).
    val t0 = 1_700_000_000L
    check("loi cu (1/2): lock_now trong luc pause cua unlock truoc -> pause che, tam MO",
        PolicyEngine.finalDecision(
            LockDecision.Unlocked, true, t0 + 3600, t0
        ) == LockDecision.Unlocked)
    check("loi cu (2/2): pause het han ma co tay chua xoa -> khoa MANUAL hoi sinh (su co 00:36)",
        PolicyEngine.finalDecision(
            LockDecision.Unlocked, true, t0 + 3600, t0 + 3601
        ) == LockDecision.Locked(LockReason.MANUAL))
    check("da sua: unlock xoa co tay + xoa pause -> qua xa moc pause cu van MO",
        PolicyEngine.finalDecision(
            LockDecision.Unlocked, false, 0L, t0 + 7200
        ) == LockDecision.Unlocked)
    check("da sua - so lieu sang 11-21: used=0, extra=60 cua unlock, co tay da xoa -> MO ben vung",
        PolicyEngine.finalDecision(
            PolicyEngine.evaluate(0, 60, noWin, 6, hm(6, 10)), false, 0L, t0 + 7200
        ) == LockDecision.Unlocked)
    check("qua ngay moi: hom truoc het han muc -> khoa QUOTA; hom sau used=0, extra=0 -> MO",
        PolicyEngine.evaluate(60 * 60L, 0, noWin, 5, hm(23, 59)) ==
            LockDecision.Locked(LockReason.QUOTA) &&
            PolicyEngine.evaluate(0, 0, noWin, 6, hm(0, 1)) == LockDecision.Unlocked)

    // --- 0.3.13: MO KHOA CHI CONG +15; DAT LAI GIOI HAN THI XOA CONG THEM ---
    // Minh chot 2026-11-21 sau su co khoa 07:09: mo khoa cong 60 lam han muc
    // nhay 60 -> 120 va set_policy khong thu hoi duoc phan cong them = vo ly.
    check("0.3.13: hang so cong them khi mo khoa UNLOCK_EXTRA_MIN = 15",
        PolicyEngine.UNLOCK_EXTRA_MIN == 15)
    check("0.3.13: het han muc (used=60, extra=0) -> khoa QUOTA",
        PolicyEngine.evaluate(60 * 60L, 0, noWin, 1, hm(10, 0)) ==
            LockDecision.Locked(LockReason.QUOTA))
    check("0.3.13: mo khoa cong +15 -> mo lai (used=60, extra=15)",
        PolicyEngine.evaluate(60 * 60L, PolicyEngine.UNLOCK_EXTRA_MIN, noWin, 1, hm(10, 0)) ==
            LockDecision.Unlocked)
    check("0.3.13: dung them dung 15 phut sau mo khoa -> khoa QUOTA lai (used=75, extra=15)",
        PolicyEngine.evaluate(75 * 60L, PolicyEngine.UNLOCK_EXTRA_MIN, noWin, 1, hm(10, 15)) ==
            LockDecision.Locked(LockReason.QUOTA))
    // Mo khoa PIN 0.3.13 KHONG con dat pause 60 phut: khoa tay giua ngay duoc
    // xoa co + cong 15 thi nhieu gio sau van MO (khong con bay pause het han
    // lam khoa "hoi sinh" nhu 00:36/07:09).
    check("0.3.13: khoa tay giua ngay (used=20) -> khoa MANUAL khi chua mo",
        PolicyEngine.finalDecision(
            PolicyEngine.evaluate(20 * 60L, 0, noWin, 6, hm(9, 0)), true, 0L, t0
        ) == LockDecision.Locked(LockReason.MANUAL))
    check("0.3.13: sau mo khoa PIN (xoa co, pause=0, extra=15) -> 8 gio sau van MO",
        PolicyEngine.finalDecision(
            PolicyEngine.evaluate(20 * 60L, PolicyEngine.UNLOCK_EXTRA_MIN, noWin, 6, hm(9, 0)),
            false, 0L, t0 + 8 * 3600
        ) == LockDecision.Unlocked)
    // Dat lai gioi han: agent xoa extra cua ngay ve 0 (UsageDb.resetExtra)
    // nen han muc hieu dung = dung con so vua dat.
    check("0.3.13: dat lai 60 sau khi da cong them -> extra=0, hieu dung dung 3600s",
        PolicyEngine.effectiveLimitSec(noWin, 0) == 3600L)
    check("0.3.13: sau dat lai, used=41 < 60 -> MO; used=60 -> khoa QUOTA ngay (toi da la toi da)",
        PolicyEngine.evaluate(41 * 60L, 0, noWin, 6, hm(9, 41)) == LockDecision.Unlocked &&
            PolicyEngine.evaluate(60 * 60L, 0, noWin, 6, hm(10, 0)) ==
            LockDecision.Locked(LockReason.QUOTA))
    check("0.3.13: dat lai xong cong them +30 -> hieu dung = dat + 30 = 5400s, used=89 MO, used=90 khoa",
        PolicyEngine.effectiveLimitSec(noWin, 30) == 5400L &&
            PolicyEngine.evaluate(89 * 60L, 30, noWin, 6, hm(11, 0)) == LockDecision.Unlocked &&
            PolicyEngine.evaluate(90 * 60L, 30, noWin, 6, hm(11, 30)) ==
            LockDecision.Locked(LockReason.QUOTA))

    // --- 0.3.14: LUU HAN MUC LOCAL SOT RESET EXTRA + NHAN TRANG THAI SAI ---
    // Thuc dia 12:18 2026-11-21 (anh Minh, app be 0.3.13): used=2 phut,
    // extra=135 -> the trang thai ghi "Con lai 193 phut" nhung dong trang
    // thai lai la "Dang khoa (da het gio)". Khoa thuc te la khoa TAY (co
    // manual con sot tu vu khoa 07:09); ban cu MainActivity doc snapshot
    // day_state.locked/lock_reason va anh xa MOI ly do khong phai WINDOW
    // thanh "da het gio". statusText phai dung tren QUYET DINH SONG
    // (evaluate + finalDecision) nen ly do luon nhat quan voi so con lai.
    check("0.3.14: anh thuc dia - used=2, extra=135, gioi han 60 -> engine MO (con lai 193)",
        PolicyEngine.evaluate(2 * 60L, 135, noWin, 6, hm(12, 18)) == LockDecision.Unlocked)
    check("0.3.14: cung so lieu + co tay con sot -> khoa MANUAL, khong phai QUOTA",
        PolicyEngine.finalDecision(
            PolicyEngine.evaluate(2 * 60L, 135, noWin, 6, hm(12, 18)), true, 0L, t0
        ) == LockDecision.Locked(LockReason.MANUAL))
    check("0.3.14: statusText khoa tay ghi 'khóa tay', khong ghi 'hết giờ'",
        PolicyEngine.statusText(LockDecision.Locked(LockReason.MANUAL)).contains("khóa tay") &&
            !PolicyEngine.statusText(LockDecision.Locked(LockReason.MANUAL)).contains("hết giờ"))
    check("0.3.14: statusText 'đã hết giờ' chi danh cho QUOTA",
        PolicyEngine.statusText(LockDecision.Locked(LockReason.QUOTA)) == "Đang khóa (đã hết giờ)")
    check("0.3.14: statusText cua so cam + dang mo",
        PolicyEngine.statusText(LockDecision.Locked(LockReason.WINDOW)) ==
            "Đang khóa (đang trong giờ cấm)" &&
            PolicyEngine.statusText(LockDecision.Unlocked) == "Đang mở")
    // Sau khi luu lai han muc 60 ngay tren may be (0.3.14: PolicyStore.save
    // reset extra o MOI duong luu, ke ca nut Luu han muc local) -> extra=0,
    // hieu dung dung 60 phut, used=2 -> MO, con lai 58.
    check("0.3.14: sau luu lai 60 (extra da reset ve 0) -> hieu dung 3600s, used=2 MO",
        PolicyEngine.effectiveLimitSec(noWin, 0) == 3600L &&
            PolicyEngine.evaluate(2 * 60L, 0, noWin, 6, hm(12, 20)) == LockDecision.Unlocked)

    println("TONG: ${pass + fail} case, PASS=$pass, FAIL=$fail")
    if (fail > 0) exitProcess(1)
}
