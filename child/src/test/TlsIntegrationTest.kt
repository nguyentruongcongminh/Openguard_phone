package vn.openguard.phone.child

import vn.openguard.phone.parent.Fingerprint
import vn.openguard.phone.parent.OGPClient
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * TEST TICH HOP TLS cho loi ghep noi OpenGuard Phone (2026-11-20).
 *
 * Lich su van de (3 vong):
 * - Vong 1: dac ta khoa AndroidKeyStore ban 1 (PURPOSE_SIGN|VERIFY, khong
 *   PURPOSE_DECRYPT, signature padding chi PKCS1/khong PSS) lam bat tay
 *   TLS 1.3 chet ("No available authentication scheme") - da tai hien tren
 *   JVM bang provider mo phong o ban test cu (hien da go, khong con can).
 * - Vong 2: dac ta ban 2 (du PSS + DECRYPT, van tay xoay dung tren may
 *   that) + ghim TLS 1.2 hai dau - bat tay TREN MAY THAT van chet.
 * - Vong 3 (ban nay): muc Chan doan TLS cua 0.3.5 ghi lai loi PHIA MAY CHU
 *   tren may that: "error:04000044:RSA routines:OPENSSL_internal:internal
 *   error" (conscrypt native_crypto.cc:744) o ca 3 lan bat tay, 0 request
 *   duoc phuc vu. Ket luan: Conscrypt/BoringSSL that bai khi thuc thi thao
 *   tac khoa rieng RSA QUA AndroidKeyStore tren may nay - loi nam o tang
 *   uy quyen Keystore <-> native, khong phai dac ta khoa. Test JVM khong
 *   bao gio thay vi SunJSSE dung khoa phan mem truc tiep.
 *
 * - Vong 4 (ban nay): khoa phan mem chua xong tang TLS (may that het loi
 *   bat tay) nhung ghep noi van chet o tang HTTP: phu huynh thay
 *   "unexpected end of stream" (ket noi pooled da chet cua nen tang),
 *   may be ghi 0 loi/0 request - ket noi chet o duong doc request tra null
 *   LANG LE cua LanServer cu, chan doan khong bao phu. Sua: tach bo doc
 *   san xuat HttpRequestReader (tra Failed kem giai doan thay vi null),
 *   chan doan toan vong doi phia agent, client chong tai dung pool.
 *   Case F7 phat lai POST /pair dung dang byte OkHttp (header/than 2 lan
 *   ghi rieng) qua DUNG HttpRequestReader san xuat.
 *
 * SUA VONG 3: bo AndroidKeyStore khoi duong TLS. LanCert sinh keypair RSA
 * PHAN MEM (KeyPairGenerator "RSA" thuan JCE) va tu dung chung chi X.509
 * bang bo ma hoa DER viet tay (khong BouncyCastle), luu PKCS#8 + DER trong
 * filesDir. Test nay dung DUNG code san xuat do (LanCert.generateIdentity /
 * loadOrCreateIdentity / sslContext) - khong con keytool, khong con mo phong:
 * - Pha "der": unit test bo dung DER (parse lai bang CertificateFactory,
 *   subject/issuer, hieu luc, SAN, KeyUsage/ExtendedKeyUsage/BasicConstraints,
 *   cert.verify) + kiem chung luu ben (nap lai on dinh, file hong/mat/lech
 *   cap -> sinh lai ca cap).
 * - Pha "post": server toi thieu tren ::1 (VM nay hong loopback IPv4) dung
 *   LanCert.sslContext(identity), bat TLS 1.3 + 1.2 nhu LanServer 0.3.6.
 *   Client chinh la OGPClient THAT cua app phu huynh (da ghim TLS 1.2 tu
 *   0.4.3); RawClient (SSLSocket tho) dung de ep rieng tung duong: TLS 1.3
 *   mac dinh (ky PSS bang khoa phan mem - dung cau hinh da chet tren
 *   Keystore), TLS 1.2 + ECDHE, TLS 1.2 + TLS_RSA (duong DECRYPT).
 * Luu y moi truong: JDK cua VM tat san TLS_RSA_* trong
 * jdk.tls.disabledAlgorithms nen runner ghi de thuoc tinh do (chi JVM test)
 * de client chao duoc suite RSA key-exchange cho case F4.
 */

