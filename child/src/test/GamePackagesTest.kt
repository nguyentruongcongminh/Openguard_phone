package vn.openguard.phone.child

import java.io.File
import kotlin.system.exitProcess

/**
 * Test JVM cho GameClassify (sua loi 0.3.15): phan loai game thuan tu
 * (category, flags) cua ApplicationInfo. Game foreground duoc tinh gio
 * TRON phien nhu media vi game full man hinh khong phat USER_INTERACTION
 * cua UsageStats - day la dieu kien de nhanh tinh-tron trong
 * SessionLedger duoc kich hoat dung cho game.
 *
 * Gia tri hang so doi chieu android.jar API 34 (javap, 2026-11-24):
 * CATEGORY_GAME = 0, CATEGORY_UNDEFINED = -1, FLAG_IS_GAME = 33554432.
 * Mot so category that khac: AUDIO = 1, VIDEO = 2, IMAGE = 3, SOCIAL = 4,
 * NEWS = 5, MAPS = 6, PRODUCTIVITY = 7, ACCESSIBILITY = 8.
 */
private var pass = 0
private var fail = 0

private fun check(name: String, cond: Boolean) {
    if (cond) { pass++; println("PASS: $name") }
    else { fail++; println("FAIL: $name") }
}

fun main() {
    // 1. Category GAME, khong co dac biet: la game.
    check("category GAME -> game", GameClassify.classify(0, 0))

    // 2. Category khac (PRODUCTIVITY) + co FLAG_IS_GAME: la game.
    check("co FLAG_IS_GAME -> game", GameClassify.classify(7, 33554432))

    // 3. Category GAME + FLAG_IS_GAME: la game.
    check("category GAME + FLAG_IS_GAME -> game", GameClassify.classify(0, 33554432))

    // 4. Category VIDEO (YouTube khai appCategory video), khong co: khong phai game
    //    (media da co danh sach MediaPackages rieng, khong lan sang nhanh game).
    check("category VIDEO khong co -> khong phai game", !GameClassify.classify(2, 0))

    // 5. Category UNDEFINED (-1), flags chi co cac co thong thuong khac
    //    (vd FLAG_HAS_CODE = 4, FLAG_ALLOW_BACKUP = 32768): khong phai game.
    check("category UNDEFINED + co thuong -> khong phai game", !GameClassify.classify(-1, 4 or 32768))

    // 6. FLAG_IS_GAME nam giua cac co khac: van nhan ra (phep AND dung bit).
    check("FLAG_IS_GAME lan trong flags -> game", GameClassify.classify(-1, 33554432 or 4 or 32768))

    // 7. Hang so trong code khop android.jar API 34.
    check(
        "hang so khop API 34",
        GameClassify.CATEGORY_GAME == 0 && GameClassify.FLAG_IS_GAME == 33554432
    )

    // --- 0.3.17: classifyExtended (ca Aniimo) ---

    // 8. Khong co game nhung co meta-data Play Games APP_ID: la game.
    check(
        "co meta-data Play Games -> game (extended)",
        GameClassify.classifyExtended(-1, 4 or 32768, hasPlayGamesMeta = true, inExtraList = false)
    )

    // 9. Khong co gi, chi nam trong danh sach bo sung: la game.
    check(
        "trong danh sach bo sung -> game (extended)",
        GameClassify.classifyExtended(-1, 0, hasPlayGamesMeta = false, inExtraList = true)
    )

    // 10. Khong tin hieu nao: khong phai game.
    check(
        "khong tin hieu nao -> khong phai game (extended)",
        !GameClassify.classifyExtended(-1, 4 or 32768, hasPlayGamesMeta = false, inExtraList = false)
    )

    // 11. Tin hieu goc van duoc giu trong ban mo rong (category GAME).
    check(
        "category GAME van la game (extended)",
        GameClassify.classifyExtended(0, 0, hasPlayGamesMeta = false, inExtraList = false)
    )

    // 12. Danh sach bo sung chua dung ca Aniimo that; package la thi khong.
    check(
        "EXTRA_GAME_PACKAGES chua com.x.aniimos",
        GameClassify.isExtraGamePackage("com.x.aniimos")
    )
    check(
        "package la khong nam trong danh sach bo sung",
        !GameClassify.isExtraGamePackage("com.example.khongphai")
    )

    // --- 0.3.18: hoi quy cau truc GamePackages/Manifest (loi may that
    // 2026-11-28: 0.3.17 PASS JVM nhung chet tren may vi kiem danh sach
    // bo sung nam SAU getApplicationInfo trong cung runCatching, va
    // manifest thieu <queries> nen Android 11+ an package game). Hai
    // kiem nay quet dung file se vao APK, khong quet logic thuan. ---

    var root: File? = File("").absoluteFile
    var found: File? = null
    repeat(8) {
        val d = root ?: return@repeat
        if (File(d, "child/src/main/java").isDirectory) { if (found == null) found = d }
        root = d.parentFile
    }
    check("tim thay thu muc goc project (quet nguon 0.3.18)", found != null)
    if (found != null) {
        val gpSrc = File(
            found,
            "child/src/main/java/vn/openguard/phone/child/GamePackages.kt"
        ).readText()
        val idxExtra = gpSrc.indexOf("if (GameClassify.isExtraGamePackage(pkg)) return true")
        val idxPm = gpSrc.indexOf("context.packageManager.getApplicationInfo")
        check(
            "danh sach bo sung duoc kiem TRUOC getApplicationInfo (0.3.18)",
            idxExtra >= 0 && idxPm >= 0 && idxExtra < idxPm
        )
        val manifest = File(found, "child/src/main/AndroidManifest.xml").readText()
        check(
            "manifest co <queries> MAIN+LAUNCHER (0.3.18)",
            manifest.contains("<queries>") &&
                manifest.contains("android.intent.action.MAIN") &&
                manifest.contains("android.intent.category.LAUNCHER")
        )

        // --- 0.3.19: day tin hieu cham + cong game (sua dem thua) ---
        val a11yCfg = File(
            found, "child/src/main/res/xml/accessibility_config.xml"
        ).readText()
        check(
            "accessibility_config dang ky su kien cham (0.3.19)",
            a11yCfg.contains("typeTouchInteractionStart") &&
                a11yCfg.contains("typeTouchInteractionEnd")
        )
        val basSrc = File(
            found,
            "child/src/main/java/vn/openguard/phone/child/BlockAccessibilityService.kt"
        ).readText()
        check(
            "BlockAccessibilityService ghi moc cham vao PresenceState (0.3.19)",
            basSrc.contains("TYPE_TOUCH_INTERACTION_START") &&
                basSrc.contains("PresenceState.recordTouch")
        )
        val agentSrc = File(
            found,
            "child/src/main/java/vn/openguard/phone/child/AgentService.kt"
        ).readText()
        check(
            "AgentService co cong man hinh + khoa man hinh + broadcast (0.3.21)",
            agentSrc.contains("isInteractive") &&
                agentSrc.contains("isKeyguardLocked") &&
                agentSrc.contains("ACTION_USER_PRESENT") &&
                agentSrc.contains("ACTION_SCREEN_OFF") &&
                agentSrc.contains("PresenceState.lastTouchMs") &&
                !agentSrc.contains("return !PresenceState.touchChannelSeen")
        )

        // --- 0.3.20 + 0.3.21: phuc hoi phien khi mu & vong doi man hinh ---
        val ledgerSrc = File(
            found,
            "child/src/main/java/vn/openguard/phone/child/SessionLedger.kt"
        ).readText()
        check(
            "SessionLedger co restoreSession + snapshot + onScreenOff/Unlocked (0.3.21)",
            ledgerSrc.contains("fun restoreSession(") &&
                ledgerSrc.contains("fun openSessionPackages(") &&
                ledgerSrc.contains("fun lastInteractionSnapshot(") &&
                ledgerSrc.contains("fun onScreenOff(") &&
                ledgerSrc.contains("fun onScreenUnlocked(")
        )
        val trackerSrc = File(
            found,
            "child/src/main/java/vn/openguard/phone/child/UsageTracker.kt"
        ).readText()
        check(
            "UsageTracker phuc hoi da lop: Accessibility + UsageStats delta + lookback toi now + probe (0.3.22)",
            trackerSrc.contains("recoverIfBlind") &&
                trackerSrc.contains("queryEvents(now - LOOKBACK_MS, now)") &&
                trackerSrc.contains("INTERVAL_BEST") &&
                trackerSrc.contains("KEYGUARD_HIDDEN") &&
                trackerSrc.contains("SCREEN_NON_INTERACTIVE") &&
                trackerSrc.contains("ACTIVITY_STOPPED") &&
                trackerSrc.contains("queryAndAggregateUsageStats")
        )
        val presenceSrc = File(
            found,
            "child/src/main/java/vn/openguard/phone/child/PresenceState.kt"
        ).readText()
        check(
            "PresenceState + BlockAccessibilityService theo doi cua so foreground TRUOC nhanh khoa (0.3.21)",
            presenceSrc.contains("lastTouchPkg") &&
                presenceSrc.contains("activeWindowPkg") &&
                basSrc.contains("event.packageName") &&
                basSrc.indexOf("PresenceState.recordForegroundWindow") in 0 until basSrc.indexOf("if (!LockEnforcer.isLocked) return")
        )

        // --- 0.3.21: nhan dien game engine + WAL DB + xoa text +60 phut cu ---
        check(
            "engine Unity meta-data -> game (0.3.21)",
            GameClassify.classifyFull(-1, 0, listOf("unity.build-id"), emptyList(), false)
        )
        check(
            "engine Unity activity -> game (0.3.21)",
            GameClassify.classifyFull(-1, 0, emptyList(), listOf("com.unity3d.player.UnityPlayerActivity"), false)
        )
        check(
            "engine Unreal activity -> game (0.3.21)",
            GameClassify.classifyFull(-1, 0, emptyList(), listOf("com.epicgames.ue4.GameActivity"), false)
        )
        check(
            "engine Cocos/Godot/GameActivity/NativeActivity/SDL/Corona -> game (0.3.22)",
            GameClassify.classifyFull(-1, 0, emptyList(), listOf("org.cocos2dx.cpp.AppActivity"), false) &&
                GameClassify.classifyFull(-1, 0, emptyList(), listOf("org.godotengine.godot.Godot"), false) &&
                GameClassify.classifyFull(-1, 0, emptyList(), listOf("com.google.androidgamesdk.GameActivity"), false) &&
                GameClassify.classifyFull(-1, 0, emptyList(), listOf("android.app.NativeActivity"), false) &&
                GameClassify.classifyFull(-1, 0, emptyList(), listOf("com.example.SDLActivity"), false) &&
                GameClassify.classifyFull(-1, 0, emptyList(), listOf("com.ansca.corona.CoronaActivity"), false)
        )
        check(
            "app thuong khong co co/engine -> khong phai game (0.3.21)",
            !GameClassify.classifyFull(-1, 4, listOf("com.google.android.gms.version"), listOf("com.example.MainActivity"), false)
        )
        val dbSrc = File(found, "child/src/main/java/vn/openguard/phone/child/UsageDb.kt").readText()
        check(
            "UsageDb bat WAL + transaction trong addUsage (0.3.21)",
            dbSrc.contains("enableWriteAheadLogging") && dbSrc.contains("beginTransaction")
        )
        val blockSrc = File(found, "child/src/main/java/vn/openguard/phone/child/BlockActivity.kt").readText()
        val mainSrc = File(found, "child/src/main/java/vn/openguard/phone/child/MainActivity.kt").readText()
        check(
            "BlockActivity + MainActivity khong con text +60 phut cu (0.3.21)",
            !blockSrc.contains("+60 phút") && !mainSrc.contains("+60 phút")
        )

        // --- 0.3.22: sua loi dem lien tuc khi tat man hinh & game bi tran 5p ---
        check(
            "AgentService kiem Display.STATE_ON + RECEIVER_EXPORTED + activePlaybackConfigurations (0.3.22)",
            agentSrc.contains("DisplayManager") &&
                agentSrc.contains("Display.STATE_ON") &&
                agentSrc.contains("Context.RECEIVER_EXPORTED") &&
                agentSrc.contains("activePlaybackConfigurations") &&
                agentSrc.contains("supportsScreenOffAudio")
        )
        check(
            "UsageTracker luu KEY_SCREEN_USABLE + tu sua sai bang UsageStats delta + loc app nguoi dung (0.3.22)",
            trackerSrc.contains("KEY_SCREEN_USABLE") &&
                trackerSrc.contains("recoverOrCorrectFromStatsDelta") &&
                trackerSrc.contains("isTrackableUserApp") &&
                trackerSrc.contains("enforceScreenOff") &&
                !trackerSrc.contains("maxOf(resumeTs, last)")
        )
        check(
            "GamePackages khong cache false khi getPackageInfo loi + dung activeWindowClass (0.3.22)",
            gpSrc.contains("activitiesReadOk") &&
                gpSrc.contains("PresenceState.activeWindowClass")
        )
        val mediaSrc = File(found, "child/src/main/java/vn/openguard/phone/child/MediaPackages.kt").readText()
        check(
            "MediaPackages tach supportsScreenOffAudio (chi giu app nghe nhac nen) (0.3.22)",
            mediaSrc.contains("fun supportsScreenOffAudio(") &&
                mediaSrc.contains("BACKGROUND_AUDIO")
        )
    }

    println("TONG: ${pass + fail} case, PASS=$pass, FAIL=$fail")
    exitProcess(if (fail == 0) 0 else 1)
}
