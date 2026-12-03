package vn.openguard.phone.child

import android.app.usage.UsageEvents
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dem gio dung tu nhieu tin hieu dong bo (nang cap 0.3.21):
 * 1) UsageStatsManager.queryEvents voi cua so dem chong sot su kien (overlap 2s + khu trung lap),
 *    xu ly DAY DU vong doi: ACTIVITY_RESUMED/PAUSED (kem className), USER_INTERACTION,
 *    SCREEN_NON_INTERACTIVE, SCREEN_INTERACTIVE, KEYGUARD_SHOWN, KEYGUARD_HIDDEN,
 *    DEVICE_SHUTDOWN, DEVICE_STARTUP.
 * 2) Luu ben package bi tam dung do tat man hinh (KEY_SUSPENDED_PKG) trong SharedPreferences
 *    de ke ca khi process agent bi kill qua dem, sang mo khoa vao lai game full man hinh
 *    (Android khong phat ACTIVITY_RESUMED moi) van khoi phuc va dem gio ngay lap tuc.
 * 3) Doi chieu truc tiep cua so foreground tu BlockAccessibilityService (PresenceState.activeWindowPkg)
 *    ngay lap tuc khong can cho throttle 60 giay.
 * 4) Lop luoi an toan cuoi cung: delta UsageStats (totalTimeInForeground / totalTimeVisible,
 *    API 29+) + lookback 24h co tai tao vong doi tat/mo man hinh + probe INTERVAL_BEST co
 *    loc bo system/overlay/launcher.
 * 5) Phan bo gio theo dung ngay cua moc su kien (tranh gio choi hom qua tran sang hom nay
 *    sau dem Doze).
 */
class UsageTracker(context: Context) {

    private val appContext = context.applicationContext
    private val usm = appContext.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
    private val prefs = appContext.getSharedPreferences("ogphone_tracker", Context.MODE_PRIVATE)
    private val ignoredPackages: Set<String> = buildIgnoredPackages()
    private val ledger = SessionLedger(appContext.packageName, ignoredPackages)
    private var lastFedTouchMs = 0L
    private var lastRecoveryAttemptMs = 0L
    private var suspendedLoadedFromPrefs = false
    private var lastSource = "UsageEvents"

    /** Tap khoa su kien trong cua so overlap 2s gan nhat de khu trung lap. */
    private var recentEventKeys = mutableSetOf<String>()

    /** Anh chup UsageStats tick truoc de phat hien delta foreground/visible (API 29+). */
    private data class StatSnap(
        val totalFgMs: Long,
        val totalVisibleMs: Long,
        val lastUsedMs: Long,
        val lastVisibleMs: Long
    )

    private var prevStats: Map<String, StatSnap> = emptyMap()

