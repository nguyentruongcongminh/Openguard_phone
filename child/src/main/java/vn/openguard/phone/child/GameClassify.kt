package vn.openguard.phone.child

/**
 * Phan loai game THUAN (khong dung API Android) - tach khoi GamePackages
 * de chay test JVM duoc, giong mau SessionLedger/CrashFormat.
 *
 * Hang so lay nguyen gia tri tu android.jar API 34 (da doi chieu bang
 * javap ngay 2026-11-24): ApplicationInfo.CATEGORY_GAME = 0,
 * ApplicationInfo.FLAG_IS_GAME = 33554432 (0x02000000). Ca hai co tu
 * API 26, an toan cho minSdk 30.
 */
object GameClassify {

    const val CATEGORY_GAME = 0
    const val FLAG_IS_GAME = 33554432
    const val PLAY_GAMES_APP_ID_META = "com.google.android.gms.games.APP_ID"

    /** True neu la game: category GAME hoac co FLAG_IS_GAME trong flags. */
    fun classify(category: Int, flags: Int): Boolean =
        category == CATEGORY_GAME || (flags and FLAG_IS_GAME) != 0

    /**
     * Danh sach bo sung cac package GAME da biet (uu tien kiem truoc
     * PackageManager — bao gom cac ca khong khai co game trong manifest
     * nhu Aniimo com.x.aniimos va cac game pho bien tre hay choi).
     */
    val EXTRA_GAME_PACKAGES: Set<String> = setOf(
        "com.x.aniimos",
        "com.roblox.client",
        "com.mojang.minecraftpe",
        "com.dts.freefireth",
        "com.dts.freefiremax",
        "com.garena.game.kgvn",
        "com.vng.pubgmobile",
        "com.tencent.ig",
        "com.miHoYo.GenshinImpact",
        "com.supercell.brawlstars",
        "com.supercell.clashofclans",
        "com.supercell.clashroyale",
        "com.kiloo.subwaysurf",
        "com.kitkagames.fallbuddies",
        "com.innersloth.spacemafia",
        "com.robtopx.geometryjump",
        "com.robtopx.geometryjumplite"
    )

    fun isExtraGamePackage(pkg: String): Boolean = pkg in EXTRA_GAME_PACKAGES

    /**
     * Phan loai game MO RONG (0.3.17): game khi BAT KY tin hieu nao dung —
     * (1) category/flag nhu classify goc; (2) manifest co meta-data
     * Play Games; (3) package nam trong danh sach bo sung EXTRA_GAME_PACKAGES.
     */
    fun classifyExtended(
        category: Int,
        flags: Int,
        hasPlayGamesMeta: Boolean,
        inExtraList: Boolean,
    ): Boolean = classify(category, flags) || hasPlayGamesMeta || inExtraList

    /**
     * Dau hieu game engine trong manifest meta-data va danh sach Activity (0.3.21):
     * bat duoc cac game full man hinh (Unity, Unreal, Cocos2d-x, Godot, SDL,
     * libGDX, GameMaker, Defold, Android GameActivity, NativeActivity) ngay ca
     * khi nha phat hanh quen khai bao appCategory="game" / FLAG_IS_GAME.
     */
    fun hasGameEngineSignature(
        metaKeys: Collection<String>,
        activityNames: Collection<String>
    ): Boolean {
        for (key in metaKeys) {
            if (key == PLAY_GAMES_APP_ID_META) return true
            if (key in GAME_META_EXACT) return true
            if (GAME_META_PREFIXES.any { key.startsWith(it) }) return true
        }
        for (act in activityNames) {
            if (act == "android.app.NativeActivity") return true
            if (GAME_ACTIVITY_MARKERS.any { act.contains(it) }) return true
        }
        return false
    }

    /** Phan loai day du (0.3.21): gop classifyExtended + dau hieu game engine. */
    fun classifyFull(
        category: Int,
        flags: Int,
        metaKeys: Collection<String>,
        activityNames: Collection<String>,
        inExtraList: Boolean
    ): Boolean {
        val hasPlayGames = PLAY_GAMES_APP_ID_META in metaKeys
        return classifyExtended(category, flags, hasPlayGames, inExtraList) ||
            hasGameEngineSignature(metaKeys, activityNames)
    }

    private val GAME_META_EXACT = setOf(
        "unity.build-id",
        "unity.splash-mode",
        "unity.splash-enable",
        "unityplayer.SkipPermissionsDialog"
    )

    private val GAME_META_PREFIXES = listOf(
        "com.epicgames.ue4.",
        "com.epicgames.unreal.",
        "unity."
    )

    private val GAME_ACTIVITY_MARKERS = listOf(
        "com.unity3d.player.",
        "com.unity3d.",
        "UnityPlayerActivity",
        "UnityPlayerGameActivity",
        "com.epicgames.ue4.",
        "com.epicgames.unreal.",
        "org.cocos2dx.",
        "Cocos2dx",
        "com.cocos.",
        "org.godotengine.",
        "com.google.androidgamesdk.",
        "org.libsdl.app.",
        "SDLActivity",
        "com.yoyogames.",
        "com.dynamo.android.",
        "com.badlogic.gdx.",
        "com.ansca.corona."
    )
}
