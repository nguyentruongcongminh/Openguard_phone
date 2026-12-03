package vn.openguard.phone.child

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Khoi dong lai AgentService sau khi may khoi dong xong (F6 / tieu chi nghiem thu 4). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            // SUA VONG 6 (0.3.9): cai CrashLog truoc (tien trinh vua sinh ra
            // tu su kien boot - OgApplication da cai, day la lop phong thu)
            // va boc startForegroundService: ngoai le tai day truoc kia vang
            // ca tien trinh vua khoi dong ma khong de lai dau vet nao.
            CrashLog.install(context)
            runCatching {
                context.startForegroundService(Intent(context, AgentService::class.java))
            }
        }
    }
}
