package vn.openguard.phone.child

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream

/**
 * Bo doc/phan tich HTTP request toi thieu cua LanServer - tach rieng thanh
 * code THUAN JVM (khong phu thuoc Android) de test tich hop dung DUNG logic
 * san xuat, khong con ban sao trong SimServer.
 *
 * SUA VONG 4 (0.3.7) - liem khuyet cu: ban doc trong LanServer tra `null`
 * LANG LE o 3 duong (EOF truoc khi du header, header qua dai, request line
 * hong) va chap nhan body doc thieu byte ma khong noi gi. Tren may that
 * 2026-11-20 22:05, ket noi chet dung o mot trong cac duong do: may be ghi
 * "0 loi bat tay, 0 request phuc vu", phu huynh chi thay "unexpected end of
 * stream" - khong dau vet nao de doi chieu. Nay moi duong chet tra ve
 * [Result.Failed] kem GIAI DOAN + chi tiet (so byte da doc / can doc) de
 * LanServer ghi vao chan doan (LanStatus) truoc khi dong ket noi.
 *
 * Dinh dang doc (khong doi so voi truoc):
 * - Header: doc tung byte toi CRLFCRLF (chiu duoc moi kieu phan doan goi -
 *   header va than den o cac goi/ghi rieng nhau nhu tren Wi-Fi that).
 * - Than: doc DUNG DU Content-Length byte bang vong lap (khong phu thuoc
 *   mot lan read() duy nhat); EOF giua chung = Failed, khong xu ly body cut.
 */
object HttpRequestReader {

    const val MAX_HEADER_BYTES = 16 * 1024
    const val MAX_BODY_BYTES = 64 * 1024

    data class Request(
        val method: String,
        val target: String, // path + query nguyen van trong request line
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: String
    ) {
        /** Request line nguyen van (cho chan doan "request gan nhat"). */
        val requestLine: String get() = "$method $target"
    }

    sealed class Result {
        data class Ok(val request: Request) : Result()

        /** Chet khi doc: [stage] la giai doan ("doc-header"/"doc-body"), [detail] la chi tiet so lieu. */
        data class Failed(val stage: String, val detail: String) : Result()
    }

    fun read(input: BufferedInputStream): Result {
        // --- Header: tung byte toi \r\n\r\n ---
        val headerBytes = ByteArrayOutputStream()
        var matched = 0
        val terminator = byteArrayOf(
            '\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte()
        )
        while (headerBytes.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b < 0) {
                return Result.Failed(
                    "doc-header",
                    "EOF sau ${headerBytes.size()} byte header (chua gap CRLFCRLF) - " +
                        "client dong ket noi giua chung hoac khong gui gi"
                )
            }
            headerBytes.write(b)
            matched = when {
                b.toByte() == terminator[matched] -> matched + 1
                // Bat dau lai tu chinh byte nay neu no la '\r' (chong truong hop "\r\r\n\r\n").
                b.toByte() == terminator[0] -> 1
                else -> 0
            }
            if (matched == 4) break
        }
        if (matched != 4) {
            return Result.Failed(
                "doc-header",
                "header vuot $MAX_HEADER_BYTES byte ma chua ket thuc"
            )
        }
        // SUA VONG 7 (0.3.10): truoc day goi ham toString cua
        // ByteArrayOutputStream voi tham so la mot Charset - ham do chi co
        // tu API 33 (Android 13); may be chay Android 11/12 (minSdk 30) nen
        // moi ket noi toi deu no NoSuchMethodError (Error, khong phai
        // Exception) trong luong xu ly ket noi va giet ca tien trinh (crash
        // ghi tren may that 0.3.9, thread ogp-lan-conn). Nay dung
        // String(bytes, charset) - co mat tu API 1. Test ApiLevelScanTest
        // cam mau loi goi do quay lai.
        val lines = String(headerBytes.toByteArray(), Charsets.UTF_8).split("\r\n")
        val parts = lines[0].split(" ")
        if (parts.size < 2) {
            return Result.Failed(
                "doc-header",
                "request line hong: '${lines[0].take(80)}'"
            )
        }
        val method = parts[0].uppercase()
        val target = parts[1]
        val headers = mutableMapOf<String, String>()
        for (i in 1 until lines.size) {
            val idx = lines[i].indexOf(':')
            if (idx > 0) {
                headers[lines[i].substring(0, idx).trim().lowercase()] =
                    lines[i].substring(idx + 1).trim()
            }
        }

        // --- Than: doc dung du Content-Length bang vong lap ---
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
            return Result.Failed(
                "doc-header",
                "Content-Length khong hop le: $contentLength (gioi han $MAX_BODY_BYTES)"
            )
        }
        val bodyBytes = ByteArray(contentLength)
        var read = 0
        while (read < bodyBytes.size) {
            val n = input.read(bodyBytes, read, bodyBytes.size - read)
            if (n < 0) {
                return Result.Failed(
                    "doc-body",
                    "EOF giua than request: can $contentLength byte, moi doc duoc $read byte " +
                        "($method $target)"
                )
            }
            read += n
        }

        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "")
            .split('&')
            .filter { it.contains('=') }
            .associate {
                it.substringBefore('=') to it.substringAfter('=')
            }
        return Result.Ok(
            Request(method, target, path, query, headers, String(bodyBytes, Charsets.UTF_8))
        )
    }
}
