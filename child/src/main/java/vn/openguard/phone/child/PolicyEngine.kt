package vn.openguard.phone.child

/**
 * Chinh sach quan ly thoi gian (thuan, khong phu thuoc Android - test JVM truc tiep).
 * dayOfWeek: 1=Thu 2 (Mon) .. 7=Chu nhat (Sun). startMin/endMin: phut trong ngay 0..1439.
 * Cua so qua nua dem: startMin > endMin (vd 21:00 -> 06:00 sang hom sau).
 */
data class Window(val dayOfWeek: Int, val startMin: Int, val endMin: Int)

data class Policy(val dailyLimitMin: Int, val windows: List<Window>, val version: Long)

enum class LockReason { QUOTA, WINDOW, MANUAL }

sealed class LockDecision {
    object Unlocked : LockDecision()
    data class Locked(val reason: LockReason) : LockDecision()
}

object PolicyEngine {

    /** Dang trong gio cam? Tinh ca phan sau nua dem cua cua so bat dau tu hom truoc. */
    fun isInForbiddenWindow(policy: Policy, dayOfWeek: Int, minuteOfDay: Int): Boolean =
        minutesUntilWindowEnd(policy, dayOfWeek, minuteOfDay) != null

    /**
     * So phut con lai cho den khi cua so cam hien tai ket thuc; null neu khong trong cua so nao.
     * Cua so thuong [startMin, endMin): dung moc endMin la da ra ngoai.
     * Cua so qua dem: phan toi thuoc ngay ghi trong Window, phan sang thuoc ngay ke tiep.
     */
    fun minutesUntilWindowEnd(policy: Policy, dayOfWeek: Int, minuteOfDay: Int): Int? {
        var best: Int? = null
        for (w in policy.windows) {
            if (w.startMin == w.endMin) continue // cua so rong
            val remain: Int? = when {
                w.startMin < w.endMin ->
                    if (w.dayOfWeek == dayOfWeek && minuteOfDay >= w.startMin && minuteOfDay < w.endMin)
                        w.endMin - minuteOfDay
                    else null
                else -> when {
                    // Phan toi, tren ngay bat dau cua so
                    w.dayOfWeek == dayOfWeek && minuteOfDay >= w.startMin ->
                        (1440 - minuteOfDay) + w.endMin
                    // Phan sang, tren ngay ke tiep (cua so bat dau tu hom truoc)
                    w.dayOfWeek == prevDay(dayOfWeek) && minuteOfDay < w.endMin ->
                        w.endMin - minuteOfDay
                    else -> null
                }
            }
            if (remain != null && (best == null || remain > best)) best = remain
        }
        return best
    }

    /**
     * Gio cong them khi MO KHOA (0.3.13) - NGUON DUY NHAT cho ca hai duong mo
     * khoa: PIN tren man hinh chan (BlockActivity) va lenh unlock tu app phu
     * huynh (LanServer). Minh chot 2026-11-21: mo khoa chi cong 15 phut (ban
     * cu cong 60 lam han muc nhay 60 -> 120 ma khong thu hoi duoc).
     */
    const val UNLOCK_EXTRA_MIN = 15

    /** Han muc hieu luc (giay) = han muc ngay + gio cong them hom nay. */
    fun effectiveLimitSec(policy: Policy, extraMinToday: Int): Long =
        (policy.dailyLimitMin + extraMinToday).coerceAtLeast(0).toLong() * 60L

    /** Gio cam duoc uu tien bao truoc; het han muc -> khoa QUOTA. Cham dung moc han muc la khoa. */
    fun evaluate(
        usedSecToday: Long,
        extraMinToday: Int,
        policy: Policy,
        dayOfWeek: Int,
        minuteOfDay: Int
    ): LockDecision {
        if (isInForbiddenWindow(policy, dayOfWeek, minuteOfDay)) {
            return LockDecision.Locked(LockReason.WINDOW)
        }
        if (usedSecToday >= effectiveLimitSec(policy, extraMinToday)) {
            return LockDecision.Locked(LockReason.QUOTA)
        }
        return LockDecision.Unlocked
    }

    /**
     * Quyet dinh khoa CUOI CUNG (module 3) = f(quyet dinh engine, khoa tay tu xa,
     * tam dung den moc pauseUntil). Thu tu uu tien:
     * 1) pause con hieu luc (pauseUntil > now) -> luon Unlocked: tam dung thang ca
     *    khoa tay, han muc va cua so cam.
     * 2) manualLocked -> Locked(MANUAL): khoa tay thang han muc/cua so.
     * 3) Con lai giu nguyen quyet dinh cua engine.
     * pauseUntil = 0 nghia la chua bao gio tam dung.
     */
    fun finalDecision(
        engineDecision: LockDecision,
        manualLocked: Boolean,
        pauseUntilEpochSec: Long,
        nowEpochSec: Long
    ): LockDecision {
        if (pauseUntilEpochSec > nowEpochSec) return LockDecision.Unlocked
        if (manualLocked) return LockDecision.Locked(LockReason.MANUAL)
        return engineDecision
    }

    /**
     * Cum trang thai cho the "Trang thai hom nay" (MainActivity) - thuan de
     * test JVM. Nguoi goi phai truyen QUYET DINH SONG (evaluate + finalDecision
     * tai thoi diem hien thi), KHONG truyen snapshot day_state.locked: ban cu
     * MainActivity anh xa moi ly do khong phai WINDOW thanh "da het gio" nen
     * khoa TAY bi dan nhan het gio - anh thuc dia 12:18 (con lai 193 phut ma
     * ghi "Dang khoa (da het gio)"). "Da het gio" chi danh cho QUOTA.
     */
    fun statusText(decision: LockDecision): String = when (decision) {
        is LockDecision.Unlocked -> "Đang mở"
        is LockDecision.Locked -> when (decision.reason) {
            LockReason.WINDOW -> "Đang khóa (đang trong giờ cấm)"
            LockReason.MANUAL -> "Đang khóa (khóa tay bởi phụ huynh)"
            LockReason.QUOTA -> "Đang khóa (đã hết giờ)"
        }
    }

    private fun prevDay(dayOfWeek: Int): Int = if (dayOfWeek == 1) 7 else dayOfWeek - 1
}
