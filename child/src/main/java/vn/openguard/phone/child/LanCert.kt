package vn.openguard.phone.child

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Calendar
import java.util.Date
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509KeyManager
import javax.security.auth.x500.X500Principal

/**
 * Chung chi TLS tu ky cho LanServer - KHOA PHAN MEM (sua TLS vong 3, 0.3.6).
 *
 * Ly do bo AndroidKeyStore: tren may that (Note 10+), ca dac ta khoa ban 1
 * (thieu PSS/DECRYPT) lan ban 2 (da du PSS + DECRYPT, van tay da xoay dung)
 * deu chet giua bat tay - loi phia may chu do Conscrypt ghi lai trong muc
 * Chan doan TLS la "error:04000044:RSA routines:OPENSSL_internal:internal
 * error" (native_crypto.cc:744): BoringSSL that bai khi thuc thi thao tac
 * khoa rieng RSA QUA TANG UY QUYEN AndroidKeyStore tren may nay, du dac ta
 * khoa dung. Test JVM khong bao gio thay loi nay vi SunJSSE dung khoa phan
 * mem truc tiep, khong co tang Keystore o giua.
 *
 * Thiet ke moi: app tu sinh keypair RSA 2048 bang KeyPairGenerator "RSA"
 * THUAN JCE (provider phan mem mac dinh - KHONG chi dinh "AndroidKeyStore")
 * nen moi thao tac ky/giai ma do BoringSSL tu lam trong tien trinh, giong
 * het duong JVM da PASS. Android khong co API cong khai de phat hanh chung
 * chi X.509 tu khoa phan mem (va khong dung BouncyCastle) nen chung chi
 * duoc DUNG BANG TAY bang bo ma hoa DER trong file nay (TBSCertificate v3 +
 * ky SHA256withRSA), roi parse lai bang CertificateFactory de dam bao
 * dung dinh dang. Cap khoa luu ben trong filesDir (khoa rieng PKCS#8 +
 * cert DER); file hong/thieu/khong khop nhau thi sinh lai ca cap.
 *
 * Marker nguon khoa = "software-v1" (ControlState.tlsKeySource): lan chay
 * dau tien sau nang cap se xoa khoa AndroidKeyStore cu + file cu va chuyen
 * sang khoa phan mem (van tay DOI - chap nhan vi ghep noi chua tung thanh
 * cong tren kenh TLS cu).
 *
 * RA SOAT VONG 6 (0.3.9) - cac diem co the nem ngoai le kieu Android tren
 * duong nay (test JVM khong thuc thi duoc): (1) cham AndroidKeyStore de xoa
 * alias cu - da tach thanh deleteLegacyKeystoreAlias() boc rieng tung thao
 * tac, khong bao gio nem ra ngoai; (2) KeyManagerFactory/loai KeyStore mac
 * dinh lech JVM-Android - duong san xuat dung IdentityKeyManager nen khong
 * dinh, ham tien ich sslContextFromKeyStore da chuyen sang xin "PKIX"
 * tuong minh; (3) CertificateFactory parse DER tu dung, KeyFactory/
 * Signature/KeyPairGenerator, doc/ghi filesDir - deu da nam trong
 * runCatching cua tryLoad/loadOrCreateIdentity (hong thi sinh lai cap moi),
 * va o tang tren con duoc AgentService/LanServer boc bang buoc khoi dong
 * rieng + CrashLog ghi lai neu van thoat ra duoc.
 */
object LanCert {

    /** Marker nguon khoa hien tai; ghi vao ControlState khi chuyen doi xong. */
    const val KEY_SOURCE = "software-v1"

    private const val LEGACY_KEYSTORE_ALIAS = "ogp_server_tls"
    private const val KEY_FILE = "ogp_tls_key.pkcs8"
    private const val CERT_FILE = "ogp_tls_cert.der"
    private const val SUBJECT = "CN=OpenGuard Phone"
    private const val PROBE = "ogp-lancert-selftest"

    /** Cap danh tinh TLS: khoa rieng phan mem + chung chi tu ky di kem. */
    class Identity(val privateKey: PrivateKey, val certificate: X509Certificate)

    // ---------------- Sinh moi (thuan JCE - chay ca tren JVM) ----------------

