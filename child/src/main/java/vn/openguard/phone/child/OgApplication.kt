package vn.openguard.phone.child

import android.app.Application
import android.content.Context

/**
 * Application class cua agent (them o SUA VONG 6, 0.3.9) - muc dich duy
 * nhat: cai CrashLog SOM NHAT co the trong vong doi tien trinh
 * (attachBaseContext chay truoc moi Activity/Service/Receiver), de ca
 * crash xay ra ngay trong AgentService.onCreate lan dau cung bi ghi lai
 * xuong dia thay vi bien mat cung tien trinh.
 */
class OgApplication : Application() {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        CrashLog.install(this)
    }

    override fun onCreate() {
        super.onCreate()
        // Cai lai phong thu (idempotent): neu attachBaseContext vi ly do
        // nao do chua cai duoc thi day la co hoi som thu hai.
        CrashLog.install(this)
    }
}