// ---------- Hop ma ghep noi (cung ngu nghia ControlState) ----------

class PairBox {
    private var code: String? = null
    private var expiryEpochSec: Long = 0

    @Synchronized
    fun issue(nowEpochSec: Long): String {
        val c = "%06d".format(SecureRandom().nextInt(1_000_000))
        code = c
        expiryEpochSec = nowEpochSec + 600
        return c
    }

    @Synchronized
    fun consume(c: String, nowEpochSec: Long): Boolean {
        val saved = code ?: return false
        if (nowEpochSec > expiryEpochSec) {
            code = null
            return false
        }
        if (c.trim() != saved) return false
        code = null
        return true
    }
}

// ---------- Server HTTPS toi thieu tren ::1 ----------

class SimServer(
    private val sslContext: SSLContext,
    private val protocols: Array<String>?,
    private val cert: X509Certificate
) {
    val pairBox = PairBox()

    @Volatile
    var secretHex: String? = null

    @Volatile
    private var running = false
    private var serverSocket: SSLServerSocket? = null

    fun start(port: Int) {
        val ss = sslContext.serverSocketFactory
            .createServerSocket(port, 8, InetAddress.getByName("::1")) as SSLServerSocket
        if (protocols != null) ss.enabledProtocols = protocols
        serverSocket = ss
        running = true
        thread(name = "sim-accept", isDaemon = true) {
            while (running) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                thread(name = "sim-conn", isDaemon = true) {
                    runCatching { handle(client) }
                        .onFailure {
                            println(
                                "    [sim-server] loi xu ly ket noi: " +
                                    chainOf(it as? Exception ?: RuntimeException(it))
                            )
                        }
                    runCatching { client.close() }
                }
            }
        }
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
    }

    private fun handle(socket: Socket) {
        socket.soTimeout = 15_000
        val input = BufferedInputStream(socket.getInputStream())
        // VONG 4: dung DUNG bo doc SAN XUAT HttpRequestReader (truoc day la
        // ban sao trong test) - ca F1-F7 deu di qua logic doc that cua agent.
        val req = when (val r = HttpRequestReader.read(input)) {
            is HttpRequestReader.Result.Failed -> {
                println("    [sim-server] doc request chet [${r.stage}]: ${r.detail}")
                return
            }
            is HttpRequestReader.Result.Ok -> r.request
        }
        if (socket is SSLSocket) {
            println(
                "    [sim-server] ${req.method} ${req.target} qua " +
                    "${socket.session.protocol}/${socket.session.cipherSuite}"
            )
        }
        val (code, payload) = route(req)
        respond(socket, code, payload)
    }

    private fun respond(socket: Socket, code: Int, payload: String) {
        val bodyBytes = payload.toByteArray(Charsets.UTF_8)
        val reason = when (code) {
            200 -> "OK"; 401 -> "Unauthorized"; 403 -> "Forbidden"; else -> "Error"
        }
        val head = "HTTP/1.1 $code $reason\r\nContent-Type: application/json\r\n" +
            "Content-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
        val out = socket.getOutputStream()
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(bodyBytes)
        out.flush()
    }

    private fun route(req: HttpRequestReader.Request): Pair<Int, String> {
        val nowSec = System.currentTimeMillis() / 1000
        return when {
            req.target == "/pair" && req.method == "POST" -> {
                val code = Regex("\"code\"\\s*:\\s*\"(\\d+)\"")
                    .find(req.body)?.groupValues?.get(1) ?: ""
                if (!pairBox.consume(code, nowSec)) {
                    403 to "{\"error\":\"bad_or_expired_code\"}"
                } else {
                    val secret = HmacAuth.bytesToHex(
                        ByteArray(32).also { SecureRandom().nextBytes(it) }
                    )
                    secretHex = secret
                    val fp = Fingerprint.sha256Hex(cert.encoded)
                    200 to "{\"secret\":\"$secret\",\"certFingerprint\":\"$fp\"," +
                        "\"deviceName\":\"JVM-Test (OGPhone-jvm1)\"}"
                }
            }
            req.target == "/status" && req.method == "GET" -> {
                val secret = secretHex
                val ts = req.headers["x-ogp-timestamp"]?.toLongOrNull()
                val sig = req.headers["x-ogp-signature"]
                if (secret == null || ts == null || sig == null ||
                    !HmacAuth.verify(secret, ts, "GET", "/status", "", sig, nowSec)
                ) {
                    401 to "{\"error\":\"bad_signature\"}"
                } else {
                    200 to "{\"ok\":true,\"agentVersion\":\"jvm-test\"}"
                }
            }
            else -> 404 to "{\"error\":\"not_found\"}"
        }
    }
}

