package vn.openguard.phone.child

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager

/**
 * Nhan dien app GAME de tinh gio TRON phien khi man hinh dang bat va mo khoa
 * (0.3.15 -> 0.3.18 -> 0.3.21).
 *
 * Luong kiem tra:
 * 1) Danh sach bo sung GameClassify.EXTRA_GAME_PACKAGES kiem TRUOC va DOC LAP
 *    voi PackageManager (tranh loi package visibility Android 11+).
 * 2) Doc ApplicationInfo (GET_META_DATA) va danh sach Activity (GET_ACTIVITIES)
 *    de phan loai qua GameClassify.classifyFull: CATEGORY_GAME, FLAG_IS_GAME,
 *    Play Games APP_ID, va dau hieu game engine (Unity, Unreal, Cocos, Godot,
 *    GameActivity, NativeActivity, SDL, libGDX, GameMaker, Defold).
 * 3) Loi PackageManager KHONG cache false de lan goi sau thu lai duoc.
 */
object GamePackages {

    private val cache = mutableMapOf<String, Boolean>()

    /** Package [pkg] tren may nay co phai game khong (co cache). */
    fun isGameApp(context: Context, pkg: String): Boolean {
        if (GameClassify.isExtraGamePackage(pkg)) return true
        val liveClass = if (PresenceState.activeWindowPkg == pkg) PresenceState.activeWindowClass else null
        if (!liveClass.isNullOrEmpty() &&
            GameClassify.hasGameEngineSignature(emptyList(), listOf(liveClass))
        ) {
            synchronized(cache) { cache[pkg] = true }
            return true
        }
        synchronized(cache) { cache[pkg]?.let { return it } }
        var activitiesReadOk = true
        val result = runCatching {
            val info: ApplicationInfo =
                context.packageManager.getApplicationInfo(pkg, PackageManager.GET_META_DATA)
            val metaKeys: Set<String> = info.metaData?.keySet().orEmpty()
            val activityNames: List<String> = runCatching {
                context.packageManager.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES)
                    .activities?.mapNotNull { it.name }.orEmpty()
            }.getOrElse {
                activitiesReadOk = false
                emptyList()
            }
            val allActivities = if (!liveClass.isNullOrEmpty()) {
                activityNames + liveClass
            } else {
                activityNames
            }
            GameClassify.classifyFull(
                category = info.category,
                flags = info.flags,
                metaKeys = metaKeys,
                activityNames = allActivities,
                inExtraList = false
            )
        }.getOrElse {
            // Loi doc PackageManager (khong-visible, vua bi go...): KHONG
            // cache false — lan goi sau phai co co hoi thu lai.
            return false
        }
        // Chi cache false khi doc du ca ApplicationInfo lan danh sach Activity;
        // neu getPackageInfo(GET_ACTIVITIES) loi (vd TransactionTooLargeException),
        // khong khoa cung false de lan sau hoac liveClass co co hoi nhan dien.
        if (result || activitiesReadOk) {
            synchronized(cache) { cache[pkg] = result }
        }
        return result
    }
}
