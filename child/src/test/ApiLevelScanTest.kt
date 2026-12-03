package vn.openguard.phone.child

import java.io.File
import kotlin.system.exitProcess

/**
 * Test hoi quy VONG 7 (0.3.10): quet MA NGUON SAN XUAT cua ca hai app
 * (child/src/main + parent/src/main) va FAIL neu thay loi goi Java/Android
 * API moi hon minSdk 30 ma khong co bao ve Build.VERSION.
 *
 * Ly do co test nay: pipeline build thu cong (kotlinc + d8) khong co lint
 * API, con test JVM chay tren JDK 17 - ca hai deu "khong thay" cac method
 * chi co o API moi. Tren may that (Android 11/12) mot loi goi nhu vay no
 * thanh NoSuchMethodError (Error) ngay tai ket noi dau tien va giet ca
 * tien trinh agent - dung crash ma CrashLog cua 0.3.9 ghi lai duoc
 * (HttpRequestReader dung ham toString nhan Charset cua
 * ByteArrayOutputStream, API 33). Test nay la chot chan de lop loi do
 * khong bao gio quay lai lang le.
 *
 * Chu y pham vi: chi quet src/main (code dua vao APK). Code trong src/test
 * chi chay tren JVM nen khong bi quet - ban than file test nay chua cac
 * mau cam duoi dang regex.
 *
 * Cac mau trong giong nhung DUOC PHEP (stdlib Kotlin, an toan moi API,
 * da ra soat vong 7 va khong nam trong danh sach cam):
 * - String(bytes, Charsets.UTF_8), String.toByteArray(Charsets.UTF_8)
 *   (di qua String.getBytes(Charset) - API 1).
 * - Collection/Enumeration .toList() cua Kotlin (khac Stream.toList()).
 * - CharSequence.repeat(n) cua Kotlin (khac String.repeat cua Java 11 -
 *   ma nguon Kotlin goi .repeat() deu di qua stdlib).
 * - Charsets, uppercase()/lowercase(), Char.code - stdlib Kotlin.
 */
private var pass = 0
private var fail = 0

private fun check(name: String, cond: Boolean) {
    if (cond) { pass++; println("PASS: $name") }
    else { fail++; println("FAIL: $name") }
}

/** Mot mau cam: regex + nhan giai thich (API yeu cau). */
private data class Forbidden(val regex: Regex, val label: String)

private val FORBIDDEN = listOf(
    Forbidden(Regex("""\.toString\(\s*Charsets\."""), "OutputStream.toString(Charset) - API 33"),
    Forbidden(Regex("""\.toString\(\s*Charset"""), "toString(Charset) - API 33"),
    Forbidden(Regex("""\.toString\(\s*java\.nio\.charset"""), "toString(Charset) FQ - API 33"),
    Forbidden(Regex("""\bList\.of\s*\("""), "List.of - Java 9, khong co tren Android <= 33"),
    Forbidden(Regex("""\bMap\.of\s*\("""), "Map.of - Java 9, khong co tren Android <= 33"),
    Forbidden(Regex("""\bSet\.of\s*\("""), "Set.of - Java 9, khong co tren Android <= 33"),
    Forbidden(Regex("""\bList\.copyOf\s*\("""), "List.copyOf - Java 10"),
    Forbidden(Regex("""\bMap\.copyOf\s*\("""), "Map.copyOf - Java 10"),
    Forbidden(Regex("""\bSet\.copyOf\s*\("""), "Set.copyOf - Java 10"),
    Forbidden(Regex("""java\.nio\.file"""), "java.nio.file - khong co tren Android"),
    Forbidden(Regex("""java\.util\.stream"""), "java.util.stream - tranh (Stream.toList la Java 16)"),
    Forbidden(Regex("""\.stream\s*\(\s*\)"""), "stream() - tranh (kem theo toList Java 16)"),
    Forbidden(Regex("""\.readAllBytes\s*\("""), "InputStream.readAllBytes - Java 9 / API 33"),
    Forbidden(Regex("""\.transferTo\s*\("""), "InputStream.transferTo - Java 9 / API 34"),
    Forbidden(Regex("""\.readNBytes\s*\("""), "InputStream.readNBytes - Java 9 / API 33"),
    Forbidden(Regex("""\.formatted\s*\("""), "String.formatted - Java 15"),
    Forbidden(Regex("""\.strip\s*\("""), "String.strip - Java 11 / API 34"),
    Forbidden(Regex("""requireNonNullElse"""), "Objects.requireNonNullElse - Java 9"),
    Forbidden(Regex("""\bHexFormat\b"""), "java.util.HexFormat - Java 17"),
    Forbidden(Regex("""onSpinWait"""), "Thread.onSpinWait - Java 9"),
    Forbidden(Regex("""ofNullable"""), "Optional/Stream.ofNullable - Java 9"),
    Forbidden(Regex("""java\.util\.Optional"""), "java.util.Optional - tranh dung trong app"),
    Forbidden(Regex("""\bOptional\.of\s*\("""), "Optional.of - tranh dung trong app"),
    Forbidden(Regex("""\bOptional\.empty\s*\("""), "Optional.empty - tranh dung trong app")
)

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

fun main() {
    val root = findProjectRoot()
    check("tim thay thu muc goc project (child/ + parent/)", root != null)
    if (root == null) {
        println("TONG: ${pass + fail} case, PASS=$pass, FAIL=$fail")
        exitProcess(1)
    }

    val childFiles = File(root, "child/src/main/java").walkTopDown()
        .filter { it.isFile && it.extension == "kt" }.toList()
    val parentFiles = File(root, "parent/src/main/java").walkTopDown()
        .filter { it.isFile && it.extension == "kt" }.toList()
    check("quet duoc ma nguon child (${childFiles.size} file >= 20)", childFiles.size >= 20)
    check("quet duoc ma nguon parent (${parentFiles.size} file >= 5)", parentFiles.size >= 5)

    var violations = 0
    for (file in childFiles + parentFiles) {
        val rel = file.relativeTo(root).path
        file.readLines().forEachIndexed { idx, line ->
            for (f in FORBIDDEN) {
                if (f.regex.containsMatchIn(line)) {
                    violations++
                    fail++
                    println("FAIL: $rel:${idx + 1}: ${f.label} :: ${line.trim().take(100)}")
                    break // mot dong chi tinh mot vi pham (mau dau tien khop)
                }
            }
        }
    }
    check(
        "khong co loi goi API > minSdk 30 trong ${childFiles.size + parentFiles.size} file nguon",
        violations == 0
    )

    println("TONG: ${pass + fail} case, PASS=$pass, FAIL=$fail")
    exitProcess(if (fail == 0) 0 else 1)
}
