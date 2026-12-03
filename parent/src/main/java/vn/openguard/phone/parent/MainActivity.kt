package vn.openguard.phone.parent

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Module 4: app phu huynh (kien truc v0.2 muc 2) - tim may be qua NSD, ghep noi
 * bang ma 6 so + ghim van tay chung chi, xem trang thai/bao cao va ra lenh ky HMAC
 * (khoa ngay / mo khoa / +15 phut / tam dung / dat chinh sach). Moi thao tac mang
 * chay o thread nen; trang thai gan nhat duoc luu de hien thi khi ngoai tuyen.
 */
class MainActivity : Activity() {

    private data class Win(val d: Int, val s: Int, val e: Int)

    private lateinit var session: Session
    private lateinit var finder: DeviceFinder

    private lateinit var pairStateView: TextView
    private lateinit var findStatusView: TextView
    private lateinit var deviceListLayout: LinearLayout
    private lateinit var selectedView: TextView
    private lateinit var codeInput: EditText
    private lateinit var pairButton: Button
    private lateinit var pairDetailView: TextView
    private lateinit var unpairButton: Button

    private lateinit var statusView: TextView
    private lateinit var limitInput: EditText
    private lateinit var bedtimeCheck: CheckBox
    private lateinit var bedStartInput: EditText
    private lateinit var bedEndInput: EditText
    private lateinit var reportView: TextView

    @Volatile
    private var selectedService: String? = null

    @Volatile
    private var lastStatusJson: JSONObject? = null

    @Volatile
    private var lastWindows: List<Win> = emptyList()

    private var policyPrefilled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = Session(this)
        finder = DeviceFinder(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        root.addView(TextView(this).apply {
            text = "OpenGuard Phone — Phụ huynh"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "Điều khiển máy của bé trong cùng mạng Wi-Fi nhà. " +
                "Mở app bé, bấm \"Tạo mã ghép nối\" rồi ghép nối một lần tại đây."
            setPadding(0, dp(6), 0, dp(4))
        })

        // --- Ghep noi ---
        root.addView(sectionTitle("Ghép nối"))
        pairStateView = TextView(this)
        root.addView(pairStateView)
        val findButton = Button(this).apply { text = "Tìm máy bé" }
        root.addView(findButton)
        findStatusView = TextView(this)
        root.addView(findStatusView)
        deviceListLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(deviceListLayout)
        selectedView = TextView(this)
        root.addView(selectedView)
        codeInput = EditText(this).apply {
            hint = "Mã 6 số trên màn hình máy bé"
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(6))
        }
        root.addView(codeInput)
        pairButton = Button(this).apply {
            text = "Ghép nối"
            isEnabled = false
        }
        root.addView(pairButton)
        // Chi tiet ky thuat khi ghep noi that bai (dia chi nao, loi gi) - chu nho,
        // de lan thu sau TU NOI RA nguyen nhan thay vi "connection error" chung chung.
        pairDetailView = TextView(this).apply {
            textSize = 12f
            setPadding(0, dp(2), 0, 0)
        }
        root.addView(pairDetailView)
        unpairButton = Button(this).apply { text = "Hủy ghép nối" }
        root.addView(unpairButton)

        // --- Trang thai ---
        root.addView(sectionTitle("Trạng thái máy bé"))
        statusView = TextView(this).apply { text = "Chưa có số liệu." }
        root.addView(statusView)
        root.addView(Button(this).apply {
            text = "Làm mới trạng thái"
            setOnClickListener { refreshStatus() }
        })

        // --- Lenh ---
        root.addView(sectionTitle("Điều khiển"))
        root.addView(Button(this).apply {
            text = "Khóa ngay"
            setOnClickListener {
                runCommand(JSONObject().put("type", "lock_now"), "Đã khóa máy bé")
            }
        })
        root.addView(Button(this).apply {
            text = "Mở khóa"
            setOnClickListener {
                runCommand(JSONObject().put("type", "unlock"), "Đã mở khóa")
            }
        })
        root.addView(Button(this).apply {
            text = "+15 phút hôm nay"
            setOnClickListener {
                runCommand(
                    JSONObject().put("type", "add_time").put("minutes", 15),
                    "Đã cộng 15 phút"
                )
            }
        })
        root.addView(Button(this).apply {
            text = "Tạm dừng quản lý 30 phút"
            setOnClickListener {
                val until = PauseCalc.plusMinutes(System.currentTimeMillis() / 1000, 30)
                runCommand(pauseBody(until), "Đã tạm dừng 30 phút")
            }
        })
        root.addView(Button(this).apply {
            text = "Tạm dừng quản lý 1 giờ"
            setOnClickListener {
                val until = PauseCalc.plusMinutes(System.currentTimeMillis() / 1000, 60)
                runCommand(pauseBody(until), "Đã tạm dừng 1 giờ")
            }
        })
        root.addView(Button(this).apply {
            text = "Tạm dừng quản lý đến 21:00 hôm nay"
            setOnClickListener {
                val until = PauseCalc.untilToday2100(System.currentTimeMillis() / 1000)
                if (until == null) {
                    toast("Đã quá 21:00 — tạm dừng đến 21:00 không còn tác dụng hôm nay")
                } else {
                    runCommand(pauseBody(until), "Đã tạm dừng đến 21:00")
                }
            }
        })

