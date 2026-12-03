package vn.openguard.phone.child

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.net.InetAddress
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import javax.net.ssl.SSLServerSocket
import kotlin.concurrent.thread

/**
 * May chu HTTPS nho trong agent (module 3, kien truc v0.2 muc 2) - framework thuan:
 * SSLServerSocket cong 8471 voi chung chi tu ky bang KHOA PHAN MEM (LanCert,
 * vong 3 - bo AndroidKeyStore khoi duong TLS), quang ba mDNS qua NsdManager
 * (dich vu _ogphone._tcp, ten OGPhone-<id4>), HTTP/1.1 toi thieu tu phan tich
 * (request line + headers + Content-Length).
 * Xac thuc: moi endpoint (tru POST /pair) ky HMAC-SHA256 bang pairedSecret (HmacAuth).
 * Lenh co tac dung ngay trong handler (lock_now/unlock/pause) hoac <= 1 tick cua
 * AgentService (add_time/set_policy - tick 15 giay hoa trang thai va ghi su kien).
 * VONG 5 (0.3.8): may chu tu chung minh la no song - nhat ky khoi dong theo
 * buoc trong LanStatus, "dang chay" chi xac nhan khi chinh luong accept bao
 * da vao vong lap, watchdog giam sat nhip tim cua vong accept va tu khoi
 * dong lai khi chet/ket (AcceptWatchdog), va LanSelfTest tu noi TLS vao
 * chinh may chu qua loopback + IP Wi-Fi sau khi khoi dong.
 * VONG 6 (0.3.9): tren may that 0.3.8 cho thay may chu CHUA TUNG start -
 * AgentService sap truoc ca LanServer.start(). Nay moi buoc khoi dong
 * (trong ca AgentService lan LanServer.start/acceptLoop) duoc boc
 * try/catch(Throwable) rieng va ghi "Buoc <ten>: OK/LOI ..." vao nhat ky;
 * tao SSLContext tach thanh buoc rieng khoi bind de khong bao nham nguyen
 * nhan; kem CrashLog ghi moi crash khong bat duoc xuong dia.
 * VONG 7 (0.3.10): crash recorder cua 0.3.9 bat duoc thu pham that tren may
 * that - NoSuchMethodError tu ham toString nhan Charset cua
 * ByteArrayOutputStream (chi co tu API 33) trong HttpRequestReader, no ra
 * trong luong ogp-lan-conn o MOI ket noi. Day la mot Error nen catch
 * (Exception) o luong ket noi truoc day khong bat duoc -> chet tien trinh.
 * Nay: (a) HttpRequestReader dung String(bytes, charset) (API 1);
 * (b) MOI catch quanh luong ket noi/accept/handle o day bat Throwable -
 * mot Error trong mot ket noi chi duoc phep giet ket noi do + ghi chan
 * doan; (c) test ApiLevelScanTest quet ma nguon cam cac API > minSdk 30.
 */
class LanServer(context: Context) {

    private val appContext = context.applicationContext
    private val db = UsageDb(appContext)

    /** Trang thai MONG MUON: start() dat true, stop() dat false. Vong accept va watchdog deu doc co nay. */
    @Volatile
    private var running = false
    private var serverSocket: SSLServerSocket? = null
    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null

    // --- Giam sat vong accept (SUA VONG 5, 0.3.8) ---
    //
    // Ban cu: start() dat running=true roi sinh luong accept; socket duoc
    // bind TRONG luong accept va markListening() duoc goi ngay sau bind -
    // "dang chay" chi chung nhan bind, khong chung nhan vong lap song.
    // Tren may that (0.3.7): socket kernel van nghe (phu huynh noi TCP
    // duoc) nhung accept: 0 - vong accept chet/ket ma khong ai phat hien.
    // Nay: giu tham chieu luong accept + the he (generation), vong accept
    // tu dat "nhip tim" (accept co soTimeout nen thuc day dinh ky ke ca
    // khi khong co ket noi), mot luong watchdog kiem tra moi 5 giay va tu
    // khoi dong lai may chu khi AcceptWatchdog.shouldRestart noi can.

    private val stateLock = Any()
    private val generationCounter = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile
    private var acceptThread: Thread? = null

    @Volatile
    private var generationStartedMs: Long = 0

    @Volatile
    private var acceptHeartbeatMs: Long = 0

    @Volatile
    private var acceptLoopAlive: Boolean = false

    private var monitorThread: Thread? = null

    @Volatile
    private var autoSelfTestDone: Boolean = false