    fun update(
        db: UsageDb,
        date: String,
        inCall: Boolean,
        lastTouchMs: Long = 0L,
        lastTouchPkg: String? = null,
        screenInteractive: Boolean = true,
        keyguardLocked: Boolean = false,
        keepMediaWhenScreenOff: (String) -> Boolean = { false },
        fullCountFor: (String) -> Boolean = { false }
    ) {
        val now = System.currentTimeMillis()
        val screenUsable = screenInteractive && !keyguardLocked

        if (!suspendedLoadedFromPrefs) {
            suspendedLoadedFromPrefs = true
            val saved = prefs.getString(KEY_SUSPENDED_PKG, null)
            if (saved != null) ledger.setSuspendedPackage(saved)
        }

        val last = prefs.getLong(KEY_LAST_TS, 0L)
        if (last <= 0L || last > now) {
            // Lan chay dau (hoac dong ho bi chinh lui): bat dau dem tu bay gio,
            // dong thoi tan dung Accessibility neu da thay cua so foreground.
            prefs.edit().putLong(KEY_LAST_TS, now).remove(KEY_SUSPENDED_PKG).apply()
            ledger.reset()
            recentEventKeys.clear()
            if (screenUsable) {
                reconcileAccessibility(db, date, now, inCall)
                prevStats = readStatsSnapshot(now)
            }
            updateDiagnostics(now, screenInteractive, keyguardLocked, fullCountFor)
            return
        }

        // 1) Doc luong su kien UsageStats voi cua so overlap 2s chong sot su kien
        //    do UsageStatsHandler commit tre, co khu trung lap chinh xac.
        val queryStart = maxOf(0L, last - EVENT_OVERLAP_MS)
        val nextKeys = mutableSetOf<String>()
        var keyguardActiveInStream = keyguardLocked
        var sawInteractiveEvent = false
        var sawScreenOffEvent = false

        runCatching {
            val events = usm.queryEvents(queryStart, now)
            val ev = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(ev)
                val ts = ev.timeStamp
                val pkg = ev.packageName ?: ""
                val cls = ev.className ?: ""
                val key = "${ev.eventType}:$ts:$pkg:$cls"
                if (ts >= now - EVENT_OVERLAP_MS) nextKeys.add(key)
                if (key in recentEventKeys) continue

                val evDate = dateForMs(ts, date)
                when (ev.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> {
                        if (pkg.isEmpty()) continue
                        for ((p, sec) in ledger.onResumed(pkg, ts, cls)) {
                            if (sec > 0) db.addUsage(evDate, p, sec)
                        }
                        if (pkg != appContext.packageName) lastSource = "UsageEvents"
                    }
                    UsageEvents.Event.ACTIVITY_PAUSED -> {
                        if (pkg.isEmpty()) continue
                        val sec = ledger.onPaused(pkg, ts, inCall, cls)
                        if (sec > 0) db.addUsage(evDate, pkg, sec)
                    }
                    UsageEvents.Event.USER_INTERACTION -> {
                        for ((p, sec) in ledger.onInteraction(ts)) {
                            if (sec > 0) db.addUsage(evDate, p, sec)
                        }
                    }
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE -> {
                        sawScreenOffEvent = true
                        val curFg = ledger.currentForegroundPackage()
                        val keepMedia = if (curFg != null && keepMediaWhenScreenOff(curFg)) curFg else null
                        for ((p, sec) in ledger.onScreenOff(ts, inCall, keepMedia)) {
                            if (sec > 0) db.addUsage(evDate, p, sec)
                        }
                    }
                    UsageEvents.Event.KEYGUARD_SHOWN -> {
                        keyguardActiveInStream = true
                        sawScreenOffEvent = true
                        val curFg = ledger.currentForegroundPackage()
                        val keepMedia = if (curFg != null && keepMediaWhenScreenOff(curFg)) curFg else null
                        for ((p, sec) in ledger.onScreenOff(ts, inCall, keepMedia)) {
                            if (sec > 0) db.addUsage(evDate, p, sec)
                        }
                    }
                    UsageEvents.Event.KEYGUARD_HIDDEN -> {
                        keyguardActiveInStream = false
                        val woken = ledger.onScreenUnlocked(ts)
                        if (woken != null) {
                            lastSource = "Khôi phục mở khóa"
                            PresenceState.diagLastRecovery = "mở khóa (KEYGUARD_HIDDEN) -> $woken"
                        }
                    }
                    UsageEvents.Event.SCREEN_INTERACTIVE -> {
                        sawInteractiveEvent = true
                        // May khong dat khoa man hinh (Swipe=None): SCREEN_INTERACTIVE chinh la mo khoa.
                        if (!keyguardActiveInStream && !keyguardLocked) {
                            val woken = ledger.onScreenUnlocked(ts)
                            if (woken != null) {
                                lastSource = "Khôi phục bật màn hình"
                                PresenceState.diagLastRecovery = "bật màn hình -> $woken"
                            }
                        }
                    }
                    UsageEvents.Event.DEVICE_SHUTDOWN,
                    UsageEvents.Event.DEVICE_STARTUP -> {
                        ledger.onDeviceBootOrShutdown()
                        prefs.edit().remove(KEY_SUSPENDED_PKG).apply()
                    }
                }
            }
        }
        recentEventKeys = nextKeys

        // 2) Dong bo trang thai man hinh hien tai voi ledger (bat ca truong hop
        //    broadcast ACTION_SCREEN_OFF / ACTION_USER_PRESENT den truoc khi
        //    UsageEvents kip commit su kien SCREEN_NON_INTERACTIVE / KEYGUARD_HIDDEN).
        if (!screenUsable && ledger.isScreenUsable()) {
            val curFg = ledger.currentForegroundPackage()
            val keepMedia = if (curFg != null && keepMediaWhenScreenOff(curFg)) curFg else null
            for ((p, sec) in ledger.onScreenOff(now, inCall, keepMedia)) {
                if (sec > 0) db.addUsage(date, p, sec)
            }
        } else if (screenUsable && (!ledger.isScreenUsable() || (sawInteractiveEvent && ledger.currentForegroundPackage() == null && ledger.suspendedPackage() != null))) {
            val woken = ledger.onScreenUnlocked(now)
            if (woken != null) {
                lastSource = "Khôi phục mở khóa"
                PresenceState.diagLastRecovery = "mở khóa màn hình -> $woken"
            }
        }

