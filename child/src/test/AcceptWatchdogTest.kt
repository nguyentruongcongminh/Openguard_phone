package vn.openguard.phone.child

import kotlin.system.exitProcess

/**
 * Test JVM thu cong cho AcceptWatchdog (SUA VONG 5, 0.3.8): logic quyet
 * dinh watchdog co khoi dong lai may chu LAN hay khong, dua tren trang
 * thai vong accept (luong con song? da vao vong lap? nhip tim con tuoi?).
 * Moc thoi gian dung so tuyet doi de doc nhu kich ban that.
 */
private var pass = 0
private var fail = 0

private fun check(name: String, cond: Boolean) {
    if (cond) { pass++; println("PASS: $name") }
    else { fail++; println("FAIL: $name") }
}

fun main() {
    val now = 1_000_000L
    val grace = AcceptWatchdog.START_GRACE_MS
    val stale = AcceptWatchdog.HEARTBEAT_STALE_MS

    // 1. May chu khong duoc chay (stop roi) -> khong bao gio khoi dong lai,
    //    ke ca khi luong da chet han.
    check(
        "desiredRunning=false -> khong restart du luong chet",
        !AcceptWatchdog.shouldRestart(
            desiredRunning = false, acceptThreadAlive = false, loopEntered = false,
            generationStartedMs = now - 60_000, lastHeartbeatMs = 0, nowMs = now
        )
    )

    // 2. Khoi phuc: moi thu khoe manh (luong song, da vao vong lap, nhip
    //    tim moi 1 giay truoc) -> khong restart.
    check(
        "khoi phuc: luong song + nhip tim tuoi -> khong restart",
        !AcceptWatchdog.shouldRestart(
            desiredRunning = true, acceptThreadAlive = true, loopEntered = true,
            generationStartedMs = now - 60_000, lastHeartbeatMs = now - 1_000, nowMs = now
        )
    )

    // 3. Luong accept da chet han, the he da qua han khoi dong -> restart.
    check(
        "luong chet + qua han khoi dong -> restart",
        AcceptWatchdog.shouldRestart(
            desiredRunning = true, acceptThreadAlive = false, loopEntered = true,
            generationStartedMs = now - grace - 1_000, lastHeartbeatMs = now - 1_000,
            nowMs = now
        )
    )

    // 4. Luong vua tao, chua kip song/vong lap dang khoi dong trong han
    //    grace -> cho, khong restart.
    check(
        "the he moi trong han grace -> khong restart",
        !AcceptWatchdog.shouldRestart(
            desiredRunning = true, acceptThreadAlive = false, loopEntered = false,
            generationStartedMs = now - 5_000, lastHeartbeatMs = now - 5_000, nowMs = now
        )
    )

    // 5. Luong con song nhung chua bao gio vao vong lap (ket o tao
    //    socket/bind), qua han grace -> restart.
    check(
        "luong song nhung chua vao vong lap + qua grace -> restart",
        AcceptWatchdog.shouldRestart(
            desiredRunning = true, acceptThreadAlive = true, loopEntered = false,
            generationStartedMs = now - grace - 1_000, lastHeartbeatMs = now - grace - 1_000,
            nowMs = now
        )
    )

    // 6. Luong con song, chua vao vong lap, nhung van trong han grace
    //    (bind dang dien ra) -> khong restart.
    check(
        "chua vao vong lap nhung trong grace -> khong restart",
        !AcceptWatchdog.shouldRestart(
            desiredRunning = true, acceptThreadAlive = true, loopEntered = false,
            generationStartedMs = now - 5_000, lastHeartbeatMs = now - 5_000, nowMs = now
        )
    )

    // 7. Da vao vong lap nhung nhip tim dung lau hon nguong stale (vong
    //    lap ket o mot thao tac nao do) -> restart.
    check(
        "nhip tim stale -> restart",
        AcceptWatchdog.shouldRestart(
            desiredRunning = true, acceptThreadAlive = true, loopEntered = true,
            generationStartedMs = now - 60_000, lastHeartbeatMs = now - stale - 1_000,
            nowMs = now
        )
    )

    // 8. Nhip tim sap stale nhung chua qua nguong -> khong restart.
    check(
        "nhip tim chua qua nguong stale -> khong restart",
        !AcceptWatchdog.shouldRestart(
            desiredRunning = true, acceptThreadAlive = true, loopEntered = true,
            generationStartedMs = now - 60_000, lastHeartbeatMs = now - stale + 1_000,
            nowMs = now
        )
    )

    // 9. Ngay sau mot lan watchdog restart (the he moi vua tao, luong chua
    //    kip len) -> khong restart lien tiep (tranh vong lap restart).
    check(
        "the he vua duoc restart -> khong restart lien tiep",
        !AcceptWatchdog.shouldRestart(
            desiredRunning = true, acceptThreadAlive = false, loopEntered = false,
            generationStartedMs = now - 1_000, lastHeartbeatMs = now - 1_000, nowMs = now
        )
    )

    println("TONG: ${pass + fail} case, PASS=$pass, FAIL=$fail")
    exitProcess(if (fail == 0) 0 else 1)
}