    /**
     * Boc MOT buoc khoi dong trong try/catch(Throwable) rieng (SUA VONG 6,
     * 0.3.9 - cung khuon voi AgentService.startupStep): ghi "Buoc <ten>:
     * OK/LOI <class>: <message>" vao nhat ky khoi dong va khong de ngoai le
     * thoat ra giet service. Tra ve true neu buoc thanh cong.
     */
    private fun startupStep(name: String, block: () -> Unit): Boolean {
        return try {
            block()
            LanStatus.recordStartupStep("Bước $name: OK")
            true
        } catch (t: Throwable) {
            LanStatus.recordStartupStep(
                "Bước $name: LỖI ${t.javaClass.simpleName}: ${t.message}"
            )
            false
        }
    }

    /**
     * Khoi dong may chu. [source] la nguon goi de ghi nhat ky (hien tai chi
     * co AgentService.onStartCommand - xem nhat ky khoi dong trong muc Chan
     * doan de biet start() da duoc goi bao nhieu lan, tu dau).
     * SUA VONG 6: tung buoc (nap khoa, tao luong accept, watchdog, NSD, theo
     * doi mang) duoc boc rieng bang startupStep - buoc nao nem ngoai le thi
     * lo ten trong nhat ky, may chu tiep tuc chay suy bien thay vi sap ca
     * tien trinh nhu o 0.3.8.
     */
    fun start(source: String = "AgentService") {
        synchronized(stateLock) {
            val callNo = LanStatus.noteStartCall()
            if (running) {
                LanStatus.recordStartupStep(
                    "start() #$callNo ($source): bo qua - dang chay roi"
                )
                return
            }
            running = true
            autoSelfTestDone = false
            LanStatus.recordStartupStep("start() #$callNo ($source)")
            // Truoc tien: dam bao khoa TLS phan mem san sang (lan chay dau
            // sau nang cap vong 3 se tu chuyen doi tu AndroidKeyStore cu -
            // xem LanCert.ensureSoftwareKey) va van tay moi nhat nam trong
            // ControlState.
            val keyOk = startupStep("nạp khóa TLS") {
                LanCert.ensureSoftwareKey(appContext)
                ControlState.setCertFingerprint(
                    appContext, LanCert.fingerprintSha256Hex(appContext)
                )
            }
            if (keyOk) {
                val fp = ControlState.certFingerprint(appContext) ?: "?"
                LanStatus.recordStartupStep(
                    "vân tay TLS ${fp.take(8)}…${fp.takeLast(4)}"
                )
            }
            startupStep("tạo luồng accept") { launchAcceptLoopLocked() }
            startupStep("khởi động watchdog") { startMonitorLocked() }
        }
        startupStep("quảng bá mDNS (NSD)") { registerNsd() }
        startupStep("theo dõi thay đổi mạng") { registerNetworkRefresh() }
    }

    fun stop() {
        synchronized(stateLock) {
            LanStatus.recordStartupStep("stop() duoc goi")
            running = false
            monitorThread?.interrupt()
            monitorThread = null
        }
        LanStatus.markStopped()
        networkCallback?.let { cb ->
            runCatching {
                (appContext.getSystemService(Context.CONNECTIVITY_SERVICE)
                    as android.net.ConnectivityManager).unregisterNetworkCallback(cb)
            }
        }
        networkCallback = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        registrationListener?.let { listener ->
            runCatching { nsdManager?.unregisterService(listener) }
        }
        registrationListener = null
    }

    /** Tao luong accept the he moi (goi khi start lan dau va khi watchdog khoi dong lai). */
    private fun launchAcceptLoopLocked() {
        val gen = generationCounter.incrementAndGet()
        generationStartedMs = System.currentTimeMillis()
        acceptHeartbeatMs = generationStartedMs
        acceptLoopAlive = false
        acceptThread = thread(name = "ogp-lan-accept", isDaemon = true) { acceptLoop(gen) }
        LanStatus.recordStartupStep("da tao luong accept (the he $gen)")
    }

    private fun startMonitorLocked() {
        if (monitorThread?.isAlive == true) return
        monitorThread = thread(name = "ogp-lan-watchdog", isDaemon = true) {
            while (running) {
                runCatching { Thread.sleep(WATCHDOG_TICK_MS) }
                if (!running) break
                runCatching { watchdogTick() }
                runCatching { selfTestTick() }
            }
        }
    }