        // 3) Nap moc tuong tac UI / cham tu Accessibility vao ledger.
        val latestPresenceMs = maxOf(lastTouchMs, PresenceState.lastUiInteractionMs)
        if (screenUsable && latestPresenceMs > lastFedTouchMs) {
            lastFedTouchMs = latestPresenceMs
            val uiDate = dateForMs(latestPresenceMs, date)
            for ((p, sec) in ledger.onInteraction(latestPresenceMs)) {
                if (sec > 0) db.addUsage(uiDate, p, sec)
            }
        }

        // 4) Doi chieu truc tiep voi Accessibility (tuc thi, khong can cho 60s):
        //    bat dung app/game dang hien thi tren man hinh ngay ca khi UsageStats
        //    bo sot ACTIVITY_RESUMED hoac dinh ACTIVITY_PAUSED khi xoay man hinh.
        if (screenUsable) {
            reconcileAccessibility(db, date, now, inCall)
        }

        // 5) Phuc hoi khi VAN mu (chi chay khi man hinh dang dung, khong lang phi
        //    cooldown luc tat man hinh): delta UsageStats + lookback 24h + probe.
        val currentStats = if (screenUsable) readStatsSnapshot(now) else emptyMap()
        if (screenUsable && ledger.currentForegroundPackage() == null) {
            recoverFromStatsDelta(now, currentStats)
        }
        if (screenUsable && ledger.currentForegroundPackage() == null) {
            recoverIfBlind(now, last, lastTouchMs, lastTouchPkg, screenInteractive)
        }
        if (screenUsable && currentStats.isNotEmpty()) {
            prevStats = currentStats
        } else if (sawScreenOffEvent || !screenUsable) {
            // Khong giu snapshot cu qua luc tat man hinh de tranh delta gia khi bat lai.
            prevStats = emptyMap()
        }

        // 6) Hach toan tick: tinh gio cho phien dang mo (khong cong luc tat/khoa
        //    man hinh tru khi media dang phat am thanh).
        val fg = ledger.currentForegroundPackage()
        val fullCountPkg = if (fg != null && fullCountFor(fg)) fg else null
        for ((pkg, sec) in ledger.onTick(now, inCall, fullCountPkg, screenUsable)) {
            db.addUsage(date, pkg, sec)
        }

        // 7) Luu moc quet va app bi tam dung do tat man hinh xuong SharedPreferences.
        val editor = prefs.edit().putLong(KEY_LAST_TS, now)
        val suspended = ledger.suspendedPackage()
        if (suspended != null) {
            editor.putString(KEY_SUSPENDED_PKG, suspended)
        } else {
            editor.remove(KEY_SUSPENDED_PKG)
        }
        editor.apply()

