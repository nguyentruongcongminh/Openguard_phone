package vn.openguard.phone.child

import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Trang thai THAT cua may chu LAN + dia chi IPv4 Wi-Fi hien tai (sua loi ghep noi
 * 0.3.3: phu huynh chi nhan duoc dia chi IPv6 tu NSD trong khi LanServer chi bind
 * IPv4, va giao dien cu khong cho biet may chu co that su dang nghe hay khong).
 * - LanServer ghi vao day: markBound() khi bind xong socket, markAcceptLoopAlive()
 *   khi CHINH luong accept da vao vong lap (moc "dang chay" duy nhat ke tu vong
 *   5), markFailed() khi bind/start loi, markStopped() khi stop, cong nhat ky
 *   khoi dong theo buoc + ket qua tu kiem tra. MAC DINH la KHONG chay
 *   (listening=false) - MainActivity khong bao gio hien "dang chay" mu.
 * - currentIpv4() doc truc tiep tu NetworkInterface moi lan goi (khong cache) nen
 *   ca dong trang thai lan TXT record NSD deu phan anh dung mang hien tai.
 */
object LanStatus {

    /**
     * "Dang chay" CHI co nghia khi vong accept da that su vao vong lap
     * (markAcceptLoopAlive do chinh luong accept dat - SUA VONG 5, 0.3.8).
     * Ban cu dat co nay ngay sau bind: bind xong ma luong accept chet/ket
     * thi giao dien van bao "dang chay" trong khi accept: 0 (may that
     * 22:29, 0.3.7) - socket kernel van tra loi SYN nen phu huynh noi TCP
     * duoc roi chet o bat tay, khong ai biet vong lap da chet.
     */
    @Volatile
    var listening: Boolean = false
        private set

    @Volatile
    var boundPort: Int = 0
        private set

    @Volatile
    var lastError: String? = null
        private set

    /** Dia chi local THAT cua socket sau bind (vd "0.0.0.0:8471") - bang chung bind, chua phai bang chung vong lap song. */
    @Volatile
    var boundLocalAddress: String? = null
        private set

    /** Vong accept da vao vong lap it nhat mot lan (do chinh luong accept dat). */
    @Volatile
    var acceptLoopAlive: Boolean = false
        private set

    /** Ghi nhan bind thanh cong (chua xac nhan "dang chay" - cho vong accept bao song). */
    fun markBound(port: Int, localAddress: String) {
        boundPort = port
        boundLocalAddress = localAddress
    }

    /** Chinh luong accept goi khi vao vong lap lan dau: day la moc "dang chay" duy nhat. */
    fun markAcceptLoopAlive() {
        acceptLoopAlive = true
        listening = true
        lastError = null
    }

    /** Vong accept ket thuc (dung chu dong hoac chet): khong con "dang chay". */
    fun markAcceptLoopDead() {
        acceptLoopAlive = false
        listening = false
    }

    fun markFailed(error: String?) {
        listening = false
        acceptLoopAlive = false
        boundLocalAddress = null
        lastError = error ?: "unknown"
    }

    fun markStopped() {
        listening = false
        acceptLoopAlive = false
        boundPort = 0
        boundLocalAddress = null
    }

    // --- Nhat ky khoi dong theo buoc + watchdog + tu kiem tra (VONG 5, 0.3.8) ---
    //
    // Moi buoc cua LanServer.start()/acceptLoop()/watchdog deu ghi mot dong
    // kem moc thoi gian vao day (toi da 8 dong gan nhat, moi nhat dung
    // truoc). Mot anh chup man hinh may be cho thay may chu da di den buoc
    // nao: nap khoa? tao socket? bind? vao vong lap? watchdog khoi dong lai
    // may lan? - thay vi mot co "dang chay" khong chung minh duoc gi.

    /** Mot dong nhat ky khoi dong: thoi diem + noi dung buoc. */
    data class StartupStep(val atEpochMs: Long, val text: String)

    private val startupLock = Any()
    private val startupSteps = ArrayDeque<StartupStep>()

    /** Tong so lan LanServer.start() duoc goi (ke ca lan bi bo qua vi dang chay). */
    @Volatile
    var startCallCount: Int = 0
        private set

    /** So lan watchdog tu khoi dong lai may chu vi vong accept chet/ket. */
    @Volatile
    var watchdogRestarts: Int = 0
        private set

    /** Dem mot lan start() duoc goi, tra ve so thu tu cua lan goi nay. */
    fun noteStartCall(): Int = synchronized(startupLock) { ++startCallCount }

    fun recordStartupStep(text: String) {
        synchronized(startupLock) {
            startupSteps.addFirst(StartupStep(System.currentTimeMillis(), text))
            while (startupSteps.size > 8) startupSteps.removeLast()
        }
    }

    /** Toi da 8 buoc gan nhat, moi nhat dung truoc. */
    fun startupSteps(): List<StartupStep> =
        synchronized(startupLock) { startupSteps.toList() }

    fun recordWatchdogRestart() {
        synchronized(startupLock) { watchdogRestarts++ }
    }

    // --- Ket qua tu kiem tra may chu (LanSelfTest ghi vao) ---

    @Volatile
    var selfTestLoopback: String? = null
        private set

    @Volatile
    var selfTestWifi: String? = null
        private set

    @Volatile
    var selfTestAtMs: Long = 0
        private set

