package vn.openguard.phone.parent

/**
 * Chon THU TU dia chi ung vien de noi toi agent - LOGIC THUAN (khong Android),
 * test JVM truc tiep (AddressPickerTest).
 *
 * Ly do ton tai (sua loi ghep noi 0.4.1): NSD resolve tren Android (dac biet
 * getHost()) rat hay tra dia chi IPv6 - ke ca link-local fe80::... - trong khi
 * LanServer cua agent chi bind IPv4 (0.0.0.0). Ban 0.4.0 dial thang vao dia chi
 * resolve duy nhat nen neu no la IPv6 thi ket noi chet ngay va UI chi bao
 * "connection error" chung chung.
 *
 * Thu tu uu tien cua candidates():
 *   1) IPv4 quang ba trong TXT record NSD (thuoc tinh "ip4" do agent 0.3.3+ ghi,
 *      la IPv4 Wi-Fi that cua may be tai thoi diem quang ba);
 *   2) cac dia chi IPv4 trong danh sach resolve duoc (giu nguyen thu tu);
 *   3) cac dia chi con lai (IPv6 global...) - van thu, vi biet dau agent sau nay bind ca v6.
 * Trung lap bi loai bo (giu lan xuat hien dau). Moi ung vien mang theo cong.
 *
 * SUA VONG 2 (0.4.3) - don ung vien link-local:
 *   - Dia chi IPv6 link-local (fe80::/10, thuong kem "%wlan0") bi LOAI BO khi
 *     con bat ky ung vien nao khac: agent chi bind IPv4 nen dial vao fe80 la
 *     chet, va ban 0.4.2 con chet som hon vi chuoi "%wlan0" lam URL parse loi
 *     ("UnknownHostException: Invalid host") truoc ca khi noi.
 *   - Phan "%zone" bi TUOC khoi moi dia chi ngay tu dau vao: neu chi con
 *     link-local (buoc phai dung) thi URL dung bang dia chi da sach zone.
 */
object AddressPicker {

    data class Candidate(val host: String, val port: Int) {
        override fun toString(): String =
            if (host.contains(':')) "[$host]:$port" else "$host:$port"
    }

    fun candidates(
        txtIp4: String?,
        resolvedAddresses: List<String>,
        port: Int
    ): List<Candidate> {
        val v4 = LinkedHashSet<String>()
        val global = LinkedHashSet<String>()
        val linkLocal = LinkedHashSet<String>()
        val cleanedTxt = txtIp4?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanedTxt != null && isIpv4(cleanedTxt)) {
            v4.add(cleanedTxt)
        }
        val cleaned = resolvedAddresses
            .map { stripZone(it.trim()) }
            .filter { it.isNotEmpty() }
        for (addr in cleaned) {
            when {
                isIpv4(addr) -> v4.add(addr)
                isLinkLocal(addr) -> linkLocal.add(addr)
                else -> global.add(addr)
            }
        }
        val ordered = LinkedHashSet<String>().apply {
            addAll(v4)
            addAll(global)
        }
        // Chi giu link-local khi khong con lua chon nao khac (duong cuoi cung).
        if (ordered.isEmpty()) ordered.addAll(linkLocal)
        return ordered.map { Candidate(it, port) }
    }

    /** Tuoc phan "%zone" (vd "%wlan0") khoi dia chi - URL/ket noi khong chap nhan no o dang chuoi. */
    fun stripZone(host: String): String = host.substringBefore('%')

    /** IPv6 link-local fe80::/10: hextet dau trong fe80..febf (khong phan biet hoa thuong, bo qua zone). */
    fun isLinkLocal(host: String): Boolean {
        val h = stripZone(host).lowercase()
        if (!h.contains(':')) return false
        val first = h.substringBefore(':')
        if (first.isEmpty()) return false
        val v = first.toIntOrNull(16) ?: return false
        return v in 0xfe80..0xfebf
    }

    /** Kiem tra dang IPv4 thuan chuoi: 4 cum so 0..255 cach nhau boi dau cham. */
    fun isIpv4(host: String): Boolean {
        if (host.contains(':')) return false
        val parts = host.split('.')
        if (parts.size != 4) return false
        for (p in parts) {
            if (p.isEmpty() || p.length > 3 || !p.all { it.isDigit() }) return false
            val v = p.toIntOrNull() ?: return false
            if (v !in 0..255) return false
        }
        return true
    }
}
