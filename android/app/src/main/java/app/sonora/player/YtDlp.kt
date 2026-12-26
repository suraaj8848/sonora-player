package app.sonora.player

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File

/** Runs yt-dlp with the Python that is packed into the app. */
object YtDlp {
    private var started = false
    val program: File get() = File(Platform.app.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp")

    /** Unpacks the engine on first use only, so it costs nothing at app start. */
    @Synchronized fun start() {
        if (started) return
        YoutubeDL.getInstance().init(Platform.app)
        started = true
    }

    /** Options are flags, or a flag followed by its value. */
    fun run(url: String, options: List<String>): String {
        start()
        val r = YoutubeDLRequest(url)
        var i = 0
        while (i < options.size) { if (i + 1 < options.size && !options[i + 1].startsWith("--")) r.addOption(options[i], options[++i]) else r.addOption(options[i]); i++ }
        return YoutubeDL.getInstance().execute(r).out
    }
}