    fun recordSelfTest(loopback: String, wifi: String) {
        selfTestLoopback = loopback
        selfTestWifi = wifi
        selfTestAtMs = System.currentTimeMillis()
    }

    /** Dong tom tat tu kiem tra de hien trong muc Chan doan TLS; null neu chua chay lan nao. */
    fun selfTestText(): String? =
        if (selfTestAtMs > 0) {
            "loopback: $selfTestLoopback · qua IP Wi-Fi: $selfTestWifi"
        } else {
            null
        }

    // --- Chan doan TLS phia may chu (vong 2, 0.3.5) ---
    //
    // Tren may that, loi bat tay chi thay o phia phu huynh dang
    // "SSLHandshakeException: connection closed" - ngoai le THAT phia may chu
    // (Conscrypt/keymaster) lam chet phien thi khong hien o dau ca. LanServer
    // nay ghi moi ngoai le ket noi vao day (recordConnectionError tai luong
    // xu ly tung ket noi) + dem request da phuc vu xong (recordRequestServed
    // sau khi ghi xong response) de MainActivity hien muc "Chan doan TLS":
    // mot anh chup man hinh may be la doc duoc loi phia may chu.

    /** Mot loi ket noi/bat tay gan day: thoi diem + mo ta (class + message + chuoi cause rut gon). */
    data class TlsError(val atEpochMs: Long, val description: String)

    @Volatile
    var connectionErrorCount: Int = 0
        private set

    @Volatile
    var requestsServed: Int = 0
        private set

    // --- Chan doan TOAN VONG DOI ket noi (vong 4, 0.3.7) ---
    //
    // Loi ghep noi 2026-11-20 22:05: TLS da song (khoa phan mem) nhung ket
    // noi van chet o tang tren, ma chan doan vong 2/3 chi dem "ngoai le o
    // luong xu ly" + "request phuc vu xong" nen may be bao 0/0 - ket noi
    // chet o mot giai doan khong duoc bao phu (doc request tra null lang le,
    // vong accept chet...). Nay ghi them tung moc cua vong doi:
    // accept -> bat tay TLS xong -> doc duoc request line -> phuc vu xong,
    // cong MOI ngoai le/su kien chet o MOI giai doan (kem nhan giai doan).

    @Volatile
    var acceptedCount: Int = 0
        private set

    @Volatile
    var handshakeOkCount: Int = 0
        private set

    /** Request line gan nhat doc duoc nguyen van (vd "POST /pair") - bang chung request da toi noi. */
    @Volatile
    var lastRequestLine: String? = null
        private set

    fun recordAccepted() {
        synchronized(tlsLock) { acceptedCount++ }
    }

    fun recordHandshakeOk() {
        synchronized(tlsLock) { handshakeOkCount++ }
    }

    fun recordRequestLine(line: String) {
        lastRequestLine = line
    }

    /** Ngoai le o mot giai doan xu ly ket noi (accept/doc/dinh tuyen/ghi response...). */
    fun recordStageError(stage: String, e: Throwable) {
        recordEntry("[$stage] ${describeChain(e)}")
    }

    /** Su kien chet khong co ngoai le (EOF giua header/body, header qua dai...) - van phai co dau vet. */
    fun recordStageNote(stage: String, detail: String) {
        recordEntry("[$stage] $detail")
    }

    private fun recordEntry(desc: String) {
        synchronized(tlsLock) {
            connectionErrorCount++
            tlsErrors.addFirst(TlsError(System.currentTimeMillis(), desc))
            while (tlsErrors.size > 3) tlsErrors.removeLast()
        }
    }

    private val tlsLock = Any()
    private val tlsErrors = ArrayDeque<TlsError>()

    fun recordConnectionError(e: Throwable) {
        recordEntry(describeChain(e))
    }

    fun recordRequestServed() {
        synchronized(tlsLock) { requestsServed++ }
    }

    /** Toi da 3 loi gan nhat, moi nhat dung truoc. */
    fun recentTlsErrors(): List<TlsError> =
        synchronized(tlsLock) { tlsErrors.toList() }

    /** "Class: message <- CauseClass: cause message ..." toi da 4 tang, cat 400 ky tu. */
    private fun describeChain(e: Throwable): String {
        val sb = StringBuilder()
        var cur: Throwable? = e
        var depth = 0
        while (cur != null && depth < 4) {
            if (depth > 0) sb.append(" <- ")
            sb.append(cur.javaClass.simpleName).append(": ")
                .append(cur.message ?: "(khong co thong diep)")
            cur = cur.cause
            depth++
        }
        val s = sb.toString()
        return if (s.length > 400) s.substring(0, 400) + "…" else s
    }

    /**
     * IPv4 LAN hien tai: quet cac interface dang up, khong loopback, uu tien
     * interface Wi-Fi (ten bat dau "wlan"); tra dia chi Inet4Address dau tien.
     * null neu khong co (chua vao Wi-Fi / chi co IPv6).
     */
    fun currentIpv4(): String? = runCatching {
        val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        val usable = ifaces.filter {
            runCatching { it.isUp && !it.isLoopback }.getOrDefault(false)
        }
        val ordered = usable.sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
        for (iface in ordered) {
            val addrs = iface.inetAddresses ?: continue
            for (addr in addrs) {
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    addr.hostAddress?.let { return@runCatching it }
                }
            }
        }
        null
    }.getOrNull()
}
