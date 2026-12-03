package vn.openguard.phone.child

import kotlin.system.exitProcess

/**
 * Test JVM thu cong cho CrashFormat (SUA VONG 6, 0.3.9): dinh dang ban ghi
 * crash ma CrashLog ghi xuong dia khi tien trinh sap - phai chua du moc
 * nhan dien (thoi diem, phien ban app, thread, class + message cua ngoai
 * le), stack bi cat o MAX_STACK_LINES dong, va cause duoc liet ke rieng.
 * CrashFormat la code thuan JVM (khong cham API Android) nen test duoc
 * o day; phan cai handler + SharedPreferences nam o CrashLog (vo Android).
 */
private var pass = 0
private var fail = 0

private fun check(name: String, cond: Boolean) {
    if (cond) { pass++; println("PASS: $name") }
    else { fail++; println("FAIL: $name") }
}

/** Dung mot ngoai le co stack sau tuy y (gan stackTrace truc tiep). */
private fun fakeError(message: String?, frames: Int, cause: Throwable? = null): Throwable {
    val e = IllegalStateException(message, cause)
    e.stackTrace = Array(frames) { i ->
        StackTraceElement("vn.fake.Klass$i", "method$i", "File$i.kt", i + 1)
    }
    return e
}

fun main() {
    val at = 1_763_000_000_000L // moc thoi gian co dinh

    // 1. Dong tieu de: co thoi diem dinh dang, phien ban app, ten thread.
    val r1 = CrashFormat.format(at, "main", fakeError("boom", 3), "0.3.9")
    val head = r1.lines().first()
    check(
        "tieu de co thoi diem + phien ban + thread",
        head.matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2} · app 0\\.3\\.9 · thread main"))
    )

    // 2. Dong thu hai: class + message cua ngoai le.
    check(
        "dong 2 la class + message",
        r1.lines()[1] == "java.lang.IllegalStateException: boom"
    )

    // 3. Stack ngan: giu du 3 dong "at ...", khong co dong cat.
    check(
        "stack ngan giu du, khong cat",
        r1.lines().count { it.startsWith("at ") } == 3 && !r1.contains("cat ")
    )

    // 4. Stack dai (40 dong): cat dung MAX_STACK_LINES va ghi chu so dong bi cat.
    val r4 = CrashFormat.format(at, "bg", fakeError("deep", 40), "0.3.9")
    check(
        "stack dai cat o MAX_STACK_LINES",
        r4.lines().count { it.startsWith("at ") } == CrashFormat.MAX_STACK_LINES
    )
    check(
        "stack dai ghi chu so dong bi cat",
        r4.contains("cat ${40 - CrashFormat.MAX_STACK_LINES} dong stack con lai")
    )

    // 5. Message null -> placeholder, khong nem NullPointer, khong in "null".
    val r5 = CrashFormat.format(at, "main", fakeError(null, 1), "0.3.9")
    check(
        "message null -> placeholder",
        r5.lines()[1] == "java.lang.IllegalStateException: (khong co thong diep)"
    )

    // 6. Cause: liet ke mot dong "<- cause: class: message" cho cause truc tiep.
    val cause = IllegalArgumentException("goc re")
    val r6 = CrashFormat.format(at, "main", fakeError("ngoai", 2, cause), "0.3.9")
    check(
        "cause duoc liet ke rieng",
        r6.lines().any { it == "<- cause: java.lang.IllegalArgumentException: goc re" }
    )

    // 7. Ngoai le that (throw/catch that): dinh dang duoc, co dong stack that.
    val real = try {
        throw RuntimeException("loi that")
    } catch (e: RuntimeException) {
        e
    }
    val r7 = CrashFormat.format(at, "main", real, "0.3.9")
    check(
        "ngoai le that dinh dang duoc",
        r7.contains("java.lang.RuntimeException: loi that") &&
            r7.lines().any { it.startsWith("at vn.openguard") }
    )

    println("TONG: ${pass + fail} case, PASS=$pass, FAIL=$fail")
    exitProcess(if (fail == 0) 0 else 1)
}
