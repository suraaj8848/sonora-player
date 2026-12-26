package app.sonora.player

import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo

/** Makes things go wrong that YouTube does only now and then. */
object Spoil {
    /** While `act` runs, these servers answer that too much was asked. */
    fun <T> limited(vararg hosts: String, act: () -> T): T {
        val f = okhttp3.OkHttpClient::class.java.getDeclaredField("interceptors").apply { isAccessible = true }
        val before = f.get(Online.http)
        f.set(Online.http, listOf(okhttp3.Interceptor { c ->
            if (c.request().url.host !in hosts) c.proceed(c.request())
            else okhttp3.Response.Builder().request(c.request()).protocol(okhttp3.Protocol.HTTP_2).code(403).message("").header("Content-Type", "text/html; charset=utf-8").body("Sorry...".toResponseBody()).build()
        }))
        try { return act() } finally { f.set(Online.http, before) }
    }

    /** Otherwise the app would go easy on YouTube for ten minutes, also in the tests that follow. */
    fun forgetLimit() = Online::class.java.getDeclaredField("limitedAt").apply { isAccessible = true }.setLong(null, 0)

    /** The remembered addresses of a song get signatures that do not fit. */
    fun next(id: String) {
        runBlocking { Online.song(id) }
        val infos = Online::class.java.getDeclaredField("infos").apply { isAccessible = true }.get(null) as Map<*, *>
        val entry = infos[id]!!
        val info = entry.javaClass.getDeclaredField("info").apply { isAccessible = true }.get(entry) as StreamInfo
        info.audioStreams = info.audioStreams.filter { it.isUrl }.map { s ->
            AudioStream.Builder().setId(s.id).setContent(s.content.replace(Regex("([?&]l?sig=)"), "$1A"), true).setMediaFormat(s.format).setDeliveryMethod(s.deliveryMethod)
                .setAverageBitrate(s.averageBitrate).setAudioTrackType(s.audioTrackType).setItagItem(s.itagItem!!).build()
        }
        val code = (runCatching { Online.part(Online.audio(id).url, 0, 1000) }.exceptionOrNull() as? Online.Refused)?.code
        check(code == 403) { "YouTube answered $code, not 403" }
    }
}
