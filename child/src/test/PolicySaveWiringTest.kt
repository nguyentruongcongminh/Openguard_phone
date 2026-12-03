package vn.openguard.phone.child

import java.io.File
import kotlin.system.exitProcess

/**
 * Test hoi quy 0.3.14: CHOT DUONG LUU CHINH SACH (wiring) - theo tien le
 * ApiLevelScanTest, vi duong luu chay qua Android Context/SQLite nen JVM
 * khong thuc thi truc tiep duoc; test nay quet ma nguon de loi "sot mot
 * duong luu" khong bao gio quay lai lang le.
 *
 * Loi thuc dia (Minh, anh chup app be 0.3.13 luc 12:18 2026-11-21): dot
 * 0.3.13 chi noi UsageDb.resetExtra vao handler set_policy cua LanServer
 * (lenh tu app phu huynh). Nut "LUU HAN MUC" cuc bo tren app be
 * (MainActivity.saveLimit) goi PolicyStore.save ma KHONG reset -> luu lai
 * 60 van hien "195 phut = 60 goc + 135 cong them".
 *
 * Nguyen tac sau sua: PolicyStore.save la DIEM GHI CHINH SACH DUY NHAT cua
 * agent va tu no reset extra hom nay; moi duong luu (LAN, nut han muc,
 * them/xoa cua so cam) deu di qua no nen ke thua ngu nghia "dat lai gioi
 * han thi xoa cong them" ma khong duong nao sot duoc.
 */
private var pass = 0
private var fail = 0

private fun check(name: String, cond: Boolean) {
    if (cond) { pass++; println("PASS: $name") }
    else { fail++; println("FAIL: $name") }
}

/** Tim thu muc goc project: uu tien -Dogp.root, khong thi di len tu cwd. */
private fun findProjectRoot(): File? {
    System.getProperty("ogp.root")?.let { p ->
        val f = File(p)
        if (File(f, "child/src/main/java").isDirectory) return f
    }
    var dir: File? = File("").absoluteFile
    repeat(8) {
        val d = dir ?: return null
        if (File(d, "child/src/main/java").isDirectory &&
            File(d, "parent/src/main/java").isDirectory
        ) return d
        dir = d.parentFile
    }
    return null
}

/** Trich than cua mot ham (tu "fun <name>" den ham ke tiep cung cap). */
private fun functionBody(source: String, name: String): String? {
    val start = source.indexOf("fun $name(")
    if (start < 0) return null
    val rest = source.substring(start)
    val next = Regex("\n    fun |\n    private fun |\n    override fun ").find(rest, 1)
    return if (next != null) rest.substring(0, next.range.first) else rest
}

fun main() {
    val root = findProjectRoot()
    check("tim thay thu muc goc project (child/ + parent/)", root != null)
    if (root == null) {
        println("TONG: ${pass + fail} case, PASS=$pass, FAIL=$fail")
        exitProcess(1)
    }
    val childMain = File(root, "child/src/main/java/vn/openguard/phone/child")
    val policyStoreSrc = File(childMain, "PolicyStore.kt").readText()
    val mainActivitySrc = File(childMain, "MainActivity.kt").readText()
    val lanServerSrc = File(childMain, "LanServer.kt").readText()

    // 1) Diem ghi duy nhat tu reset extra: than PolicyStore.save PHAI chua
    //    resetExtra. Ban 0.3.13 FAIL o day (save khong reset; chi handler
    //    LAN reset rieng) - dung loi Minh gap tren may be.
    val saveBody = functionBody(policyStoreSrc, "save")
    check("PolicyStore.save ton tai", saveBody != null)
    check(
        "0.3.14: PolicyStore.save tu reset extra hom nay (moi duong luu ke thua)",
        saveBody != null && saveBody.contains("resetExtra")
    )

    // 2) Khong duong nao ghi thang vao prefs chinh sach ngoai PolicyStore:
    //    khoa prefs chi xuat hien trong PolicyStore.kt.
    val childFiles = childMain.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    val prefsLeaks = childFiles.filter { f ->
        f.name != "PolicyStore.kt" &&
            (f.readText().contains("ogphone_policy") || f.readText().contains("policy_json"))
    }
    check("khong file nao ngoai PolicyStore cham vao prefs chinh sach", prefsLeaks.isEmpty())

    // 3) Cac diem goi luu da biet deu qua choke point PolicyStore.save:
    //    nut Luu han muc (saveLimit), them/xoa cua so (MainActivity) va
    //    handler set_policy (LanServer).
    val saveLimitBody = functionBody(mainActivitySrc, "saveLimit")
    check(
        "nut LUU HAN MUC (MainActivity.saveLimit) luu qua PolicyStore.save",
        saveLimitBody != null && saveLimitBody.contains("PolicyStore.save(")
    )
    check(
        "MainActivity co 3 diem luu qua PolicyStore.save (han muc + them/xoa cua so)",
        Regex("PolicyStore\\.save\\(").findAll(mainActivitySrc).count() == 3
    )
    check(
        "LanServer set_policy luu qua PolicyStore.save",
        lanServerSrc.contains("PolicyStore.save(")
    )

    println("TONG: ${pass + fail} case, PASS=$pass, FAIL=$fail")
    exitProcess(if (fail == 0) 0 else 1)
}
