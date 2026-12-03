package vn.openguard.phone.parent

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/** Loi HTTP tu agent (kem ma trang thai) - UI dich sang thong diep cho phu huynh. */
class ApiException(val code: Int, message: String) : Exception(message)

/**
 * Client HTTPS toi LanServer cua agent (cong 8471) - framework thuan (HttpsURLConnection).
 * Bao mat theo kien truc v0.2 muc 2/7: TLS tu ky + GHIM VAN TAY chung chi.
 * - Che do ghim (pinnedFingerprint != null): checkServerTrusted tinh SHA-256 cua
 *   cert may chu va doi chieu ngay trong luc bat tay - lech thi CertificateException,
 *   ket noi chet tai cho (khong co du lieu nao di qua).
 * - Che do bat van tay (pinnedFingerprint == null, CHI dung cho POST /pair lan dau):
 *   chap nhan cert de hoan tat yeu cau, van tay thay duoc tra ve trong Response de
 *   noi goi doi chieu voi truong certFingerprint trong JSON cua /pair.
 * HostnameVerifier chap nhan moi hostname: danh tinh may chu duoc xac thuc bang
 * van tay ghim chu khong bang ten mien (cert tu ky CN=OpenGuard Phone, dial chi IP).
 * Giao thuc TLS GHIM o 1.2 ca hai dau (Tls12SocketFactory, sua vong 2 - 0.4.3).
 */
class OGPClient(private val host: String, private val port: Int) {

    data class Response(val code: Int, val body: String, val seenFingerprint: String?)

    private class CaptureOrPinTrustManager(private val pinned: String?) : X509TrustManager {
        @Volatile
        var seenFingerprint: String? = null

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            if (chain.isEmpty()) throw CertificateException("empty chain")
            val fp = Fingerprint.sha256Hex(chain[0].encoded)
            seenFingerprint = fp
            if (pinned != null && !fp.equals(pinned, ignoreCase = true)) {
                throw CertificateException("fingerprint_mismatch")
            }
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /**
     * Boc SSLSocketFactory de GHIM moi socket o TLS 1.2 (sua TLS vong 2,
     * ban 0.4.3 - di doi voi may chu agent 0.3.5 cung ghim 1.2): duong
     * TLS 1.2 + ECDHE_RSA + PKCS1 da duoc chung minh song tren ca dac ta
     * khoa cu lan moi, con duong TLS 1.3/PSS/keymaster tren may that van
     * chet giua bat tay. Ap cho CA hai che do trust manager vi ca hai deu
     * di qua request() o duoi. Neu thiet bi khong ho tro TLSv1.2 (gan nhu
     * khong the) thi giu nguyen mac dinh cua socket.
     */
    private class Tls12SocketFactory(private val base: SSLSocketFactory) : SSLSocketFactory() {
        private fun pin(socket: Socket): Socket {
            if (socket is SSLSocket &&
                socket.supportedProtocols.contains("TLSv1.2")
            ) {
                runCatching { socket.enabledProtocols = arrayOf("TLSv1.2") }
            }
            return socket
        }

        override fun getDefaultCipherSuites(): Array<String> = base.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = base.supportedCipherSuites
        override fun createSocket(): Socket = pin(base.createSocket())
        override fun createSocket(host: String, port: Int): Socket =
            pin(base.createSocket(host, port))

        override fun createSocket(
            host: String, port: Int, localHost: InetAddress, localPort: Int
        ): Socket = pin(base.createSocket(host, port, localHost, localPort))

        override fun createSocket(address: InetAddress, port: Int): Socket =
            pin(base.createSocket(address, port))

        override fun createSocket(
            address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int
        ): Socket = pin(base.createSocket(address, port, localAddress, localPort))

        override fun createSocket(
            s: Socket, host: String, port: Int, autoClose: Boolean
        ): Socket = pin(base.createSocket(s, host, port, autoClose))
    }

