package vn.openguard.phone.child

/**
 * Danh sach package media/video pho bien (0.3.13): app thuoc danh sach nay
 * dang o foreground thi coi la DANG DUNG (dang phat media) ke ca khi tat
 * tieng. Day la tin hieu media DUY NHAT kha thi bang API cong khai: nhanh
 * am thanh theo UID cua AudioManager khong dung duoc vi getClientUid()/
 * getPlayerState() la @SystemApi (xem isFullCountFor trong AgentService).
 * Heuristic theo danh sach nen khong bao phu tuyet doi: player la ngoai
 * danh sach, hoac video trong trinh duyet, thi phien bi ap tran idle 5
 * phut nhu phien thuong (gioi han da ghi trong bao cao 0.3.13).
 */
object MediaPackages {

    private val KNOWN = setOf(
        "com.google.android.youtube",              // YouTube
        "com.google.android.apps.youtube.kids",    // YouTube Kids
        "com.google.android.apps.youtube.music",   // YouTube Music
        "com.netflix.mediaclient",                 // Netflix
        "com.ss.android.ugc.trill",                // TikTok (quoc te)
        "com.zhiliaoapp.musically",                // TikTok (ban con lai)
        "org.videolan.vlc",                        // VLC
        "com.mxtech.videoplayer.ad",               // MX Player
        "com.mxtech.videoplayer.pro",              // MX Player Pro
        "com.disney.disneyplus",                   // Disney+
        "com.amazon.avod.thirdpartyclient",        // Prime Video
        "com.spotify.music"                        // Spotify
    )

    private val BACKGROUND_AUDIO = setOf(
        "com.spotify.music",
        "com.google.android.apps.youtube.music",
        "com.google.android.youtube",
        "org.videolan.vlc",
        "com.mxtech.videoplayer.ad",
        "com.mxtech.videoplayer.pro"
    )

    fun isKnownMediaApp(pkg: String): Boolean = pkg in KNOWN

    /** Chi giu tinh gio tat man hinh cho app ho tro phat am thanh nen that (khong giu TikTok/Netflix...). */
    fun supportsScreenOffAudio(pkg: String): Boolean = pkg in BACKGROUND_AUDIO
}
