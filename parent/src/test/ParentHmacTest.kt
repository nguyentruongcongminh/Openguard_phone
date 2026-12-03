package vn.openguard.phone.parent

import kotlin.system.exitProcess

/**
 * Test JVM cho ParentHmac (mirror cua HmacAuth phia be) + Fingerprint.
 * Cac chu ky ky vong duoi day la VECTOR CO DINH duoc tao bang CHINH HmacAuth
 * cua phia be (vn.openguard.phone.child.HmacAuth, chay tren JVM luc lam module 4)
 * - ParentHmac.sign phai ra DUNG cac gia tri nay thi hai phia moi ky giong nhau
 * tung byte (agent se verify bang HmacAuth.verify o dau ben kia).
 */
private var pass = 0
private var fail = 0

private fun check(name: String, cond: Boolean) {
    if (cond) { pass++; println("PASS: $name") }
    else { fail++; println("FAIL: $name") }
}

fun main() {
    val s1 = "0123456789abcdef".repeat(4) // 32 byte dang hex - cung secret mau cua HmacAuthTest phia be
    val s2 = "ff".repeat(32)

    check(
        "vector 1: POST /command lock_now",
        ParentHmac.sign(s1, 1700000000L, "POST", "/command", "{\"type\":\"lock_now\"}") ==
            "7eb6fb86bb8490c8d3f87a67d774a67edaecdadb46815cb1ad6b70c2e6490e96"
    )
    check(
        "vector 2: GET /status body rong",
        ParentHmac.sign(s1, 1700000000L, "GET", "/status", "") ==
            "a2cf81fd6a9a5cb7318f0e37c259bcba22e15195b54ec24aa55fa3136622728c"
    )
    check(
        "vector 3: GET /report?days=7 (target co query)",
        ParentHmac.sign(s1, 1700000123L, "GET", "/report?days=7", "") ==
            "8934a4339fc3364e456314adc165c1dbac6f3c40c6b4f2229cf51aa7466efbb2"
    )
    check(
        "vector 4: secret khac, pause_until",
        ParentHmac.sign(
            s2, 1893456000L, "POST", "/command",
            "{\"type\":\"pause_until\",\"epochSec\":1893463200}"
        ) == "49cd6edcddb4d731a19c20d20d1d10db47c33b537f8e75d4776eadceb1458d2d"
    )
    check(
        "vector 5: set_policy tron Policy (d/s/e)",
        ParentHmac.sign(
            s1, 1700000000L, "POST", "/command",
            "{\"type\":\"set_policy\",\"policy\":{\"dailyLimitMin\":120," +
                "\"windows\":[{\"d\":1,\"s\":1260,\"e\":360}]}}"
        ) == "8037ee4bf3c52fb4e968a3e2d227167f3aec0929cc1353d06226566a66c86bc0"
    )
    check(
        "verify tu kiem: dung chu ky vector 1 -> true",
        ParentHmac.verify(
            s1, 1700000000L, "POST", "/command", "{\"type\":\"lock_now\"}",
            "7eb6fb86bb8490c8d3f87a67d774a67edaecdadb46815cb1ad6b70c2e6490e96",
            1700000000L
        )
    )
    check(
        "verify tu kiem: doi body -> false",
        !ParentHmac.verify(
            s1, 1700000000L, "POST", "/command", "{\"type\":\"unlock\"}",
            "7eb6fb86bb8490c8d3f87a67d774a67edaecdadb46815cb1ad6b70c2e6490e96",
            1700000000L
        )
    )
    check(
        "hex roundtrip",
        ParentHmac.bytesToHex(ParentHmac.hexToBytes(s1)) == s1
    )
    check(
        "bytesToHex: %02x chu thuong, co so 0 dan truoc",
        ParentHmac.bytesToHex(byteArrayOf(0x00, 0x0f, 0xff.toByte())) == "000fff"
    )
    check(
        "Fingerprint: SHA-256(\"abc\") khop dap an chuan",
        Fingerprint.sha256Hex("abc".toByteArray(Charsets.UTF_8)) ==
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    )
    check(
        "Fingerprint: SHA-256(rong) khop dap an chuan",
        Fingerprint.sha256Hex(ByteArray(0)) ==
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    )

    println("TONG: ${pass + fail} case, PASS=$pass, FAIL=$fail")
    if (fail > 0) exitProcess(1)
}
