package vn.openguard.phone.parent

import android.content.Context
import org.json.JSONObject
import java.security.cert.CertificateException

/**
 * Phien lam viec voi mot agent da ghep noi: quan ly danh sach DIA CHI UNG VIEN
 * (AddressPicker xep thu tu: TXT ip4 -> IPv4 resolve -> IPv6) va cac request ky
 * HMAC. Moi ham deu BLOCKING - chi goi tu thread nen.
 *
 * Sua loi ghep noi 0.4.1 (loi that 2026-11-20 13:54): ban 0.4.0 chi dial dung
 * MOT dia chi NSD resolve tra ve - thuong la IPv6 - trong khi agent chi bind
 * IPv4 nen POST /pair chet ngay. Nay moi request THU LAN LUOT tung ung vien,
 * ung vien nao bat tay TLS + tra HTTP duoc thi dung va duoc nho cho phien.
 * That bai thi KHONG con "connection error" chung chung: AllFailedException gom
 * tung dong "dia chi:cong - lop ngoai le: message" de UI hien nguyen nhan that.
 *
 * Sua 0.4.2 (loi bat tay TLS 2026-11-20 14:35): isCertError cu coi MOI
 * SSLException la loi chung chi - ma SSLHandshakeException cung la SSLException
 * nen loi bat tay (server huy giua chung) bi bao sai thanh lech van tay va
 * nhat ky tung ung vien bi nuot. Nay chi CertificateException voi thong diep
 * rieng "fingerprint_mismatch" cua trust manager moi la loi van tay that;
 * loi bat tay la that bai cua RIENG ung vien do, luon kem endpoint trong
 * nhat ky, va vong thu van di tiep sang ung vien con lai.
 *
 * Ma loi dac biet qua ApiException.code:
 *   -2 = van tay chung chi khong khop (bao mat - dung ngay, khong thu lai)
 *   -1 = khong toi duoc may (ngoai tuyen) - message chua chi tiet tung lan thu
 *   >0 = ma HTTP agent tra ve (401 = chu ky bi tu choi, can ghep noi lai...)
 */
class Session(context: Context) {

    private val appContext = context.applicationContext
    private val finder = DeviceFinder(appContext)

    @Volatile
    private var candidates: List<AddressPicker.Candidate> = emptyList()

    sealed class PairResult {
        data class Success(val deviceName: String) : PairResult()
        data class HttpError(val code: Int) : PairResult()
        object FingerprintMismatch : PairResult()
        object NotFound : PairResult()
        data class NetworkError(val message: String?) : PairResult()
    }

    /**
     * Moi ung vien deu that bai; [detail] la nhat ky tung lan thu cho UI
     * (moi dong deu co endpoint "dia chi:cong"). [fingerprintMismatch] = true
     * khi co it nhat mot lan thu chet vi lech van tay that.
     */
    private class AllFailedException(
        val detail: String,
        val fingerprintMismatch: Boolean
    ) : Exception(detail)

    fun forgetEndpoint() {
        candidates = emptyList()
    }

    // --- Thu lan luot ung vien ---

    private fun describe(e: Exception): String =
        "${e.javaClass.simpleName}: ${e.message ?: "(không có thông điệp)"}"

    /**
     * Chay [block] voi tung ung vien theo thu tu; ung vien nao khong nem ngoai le
     * (tuc bat tay TLS xong + nhan duoc phan hoi HTTP, bat ke ma nao) la thang:
     * dua len dau danh sach nho + luu lastHost, tra ket qua ngay.
     * MOI ngoai le cua mot ung vien (ke ca loi bat tay TLS) chi la that bai cua
     * ung vien do: ghi vao nhat ky kem endpoint roi thu tiep ung vien sau.
     * Het ung vien ma van that bai -> AllFailedException chua toan bo nhat ky;
     * co loi van tay that trong cac lan thu thi danh dau fingerprintMismatch
     * de noi goi bao ma -2 thay vi "ngoai tuyen".
     */
    private fun <T> tryEach(
        cands: List<AddressPicker.Candidate>,
        block: (AddressPicker.Candidate) -> T
    ): T {
        val failures = mutableListOf<String>()
        var sawFingerprint = false
        for (cand in cands) {
            try {
                val out = block(cand)
                candidates = listOf(cand) + cands.filter { it != cand }
                ParentStore.saveLastEndpoint(appContext, cand.host, cand.port)
                return out
            } catch (e: Exception) {
                if (isFingerprintError(e)) sawFingerprint = true
                failures.add("$cand — ${describe(e)}")
            }
        }
        throw AllFailedException(
            if (failures.isEmpty()) {
                "Không có địa chỉ ứng viên nào để thử"
            } else {
                failures.joinToString("\n")
            },
            sawFingerprint
        )
    }

    // --- Ghep noi (POST /pair, chua ky - chi doi chieu van tay sau bat tay) ---

