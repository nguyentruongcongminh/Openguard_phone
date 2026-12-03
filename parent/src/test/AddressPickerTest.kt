package vn.openguard.phone.parent

import kotlin.system.exitProcess

/**
 * Test JVM cho AddressPicker (sua loi ghep noi 0.4.1): thu tu ung vien dial toi
 * agent phai la TXT ip4 -> IPv4 resolve -> IPv6, vi agent chi bind IPv4 con NSD
 * resolve tren Android hay tra IPv6 truoc. Chay bang kotlinc + java nhu cac
 * suite parent khac.
 */
private var pass = 0
private var fail = 0

private fun check(name: String, cond: Boolean) {
    if (cond) { pass++; println("PASS: $name") }
    else { fail++; println("FAIL: $name") }
}

private fun hosts(list: List<AddressPicker.Candidate>): List<String> = list.map { it.host }

fun main() {
    // 1) Co ip4 trong TXT -> dung dau tien, ke ca khi resolve khong chua no.
    // (fe80::1234 la link-local -> tu 0.4.3 bi loai khi con ung vien khac.)
    val c1 = AddressPicker.candidates(
        "192.168.1.52", listOf("fe80::1234", "192.168.1.99"), 8471
    )
    check(
        "TXT ip4 dung dau, link-local bi loai",
        hosts(c1) == listOf("192.168.1.52", "192.168.1.99")
    )

    // 2) TXT ip4 trung voi mot dia chi resolve -> chi xuat hien mot lan, o dau.
    // (fe80::abcd la link-local -> bi loai tu 0.4.3.)
    val c2 = AddressPicker.candidates(
        "192.168.1.52", listOf("192.168.1.52", "fe80::abcd"), 8471
    )
    check(
        "TXT ip4 trung resolve -> khong nhan doi",
        hosts(c2) == listOf("192.168.1.52")
    )

    // 3) Khong TXT, resolve tron v6/v4 -> moi IPv4 (theo thu tu goc) truoc moi
    // IPv6 global; fe80::1 la link-local nen bi loai (con ung vien khac).
    val c3 = AddressPicker.candidates(
        null, listOf("fe80::1", "192.168.1.52", "2001:db8::5", "10.0.0.7"), 8471
    )
    check(
        "Tron v4/v6 -> v4 truoc v6 global, link-local bi loai",
        hosts(c3) == listOf("192.168.1.52", "10.0.0.7", "2001:db8::5")
    )

    // 4) Chi co IPv6 -> van co ung vien (khong bo trong).
    val c4 = AddressPicker.candidates(null, listOf("fe80::9"), 8471)
    check("Chi IPv6 -> van co 1 ung vien", hosts(c4) == listOf("fe80::9"))

    // 5) Rong het -> rong.
    val c5 = AddressPicker.candidates(null, emptyList(), 8471)
    check("Khong TXT + resolve rong -> rong", c5.isEmpty())

    // 6) TXT ip4 sai dinh dang (khong phai IPv4) -> bo qua, dung resolve.
    val c6 = AddressPicker.candidates(
        "999.1.2.3", listOf("192.168.1.52"), 8471
    )
    check(
        "TXT ip4 khong hop le -> bo qua",
        hosts(c6) == listOf("192.168.1.52")
    )

    // 7) TXT rong/chi khoang trang -> coi nhu khong co.
    val c7 = AddressPicker.candidates("  ", listOf("10.0.0.2"), 8471)
    check("TXT ip4 rong -> bo qua", hosts(c7) == listOf("10.0.0.2"))

    // 8) Cong duoc gan cho moi ung vien + trung lap trong resolve bi loai
    // (fe80::1 bi loai theo luat link-local vi da co IPv4).
    val c8 = AddressPicker.candidates(
        null, listOf("192.168.1.52", "192.168.1.52", "fe80::1", "fe80::1"), 8471
    )
    check(
        "Trung lap bi loai, cong dung 8471",
        hosts(c8) == listOf("192.168.1.52") && c8.all { it.port == 8471 }
    )

    // 9) isIpv4 thuan: cac dang bien.
    check(
        "isIpv4 dung/sai co ban",
        AddressPicker.isIpv4("0.0.0.0") && AddressPicker.isIpv4("255.255.255.255") &&
            !AddressPicker.isIpv4("256.0.0.1") && !AddressPicker.isIpv4("1.2.3") &&
            !AddressPicker.isIpv4("fe80::1") && !AddressPicker.isIpv4("192.168.1.1:8471")
    )

    // 10) SUA VONG 2: link-local kem "%wlan0" + IPv4 -> link-local bi loai han
    // (dung anh that 0.4.2: fe80::...%wlan0 lam URL chet "Invalid host").
    val c10 = AddressPicker.candidates(
        null, listOf("fe80::7cab:78ff:fede:4e7d%wlan0", "192.168.1.51"), 8471
    )
    check(
        "Link-local kem zone + IPv4 -> chi con IPv4",
        hosts(c10) == listOf("192.168.1.51")
    )

    // 11) Link-local + IPv6 global -> chi con global.
    val c11 = AddressPicker.candidates(
        null, listOf("fe80::1", "2405:4802:90b1::5"), 8471
    )
    check(
        "Link-local + v6 global -> chi con v6 global",
        hosts(c11) == listOf("2405:4802:90b1::5")
    )

    // 12) CHI co link-local kem zone -> buoc phai dung: giu lai nhung zone bi tuoc.
    val c12 = AddressPicker.candidates(
        null, listOf("fe80::7cab:78ff:fede:4e7d%wlan0"), 8471
    )
    check(
        "Chi link-local kem zone -> giu, da tuoc zone",
        hosts(c12) == listOf("fe80::7cab:78ff:fede:4e7d")
    )

    // 13) IPv6 global kem zone -> zone bi tuoc.
    val c13 = AddressPicker.candidates(null, listOf("2405:4802::5%wlan0"), 8471)
    check(
        "v6 global kem zone -> da tuoc zone",
        hosts(c13) == listOf("2405:4802::5")
    )

    // 14) isLinkLocal/stripZone: bien fe80..febf, hoa thuong, IPv4 khong phai.
    check(
        "isLinkLocal + stripZone dung bien",
        AddressPicker.isLinkLocal("fe80::1") &&
            AddressPicker.isLinkLocal("FEBF::1") &&
            AddressPicker.isLinkLocal("fe80::1%wlan0") &&
            !AddressPicker.isLinkLocal("fec0::1") &&
            !AddressPicker.isLinkLocal("2405:4802::1") &&
            !AddressPicker.isLinkLocal("192.168.1.1") &&
            AddressPicker.stripZone("fe80::1%wlan0") == "fe80::1" &&
            AddressPicker.stripZone("192.168.1.1") == "192.168.1.1"
    )

    println("TONG: ${pass + fail} case, PASS=$pass, FAIL=$fail")
    if (fail > 0) exitProcess(1)
}
