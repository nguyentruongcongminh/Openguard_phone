package vn.openguard.phone.child

/**
 * Trang thai hien dien va cua so foreground truc tiep tu BlockAccessibilityService
 * kem trang thai chan doan bo dem gio cho MainActivity (0.3.19 -> 0.3.21).
 *
 * Luu y quan trong (0.3.21):
 * - TYPE_TOUCH_INTERACTION_START/END cua Android CHI phat khi bat che do
 *   Touch Exploration (TalkBack) va event.packageName thuong la null ->
 *   KHONG duoc dung lam cong tat nhanh tinh-tron cua game (gay loi 0 phut
 *   hoac dung sau 5 phut).
 * - TYPE_WINDOW_STATE_CHANGED (luon phat khi chuyen cua so hoac mo khoa vao
 *   lai game full man hinh, ke ca khi canRetrieveWindowContent="false") cung
 *   cap ten package cua so dang hien thi (activeWindowPkg) de UsageTracker
 *   doi chieu ngay lap tuc khi UsageStatsManager khong phat ACTIVITY_RESUMED.
 * - TYPE_VIEW_CLICKED/SCROLLED/FOCUSED cung cap moc tuong tac UI cho app thuong.
 */
object PresenceState {

    @Volatile
    var lastTouchMs: Long = 0L
        private set

    /** Package cua cua so nhan lan cham moi nhat (giu tuong thich 0.3.20). */
    @Volatile
    var lastTouchPkg: String? = null
        private set

    @Volatile
    var touchChannelSeen: Boolean = false
        private set

    @Volatile
    var serviceConnected: Boolean = false

    /** Package cua cua so ung dung dang o foreground theo Accessibility (0.3.21). */
    @Volatile
    var activeWindowPkg: String? = null
        private set

    @Volatile
    var activeWindowClass: String? = null
        private set

    @Volatile
    var activeWindowTsMs: Long = 0L
        private set

    /** Moc tuong tac UI gan nhat (click/scroll/focus tu Accessibility). */
    @Volatile
    var lastUiInteractionMs: Long = 0L
        private set

    @Volatile
    var lastUiInteractionPkg: String? = null
        private set

    // --- Chan doan bo dem gio (hien tren MainActivity de kiem chung may that) ---

    @Volatile
    var diagForegroundPkg: String? = null

    @Volatile
    var diagSource: String = "chưa có"

    @Volatile
    var diagCategory: String = "-"

    @Volatile
    var diagScreenState: String = "-"

    @Volatile
    var diagLastRecovery: String? = null

    @Volatile
    var diagLastTickMs: Long = 0L

    fun recordTouch(tsMs: Long, pkg: String? = null) {
        if (tsMs >= lastTouchMs) {
            lastTouchMs = tsMs
            if (pkg != null) lastTouchPkg = pkg
        }
        touchChannelSeen = true
    }

    fun recordForegroundWindow(pkg: String, className: String, tsMs: Long) {
        if (tsMs >= activeWindowTsMs) {
            activeWindowPkg = pkg
            activeWindowClass = className
            activeWindowTsMs = tsMs
        }
        if (tsMs >= lastUiInteractionMs) {
            lastUiInteractionMs = tsMs
            lastUiInteractionPkg = pkg
        }
    }

    fun recordUiInteraction(tsMs: Long, pkg: String? = null) {
        if (tsMs >= lastUiInteractionMs) {
            lastUiInteractionMs = tsMs
            if (pkg != null) lastUiInteractionPkg = pkg
        }
    }
}