// ---------- Client tho tren SSLSocket (ep giao thuc/suite, doc giao thuc da thuong luong) ----------

class RawClient(
    private val host: String,
    private val port: Int,
    private val protocols: Array<String>?,
    private val suites: Array<String>?
) {
    @Volatile
    var seenFingerprint: String? = null

    @Volatile
    var lastProtocol: String? = null

    @Volatile
    var lastCipherSuite: String? = null

    fun postPair(code: String): Pair<Int, String> {
        val tm = object : X509TrustManager {
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                seenFingerprint = Fingerprint.sha256Hex(chain[0].encoded)
            }

            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS")
            .apply { init(null, arrayOf(tm), SecureRandom()) }
        val socket = ctx.socketFactory.createSocket(host, port) as SSLSocket
        if (protocols != null) socket.enabledProtocols = protocols
        if (suites != null) socket.enabledCipherSuites = suites
        socket.soTimeout = 8_000
        socket.startHandshake()
        lastProtocol = socket.session.protocol
        lastCipherSuite = socket.session.cipherSuite
        val bodyBytes = "{\"code\":\"$code\",\"parentName\":\"jvm-raw\"}"
            .toByteArray(Charsets.UTF_8)
        val hostPart = if (host.contains(':')) "[$host]" else host
        val head = "POST /pair HTTP/1.1\r\nHost: $hostPart:$port\r\n" +
            "Content-Type: application/json\r\nContent-Length: ${bodyBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        val out = socket.getOutputStream()
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(bodyBytes)
        out.flush()
        // SimServer tra Content-Length + Connection: close -> doc den EOF.
        val raw = socket.getInputStream().readBytes()
        runCatching { socket.close() }
        val text = String(raw, Charsets.UTF_8)
        val status = text.lineSequence().firstOrNull()
            ?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: -1
        return status to text.substringAfter("\r\n\r\n", "")
    }
}

// ---------- Client phat lai DUNG DANG BYTE cua client that (vong 4, case F7) ----------

/**
 * Mo phong byte-thuc-te ma app phu huynh (HttpsURLConnection -> OkHttp cua
 * nen tang) gui tren Wi-Fi that: request line + cac header dien hinh cua
 * OkHttp (Host, User-Agent Dalvik, Content-Type, Content-Length,
 * Accept-Encoding: gzip, Connection: Keep-Alive), va quan trong nhat:
 * HEADER va THAN o HAI LAN GHI RIENG NHAU (flush + nghi giua) de mo phong
 * phan doan goi - dieu khong bao gio xay ra tren loopback JVM voi ban ghi
 * mot lan cua RawClient/OGPClient. Bo doc san xuat (HttpRequestReader)
 * phai doc dung du Content-Length bat ke phan doan the nao.
 * Client ghim TLS 1.2 nhu app phu huynh that (Tls12SocketFactory).
 */
class OkHttpShapedClient(private val host: String, private val port: Int) {
    @Volatile
    var seenFingerprint: String? = null

    @Volatile
    var lastProtocol: String? = null

