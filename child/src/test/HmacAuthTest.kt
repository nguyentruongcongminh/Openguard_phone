package vn.openguard.phone.child

import kotlin.system.exitProcess

/**
 * Test JVM thu cong cho HmacAuth (module 3): vong ky -> xac thuc cua kenh LAN.
 * Chay bang kotlinc + java nhu PolicyEngineTest.
 */
private var pass = 0
private var fail = 0

private fun check(name: String, cond: Boolean) {
    if (cond) { pass++; println("PASS: $name") }
    else { fail++; println("FAIL: $name") }
}

fun main() {
    val secret = "0123456789abcdef".repeat(4) // 32 byte dang hex (64 ky tu)
    val now = 1_700_000_000L
    val body = "{\"type\":\"lock_now\"}"

    val sig = HmacAuth.sign(secret, now, "POST", "/command", body)
    check("ky dung -> verify true",
        HmacAuth.verify(secret, now, "POST", "/command", body, sig, now))
    check("sai body -> verify false",
        !HmacAuth.verify(secret, now, "POST", "/command", "{\"type\":\"unlock\"}", sig, now))
    check("sai method -> verify false",
        !HmacAuth.verify(secret, now, "GET", "/command", body, sig, now))
    check("sai target (query khac) -> verify false",
        !HmacAuth.verify(secret, now, "POST", "/command?x=1", body, sig, now))
    check("sai secret -> verify false",
        !HmacAuth.verify("ff".repeat(32), now, "POST", "/command", body, sig, now))
    check("lech gio +119s (trong cua so 120s) -> verify true",
        HmacAuth.verify(secret, now, "POST", "/command", body, sig, now + 119))
    check("lech gio +121s (ngoai cua so) -> verify false",
        !HmacAuth.verify(secret, now, "POST", "/command", body, sig, now + 121))
    check("chu ky rac -> verify false",
        !HmacAuth.verify(secret, now, "POST", "/command", body, "zzzz", now))
    check("hex roundtrip",
        HmacAuth.bytesToHex(HmacAuth.hexToBytes(secret)) == secret)
    check("GET /status body rong ky/xac thuc on",
        HmacAuth.verify(
            secret, now, "GET", "/status", "",
            HmacAuth.sign(secret, now, "GET", "/status", ""), now
        ))

    println("TONG: ${pass + fail} case, PASS=$pass, FAIL=$fail")
    if (fail > 0) exitProcess(1)
}
