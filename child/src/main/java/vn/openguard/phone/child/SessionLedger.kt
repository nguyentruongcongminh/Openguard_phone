package vn.openguard.phone.child

/**
 * May trang thai phien foreground THUAN (khong dung API Android) - tach ra
 * tu UsageTracker (vong sua dem trung, 0.3.12) de logic hach toan chay test
 * JVM duoc; UsageTracker chi con viec doc su kien UsageStats va ghi UsageDb.
 *
 * Ngu nghia:
 * - onResumed mo phien cho mot package (theo doi theo tung className neu co),
 *   moc da cong countedTo = ts mo phien.
 * - onTick cong don cac phien dang mo tu countedTo toi hien tai (so phut
 *   hien thi cap nhat song theo tick, giu lai phan du mili-giay de khong
 *   troi gio qua nhieu tick); dang cuoc goi (inCall) hoac man hinh tat/khoa
 *   (screenUsableNow = false, ngoai tru media dang phat am thanh) thi chi day
 *   countedTo ve hien tai, khong cong.
 * - onPaused dong activity/phien: neu package van con activity khac dang mo
 *   (vd xoay man hinh / activity quang cao dong sau khi game chinh da resume)
 *   thi GIU phien foreground; nguoc lai chi cong PHAN CHUA DUOC TICK CONG
 *   (tu countedTo toi ts pause) va ghi nho package vua pause de lien ket voi
 *   su kien tat man hinh.
 * - Vong doi tat/mo man hinh (0.3.21):
 *   + onScreenOff: chot phan gio da dung toi moc tat man hinh, ghi nho app
 *     dang dung ngay truoc luc tat (ke ca khi ACTIVITY_PAUSED den truoc
 *     SCREEN_NON_INTERACTIVE vai giay) vao suspendedByScreenOff, roi dong
 *     phien (khong cong thua luc man hinh tat).
 *   + onScreenUnlocked: danh dau man hinh san sang, lam tuoi moc tuong tac,
 *     va neu chua co app nao resume thi tu dong phuc hoi suspendedByScreenOff
 *     o trang thai "inferred" (tu dong dong ngay neu app khac resume).
 * - Loai tru: package cua chinh agent (ownPackage) va thoi gian cuoc goi.
 */