    fun postPair(code: String): Pair<Int, String> {
        val tm = object : X509TrustManager {
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                seenFingerprint = Fingerprint.sha256Hex(chain[0].encoded)
            }

            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS")
            .apply { init(null, arrayOf(tm), SecureRandom()) }
        val socket = ctx.socketFactory.createSocket(host, port) as SSLSocket
        socket.enabledProtocols = arrayOf("TLSv1.2")
        socket.soTimeout = 8_000
        socket.startHandshake()
        lastProtocol = socket.session.protocol
        val bodyBytes = "{\"code\":\"$code\",\"parentName\":\"OpenGuard Phone (Phụ huynh)\"}"
            .toByteArray(Charsets.UTF_8)
        val hostPart = if (host.contains(':')) "[$host]" else host
        val head = "POST /pair HTTP/1.1\r\n" +
            "Host: $hostPart:$port\r\n" +
            "User-Agent: Dalvik/2.1.0 (Linux; U; Android 14; SM-N975F Build/UP1A.231005.007)\r\n" +
            "Content-Type: application/json\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n" +
            "Accept-Encoding: gzip\r\n" +
            "Connection: Keep-Alive\r\n\r\n"
        val out = socket.getOutputStream()
        // LAN GHI 1: chi header, flush, nghi - than request van chua roi khoi client.
        out.write(head.toByteArray(Charsets.UTF_8))
        out.flush()
        Thread.sleep(250)
        // LAN GHI 2: chi than request.
        out.write(bodyBytes)
        out.flush()
        val raw = socket.getInputStream().readBytes()
        runCatching { socket.close() }
        val text = String(raw, Charsets.UTF_8)
        val status = text.lineSequence().firstOrNull()
            ?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: -1
        return status to text.substringAfter("\r\n\r\n", "")
    }
}

// ---------- Khung kiem thu ----------

private var pass = 0
private var fail = 0

private fun check(name: String, cond: Boolean, detail: String = "") {
    if (cond) {
        pass++
        println("PASS: $name")
    } else {
        fail++
        println("FAIL: $name${if (detail.isNotEmpty()) " -- $detail" else ""}")
    }
}

fun chainOf(e: Throwable?): String {
    if (e == null) return "(khong co ngoai le)"
    val sb = StringBuilder()
    var cur: Throwable? = e
    var depth = 0
    while (cur != null && depth < 6) {
        if (depth > 0) sb.append("  <-  ")
        sb.append(cur.javaClass.simpleName).append(": ").append(cur.message)
        cur = cur.cause
        depth++
    }
    return sb.toString()
}

private const val PORT_POST = 18472

// ================= PHA DER: unit test bo dung chung chi + luu ben =================

