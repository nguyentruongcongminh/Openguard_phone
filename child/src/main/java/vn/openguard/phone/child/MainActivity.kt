package vn.openguard.phone.child

import android.app.Activity
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Module 1: man hinh checklist cap quyen (5 muc, trang thai doc that tu he thong).
 * Module 2: them the trang thai hom nay (F8) + muc "Chinh sach thu" cuc bo
 * (han muc ngay, 1 cua so cam, +15 phut) de nghiem thu truoc module ghep noi.
 */
class MainActivity : Activity() {

    private data class CheckItem(
        val statusView: TextView,
        val check: () -> Boolean
    )

    private val items = mutableListOf<CheckItem>()
    private lateinit var serviceStatus: TextView
    private lateinit var statusCard: TextView
    private lateinit var trackerDiagView: TextView
    private lateinit var windowsView: TextView
    private lateinit var limitInput: EditText
    private lateinit var pairingStatus: TextView
    private lateinit var lanStatusView: TextView
    private lateinit var tlsInfoView: TextView
    private lateinit var tlsDiagView: TextView
    private lateinit var startupLogView: TextView
    private lateinit var crashLogView: TextView
    private lateinit var pairCodeView: TextView
    private lateinit var pinStatus: TextView
    private val db by lazy { UsageDb(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // SUA VONG 6 (0.3.9): cai bo ghi crash som nhat trong activity
        // (OgApplication da cai tu attachBaseContext; day la lop phong thu).
        CrashLog.install(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        root.addView(TextView(this).apply {
            text = "OpenGuard Phone — Thiết lập quyền"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "Cấp đủ 5 quyền dưới đây một lần lúc cài đặt. " +
                "Trạng thái tự cập nhật khi quay lại màn hình này."
            setPadding(0, dp(6), 0, dp(8))
        })

        addItem(
            root,
            "1. Quản trị thiết bị (Device Admin) — để khóa màn hình khi hết giờ",
            { isAdminActive() }
        ) {
            val cn = ComponentName(this, AdminReceiver::class.java)
            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, cn)
                .putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "OpenGuard Phone cần quyền quản trị thiết bị để khóa màn hình khi hết giờ dùng."
                )
            startActivity(intent)
        }

        addItem(
            root,
            "2. Truy cập dữ liệu sử dụng (Usage Access) — để đếm giờ dùng theo ứng dụng",
            { hasUsageAccess() }
        ) {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }

        addItem(
            root,
            "3. Dịch vụ hỗ trợ (Accessibility) — để giữ màn hình chặn khi bị khóa",
            { isAccessibilityEnabled() }
        ) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        addItem(
            root,
            "4. Hiển thị trên cùng (Overlay) — để hiện màn hình chặn",
            { Settings.canDrawOverlays(this) }
        ) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        addItem(
            root,
            "5. Không tối ưu pin — để agent không bị hệ thống tắt ngầm",
            { isIgnoringBatteryOptimizations() }
        ) {
            openBatteryOptimizationSettings()
        }

        val serviceButton = Button(this).apply {
            text = "Khởi động dịch vụ agent"
            setOnClickListener {
                // SUA VONG 6: startForegroundService tren Android 12+ co the
                // nem ngoai le ngay tai day (ForegroundServiceStartNotAllowed
                // /SecurityException) - khong boc thi chinh MainActivity vang
                // theo ("nhan khoi dong agent, app vang ra"). Boc + bao loi
                // bang toast; loi phia trong service thi da co nhat ky buoc
                // khoi dong + CrashLog lo.
                val err = runCatching {
                    startForegroundService(Intent(this@MainActivity, AgentService::class.java))
                }.exceptionOrNull()
                if (err != null) {
                    toast("Không khởi động được agent: ${err.javaClass.simpleName}: ${err.message}")
                }
                refresh()
            }
        }
        root.addView(serviceButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(20) })

        serviceStatus = TextView(this).apply { setPadding(0, dp(6), 0, 0) }
        root.addView(serviceStatus)