        // --- Chinh sach ---
        root.addView(sectionTitle("Hạn mức + giờ đi ngủ"))
        limitInput = EditText(this).apply {
            hint = "Hạn mức mỗi ngày (phút)"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        root.addView(limitInput)
        bedtimeCheck = CheckBox(this).apply { text = "Áp dụng giờ đi ngủ cho cả tuần" }
        root.addView(bedtimeCheck)
        bedStartInput = EditText(this).apply {
            hint = "Giờ bắt đầu đi ngủ (vd 21:00)"
            inputType = InputType.TYPE_CLASS_DATETIME
        }
        root.addView(bedStartInput)
        bedEndInput = EditText(this).apply {
            hint = "Giờ kết thúc (vd 06:00)"
            inputType = InputType.TYPE_CLASS_DATETIME
        }
        root.addView(bedEndInput)
        root.addView(Button(this).apply {
            text = "Lưu hạn mức + giờ đi ngủ"
            setOnClickListener { savePolicy() }
        })

        // --- Bao cao ---
        root.addView(sectionTitle("Báo cáo"))
        root.addView(Button(this).apply {
            text = "Xem báo cáo 7 ngày"
            setOnClickListener { loadReport() }
        })
        reportView = TextView(this)
        root.addView(reportView)

        setContentView(ScrollView(this).apply { addView(root) })

        findButton.setOnClickListener { findDevices(findButton) }
        pairButton.setOnClickListener { doPair() }
        unpairButton.setOnClickListener {
            ParentStore.clearPairing(this)
            session.forgetEndpoint()
            lastStatusJson = null
            lastWindows = emptyList()
            policyPrefilled = false
            updatePairState()
            statusView.text = "Đã hủy ghép nối."
            toast("Đã hủy ghép nối phía phụ huynh")
        }

        updatePairState()
        showCachedStatus()
        if (ParentStore.isPaired(this)) refreshStatus()
    }

    // --- Ghep noi ---

    private fun updatePairState() {
        val name = ParentStore.deviceName(this)
        pairStateView.text = if (ParentStore.isPaired(this)) {
            "Đã ghép nối: ${name ?: "?"}"
        } else {
            "Chưa ghép nối — tìm máy bé rồi nhập mã 6 số."
        }
        unpairButton.visibility = if (ParentStore.isPaired(this)) View.VISIBLE else View.GONE
    }

    private fun findDevices(button: Button) {
        button.isEnabled = false
        findStatusView.text = "Đang tìm trong mạng Wi-Fi…"
        thread {
            val names = runCatching { finder.listServiceNames(5_000) }.getOrDefault(emptyList())
            runOnUiThread {
                button.isEnabled = true
                deviceListLayout.removeAllViews()
                if (names.isEmpty()) {
                    findStatusView.text =
                        "Không thấy máy bé — kiểm tra hai máy cùng Wi-Fi và agent đang chạy."
                } else {
                    findStatusView.text = "Thấy ${names.size} máy — chạm để chọn:"
                    for (name in names) {
                        deviceListLayout.addView(Button(this).apply {
                            text = name
                            setOnClickListener {
                                selectedService = name
                                selectedView.text =
                                    "Máy đã chọn: $name — nhập mã 6 số rồi bấm Ghép nối."
                                pairButton.isEnabled = true
                            }
                        })
                    }
                }
            }
        }
    }