    /**
     * Mot nhip watchdog: vong accept chet/ket trong khi may chu PHAI chay
     * -> dong socket cu, tao the he accept moi, dem so lan tu khoi dong lai.
     * Ca truong hop bind that bai (luong chet ngay, trang thai markFailed)
     * cung duoc thu lai o day - cong bi instance cu giu tam thoi se tu
     * khoi khi instance cu nha ra.
     */
    private fun watchdogTick() {
        val now = System.currentTimeMillis()
        val restart = AcceptWatchdog.shouldRestart(
            desiredRunning = running,
            acceptThreadAlive = acceptThread?.isAlive == true,
            loopEntered = acceptLoopAlive,
            generationStartedMs = generationStartedMs,
            lastHeartbeatMs = acceptHeartbeatMs,
            nowMs = now
        )
        if (!restart) return
        LanStatus.recordWatchdogRestart()
        LanStatus.recordStartupStep(
            "watchdog: vong accept chet/ket (nhip tim dung " +
                "${now - acceptHeartbeatMs} ms) -> khoi dong lai may chu"
        )
        LanStatus.recordStageNote(
            "watchdog", "vong accept chet/ket -> tu khoi dong lai may chu"
        )
        synchronized(stateLock) {
            if (!running) return
            runCatching { serverSocket?.close() }
            serverSocket = null
            launchAcceptLoopLocked()
        }
    }

    /** Tu kiem tra mot lan duy nhat sau khi vong accept bao song (LanSelfTest tu ghi ket qua). */
    private fun selfTestTick() {
        if (autoSelfTestDone || !acceptLoopAlive) return
        autoSelfTestDone = true
        LanStatus.recordStartupStep("tu kiem tra may chu: chay tu dong sau khoi dong")
        LanSelfTest.runAsync(appContext)
    }

    // --- Khoi dong ---

