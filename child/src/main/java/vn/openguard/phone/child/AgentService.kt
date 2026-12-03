package vn.openguard.phone.child

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Agent chay nen: thong bao thuong truc (minh bach) + vong tick 15 giay tren HandlerThread rieng
 * kem BroadcastReceiver bat tuc thi ACTION_SCREEN_OFF / ACTION_SCREEN_ON / ACTION_USER_PRESENT (0.3.21 -> 0.3.22):
 * 1) UsageTracker cong don gio dung hom nay (tru thoi gian cuoc goi thuc; game dung voice chat
 *    MODE_IN_COMMUNICATION khong bi nham thanh cuoc goi).
 * 2) PolicyEngine.evaluate + finalDecision (manual lock / pause cua module 3) -> quyet dinh khoa/mo.
 * 3) Trang thai thay doi thi LockEnforcer ap dung + ghi day_state + su kien lock_state_changed.
 * 4) Dang khoa ma man hinh dang mo (khong trong cuoc goi) -> lockNow() lai, throttle 10 giay.
 * Qua ngay moi: ensureDay tao trang thai moi (used=0, extra=0) nen han muc tu lam moi.
 * Module 3: LanServer (HTTPS cong 8471 + mDNS) chay cung vong doi cua service.
 */
class AgentService : Service() {

    private var db: UsageDb? = null
    private var tracker: UsageTracker? = null
    private var lanServer: LanServer? = null
    private var tickThread: HandlerThread? = null
    private var tickHandler: Handler? = null
    private var screenReceiver: BroadcastReceiver? = null
    private var currentLocked = false
    private var currentReason: LockReason? = null
    private var lastRelockMs = 0L

    @Volatile
    private var lastScreenOffBroadcastMs = 0L