    private fun doPair() {
        val service = selectedService
        if (service == null) {
            toast("Hãy tìm và chọn máy bé trước")
            return
        }
        val code = codeInput.text.toString().trim()
        if (code.length != 6 || !code.all { it.isDigit() }) {
            toast("Mã ghép nối phải đúng 6 số")
            return
        }
        pairButton.isEnabled = false
        pairDetailView.text = ""
        thread {
            val result = session.pair(service, code)
            runOnUiThread {
                pairButton.isEnabled = true
                when (result) {
                    is Session.PairResult.Success -> {
                        pairDetailView.text = ""
                        toast("Đã ghép nối: ${result.deviceName}")
                        updatePairState()
                        refreshStatus()
                    }
                    Session.PairResult.FingerprintMismatch ->
                        toastLong("Vân tay chứng chỉ không khớp — ĐÃ HỦY ghép nối vì an toàn")
                    Session.PairResult.NotFound ->
                        toast("Không tìm thấy máy vừa chọn — tìm lại rồi thử")
                    is Session.PairResult.HttpError ->
                        if (result.code == 403) {
                            toast("Mã sai hoặc đã hết hạn — tạo mã mới trên máy bé")
                        } else {
                            toast("Máy bé trả lỗi HTTP ${result.code}")
                        }
                    is Session.PairResult.NetworkError -> {
                        toast("Không ghép nối được — xem chi tiết ngay bên dưới")
                        pairDetailView.text =
                            "Không nối được tới máy bé. Đã thử:\n" +
                                (result.message ?: "?")
                    }
                }
            }
        }
    }

    // --- Trang thai ---

    private fun refreshStatus() {
        thread {
            try {
                val json = session.getStatus()
                runOnUiThread { renderStatus(json, offline = false) }
            } catch (e: Exception) {
                runOnUiThread { onApiFailure(e) }
            }
        }
    }

    private fun showCachedStatus() {
        val raw = ParentStore.lastStatusJson(this) ?: return
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        renderStatus(json, offline = true)
    }

    private fun renderStatus(json: JSONObject, offline: Boolean) {
        lastStatusJson = json
        val windows = parseWindows(json)
        lastWindows = windows
        prefillPolicy(json, windows)

        val atMs = if (offline) ParentStore.lastStatusAtMs(this) else System.currentTimeMillis()
        val sb = StringBuilder()
        if (offline) {
            sb.append("NGOẠI TUYẾN — số liệu lúc ").append(fmtDateTime(atMs)).append('\n')
        }
        val locked = json.optBoolean("locked", false)
        val reasonRaw = json.opt("lockReason")
        val reason = if (reasonRaw is String) reasonRaw else null
        sb.append("Đã dùng hôm nay: ").append(fmtDur(json.optLong("usedSecToday"))).append('\n')
        sb.append("Còn lại: ").append(fmtDur(json.optLong("remainingSec"))).append('\n')
        sb.append("Trạng thái: ")
            .append(if (locked) "Đang khóa (${reasonLabel(reason)})" else "Đang mở")
            .append('\n')
        // SUA 2026-11-21 (0.4.5): ghi ca gioi han HIEU DUNG hom nay de phu huynh
        // khong hieu lam "120" la han muc goc bi doi - 120 = 60 goc + 60 cong
        // them. CAP NHAT 0.4.6 (agent 0.3.13): mo khoa chi con cong +15/lan;
        // va set_policy tu nay XOA phan cong them cua hom nay (extra ve 0) -
        // con so gioi han vua dat la han muc toi da cua ngay.
        val baseLimit = json.optInt("dailyLimitMin")
        val extraToday = json.optInt("extraMinToday")
        sb.append("Hạn mức: ").append(baseLimit)
            .append(" phút/ngày · cộng thêm hôm nay: ")
            .append(extraToday).append(" phút")
            .append(" · hiệu dụng hôm nay: ").append(baseLimit + extraToday).append(" phút\n")
        val pauseUntil = json.optLong("pauseUntil", 0L)
        if (pauseUntil > System.currentTimeMillis() / 1000) {
            sb.append("Đang tạm dừng quản lý đến ")
                .append(fmtEpochSec(pauseUntil)).append('\n')
        }
        val fgLabel = json.opt("foregroundLabel") as? String
        val fgCat = json.optString("foregroundCategory", "")
        val screenState = json.optString("screenState", "")
        if (!fgLabel.isNullOrEmpty()) {
            sb.append("Đang mở: ").append(fgLabel)
            if (fgCat.isNotEmpty() && fgCat != "-") sb.append(" · ").append(fgCat)
            sb.append('\n')
        }
        if (screenState.isNotEmpty() && screenState != "-") {
            sb.append("Màn hình: ").append(screenState).append('\n')
        }
        sb.append("Chính sách v").append(json.optLong("policyVersion"))
            .append(" · Agent ").append(json.optString("agentVersion", "?")).append('\n')
        if (!offline) sb.append("Cập nhật lúc ").append(fmtTime(System.currentTimeMillis()))
        statusView.text = sb.toString()
    }