    /**
     * Goi mot request. secretHex != null thi ky HMAC (header X-OGP-Timestamp /
     * X-OGP-Signature) bang dung chuoi ky cua agent; target phai la path + query
     * nguyen van (vd "/report?days=7") vi agent ky tren request-target tho.
     * Nem exception neu loi mang/TLS; tra Response ke ca khi HTTP != 200.
     *
     * SUA VONG 4 (0.4.4) - chong tai dung ket noi POOLED da chet: loi that
     * 2026-11-20 22:05 o ung vien IPv4 la "IOException: unexpected end of
     * stream on com.android.okhttp.Address@..." - dau hieu kinh dien cua
     * viec lop HttpURLConnection (OkHttp cua nen tang, pool dung chung toan
     * tien trinh) phat lai mot ket noi ma may chu da dong (agent LUON dong
     * sau moi response) cho request ke tiep: viet request vao socket chet,
     * doc response thi EOF ngay. OGPClient tao connection moi moi lan goi
     * nhung pool nam BEN DUOI, khong evict truc tiep duoc bang API cong
     * khai, nen phong thu 3 lop:
     *  1. Moi request deu gui header "Connection: close" - ca hai dau khong
     *     dua ket noi nay vao pool de tai dung.
     *  2. disconnect() ngay sau khi doc xong (da co tu truoc).
     *  3. Neu van gap dung chu ky loi pool chet ("unexpected end of stream"
     *     trong chuoi cause) thi THU LAI DUNG 1 LAN bang connection moi -
     *     CHI cho request an toan de phat lai: GET (idempotent) va POST
     *     /pair (ma ghep chi bi tieu thu khi agent xu ly THANH CONG; request
     *     chet trong pool thi chua he roi khoi may nay). POST /command
     *     KHONG tu thu lai (add_time khong idempotent - cong gio hai lan).
     */
    fun request(
        method: String,
        target: String,
        body: String,
        secretHex: String?,
        pinnedFingerprint: String?
    ): Response {
        val retryable = method == "GET" || target == "/pair"
        var retried = false
        while (true) {
            try {
                return attemptOnce(method, target, body, secretHex, pinnedFingerprint)
            } catch (e: IOException) {
                if (!retried && retryable && isStalePoolEof(e)) {
                    retried = true
                    continue
                }
                throw e
            }
        }
    }

    /** Dau hieu ket noi pooled da chet: EOF bat ngo truoc khi doc duoc bat ky byte response nao. */
    private fun isStalePoolEof(e: Throwable): Boolean {
        var cur: Throwable? = e
        while (cur != null) {
            val msg = cur.message ?: ""
            if (msg.contains("unexpected end of stream", ignoreCase = true)) return true
            cur = cur.cause
        }
        return false
    }

    private fun attemptOnce(
        method: String,
        target: String,
        body: String,
        secretHex: String?,
        pinnedFingerprint: String?
    ): Response {
        val tm = CaptureOrPinTrustManager(pinnedFingerprint)
        val sslContext = SSLContext.getInstance("TLS")
            .apply { init(null, arrayOf(tm), SecureRandom()) }
        // IPv6 literal phai boc [..] trong URL, neu khong URL parse sai cong/path.
        val hostPart = if (host.contains(':')) "[$host]" else host
        val conn = (URL("https://$hostPart:$port$target").openConnection() as HttpsURLConnection).apply {
            sslSocketFactory = Tls12SocketFactory(sslContext.socketFactory)
            hostnameVerifier = HostnameVerifier { _, _ -> true }
            // ~4 giay cho moi ung vien dia chi: Session thu lan luot nhieu ung vien
            // (TXT ip4 -> IPv4 resolve -> IPv6) nen timeout ngan de tong cho chap nhan duoc.
            connectTimeout = 4_000
            readTimeout = 8_000
            requestMethod = method
            // VONG 4: khong dua ket noi nay vao pool tai dung cua nen tang
            // (agent dong sau moi response - ket noi pooled chac chan chet).
            setRequestProperty("Connection", "close")
            if (secretHex != null) {
                val ts = System.currentTimeMillis() / 1000
                setRequestProperty("X-OGP-Timestamp", ts.toString())
                setRequestProperty(
                    "X-OGP-Signature",
                    ParentHmac.sign(secretHex, ts, method, target, body)
                )
            }
            if (method == "POST") {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        if (method == "POST") {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = if (stream == null) "" else BufferedReader(
            InputStreamReader(stream, Charsets.UTF_8)
        ).use { it.readText() }
        conn.disconnect()
        return Response(code, text, tm.seenFingerprint)
    }
}
