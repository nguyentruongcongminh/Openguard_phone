package vn.openguard.phone.child

import kotlin.system.exitProcess

/**
 * Test JVM cho hach toan phien cua UsageTracker (qua SessionLedger thuan) -
 * vong sua DEM TRUNG 0.3.12.
 *
 * Loi cu: tick cong don phien dang mo toi moc countedTo, nhung nhanh
 * ACTIVITY_PAUSED lai cong TOAN BO resume->pause -> phien 40s qua 2 tick bi
 * tinh 15 + 15 + 40 = 70s. Kich ban 1 tai hien dung loi do (ky vong 40s).
 *
 * Thoi gian trong test tinh bang GIAY cho de doc, chuyen sang ms khi goi
 * ledger. "DB" mo phong bang map tong theo package + danh sach doan da ghi
 * (emissions) de kiem tung doan rieng le.
 */
private var pass = 0
private var fail = 0

private fun check(name: String, cond: Boolean) {
    if (cond) { pass++; println("PASS: $name") }
    else { fail++; println("FAIL: $name") }
}

private const val OWN = "vn.openguard.phone.child"
private const val A = "com.example.appa"
private const val B = "com.example.appb"

/** Mot "tien trinh" tracker: ledger rieng, ghi vao DB dung chung. */
private class Sim(
    private val dbTotals: MutableMap<String, Long>,
    private val emissions: MutableList<Pair<String, Long>>
) {
    private val ledger = SessionLedger(OWN)

    private fun record(pkg: String, sec: Long) {
        if (sec > 0) {
            dbTotals[pkg] = (dbTotals[pkg] ?: 0L) + sec
            emissions.add(pkg to sec)
        }
    }

    fun resume(pkg: String, tSec: Long, className: String = "") {
        // onResumed tra cac doan "ngan hang" cua phien dang mo khac (0.3.13).
        for ((p, sec) in ledger.onResumed(pkg, tSec * 1000, className)) record(p, sec)
    }

    /** Tuong tac nguoi dung (USER_INTERACTION / mo app): ghi cac doan ngan hang. */
    fun interact(tSec: Long) {
        for ((p, sec) in ledger.onInteraction(tSec * 1000)) record(p, sec)
    }

    fun pause(pkg: String, tSec: Long, inCall: Boolean = false, className: String = "") =
        record(pkg, ledger.onPaused(pkg, tSec * 1000, inCall, className))

    fun stop(pkg: String, tSec: Long, inCall: Boolean = false, className: String = "") =
        record(pkg, ledger.onStopped(pkg, tSec * 1000, inCall, className))

    fun tick(tSec: Long, inCall: Boolean = false, mediaPkg: String? = null, screenUsable: Boolean = true) {
        for ((pkg, sec) in ledger.onTick(tSec * 1000, inCall, mediaPkg, screenUsable)) record(pkg, sec)
    }

    fun tickMs(tMs: Long, inCall: Boolean = false, mediaPkg: String? = null, screenUsable: Boolean = true) {
        for ((pkg, sec) in ledger.onTick(tMs, inCall, mediaPkg, screenUsable)) record(pkg, sec)
    }

    fun screenOff(tSec: Long, inCall: Boolean = false, keepMediaPkg: String? = null) {
        for ((pkg, sec) in ledger.onScreenOff(tSec * 1000, inCall, keepMediaPkg)) record(pkg, sec)
    }

    fun enforceScreenOff(keepMediaPkg: String? = null) = ledger.enforceScreenOff(keepMediaPkg)

    fun screenUnlock(tSec: Long): String? = ledger.onScreenUnlocked(tSec * 1000)

    fun switchWindow(pkg: String, winSec: Long, nowSec: Long) {
        for ((p, sec) in ledger.switchToInferredForeground(pkg, winSec * 1000, nowSec * 1000)) record(p, sec)
    }

    fun reboot() = ledger.onDeviceBootOrShutdown()

    fun setSuspended(pkg: String?) = ledger.setSuspendedPackage(pkg)

    fun suspended(): String? = ledger.suspendedPackage()

    fun foreground(): String? = ledger.currentForegroundPackage()

    fun recentBeforeOff(tSec: Long): String? = ledger.recentForegroundBeforeScreenOff(tSec * 1000)

    /** Phuc hoi phien (0.3.20): dung lai phien mo do tu mot ledger tam da replay. */
    fun restore(pkg: String, resumeSec: Long, countedFromSec: Long, interactionSec: Long) {
        ledger.restoreSession(pkg, resumeSec * 1000, countedFromSec * 1000, interactionSec * 1000)
    }
}

