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
    private val homeLauncherPackages: Set<String> = buildHomeLauncherPackages()
    private val transientOverlayPackages: Set<String> = buildTransientOverlayPackages()
    private val ignoredPackages: Set<String> = transientOverlayPackages + homeLauncherPackages
    private val ledger = SessionLedger(appContext.packageName, ignoredPackages, transientOverlayPackages)
    private val launchableCache = mutableMapOf<String, Boolean>()
    private var lastFedTouchMs = 0L
    private var lastRecoveryAttemptMs = 0L
    private var suspendedLoadedFromPrefs = false
    private var screenStateInitialized = false
    private var streamScreenInteractive = true
    private var streamKeyguardLocked = false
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
        screenOffHintMs: Long = 0L,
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
        if (!screenStateInitialized) {
            screenStateInitialized = true
            val savedUsable = if (prefs.contains(KEY_SCREEN_USABLE)) {
                prefs.getBoolean(KEY_SCREEN_USABLE, screenUsable)
            } else {
                screenUsable
            }
            ledger.setScreenUsable(savedUsable)
            streamScreenInteractive = if (savedUsable) true else screenInteractive
            streamKeyguardLocked = if (savedUsable) false else keyguardLocked
        }

        val last = prefs.getLong(KEY_LAST_TS, 0L)
        if (last <= 0L || last > now) {
            // Lan chay dau (hoac dong ho bi chinh lui): bat dau dem tu bay gio,
            // dong thoi tan dung Accessibility neu da thay cua so foreground.
            prefs.edit()
                .putLong(KEY_LAST_TS, now)
                .putBoolean(KEY_SCREEN_USABLE, screenUsable)
                .remove(KEY_SUSPENDED_PKG)
                .apply()
            ledger.reset()
            ledger.setScreenUsable(screenUsable)
            streamScreenInteractive = screenInteractive
            streamKeyguardLocked = keyguardLocked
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
                        if (isIgnorableEventPackage(pkg)) continue
                        for ((p, sec) in ledger.onResumed(pkg, ts, cls)) {
                            if (sec > 0) db.addUsage(evDate, p, sec)
                        }
                        if (ledger.isScreenUsable() && pkg != appContext.packageName && pkg !in homeLauncherPackages) {
                            lastSource = "UsageEvents"
                        }
                    }
                    UsageEvents.Event.ACTIVITY_PAUSED -> {
                        if (pkg.isEmpty()) continue
                        if (isIgnorableEventPackage(pkg)) continue
                        val sec = ledger.onPaused(pkg, ts, inCall, cls)
                        if (sec > 0) db.addUsage(evDate, pkg, sec)
                    }
                    UsageEvents.Event.ACTIVITY_STOPPED -> {
                        if (pkg.isEmpty()) continue
                        if (isIgnorableEventPackage(pkg)) continue
                        val sec = ledger.onStopped(pkg, ts, inCall, cls)
                        if (sec > 0) db.addUsage(evDate, pkg, sec)
                    }
                    UsageEvents.Event.USER_INTERACTION -> {
                        if (pkg.isNotEmpty() && isIgnorableEventPackage(pkg)) continue
                        if (!ledger.isScreenUsable()) continue
                        for ((p, sec) in ledger.onInteraction(ts)) {
                            if (sec > 0) db.addUsage(evDate, p, sec)
                        }
                    }
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE -> {
                        streamScreenInteractive = false
                        sawScreenOffEvent = true
                        val fgForOff = ledger.recentForegroundBeforeScreenOff(ts)
                        val keepMedia = if (fgForOff != null && keepMediaWhenScreenOff(fgForOff)) fgForOff else null
                        for ((p, sec) in ledger.onScreenOff(ts, inCall, keepMedia)) {
                            if (sec > 0) db.addUsage(evDate, p, sec)
                        }
                    }
                    UsageEvents.Event.KEYGUARD_SHOWN -> {
                        streamKeyguardLocked = true
                        sawScreenOffEvent = true
                        val fgForOff = ledger.recentForegroundBeforeScreenOff(ts)
                        val keepMedia = if (fgForOff != null && keepMediaWhenScreenOff(fgForOff)) fgForOff else null
                        for ((p, sec) in ledger.onScreenOff(ts, inCall, keepMedia)) {
                            if (sec > 0) db.addUsage(evDate, p, sec)
                        }
                    }
                    UsageEvents.Event.KEYGUARD_HIDDEN -> {
                        streamKeyguardLocked = false
                        // Chi mo khoa ledger khi man hinh dang o trang thai interactive
                        // (tranh KEYGUARD_HIDDEN lac luc man hinh tat mo lai phien va tinh gio oan).
                        if (streamScreenInteractive) {
                            val woken = ledger.onScreenUnlocked(ts)
                            if (woken != null) {
                                lastSource = "Khôi phục mở khóa"
                                PresenceState.diagLastRecovery = "mở khóa (KEYGUARD_HIDDEN) -> $woken"
                            }
                        }
                    }
                    UsageEvents.Event.SCREEN_INTERACTIVE -> {
                        streamScreenInteractive = true
                        sawInteractiveEvent = true
                        // May khong dat khoa man hinh (Swipe=None): chi tu mo khi man hinh
                        // hien tai THUC SU dang sang & khong khoa (tranh thong bao danh thuc
                        // man hinh vai giay luc dang tat lam dem gio oan).
                        if (!streamKeyguardLocked && screenUsable) {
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
        if (!screenUsable) {
            val closeTs = if (screenOffHintMs in 1L..now) screenOffHintMs else now
            val fgForOff = ledger.recentForegroundBeforeScreenOff(closeTs)
            val keepMedia = if (fgForOff != null && keepMediaWhenScreenOff(fgForOff)) fgForOff else null
            if (ledger.isScreenUsable()) {
                for ((p, sec) in ledger.onScreenOff(closeTs, inCall, keepMedia)) {
                    if (sec > 0) db.addUsage(date, p, sec)
                }
            } else {
                // Dam bao tuyet doi khong con phien khong-media nao sot trong openSessions khi man hinh tat.
                ledger.enforceScreenOff(keepMedia)
            }
        } else if (!ledger.isScreenUsable() ||
            (sawInteractiveEvent && ledger.currentForegroundPackage() == null && ledger.suspendedPackage() != null)
        ) {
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

        // 5) Phuc hoi & tu sua sai bang UsageStats delta + lookback 24h + probe
        //    (chi chay khi man hinh dang dung, khong lang phi cooldown luc tat man hinh).
        val currentStats = if (screenUsable) readStatsSnapshot(now) else emptyMap()
        if (screenUsable) {
            recoverOrCorrectFromStatsDelta(db, date, now, inCall, currentStats)
        }
        if (screenUsable && ledger.currentForegroundPackage() == null) {
            recoverIfBlind(now, lastTouchMs, lastTouchPkg, screenInteractive)
        }
        if (screenUsable && currentStats.isNotEmpty()) {
            prevStats = currentStats
        } else if (sawScreenOffEvent || !screenUsable) {
            // Khong giu snapshot cu qua luc tat man hinh de tranh delta gia khi bat lai.
            prevStats = emptyMap()
        }

        // 6) Hach toan tick: tinh gio cho phien dang mo (khong cong luc tat/khoa
        //    man hinh tru khi media ho tro phat nen dang phat am thanh that).
        val fg = ledger.currentForegroundPackage()
        val fullCountPkg = if (fg != null && fullCountFor(fg)) fg else null
        for ((pkg, sec) in ledger.onTick(now, inCall, fullCountPkg, screenUsable)) {
            db.addUsage(date, pkg, sec)
        }

        // 7) Luu moc quet, trang thai man hinh va app bi tam dung xuong SharedPreferences.
        streamScreenInteractive = screenInteractive
        streamKeyguardLocked = keyguardLocked
        val editor = prefs.edit()
            .putLong(KEY_LAST_TS, now)
            .putBoolean(KEY_SCREEN_USABLE, screenUsable)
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
     * Doi chieu cua so foreground tu BlockAccessibilityService (0.3.21 -> 0.3.22):
     * - Neu Accessibility dang thay chinh app agent (MainActivity/BlockActivity)
     *   moi hon lan resume cuoi -> dong phien game suy luan de khong dem thua.
     * - Chi nhan package ung dung nguoi dung that (co launcher icon / game / media),
     *   TUYET DOI khong de lop phu sinh trac hoc / he thong ghi de game khi vua mo khoa.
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
        if (!isTrackableUserApp(winPkg)) return

        val lastPause = ledger.lastPauseTsFor(winPkg)
        val isNewerThanPause = winTs >= lastPause
        val lastOtherPkg = ledger.lastNonOverlayResumePkg()
        val noOtherAppResumedAfterWin = lastOtherPkg == null ||
            lastOtherPkg == winPkg ||
            winTs > ledger.lastNonOverlayResumeTsMs()

        if (curFg == null) {
            if (isNewerThanPause || (noOtherAppResumedAfterWin && now - winTs <= ACCESSIBILITY_FRESH_WINDOW_MS)) {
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
     * Luoi an toan tu chinh he dieu hanh (0.3.21 -> nang cap tu sua sai 0.3.22):
     * so sanh delta totalTimeInForeground va totalTimeVisible (API 29+) giua 2 tick.
     * - Khi ledger dang mu (curFg == null): phuc hoi app co delta lon nhat.
     * - Khi ledger dang bam nham mot app thuong / phien suy luan (khong tang thoi gian
     *   foreground nao trong tick nay) nhung mot game/app nguoi dung khac tang >= 5s
     *   trong UsageStats -> tu chuyen ngay ve game/app do de khong bi ket "app tran 5p".
     */
    private fun recoverOrCorrectFromStatsDelta(
        db: UsageDb,
        date: String,
        now: Long,
        inCall: Boolean,
        current: Map<String, StatSnap>
    ) {
        if (prevStats.isEmpty() || current.isEmpty()) return

        var bestRealPkg: String? = null
        var bestRealGainMs = 0L
        var bestVisibleHintPkg: String? = null
        var bestVisibleHintTs = 0L

        for ((pkg, snap) in current) {
            if (!isTrackableUserApp(pkg)) continue
            val prev = prevStats[pkg] ?: continue
            val fgGain = snap.totalFgMs - prev.totalFgMs
            val visGain = snap.totalVisibleMs - prev.totalVisibleMs
            val gain = maxOf(fgGain, visGain)
            if (gain >= 1_000L && gain > bestRealGainMs) {
                bestRealGainMs = gain
                bestRealPkg = pkg
            }
            if (snap.lastVisibleMs > prev.lastVisibleMs && snap.lastVisibleMs > bestVisibleHintTs) {
                bestVisibleHintTs = snap.lastVisibleMs
                bestVisibleHintPkg = pkg
            }
        }

        val curFg = ledger.currentForegroundPackage()
        if (curFg == null) {
            val winner = bestRealPkg ?: bestVisibleHintPkg ?: return
            val backfillMs = if (bestRealPkg != null) minOf(bestRealGainMs, MAX_DELTA_BACKFILL_MS) else 0L
            val startMs = now - backfillMs
            ledger.restoreSession(winner, startMs, startMs, now, inferred = true)
            lastSource = "UsageStats delta"
            PresenceState.diagLastRecovery = "UsageStats delta (+${backfillMs / 1000}s) -> $winner"
            return
        }

        // Tu sua sai: neu curFg hien tai KHONG tang chut nao trong UsageStats nhung
        // mot app/game that khac vua tang >= 5s foreground/visible -> chuyen ngay.
        val winner = bestRealPkg ?: return
        if (winner == curFg || bestRealGainMs < STATS_OVERRIDE_MIN_GAIN_MS) return
        val curSnap = current[curFg]
        val curPrev = prevStats[curFg]
        val curGain = if (curSnap != null && curPrev != null) {
            maxOf(curSnap.totalFgMs - curPrev.totalFgMs, curSnap.totalVisibleMs - curPrev.totalVisibleMs)
        } else 0L
        if (curGain > 0L) return

        val curIsFullCategory = GamePackages.isGameApp(appContext, curFg) || MediaPackages.isKnownMediaApp(curFg)
        val winnerIsFullCategory = GamePackages.isGameApp(appContext, winner) || MediaPackages.isKnownMediaApp(winner)
        val shouldSwitch = ledger.isInferred(curFg) ||
            !isTrackableUserApp(curFg) ||
            (!curIsFullCategory && winnerIsFullCategory)
        if (!shouldSwitch) return

        for ((p, sec) in ledger.switchToInferredForeground(winner, now, now, inCall)) {
            if (sec > 0) db.addUsage(date, p, sec)
        }
        lastSource = "UsageStats delta"
        PresenceState.diagLastRecovery = "UsageStats delta tự sửa (+${bestRealGainMs / 1000}s) -> $winner"
    }

    /**
     * PHUC HOI PHIEN KHI MU (0.3.20 -> 0.3.21 -> sua loi backfill 0.3.22):
     * Chi goi khi screenUsable = true va ledger chua co phien foreground nao.
     *
     * Lop 1 — LOOKBACK 24H CO VONG DOI MAN HINH: phat lai su kien UsageStats
     *         vung (now-24h, now] (toi now, khong dung o last de thay ca
     *         SCREEN_NON_INTERACTIVE vua commit sau last) va khoi phuc tu moc now
     *         (TUYET DOI khong cong bu nguoc khoang ngu/Doze).
     * Lop 2 — TUONG TAC / CHAM GAN NHAT hop le (loc bo lop phu he thong).
     * Lop 3 — PROBE UsageStats (INTERVAL_BEST): loc sach system/overlay/launcher.
     */
    private fun recoverIfBlind(
        now: Long,
        lastTouchMs: Long,
        lastTouchPkg: String?,
        screenInteractive: Boolean
    ) {
        if (ledger.currentForegroundPackage() != null) return
        if (!screenInteractive) return
        if (now - lastRecoveryAttemptMs < RECOVERY_THROTTLE_MS) return
        lastRecoveryAttemptMs = now

        // Lop 1: lookback replay 24h (gom ca vong doi man hinh + khoa man hinh toi now).
        runCatching {
            val replay = SessionLedger(appContext.packageName, ignoredPackages, transientOverlayPackages)
            val lb = usm.queryEvents(now - LOOKBACK_MS, now)
            val ev = UsageEvents.Event()
            var kgActive = false
            var interactiveInReplay = true
            while (lb.hasNextEvent()) {
                lb.getNextEvent(ev)
                val pkg = ev.packageName ?: ""
                val cls = ev.className ?: ""
                when (ev.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED ->
                        if (pkg.isNotEmpty() && !isIgnorableEventPackage(pkg)) {
                            replay.onResumed(pkg, ev.timeStamp, cls)
                        }
                    UsageEvents.Event.ACTIVITY_PAUSED ->
                        if (pkg.isNotEmpty() && !isIgnorableEventPackage(pkg)) {
                            replay.onPaused(pkg, ev.timeStamp, false, cls)
                        }
                    UsageEvents.Event.ACTIVITY_STOPPED ->
                        if (pkg.isNotEmpty() && !isIgnorableEventPackage(pkg)) {
                            replay.onStopped(pkg, ev.timeStamp, false, cls)
                        }
                    UsageEvents.Event.USER_INTERACTION ->
                        if (pkg.isEmpty() || !isIgnorableEventPackage(pkg)) {
                            replay.onInteraction(ev.timeStamp)
                        }
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE -> {
                        interactiveInReplay = false
                        replay.onScreenOff(ev.timeStamp, false)
                    }
                    UsageEvents.Event.KEYGUARD_SHOWN -> {
                        kgActive = true
                        replay.onScreenOff(ev.timeStamp, false)
                    }
                    UsageEvents.Event.KEYGUARD_HIDDEN -> {
                        kgActive = false
                        if (interactiveInReplay) replay.onScreenUnlocked(ev.timeStamp)
                    }
                    UsageEvents.Event.SCREEN_INTERACTIVE -> {
                        interactiveInReplay = true
                        if (!kgActive) replay.onScreenUnlocked(ev.timeStamp)
                    }
                    UsageEvents.Event.DEVICE_SHUTDOWN,
                    UsageEvents.Event.DEVICE_STARTUP ->
                        replay.onDeviceBootOrShutdown()
                }
            }
            val open = replay.openSessionPackages()
                .filterKeys { isTrackableUserApp(it) }
            if (open.isNotEmpty()) {
                val winner = open.maxByOrNull { it.value }!!
                // Sua 0.3.22: bat dau tinh tu now, TUYET DOI khong cong bu nguoc khoang ngu/Doze.
                ledger.restoreSession(winner.key, winner.value, now, now, inferred = true)
                lastSource = "Lookback 24h"
                PresenceState.diagLastRecovery = "Lookback 24h -> ${winner.key}"
                return
            }
            // Neu replay ket thuc o trang thai tam dung do tat man hinh nhung hien tai
            // man hinh da bat & mo khoa -> phuc hoi dung app dang treo truoc khi tat.
            val susp = replay.suspendedPackage()
            if (susp != null && isTrackableUserApp(susp)) {
                ledger.restoreSession(susp, now, now, now, inferred = true)
                lastSource = "Lookback sau tắt màn hình"
                PresenceState.diagLastRecovery = "Lookback tắt/mở màn hình -> $susp"
                return
            }
        }

        // Lop 2: moc cham/UI gan nhat co kem package hop le.
        val candidatePkg = when {
            lastTouchPkg != null && isTrackableUserApp(lastTouchPkg) &&
                lastTouchMs in (now - TOUCH_RECOVERY_WINDOW_MS)..now -> lastTouchPkg
            PresenceState.lastUiInteractionPkg != null &&
                isTrackableUserApp(PresenceState.lastUiInteractionPkg!!) &&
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
                    isTrackableUserApp(p) &&
                        (it.totalTimeInForeground > 0L || it.totalTimeVisible > 0L) &&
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

    /** Package cua su kien UsageEvents can bo qua (lop phu he thong / khong phai app nguoi dung hay launcher). */
    private fun isIgnorableEventPackage(pkg: String): Boolean {
        if (pkg in transientOverlayPackages) return true
        if (pkg == appContext.packageName || pkg in homeLauncherPackages) return false
        return !isTrackableUserApp(pkg)
    }

    /** App nguoi dung hop le de theo doi/phuc hoi (co icon launcher hoac la game/media da biet). */
    private fun isTrackableUserApp(pkg: String): Boolean {
        if (pkg.isEmpty() || pkg == appContext.packageName || pkg in ignoredPackages) return false
        if (GamePackages.isGameApp(appContext, pkg) || MediaPackages.isKnownMediaApp(pkg)) return true
        synchronized(launchableCache) { launchableCache[pkg]?.let { return it } }
        val launchable = runCatching {
            appContext.packageManager.getLaunchIntentForPackage(pkg) != null
        }.getOrElse { return true }
        synchronized(launchableCache) { launchableCache[pkg] = launchable }
        return launchable
    }

    private fun buildHomeLauncherPackages(): Set<String> {
        val out = mutableSetOf<String>()
        runCatching {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val ri = appContext.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            val homePkg = ri?.activityInfo?.packageName
            if (!homePkg.isNullOrBlank() && homePkg != "android") out.add(homePkg)
            val all = appContext.packageManager.queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            for (info in all) {
                val p = info.activityInfo?.packageName
                if (!p.isNullOrBlank() && p != "android") out.add(p)
            }
        }
        return out
    }

    private fun buildTransientOverlayPackages(): Set<String> {
        val out = mutableSetOf<String>()
        out.addAll(SessionLedger.TRANSIENT_OVERLAY_PACKAGES)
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
        private const val KEY_SCREEN_USABLE = "screen_usable"
        private const val EVENT_OVERLAP_MS = 2_000L
        private const val LOOKBACK_MS = 24L * 60L * 60L * 1000L
        private const val RECOVERY_THROTTLE_MS = 30L * 1000L
        private const val TOUCH_RECOVERY_WINDOW_MS = 60L * 1000L
        private const val ACCESSIBILITY_FRESH_WINDOW_MS = 10L * 60L * 1000L
        private const val PROBE_WINDOW_MS = 15L * 60L * 1000L
        private const val PROBE_FRESH_MS = 3L * 60L * 1000L
        private const val MAX_DELTA_BACKFILL_MS = 20_000L
        private const val STATS_OVERRIDE_MIN_GAIN_MS = 5_000L
    }
}
