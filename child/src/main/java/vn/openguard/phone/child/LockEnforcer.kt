package vn.openguard.phone.child

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.telecom.TelecomManager

/**
 * Thuc thi trang thai khoa (kien truc v0.2 muc 3):
 * lop 1 lockNow() qua Device Admin, lop 2 BlockActivity toan man hinh,
 * lop 3 AgentService tu lockNow() lai khi man hinh bi mo trong luc dang khoa.
 * Trang thai khoa giu trong bo nho (volatile) de AccessibilityService doc nhanh moi su kien;
 * ban ben nam trong bang day_state do AgentService ghi.
 */
object LockEnforcer {

    @Volatile
    var isLocked: Boolean = false

    @Volatile
    var reason: LockReason? = null

    /**
     * BlockActivity dang o foreground (tu set true o onResume / false o onPause).
     * InterceptDecider + vong relock cua AgentService dung co nay de TUYET DOI
     * khong tu phu len / khoa lai chinh man hinh chan (sua loi vong lap 0.3.1:
     * hop thoai PIN va ban phim trong BlockActivity bi service cu pha lien tuc).
     */
    @Volatile
    var isBlockShowing: Boolean = false

    fun enterLock(context: Context, lockReason: LockReason) {
        isLocked = true
        reason = lockReason
        lockNow(context)
        bringBlockToFront(context)
    }

    fun exitLock() {
        isLocked = false
        reason = null
        // BlockActivity tu finish khi thay co nay tat (kiem tra dinh ky 2 giay + onResume).
    }

    fun lockNow(context: Context) {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val cn = ComponentName(context, AdminReceiver::class.java)
        if (dpm.isAdminActive(cn)) {
            runCatching { dpm.lockNow() }
        }
    }

    fun bringBlockToFront(context: Context) {
        val intent = Intent(context, BlockActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        )
        runCatching { context.startActivity(intent) }
    }

    /** Package app goi dien mac dinh cua may (null neu khong xac dinh duoc). */
    fun defaultDialerPackage(context: Context): String? = runCatching {
        (context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).defaultDialerPackage
    }.getOrNull()

    /**
     * App duoc phep o foreground khi dang khoa - uy quyen hoan toan cho ExemptPackages
     * (nguon su that duy nhat, sua loi lockout 2026-11-20); ham nay chi bo sung
     * package goi dien mac dinh lay tu TelecomManager cua may.
     */
    fun isAllowedPackage(context: Context, pkg: String): Boolean =
        ExemptPackages.isExempt(pkg, defaultDialerPackage(context))

    /**
     * Ha man hinh chan xuong (finish BlockActivity dang hien) ma KHONG doi trang thai
     * khoa: dung khi phu huynh dang mo chinh app agent - agent phai dung duoc binh
     * thuong ngay ca khi dang khoa. Roi khoi agent, Accessibility se keo man hinh
     * chan tro lai vi isLocked van true.
     */
    fun dismissBlock() {
        BlockActivity.activeInstance?.let { activity ->
            activity.runOnUiThread { if (!activity.isFinishing) activity.finish() }
        }
    }
}