private fun runDerChecks() {
    println("-- PHA DER: LanCert.generateIdentity (bo dung DER san xuat) + loadOrCreateIdentity")
    val identity = LanCert.generateIdentity()
    val cert = identity.certificate
    println("cert: subject=${cert.subjectX500Principal.name} fp=${Fingerprint.sha256Hex(cert.encoded)}")
    println("cert: notBefore=${cert.notBefore} notAfter=${cert.notAfter} sigAlg=${cert.sigAlgName}")

    val reparsed = CertificateFactory.getInstance("X.509")
        .generateCertificate(ByteArrayInputStream(cert.encoded)) as X509Certificate
    check(
        "DER-1: parse lai tu DER duoc va encoded khop",
        reparsed.encoded.contentEquals(cert.encoded)
    )
    check(
        "DER-2: subject = CN=OpenGuard Phone",
        cert.subjectX500Principal.name == "CN=OpenGuard Phone",
        cert.subjectX500Principal.name
    )
    check(
        "DER-3: issuer = subject (tu ky)",
        cert.issuerX500Principal.name == cert.subjectX500Principal.name,
        cert.issuerX500Principal.name
    )
    check("DER-4: version 3", cert.version == 3, "v=${cert.version}")
    check(
        "DER-5: sigAlg = SHA256withRSA",
        cert.sigAlgName == "SHA256withRSA", cert.sigAlgName
    )
    var verifyError: Throwable? = null
    try {
        cert.verify(cert.publicKey)
    } catch (e: Throwable) {
        verifyError = e
    }
    check(
        "DER-6: cert.verify(publicKey) dat (chu ky tu kiem chung)",
        verifyError == null, chainOf(verifyError)
    )
    val nowMs = System.currentTimeMillis()
    check(
        "DER-7: dang trong hieu luc (notBefore <= now < notAfter)",
        cert.notBefore.time <= nowMs && cert.notAfter.time > nowMs,
        "nb=${cert.notBefore} na=${cert.notAfter}"
    )
    val spanDays = (cert.notAfter.time - cert.notBefore.time) / 86_400_000L
    check(
        "DER-8: khoang hieu luc ~10 nam + 1 ngay",
        spanDays in 3650..4020, "spanDays=$spanDays"
    )
    val sans = cert.subjectAlternativeNames
        ?.map { (it[0] as Int) to it[1].toString() } ?: emptyList()
    check("DER-9: SAN chua dNSName localhost", sans.contains(2 to "localhost"), sans.toString())
    check("DER-10: SAN chua iPAddress 127.0.0.1", sans.contains(7 to "127.0.0.1"), sans.toString())
    val ku = cert.keyUsage
    check(
        "DER-11: KeyUsage = digitalSignature + keyEncipherment",
        ku != null && ku[0] && ku[2] && !ku[1],
        ku?.contentToString() ?: "null"
    )
    check(
        "DER-12: BasicConstraints khong phai CA (-1)",
        cert.basicConstraints == -1, "bc=${cert.basicConstraints}"
    )
    check(
        "DER-13: ExtendedKeyUsage chua serverAuth (1.3.6.1.5.5.7.3.1)",
        cert.extendedKeyUsage?.contains("1.3.6.1.5.5.7.3.1") == true,
        cert.extendedKeyUsage?.toString() ?: "null"
    )
    check(
        "DER-14: van tay LanCert khop Fingerprint cua phu huynh",
        LanCert.fingerprintSha256Hex(cert) == Fingerprint.sha256Hex(cert.encoded)
    )

    // --- Luu ben trong thu muc tam ---
    val dir = File(
        System.getProperty("java.io.tmpdir"),
        "ogp-der-test-${System.nanoTime()}"
    )
    dir.mkdirs()
    try {
        val id1 = LanCert.loadOrCreateIdentity(dir)
        val fp1 = LanCert.fingerprintSha256Hex(id1.certificate)
        check(
            "DER-15: lan dau sinh cap khoa va ghi 2 file (pkcs8 + der)",
            File(dir, "ogp_tls_key.pkcs8").exists() && File(dir, "ogp_tls_cert.der").exists()
        )
        val id2 = LanCert.loadOrCreateIdentity(dir)
        check(
            "DER-16: nap lai on dinh (cung van tay)",
            LanCert.fingerprintSha256Hex(id2.certificate) == fp1
        )
        File(dir, "ogp_tls_key.pkcs8").writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        val id3 = LanCert.loadOrCreateIdentity(dir)
        val fp3 = LanCert.fingerprintSha256Hex(id3.certificate)
        check("DER-17: file khoa hong -> sinh lai ca cap", fp3 != fp1)
        val id3b = LanCert.loadOrCreateIdentity(dir)
        check(
            "DER-18: sau sinh lai thi on dinh",
            LanCert.fingerprintSha256Hex(id3b.certificate) == fp3
        )
        File(dir, "ogp_tls_cert.der").delete()
        val id4 = LanCert.loadOrCreateIdentity(dir)
        val fp4 = LanCert.fingerprintSha256Hex(id4.certificate)
        check("DER-19: mat file cert -> sinh lai ca cap", fp4 != fp3)
        val stranger = LanCert.generateIdentity()
        File(dir, "ogp_tls_cert.der").writeBytes(stranger.certificate.encoded)
        val id5 = LanCert.loadOrCreateIdentity(dir)
        val fp5 = LanCert.fingerprintSha256Hex(id5.certificate)
        check(
            "DER-20: khoa/cert lech cap -> sinh lai ca cap",
            fp5 != fp4 && fp5 != LanCert.fingerprintSha256Hex(stranger.certificate)
        )
    } finally {
        dir.deleteRecursively()
    }
}

// ================= PHA POST: tich hop TLS tren ::1 =================

