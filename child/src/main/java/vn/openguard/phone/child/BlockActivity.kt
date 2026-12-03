package vn.openguard.phone.child

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Man hinh chan toan man hinh khi dang LOCKED (lop 2 cua kien truc v0.2 muc 3).
 * Hien ly do khoa + thoi diem duoc dung lai + tong gio da dung hom nay.
 * Tu dong finish khi trang thai khoa tat: LockEnforcer la co trang thai (flag),
 * activity kiem tra lai moi 2 giay va trong onResume.
 * Nut Back bi chan (khong lam gi) de be khong thoat bang Back.
 * Activity tu bao LockEnforcer.isBlockShowing (onResume=true / onPause=false) de
 * AccessibilityService va vong relock khong bao gio tu phu len chinh no.
 *
 * CUA THOAT CUA PHU HUYNH ngay tren man hinh chan (sua loi lockout 2026-11-20):
 * - Nut "Phu huynh mo khoa": da dat PIN -> mo PANEL PIN ve ngay trong layout nay.
 * - Chua dat PIN: giu 5 giay tren tieu de -> panel xac nhan mo khoa khan cap.
 * Mo khoa khan cap = cong 60 phut extra hom nay + tam dung (pause) 60 phut de
 * finalDecision luon Unlocked bat ke ly do khoa (QUOTA/WINDOW/MANUAL), dong man
 * hinh chan ngay; AgentService hoa trang thai trong tick ke tiep (<= 15 giay).
 *
 * SUA LOI VONG LAP 0.3.1 (loi that Note 10+ 2026-11-20 13:13): ban truoc dung
 * AlertDialog + EditText cho PIN - cua so dialog (class android.app.AlertDialog)
 * bi AccessibilityService cu finish ca BlockActivity, cua so ban phim Samsung
 * (khong mien tru) thi bi keo man hinh chan phu len -> khong bao gio nhap duoc PIN.
 * Nay BO HAN AlertDialog/EditText/ban phim he thong khoi man hinh chan: PIN nhap
 * bang ban phim so ve bang View/Button ngay trong activity, khong co cua so nao
 * khac ngoai chinh BlockActivity.
 */
class BlockActivity : Activity() {

