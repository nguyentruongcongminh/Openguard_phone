package vn.openguard.phone.child

/**
 * NGUON SU THAT DUY NHAT cho "package duoc mien tru thuc thi khoa" (sua loi lockout
 * 2026-11-20: phu huynh bi khoa ngoai ca app agent cua chinh minh).
 * Moi duong thuc thi (BlockAccessibilityService, vong relock cua AgentService) PHAI
 * hoi qua ham nay truoc khi hanh dong - khong duoc tu liet ke package o noi khac.
 * File THUAN (khong import android.*) de test JVM truc tiep; package goi dien mac dinh
 * do noi goi (LockEnforcer) lay tu TelecomManager roi truyen vao.
 */
object ExemptPackages {

    /** Package cua chinh app agent - mien tru tuyet doi, khong bao gio bi khoa/chan. */
    const val OWN_PACKAGE = "vn.openguard.phone.child"

    private val ALWAYS_EXEMPT = setOf(
        OWN_PACKAGE,
        "com.android.systemui",          // man hinh khoa / thanh trang thai / goi khan cap
        "com.android.incallui",          // giao dien cuoc goi (AOSP)
        "com.samsung.android.incallui"   // giao dien cuoc goi (Samsung)
    )

    /**
     * pkg co duoc mien tru khong. defaultDialerPackage: app goi dien mac dinh cua may
     * (lay tu TelecomManager o noi goi), null neu khong xac dinh duoc.
     * pkg null (khong ro foreground) -> KHONG mien tru.
     */
    fun isExempt(pkg: String?, defaultDialerPackage: String?): Boolean {
        if (pkg == null) return false
        if (pkg in ALWAYS_EXEMPT) return true
        return defaultDialerPackage != null && pkg == defaultDialerPackage
    }
}
