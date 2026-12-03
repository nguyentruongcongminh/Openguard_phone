package vn.openguard.phone.child

import kotlin.system.exitProcess

/**
 * Test JVM thu cong cho InterceptDecider (sua loi VONG LAP man hinh chan 0.3.1,
 * loi that tren Note 10+ 2026-11-20 13:13): bam "Phu huynh mo khoa" -> AlertDialog
 * PIN bi AccessibilityService cu finish (cua so dialog bi coi la cua so agent khac)
 * va bi phu lai boi cua so ban phim Samsung (khong mien tru) -> loop lien tuc.
 * InterceptDecider la ham quyet dinh thuan duy nhat cho startActivity/dismiss cua
 * BlockAccessibilityService.
 */
private var pass = 0
private var fail = 0

private fun check(name: String, cond: Boolean) {
    if (cond) { pass++; println("PASS: $name") }
    else { fail++; println("FAIL: $name") }
}

fun main() {
    val own = "vn.openguard.phone.child"
    val ownBlock = "vn.openguard.phone.child.BlockActivity"
    val ownMain = "vn.openguard.phone.child.MainActivity"
    val game = "com.example.game"
    val launcher = "com.sec.android.app.launcher"
    val systemui = "com.android.systemui"
    val dialer = "com.sec.android.app.telephonyui"
    val ime = "com.samsung.android.honeyboard"
    val dialogClass = "android.app.AlertDialog"
    val toastClass = "android.widget.Toast"

    // --- shouldIntercept ---
    check("intercept: blockShowing=true + foreground game -> KHONG (dang o trang khoa)",
        !InterceptDecider.shouldIntercept(true, true, game, "com.example.game.MainActivity", ime, dialer))
    check("intercept: blockShowing=true + foreground IME -> KHONG",
        !InterceptDecider.shouldIntercept(true, true, ime, "com.samsung.android.honeyboard.HoneyBoardService", ime, dialer))
    check("intercept: foreground la IME (blockShowing=false) -> KHONG",
        !InterceptDecider.shouldIntercept(true, false, ime, "com.samsung.android.honeyboard.HoneyBoardService", ime, dialer))
    check("intercept: foreground la chinh BlockActivity -> KHONG",
        !InterceptDecider.shouldIntercept(true, false, own, ownBlock, ime, dialer))
    check("intercept: foreground la MainActivity cua agent -> KHONG (mien tru)",
        !InterceptDecider.shouldIntercept(true, false, own, ownMain, ime, dialer))
    check("intercept: foreground systemui -> KHONG",
        !InterceptDecider.shouldIntercept(true, false, systemui, "com.android.systemui.SystemUIService", ime, dialer))
    check("intercept: foreground app goi dien mac dinh -> KHONG",
        !InterceptDecider.shouldIntercept(true, false, dialer, "com.sec.android.app.telephonyui.MainActivity", ime, dialer))
    check("intercept: game + dang khoa + blockShowing=false -> CO can thiep",
        InterceptDecider.shouldIntercept(true, false, game, "com.example.game.MainActivity", ime, dialer))
    check("intercept: launcher + dang khoa + blockShowing=false -> CO can thiep",
        InterceptDecider.shouldIntercept(true, false, launcher, "com.sec.android.app.launcher.Launcher", ime, dialer))
    check("intercept: chua khoa (locked=false) + game -> KHONG",
        !InterceptDecider.shouldIntercept(false, false, game, "com.example.game.MainActivity", ime, dialer))
    check("intercept: foregroundPkg null -> KHONG (khong xac dinh duoc)",
        !InterceptDecider.shouldIntercept(true, false, null, null, ime, dialer))
    check("intercept: imePkg null + game -> CO can thiep (khong ro IME thi theo mien tru)",
        InterceptDecider.shouldIntercept(true, false, game, "com.example.game.MainActivity", null, dialer))

    // --- shouldDismissBlock ---
    check("dismiss: MainActivity that cua agent + dang khoa -> CO ha man hinh chan",
        InterceptDecider.shouldDismissBlock(true, own, ownMain))
    check("dismiss: cua so AlertDialog cua chinh BlockActivity -> KHONG (case vong lap cu)",
        !InterceptDecider.shouldDismissBlock(true, own, dialogClass))
    check("dismiss: cua so Toast cua chinh agent -> KHONG (case vong lap cu)",
        !InterceptDecider.shouldDismissBlock(true, own, toastClass))
    check("dismiss: chinh BlockActivity -> KHONG",
        !InterceptDecider.shouldDismissBlock(true, own, ownBlock))
    check("dismiss: package khac (game) -> KHONG",
        !InterceptDecider.shouldDismissBlock(true, game, "com.example.game.MainActivity"))
    check("dismiss: chua khoa -> KHONG",
        !InterceptDecider.shouldDismissBlock(false, own, ownMain))

    println("TONG: ${pass + fail} case, PASS=$pass, FAIL=$fail")
    if (fail > 0) exitProcess(1)
}