    private lateinit var titleView: TextView
    private lateinit var detailView: TextView
    private lateinit var unlockButton: Button
    private lateinit var pinPanel: LinearLayout
    private lateinit var pinDotsView: TextView
    private lateinit var pinStatusView: TextView
    private lateinit var emergencyPanel: LinearLayout
    private val pinEntry = StringBuilder()
    private val db by lazy { UsageDb(this) }
    private val handler = Handler(Looper.getMainLooper())
    private val checker = object : Runnable {
        override fun run() {
            if (!LockEnforcer.isLocked) {
                finish()
                return
            }
            refreshText()
            handler.postDelayed(this, 2000)
        }
    }
    private val emergencyHold = Runnable { onTitleHeld() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activeInstance = this

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
        }
        titleView = TextView(this).apply {
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            // Giu 5 giay tren tieu de = duong thoat khi chua dat PIN (hoac quen PIN).
            setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        handler.postDelayed(emergencyHold, HOLD_MS)
                        Toast.makeText(
                            this@BlockActivity,
                            "Giữ 5 giây để mở khóa khẩn cấp…",
                            Toast.LENGTH_SHORT
                        ).show()
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        handler.removeCallbacks(emergencyHold)
                        true
                    }
                    else -> false
                }
            }
        }
        detailView = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        }
        root.addView(titleView)
        root.addView(detailView)
        unlockButton = Button(this).apply {
            text = "Phụ huynh mở khóa"
            setOnClickListener { onParentUnlockClicked() }
        }
        root.addView(unlockButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(32) })
        pinPanel = buildPinPanel()
        root.addView(pinPanel, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(24) })
        emergencyPanel = buildEmergencyPanel()
        root.addView(emergencyPanel, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(24) })
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        activeInstance = this
        LockEnforcer.isBlockShowing = true
        if (!LockEnforcer.isLocked) {
            finish()
            return
        }
        refreshText()
        handler.removeCallbacks(checker)
        handler.postDelayed(checker, 2000)
    }

    override fun onPause() {
        LockEnforcer.isBlockShowing = false
        handler.removeCallbacks(checker)
        handler.removeCallbacks(emergencyHold)
        super.onPause()
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        runCatching { db.close() }
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Chan nut Back: dang khoa thi khong thoat khoi man hinh chan bang Back.
    }

    // --- Panel PIN ve ngay trong layout (khong dialog, khong ban phim he thong) ---

    private fun buildPinPanel(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        pinStatusView = TextView(this).apply {
            text = "Nhập PIN phụ huynh"
            textSize = 16f
            gravity = Gravity.CENTER
        }
        pinDotsView = TextView(this).apply {
            textSize = 28f
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
        }
        panel.addView(pinStatusView)
        panel.addView(pinDotsView)
        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("Hủy", "0", "⌫")
        )
        for (row in rows) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            for (key in row) {
                val btn = Button(this).apply {
                    text = key
                    textSize = 20f
                    setOnClickListener { onPinKey(key) }
                }
                rowLayout.addView(btn, LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                ).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            }
            panel.addView(rowLayout, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        val okButton = Button(this).apply {
            text = "Mở khóa"
            textSize = 18f
            setOnClickListener { onPinConfirm() }
        }
        panel.addView(okButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        return panel
    }

    private fun buildEmergencyPanel(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        panel.addView(TextView(this).apply {
            text = "Mở khóa khẩn cấp +${PolicyEngine.UNLOCK_EXTRA_MIN} phút\n" +
                "Cộng ${PolicyEngine.UNLOCK_EXTRA_MIN} phút cho hôm nay và tắt khóa tay?"
            textSize = 16f
            gravity = Gravity.CENTER
        })
        val okButton = Button(this).apply {
            text = "Mở khóa"
            textSize = 18f
            setOnClickListener {
                emergencyPanel.visibility = View.GONE
                emergencyUnlock()
            }
        }
        panel.addView(okButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        val cancelButton = Button(this).apply {
            text = "Hủy"
            setOnClickListener { emergencyPanel.visibility = View.GONE }
        }
        panel.addView(cancelButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        return panel
    }

    private fun showPinPanel() {
        emergencyPanel.visibility = View.GONE
        pinEntry.setLength(0)
        pinStatusView.text = "Nhập PIN phụ huynh"
        updatePinDots()
        pinPanel.visibility = View.VISIBLE
    }

    private fun hidePinPanel() {
        pinEntry.setLength(0)
        pinPanel.visibility = View.GONE
    }

    private fun onPinKey(key: String) {
        when (key) {
            "Hủy" -> hidePinPanel()
            "⌫" -> {
                if (pinEntry.isNotEmpty()) pinEntry.deleteCharAt(pinEntry.length - 1)
                pinStatusView.text = "Nhập PIN phụ huynh"
                updatePinDots()
            }
            else -> {
                if (pinEntry.length < MAX_PIN_LEN) {
                    pinEntry.append(key)
                    pinStatusView.text = "Nhập PIN phụ huynh"
                    updatePinDots()
                }
            }
        }
    }

    private fun onPinConfirm() {
        if (pinEntry.isEmpty()) {
            pinStatusView.text = "Chưa nhập PIN"
            return
        }
        if (ControlState.verifyParentPin(this, pinEntry.toString())) {
            hidePinPanel()
            emergencyUnlock()
        } else {
            // Sai PIN: bao tai cho trong panel, KHONG dong panel, xoa de nhap lai.
            pinEntry.setLength(0)
            updatePinDots()
            pinStatusView.text = "Sai PIN — thử lại"
        }
    }

    private fun updatePinDots() {
        pinDotsView.text = if (pinEntry.isEmpty()) "○ ○ ○ ○"
            else "●".repeat(pinEntry.length)
    }

    // --- Cua thoat cua phu huynh ---

    private fun onParentUnlockClicked() {
        if (ControlState.hasParentPin(this)) {
            showPinPanel()
        } else {
            Toast.makeText(
                this,
                "Chưa đặt PIN phụ huynh — giữ 5 giây trên tiêu đề để mở khóa khẩn cấp",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun onTitleHeld() {
        if (ControlState.hasParentPin(this)) {
            showPinPanel()
        } else {
            pinPanel.visibility = View.GONE
            emergencyPanel.visibility = View.VISIBLE
        }
    }

    /**
     * Mo khoa khan cap tai may: cong [PolicyEngine.UNLOCK_EXTRA_MIN] phut extra
     * hom nay (luu ben qua UsageDb) + xoa co khoa tay -> dong man hinh chan
     * ngay. Ghi su kien parent_unlock de app phu huynh thay trong bao cao.
     *
     * SUA LOI 2026-11-21 (0.3.11) - khoa tay "hoi sinh" sau khi pause het han:
     * ban cu KHONG xoa co khoa thu cong (manualLocked). Dien bien tren may that
     * 2026-11-20: lock_now 23:31 dat co tay trong luc pause cua lan unlock 23:30
     * con han (pause che nen chua thay khoa); unlock 23:31 chi dat pause MOI +
     * cong extra, co tay van con; pause het han ~00:36 -> finalDecision roi
     * xuong nhanh manualLocked -> may tu khoa lai MANUAL giua dem, khong ai cham
     * vao. Nay unlock xoa DUT DIEM co tay.
     *
     * THAY DOI 0.3.13 (Minh chot 2026-11-21 sau su co khoa lai 07:09):
     * - Cong them 60 -> 15 phut (PolicyEngine.UNLOCK_EXTRA_MIN, dung chung voi
     *   lenh unlock qua LAN): mo khoa chi cho them 15 phut dung tiep.
     * - KHONG con dat pause 60 phut: pause cu chinh la co che lam may "mo"
     *   duoc toi 60 phut (trai y "chi 15 phut") va la bay hoi sinh khoa tay.
     *   Mo khoa PIN tu nay chi dua vao phan cong them +15 de thang khoa han
     *   muc; khoa tay thi da xoa co o tren; cua so cam van khoa nhu thuong.
     *   pauseUntil co san do phu huynh dat chu dong (pause_until) duoc GIU
     *   NGUYEN - unlock PIN khong con ghi de no nhu ban cu.
     */
    private fun emergencyUnlock() {
        val nowSec = System.currentTimeMillis() / 1000
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            .format(Calendar.getInstance().time)
        db.addExtra(date, PolicyEngine.UNLOCK_EXTRA_MIN)
        ControlState.setManualLocked(this, false)
        db.setLocked(date, false, null)
        db.addEvent(nowSec, "parent_unlock", "+${PolicyEngine.UNLOCK_EXTRA_MIN}min")
        LockEnforcer.exitLock()
        Toast.makeText(
            this, "Đã mở khóa khẩn cấp +${PolicyEngine.UNLOCK_EXTRA_MIN} phút",
            Toast.LENGTH_SHORT
        ).show()
        finish()
    }

    private fun refreshText() {
        val cal = Calendar.getInstance()
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
        val usedMin = db.ensureDay(date).usedTotalSec / 60
        when (LockEnforcer.reason) {
            LockReason.QUOTA -> {
                titleView.text = "Đã hết giờ dùng hôm nay"
                detailView.text = "Hôm nay đã dùng $usedMin phút.\n" +
                    "Được dùng lại vào ngày mai, khi có hạn mức mới."
            }
            LockReason.WINDOW -> {
                titleView.text = "Đang trong giờ cấm"
                val dow = ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1
                val minuteOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
                val remain = PolicyEngine.minutesUntilWindowEnd(PolicyStore.load(this), dow, minuteOfDay)
                detailView.text = if (remain != null) {
                    val unlockCal = Calendar.getInstance().apply { add(Calendar.MINUTE, remain) }
                    val timeText = SimpleDateFormat("HH:mm", Locale.US).format(unlockCal.time)
                    val dayText = if (unlockCal.get(Calendar.DAY_OF_YEAR) != cal.get(Calendar.DAY_OF_YEAR))
                        " ngày mai" else ""
                    "Được dùng lại lúc $timeText$dayText."
                } else {
                    "Được dùng lại khi hết giờ cấm."
                }
            }
            LockReason.MANUAL -> {
                titleView.text = "Máy đã bị khóa bởi bố mẹ"
                detailView.text = "Hôm nay đã dùng $usedMin phút.\n" +
                    "Được dùng lại khi bố mẹ mở khóa."
            }
            null -> {
                titleView.text = "Đang bị khóa"
                detailView.text = "Hôm nay đã dùng $usedMin phút."
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val HOLD_MS = 5_000L
        private const val MAX_PIN_LEN = 12

        /** Instance dang hien (cho LockEnforcer.dismissBlock khi phu huynh vao app agent). */
        @Volatile
        var activeInstance: BlockActivity? = null
    }
}