    private fun acceptLoop(gen: Int) {
        // SUA VONG 6: tao SSLContext la MOT BUOC RIENG co ten - ban cu gom
        // chung vao runCatching cua bind nen SSLContext sap thi bi bao cao
        // nham la "bind LOI", che mat nguyen nhan that (duong khoa phan mem
        // LanCert chay trong chinh buoc nay: nap file khoa/cert, dung
        // KeyManager, SSLContext.getInstance tren Conscrypt).
        val sslContext = try {
            LanCert.sslContext(appContext)
        } catch (t: Throwable) {
            LanStatus.markFailed("SSLContext: ${t.javaClass.simpleName}: ${t.message}")
            LanStatus.recordStartupStep(
                "Bước tạo SSLContext: LỖI ${t.javaClass.simpleName}: ${t.message}"
            )
            return
        }
        LanStatus.recordStartupStep("Bước tạo SSLContext: OK")
        val socket = runCatching {
            val factory = sslContext.serverSocketFactory
            // Tao socket CHUA bind de dat reuseAddress truoc (gium cong thoat
            // nhanh hon khi instance cu vua nha), roi moi bind + ghi dia chi
            // local THAT cua socket vao nhat ky/chan doan.
            (factory.createServerSocket() as SSLServerSocket).also { ss ->
                ss.reuseAddress = true
                ss.bind(
                    java.net.InetSocketAddress(InetAddress.getByName("0.0.0.0"), PORT),
                    ACCEPT_BACKLOG
                )
                if (gen == generationCounter.get()) serverSocket = ss
                // SUA TLS VONG 3 (0.3.6): BAT LAI TLS 1.3 + 1.2.
                // Vong 2 ghim 1.2 de loai bien so PSS nhung tren may that
                // bat tay VAN chet - Chan doan TLS cua 0.3.5 ghi lai loi
                // phia may chu "error:04000044:RSA routines:OPENSSL_
                // internal:internal error" (Conscrypt native_crypto.cc):
                // that bai nam o TANG UY QUYEN AndroidKeyStore khi
                // BoringSSL thuc thi thao tac khoa rieng, khong phai o
                // giao thuc. Vong 3 bo han AndroidKeyStore: khoa rieng
                // la khoa PHAN MEM (LanCert) nen ky PSS cho TLS 1.3 do
                // BoringSSL tu lam trong tien trinh - dung cau hinh da
                // PASS 8/8 o test tich hop vong 1. Phu huynh 0.4.3 ghim
                // client 1.2 nen thuong luong thuc te se la 1.2.
                val wanted = listOf("TLSv1.3", "TLSv1.2")
                val enabled = wanted.filter { it in ss.supportedProtocols }
                if (enabled.isNotEmpty()) {
                    ss.enabledProtocols = enabled.toTypedArray()
                }
                // SUA VONG 5: accept() phai thuc day dinh ky de vong lap co
                // "nhip tim" ke ca khi khong co ket noi nao - neu khong,
                // watchdog khong phan biet duoc "dang block khoe manh trong
                // accept()" voi "luong da chet/ket".
                ss.soTimeout = ACCEPT_TICK_MS
            }
        }.getOrElse { e ->
            // Bind that bai: ghi trang thai THAT de MainActivity bao "KHONG chay"
            // kem ly do, thay vi gia dinh may chu dang nghe. Watchdog se thu
            // bind lai sau han khoi dong (cong bi giu tam thoi se tu khoi).
            LanStatus.markFailed("${e.javaClass.simpleName}: ${e.message}")
            LanStatus.recordStartupStep(
                "Bước bind socket: LỖI (thế hệ $gen): ${e.javaClass.simpleName}: ${e.message}"
            )
            return
        }
        LanStatus.markBound(PORT, socket.localSocketAddress.toString())
        LanStatus.recordStartupStep(
            "bind xong (the he $gen): ${socket.localSocketAddress}"
        )
        try {
            while (running && gen == generationCounter.get()) {
                if (!acceptLoopAlive) {
                    // Latch "vong lap song that": CHI o day, trong chinh
                    // luong accept, trang thai "dang chay" moi duoc xac
                    // nhan (LanStatus.markAcceptLoopAlive) - khong con dat
                    // lac quan luc bind nhu ban cu.
                    acceptLoopAlive = true
                    acceptHeartbeatMs = System.currentTimeMillis()
                    LanStatus.markAcceptLoopAlive()
                    LanStatus.recordStartupStep(
                        "luong accept da vao vong lap (the he $gen)"
                    )
                }
                acceptHeartbeatMs = System.currentTimeMillis()
                // SUA VONG 4 (0.3.7): loi accept thoang qua duoc GHI chan
                // doan kem giai doan roi vong lap chay TIEP (ban cu
                // `?: break` giet vong lap vinh vien ma trang thai van bao
                // "dang chay"). Nay chi dung khi stop() dong socket, running
                // = false, hoac the he da bi watchdog thay moi.
                val client = try {
                    socket.accept()
                } catch (e: java.net.SocketTimeoutException) {
                    // Het han accept tick - day chinh la nhip tim dinh ky.
                    acceptHeartbeatMs = System.currentTimeMillis()
                    continue
                } catch (t: Throwable) {
                    // SUA VONG 7: bat ca Error (ban cu chi bat Exception) -
                    // mot Error thoang qua o accept() khong duoc giet vong
                    // lap lang le; ghi chan doan roi chay tiep (watchdog
                    // van la lop cuoi neu vong lap chet han).
                    if (!running || socket.isClosed) break
                    LanStatus.recordStageError("accept", t)
                    runCatching { Thread.sleep(50) } // tranh quay nhanh khi loi lien tuc
                    continue
                }
                LanStatus.recordAccepted()
                thread(name = "ogp-lan-conn", isDaemon = true) {
                    try {
                        handle(client)
                    } catch (t: Throwable) {
                        // SUA TLS VONG 2 (0.3.5): truoc day ngoai le o day bi
                        // runCatching NUOT MAT - ke ca loi bat tay TLS phia
                        // Conscrypt/keymaster lam chet phien (bat tay dien ra
                        // ngay tai lan doc dau tien trong handle()). Ghi lai vao
                        // LanStatus de muc "Chan doan TLS" tren MainActivity doc
                        // duoc thang tu anh chup man hinh may be.
                        // SUA VONG 7 (0.3.10): bat Throwable thay vi Exception -
                        // thu pham that tren may that la NoSuchMethodError (mot
                        // Error) trong HttpRequestReader: ban cu de no thoat ra
                        // ngoai luong -> handler mac dinh giet CA TIEN TRINH o
                        // moi ket noi (crash 0.3.9). Nay Error chi giet dung
                        // ket noi do va de lai ten trong chan doan.
                        LanStatus.recordConnectionError(t)
                    } finally {
                        // VONG 4: dong socket trong finally - ban cu dong sau
                        // catch nen Error (khong phai Exception) thoat ra se de
                        // socket treo, client phai cho toi timeout thay vi EOF.
                        runCatching { client.close() }
                    }
                }
            }
        } catch (t: Throwable) {
            // SUA VONG 5: ban cu chi bat Exception quanh tung thao tac - mot
            // Error (OutOfMemoryError, LinkageError...) thoat ra se giet
            // luong accept LANG LE, dung cai chet da thay tren may that.
            // Nay moi Throwable lam chet vong lap deu phai co dau vet.
            LanStatus.recordStageError("accept-loop", t)
            LanStatus.recordStartupStep(
                "vong accept CHET (the he $gen): ${t.javaClass.simpleName}: ${t.message}"
            )
        } finally {
            if (gen == generationCounter.get()) {
                acceptLoopAlive = false
                LanStatus.markAcceptLoopDead()
            }
            LanStatus.recordStartupStep(
                "vong accept ket thuc (the he $gen, running=$running)"
            )
            runCatching { socket.close() }
        }
    }