private fun runPostChecks() {
    println("-- PHA POST: khoa phan mem + server bat TLS 1.3/1.2 (nhu LanServer 0.3.6)")
    val identity = LanCert.generateIdentity()
    val cert = identity.certificate
    val certFp = Fingerprint.sha256Hex(cert.encoded)
    println("cert: subject=${cert.subjectX500Principal.name} fp=$certFp")
    val nowSec = { System.currentTimeMillis() / 1000 }
    val server = SimServer(LanCert.sslContext(identity), arrayOf("TLSv1.3", "TLSv1.2"), cert)
    server.start(PORT_POST)
    try {
        // F1: OGPClient THAT cua phu huynh - no da tu ghim TLS 1.2
        // (Tls12SocketFactory, ban 0.4.3) nen day la duong /pair qua TLS 1.2.
        val codeF = server.pairBox.issue(nowSec())
        val client = OGPClient("::1", PORT_POST)
        val resp = client.request(
            "POST", "/pair",
            "{\"code\":\"$codeF\",\"parentName\":\"jvm-test\"}", null, null
        )
        check(
            "F1: OGPClient /pair (TLS 1.2 do client ghim) tra 200",
            resp.code == 200, "code=${resp.code} body=${resp.body}"
        )
        val secret = Regex("\"secret\"\\s*:\\s*\"([0-9a-f]+)\"")
            .find(resp.body)?.groupValues?.get(1) ?: ""
        val fpJson = Regex("\"certFingerprint\"\\s*:\\s*\"([0-9a-f]+)\"")
            .find(resp.body)?.groupValues?.get(1) ?: ""
        check("F1: /pair tra secret 64 hex", secret.length == 64, "secret len=${secret.length}")
        check(
            "F1: van tay trong JSON khop cert that",
            fpJson.equals(certFp, ignoreCase = true),
            "json=$fpJson cert=$certFp"
        )
        check(
            "F1: van tay thay trong phien TLS khop van tay JSON",
            resp.seenFingerprint != null &&
                resp.seenFingerprint.equals(fpJson, ignoreCase = true),
            "seen=${resp.seenFingerprint}"
        )

        // F2: GET /status ky HMAC dung secret.
        val st = client.request("GET", "/status", "", secret, null)
        check(
            "F2: GET /status ky dung -> 200",
            st.code == 200 && st.body.contains("\"ok\":true"),
            "code=${st.code} body=${st.body}"
        )

        // F3: GET /status voi secret sai -> 401.
        val badSecret = if (secret.startsWith("0")) "1" + secret.substring(1)
        else "0" + secret.substring(1)
        val stBad = client.request("GET", "/status", "", badSecret, null)
        check("F3: GET /status ky sai -> 401", stBad.code == 401, "code=${stBad.code}")

        // F4: TLS 1.2 + suite TLS_RSA (duong DECRYPT premaster bang khoa phan mem).
        val codeF4 = server.pairBox.issue(nowSec())
        var f4Error: Throwable? = null
        var f4Http: Int? = null
        try {
            val r = RawClient(
                "::1", PORT_POST,
                arrayOf("TLSv1.2"),
                arrayOf("TLS_RSA_WITH_AES_128_GCM_SHA256")
            ).postPair(codeF4)
            f4Http = r.first
        } catch (e: Throwable) {
            f4Error = e
        }
        println("    F4 ket qua: http=$f4Http loi=${chainOf(f4Error)}")
        check("F4: TLS1.2 suite TLS_RSA song", f4Http == 200, chainOf(f4Error))

        // F5: client MAC DINH (chao TLS 1.3 + 1.2) -> phai thuong luong
        // TLS 1.3 that: CertificateVerify ky RSASSA-PSS bang KHOA PHAN MEM -
        // dung cau hinh da chet tren AndroidKeyStore o ca 3 vong truoc.
        val codeF5 = server.pairBox.issue(nowSec())
        val raw5 = RawClient("::1", PORT_POST, null, null)
        var f5Error: Throwable? = null
        var f5Http: Int? = null
        try {
            val r = raw5.postPair(codeF5)
            f5Http = r.first
        } catch (e: Throwable) {
            f5Error = e
        }
        println(
            "    F5 ket qua: http=$f5Http protocol=${raw5.lastProtocol} " +
                "suite=${raw5.lastCipherSuite} loi=${chainOf(f5Error)}"
        )
        check("F5: /pair qua TLS 1.3 -> 200", f5Http == 200, chainOf(f5Error))
        check(
            "F5: giao thuc thuong luong dung la TLSv1.3",
            raw5.lastProtocol == "TLSv1.3", "protocol=${raw5.lastProtocol}"
        )
        check(
            "F5: van tay thay trong phien TLS 1.3 khop cert",
            raw5.seenFingerprint != null &&
                raw5.seenFingerprint.equals(certFp, ignoreCase = true),
            "seen=${raw5.seenFingerprint}"
        )

        // F6: client ghim TLS 1.2 + ECDHE_RSA (ky PKCS1) -> 200 o TLSv1.2.
        val codeF6 = server.pairBox.issue(nowSec())
        val raw6 = RawClient(
            "::1", PORT_POST,
            arrayOf("TLSv1.2"),
            arrayOf("TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256")
        )
        var f6Error: Throwable? = null
        var f6Http: Int? = null
        try {
            val r = raw6.postPair(codeF6)
            f6Http = r.first
        } catch (e: Throwable) {
            f6Error = e
        }
        println(
            "    F6 ket qua: http=$f6Http protocol=${raw6.lastProtocol} loi=${chainOf(f6Error)}"
        )
        check("F6: /pair qua TLS 1.2 ECDHE -> 200", f6Http == 200, chainOf(f6Error))
        check(
            "F6: giao thuc thuong luong dung la TLSv1.2",
            raw6.lastProtocol == "TLSv1.2", "protocol=${raw6.lastProtocol}"
        )

        // F7 (VONG 4): phat lai POST /pair DUNG DANG BYTE cua client that
        // (header OkHttp + header/than o 2 lan ghi rieng nhau) qua bo doc
        // SAN XUAT HttpRequestReader - chung minh viec phan doan goi tren
        // Wi-Fi that khong lam hong viec doc request, va /pair tra 200 +
        // secret + van tay khop nhu luong binh thuong.
        val codeF7 = server.pairBox.issue(nowSec())
        val oc = OkHttpShapedClient("::1", PORT_POST)
        var f7Error: Throwable? = null
        var f7Http: Int? = null
        var f7Body = ""
        try {
            val r = oc.postPair(codeF7)
            f7Http = r.first
            f7Body = r.second
        } catch (e: Throwable) {
            f7Error = e
        }
        println(
            "    F7 ket qua: http=$f7Http protocol=${oc.lastProtocol} loi=${chainOf(f7Error)}"
        )
        check(
            "F7: /pair dang byte OkHttp, header/than 2 lan ghi -> 200",
            f7Http == 200, "body=$f7Body ${chainOf(f7Error)}"
        )
        val secretF7 = Regex("\"secret\"\\s*:\\s*\"([0-9a-f]+)\"")
            .find(f7Body)?.groupValues?.get(1) ?: ""
        check("F7: /pair tra secret 64 hex", secretF7.length == 64, "len=${secretF7.length}")
        check(
            "F7: van tay thay trong phien TLS khop cert",
            oc.seenFingerprint != null &&
                oc.seenFingerprint.equals(certFp, ignoreCase = true),
            "seen=${oc.seenFingerprint}"
        )
        check(
            "F7: giao thuc TLSv1.2 (nhu client phu huynh that)",
            oc.lastProtocol == "TLSv1.2", "protocol=${oc.lastProtocol}"
        )
    } finally {
        server.stop()
    }
}

/**
 * Chay tung pha trong tien trinh JVM rieng (tham so dong lenh: "der" hoac
 * "post") - runner goi 2 lan. Tach tien trinh cho giong dieu kien may that
 * (hai app la hai tien trinh) va tranh nhieu trang thai TLS giua cac pha.
 */
fun main(args: Array<String>) {
    val mode = args.getOrNull(0) ?: "post"
    println("== TlsIntegrationTest == java=${System.getProperty("java.version")} mode=$mode")
    when (mode) {
        "der" -> runDerChecks()
        else -> runPostChecks()
    }
    println("TONG [$mode]: ${pass + fail} case, PASS=$pass, FAIL=$fail")
    exitProcess(if (fail == 0) 0 else 1)
}