class SessionLedger(
    private val ownPackage: String,
    private val ignoredSuspendPackages: Set<String> = DEFAULT_IGNORED_SUSPEND,
    private val transientOverlayPackages: Set<String> = TRANSIENT_OVERLAY_PACKAGES
) {

    private val openSessions = mutableMapOf<String, Long>()                 // package -> resume ts (ms)
    private val openActivities = mutableMapOf<String, MutableMap<String, Long>>() // pkg -> (className -> ts)
    private val countedTo = mutableMapOf<String, Long>()                    // package -> ts da cong den (ms)
    private val inferredSessions = mutableSetOf<String>()                   // phien phuc hoi/suy luan
    private val lastPauseByPkg = mutableMapOf<String, Long>()               // package -> moc pause gan nhat
    private var lastInteractionMs = -1L                                     // -1: chua ghi nhan tuong tac nao
    private var screenUsable = true
    private var suspendedByScreenOff: String? = null
    private var lastPausedPkg: String? = null
    private var lastPausedAtMs = -1L
    private var lastNonOverlayResumePkg: String? = null
    private var lastNonOverlayResumeTsMs = -1L

    fun reset() {
        openSessions.clear()
        openActivities.clear()
        countedTo.clear()
        inferredSessions.clear()
        lastPauseByPkg.clear()
        lastInteractionMs = -1L
        screenUsable = true
        suspendedByScreenOff = null
        lastPausedPkg = null
        lastPausedAtMs = -1L
        lastNonOverlayResumePkg = null
        lastNonOverlayResumeTsMs = -1L
    }

    /**
     * PHUC HOI PHIEN (0.3.20+): dung lai mot phien dang mo ma ledger nay
     * chua tung thay su kien RESUMED cua no.
     *
     * [countedFromMs] la moc da duoc tien trinh truoc cong vao DB roi
     * (thuong la last_ts cua tracker): dem chi tiep tu do, tuyet doi
     * khong dem trung doan truoc. [restoredInteractionMs] la moc tuong
     * tac moi nhat biet duoc cua phien. [inferred] = true danh dau day la
     * phien suy luan (tu dong dong khi bat ky app khac nao co onResumed).
     */
    fun restoreSession(
        pkg: String,
        resumeTsMs: Long,
        countedFromMs: Long,
        restoredInteractionMs: Long,
        inferred: Boolean = false
    ) {
        if (pkg == ownPackage || pkg in transientOverlayPackages) return
        openSessions[pkg] = resumeTsMs
        openActivities.getOrPut(pkg) { mutableMapOf() }[DEFAULT_ACTIVITY] = resumeTsMs
        countedTo[pkg] = maxOf(resumeTsMs, countedFromMs)
        if (inferred) inferredSessions.add(pkg) else inferredSessions.remove(pkg)
        if (restoredInteractionMs > lastInteractionMs) {
            lastInteractionMs = restoredInteractionMs
        }
    }

    /** Chuyen phien suy luan sang [pkg] (vd Accessibility/UsageStats thay cua so moi hon). */
    fun switchToInferredForeground(
        pkg: String,
        windowTsMs: Long,
        nowMs: Long,
        inCall: Boolean = false
    ): List<Pair<String, Long>> {
        if (pkg in transientOverlayPackages) return emptyList()
        if (pkg == ownPackage) {
            return closeInferredExcept(null, nowMs, inCall)
        }
        val flushed = closeInferredExcept(pkg, nowMs, inCall)
        // Dong cac phien khac khong phai pkg neu cua so moi da chiem man hinh.
        val others = openSessions.keys.filter { it != pkg }
        val extra = mutableListOf<Pair<String, Long>>()
        for (other in others) {
            val sec = closePackage(other, nowMs, inCall)
            if (sec > 0) extra.add(other to sec)
        }
        if (!openSessions.containsKey(pkg)) {
            restoreSession(pkg, windowTsMs, nowMs, maxOf(windowTsMs, nowMs), inferred = true)
        } else {
            val banked = onInteraction(maxOf(windowTsMs, nowMs))
            extra.addAll(banked)
        }
        suspendedByScreenOff = null
        return flushed + extra
    }

    /** Cac phien dang mo (package -> moc resume) — dung cho lookback replay. */
    fun openSessionPackages(): Map<String, Long> = openSessions.toMap()

    /** Moc tuong tac cuoi hien tai (-1 neu chua co). */
    fun lastInteractionSnapshot(): Long = lastInteractionMs

    /** Package dang tam dung do tat/khoa man hinh (null neu khong co). */
    fun suspendedPackage(): String? = suspendedByScreenOff

    /** Nap lai package bi tam dung do tat man hinh (tu SharedPreferences sau khi khoi dong lai). */
    fun setSuspendedPackage(pkg: String?) {
        suspendedByScreenOff = pkg?.takeIf { !isIgnoredForSuspend(it) }
    }

    /** Khoi tao trang thai man hinh cho ledger (vd khi process khoi dong lai luc man hinh dang tat). */
    fun setScreenUsable(usable: Boolean) {
        screenUsable = usable
    }

    /** Trang thai man hinh hien tai trong ledger (true = dang sang va da mo khoa). */
    fun isScreenUsable(): Boolean = screenUsable

    /** Phien cua [pkg] co phai phien suy luan/phuc hoi khong. */
    fun isInferred(pkg: String): Boolean = pkg in inferredSessions

    /** Moc RESUMED lon nhat trong cac phien dang mo (-1 neu khong co). */
    fun lastResumeTsMs(): Long = openSessions.values.maxOrNull() ?: -1L

    /** Moc PAUSED gan nhat cua [pkg] (-1 neu chua thay). */
    fun lastPauseTsFor(pkg: String): Long = lastPauseByPkg[pkg] ?: -1L

    /** Package khong phai lop phu co ACTIVITY_RESUMED gan nhat luc man hinh sang. */
    fun lastNonOverlayResumePkg(): String? = lastNonOverlayResumePkg

    /** Moc thoi gian cua [lastNonOverlayResumePkg] (-1 neu chua thay). */
    fun lastNonOverlayResumeTsMs(): Long = lastNonOverlayResumeTsMs

    /** Tran idle tuyet doi (ms) = tuong tac cuoi + 5 phut; -1 neu chua co tuong tac. */
    private fun idleCapMs(): Long =
        if (lastInteractionMs >= 0L) lastInteractionMs + IDLE_GRACE_MS else -1L

    private fun isIgnoredForSuspend(pkg: String): Boolean =
        pkg == ownPackage || pkg in ignoredSuspendPackages || pkg in transientOverlayPackages

    /**
     * Ghi nhan mot tuong tac tai tsMs. Tra cac doan can ghi ngay (thuong la
     * rong): neu tuong tac moi den SAU khi tran idle cua tuong tac truoc da
     * qua, cac phien dang mo duoc cong not ("ngan hang") toi tran idle cu
     * (neu tick chua kip cong) roi countedTo nhay thang toi tsMs - khoang
     * idle vuot tran khong duoc cong o bat ky duong nao. Tuong tac trong
     * tran thi chi truot moc tuong tac, khong phat sinh doan.
     */
    fun onInteraction(tsMs: Long): List<Pair<String, Long>> {
        if (!screenUsable) return emptyList()
        if (lastInteractionMs < 0L) {
            lastInteractionMs = tsMs
            return emptyList()
        }
        if (tsMs <= lastInteractionMs) return emptyList()
        val capMs = idleCapMs()
        val out = mutableListOf<Pair<String, Long>>()
        if (tsMs > capMs) {
            for ((pkg, start) in openSessions) {
                val from = countedTo[pkg] ?: start
                if (pkg != ownPackage && screenUsable) {
                    val sec = (capMs - from) / 1000
                    if (sec > 0) out.add(pkg to sec)
                }
                if (tsMs > from) countedTo[pkg] = tsMs
            }
        }
        lastInteractionMs = tsMs
        return out
    }

    /**
     * Mo phien cho pkg tai tsMs; tra cac doan ngan hang cua onInteraction
     * (mo/chuyen app la mot tuong tac chu dong nen cung truot moc tuong tac).
     * Neu co phien suy luan (inferred) cua package khac dang mo, dong phien
     * suy luan do ngay de tuyet doi khong dem trung khi mo khoa vao app khac.
     *
     * Sua 0.3.22:
     * - Bo qua hoan toan lop phu tam thoi (SystemUI, Game Booster, sinh trac hoc,
     *   AOD, IME, Play Services...) de khong bao gio chiem currentForegroundPackage()
     *   va khien game bi roi ve "App thuong (tran idle 5p)".
     * - Khi man hinh dang tat/khoa (!screenUsable): KHONG mo phien trong openSessions
     *   (tranh phien lac chan onScreenUnlocked phuc hoi game va tranh dem oan luc tat may).
     * - Khi co className that resume: go khoa ao "*" do restoreSession chen ra de
     *   onPaused(pkg, realClass) dong duoc phien (sua loi phien zombie vinh vien).
     */
    fun onResumed(
        pkg: String,
        tsMs: Long,
        className: String = ""
    ): List<Pair<String, Long>> {
        if (pkg in transientOverlayPackages) {
            return emptyList()
        }
        if (!screenUsable) {
            if (!isIgnoredForSuspend(pkg)) {
                suspendedByScreenOff = pkg
            }
            return emptyList()
        }

        val out = mutableListOf<Pair<String, Long>>()
        // Phien suy luan cua app khac bi dong ngay khi co app that resume.
        out.addAll(closeInferredExcept(pkg, tsMs, inCall = false))
        suspendedByScreenOff = null

        val banked = onInteraction(tsMs)
        out.addAll(banked)

        val actKey = className.ifEmpty { DEFAULT_ACTIVITY }
        val acts = openActivities.getOrPut(pkg) { mutableMapOf() }
        if (className.isNotEmpty()) {
            acts.remove(DEFAULT_ACTIVITY)
        }
        acts[actKey] = tsMs

        val existingStart = openSessions[pkg]
        if (existingStart == null) {
            openSessions[pkg] = tsMs
            countedTo[pkg] = tsMs
        } else {
            // Package da dang mo (activity khac trong cung app hoac nang cap tu
            // phien suy luan len phien that): giu nguyen moc countedTo hien tai
            // de khong mat doan dang do va khong dem trung.
            openSessions[pkg] = maxOf(existingStart, tsMs)
        }
        inferredSessions.remove(pkg)
        if (pkg != ownPackage) {
            lastNonOverlayResumePkg = pkg
            lastNonOverlayResumeTsMs = maxOf(lastNonOverlayResumeTsMs, tsMs)
        }
        return out
    }

    /**
     * Dong activity/phien; tra so giay can cong them cho phien nay (0 neu khong cong).
     * Khi [className] khong rong va cung package van con activity khac dang mo
     * (vd activity splash/dialog/xoay man hinh cu pause sau khi activity game
     * chinh da resume), phien foreground cua package VAN DUOC GIU NGUYEN.
     */
    fun onPaused(
        pkg: String,
        tsMs: Long,
        inCall: Boolean,
        className: String = ""
    ): Long {
        if (pkg in transientOverlayPackages) return 0L
        lastPausedPkg = pkg
        lastPausedAtMs = tsMs
        lastPauseByPkg[pkg] = tsMs

        val acts = openActivities[pkg]
        if (className.isNotEmpty() && acts != null) {
            acts.remove(className)
            if (acts.isNotEmpty()) {
                // Con activity khac cung package dang foreground -> khong dong phien.
                return 0L
            }
        }
        return closePackage(pkg, tsMs, inCall)
    }

    /**
     * ACTIVITY_STOPPED (0.3.22): luoi an toan bat truong hop Android bo sot
     * ACTIVITY_PAUSED (vd app bi kill/crash hoac chuyen nhiem vu dot ngot)
     * de khong de lai phien zombie trong openSessions.
     */
    fun onStopped(
        pkg: String,
        tsMs: Long,
        inCall: Boolean,
        className: String = ""
    ): Long {
        if (pkg in transientOverlayPackages) return 0L
        if (!openSessions.containsKey(pkg)) return 0L
        val acts = openActivities[pkg]
        if (className.isNotEmpty() && acts != null) {
            if (!acts.containsKey(className)) return 0L
            acts.remove(className)
            if (acts.isNotEmpty()) return 0L
        } else if (className.isEmpty() && acts != null && acts.size > 1) {
            return 0L
        }
        return closePackage(pkg, tsMs, inCall)
    }

    /**
     * Package foreground thuc su ngay truoc moc [tsMs] tat man hinh (0.3.22):
     * so sanh phien dang mo moi nhat voi package vua PAUSED trong vong
     * SCREEN_OFF_PAUSE_CORRELATION_MS, chon cai co moc moi hon. Tranh tinh huong
     * game vua pause khi nhan nut nguon nhung mot phien media cu con sot lai
     * trong openSessions bi chon lam keepMediaPkg.
     */
    fun recentForegroundBeforeScreenOff(tsMs: Long): String? {
        val currentEntry = openSessions.maxByOrNull { it.value }
        val currentFg = currentEntry?.key
        val currentTs = currentEntry?.value ?: Long.MIN_VALUE
        val recentPaused = if (lastPausedPkg != null &&
            (tsMs - lastPausedAtMs) in 0L..SCREEN_OFF_PAUSE_CORRELATION_MS
        ) lastPausedPkg else null
        return if (recentPaused != null && lastPausedAtMs >= currentTs) {
            recentPaused
        } else {
            currentFg ?: recentPaused
        }
    }

    /**
     * Man hinh tat hoac khoa (SCREEN_NON_INTERACTIVE / KEYGUARD_SHOWN / ACTION_SCREEN_OFF):
     * - Ghi nho app dang mo ngay truoc khi tat (ke ca khi ACTIVITY_PAUSED vua den
     *   truoc do trong vong SCREEN_OFF_PAUSE_CORRELATION_MS) vao suspendedByScreenOff
     *   de khi mo khoa lai khong bi mu.
     * - Chot phan gio da dung toi tsMs roi dong cac phien (ngoai tru [keepMediaPkg]
     *   neu no THUC SU la app foreground gan nhat dang nghe nhac tat man hinh),
     *   dam bao KHONG cong them giay nao luc tat may.
     */
    fun onScreenOff(
        tsMs: Long,
        inCall: Boolean,
        keepMediaPkg: String? = null
    ): List<Pair<String, Long>> {
        val candidate = recentForegroundBeforeScreenOff(tsMs)
        if (candidate != null && !isIgnoredForSuspend(candidate)) {
            suspendedByScreenOff = candidate
        }
        val effectiveKeepMedia = if (keepMediaPkg != null && (candidate == null || candidate == keepMediaPkg)) {
            keepMediaPkg
        } else {
            null
        }

        val out = mutableListOf<Pair<String, Long>>()
        val toClose = openSessions.keys.filter { it != effectiveKeepMedia }
        for (pkg in toClose) {
            val sec = if (screenUsable) closePackage(pkg, tsMs, inCall) else {
                openSessions.remove(pkg)
                openActivities.remove(pkg)
                countedTo.remove(pkg)
                inferredSessions.remove(pkg)
                0L
            }
            if (sec > 0) out.add(pkg to sec)
        }
        if (effectiveKeepMedia != null && openSessions.containsKey(effectiveKeepMedia)) {
            if (screenUsable && !inCall && effectiveKeepMedia != ownPackage) {
                val from = countedTo[effectiveKeepMedia] ?: openSessions[effectiveKeepMedia] ?: tsMs
                val sec = (tsMs - from) / 1000
                if (sec > 0) out.add(effectiveKeepMedia to sec)
            }
            countedTo[effectiveKeepMedia] = maxOf(countedTo[effectiveKeepMedia] ?: tsMs, tsMs)
        }
        screenUsable = false
        return out
    }

    /**
     * Dam bao trang thai tat/khoa man hinh (0.3.22): go sach moi phien khong phai
     * [keepMediaPkg] ma KHONG cong them giay nao (goi o moi tick khi man hinh dang tat).
     */
    fun enforceScreenOff(keepMediaPkg: String? = null) {
        val toDrop = openSessions.keys.filter { it != keepMediaPkg }
        for (pkg in toDrop) {
            openSessions.remove(pkg)
            openActivities.remove(pkg)
            countedTo.remove(pkg)
            inferredSessions.remove(pkg)
        }
        screenUsable = false
    }

    /**
     * Man hinh sang va DA MO KHOA (KEYGUARD_HIDDEN / ACTION_USER_PRESENT / SCREEN_INTERACTIVE
     * khong co khoa man hinh):
     * - Danh dau screenUsable = true va lam tuoi moc tuong tac (mo khoa la tuong tac that).
     * - Neu khong co phien nao dang mo nhung co [suspendedByScreenOff], phuc hoi ngay
     *   o trang thai inferred de game full man hinh duoc dem lap tuc ma khong can
     *   ACTIVITY_RESUMED moi. Tra ve ten package da phuc hoi (null neu khong).
     */
    fun onScreenUnlocked(tsMs: Long): String? {
        screenUsable = true
        if (tsMs > lastInteractionMs) {
            lastInteractionMs = tsMs
        }
        for (ov in transientOverlayPackages) {
            openSessions.remove(ov)
            openActivities.remove(ov)
            countedTo.remove(ov)
            inferredSessions.remove(ov)
        }
        if (openSessions.isNotEmpty()) {
            // Day countedTo ve tsMs de khong cong nguoc khoang tat man hinh.
            for (pkg in openSessions.keys) {
                val cur = countedTo[pkg] ?: tsMs
                if (tsMs > cur) countedTo[pkg] = tsMs
            }
            suspendedByScreenOff = null
            return null
        }
        val suspended = suspendedByScreenOff ?: return null
        suspendedByScreenOff = null
        if (isIgnoredForSuspend(suspended)) return null
        restoreSession(suspended, tsMs, tsMs, tsMs, inferred = true)
        return suspended
    }

    /** May khoi dong lai / tat nguon: xoa sach phien dang treo (game cu khong con mo). */
    fun onDeviceBootOrShutdown() {
        openSessions.clear()
        openActivities.clear()
        countedTo.clear()
        inferredSessions.clear()
        suspendedByScreenOff = null
        lastPausedPkg = null
        lastPausedAtMs = -1L
        lastNonOverlayResumePkg = null
        lastNonOverlayResumeTsMs = -1L
    }

    /**
     * Cong don theo tick cho cac phien dang mo; tra danh sach (package, giay)
     * can ghi.
     * - Dang cuoc goi (inCall): khong cong gi, chi day countedTo ve hien tai.
     * - Man hinh tat/khoa (screenUsableNow = false): chi cho phep [fullCountPkg]
     *   (media dang phat am thanh), cac phien khac chi day countedTo ve hien tai.
     * - Giu phan du mili-giay trong countedTo (from + sec * 1000) khi dang dem
     *   lien tuc de khong mat 0.5-1s moi tick 15s (tranh troi 2-4 phut/gio).
     */
    fun onTick(
        nowMs: Long,
        inCall: Boolean,
        fullCountPkg: String? = null,
        screenUsableNow: Boolean = true
    ): List<Pair<String, Long>> {
        if (inCall) {
            for (pkg in openSessions.keys) {
                val cur = countedTo[pkg] ?: nowMs
                if (nowMs > cur) countedTo[pkg] = nowMs
            }
            return emptyList()
        }
        val capMs = idleCapMs()
        val out = mutableListOf<Pair<String, Long>>()
        for ((pkg, start) in openSessions) {
            val from = countedTo[pkg] ?: start
            val isFullCount = pkg == fullCountPkg
            if (!screenUsableNow && !isFullCount) {
                if (nowMs > from) countedTo[pkg] = nowMs
                continue
            }
            val targetMs = when {
                isFullCount -> nowMs
                capMs >= 0L -> minOf(nowMs, capMs)
                else -> nowMs
            }
            if (pkg != ownPackage) {
                if (isFullCount && capMs >= 0L && from >= capMs) {
                    // Phien tinh-tron noi lai sau khoang idle dai: chi nhay moc,
                    // khong cong nguoc khoang idle.
                    if (nowMs > from) countedTo[pkg] = nowMs
                } else {
                    val diffMs = targetMs - from
                    val sec = if (diffMs >= 1000L) diffMs / 1000L else 0L
                    if (sec > 0) {
                        out.add(pkg to sec)
                        val advanced = from + sec * 1000L
                        // Neu da cham tran idle (nowMs >= capMs) thi dong moc dung o capMs.
                        countedTo[pkg] = if (!isFullCount && capMs >= 0L && nowMs >= capMs) {
                            maxOf(advanced, capMs)
                        } else {
                            advanced
                        }
                    } else if (!isFullCount && capMs >= 0L && nowMs >= capMs && capMs > from) {
                        countedTo[pkg] = capMs
                    }
                }
            } else {
                if (targetMs > from) countedTo[pkg] = targetMs
            }
        }
        // Dang phat media / dang choi game = dang dung: lam tuoi moc tuong
        // tac theo tick tinh-tron de khi tat, tran idle chay tu tick cuoi.
        if (fullCountPkg != null && fullCountPkg != ownPackage &&
            openSessions.containsKey(fullCountPkg) && nowMs > lastInteractionMs
        ) {
            lastInteractionMs = nowMs
        }
        return out
    }

    /** Package foreground hien tai: phien RESUMED gan nhat chua PAUSED. */
    fun currentForegroundPackage(): String? =
        openSessions.maxByOrNull { it.value }?.key

    private fun closePackage(pkg: String, tsMs: Long, inCall: Boolean): Long {
        openActivities.remove(pkg)
        inferredSessions.remove(pkg)
        val start = openSessions.remove(pkg)
        val counted = countedTo.remove(pkg)
        if (start == null || inCall || pkg == ownPackage || !screenUsable) return 0L
        val capMs = idleCapMs()
        val endMs = if (capMs >= 0L) minOf(tsMs, capMs) else tsMs
        val tail = (endMs - (counted ?: start)) / 1000
        return if (tail > 0) tail else 0L
    }

    private fun closeInferredExcept(
        keepPkg: String?,
        tsMs: Long,
        inCall: Boolean
    ): List<Pair<String, Long>> {
        val toClose = inferredSessions.filter { it != keepPkg }
        if (toClose.isEmpty()) return emptyList()
        val out = mutableListOf<Pair<String, Long>>()
        for (pkg in toClose) {
            val sec = closePackage(pkg, tsMs, inCall)
            if (sec > 0) out.add(pkg to sec)
        }
        return out
    }

    companion object {
        /**
         * Nguong idle (0.3.13): dem dung sau 5 phut lien tuc khong tuong tac;
         * 5 phut idle dau tien van tinh (dung ngu nghia OGK PC Minh da duyet).
         */
        const val IDLE_GRACE_MS = 5L * 60L * 1000L

        /**
         * Khoang lien ket giua ACTIVITY_PAUSED va SCREEN_NON_INTERACTIVE / KEYGUARD_SHOWN:
         * khi tat man hinh bang nut nguon, Android thuong ghi ACTIVITY_PAUSED truoc
         * SCREEN_NON_INTERACTIVE vai chuc mili-giay den vai giay.
         */
        const val SCREEN_OFF_PAUSE_CORRELATION_MS = 60_000L

        private const val DEFAULT_ACTIVITY = "*"

        /**
         * Cac lop phu he thong tam thoi khong duoc mo phien foreground, khong ghi de
         * game dang chay va khong xoa suspendedByScreenOff (mo rong 0.3.22).
         */
        val TRANSIENT_OVERLAY_PACKAGES: Set<String> = setOf(
            "com.android.systemui",
            "android",
            "com.samsung.android.app.aodservice",
            "com.samsung.android.game.gametools",
            "com.samsung.android.game.gos",
            "com.samsung.android.biometrics.app.setting",
            "com.samsung.android.bio.face.service",
            "com.samsung.android.app.cocktailbarservice",
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.google.android.gms",
            "com.android.incallui",
            "com.samsung.android.incallui",
            "com.samsung.android.honeyboard",
            "com.google.android.inputmethod.latin"
        )

        val DEFAULT_IGNORED_SUSPEND: Set<String> = TRANSIENT_OVERLAY_PACKAGES
    }
}