    private fun reasonLabel(reason: String?): String = when (reason) {
        "QUOTA" -> "hết giờ"
        "WINDOW" -> "giờ cấm"
        "MANUAL" -> "phụ huynh khóa"
        else -> reason ?: "?"
    }

    private fun parseWindows(json: JSONObject): List<Win> {
        val arr = json.optJSONArray("windows") ?: return emptyList()
        val out = mutableListOf<Win>()
        for (i in 0 until arr.length()) {
            val w = arr.optJSONObject(i) ?: continue
            out.add(Win(w.optInt("dayOfWeek"), w.optInt("startMin"), w.optInt("endMin")))
        }
        return out
    }

    /** Dien truoc han muc + gio di ngu tu /status (chi mot lan, khong de len dang go). */
    private fun prefillPolicy(json: JSONObject, windows: List<Win>) {
        if (policyPrefilled) return
        policyPrefilled = true
        if (limitInput.text.isNullOrEmpty()) {
            limitInput.setText(json.optInt("dailyLimitMin").toString())
        }
        val detected = detectWeeklyBedtime(windows)
        if (detected != null) {
            bedtimeCheck.isChecked = true
            bedStartInput.setText(fmtMinOfDay(detected.first))
            bedEndInput.setText(fmtMinOfDay(detected.second))
            if (ParentStore.bedtime(this) == null) {
                ParentStore.setBedtime(this, detected.first, detected.second)
            }
        }
    }

    /** Mot tap cua so (s,e) giong nhau tren ca 7 ngay = gio di ngu ca tuan. */
    private fun detectWeeklyBedtime(windows: List<Win>): Pair<Int, Int>? {
        val groups = windows.groupBy { it.s to it.e }
        for ((se, list) in groups) {
            if (list.map { it.d }.toSet().size == 7) return se
        }
        return null
    }

    // --- Lenh ---

    private fun pauseBody(untilEpochSec: Long): JSONObject =
        JSONObject().put("type", "pause_until").put("epochSec", untilEpochSec)

    private fun runCommand(body: JSONObject, okMessage: String) {
        if (!ParentStore.isPaired(this)) {
            toast("Chưa ghép nối với máy bé")
            return
        }
        thread {
            try {
                val status = session.command(body)
                runOnUiThread {
                    toast(okMessage)
                    renderStatus(status, offline = false)
                }
            } catch (e: Exception) {
                runOnUiThread { onApiFailure(e) }
            }
        }
    }

    private fun savePolicy() {
        val limit = limitInput.text.toString().toIntOrNull()
        if (limit == null || limit <= 0) {
            toast("Hạn mức chưa hợp lệ (phút/ngày)")
            return
        }
        val status = lastStatusJson
        if (status == null) {
            toast("Chưa đọc được chính sách hiện tại — bấm \"Làm mới trạng thái\" trước")
            refreshStatus()
            return
        }
        // Giu nguyen cac cua so khong sua: chi thay dung cua so di ngu ca tuan
        // (cua so do app nay dat truoc do, hoac phat hien tu /status).
        val oldBed = ParentStore.bedtime(this) ?: detectWeeklyBedtime(lastWindows)
        var windows = lastWindows
        if (oldBed != null) {
            windows = windows.filterNot { it.s == oldBed.first && it.e == oldBed.second }
        }
        if (bedtimeCheck.isChecked) {
            val s = parseHHmm(bedStartInput.text.toString())
            val e = parseHHmm(bedEndInput.text.toString())
            if (s == null || e == null) {
                toast("Giờ đi ngủ phải đúng dạng HH:mm")
                return
            }
            windows = windows + (1..7).map { Win(it, s, e) }
            ParentStore.setBedtime(this, s, e)
        } else {
            ParentStore.clearBedtime(this)
        }
        val windowsJson = JSONArray()
        for (w in windows) {
            windowsJson.put(JSONObject().put("d", w.d).put("s", w.s).put("e", w.e))
        }
        val policy = JSONObject()
            .put("dailyLimitMin", limit)
            .put("windows", windowsJson)
        runCommand(
            JSONObject().put("type", "set_policy").put("policy", policy),
            "Đã lưu chính sách"
        )
    }

