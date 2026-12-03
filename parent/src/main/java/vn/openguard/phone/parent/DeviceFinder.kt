package vn.openguard.phone.parent

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Tim agent qua mDNS/NSD (kien truc v0.2 muc 2): discoverServices("_ogphone._tcp.")
 * - dung NGUYEN VAN chuoi loai dich vu ma agent dang ky (LanServer.SERVICE_TYPE).
 * NSD tren Android can MulticastLock de nhan goi multicast trong mang nha:
 * giu lock trong suot thoi gian discover/resolve, nha ngay khi xong.
 * Moi ham deu BLOCKING - chi goi tu thread nen.
 */
class DeviceFinder(context: Context) {

    private val appContext = context.applicationContext
    private val nsdManager =
        appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager =
        appContext.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    data class Endpoint(val host: String, val port: Int)

    /**
     * Ket qua resolve day du (sua loi ghep noi 0.4.1): ngoai host don le con co
     * thuoc tinh TXT "ip4" (IPv4 that agent quang ba) va TOAN BO dia chi resolve
     * duoc (IPv4 + IPv6) de AddressPicker xep thu tu ung vien ma thu lan luot.
     */
    data class ResolvedService(
        val serviceName: String,
        val port: Int,
        val txtIp4: String?,
        val addresses: List<String>
    ) {
        fun candidates(): List<AddressPicker.Candidate> =
            AddressPicker.candidates(txtIp4, addresses, port)
    }

    private fun acquireLock(): WifiManager.MulticastLock =
        wifiManager.createMulticastLock("ogphone-parent").apply {
            setReferenceCounted(false)
            acquire()
        }

    /** Liet ke ten cac dich vu OGPhone thay duoc trong [timeoutMs]; rong neu khong thay. */
    fun listServiceNames(timeoutMs: Long): List<String> {
        val found = mutableListOf<String>()
        val lock = acquireLock()
        val latch = CountDownLatch(1)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                synchronized(found) {
                    if (serviceInfo.serviceName.startsWith("OGPhone") &&
                        serviceInfo.serviceName !in found
                    ) {
                        found.add(serviceInfo.serviceName)
                    }
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                latch.countDown()
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        try {
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            // Loi NSD (hiem) -> tra danh sach da thay duoc (co the rong).
        } finally {
            runCatching { nsdManager.stopServiceDiscovery(listener) }
            runCatching { lock.release() }
        }
        return synchronized(found) { found.toList() }
    }

    /**
     * Resolve mot dich vu thanh ResolvedService (cong + TXT ip4 + moi dia chi).
     * Khop theo [matcher] tren serviceName. Tra null neu het thoi gian/khong
     * thay/resolve loi.
     */
    fun resolveService(matcher: (String) -> Boolean, timeoutMs: Long): ResolvedService? {
        val lock = acquireLock()
        val latch = CountDownLatch(1)
        val result = java.util.concurrent.atomic.AtomicReference<ResolvedService?>(null)
        val resolving = java.util.concurrent.atomic.AtomicBoolean(false)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (result.get() != null) return
                if (!matcher(serviceInfo.serviceName)) return
                if (!resolving.compareAndSet(false, true)) return
                nsdManager.resolveService(
                    serviceInfo,
                    object : NsdManager.ResolveListener {
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            result.set(
                                ResolvedService(
                                    serviceName = resolved.serviceName,
                                    port = resolved.port,
                                    txtIp4 = txtAttribute(resolved, "ip4"),
                                    addresses = allAddresses(resolved)
                                )
                            )
                            latch.countDown()
                        }

                        override fun onResolveFailed(failed: NsdServiceInfo, errorCode: Int) {
                            latch.countDown()
                        }
                    }
                )
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                latch.countDown()
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        try {
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            // Giu result hien tai (thuong la null).
        } finally {
            runCatching { nsdManager.stopServiceDiscovery(listener) }
            runCatching { lock.release() }
        }
        return result.get()
    }

    /** Doc mot thuoc tinh TXT cua ban ghi NSD (giai ma UTF-8); null neu khong co. */
    private fun txtAttribute(info: NsdServiceInfo, key: String): String? {
        val raw = runCatching { info.attributes?.get(key) }.getOrNull() ?: return null
        return runCatching { String(raw, Charsets.UTF_8).trim() }
            .getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Moi dia chi cua dich vu da resolve. getHost() chi cho MOT dia chi (Android
     * hay chon IPv6) nen tu API 34 dung them getHostAddresses() de lay ca IPv4
     * lan IPv6; may cu hon thi chi co dia chi cua getHost().
     */
    private fun allAddresses(info: NsdServiceInfo): List<String> {
        val out = LinkedHashSet<String>()
        if (Build.VERSION.SDK_INT >= 34) {
            runCatching {
                info.hostAddresses.forEach { addr ->
                    addr?.hostAddress?.let { out.add(it) }
                }
            }
        }
        runCatching { info.host?.hostAddress?.let { out.add(it) } }
        return out.toList()
    }

    companion object {
        // Giong het LanServer.SERVICE_TYPE cua phia be (ke ca dau cham cuoi -
        // mau chinh thuc cua Android NsdChat cung dang ky/tim bang chuoi co dau cham).
        const val SERVICE_TYPE = "_ogphone._tcp."
    }
}