    /** Sinh keypair RSA 2048 phan mem + chung chi tu ky kem theo. */
    fun generateIdentity(): Identity {
        val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val keyPair = kpg.generateKeyPair()
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 3600 * 1000)
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.YEAR, 10)
        }
        var serial = BigInteger(64, SecureRandom())
        if (serial.signum() == 0) serial = BigInteger.ONE
        val cert = buildSelfSignedCertificate(keyPair, serial, notBefore, cal.time)
        return Identity(keyPair.private, cert)
    }

    /**
     * Dung chung chi X.509 v3 tu ky bang DER viet tay va parse lai bang
     * CertificateFactory. issuer = subject = CN=OpenGuard Phone, ky bang
     * SHA256withRSA; extensions: BasicConstraints CA:false (critical),
     * KeyUsage digitalSignature + keyEncipherment (critical), ExtendedKeyUsage
     * serverAuth, SAN dNS:localhost + iP:127.0.0.1.
     */
    fun buildSelfSignedCertificate(
        keyPair: KeyPair,
        serial: BigInteger,
        notBefore: Date,
        notAfter: Date
    ): X509Certificate {
        val algId = Der.seq(
            Der.oid(1, 2, 840, 113549, 1, 1, 11), // sha256WithRSAEncryption
            Der.tlv(0x05, ByteArray(0)) // NULL
        )
        val name = X500Principal(SUBJECT).encoded
        val basicConstraints = Der.extension(
            intArrayOf(2, 5, 29, 19), critical = true,
            valueDer = Der.seq() // cA mac dinh false
        )
        val keyUsage = Der.extension(
            intArrayOf(2, 5, 29, 15), critical = true,
            // BIT STRING: 5 unused bits, bit0 digitalSignature + bit2 keyEncipherment = 0xA0
            valueDer = Der.tlv(0x03, byteArrayOf(5, 0xA0.toByte()))
        )
        val extKeyUsage = Der.extension(
            intArrayOf(2, 5, 29, 37), critical = false,
            valueDer = Der.seq(Der.oid(1, 3, 6, 1, 5, 5, 7, 3, 1)) // serverAuth
        )
        val san = Der.extension(
            intArrayOf(2, 5, 29, 17), critical = false,
            valueDer = Der.seq(
                Der.tlv(0x82, "localhost".toByteArray(Charsets.US_ASCII)), // dNSName [2]
                Der.tlv(0x87, byteArrayOf(127, 0, 0, 1)) // iPAddress [7]
            )
        )
        val tbs = Der.seq(
            Der.explicit(0, Der.integer(BigInteger.valueOf(2))), // version v3
            Der.integer(serial),
            algId,
            name, // issuer
            Der.seq(Der.utcTime(notBefore), Der.utcTime(notAfter)),
            name, // subject
            keyPair.public.encoded, // SubjectPublicKeyInfo (DER san co)
            Der.explicit(3, Der.seq(basicConstraints, keyUsage, extKeyUsage, san))
        )
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initSign(keyPair.private)
            update(tbs)
        }.sign()
        val certDer = Der.seq(tbs, algId, Der.bitString(signature))
        return CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
    }

    // ---------------- Luu ben trong filesDir ----------------

    private val lock = Any()

    /**
     * Nap cap khoa tu [dir]; chua co / file hong / khoa va cert khong khop
     * nhau thi sinh lai ca cap va ghi xuong. Moi lan goi deu doc + kiem
     * chung lai tu dia (chi vai KB, kem mot lan ky/kiem thu) nen file bi
     * thay doi tu ben ngoai luc nao cung bi phat hien.
     */
    fun loadOrCreateIdentity(dir: File): Identity = synchronized(lock) {
        val keyFile = File(dir, KEY_FILE)
        val certFile = File(dir, CERT_FILE)
        tryLoad(keyFile, certFile) ?: run {
            val fresh = generateIdentity()
            runCatching { keyFile.writeBytes(fresh.privateKey.encoded) }
            runCatching { certFile.writeBytes(fresh.certificate.encoded) }
            fresh
        }
    }

    /** Doc + kiem chung cap khoa da luu; bat ky loi nao cung tra null (sinh lai). */
    private fun tryLoad(keyFile: File, certFile: File): Identity? = runCatching {
        if (!keyFile.exists() || !certFile.exists()) return null
        val privateKey = KeyFactory.getInstance("RSA")
            .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certFile.readBytes())) as X509Certificate
        // Khoa va cert phai la mot cap: ky thu bang khoa rieng, kiem bang khoa cong khai trong cert.
        val sig = Signature.getInstance("SHA256withRSA")
        sig.initSign(privateKey)
        sig.update(PROBE.toByteArray(Charsets.UTF_8))
        val signed = sig.sign()
        val verifier = Signature.getInstance("SHA256withRSA")
        verifier.initVerify(cert.publicKey)
        verifier.update(PROBE.toByteArray(Charsets.UTF_8))
        if (!verifier.verify(signed)) return null
        Identity(privateKey, cert)
    }.getOrNull()

    // ---------------- SSLContext + van tay ----------------

    /** SSLContext dung cap khoa phan mem (KeyManager tra dung cap nay). */
    fun sslContext(identity: Identity): SSLContext =
        SSLContext.getInstance("TLS").apply {
            init(arrayOf(IdentityKeyManager(identity)), null, null)
        }

    /**
     * Dung SSLContext tu mot KeyStore bat ky (KeyManagerFactory mac dinh).
     * Giu lai lam tien ich/thu nghiem; duong san xuat dung sslContext(Identity).
     *
     * RA SOAT VONG 6: KeyManagerFactory.getDefaultAlgorithm() va
     * KeyStore.getDefaultType() LECH NHAU giua JVM va Android (JVM: "SunX509"
     * / "pkcs12"; Android/Conscrypt: "PKIX" / "BKS") - mot keystore trong bo
     * nho dung bang loai mac dinh o nen nay co the khong ton tai o nen kia.
     * O day xin thuat toan "PKIX" TUONG MINH (ca SunJSSE lan Conscrypt deu
     * cung cap), loi moi lui ve mac dinh. Duong san xuat khong dung ham nay:
     * IdentityKeyManager bo qua han KeyManagerFactory + loai KeyStore nen
     * khong dinh phan lech nen nay.
     */
    fun sslContextFromKeyStore(ks: KeyStore, password: CharArray?): SSLContext {
        val kmf = runCatching { KeyManagerFactory.getInstance("PKIX") }
            .getOrElse { KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()) }
        kmf.init(ks, password)
        return SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, null)
        }
    }

    /** Van tay SHA-256 (hex thuong) cua mot chung chi bat ky. */
    fun fingerprintSha256Hex(cert: Certificate): String =
        HmacAuth.bytesToHex(MessageDigest.getInstance("SHA-256").digest(cert.encoded))

    // ---------------- Dau Android (Context) ----------------

    /**
     * Chuyen doi mot lan sang khoa phan mem: neu marker trong ControlState
     * chua phai KEY_SOURCE thi xoa file khoa/cert cu + alias AndroidKeyStore
     * cu, ghi marker, roi nap (hoac sinh) cap khoa phan mem va cap nhat van
     * tay trong ControlState. Goi tu LanServer.start(); tu dong, khong bat
     * nguoi dung go app.
     */
    fun ensureSoftwareKey(context: Context) {
        if (ControlState.tlsKeySource(context) != KEY_SOURCE) {
            // SUA VONG 6 (ra soat duong khoi dong): thu NAP cap khoa da co
            // truoc khi don dep. Marker lech (vd SharedPreferences bi xoa)
            // khong co nghia la khoa hong - cap khoa cu con nap + kiem
            // chung duoc thi GIU NGUYEN de van tay khong doi. Chi khi khong
            // nap duoc moi xoa file cu va alias AndroidKeyStore cu.
            val keyFile = File(context.filesDir, KEY_FILE)
            val certFile = File(context.filesDir, CERT_FILE)
            if (tryLoad(keyFile, certFile) == null) {
                runCatching { keyFile.delete() }
                runCatching { certFile.delete() }
                deleteLegacyKeystoreAlias()
            }
            runCatching { ControlState.setTlsKeySource(context, KEY_SOURCE) }
        }
        val identity = loadOrCreateIdentity(context.filesDir)
        ControlState.setCertFingerprint(context, fingerprintSha256Hex(identity.certificate))
    }

    /**
     * Xoa alias TLS cu ("ogp_server_tls") khoi AndroidKeyStore (SUA VONG 6:
     * tach tung thao tac boc rieng). Tren mot so may/OEM, chinh viec cham
     * vao AndroidKeyStore (getInstance/load/containsAlias/deleteEntry) co
     * the nem KeyStoreException/ProviderException - day la mot trong cac
     * diem nghi nem ngoai le kieu Android tren duong khoi dong. Tung thao
     * tac duoc boc rieng de mot buoc hong khong chan cac buoc con lai, va
     * khong buoc nao duoc phep nem ra ngoai: don dep khoa cu la viec phu,
     * khoa phan mem moi la duong chinh.
     */
    private fun deleteLegacyKeystoreAlias() {
        val aks = runCatching {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        }.getOrNull() ?: return
        val hasAlias = runCatching {
            aks.containsAlias(LEGACY_KEYSTORE_ALIAS)
        }.getOrDefault(false)
        if (hasAlias) {
            runCatching { aks.deleteEntry(LEGACY_KEYSTORE_ALIAS) }
        }
    }

    fun sslContext(context: Context): SSLContext =
        sslContext(loadOrCreateIdentity(context.filesDir))

    fun certificate(context: Context): X509Certificate =
        loadOrCreateIdentity(context.filesDir).certificate

    fun fingerprintSha256Hex(context: Context): String =
        fingerprintSha256Hex(certificate(context))

    /** KeyManager co dinh: luon tra dung cap khoa phan mem cua agent. */
    private class IdentityKeyManager(private val identity: Identity) : X509KeyManager {
        override fun getClientAliases(
            keyType: String?,
            issuers: Array<out java.security.Principal>?
        ): Array<String>? = null

        override fun chooseClientAlias(
            keyType: Array<out String>?,
            issuers: Array<out java.security.Principal>?,
            socket: java.net.Socket?
        ): String? = null

        override fun getServerAliases(
            keyType: String?,
            issuers: Array<out java.security.Principal>?
        ): Array<String> = arrayOf(ALIAS)

        override fun chooseServerAlias(
            keyType: String?,
            issuers: Array<out java.security.Principal>?,
            socket: java.net.Socket?
        ): String = ALIAS

        override fun getCertificateChain(alias: String?): Array<X509Certificate> =
            arrayOf(identity.certificate)

        override fun getPrivateKey(alias: String?): PrivateKey = identity.privateKey

        companion object {
            private const val ALIAS = "ogp"
        }
    }

    // ---------------- Bo ma hoa DER viet tay (X.690) ----------------

    private object Der {
        fun concat(vararg parts: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            for (p in parts) out.write(p)
            return out.toByteArray()
        }

        fun tlv(tag: Int, content: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(tag)
            val len = content.size
            if (len < 0x80) {
                out.write(len)
            } else {
                var n = len
                val bytes = mutableListOf<Int>()
                while (n != 0) {
                    bytes.add(0, n and 0xFF)
                    n = n ushr 8
                }
                out.write(0x80 or bytes.size)
                for (b in bytes) out.write(b)
            }
            out.write(content)
            return out.toByteArray()
        }

        fun seq(vararg parts: ByteArray): ByteArray = tlv(0x30, concat(*parts))

        fun integer(value: BigInteger): ByteArray = tlv(0x02, value.toByteArray())

        fun bitString(data: ByteArray): ByteArray =
            tlv(0x03, byteArrayOf(0) + data)

        fun explicit(tagNo: Int, content: ByteArray): ByteArray = tlv(0xA0 + tagNo, content)

        fun oid(vararg arcs: Int): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(40 * arcs[0] + arcs[1])
            for (i in 2 until arcs.size) {
                var v = arcs[i]
                val stack = mutableListOf(v and 0x7F)
                v = v ushr 7
                while (v != 0) {
                    stack.add(0x80 or (v and 0x7F))
                    v = v ushr 7
                }
                for (j in stack.size - 1 downTo 0) out.write(stack[j])
            }
            return tlv(0x06, out.toByteArray())
        }

        /** Extension ::= SEQUENCE { extnID OID, critical BOOLEAN tuy chon, extnValue OCTET STRING } */
        fun extension(oidArcs: IntArray, critical: Boolean, valueDer: ByteArray): ByteArray {
            val parts = mutableListOf(oid(*oidArcs))
            if (critical) parts.add(tlv(0x01, byteArrayOf(0xFF.toByte())))
            parts.add(tlv(0x04, valueDer))
            return seq(*parts.toTypedArray())
        }

        /** UTCTime (yyMMddHHmmssZ, UTC) - du cho khoang hieu luc -1 ngay -> +10 nam hien tai. */
        fun utcTime(date: Date): ByteArray {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { time = date }
            fun p2(v: Int): String = v.toString().padStart(2, '0')
            val s = buildString {
                append(p2(cal.get(Calendar.YEAR) % 100))
                append(p2(cal.get(Calendar.MONTH) + 1))
                append(p2(cal.get(Calendar.DAY_OF_MONTH)))
                append(p2(cal.get(Calendar.HOUR_OF_DAY)))
                append(p2(cal.get(Calendar.MINUTE)))
                append(p2(cal.get(Calendar.SECOND)))
                append('Z')
            }
            return tlv(0x17, s.toByteArray(Charsets.US_ASCII))
        }
    }
}