    private fun buildServiceInfo(): NsdServiceInfo = NsdServiceInfo().apply {
        serviceName = "OGPhone-" + ControlState.deviceId4(appContext)
        serviceType = SERVICE_TYPE
        port = PORT
        // SUA LOI GHEP NOI 0.3.3: NSD resolve tren Android rat hay tra dia chi IPv6
        // (link-local fe80::...) trong khi may chu chi bind IPv4 0.0.0.0 -> phu huynh
        // noi vao IPv6 la chet tai cho. Quang ba kem IPv4 THAT cua may trong TXT
        // record de phu huynh uu tien dial dung IPv4 nay. ip4 tinh LAI moi lan
        // build (moi lan quang ba lai sau khi mang thay doi deu tuoi).
        setAttribute("v", "1")
        LanStatus.currentIpv4()?.let { setAttribute("ip4", it) }
    }

    private fun registerNsd() {
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
        registrationListener = listener
        runCatching { nsdManager?.registerService(buildServiceInfo(), NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    /** Quang ba lai tu dau (huy dang ky cu, dang ky moi voi ip4 vua tinh lai). */
    private fun refreshNsd() {
        val mgr = nsdManager ?: run { registerNsd(); return }
        registrationListener?.let { old ->
            runCatching { mgr.unregisterService(old) }
        }
        registrationListener = null
        registerNsd()
    }

    /**
     * Mang thay doi (doi Wi-Fi / mat roi vao lai) -> quang ba lai de TXT ip4 khong
     * con tro vao dia chi cu da chet. Day la duong refresh duy nhat ngoai start().
     */
    private fun registerNetworkRefresh() {
        if (networkCallback != null) return
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE)
            as android.net.ConnectivityManager
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                if (running) refreshNsd()
            }

            override fun onLost(network: android.net.Network) {
                if (running) refreshNsd()
            }
        }
        networkCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    // --- Xu ly HTTP toi thieu (doc request bang HttpRequestReader san xuat) ---

    private fun handle(socket: java.net.Socket) {
        socket.soTimeout = 15_000
        // Dem "bat tay TLS xong" bang HandshakeCompletedListener: moc giua
        // accept va doc request ma chan doan cu khong thay duoc (vong 4).
        if (socket is javax.net.ssl.SSLSocket) {
            runCatching {
                socket.addHandshakeCompletedListener { LanStatus.recordHandshakeOk() }
            }
        }
        val input = BufferedInputStream(socket.getInputStream())
        // GIAI DOAN DOC: moi duong chet cua reader (EOF giua header/body,
        // header qua dai, request line hong, Content-Length lech) tra ve
        // Failed kem giai doan + so lieu - ghi chan doan roi moi dong ket
        // noi, khong con chet lang le nhu ban cu (tra null).
        val request = when (val r = HttpRequestReader.read(input)) {
            is HttpRequestReader.Result.Failed -> {
                LanStatus.recordStageNote(r.stage, r.detail)
                return
            }
            is HttpRequestReader.Result.Ok -> {
                LanStatus.recordRequestLine(r.request.requestLine)
                r.request
            }
        }
        // GIAI DOAN DINH TUYEN/XU LY: ngoai le (SQLite, JSON...) duoc ghi kem
        // giai doan; co gang tra 500 de client khong phai doan qua EOF.
        // SUA VONG 7: bat Throwable (ke ca Error) - dinh tuyen sap thi tra 500
        // + ghi chan doan, khong de thoat ra ngoai giet luong/tien trinh.
        val (code, payload) = try {
            route(request)
        } catch (t: Throwable) {
            LanStatus.recordStageError("xu-ly-request", t)
            errorJson(500, "internal")
        }
        val bodyBytes = payload.toString().toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code ${reasonText(code)}\r\n" +
            "Content-Type: application/json\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        // GIAI DOAN GHI RESPONSE: loi ghi (client da rut, RST...) cung phai
        // co ten trong chan doan thay vi bien mat o luong xu ly.
        try {
            val out = socket.getOutputStream()
            out.write(head.toByteArray(Charsets.UTF_8))
            out.write(bodyBytes)
            out.flush()
        } catch (t: Throwable) {
            // SUA VONG 7: bat Throwable nhu cac giai doan tren.
            LanStatus.recordStageError("ghi-response", t)
            return
        }
        // Dem request da phuc vu xong (bang chung bat tay + HTTP song) cho
        // muc Chan doan TLS - diem "thanh cong" bat duoc chac chan nhat.
        LanStatus.recordRequestServed()
    }

    private fun reasonText(code: Int): String = when (code) {
        200 -> "OK"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        500 -> "Internal Server Error"
        else -> "Error"
    }

    private fun errorJson(code: Int, message: String): Pair<Int, JSONObject> =
        code to JSONObject().put("error", message)

    // --- Dinh tuyen + xac thuc ---

    private fun route(request: HttpRequestReader.Request): Pair<Int, JSONObject> {
        if (request.path == "/pair") {
            if (request.method != "POST") return errorJson(405, "method")
            return handlePair(request)
        }
        if (request.path !in setOf("/status", "/report", "/command")) {
            return errorJson(404, "not_found")
        }
        val secret = ControlState.pairedSecretHex(appContext)
            ?: return errorJson(401, "not_paired")
        val timestamp = request.headers["x-ogp-timestamp"]?.toLongOrNull()
            ?: return errorJson(401, "missing_timestamp")
        val signature = request.headers["x-ogp-signature"]
            ?: return errorJson(401, "missing_signature")
        val nowSec = System.currentTimeMillis() / 1000
        if (!HmacAuth.verify(secret, timestamp, request.method, request.target, request.body, signature, nowSec)) {
            return errorJson(401, "bad_signature")
        }
        return when (request.path) {
            "/status" -> {
                if (request.method != "GET") return errorJson(405, "method")
                200 to buildStatus()
            }
            "/report" -> {
                if (request.method != "GET") return errorJson(405, "method")
                200 to buildReport(request.query["days"]?.toIntOrNull() ?: 7)
            }
            else -> { // /command
                if (request.method != "POST") return errorJson(405, "method")
                handleCommand(request)
            }
        }
    }

    // --- POST /pair: endpoint duy nhat chua can HMAC ---

    private fun handlePair(request: HttpRequestReader.Request): Pair<Int, JSONObject> {
        val json = runCatching { JSONObject(request.body) }.getOrNull()
            ?: return errorJson(400, "bad_json")
        val code = json.optString("code", "")
        val parentName = json.optString("parentName", "")
        val nowSec = System.currentTimeMillis() / 1000
        if (!ControlState.consumePairCode(appContext, code, nowSec)) {
            return errorJson(403, "bad_or_expired_code")
        }
        val secretBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val secretHex = HmacAuth.bytesToHex(secretBytes)
        ControlState.savePairing(appContext, secretHex, nowSec)
        val fingerprint = runCatching { LanCert.fingerprintSha256Hex(appContext) }.getOrDefault("")
        if (fingerprint.isNotEmpty()) ControlState.setCertFingerprint(appContext, fingerprint)
        db.addEvent(nowSec, "paired", parentName)
        return 200 to JSONObject()
            .put("secret", secretHex)
            .put("certFingerprint", fingerprint)
            .put("deviceName", deviceName())
    }

    private fun deviceName(): String =
        "${Build.MODEL ?: "Android"} (OGPhone-${ControlState.deviceId4(appContext)})"

    // --- GET /status ---

    private fun buildStatus(): JSONObject {
        val cal = Calendar.getInstance()
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
        val dayOfWeek = ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1
        val minuteOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val state = db.ensureDay(date)
        val policy = PolicyStore.load(appContext)
        val remaining = maxOf(
            0L,
            PolicyEngine.effectiveLimitSec(policy, state.extraMin) - state.usedTotalSec
        )
        // 0.3.21: tinh trang thai khoa SONG tu PolicyEngine (giong AgentService
        // va MainActivity), khong dung snapshot day_state.locked co the tre sau mo khoa PIN.
        val decision = PolicyEngine.finalDecision(
            PolicyEngine.evaluate(
                state.usedTotalSec, state.extraMin, policy, dayOfWeek, minuteOfDay
            ),
            ControlState.isManualLocked(appContext),
            ControlState.pauseUntilEpochSec(appContext),
            System.currentTimeMillis() / 1000
        )
        val locked = decision is LockDecision.Locked
        val reason = (decision as? LockDecision.Locked)?.reason?.name
        val fgPkg = PresenceState.diagForegroundPkg
        val fgLabel = fgPkg?.let { pkg ->
            runCatching {
                val pm = appContext.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            }.getOrDefault(pkg)
        }
        // Module 4: kem danh sach cua so cam hien tai (ten dai day du) de app phu
        // huynh hien thi + giu nguyen phan khong sua khi gui set_policy.
        val windowsJson = JSONArray()
        for (w in policy.windows) {
            windowsJson.put(
                JSONObject()
                    .put("dayOfWeek", w.dayOfWeek)
                    .put("startMin", w.startMin)
                    .put("endMin", w.endMin)
            )
        }
        return JSONObject()
            .put("usedSecToday", state.usedTotalSec)
            .put("remainingSec", remaining)
            .put("locked", locked)
            .put("lockReason", reason ?: JSONObject.NULL)
            .put("dailyLimitMin", policy.dailyLimitMin)
            .put("extraMinToday", state.extraMin)
            .put("pauseUntil", ControlState.pauseUntilEpochSec(appContext))
            .put("policyVersion", policy.version)
            .put("windows", windowsJson)
            .put("agentVersion", agentVersion(appContext))
            .put("foregroundPackage", fgPkg ?: JSONObject.NULL)
            .put("foregroundLabel", fgLabel ?: JSONObject.NULL)
            .put("foregroundCategory", PresenceState.diagCategory)
            .put("screenState", PresenceState.diagScreenState)
    }

    // --- GET /report?days=N ---

    private fun buildReport(days: Int): JSONObject {
        val n = days.coerceIn(1, 30)
        val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -(n - 1)) }
        val since = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
        val daily = JSONArray()
        for ((date, usedSec) in db.dailyTotals(since)) {
            daily.put(JSONObject().put("date", date).put("usedSec", usedSec))
        }
        val todayApps = JSONArray()
        val pm = appContext.packageManager
        for ((pkg, seconds) in db.usageForDate(todayString())) {
            // Module 4: kem ten app de phu huynh hien thi (khong phai nhin package);
            // doc loi (app da go / khong tim thay) thi label = package.
            val label = runCatching {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            }.getOrDefault(pkg)
            todayApps.put(
                JSONObject().put("package", pkg).put("label", label).put("seconds", seconds)
            )
        }
        val events = JSONArray()
        for (ev in db.recentEvents(50)) {
            events.put(
                JSONObject()
                    .put("ts", ev.tsEpochSec)
                    .put("type", ev.type)
                    .put("detail", ev.detail)
            )
        }
        return JSONObject()
            .put("daily", daily)
            .put("todayApps", todayApps)
            .put("events", events)
    }

    // --- POST /command ---

    private fun handleCommand(request: HttpRequestReader.Request): Pair<Int, JSONObject> {
        val json = runCatching { JSONObject(request.body) }.getOrNull()
            ?: return errorJson(400, "bad_json")
        val type = json.optString("type", "")
        val nowSec = System.currentTimeMillis() / 1000
        val date = todayString()
        when (type) {
            "lock_now" -> {
                ControlState.setManualLocked(appContext, true)
                db.setLocked(date, true, LockReason.MANUAL.name)
                LockEnforcer.enterLock(appContext, LockReason.MANUAL)
            }
            "unlock" -> {
                // SUA LOI 2026-11-21 (0.3.11): unlock la MO KHOA DUT DIEM - xoa ca
                // co khoa tay LAN moc tam dung cu. Ban cu chi xoa co tay: neu con
                // mot pause cu dang che thi sau khi pause het han, trang thai lai
                // duoc danh gia theo cac co con sot (chinh co che da lam khoa tay
                // "hoi sinh" luc 00:36 qua duong unlock PIN tren man hinh chan).
                // 0.3.13: unlock cung cong +15 phut nhu mo khoa PIN tai may
                // (PolicyEngine.UNLOCK_EXTRA_MIN - mot nguon duy nhat cho ca
                // hai duong; ban cu duong LAN khong cong gio nao, duong PIN
                // cong toi 60).
                db.addExtra(date, PolicyEngine.UNLOCK_EXTRA_MIN)
                ControlState.setManualLocked(appContext, false)
                ControlState.setPauseUntilEpochSec(appContext, 0L)
                exitLockIfDecisionUnlocked(date)
            }
            "add_time" -> {
                val minutes = json.optInt("minutes", 0)
                if (minutes <= 0) return errorJson(400, "bad_minutes")
                db.addExtra(date, minutes)
                // Mo khoa ngay neu sau cong gio quyet dinh cuoi cung da thanh Unlocked.
                exitLockIfDecisionUnlocked(date)
            }
            "pause_until" -> {
                val until = json.optLong("epochSec", 0L)
                if (until <= 0L) return errorJson(400, "bad_epochSec")
                ControlState.setPauseUntilEpochSec(appContext, until)
                exitLockIfDecisionUnlocked(date)
            }
            "set_policy" -> {
                val policyJson = json.optJSONObject("policy")
                    ?: return errorJson(400, "missing_policy")
                val parsed = parsePolicy(policyJson)
                    ?: return errorJson(400, "bad_policy")
                PolicyStore.save(appContext, parsed)
                // 0.3.13 (Minh chot): DAT LAI GIOI HAN THI XOA CONG THEM - con
                // so vua dat la han muc toi da cua ngay hom nay, phan cong
                // them tich luy truoc do bi thu hoi (extra ve 0). Ban cu giu
                // nguyen extra nen dat lai 60 van hien thi toi da 120. Neu so
                // da dung >= gioi han moi thi tick ke tiep khoa QUOTA ngay
                // (exitLockIfDecisionUnlocked ben duoi chi thoat khoa khi
                // quyet dinh cuoi cung that su la Unlocked).
                db.resetExtra(date)
                exitLockIfDecisionUnlocked(date)
            }
            else -> return errorJson(400, "unknown_type")
        }
        db.addEvent(nowSec, "command_received", type)
        val status = buildStatus()
        status.put("ack", true)
        return 200 to status
    }

    private fun parsePolicy(json: JSONObject): Policy? = runCatching {
        val limit = json.getInt("dailyLimitMin")
        val windowsJson = json.optJSONArray("windows") ?: JSONArray()
        val windows = mutableListOf<Window>()
        for (i in 0 until windowsJson.length()) {
            val w = windowsJson.getJSONObject(i)
            windows.add(Window(w.getInt("d"), w.getInt("s"), w.getInt("e")))
        }
        val current = PolicyStore.load(appContext)
        val version = if (json.has("version")) json.getLong("version") else current.version + 1
        Policy(limit, windows, version)
    }.getOrNull()

    /**
     * Neu quyet dinh khoa CUOI CUNG (engine + manual + pause) hien la Unlocked ma
     * trang thai dang khoa thi thoat khoa ngay trong handler (khong cho tick).
     * Nguoc lai (van phai khoa) giu nguyen; tick cua AgentService se hoa sau <= 15 giay.
     */
    private fun exitLockIfDecisionUnlocked(date: String) {
        val cal = Calendar.getInstance()
        val dayOfWeek = ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1
        val minuteOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val state = db.ensureDay(date)
        val policy = PolicyStore.load(appContext)
        val engineDecision = PolicyEngine.evaluate(
            state.usedTotalSec, state.extraMin, policy, dayOfWeek, minuteOfDay
        )
        val final = PolicyEngine.finalDecision(
            engineDecision,
            ControlState.isManualLocked(appContext),
            ControlState.pauseUntilEpochSec(appContext),
            System.currentTimeMillis() / 1000
        )
        if (final is LockDecision.Unlocked && LockEnforcer.isLocked) {
            db.setLocked(date, false, null)
            LockEnforcer.exitLock()
        }
    }

    private fun todayString(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Calendar.getInstance().time)

    companion object {
        const val PORT = 8471
        const val SERVICE_TYPE = "_ogphone._tcp."
        /** Chi la du phong khi khong doc duoc PackageInfo. Ban bao cao chinh
         *  lay tu versionName THAT cua goi dang cai (agentVersion(context))
         *  de khong bao gio lech voi APK da cai — loi 0.3.15: hang so cu
         *  dung yen o "0.3.14" khien app phu huynh hien sai phien ban agent
         *  du may be da cai ban 0.3.15 (Minh bao 2026-11-26). */
        const val AGENT_VERSION_FALLBACK = "0.3.21"

        /** Phien ban agent that theo goi dang cai tren may (PackageInfo). */
        fun agentVersion(context: Context): String = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: AGENT_VERSION_FALLBACK
        } catch (t: Throwable) {
            AGENT_VERSION_FALLBACK
        }

        /** Backlog cua server socket (như ban cu: 8). */
        private const val ACCEPT_BACKLOG = 8

        /** soTimeout cua accept(): vong accept thuc day moi 3 giay de cap nhat nhip tim. */
        private const val ACCEPT_TICK_MS = 3_000

        /** Chu ky kiem tra cua luong watchdog. */
        private const val WATCHDOG_TICK_MS = 5_000L
    }
}
