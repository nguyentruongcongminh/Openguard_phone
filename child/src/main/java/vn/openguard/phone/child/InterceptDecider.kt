package vn.openguard.phone.child

/**
 * HAM QUYET DINH THUAN cho BlockAccessibilityService (sua loi vong lap man hinh
 * chan 0.3.1, loi that tren Note 10+ 2026-11-20 13:13).
 *
 * Loi cu: BlockActivity dung AlertDialog + EditText de nhap PIN. Khi hop thoai
 * hien, hai loai su kien TYPE_WINDOW_STATE_CHANGED cung pha:
 *  (a) cua so AlertDialog: package = chinh agent, class = "android.app.AlertDialog"
 *      -> service cu coi la "phu huynh mo cua so khac cua agent" va goi dismissBlock()
 *      -> finish BlockActivity -> hop thoai PIN bi huy ngay khi vua mo.
 *  (b) cua so ban phim Samsung (IME): package = com.samsung.android.honeyboard,
 *      KHONG nam trong ExemptPackages -> service cu goi bringBlockToFront()
 *      -> BlockActivity phu len tren hop thoai/ban phim.
 * Ca hai tao vong lap: bam "Phu huynh mo khoa" -> trang khoa phu lai lien tuc,
 * khong bao gio nhap duoc PIN.
 *
 * File THUAN (khong import android.*) de test JVM truc tiep. Moi quyet dinh
 * startActivity/dismiss cua BlockAccessibilityService PHAI di qua day.
 */
object InterceptDecider {

    /**
     * Co keo BlockActivity len foreground khong. CHI can thiep khi dong thoi:
     * dang khoa, man hinh chan CHUA o foreground (blockShowing = false),
     * cua so foreground khong phai chinh BlockActivity, khong phai cua so IME,
     * va package foreground khong duoc mien tru (ExemptPackages).
     * foregroundPkg null (khong xac dinh duoc) -> khong can thiep.
     */
    fun shouldIntercept(
        locked: Boolean,
        blockShowing: Boolean,
        foregroundPkg: String?,
        foregroundClass: String?,
        imePkg: String?,
        defaultDialer: String?
    ): Boolean {
        if (!locked) return false
        if (blockShowing) return false
        if (foregroundPkg == null) return false
        if (foregroundClass != null && foregroundClass.endsWith("BlockActivity")) return false
        if (imePkg != null && foregroundPkg == imePkg) return false
        if (ExemptPackages.isExempt(foregroundPkg, defaultDialer)) return false
        return true
    }

    /**
     * Co ha BlockActivity xuong (dismissBlock) khong. CHI khi cua so foreground la
     * MainActivity that cua agent (phu huynh tu mo app agent trong luc dang khoa).
     * TUYET DOI khong dismiss vi cac cua so phu cua chinh BlockActivity nhu
     * AlertDialog (android.app.AlertDialog), Toast (android.widget.Toast) hay
     * panel noi bo - do chinh la duong gay vong lap cu.
     * Khong dung blockShowing o day: khi MainActivity da la cua so foreground thi
     * BlockActivity theo dinh nghia khong con o tren cung, con co trang thai cua
     * no co the tre hon su kien accessibility mot nhip.
     */
    fun shouldDismissBlock(
        locked: Boolean,
        foregroundPkg: String?,
        foregroundClass: String?
    ): Boolean {
        if (!locked) return false
        if (foregroundPkg != ExemptPackages.OWN_PACKAGE) return false
        if (foregroundClass == null) return false
        return foregroundClass.endsWith("MainActivity")
    }
}
