package app.sonora.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.File
import java.io.IOException

/** Songs already heard replay from here without using data. Only one may exist per process. */
private object StreamCache {
    @Volatile private var cache: SimpleCache? = null
    fun get(c: Context) = cache ?: synchronized(this) {
        cache ?: SimpleCache(File(c.cacheDir, "stream"), LeastRecentlyUsedCacheEvictor(512L * 1024 * 1024), StandaloneDatabaseProvider(c)).also { cache = it }
    }
}

/** Turns a sonora:// address into the downloaded file or a fresh stream, only at the moment it is played. */
private fun dataSource(c: Context): DataSource.Factory {
    val cached = CacheDataSource.Factory().setCache(StreamCache.get(c)).setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        .setUpstreamDataSourceFactory(OkHttpDataSource.Factory(Online.streaming).setUserAgent(Online.AGENT))
    return ResolvingDataSource.Factory(DefaultDataSource.Factory(c, cached)) { spec ->
        if (spec.uri.scheme != "sonora") return@Factory spec
        val id = spec.uri.lastPathSegment.orEmpty()
        val video = spec.uri.authority == "ytv"
        if (!video) Downloads.file("yt:$id")?.let { return@Factory spec.withUri(Uri.parse(it)) }
        try {
            val pick = if (video) Online.video(id) else Online.audio(id)
            spec.buildUpon().setUri(pick.url).setKey("$id-${pick.itag}").build()
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw NoAddress(e)
        }
    }
}

/** Neither engine knows where to get this song. */
private class NoAddress(e: Exception) : IOException(e)

private fun causes(e: Throwable) = generateSequence(e) { it.cause }.take(8)

/** The server knows the address but does not want to send the song. */
fun refused(e: Throwable) = causes(e).filterIsInstance<HttpDataSource.InvalidResponseCodeException>().any { it.responseCode in setOf(403, 404, 410) }

/** Replaces a refused address at once, while the sound that is already here plays on. */
private class Renewing : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        // Both engines were asked already.
        if (causes(info.exception).any { it is NoAddress }) return C.TIME_UNSET
        val song = info.loadEventInfo.dataSpec.uri.takeIf { it.scheme == "sonora" }?.lastPathSegment
        if (song == null || !refused(info.exception)) return super.getRetryDelayMsFor(info)
        Online.forget(song)
        return 0
    }
    override fun getMinimumLoadableRetryCount(dataType: Int) = 3
}

class Sources private constructor(private val base: DefaultMediaSourceFactory) : MediaSource.Factory by base {
    constructor(c: Context) : this(DefaultMediaSourceFactory(dataSource(c.applicationContext)).setLoadErrorHandlingPolicy(Renewing()))

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val uri = mediaItem.localConfiguration?.uri
        val sound = base.createMediaSource(mediaItem)
        if (uri?.scheme != "sonora" || uri.getQueryParameter("video") != "1") return sound
        return MergingMediaSource(sound, base.createMediaSource(mediaItem.buildUpon().setUri(Uri.parse("sonora://ytv/${uri.lastPathSegment}")).build()))
    }
}