private fun newDb() = mutableMapOf<String, Long>()
private fun total(db: Map<String, Long>, pkg: String) = db[pkg] ?: 0L

fun main() {
    // 1. TAI HIEN LOI DEM TRUNG: resume 0, tick 15, tick 30, pause 40.
    //    Dung phai la 40s; co che cu cho 15 + 15 + 40 = 70s.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0); s.tick(15); s.tick(30); s.pause(A, 40)
        check("tai hien: phien 40s qua 2 tick tong dung 40s (cu: 70s)", total(db, A) == 40L)
    }

    // 2. Pause ngay, khong tick nao o giua: cong nguyen khoang resume->pause.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 100); s.pause(A, 160)
        check("pause khong tick: cong nguyen 60s", total(db, A) == 60L)
    }

    // 3. Nhieu phien lien tiep cua cung app: phien 1 khong tick (10s),
    //    phien 2 qua 1 tick (5 + 15 = 20s) -> tong 30s.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0); s.pause(A, 10)
        s.resume(A, 20); s.tick(25); s.pause(A, 40)
        check("hai phien lien tiep cung app: tong 30s", total(db, A) == 30L)
    }

    // 4. Phien app khac xen giua: A chay 0->30, B chay 10->50, tick chung 20.
    //    A: tick cong 20, pause cong not 10 -> 30. B: tick cong 10, pause cong
    //    not 30 -> 40.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0); s.resume(B, 10); s.tick(20)
        s.pause(A, 30); s.pause(B, 50)
        check("xen ke: A tong 30s", total(db, A) == 30L)
        check("xen ke: B tong 40s", total(db, B) == 40L)
    }

    // 5. Loai tru package cua chinh agent: khong bao gio duoc cong.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(OWN, 0); s.tick(30); s.pause(OWN, 40)
        check("app agent: tong 0s", total(db, OWN) == 0L)
    }

    // 6a. Cuoc goi o giua phien: tick 10 cong 10; tick 20 dang goi (day moc,
    //     khong cong); tick 30 cong 10 (20->30); pause 45 cong not 15.
    //     Tong 35s, khoang goi 10->20 (10s) bi loai tru.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0); s.tick(10); s.tick(20, inCall = true); s.tick(30); s.pause(A, 45)
        check("cuoc goi giua phien: tong 35s (tru 10s goi)", total(db, A) == 35L)
    }

    // 6b. Pause den trong luc dang cuoc goi: phan chua cong bi bo (nhu cu),
    //     phan tick da cong truoc do (10s) giu nguyen.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 100); s.tick(110); s.pause(A, 130, inCall = true)
        check("pause luc dang goi: chi giu 10s da cong", total(db, A) == 10L)
    }

    // 7. Tien trinh chet giua phien: ledger 1 cong tick 15s vao DB roi chet.
    //    Ledger 2 (moi, RAM trong) thay PAUSED 40 -> khong co phien mo -> cong 0.
    //    Tong DB = 15s: mat phan chua cong 15->40 (chap nhan), KHONG dem trung.
    //    Sau do phien moi tren ledger 2 van dem dung (resume 50, pause 80 -> 30).
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s1 = Sim(db, em)
        s1.resume(A, 0); s1.tick(15)
        val s2 = Sim(db, em) // tien trinh moi
        s2.pause(A, 40)
        check("chet giua phien: tong 15s, khong dem trung", total(db, A) == 15L)
        s2.resume(A, 50); s2.pause(A, 80)
        check("sau song lai: phien moi cong dung, tong 45s", total(db, A) == 45L)
    }

    // 8. Phien qua nua dem: viec tach ngay nam o tang tick (AgentService
    //    truyen date cua tick vao update), ledger chi cat phien thanh cac
    //    doan roi nhau. resume 23:59:40 (86380), tick +15s, pause +30s ->
    //    hai doan 15 + 15, khong chong nhau, tong = 30s = toan bo phien.
    //    Tang tick ghi doan 1 vao ngay cu, doan 2 vao ngay moi.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        val t0 = 86_380L // 23:59:40
        s.resume(A, t0); s.tick(t0 + 15); s.pause(A, t0 + 30)
        check(
            "qua nua dem: hai doan 15+15 roi nhau, tong 30s",
            em == listOf(A to 15L, A to 15L) && total(db, A) == 30L
        )
    }

    // 9. currentForegroundPackage: phien RESUMED gan nhat chua PAUSED.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        check("foreground: A sau resume A", s.foreground() == A)
        s.resume(B, 10)
        check("foreground: B sau resume B", s.foreground() == B)
        s.pause(B, 20)
        check("foreground: lai A sau pause B", s.foreground() == A)
        s.pause(A, 30)
        check("foreground: null khi khong con phien", s.foreground() == null)
    }

    // === 0.3.13: CHI TINH GIO KHI THAT SU DANG DUNG - idle dung sau 5 phut ===
    // Ngu nghia OGK PC Minh da duyet: dem dung sau 5 phut LIEN TUC khong
    // tuong tac; 5 phut idle dau van tinh; tuong tac lai thi dem tiep.
    // Mo phien (resume) tu no la mot tuong tac; them interact(t) la cac
    // USER_INTERACTION o giua phien.

    // 10. Tuong tac t=0 roi khong dung 10 phut: chi tinh toi moc 5 phut.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        for (t in 60L..600L step 60L) s.tick(t)
        s.pause(A, 600)
        check("idle: khong tuong tac 10 phut -> chi tinh 300s (5 phut dau)", total(db, A) == 300L)
    }

    // 11. Tuong tac lai o phut 12: khoang idle 5->12 phut KHONG tinh, dem
    //     tiep dung phan sau tuong tac. 0-300 tinh; 720-900 tinh (180).
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0); s.tick(300); s.tick(600)
        s.interact(720)
        s.tick(780); s.pause(A, 900)
        check("idle: tuong tac lai phut 12 -> tong 480s, khoang 300-720 khong tinh", total(db, A) == 480L)
    }

    // 12. Tuong tac lien tuc (moi phut): tinh du nhu cu.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        for (t in 60L..540L step 60L) s.interact(t)
        s.tick(600); s.pause(A, 600)
        check("idle: tuong tac lien tuc -> tinh du 600s", total(db, A) == 600L)
    }

    // 13. Ca video: phien dai 60 phut, chi cham man hinh o phut 20 va 45.
    //     Moi doan idle chi tinh 5 phut dau: 3 doan x 300s = 900s.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        for (t in 300L..3600L step 300L) {
            if (t == 1200L || t == 2700L) s.interact(t)
            s.tick(t)
        }
        s.pause(A, 3600)
        check("idle - video: 3 doan idle x 5 phut = 900s / phien 3600s", total(db, A) == 900L)
    }

    // 14. Idle qua nua dem: tuong tac 23:59:00, tran idle 00:04:00. Cac doan
    //     cat theo tick (tang tick ghi theo ngay cua tick) roi nhau, tong 300s.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        val t0 = 86_340L // 23:59:00
        s.resume(A, t0); s.tick(t0 + 30); s.tick(t0 + 120); s.tick(t0 + 600)
        s.pause(A, t0 + 900)
        check(
            "idle qua nua dem: doan 30+90+180 roi nhau, tong 300s",
            em == listOf(A to 30L, A to 90L, A to 180L) && total(db, A) == 300L
        )
    }

    // 15. Quet gom (tien trinh chet roi song lai, su kien vao cung luc, khong
    //     tick o giua): resume 0, tuong tac 720, pause 900. Ngan hang cong
    //     not 0->300 (5 phut idle dau) ngay khi tuong tac 720 den, roi nhay
    //     qua khoang idle: tong 300 + 180 = 480s, khong mat, khong trung.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0); s.interact(720); s.pause(A, 900)
        check("idle - quet gom: ngan hang 300s + duoi 180s = 480s", total(db, A) == 480L)
    }

    // 16. Tuong tac sat tran (phut 4:50) keo dai cua so dem: phien 500s
    //     duoc tinh du vi tran truot theo tuong tac moi.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0); s.tick(300); s.interact(290); s.tick(400); s.pause(A, 500)
        check("idle: tuong tac sat tran -> tinh du 500s", total(db, A) == 500L)
    }

    // === 0.3.13 (bo sung): MEDIA DANG PHAT = DANG DUNG, khong ap tran idle ===
    // Tick truyen mediaPkg = package foreground dang phat media (AgentService
    // xac dinh qua MediaPackages + AudioManager). Khong tuong tac nao o day.

    // 17. Media active lien tuc ca phien 600s, khong cham man hinh: tinh du.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        for (t in 60L..600L step 60L) s.tick(t, mediaPkg = A)
        s.pause(A, 600)
        check("media: phat lien tuc khong tuong tac -> tinh du 600s", total(db, A) == 600L)
    }

    // 18. Media tat o giay 300: phan sau ap tran idle chay tu tick media cuoi
    //     (300) -> cong tiep toi 600 roi dung. Tong 300 media + 300 tran = 600.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        for (t in 60L..300L step 60L) s.tick(t, mediaPkg = A)
        for (t in 360L..900L step 60L) s.tick(t)
        s.pause(A, 900)
        check("media: tat giua chung -> 300 media + tran idle toi 600, tong 600s", total(db, A) == 600L)
    }

    // 19. Media cua package KHAC (nhac nen cua B) khong cuu tran idle cua A:
    //     A chi duoc 300s nhu phien idle thuong.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        for (t in 60L..600L step 60L) s.tick(t, mediaPkg = B)
        s.pause(A, 600)
        check("media: media cua app khac -> A van bi tran idle, tong 300s", total(db, A) == 300L)
    }

    // 20. Media on/off nhieu doan: on 0-300 (tinh 300), off (tran idle cong
    //     not toi 600, sau do dung), on lai tu 1260 (tick media dau chi nhay
    //     moc - khong cong nguoc khoang idle 600-1260), on tiep 1320 (+60),
    //     pause 1380 (+60 duoi). Tong 300 + 300 + 0 + 60 + 60 = 720s.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        for (t in 60L..300L step 60L) s.tick(t, mediaPkg = A)
        for (t in 360L..1200L step 60L) s.tick(t)
        s.tick(1260, mediaPkg = A); s.tick(1320, mediaPkg = A)
        s.pause(A, 1380)
        check("media: on/off nhieu doan -> tong dung tung doan 720s", total(db, A) == 720L)
    }

    // === 0.3.15: GAME = TINH TRON nhu media (sua loi Minh bao 2026-11-24) ===
    // Game full man hinh khong phat USER_INTERACTION: be cham lien tuc
    // nhung khong co su kien tuong tac nao ve ledger. AgentService truyen
    // package game vao cung tham so tinh-tron cua tick (GamePackages nhan
    // dien qua category/co game). Kich ban dung lai dung loi thuc te:
    // choi lien tuc 1800s, KHONG mot tuong tac nao.

    // 21. Game choi lien tuc 1800s khong co USER_INTERACTION: tinh du 1800s
    //     (ban 0.3.14 chi duoc 300s tran idle roi dung han).
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        for (t in 60L..1800L step 60L) s.tick(t, mediaPkg = A)
        s.pause(A, 1800)
        check("game: choi lien tuc 1800s khong tuong tac -> tinh du 1800s", total(db, A) == 1800L)
    }

    // === 0.3.19: GAME THEO TRAN CHAM (sua dem thua may that 2026-11-29) ===
    // Duong di moi khi kenh cham (tro nang) song: game KHONG duoc truyen
    // vao tham so tinh-tron nua; moc cham that duoc nap qua interact()
    // (dung duong UsageTracker nap PresenceState.lastTouchMs). Quy tac
    // Minh chot: sau 5 phut khong cham thi ngung dem, cham lai dem tiep,
    // khoang vang khong bi dem nguoc.

    // 22. Choi that: cham moi 60s lien tuc 1800s -> dem du 1800s (khong
    //     can duong tinh-tron).
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        for (t in 60L..1800L step 60L) { s.interact(t); s.tick(t) }
        s.pause(A, 1800)
        check("game 0.3.19: cham deu 1800s -> tinh du 1800s", total(db, A) == 1800L)
    }

    // 23. Treo may: cham toi 900s roi ngung han (di hoc, game con mo):
    //     chi dem toi 900 + 300 (tran 5 phut tu lan cham cuoi) = 1200s,
    //     du tick chay tiep toi 1800s. (0.3.18 dem tron ca 1800s va hon.)
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        for (t in 60L..900L step 60L) { s.interact(t); s.tick(t) }
        for (t in 960L..1800L step 60L) s.tick(t)
        s.pause(A, 1800)
        check("game 0.3.19: ngung cham o 900s -> dung o 1200s", total(db, A) == 1200L)
    }

    // 24. Cham lai sau khoang vang: dem toi 600 (cham deu), vang toi tran
    //     900 thi dung; cham lai o 1560 -> dem tiep tu 1560, khoang
    //     900-1560 khong tinh. Tong = 900 + (1800-1560) = 1140s.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        for (t in 60L..600L step 60L) { s.interact(t); s.tick(t) }
        for (t in 660L..1500L step 60L) s.tick(t)
        s.interact(1560); s.tick(1560)
        for (t in 1620L..1800L step 60L) { s.interact(t); s.tick(t) }
        s.pause(A, 1800)
        check("game 0.3.19: cham lai o 1560s -> tong 1140s, khoang vang khong tinh", total(db, A) == 1140L)
    }

    // 25. PHUC HOI PHIEN KHONG DEM TRUNG (0.3.20): phien A mo o 0, tien
    //     trinh cu da dem toi 300 roi chet. Tien trinh moi restore
    //     (resume=0, countedFrom=300, interaction=300): tick 360 chi cong
    //     60; interact 420; tick 420 cong 60; pause 480 cong not 60.
    //     Tong tien trinh moi = 180 (phan 0-300 khong dem lai).
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.restore(A, 0, 300, 300)
        check("phuc hoi 0.3.20: foreground la A sau restore", s.foreground() == A)
        s.tick(360)
        check("phuc hoi 0.3.20: tick 360 chi cong tu moc 300 (+60)", total(db, A) == 60L)
        s.interact(420); s.tick(420)
        s.pause(A, 480)
        check("phuc hoi 0.3.20: tong 180s, khong dem trung 0-300", total(db, A) == 180L)
    }

    // 26. PHIEN PHUC HOI DE TREO QUA DEM KHONG TU DEM (0.3.20): restore
    //     voi interaction cu (0) — tran idle = 300, countedFrom = 300 nen
    //     tick mai van 0; chi khi co tuong tac moi (1200) moi dem tiep:
    //     tick 1260 cong 60, pause 1260 khong cong them.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.restore(A, 0, 300, 0)
        s.tick(600); s.tick(1200)
        check("phuc hoi 0.3.20: phien treo qua dem khong tu dem", total(db, A) == 0L)
        s.interact(1200); s.tick(1260); s.pause(A, 1260)
        check("phuc hoi 0.3.20: cham lai thi dem tiep (+60)", total(db, A) == 60L)
    }

    // 27. RESTORE KHONG MO PHIEN CUA CHINH AGENT + mo phien tu moc cham
    //     (lop 2 cua UsageTracker goi restore voi resume = countedFrom =
    //     interaction = moc cham): tick sau cham 30 giay cong 30.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.restore(OWN, 0, 0, 0)
        check("phuc hoi 0.3.20: khong restore phien cua chinh agent", s.foreground() == null)
        s.restore(A, 1000, 1000, 1000)
        s.tick(1030); s.pause(A, 1030)
        check("phuc hoi 0.3.20: phien mo tu moc cham dem dung 30s", total(db, A) == 30L)
    }

    // === 0.3.21: SUA LOI GAME FULL MAN HINH 0 PHUT SAU TAT/MO MAN HINH ===

    // 28. TAI HIEN DUNG LOI NGUOI DUNG BAO: choi game full man hinh (A) 60s ->
    //     khong thoat game, tat man hinh (Android phat ACTIVITY_PAUSED(A) roi
    //     SCREEN_NON_INTERACTIVE 1s sau) -> ngu 2 gio -> mo man hinh choi tiep
    //     12 phut KHONG co ACTIVITY_RESUMED moi -> phai dem dung 60 + 720 = 780s
    //     (ban 0.3.20 dem 0s cho toan bo 12 phut sau khi mo lai!).
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        for (t in 15L..60L step 15L) s.tick(t, mediaPkg = A)
        s.pause(A, 60)
        s.screenOff(61) // ACTIVITY_PAUSED vua den truoc SCREEN_NON_INTERACTIVE 1s
        check("0.3.21 tat man hinh: ghi nho A vao suspendedPackage", s.suspended() == A)
        // Ngu 2 gio: khong cong gi trong luc tat man hinh.
        s.tick(3600, screenUsable = false)
        s.tick(7200, screenUsable = false)
        check("0.3.21 luc tat man hinh: van giu 60s, khong cong thua", total(db, A) == 60L)
        // Mo khoa lai o t=7200, Android KHONG phat ACTIVITY_RESUMED moi cho game:
        val woken = s.screenUnlock(7200)
        check("0.3.21 mo khoa lai: tu phuc hoi game A", woken == A && s.foreground() == A)
        for (t in 7215L..7920L step 15L) s.tick(t, mediaPkg = A)
        check("0.3.21 choi tiep 12 phut sau mo khoa: tong dung 780s (khong phai 60s/0p)", total(db, A) == 780L)
    }

    // 29. Tat man hinh khong co ACTIVITY_PAUSED: dung dem NGAY tai moc tat
    //     (khong cong +5 phut idle bleed luc tat man hinh), mo khoa dem tiep.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        s.tick(60, mediaPkg = A)
        s.screenOff(70) // chot them 10s (60->70) roi dung han
        s.tick(600, screenUsable = false)
        s.tick(3600, screenUsable = false)
        check("0.3.21 tat man hinh khong PAUSED: dung dung 70s, khong bleed 5 phut", total(db, A) == 70L)
        s.screenUnlock(3600)
        for (t in 3615L..3900L step 15L) s.tick(t, mediaPkg = A)
        check("0.3.21 mo khoa lai choi 5 phut: tong 370s", total(db, A) == 370L)
    }

    // 30. Thoat game ve Launcher ROI moi tat man hinh: mo khoa ve Launcher
    //     KHONG duoc tu phuc hoi game A (khong dem oan).
    run {
        val launcher = "com.sec.android.app.launcher"
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val ledger = SessionLedger(OWN, SessionLedger.DEFAULT_IGNORED_SUSPEND + launcher)
        ledger.onResumed(A, 0)
        for ((p, sec) in ledger.onTick(60_000, false, A)) db[p] = (db[p] ?: 0L) + sec
        db[A] = (db[A] ?: 0L) + ledger.onPaused(A, 60_000, false)
        ledger.onResumed(launcher, 61_000)
        ledger.onPaused(launcher, 65_000, false)
        ledger.onScreenOff(66_000, false)
        val woken = ledger.onScreenUnlocked(3_600_000)
        check("0.3.21 thoat ve Launcher truoc khi tat: khong phuc hoi nham game A", woken == null && ledger.currentForegroundPackage() == null)
    }

    // 31. Mo khoa bang thong bao vao app B khac: phien suy luan A bi DONG NGAY
    //     khi B resume -> tuyet doi khong dem trung A va B cung luc.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0); s.pause(A, 30); s.screenOff(31)
        s.screenUnlock(1000) // phuc hoi tam A (inferred)
        s.resume(B, 1002)    // be bam thong bao vao app B sau 2s
        s.tick(1062)
        s.pause(B, 1062)
        check("0.3.21 mo khoa vao app B: A dong ngay (chi +2s -> 32s), khong zombie", total(db, A) == 32L)
        check("0.3.21 mo khoa vao app B: B dem dung 60s", total(db, B) == 60L)
    }

    // 32. Nhieu Activity trong cung package (xoay man hinh / activity quang cao
    //     dong sau khi game chinh da resume): PAUSED cua activity cu KHONG xoa game.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0, "com.game.SplashActivity")
        s.resume(A, 5, "com.game.MainGameActivity")
        s.pause(A, 6, className = "com.game.SplashActivity")
        check("0.3.21 cung package 2 activity: pause Splash khong dong game", s.foreground() == A)
        for (t in 20L..120L step 20L) s.tick(t, mediaPkg = A)
        check("0.3.21 cung package 2 activity: van dem du 120s", total(db, A) == 120L)
        s.pause(A, 130, className = "com.game.MainGameActivity")
        check("0.3.21 pause activity cuoi cung: dong phien, tong 130s", s.foreground() == null && total(db, A) == 130L)
    }

    // 33. Process bi kill qua dem, song lai nap suspendedPackage tu SharedPreferences:
    //     mo khoa sang hom sau -> phuc hoi va dem du 600s.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s2 = Sim(db, em)
        s2.setSuspended(A)
        val woken = s2.screenUnlock(10_000)
        check("0.3.21 process moi + suspended ben: mo khoa phuc hoi A", woken == A && s2.foreground() == A)
        for (t in 10_015L..10_600L step 15L) s2.tick(t, mediaPkg = A)
        check("0.3.21 process moi: dem du 600s", total(db, A) == 600L)
    }

    // 34. Khoi dong lai may (DEVICE_STARTUP / SHUTDOWN): xoa suspendedPackage.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0); s.pause(A, 10); s.screenOff(11)
        s.reboot()
        val woken = s.screenUnlock(1000)
        check("0.3.21 khoi dong lai may: khong phuc hoi game truoc reboot", woken == null && s.foreground() == null)
    }

    // 35. Doi chieu Accessibility: chuyen sang cua so moi + dong game khi vao chinh agent.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.switchWindow(A, 100, 100)
        s.tick(160, mediaPkg = A)
        s.switchWindow(OWN, 165, 165) // phu huynh mo MainActivity / BlockActivity
        s.tick(265)
        check("0.3.21 Accessibility: vao agent dong game A o 65s, khong dem them", total(db, A) == 65L && s.foreground() == null)
    }

    // 36. Giu phan du mili-giay qua nhieu tick le (15.5s x 10 = 155s, cu mat 5s).
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        for (i in 1..10) s.tickMs(i * 15_500L, mediaPkg = A)
        check("0.3.21 giu phan du ms: 10 tick x 15.5s = dung 155s (khong troi ve 150s)", total(db, A) == 155L)
    }

    // 37. Nghe nhac tat man hinh (keepMediaPkg): van dem media, khong dem khi tat nhac.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        s.tick(30, mediaPkg = A)
        s.screenOff(60, keepMediaPkg = A)
        s.tick(120, mediaPkg = A, screenUsable = false) // dang phat nhac tat man hinh (+60)
        s.tick(180, mediaPkg = null, screenUsable = false) // da tat nhac (+0)
        check("0.3.21 media tat man hinh: tinh khi co nhac (120s), dung khi im", total(db, A) == 120L)
    }

    // === 0.3.22: SUA LOI DEM LIEN TUC KHI TAT MAN HINH & GAME BI TRAN 5P KHI MO KHOA ===

    // 38. SUA LOI ZOMBIE "*": restoreSession chen khoa ao "*", sau do activity that
    //     resume -> pause PHAI dong duoc phien (ban 0.3.21 de lai "*" khien app
    //     ket vinh vien trong openSessions, de roi khi tat man hinh trong game bi
    //     fallback ve media zombie + isMusicActive -> dem toi het gio!).
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        val media = "com.google.android.youtube"
        s.restore(media, 0, 0, 0)
        s.resume(media, 10, "com.google.android.youtube.WatchActivity")
        s.tick(30, mediaPkg = media)
        s.pause(media, 60, className = "com.google.android.youtube.WatchActivity")
        check(
            "0.3.22 sua zombie '*': pause activity that dong sach phien restored",
            s.foreground() == null && total(db, media) == 60L
        )
    }

    // 39. Media cu con sot trong openSessions (vi du bo sot PAUSED), sau do be
    //     choi game A -> bam nut tat man hinh (PAUSED(A) roi SCREEN_OFF):
    //     recentForegroundBeforeScreenOff phai la A (khong phai media cu), KHONG giu
    //     media qua luc tat man hinh, va tick 1 gio luc tat man hinh cong 0 giay!
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        val media = "com.google.android.youtube"
        s.resume(media, 0, "WatchActivity") // gia lap mat PAUSED cua media
        s.resume(A, 100, "GameActivity")
        for (t in 115L..160L step 15L) s.tick(t, mediaPkg = A)
        s.pause(A, 160, className = "GameActivity")
        check("0.3.22 truoc tat man hinh: chon game A vua pause thay vi media cu", s.recentBeforeOff(161) == A)
        // Du caller co truyen nham keepMediaPkg = media, onScreenOff van tu choi giu media cu!
        s.screenOff(161, keepMediaPkg = media)
        check("0.3.22 tat man hinh trong game: dong sach phien, luu suspended=A", s.foreground() == null && s.suspended() == A)
        val mediaBeforeOff = total(db, media)
        val gameBeforeOff = total(db, A)
        for (t in 180L..3760L step 60L) s.tick(t, mediaPkg = null, screenUsable = false)
        check(
            "0.3.22 tat man hinh 1 gio: khong cong them 1 giay nao cho game lan media",
            total(db, A) == gameBeforeOff && total(db, media) == mediaBeforeOff
        )
    }

    // 40. Luc man hinh dang TAT: game xoay man hinh phat ACTIVITY_RESUMED + launcher/
    //     SystemUI phat ACTIVITY_RESUMED -> KHONG mo phien trong openSessions, KHONG
    //     xoa suspended=A, KHONG dem gio luc tat man hinh; mo khoa lai phuc hoi dung A!
    run {
        val launcher = "com.sec.android.app.launcher"
        val db = newDb()
        val ledger = SessionLedger(OWN, SessionLedger.DEFAULT_IGNORED_SUSPEND + launcher)
        ledger.onResumed(A, 0, "GameActivity")
        for ((p, sec) in ledger.onTick(60_000, false, A)) db[p] = (db[p] ?: 0L) + sec
        db[A] = (db[A] ?: 0L) + ledger.onPaused(A, 60_000, false, "GameActivity")
        ledger.onScreenOff(61_000, false)
        // Cac su kien lac xay ra trong luc man hinh dang tat:
        ledger.onResumed(A, 62_000, "GameActivity")
        ledger.onResumed(launcher, 63_000, "Launcher")
        ledger.onResumed("com.android.systemui", 64_000, "Keyguard")
        ledger.onResumed("com.samsung.android.app.aodservice", 65_000, "AOD")
        check(
            "0.3.22 su kien lac luc tat man hinh: openSessions van rong & giu suspended=A",
            ledger.currentForegroundPackage() == null && ledger.suspendedPackage() == A
        )
        for (t in 120L..3660L step 60L) {
            for ((p, sec) in ledger.onTick(t * 1000, false, null, screenUsableNow = false)) {
                db[p] = (db[p] ?: 0L) + sec
            }
        }
        check("0.3.22 sau 1 gio tat man hinh co su kien lac: tong van dung 60s", total(db, A) == 60L)
        val woken = ledger.onScreenUnlocked(3_660_000)
        check("0.3.22 mo khoa sau su kien lac: van phuc hoi dung game A (khong ra launcher/systemui)", woken == A && ledger.currentForegroundPackage() == A)
        for (t in 3675L..4260L step 15L) {
            for ((p, sec) in ledger.onTick(t * 1000, false, A, screenUsableNow = true)) {
                db[p] = (db[p] ?: 0L) + sec
            }
        }
        check("0.3.22 choi tiep 10 phut sau mo khoa: tinh du 660s (khong bi tran 5p)", total(db, A) == 660L)
    }

    // 41. TAI HIEN LOI 2: mo khoa vao game full man hinh -> Game Booster / SystemUI /
    //     sinh trac hoc / Play Services chen vao onResumed & switchToInferredForeground
    //     -> KHONG duoc chiem currentForegroundPackage() (ban 0.3.21 de overlay chiem
    //     fg -> bao "App thuong (tran idle 5p)" va dung sau 5 phut!).
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0, "GameActivity")
        s.tick(60, mediaPkg = A)
        s.pause(A, 60, className = "GameActivity")
        s.screenOff(61)
        val woken = s.screenUnlock(1000)
        check("0.3.22 mo khoa: phuc hoi game A", woken == A && s.foreground() == A)
        // Loai overlay hay chen ngay luc mo khoa vao game:
        s.resume("com.android.systemui", 1001)
        s.resume("com.samsung.android.game.gametools", 1002)
        s.resume("com.samsung.android.biometrics.app.setting", 1003)
        s.resume("com.google.android.gms", 1004)
        s.switchWindow("com.samsung.android.biometrics.app.setting", 1005, 1005)
        s.switchWindow("com.samsung.android.game.gametools", 1006, 1006)
        check(
            "0.3.22 overlay luc mo khoa KHONG chiem foreground cua game A",
            s.foreground() == A
        )
        for (t in 1015L..1900L step 15L) s.tick(t, mediaPkg = A)
        check(
            "0.3.22 choi lien tuc 15 phut sau mo khoa co overlay: dem du 960s (khong dung o 5p)",
            total(db, A) == 960L && total(db, "com.android.systemui") == 0L &&
                total(db, "com.samsung.android.game.gametools") == 0L
        )
    }

    // 42. Keo Quick Settings (SystemUI) tat Wi-Fi truoc khi bam nut tat man hinh:
    //     ACTIVITY_PAUSED(SystemUI) KHONG duoc ghi de lastPausedPkg=A.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0, "GameActivity")
        s.tick(50, mediaPkg = A)
        s.resume("com.android.systemui", 55) // keo thanh tat Wi-Fi
        s.pause(A, 60, className = "GameActivity")
        s.pause("com.android.systemui", 60)
        s.screenOff(61)
        check("0.3.22 keo Quick Settings tat Wi-Fi roi tat man hinh: van luu suspended=A", s.suspended() == A)
        val woken = s.screenUnlock(500)
        check("0.3.22 mo khoa lai sau tat Wi-Fi: phuc hoi dung game A", woken == A && s.foreground() == A)
    }

    // 43. ACTIVITY_STOPPED bat truong hop mat ACTIVITY_PAUSED nhung khong dong nham
    //     khi con activity khac dang mo trong cung package.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0, "Splash")
        s.resume(A, 5, "MainGame")
        s.pause(A, 6, className = "Splash")
        s.stop(A, 7, className = "Splash") // da pause roi -> khong anh huong MainGame
        check("0.3.22 onStopped Splash cu khong dong MainGame", s.foreground() == A)
        s.tick(30, mediaPkg = A)
        s.stop(A, 40, className = "MainGame") // gia lap mat PAUSED -> stop dong sach
        check("0.3.22 onStopped MainGame dong phien khi mat PAUSED (40s)", s.foreground() == null && total(db, A) == 40L)
    }

    // 44. enforceScreenOff xoa sach phien lac luc tat man hinh ma khong cong giay nao.
    run {
        val db = newDb(); val em = mutableListOf<Pair<String, Long>>()
        val s = Sim(db, em)
        s.resume(A, 0)
        s.tick(30, mediaPkg = A)
        s.screenOff(30)
        s.enforceScreenOff(null)
        s.interact(600) // tuong tac lac luc man hinh tat -> bo qua
        s.tick(1200, mediaPkg = null, screenUsable = false)
        check("0.3.22 enforceScreenOff + interact luc tat man hinh: tong dung 30s", total(db, A) == 30L && s.foreground() == null)
    }

    println("TONG: ${pass + fail} case, PASS=$pass, FAIL=$fail")
    exitProcess(if (fail == 0) 0 else 1)
}