    private val tickRunnable = object : Runnable {
        override fun run() {
            tick()
            tickHandler?.postDelayed(this, TICK_MS)
        }
    }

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

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        startupStep("tạo kênh thông báo") { createNotificationChannel() }
        startupStep("mở UsageDb") { db = UsageDb(this) }
        startupStep("tạo UsageTracker") { tracker = UsageTracker(this) }
        startupStep("theo dõi tắt/mở màn hình") { registerScreenReceiver() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        CrashLog.install(this)
        startupStep("startForeground") {
            startForeground(
                NOTIFICATION_ID,
                buildNotification("OpenGuard Phone đang quản lý thời gian dùng máy")
            )
        }
        isRunning = true
        if (lanServer == null) {
            startupStep("LanServer.start") {
                lanServer = LanServer(this).also { it.start("AgentService.onStartCommand") }
            }
        }
        startupStep("vòng tick") { startTicking() }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        screenReceiver?.let { rx ->
            runCatching { unregisterReceiver(rx) }
        }
        screenReceiver = null
        lanServer?.stop()
        lanServer = null
        tickHandler?.removeCallbacksAndMessages(null)
        tickThread?.quitSafely()
        tickHandler = null
        tickThread = null
        runCatching { db?.close() }
        db = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Bat tuc thi su kien tat/mo man hinh va mo khoa (0.3.21 -> 0.3.22):
     * - ACTION_SCREEN_OFF: chot gio ngay tai moc tat man hinh + luu app dang mo.
     * - ACTION_USER_PRESENT / ACTION_SCREEN_ON: danh thuc tick ngay khi mo khoa
     *   de phuc hoi va dem gio game full man hinh lap tuc (khong cho 15s / Doze).
     * - Android 13+: phai dung RECEIVER_EXPORTED vi ACTION_USER_PRESENT do SystemUI
     *   phat (RECEIVER_NOT_EXPORTED se chan mat su kien mo khoa).
     */
    private fun registerScreenReceiver() {
        if (screenReceiver != null) return
        val rx = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        lastScreenOffBroadcastMs = System.currentTimeMillis()
                        tickHandler?.post { tick() }
                    }
                    Intent.ACTION_SCREEN_ON,
                    Intent.ACTION_USER_PRESENT -> {
                        lastScreenOffBroadcastMs = 0L
                        tickHandler?.post { tick() }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(rx, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(rx, filter)
        }
        screenReceiver = rx
    }

    private fun startTicking() {
        if (tickHandler != null) return
        val db = this.db ?: run {
            LanStatus.recordStartupStep("Bước vòng tick: LỖI UsageDb chưa sẵn sàng")
            return
        }
        val state = db.ensureDay(todayString())
        currentLocked = state.locked
        currentReason = state.lockReason?.let {
            runCatching { LockReason.valueOf(it) }.getOrNull()
        }
        LockEnforcer.isLocked = currentLocked
        LockEnforcer.reason = currentReason

        val thread = HandlerThread("ogphone-tick").apply { start() }
        tickThread = thread
        tickHandler = Handler(thread.looper)
        tickHandler?.post(tickRunnable)
    }

    private fun tick() {
        runCatching {
            val db = this.db ?: return@runCatching
            val tracker = this.tracker ?: return@runCatching
            val cal = Calendar.getInstance()
            val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
            val dayOfWeek = ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1 // Mon=1..Sun=7
            val minuteOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            val screenInteractive = isScreenInteractive()
            val keyguardLocked = isKeyguardLocked()
            val screenUsable = screenInteractive && !keyguardLocked
            if (screenInteractive) lastScreenOffBroadcastMs = 0L
            val knownFg = tracker.currentForegroundPackage() ?: PresenceState.activeWindowPkg
            val inCall = isInCall(knownFg)

            tracker.update(
                db = db,
                date = date,
                inCall = inCall,
                lastTouchMs = PresenceState.lastTouchMs,
                lastTouchPkg = PresenceState.lastTouchPkg,
                screenInteractive = screenInteractive,
                keyguardLocked = keyguardLocked,
                screenOffHintMs = if (!screenInteractive) lastScreenOffBroadcastMs else 0L,
                keepMediaWhenScreenOff = { p ->
                    MediaPackages.supportsScreenOffAudio(p) && isMediaAudioActive()
                }
            ) { fg -> isFullCountFor(fg, screenUsable) }

            val state = db.ensureDay(date)
            val policy = PolicyStore.load(this)
            val engineDecision = PolicyEngine.evaluate(
                state.usedTotalSec, state.extraMin, policy, dayOfWeek, minuteOfDay
            )
            val decision = PolicyEngine.finalDecision(
                engineDecision,
                ControlState.isManualLocked(this),
                ControlState.pauseUntilEpochSec(this),
                System.currentTimeMillis() / 1000
            )
            val shouldLock = decision is LockDecision.Locked
            val newReason = (decision as? LockDecision.Locked)?.reason

            if (shouldLock != currentLocked || (shouldLock && newReason != currentReason)) {
                currentLocked = shouldLock
                currentReason = if (shouldLock) newReason else null
                db.setLocked(date, shouldLock, currentReason?.name)
                db.addEvent(
                    System.currentTimeMillis() / 1000,
                    "lock_state_changed",
                    if (shouldLock) "locked=true reason=${currentReason?.name}" else "locked=false"
                )
                if (shouldLock) {
                    LockEnforcer.enterLock(this, currentReason!!)
                } else {
                    LockEnforcer.exitLock()
                }
            }

            if (shouldLock) {
                val fgAfter = tracker.currentForegroundPackage()
                maybeRelock(isInCall(fgAfter), fgAfter)
            }
            updateNotification(policy, state.usedTotalSec, state.extraMin, shouldLock, currentReason)
        }
    }

    private fun maybeRelock(inCall: Boolean, foregroundPackage: String?) {
        if (inCall) return
        if (LockEnforcer.isBlockShowing) return
        if (foregroundPackage != null && LockEnforcer.isAllowedPackage(this, foregroundPackage)) return
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (km.isKeyguardLocked) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRelockMs < RELOCK_THROTTLE_MS) return
        lastRelockMs = now
        LockEnforcer.lockNow(this)
    }

    /**
     * Kiem tra dang trong cuoc goi (0.3.21):
     * - MODE_IN_CALL: cuoc goi di dong thuc -> luon mien tru.
     * - MODE_IN_COMMUNICATION: goi VoIP (Zalo/Messenger...) -> chi mien tru khi
     *   app foreground KHONG phai game (nhieu game online bat voice chat SDK dat
     *   MODE_IN_COMMUNICATION khien ban cu hieu nham la dang goi va dem 0 giay).
     */
    private fun isInCall(foregroundPkg: String?): Boolean {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (am.mode == AudioManager.MODE_IN_CALL) return true
        if (am.mode == AudioManager.MODE_IN_COMMUNICATION) {
            return foregroundPkg == null || !GamePackages.isGameApp(this, foregroundPkg)
        }
        return false
    }