    // --- Bao cao ---

    private fun loadReport() {
        if (!ParentStore.isPaired(this)) {
            toast("Chưa ghép nối với máy bé")
            return
        }
        reportView.text = "Đang tải báo cáo…"
        thread {
            try {
                val report = session.getReport(7)
                runOnUiThread { renderReport(report) }
            } catch (e: Exception) {
                runOnUiThread {
                    reportView.text = "Không tải được báo cáo."
                    onApiFailure(e)
                }
            }
        }
    }

    private fun renderReport(report: JSONObject) {
        val sb = StringBuilder()
        sb.append("Theo ngày:\n")
        val daily = report.optJSONArray("daily")
        if (daily == null || daily.length() == 0) {
            sb.append("  (chưa có dữ liệu)\n")
        } else {
            for (i in 0 until daily.length()) {
                val d = daily.optJSONObject(i) ?: continue
                sb.append("  ").append(d.optString("date")).append(": ")
                    .append(fmtDur(d.optLong("usedSec"))).append('\n')
            }
        }
        sb.append("Hôm nay theo ứng dụng:\n")
        val apps = report.optJSONArray("todayApps")
        if (apps == null || apps.length() == 0) {
            sb.append("  (chưa có dữ liệu)\n")
        } else {
            for (i in 0 until apps.length()) {
                val a = apps.optJSONObject(i) ?: continue
                val label = a.optString("label").ifEmpty { a.optString("package") }
                sb.append("  ").append(label).append(": ")
                    .append(fmtDur(a.optLong("seconds"))).append('\n')
            }
        }
        sb.append("Sự kiện gần nhất:\n")
        val events = report.optJSONArray("events")
        if (events == null || events.length() == 0) {
            sb.append("  (chưa có sự kiện)\n")
        } else {
            for (i in 0 until events.length()) {
                val ev = events.optJSONObject(i) ?: continue
                sb.append("  ").append(fmtEpochSec(ev.optLong("ts"))).append(" · ")
                    .append(ev.optString("type"))
                val detail = ev.optString("detail")
                if (detail.isNotEmpty()) sb.append(" · ").append(detail)
                sb.append('\n')
            }
        }
        reportView.text = sb.toString()
    }

    // --- Loi + dinh dang ---

    private fun onApiFailure(e: Exception) {
        when {
            e is ApiException && e.code == -2 ->
                toastLong("Chứng chỉ máy bé KHÔNG khớp vân tay đã ghim — đã chặn kết nối")
            e is ApiException && e.code == 401 -> {
                toast("Máy bé từ chối chữ ký (401) — thử hủy ghép nối rồi ghép lại")
                showCachedStatus()
            }
            else -> {
                toast("Không gặp được máy bé — hiện số liệu đã lưu")
                showCachedStatus()
                // Kem chi tiet ky thuat (tung dia chi da thu + ngoai le) de tu
                // chan doan, thay vi chi mot cau "khong gap duoc" chung chung.
                val detail = (e as? ApiException)?.message?.takeIf { it.isNotBlank() }
                    ?: "${e.javaClass.simpleName}: ${e.message ?: "?"}"
                statusView.append("\n\nChi tiết lỗi gần nhất:\n$detail")
            }
        }
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 16f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(14), 0, dp(4))
    }

    private fun fmtDur(totalSec: Long): String {
        if (totalSec in 1L..59L) return "$totalSec giây"
        val min = (totalSec / 60).toInt()
        val h = min / 60
        val m = min % 60
        return if (h > 0) "$h giờ ${m.toString().padStart(2, '0')} phút" else "$m phút"
    }

    private fun fmtMinOfDay(min: Int): String =
        "${(min / 60).toString().padStart(2, '0')}:${(min % 60).toString().padStart(2, '0')}"

    private fun fmtEpochSec(epochSec: Long): String =
        SimpleDateFormat("HH:mm dd/MM", Locale.US).format(Date(epochSec * 1000))

    private fun fmtTime(ms: Long): String =
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(ms))

    private fun fmtDateTime(ms: Long): String =
        SimpleDateFormat("HH:mm:ss dd/MM", Locale.US).format(Date(ms))

    private fun parseHHmm(text: String): Int? {
        val parts = text.trim().split(":")
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun toastLong(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
