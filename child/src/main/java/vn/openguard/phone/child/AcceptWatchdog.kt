package vn.openguard.phone.child

/**
 * Logic quyet dinh cua watchdog vong accept (SUA VONG 5, 0.3.8) - thuan JVM,
 * khong phu thuoc Android de test duoc bang suite AcceptWatchdogTest.
 *
 * Boi canh: tren may that (0.3.7, 22:29) phu huynh noi TCP toi 8471 duoc
 * (kernel tra loi SYN) nhung chan doan phia be ghi accept: 0 - socket nghe
 * con song o tang kernel trong khi vong accept phia ung dung khong he nhan
 * ket noi. Ban cu khong co cach nao phat hien: trang thai "dang chay" duoc
 * dat ngay sau bind, luong accept khong co nhip tim, khong ai giam sat.
 *
 * Thiet ke: vong accept dat soTimeout ngan (xem LanServer.ACCEPT_TICK_MS)
 * nen accept() tu "thuc day" dinh ky ke ca khi khong co ket noi nao - moi
 * lan thuc day la mot nhip tim. Watchdog (chay moi ~5 giay trong LanServer)
 * chi viec dua cac moc trang thai vao ham nay de quyet dinh co khoi dong
 * lai may chu hay khong.
 */
object AcceptWatchdog {

    /**
     * Han "dang khoi dong": ke tu luc tao luong accept, trong khoang nay
     * viec luong chua vao vong lap / chua co nhip tim la binh thuong.
     */
    const val START_GRACE_MS = 15_000L

    /**
     * Nhip tim dung lau hon nguong nay (voi accept tick 3 giay, tuc ~4 nhip
     * lien tiep bi lo) thi coi vong lap da ket/chet.
     */
    const val HEARTBEAT_STALE_MS = 12_000L

    /**
     * @param desiredRunning may chu CO DUOC chay khong (start() da goi,
     *   stop() chua goi). false -> khong bao gio khoi dong lai.
     * @param acceptThreadAlive luong accept cua the he hien tai con song.
     * @param loopEntered luong accept da vao vong lap it nhat mot lan.
     * @param generationStartedMs moc tao luong accept cua the he hien tai.
     * @param lastHeartbeatMs nhip tim gan nhat cua vong accept.
     */
    fun shouldRestart(
        desiredRunning: Boolean,
        acceptThreadAlive: Boolean,
        loopEntered: Boolean,
        generationStartedMs: Long,
        lastHeartbeatMs: Long,
        nowMs: Long
    ): Boolean {
        if (!desiredRunning) return false
        val ageMs = nowMs - generationStartedMs
        // Luong accept da chet han (hoac the he vua bi thay): chi khoi dong
        // lai sau han khoi dong, tranh danh nhau voi lan start dang dien ra.
        if (!acceptThreadAlive) return ageMs > START_GRACE_MS
        // Luong con song nhung chua bao gio vao duoc vong lap (ket o tao
        // socket/bind qua lau) -> qua han khoi dong thi thay moi.
        if (!loopEntered) return ageMs > START_GRACE_MS
        // Da vao vong lap: quyet dinh theo nhip tim.
        return nowMs - lastHeartbeatMs > HEARTBEAT_STALE_MS
    }
}