    /**
     * Kiem tra man hinh thuc su dang bat va tuong tac (0.3.22):
     * ket hop PowerManager.isInteractive + Display.state (tranh truong hop
     * isInteractive=true khi display dang STATE_OFF/STATE_DOZE/STATE_DOZE_SUSPEND
     * nhu cam bien tiem can, AOD hoac Dream).
     */
    private fun isScreenInteractive(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isInteractive) return false
        val dm = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return true
        val state = dm.getDisplay(Display.DEFAULT_DISPLAY)?.state ?: return true
        return state == Display.STATE_ON || state == Display.STATE_UNKNOWN
    }

    private fun isKeyguardLocked(): Boolean {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        return km.isKeyguardLocked
    }

    /**
     * Kiem tra co player media dang phat am thanh that khong (0.3.22):
     * ngoai isMusicActive (co the bi ket true boi AudioTrack cua game Unity/FMOD),
     * kiem them activePlaybackConfigurations co luong USAGE_MEDIA/USAGE_UNKNOWN
     * (loai bo luong thuan USAGE_GAME).
     */
    private fun isMediaAudioActive(): Boolean = runCatching {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (!am.isMusicActive) return@runCatching false
        val configs = am.activePlaybackConfigurations
        if (configs.isEmpty()) return@runCatching false
        configs.any { cfg ->
            val usage = cfg.audioAttributes.usage
            usage == AudioAttributes.USAGE_MEDIA || usage == AudioAttributes.USAGE_UNKNOWN
        }
    }.getOrDefault(false)

    /**
     * Package [pkg] dang o foreground co thuoc nhom TINH TRON (bo qua tran idle 5p) khong:
     * - Media (YouTube, TikTok, Netflix, Spotify...):
     *   + Man hinh dang sang & mo khoa: tinh tron (ke ca tat tieng).
     *   + Man hinh tat/khoa: chi tinh tron cho app ho tro nghe nhac nen va dang phat am thanh media.
     * - Game (GamePackages):
     *   + Man hinh tat hoac dang khoa (screenUsable = false): KHONG tinh.
     *   + Man hinh sang va da mo khoa (screenUsable = true): tinh tron.
     *     (Sua 0.3.21: bo cong `!PresenceState.touchChannelSeen` vi
     *     TYPE_TOUCH_INTERACTION_START khong phat tren Android khi khong bat
     *     TalkBack, va neu co tin hieu lac se khoa cung game o 0/5 phut.)
     */
    private fun isFullCountFor(pkg: String, screenUsable: Boolean): Boolean {
        if (MediaPackages.isKnownMediaApp(pkg)) {
            return if (screenUsable) true else (MediaPackages.supportsScreenOffAudio(pkg) && isMediaAudioActive())
        }
        if (!GamePackages.isGameApp(this, pkg)) return false
        return screenUsable
    }

    private fun updateNotification(
        policy: Policy,
        usedSec: Long,
        extraMin: Int,
        locked: Boolean,
        reason: LockReason?
    ) {
        val usedMin = (usedSec / 60).toInt()
        val remainingMin = maxOf(0, policy.dailyLimitMin + extraMin - usedMin)
        val usedLabel = if (usedMin == 0 && usedSec > 0) "${usedSec} giây" else "$usedMin phút"
        val text = when {
            locked && reason == LockReason.WINDOW -> "Đang trong giờ cấm — máy bị khóa"
            locked && reason == LockReason.MANUAL -> "Máy đang bị khóa bởi phụ huynh"
            locked -> "Đã hết giờ dùng hôm nay — máy bị khóa"
            else -> "Hôm nay đã dùng $usedLabel · Còn lại $remainingMin phút " +
                "(giới hạn ${policy.dailyLimitMin + extraMin} = ${policy.dailyLimitMin} gốc + $extraMin thêm)"
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun todayString(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Calendar.getInstance().time)

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "OpenGuard Phone",
            NotificationManager.IMPORTANCE_LOW
        )
        channel.description = "Thông báo thường trực của agent OpenGuard Phone"
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("OpenGuard Phone")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "ogphone_agent"
        private const val NOTIFICATION_ID = 1001
        private const val TICK_MS = 15_000L
        private const val RELOCK_THROTTLE_MS = 10_000L

        @Volatile
        var isRunning: Boolean = false
    }
}