        // --- Module 2: the trang thai hom nay (F8) ---
        root.addView(TextView(this).apply {
            text = "Trạng thái hôm nay"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(24), 0, 0)
        })
        statusCard = TextView(this).apply { setPadding(0, dp(4), 0, 0) }
        root.addView(statusCard)
        trackerDiagView = TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(8), 0, 0)
        }
        root.addView(trackerDiagView)

        // --- Module 2: chinh sach thu cuc bo (nghiem thu truoc module ghep noi) ---
        root.addView(TextView(this).apply {
            text = "Chính sách thử (trên máy này)"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(24), 0, 0)
        })
        root.addView(TextView(this).apply {
            text = "Hạn mức dùng mỗi ngày (phút):"
            setPadding(0, dp(6), 0, 0)
        })
        limitInput = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(PolicyStore.load(this@MainActivity).dailyLimitMin.toString())
        }
        root.addView(limitInput)
        root.addView(Button(this).apply {
            text = "Lưu hạn mức"
            setOnClickListener { saveLimit() }
        })

        windowsView = TextView(this).apply { setPadding(0, dp(10), 0, 0) }
        root.addView(windowsView)

        root.addView(TextView(this).apply {
            text = "Thêm cửa sổ cấm — nhập thứ theo quy ước 1=Thứ 2, 2=Thứ 3, …, 7=Chủ nhật; " +
                "giờ bắt đầu và kết thúc dạng HH:mm (kết thúc nhỏ hơn bắt đầu = cửa sổ qua đêm):"
            setPadding(0, dp(6), 0, 0)
        })
        val dowInput = EditText(this).apply {
            hint = "Thứ (1-7)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val startInput = EditText(this).apply { hint = "Bắt đầu (HH:mm)" }
        val endInput = EditText(this).apply { hint = "Kết thúc (HH:mm)" }
        root.addView(dowInput)
        root.addView(startInput)
        root.addView(endInput)
        root.addView(Button(this).apply {
            text = "Thêm cửa sổ cấm"
            setOnClickListener {
                addWindow(dowInput.text.toString(), startInput.text.toString(), endInput.text.toString())
            }
        })
        root.addView(Button(this).apply {
            text = "Xóa cửa sổ cấm cuối"
            setOnClickListener { removeLastWindow() }
        })
        root.addView(Button(this).apply {
            text = "+15 phút hôm nay"
            setOnClickListener {
                db.addExtra(todayString(), 15)
                toast("Đã cộng 15 phút cho hôm nay")
                refresh()
            }
        })

        // --- Module 3: ghep noi app phu huynh bang ma 6 so (han 10 phut, dung mot lan) ---
        root.addView(TextView(this).apply {
            text = "Ghép nối app phụ huynh"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(24), 0, 0)
        })
        pairingStatus = TextView(this).apply { setPadding(0, dp(4), 0, 0) }
        root.addView(pairingStatus)
        // Trang thai THAT cua may chu LAN (LanServer ghi vao LanStatus khi bind
        // xong/that bai) - de phu huynh tu chan doan khi ghep noi that bai.
        lanStatusView = TextView(this).apply { setPadding(0, dp(2), 0, 0) }
        root.addView(lanStatusView)
        // SUA TLS VONG 2 (0.3.5): ban dac ta khoa TLS dang dung + chan doan bat
        // tay PHIA MAY CHU (LanStatus ghi tu LanServer) - mot anh chup man hinh
        // may be la doc duoc ngoai le that, khong phai doan qua "connection
        // closed" o phia phu huynh nua.
        tlsInfoView = TextView(this).apply { setPadding(0, dp(2), 0, 0) }
        root.addView(tlsInfoView)
        tlsDiagView = TextView(this).apply { setPadding(0, dp(2), 0, 0) }
        root.addView(tlsDiagView)
        // SUA VONG 5 (0.3.8): nhat ky khoi dong theo buoc cua may chu LAN
        // (LanStatus.startupSteps) - may chu da di den buoc nao, watchdog
        // da tu khoi dong lai may lan, doc thang tu mot anh chup man hinh.
        startupLogView = TextView(this).apply { setPadding(0, dp(2), 0, 0) }
        root.addView(startupLogView)
        // SUA VONG 6 (0.3.9): ban ghi CRASH gan nhat doc tu dia (CrashLog) -
        // crash lam chet tien trinh o cac vong truoc xoa sach moi chan doan
        // trong RAM; ban ghi nay song sot qua cai chet do nen mo lai app la
        // doc duoc ten crash that (class + message + stack rut gon).
        crashLogView = TextView(this).apply { setPadding(0, dp(2), 0, 0) }
        root.addView(crashLogView)
        root.addView(Button(this).apply {
            text = "Xóa bản ghi crash"
            setOnClickListener {
                CrashLog.clear(this@MainActivity)
                toast("Đã xóa bản ghi crash")
                refresh()
            }
        })
        pairCodeView = TextView(this).apply {
            textSize = 32f
            setTypeface(typeface, Typeface.BOLD)
            gravity = android.view.Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(pairCodeView)
        root.addView(Button(this).apply {
            text = "Tạo mã ghép nối"
            setOnClickListener {
                ControlState.newPairCode(this@MainActivity, System.currentTimeMillis() / 1000)
                toast("Đã tạo mã ghép nối — nhập mã này trong app phụ huynh trong 10 phút")
                refresh()
            }
        })
        root.addView(Button(this).apply {
            text = "Hủy ghép nối"
            setOnClickListener {
                ControlState.clearPairing(this@MainActivity)
                toast("Đã hủy ghép nối — app phụ huynh không còn điều khiển được máy này")
                refresh()
            }
        })
        // SUA VONG 5 (0.3.8): tu kiem tra may chu theo yeu cau - app tu noi
        // TLS vao chinh may chu cua minh qua 127.0.0.1 va qua IP Wi-Fi,
        // ket qua hien trong muc Chan doan TLS sau vai giay.
        root.addView(Button(this).apply {
            text = "Tự kiểm tra máy chủ"
            setOnClickListener {
                toast("Đang tự kiểm tra máy chủ (loopback + IP Wi-Fi)…")
                LanSelfTest.runAsync(this@MainActivity)
                android.os.Handler(android.os.Looper.getMainLooper())
                    .postDelayed({ refresh() }, 6_000)
            }
        })

        // --- PIN phu huynh: cua thoat ngay tren man hinh chan (sua loi lockout) ---
        root.addView(TextView(this).apply {
            text = "PIN phụ huynh"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(24), 0, 0)
        })
        pinStatus = TextView(this).apply { setPadding(0, dp(4), 0, 0) }
        root.addView(pinStatus)
        val pinInput = EditText(this).apply {
            hint = "PIN (ít nhất 4 số)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        root.addView(pinInput)
        root.addView(Button(this).apply {
            text = "Đặt / đổi PIN"
            setOnClickListener {
                val pin = pinInput.text.toString().trim()
                if (pin.length < 4) {
                    toast("PIN phải có ít nhất 4 số")
                } else {
                    ControlState.setParentPin(this@MainActivity, pin)
                    pinInput.text.clear()
                    toast("Đã lưu PIN phụ huynh (chỉ lưu dạng băm, không lưu PIN gốc)")
                    refresh()
                }
            }
        })

        setContentView(ScrollView(this).apply { addView(root) })
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        runCatching { db.close() }
        super.onDestroy()
    }

    private fun addItem(
        parent: LinearLayout,
        title: String,
        check: () -> Boolean,
        openSettings: () -> Unit
    ) {
        parent.addView(TextView(this).apply {
            text = title
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(14), 0, 0)
        })
        val statusView = TextView(this)
        parent.addView(statusView)
        parent.addView(Button(this).apply {
            text = "Mở cài đặt"
            setOnClickListener { openSettings() }
        })
        items.add(CheckItem(statusView, check))
    }

    private fun refresh() {
        for (item in items) {
            val granted = runCatching { item.check() }.getOrDefault(false)
            item.statusView.text = if (granted) "✓ Đã cấp" else "✗ Chưa cấp"
        }
        if (::serviceStatus.isInitialized) {
            serviceStatus.text = "Dịch vụ agent: " +
                if (AgentService.isRunning) "đang chạy" else "chưa chạy"
        }
        if (::statusCard.isInitialized) {
            val policy = PolicyStore.load(this)
            val state = db.ensureDay(todayString())
            val usedMin = (state.usedTotalSec / 60).toInt()
            val remainingMin = maxOf(0, policy.dailyLimitMin + state.extraMin - usedMin)
            // 0.3.14: trang thai tinh tu QUYET DINH SONG (giong het tick cua
            // AgentService: evaluate + finalDecision voi co tay/tam dung tai
            // thoi diem hien thi) thay vi doc snapshot day_state.locked -
            // snapshot chi ghi khi trang thai DOI va ban cu anh xa moi ly do
            // khong phai WINDOW thanh "da het gio": khoa TAY bi dan nhan het
            // gio (anh thuc dia 12:18: con lai 193 phut ma ghi het gio).
            val cal = Calendar.getInstance()
            val dayOfWeek = ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1 // Mon=1..Sun=7
            val minuteOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            val statusText = PolicyEngine.statusText(
                PolicyEngine.finalDecision(
                    PolicyEngine.evaluate(
                        state.usedTotalSec, state.extraMin, policy, dayOfWeek, minuteOfDay
                    ),
                    ControlState.isManualLocked(this),
                    ControlState.pauseUntilEpochSec(this),
                    System.currentTimeMillis() / 1000
                )
            )
            val usedText = if (usedMin == 0 && state.usedTotalSec > 0) {
                "${state.usedTotalSec} giây"
            } else if (state.usedTotalSec % 60 > 0) {
                "$usedMin phút ${state.usedTotalSec % 60} giây"
            } else {
                "$usedMin phút"
            }
            statusCard.text = "Hôm nay đã dùng $usedText · Còn lại $remainingMin phút · " +
                "Trạng thái: $statusText\n" +
                "Giới hạn hôm nay: ${policy.dailyLimitMin + state.extraMin} phút " +
                "= ${policy.dailyLimitMin} gốc + ${state.extraMin} cộng thêm"
        }
        if (::trackerDiagView.isInitialized) {
            val fgPkg = PresenceState.diagForegroundPkg
            val fgText = if (fgPkg == null) {
                "(chưa ghi nhận)"
            } else {
                val label = runCatching {
                    packageManager.getApplicationLabel(
                        packageManager.getApplicationInfo(fgPkg, 0)
                    ).toString()
                }.getOrDefault(fgPkg)
                "$label ($fgPkg)"
            }
            val a11yText = if (PresenceState.serviceConnected) "đã kết nối" else "CHƯA kết nối"
            val recText = PresenceState.diagLastRecovery?.let { "\nPhục hồi gần nhất: $it" } ?: ""
            val tickText = if (PresenceState.diagLastTickMs > 0L) {
                SimpleDateFormat("HH:mm:ss", Locale.US)
                    .format(java.util.Date(PresenceState.diagLastTickMs))
            } else "chưa chạy"
            val apps = db.usageForDate(todayString()).take(5)
            val appsText = if (apps.isEmpty()) {
                "\nỨng dụng hôm nay: (chưa có)"
            } else {
                "\nỨng dụng hôm nay:\n" + apps.joinToString("\n") { (pkg, sec) ->
                    val label = runCatching {
                        packageManager.getApplicationLabel(
                            packageManager.getApplicationInfo(pkg, 0)
                        ).toString()
                    }.getOrDefault(pkg)
                    val m = sec / 60
                    val s = sec % 60
                    val dur = if (m > 0) "${m}p ${s}s" else "${s}s"
                    "• $label: $dur"
                }
            }
            trackerDiagView.text = "Chẩn đoán đếm giờ (tick $tickText):\n" +
                "• Đang theo dõi: $fgText\n" +
                "• Phân loại: ${PresenceState.diagCategory} · Nguồn: ${PresenceState.diagSource}\n" +
                "• Màn hình: ${PresenceState.diagScreenState} · Trợ năng: $a11yText" +
                "$recText$appsText"
        }
        if (::windowsView.isInitialized) {
            val policy = PolicyStore.load(this)
            windowsView.text = if (policy.windows.isEmpty()) {
                "Cửa sổ cấm: chưa có"
            } else {
                "Cửa sổ cấm hiện tại:\n" + policy.windows.joinToString("\n") { w ->
                    "• ${dayName(w.dayOfWeek)} ${fmtMin(w.startMin)} – ${fmtMin(w.endMin)}"
                }
            }
        }
        if (::pairingStatus.isInitialized) {
            val nowSec = System.currentTimeMillis() / 1000
            val paired = ControlState.isPaired(this)
            val pairedText = if (paired) {
                val at = ControlState.pairedAtEpochSec(this)
                val atText = if (at > 0) SimpleDateFormat("dd/MM HH:mm", Locale.US)
                    .format(java.util.Date(at * 1000)) else "?"
                "Đã ghép nối (lúc $atText)"
            } else {
                "Chưa ghép nối"
            }
            val fp = ControlState.certFingerprint(this)
            val fpText = if (fp != null) {
                "\nVân tay chứng chỉ: ${fp.take(16)}…${fp.takeLast(8)}"
            } else ""
            pairingStatus.text = "$pairedText · Mã máy: OGPhone-${ControlState.deviceId4(this)}$fpText"

            if (::lanStatusView.isInitialized) {
                lanStatusView.text = if (LanStatus.listening) {
                    // VONG 5: listening chi dung khi vong accept da vao vong
                    // lap that; hien dia chi local THAT cua socket neu co.
                    val where = LanStatus.boundLocalAddress
                        ?: "${LanStatus.currentIpv4() ?: "?"}:${LanStatus.boundPort}"
                    "Máy chủ LAN: đang chạy · $where"
                } else {
                    val err = LanStatus.lastError
                    "Máy chủ LAN: KHÔNG chạy" + if (err != null) " ($err)" else ""
                }
            }

            if (::tlsInfoView.isInitialized) {
                // Vong 3: khoa TLS la khoa PHAN MEM (bo AndroidKeyStore) -
                // hien nguon khoa (marker chuyen doi) thay cho ban dac ta Keystore cu.
                val source = ControlState.tlsKeySource(this) ?: "keystore-cu (chưa chuyển đổi)"
                val fpShort = if (fp != null && fp.length >= 16) {
                    "${fp.take(8)}…${fp.takeLast(8)}"
                } else {
                    fp ?: "(chưa có)"
                }
                tlsInfoView.text = "Khóa TLS: $source · vân tay: $fpShort"
            }

            if (::tlsDiagView.isInitialized) {
                // Vong 4 (0.3.7): chan doan TOAN VONG DOI ket noi - accept ->
                // bat tay xong -> request gan nhat -> phuc vu xong, cong loi o
                // MOI giai doan (nhan [giai doan] o dau moi muc loi). Mot anh
                // chup la biet ket noi chet o moc nao.
                // Vong 5 (0.3.8): them so lan watchdog tu khoi dong lai va
                // ket qua TU KIEM TRA (loopback / IP Wi-Fi) - phan dinh loi
                // nam o tien trinh, o giao dien mang cua may, hay o router.
                val counts = "accept: ${LanStatus.acceptedCount} · bắt tay xong: ${LanStatus.handshakeOkCount}" +
                    " · lỗi/chết kết nối: ${LanStatus.connectionErrorCount} lần" +
                    " · đã phục vụ: ${LanStatus.requestsServed} request"
                val wd = if (LanStatus.watchdogRestarts > 0) {
                    "\nWatchdog: đã tự khởi động lại máy chủ ${LanStatus.watchdogRestarts} lần"
                } else ""
                val selfTest = LanStatus.selfTestText()?.let { "\nTự kiểm tra: $it" } ?: ""
                val lastLine = LanStatus.lastRequestLine?.let { "\nRequest gần nhất: $it" } ?: ""
                val errors = LanStatus.recentTlsErrors()
                tlsDiagView.text = if (errors.isEmpty()) {
                    "Chẩn đoán TLS: chưa ghi nhận lỗi nào · $counts$wd$selfTest$lastLine"
                } else {
                    val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
                    "Chẩn đoán TLS: $counts$wd$selfTest$lastLine\n" + errors.joinToString("\n") { err ->
                        "• ${timeFmt.format(java.util.Date(err.atEpochMs))} ${err.description}"
                    }
                }
            }

            if (::startupLogView.isInitialized) {
                // VONG 5: nhat ky khoi dong theo buoc (moi nhat o tren) -
                // start() goi may lan/tu dau, nap khoa, bind o dia chi nao,
                // vong accept da vao chua, watchdog da can thiep chua.
                val steps = LanStatus.startupSteps()
                startupLogView.text = if (steps.isEmpty()) {
                    "Nhật ký khởi động máy chủ: (chưa có — máy chủ chưa từng start)"
                } else {
                    val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
                    "Nhật ký khởi động máy chủ:\n" + steps.joinToString("\n") { s ->
                        "• ${timeFmt.format(java.util.Date(s.atEpochMs))} ${s.text}"
                    }
                }
            }

            if (::crashLogView.isInitialized) {
                // VONG 6: crash gan nhat (doc tu dia - song sot qua lan sap
                // tien trinh truoc). Rong nghia la chua tung ghi nhan crash
                // nao ke tu khi cai ban 0.3.9.
                val crash = CrashLog.lastCrashText(this)
                crashLogView.text = if (crash == null) {
                    "Crash gần nhất: (chưa ghi nhận crash nào)"
                } else {
                    "Crash gần nhất:\n$crash"
                }
            }

            val code = ControlState.currentPairCode(this)
            val expiry = ControlState.pairCodeExpiryEpochSec(this)
            if (::pairCodeView.isInitialized) {
                pairCodeView.text = when {
                    code != null && expiry > nowSec -> {
                        val expText = SimpleDateFormat("HH:mm", Locale.US)
                            .format(java.util.Date(expiry * 1000))
                        "$code\n(hết hạn lúc $expText)"
                    }
                    code != null -> {
                        ControlState.clearPairCode(this)
                        ""
                    }
                    else -> ""
                }
                pairCodeView.textSize = if (pairCodeView.text.isEmpty()) 32f else 26f
            }
        }
        if (::pinStatus.isInitialized) {
            pinStatus.text = if (ControlState.hasParentPin(this)) {
                "Đã đặt PIN — trên màn hình chặn, bấm \"Phụ huynh mở khóa\" và nhập PIN để mở khóa khẩn cấp +${PolicyEngine.UNLOCK_EXTRA_MIN} phút."
            } else {
                "Chưa đặt PIN — màn hình chặn vẫn mở khóa khẩn cấp được bằng cách giữ 5 giây trên tiêu đề, " +
                    "nhưng nên đặt PIN để bé không tự mở được."
            }
        }
    }

    // --- Chinh sach thu (module 2) ---

    private fun saveLimit() {
        val value = limitInput.text.toString().trim().toIntOrNull()
        if (value == null || value < 0) {
            toast("Hạn mức không hợp lệ")
            return
        }
        val current = PolicyStore.load(this)
        PolicyStore.save(this, current.copy(dailyLimitMin = value, version = current.version + 1))
        toast("Đã lưu hạn mức $value phút/ngày")
        refresh()
    }

    private fun addWindow(dowText: String, startText: String, endText: String) {
        val dow = dowText.trim().toIntOrNull()
        val start = parseHhMm(startText)
        val end = parseHhMm(endText)
        if (dow == null || dow !in 1..7 || start == null || end == null || start == end) {
            toast("Cửa sổ không hợp lệ — kiểm tra thứ (1-7) và giờ HH:mm")
            return
        }
        val current = PolicyStore.load(this)
        PolicyStore.save(
            this,
            current.copy(
                windows = current.windows + Window(dow, start, end),
                version = current.version + 1
            )
        )
        toast("Đã thêm cửa sổ cấm")
        refresh()
    }

    private fun removeLastWindow() {
        val current = PolicyStore.load(this)
        if (current.windows.isEmpty()) {
            toast("Chưa có cửa sổ nào để xóa")
            return
        }
        PolicyStore.save(
            this,
            current.copy(windows = current.windows.dropLast(1), version = current.version + 1)
        )
        toast("Đã xóa cửa sổ cấm cuối")
        refresh()
    }

    private fun parseHhMm(text: String): Int? {
        val parts = text.trim().split(":")
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }

    private fun fmtMin(minuteOfDay: Int): String = "%02d:%02d".format(minuteOfDay / 60, minuteOfDay % 60)

    private fun dayName(dayOfWeek: Int): String = when (dayOfWeek) {
        1 -> "Thứ 2"
        2 -> "Thứ 3"
        3 -> "Thứ 4"
        4 -> "Thứ 5"
        5 -> "Thứ 6"
        6 -> "Thứ 7"
        7 -> "Chủ nhật"
        else -> "Thứ ?"
    }

    private fun todayString(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Calendar.getInstance().time)

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    // --- Kiem tra trang thai that cua tung quyen ---

    private fun isAdminActive(): Boolean {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isAdminActive(ComponentName(this, AdminReceiver::class.java))
    }

    private fun hasUsageAccess(): Boolean {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            packageName
        )
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expected = ComponentName(this, BlockAccessibilityService::class.java)
            .flattenToString()
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun openBatteryOptimizationSettings() {
        // Intent truc tiep ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS chi chay khi app
        // giu quyen REQUEST_IGNORE_BATTERY_OPTIMIZATIONS (khong nam trong danh sach 7 quyen
        // da duyet) -> thu truoc, loi thi lui ve man hinh danh sach toi uu pin.
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