        updateDiagnostics(now, screenInteractive, keyguardLocked, fullCountFor)
    }

    /**
     * Package foreground hien tai theo du lieu tong hop cua tracker.
     * AgentService dung de MIEN TRU thuc thi (sua loi lockout): dang o trong app
     * mien tru (dac biet la chinh agent) thi khong lockNow() lai.
     */
    fun currentForegroundPackage(): String? = ledger.currentForegroundPackage()

    /**
     * Doi chieu cua so foreground tu BlockAccessibilityService (0.3.21):
     * - Neu Accessibility dang thay chinh app agent (MainActivity/BlockActivity)
     *   moi hon lan resume cuoi -> dong phien game suy luan de khong dem thua.
     * - Neu Accessibility thay app/game that ma moc cua so >= lan pause cuoi cua
     *   chinh app do -> phuc hoi ngay hoac chuyen sang app do neu ledger dang mu
     *   hoac lac hau.
     */
    private fun reconcileAccessibility(
        db: UsageDb,
        date: String,
        now: Long,
        inCall: Boolean
    ) {
        if (!PresenceState.serviceConnected) return
        val winPkg = PresenceState.activeWindowPkg ?: return
        val winTs = PresenceState.activeWindowTsMs
        if (winTs <= 0L) return

        val curFg = ledger.currentForegroundPackage()
        if (winPkg == appContext.packageName) {
            if (curFg != null && curFg != appContext.packageName && winTs > ledger.lastResumeTsMs()) {
                for ((p, sec) in ledger.switchToInferredForeground(winPkg, winTs, now, inCall)) {
                    if (sec > 0) db.addUsage(date, p, sec)
                }
            }
            return
        }
        if (winPkg in ignoredPackages) return

        val lastPause = ledger.lastPauseTsFor(winPkg)
        val isNewerThanPause = winTs >= lastPause
        if (curFg == null) {
            if (isNewerThanPause) {
                ledger.restoreSession(winPkg, winTs, now, maxOf(winTs, now), inferred = true)
                lastSource = "Accessibility"
                PresenceState.diagLastRecovery = "Accessibility -> $winPkg"
            }
        } else if (curFg != winPkg && winTs > ledger.lastResumeTsMs() && isNewerThanPause) {
            for ((p, sec) in ledger.switchToInferredForeground(winPkg, winTs, now, inCall)) {
                if (sec > 0) db.addUsage(date, p, sec)
            }
            lastSource = "Accessibility"
            PresenceState.diagLastRecovery = "Accessibility đổi app -> $winPkg"
        }
    }

    /**
     * Luoi an toan tu chinh he dieu hanh (0.3.21): so sanh delta totalTimeInForeground
     * va totalTimeVisible (API 29+) giua 2 tick lien tiep. Neu Android OS xac nhan mot
     * app/game vua tich luy thoi gian hien thi trong tick nay ma ledger dang mu ->
     * phuc hoi ngay app do (khong dem trung vi chi chay khi ledger mu).
     */
    private fun recoverFromStatsDelta(now: Long, current: Map<String, StatSnap>) {
        if (prevStats.isEmpty() || current.isEmpty()) return
        var bestPkg: String? = null
        var bestGainMs = 0L
        for ((pkg, snap) in current) {
            if (pkg == appContext.packageName || pkg in ignoredPackages) continue
            val prev = prevStats[pkg]
            val fgGain = if (prev != null) snap.totalFgMs - prev.totalFgMs else 0L
            val visGain = if (prev != null) snap.totalVisibleMs - prev.totalVisibleMs else 0L
            val gain = maxOf(fgGain, visGain)
            val usedAdvanced = prev != null &&
                (snap.lastUsedMs > prev.lastUsedMs || snap.lastVisibleMs > prev.lastVisibleMs)
            val effectiveGain = if (gain > 0L) gain else if (usedAdvanced) 1_000L else 0L
            if (effectiveGain > bestGainMs) {
                bestGainMs = effectiveGain
                bestPkg = pkg
            }
        }
        val winner = bestPkg ?: return
        val startMs = now - minOf(bestGainMs, MAX_DELTA_BACKFILL_MS)
        ledger.restoreSession(winner, startMs, startMs, now, inferred = true)
        lastSource = "UsageStats delta"
        PresenceState.diagLastRecovery = "UsageStats delta (+${bestGainMs / 1000}s) -> $winner"
    }

    /**
     * PHUC HOI PHIEN KHI MU (0.3.20 -> nang cap 0.3.21):
     * Chi goi khi screenUsable = true va ledger chua co phien foreground nao.
     *
     * Lop 1 — LOOKBACK 24H CO VONG DOI MAN HINH: phat lai su kien UsageStats
     *         vung (now-24h, last] bao gom ca SCREEN_NON_INTERACTIVE /
     *         KEYGUARD_SHOWN / KEYGUARD_HIDDEN / SCREEN_INTERACTIVE -> khoi phuc
     *         duoc ca phien dang mo LAN phien vua bi tam dung luc tat man hinh.
     * Lop 2 — TUONG TAC / CHAM GAN NHAT HOAC APP TAM DUNG DA LUU BEN: neu co
     *         moc tuong tac/cham <= 60s hoac KEY_SUSPENDED_PKG hop le.
     * Lop 3 — PROBE UsageStats (INTERVAL_BEST): loc sach system/overlay/launcher,
     *         uu tien lastTimeVisible / lastTimeUsed moi nhat.
     */
    private fun recoverIfBlind(
        now: Long,
        last: Long,
        lastTouchMs: Long,
        lastTouchPkg: String?,
        screenInteractive: Boolean
    ) {
        if (ledger.currentForegroundPackage() != null) return
        if (!screenInteractive) return
        if (now - lastRecoveryAttemptMs < RECOVERY_THROTTLE_MS) return
        lastRecoveryAttemptMs = now

        // Lop 1: lookback replay 24h (gom ca vong doi man hinh + khoa man hinh).
        runCatching {
            val replay = SessionLedger(appContext.packageName, ignoredPackages)
            val lb = usm.queryEvents(now - LOOKBACK_MS, last)
            val ev = UsageEvents.Event()
            var kgActive = false
            while (lb.hasNextEvent()) {
                lb.getNextEvent(ev)
                val pkg = ev.packageName ?: ""
                val cls = ev.className ?: ""
                when (ev.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED ->
                        if (pkg.isNotEmpty()) replay.onResumed(pkg, ev.timeStamp, cls)
                    UsageEvents.Event.ACTIVITY_PAUSED ->
                        if (pkg.isNotEmpty()) replay.onPaused(pkg, ev.timeStamp, false, cls)
                    UsageEvents.Event.USER_INTERACTION ->
                        replay.onInteraction(ev.timeStamp)
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE ->
                        replay.onScreenOff(ev.timeStamp, false)
                    UsageEvents.Event.KEYGUARD_SHOWN -> {
                        kgActive = true
                        replay.onScreenOff(ev.timeStamp, false)
                    }
                    UsageEvents.Event.KEYGUARD_HIDDEN -> {
                        kgActive = false
                        replay.onScreenUnlocked(ev.timeStamp)
                    }
                    UsageEvents.Event.SCREEN_INTERACTIVE ->
                        if (!kgActive) replay.onScreenUnlocked(ev.timeStamp)
                    UsageEvents.Event.DEVICE_SHUTDOWN,
                    UsageEvents.Event.DEVICE_STARTUP ->
                        replay.onDeviceBootOrShutdown()
                }
            }
            val open = replay.openSessionPackages()
                .filterKeys { it != appContext.packageName && it !in ignoredPackages }
            if (open.isNotEmpty()) {
                val interaction = maxOf(replay.lastInteractionSnapshot(), now)
                for ((pkg, resumeTs) in open) {
                    ledger.restoreSession(pkg, resumeTs, maxOf(resumeTs, last), interaction, inferred = true)
                }
                lastSource = "Lookback 24h"
                PresenceState.diagLastRecovery = "Lookback 24h -> ${open.keys.first()}"
                return
            }
            // Neu replay ket thuc o trang thai tam dung do tat man hinh nhung hien tai
            // man hinh da bat & mo khoa -> phuc hoi dung app dang treo truoc khi tat.
            val susp = replay.suspendedPackage()
            if (susp != null && susp != appContext.packageName && susp !in ignoredPackages) {
                ledger.restoreSession(susp, now, now, now, inferred = true)
                lastSource = "Lookback sau tắt màn hình"
                PresenceState.diagLastRecovery = "Lookback tắt/mở màn hình -> $susp"
                return
            }
        }

        // Lop 2: moc cham/UI gan nhat co kem package hop le.
        val candidatePkg = when {
            lastTouchPkg != null && lastTouchPkg != appContext.packageName &&
                lastTouchPkg !in ignoredPackages &&
                lastTouchMs in (now - TOUCH_RECOVERY_WINDOW_MS)..now -> lastTouchPkg
            PresenceState.lastUiInteractionPkg != null &&
                PresenceState.lastUiInteractionPkg != appContext.packageName &&
                PresenceState.lastUiInteractionPkg !in ignoredPackages &&
                PresenceState.lastUiInteractionMs in (now - TOUCH_RECOVERY_WINDOW_MS)..now ->
                PresenceState.lastUiInteractionPkg
            else -> null
        }
        if (candidatePkg != null) {
            val ts = maxOf(lastTouchMs, PresenceState.lastUiInteractionMs)
            ledger.restoreSession(candidatePkg, ts, now, now, inferred = true)
            lastSource = "Tương tác gần nhất"
            PresenceState.diagLastRecovery = "tương tác -> $candidatePkg"
            return
        }

        // Lop 3: probe UsageStats (loc bo app he thong/launcher, uu tien lastTimeVisible).
        runCatching {
            val stats = usm.queryUsageStats(
                UsageStatsManager.INTERVAL_BEST, now - PROBE_WINDOW_MS, now
            ) ?: return
            val best = stats
                .filter {
                    val p = it.packageName
                    val recentTs = maxOf(it.lastTimeUsed, it.lastTimeVisible)
                    p != appContext.packageName &&
                        p !in ignoredPackages &&
                        recentTs in (now - PROBE_FRESH_MS)..now
                }
                .maxByOrNull { maxOf(it.lastTimeUsed, it.lastTimeVisible) } ?: return
            val recentTs = maxOf(best.lastTimeUsed, best.lastTimeVisible)
            ledger.restoreSession(best.packageName, recentTs, now, now, inferred = true)
            lastSource = "UsageStats probe"
            PresenceState.diagLastRecovery = "probe -> ${best.packageName}"
        }
    }

    private fun readStatsSnapshot(now: Long): Map<String, StatSnap> = runCatching {
        val cal = java.util.Calendar.getInstance().apply {
            timeInMillis = now
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val raw: Map<String, UsageStats> = usm.queryAndAggregateUsageStats(cal.timeInMillis, now)
            ?: return@runCatching emptyMap()
        val out = mutableMapOf<String, StatSnap>()
        for ((pkg, st) in raw) {
            out[pkg] = StatSnap(
                totalFgMs = st.totalTimeInForeground,
                totalVisibleMs = st.totalTimeVisible,
                lastUsedMs = st.lastTimeUsed,
                lastVisibleMs = st.lastTimeVisible
            )
        }
        out
    }.getOrDefault(emptyMap())

    private fun buildIgnoredPackages(): Set<String> {
        val out = mutableSetOf<String>()
        out.addAll(SessionLedger.DEFAULT_IGNORED_SUSPEND)
        // Lay launcher mac dinh cua may de khong phuc hoi nham man hinh chinh.
        runCatching {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val ri = appContext.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            val homePkg = ri?.activityInfo?.packageName
            if (!homePkg.isNullOrBlank() && homePkg != "android") out.add(homePkg)
        }
        // Lay ban phim mac dinh cua may (IME).
        runCatching {
            val ime = Settings.Secure.getString(
                appContext.contentResolver,
                Settings.Secure.DEFAULT_INPUT_METHOD
            )?.substringBefore('/')
            if (!ime.isNullOrBlank()) out.add(ime)
        }
        return out
    }

    private fun dateForMs(tsMs: Long, fallbackDate: String): String =
        if (tsMs > 0L) SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(tsMs))
        else fallbackDate

    private fun updateDiagnostics(
        now: Long,
        screenInteractive: Boolean,
        keyguardLocked: Boolean,
        fullCountFor: (String) -> Boolean
    ) {
        val fg = ledger.currentForegroundPackage()
        PresenceState.diagForegroundPkg = fg
        PresenceState.diagSource = if (fg != null) lastSource else "không có (trống)"
        PresenceState.diagCategory = when {
            fg == null -> "-"
            MediaPackages.isKnownMediaApp(fg) -> "Media (tính trọn)"
            GamePackages.isGameApp(appContext, fg) -> "Game (tính trọn)"
            fullCountFor(fg) -> "Tính trọn"
            else -> "App thường (trần idle 5p)"
        }
        PresenceState.diagScreenState = when {
            !screenInteractive -> "Màn hình tắt"
            keyguardLocked -> "Đang ở màn hình khóa"
            else -> "Đang sáng & mở khóa"
        }
        PresenceState.diagLastTickMs = now
    }

    companion object {
        private const val KEY_LAST_TS = "last_ts"
        private const val KEY_SUSPENDED_PKG = "suspended_pkg"
        private const val EVENT_OVERLAP_MS = 2_000L
        private const val LOOKBACK_MS = 24L * 60L * 60L * 1000L
        private const val RECOVERY_THROTTLE_MS = 30L * 1000L
        private const val TOUCH_RECOVERY_WINDOW_MS = 60L * 1000L
        private const val PROBE_WINDOW_MS = 15L * 60L * 1000L
        private const val PROBE_FRESH_MS = 3L * 60L * 1000L
        private const val MAX_DELTA_BACKFILL_MS = 20_000L
    }
}