    fun pair(serviceName: String, code: String): PairResult {
        val resolved = finder.resolveService(
            { it == serviceName || it.startsWith(serviceName) }, 6_000
        ) ?: return PairResult.NotFound
        val cands = resolved.candidates()
        if (cands.isEmpty()) {
            return PairResult.NetworkError(
                "Thấy dịch vụ ${resolved.serviceName} nhưng resolve không cho địa chỉ nào " +
                    "(TXT ip4: ${resolved.txtIp4 ?: "không có"})"
            )
        }
        val body = JSONObject()
            .put("code", code)
            .put("parentName", "OpenGuard Phone (Phụ huynh)")
            .toString()
        val resp = try {
            tryEach(cands) { cand ->
                OGPClient(cand.host, cand.port).request("POST", "/pair", body, null, null)
            }
        } catch (e: AllFailedException) {
            return if (e.fingerprintMismatch) PairResult.FingerprintMismatch
            else PairResult.NetworkError(e.detail)
        } catch (e: Exception) {
            return PairResult.NetworkError(describe(e))
        }
        if (resp.code != 200) return PairResult.HttpError(resp.code)
        val json = runCatching { JSONObject(resp.body) }.getOrNull()
            ?: return PairResult.NetworkError("bad_json")
        val secret = json.optString("secret", "")
        val fingerprint = json.optString("certFingerprint", "")
        val deviceName = json.optString("deviceName", serviceName)
        if (secret.isEmpty() || fingerprint.isEmpty()) {
            return PairResult.NetworkError("missing_fields")
        }
        // BAT BUOC: van tay cert thay trong phien TLS phai khop van tay agent tu khai
        // trong JSON - lech la co may la chen giua, huy ghep noi, khong luu gi ca.
        val seen = resp.seenFingerprint
        if (seen == null || !seen.equals(fingerprint, ignoreCase = true)) {
            return PairResult.FingerprintMismatch
        }
        val id4 = Regex("OGPhone-([A-Za-z0-9]+)").find(deviceName)?.groupValues?.get(1)
        // tryEach da dua ung vien thang len dau danh sach nho - do la host da dung that.
        val winner = candidates.firstOrNull() ?: cands.first()
        ParentStore.savePairing(
            appContext, secret, fingerprint, deviceName, serviceName, id4,
            winner.host, winner.port
        )
        return PairResult.Success(deviceName)
    }

    // --- Cac API da ky ---

    fun getStatus(): JSONObject {
        val raw = signedRequest("GET", "/status", "")
        ParentStore.saveLastStatus(appContext, raw, System.currentTimeMillis())
        return JSONObject(raw)
    }

    fun getReport(days: Int): JSONObject =
        JSONObject(signedRequest("GET", "/report?days=$days", ""))

    /** Lenh tra ve trang thai moi (+ ack) - dong thoi la ban sao trang thai moi nhat. */
    fun command(body: JSONObject): JSONObject {
        val raw = signedRequest("POST", "/command", body.toString())
        ParentStore.saveLastStatus(appContext, raw, System.currentTimeMillis())
        return JSONObject(raw)
    }

    private fun signedRequest(method: String, target: String, body: String): String {
        val secret = ParentStore.secretHex(appContext)
            ?: throw ApiException(401, "not_paired")
        val pinned = ParentStore.certFingerprint(appContext)
        var lastDetail = "unreachable"
        for (attempt in 0..1) {
            val cands = candidates.ifEmpty { resolveCandidates() }
            if (cands.isEmpty()) break
            try {
                val resp = tryEach(cands) { cand ->
                    OGPClient(cand.host, cand.port)
                        .request(method, target, body, secret, pinned)
                }
                if (resp.code != 200) throw ApiException(resp.code, resp.body)
                return resp.body
            } catch (e: ApiException) {
                throw e
            } catch (e: AllFailedException) {
                // Lech van tay THAT la loi bao mat: bao -2 ngay, khong thu lai.
                if (e.fingerprintMismatch) throw ApiException(-2, "fingerprint_mismatch")
                lastDetail = e.detail
                candidates = emptyList() // danh sach cu co the da chet - lan sau resolve lai
            } catch (e: Exception) {
                if (isFingerprintError(e)) throw ApiException(-2, "fingerprint_mismatch")
                throw e
            }
        }
        throw ApiException(-1, lastDetail)
    }

    /** Resolve lai qua NSD; that bai thi du phong bang lastHost da luu. */
    private fun resolveCandidates(): List<AddressPicker.Candidate> {
        val id4 = ParentStore.deviceId4(appContext)
        val serviceName = ParentStore.serviceName(appContext)
        val found = finder.resolveService({ name ->
            (id4 != null && name.contains(id4)) || (serviceName != null && name == serviceName)
        }, 6_000)
        if (found != null) {
            val cands = found.candidates()
            if (cands.isNotEmpty()) {
                candidates = cands
                return cands
            }
        }
        val lastHost = ParentStore.lastHost(appContext) ?: return emptyList()
        val single = listOf(
            // stripZone phong xa: lastHost luu tu ban cu co the dinh "%wlan0".
            AddressPicker.Candidate(
                AddressPicker.stripZone(lastHost), ParentStore.lastPort(appContext)
            )
        )
        candidates = single
        return single
    }

    /**
     * Nhan dien loi lech van tay THAT: trust manager cua OGPClient nem
     * CertificateException voi thong diep rieng "fingerprint_mismatch" (khi di
     * qua HttpsURLConnection no co the nam trong chuoi cause duoi mot
     * SSLHandshakeException boc ngoai). SSLHandshakeException thuan - server
     * huy bat tay, het gio, "connection closed"... - KHONG co dau vet nay va
     * khong bao gio duoc bao thanh lech van tay.
     */
    private fun isFingerprintError(e: Throwable): Boolean {
        var cur: Throwable? = e
        while (cur != null) {
            if (cur is CertificateException && cur.message == "fingerprint_mismatch") {
                return true
            }
            cur = cur.cause
        }
        return false
    }
}
