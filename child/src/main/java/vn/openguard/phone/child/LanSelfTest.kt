package vn.openguard.phone.child

import android.content.Context
import java.io.BufferedReader
import java.io.EOFException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/**
 * TU KIEM TRA MAY CHU (SUA VONG 5, 0.3.8): app tu dong vai TRO CLIENT noi
 * vao may chu HTTPS cua CHINH MINH, tu trong cung tien trinh, qua hai chang:
 *   1) 127.0.0.1:8471 (loopback) - kiem tra tien trinh/may chu con song.
 *   2) IP Wi-Fi cua chinh may (LanStatus.currentIpv4()) - kiem tra ca
 *      giao dien mang that cua may.
 * Moi chang la mot ket noi TLS that (ghim TLS 1.2 nhu app phu huynh) +
 * mot request HTTP that: GET /status KHONG chu ky. Endpoint nay luon tra
 * HTTP 401 (not_paired / missing_timestamp) khi may chu song - bat ky ma
 * HTTP nao tra ve cung chung minh duong TLS + HTTP + dinh tuyen thong;
 * quan trong nhat la request nay KHONG co tac dung phu: khong tieu thu ma
 * ghep noi, khong doi trang thai ghep noi (khac han POST /pair ma sai -
 * van co duong cham vao consumePairCode va ghi su kien "paired" neu trung
 * ma 000000). Ket qua tung chang ghi vao LanStatus de MainActivity hien
 * trong muc Chan doan TLS:
 *   - loopback loi -> loi nam trong tien trinh/may chu.
 *   - loopback OK, IP Wi-Fi loi -> loi o tang mang/giao dien cua may.
 *   - ca hai OK ma phu huynh van loi -> loi o duong router/giua hai may.
 * TrustManager o day chap nhan moi chung chi CO CHU DICH: tu kiem tra chi
 * can chung minh duong di song; viec ghim van tay van do app phu huynh
 * thuc hien o luong ghep noi that.
 * Tu chay mot lan sau khi may chu khoi dong (LanServer goi) va chay lai
 * theo yeu cau bang nut "Tu kiem tra may chu" trong MainActivity.
 */
object LanSelfTest {

    private val inFlight = AtomicBoolean(false)

    /** Chay bat dong bo (khong bao gio chay hai lan song song). */
    fun runAsync(context: Context) {
        if (!inFlight.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        thread(name = "ogp-lan-selftest", isDaemon = true) {
            try {
                val loopback = probe("127.0.0.1")
                val ip = LanStatus.currentIpv4()
                val wifi = if (ip == null) {
                    "khong co IPv4 Wi-Fi (may chua vao mang?)"
                } else {
                    probe(ip)
                }
                LanStatus.recordSelfTest(loopback, wifi)
            } catch (t: Throwable) {
                // SUA VONG 7 (0.3.10): truoc day than luong chi co try/finally -
                // mot Error (vd LinkageError) thoat ra se giet ca tien trinh du
                // day chi la luong chan doan. Nay bat Throwable va ghi ket qua
                // loi vao chinh muc Tu kiem tra.
                runCatching {
                    LanStatus.recordSelfTest(
                        "loi ${t.javaClass.simpleName}: ${t.message}",
                        "loi ${t.javaClass.simpleName}: ${t.message}"
                    )
                }
            } finally {
                inFlight.set(false)
            }
        }
    }

    /** Mot chang kiem tra: TLS toi host:8471 + GET /status, tra ve mo ta ngan gon. */
    private fun probe(host: String): String {
        return try {
            val trustAll = object : X509TrustManager {
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val ctx = SSLContext.getInstance("TLS")
                .apply { init(null, arrayOf(trustAll), SecureRandom()) }
            val socket = ctx.socketFactory.createSocket() as SSLSocket
            socket.connect(InetSocketAddress(host, LanServer.PORT), CONNECT_TIMEOUT_MS)
            socket.soTimeout = READ_TIMEOUT_MS
            // Ghim TLS 1.2 nhu app phu huynh that (Tls12SocketFactory).
            socket.enabledProtocols = arrayOf("TLSv1.2")
            socket.startHandshake()
            val protocol = socket.session.protocol
            val out = socket.getOutputStream()
            out.write(
                "GET /status HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n"
                    .toByteArray(Charsets.UTF_8)
            )
            out.flush()
            val reader = BufferedReader(
                InputStreamReader(socket.getInputStream(), Charsets.UTF_8)
            )
            val statusLine = reader.readLine()
                ?: throw EOFException("ket noi dong ma khong co phan hoi HTTP")
            runCatching { socket.close() }
            val code = statusLine.split(" ").getOrNull(1) ?: "?"
            "OK ($protocol, HTTP $code)"
        } catch (t: Throwable) {
            // SUA VONG 7: bat Throwable thay vi Exception - probe la duong
            // chan doan, ke ca Error cung chi duoc tra ve thanh chu "loi ...".
            val msg = t.message?.takeIf { it.isNotBlank() } ?: "(khong co thong diep)"
            "loi ${t.javaClass.simpleName}: $msg"
        }
    }

    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val READ_TIMEOUT_MS = 6_000
}
