package vn.openguard.phone.child

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * Dich vu tro nang kiem 2 nhiem vu:
 * 1) Theo doi cua so foreground & tuong tac UI truc tiep (0.3.21 -> 0.3.22):
 *    - TYPE_WINDOW_STATE_CHANGED: ghi nhan package cua so ung dung dang hien
 *      vao PresenceState TRUOC khi kiem tra LockEnforcer.isLocked, giup
 *      UsageTracker nhan dien ngay game full man hinh sau khi mo khoa man hinh
 *      ke ca khi UsageStatsManager khong phat ACTIVITY_RESUMED moi.
 *    - Loc sach lop phu he thong / sinh trac hoc / Game Booster / Play Services /
 *      cac package khong co launcher icon de khong ghi de game khi vua mo khoa.
 *    - TYPE_VIEW_CLICKED / SCROLLED / FOCUSED: ghi moc tuong tac UI cho app thuong.
 *    - TYPE_TOUCH_INTERACTION_START / END: van ghi nhan neu may bat Touch Exploration.
 * 2) Giu man hinh chan o tren cung khi dang LOCKED (lop 2, kien truc v0.2 muc 3):
 *    MOI quyet dinh startActivity / dismiss deu di qua InterceptDecider thuan.
 */
class BlockAccessibilityService : AccessibilityService() {

    private var lastBringUpMs = 0L
    private val trackableCache = mutableMapOf<String, Boolean>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        PresenceState.serviceConnected = true
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        PresenceState.serviceConnected = false
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        val nowMs = System.currentTimeMillis()
        if (type == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START ||
            type == AccessibilityEvent.TYPE_TOUCH_INTERACTION_END
        ) {
            PresenceState.recordTouch(
                nowMs,
                event.packageName?.toString()
            )
            return
        }
        if (type == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            type == AccessibilityEvent.TYPE_VIEW_SCROLLED ||
            type == AccessibilityEvent.TYPE_VIEW_FOCUSED
        ) {
            val uiPkg = event.packageName?.toString()
            if (uiPkg == null || !isTransientOverlay(uiPkg, "", defaultImePackage())) {
                PresenceState.recordUiInteraction(nowMs, uiPkg)
            }
            return
        }
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val className = event.className?.toString().orEmpty()
        val imePkg = defaultImePackage()

        // 0.3.21 -> 0.3.22: ghi nhan cua so ung dung dang o foreground TRUOC nhanh kiem tra
        // khoa (loc bo lop phu he thong/sinh trac hoc/ban phim/Toast/Game Booster de khong
        // ghi de game dang choi khi vua mo khoa).
        if (!isTransientOverlay(pkg, className, imePkg)) {
            PresenceState.recordForegroundWindow(pkg, className, nowMs)
        }

        if (!LockEnforcer.isLocked) return

        // Phu huynh tu mo app agent (MainActivity that): ha man hinh chan xuong.
        if (InterceptDecider.shouldDismissBlock(true, pkg, className)) {
            LockEnforcer.dismissBlock()
            return
        }

        val intercept = InterceptDecider.shouldIntercept(
            locked = true,
            blockShowing = LockEnforcer.isBlockShowing,
            foregroundPkg = pkg,
            foregroundClass = className,
            imePkg = imePkg,
            defaultDialer = LockEnforcer.defaultDialerPackage(this)
        )
        if (!intercept) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastBringUpMs < 1000) return
        lastBringUpMs = now
        LockEnforcer.bringBlockToFront(this)
    }

    private fun isTransientOverlay(pkg: String, className: String, imePkg: String?): Boolean {
        if (pkg in SessionLedger.TRANSIENT_OVERLAY_PACKAGES) return true
        if (imePkg != null && pkg == imePkg) return true
        if (className == "android.widget.Toast" || className.contains("PopupWindow")) return true
        // Chinh agent va Launcher luon duoc ghi nhan de nhan biet phu huynh vao app hoac be ve man hinh chinh.
        if (pkg == packageName || isHomeLauncher(pkg)) return false
        return !isLaunchableOrKnownApp(pkg)
    }

    private fun isHomeLauncher(pkg: String): Boolean = runCatching {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val ri = packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        ri?.activityInfo?.packageName == pkg
    }.getOrDefault(false)

    private fun isLaunchableOrKnownApp(pkg: String): Boolean {
        if (GamePackages.isGameApp(this, pkg) || MediaPackages.isKnownMediaApp(pkg)) return true
        synchronized(trackableCache) { trackableCache[pkg]?.let { return it } }
        val launchable = runCatching {
            packageManager.getLaunchIntentForPackage(pkg) != null
        }.getOrElse { return true }
        synchronized(trackableCache) { trackableCache[pkg] = launchable }
        return launchable
    }

    /** Package cua ban phim mac dinh (vd com.samsung.android.honeyboard). */
    private fun defaultImePackage(): String? = runCatching {
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.substringBefore('/')
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()

    override fun onInterrupt() {
    }
}
