package app.sonora.player

import coil3.request.crossfade
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class Hit(val song: Song, val views: Long = -1, val avatar: String? = null)
data class RemoteList(val url: String, val title: String, val by: String, val art: String?, val count: Long)
data class Results(val songs: List<Hit> = emptyList(), val lists: List<RemoteList> = emptyList())
data class Wanted(val title: String, val artist: String, val durationMs: Long)
data class LyricLine(val at: Long?, val text: String)
class Picked(val url: String, val itag: Int, val type: String)

/** Everything that talks to the internet. The rest of the app does not know where songs come from. */
/** Answers in the place of YouTube's and Spotify's, for tests. */
interface Imitation {
    fun search(text: String, kind: String): Results = Results()
    fun page(r: Ref, token: String?): Sheet = Sheet(emptyList())
    fun mix(list: String, video: String?, token: String?): Sheet = Sheet(emptyList())
    fun spotify(kind: String, id: String): Pair<String, List<Wanted>> = "" to emptyList()
}

object Online {
    @Volatile var imitation: Imitation? = null

    /** Pictures outside the screen are read again from the disk instead of being held in memory. */
    fun pictures() = coil3.SingletonImageLoader.setSafe { c -> coil3.ImageLoader.Builder(c).memoryCache { coil3.memory.MemoryCache.Builder().maxSizeBytes(24L * 1024 * 1024).build() }.crossfade(180).build() }

    const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    private const val MAX_TEXT = 20L * 1024 * 1024
    /** Connections can die without a word when the phone changes networks. The pings notice it, and unused connections are not kept for long. */
    val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .pingInterval(4, TimeUnit.SECONDS).connectionPool(okhttp3.ConnectionPool(5, 1, TimeUnit.MINUTES)).also(Platform::trust)
        .addNetworkInterceptor { chain ->
            val asked = System.nanoTime()
            chain.proceed(chain.request()).also { r -> if (r.request.isHttps && r.header("Age") == null && System.nanoTime() - asked < 5_000_000_000) r.headers.getDate("Date")?.let { Clock.heard(it.time) } }
        }.build()

    /** Called when the phone has a new network: what was open belongs to the old one. */
    fun networkChanged() = http.connectionPool.evictAll()

    /** YouTube slows any stream request without a byte range to a crawl, and the player omits it at the start of a file. */
    val streaming: OkHttpClient = http.newBuilder().addInterceptor { chain ->
        val r = chain.request()
        chain.proceed(if (r.header("Range") == null && r.url.host.endsWith(".googlevideo.com")) r.newBuilder().header("Range", "bytes=0-").build() else r)
    }.build()
    private val yt = ServiceList.YouTube

    @Volatile private var limitedAt = 0L
    /** YouTube has recently refused to answer because too much was asked. For a while only what the user needs is asked. */
    val limited get() = System.currentTimeMillis() - limitedAt < 10 * 60_000

    /** Google says "too many requests" either with its own code or with a page that apologizes. */
    private fun okhttp3.Response.refusal(): Boolean {
        val r = code == 429 || code == 403 && request.url.host.endsWith("youtube.com") && header("Content-Type").orEmpty().startsWith("text/html")
        if (r) limitedAt = System.currentTimeMillis()
        return r
    }

    /** YouTube's servers stumble now and then, and give a proper answer a moment later. */
    private fun send(r: Request, patient: Boolean = true): okhttp3.Response {
        var answer = ask(r)
        if (patient) for (wait in longArrayOf(300, 900)) {
            if (answer.code !in 500..599) break
            answer.close()
            Thread.sleep(wait)
            answer = ask(r)
        }
        return answer
    }

    /** YouTube Music sometimes refuses where YouTube itself does not. The same question is then asked once more, there. */
    private fun ask(r: Request): okhttp3.Response {
        val first = try { http.newCall(r).execute() } catch (e: IOException) {
            if (e is java.net.UnknownHostException || e is java.net.ConnectException) throw e
            // The connection was dead. These are all questions, so asking twice changes nothing.
            http.connectionPool.evictAll()
            http.newCall(r).execute()
        }
        if (r.url.host != "music.youtube.com" || !r.url.encodedPath.startsWith("/youtubei/") || !first.refusal()) return first
        first.close()
        return http.newCall(r.newBuilder().url(r.url.newBuilder().host("www.youtube.com").build()).build()).execute()
    }

    fun init() {
        pictures()
        NewPipe.init(object : Downloader() {
            override fun execute(request: org.schabi.newpipe.extractor.downloader.Request): Response {
                val b = Request.Builder().url(request.url()).header("User-Agent", AGENT)
                    .method(request.httpMethod(), request.dataToSend()?.toRequestBody())
                request.headers().forEach { (k, vs) -> b.removeHeader(k); vs.forEach { b.addHeader(k, it) } }
                send(b.build()).use { r ->
                    if (r.refusal()) throw ReCaptchaException("Too many requests", request.url())
                    return Response(r.code, r.message, r.headers.toMultimap(), r.text(), r.request.url.toString())
                }
            }
        })
    }

    private fun okhttp3.Response.text(): String {
        val source = body.source()
        if (source.request(MAX_TEXT + 1)) throw IOException("Response too large")
        return source.readByteArray().toString(Charsets.UTF_8)
    }

    private fun get(url: okhttp3.HttpUrl): String = http.newCall(Request.Builder().url(url).header("User-Agent", AGENT).build()).execute().use {
        if (!it.isSuccessful) throw IOException("Server answered ${it.code}")
        it.text()
    }

    fun post(url: String, json: String, patient: Boolean = true): ByteArray = send(Request.Builder().url(url).header("User-Agent", AGENT).header("Origin", "https://music.youtube.com")
        .post(json.toByteArray().toRequestBody("application/json".toMediaType())).build(), patient).use {
        if (it.refusal()) throw ReCaptchaException("Too many requests", url)
        if (!it.isSuccessful) throw Answered(it.code)
        val source = it.body.source()
        if (source.request(MAX_TEXT + 1)) throw IOException("Response too large")
        source.readByteArray()
    }

    const val NOT_SENT = "YouTube did not send this song. Try it again in a while."
    class Answered(val code: Int) : IOException("Server answered $code")
    class Refused(val code: Int) : IOException("Server answered $code")
    class Part(val bytes: ByteArray, val total: Long)

    /** One piece of a stream, and the size of the whole. */
    fun part(url: String, from: Long, size: Int): Part =
        http.newCall(Request.Builder().url(url).header("User-Agent", AGENT).header("Range", "bytes=$from-${from + size - 1}").build()).execute().use { r ->
            if (r.code != 206) throw Refused(r.code)
            val bytes = r.body.bytes()
            if (bytes.isEmpty()) throw IOException("Empty answer")
            Part(bytes, r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: throw IOException("Unknown size"))
        }

    /** A sentence for the user, never a stack trace. */
    fun explain(e: Throwable?): String = generateSequence(e) { it.cause }.take(8).firstNotNullOfOrNull {
        when (it) {
            is AgeRestrictedContentException -> "This song is age-restricted."
            is GeographicRestrictionException -> "This song is not available in your country."
            is ReCaptchaException, is SignInConfirmNotBotException -> "YouTube is limiting requests from your network. This passes by itself, so try again in a while."
            is ContentNotAvailableException -> "This song is not available."
            is Refused -> NOT_SENT
            is java.net.UnknownHostException, is java.net.ConnectException, is java.net.NoRouteToHostException -> "No internet connection."
            is java.net.SocketTimeoutException -> "The connection is too slow."
            else -> null
        }
    } ?: "Something went wrong. If it keeps happening, the app needs an update."

    private fun List<Image>.best(min: Int = 200) = (filter { it.width >= min }.minByOrNull { it.width } ?: maxByOrNull { it.width })?.url

    private fun StreamInfoItem.hit(): Hit? {
        val id = runCatching { yt.streamLHFactory.getId(url) }.getOrNull() ?: return null
        val song = Song("yt:$id", name, uploaderName?.removeSuffix(" - Topic") ?: "Unknown artist", "YouTube", duration.coerceAtLeast(0) * 1000, thumbnails.best())
        return song.takeIf { Song.valid(it.key) }?.let { Hit(it, viewCount, uploaderAvatars.best(60)) }
    }

    /** `kind` is one of music_songs, videos or playlists. */
    suspend fun search(text: String, kind: String, extras: Boolean = true): Results = withContext(Dispatchers.IO) {
        imitation?.let { return@withContext it.search(text, kind) }
        try {
            val items: List<InfoItem> = SearchInfo.getInfo(yt, yt.searchQHFactory.fromQuery(text, listOf(kind), "")).relatedItems
            val hits = items.filterIsInstance<StreamInfoItem>().mapNotNull { it.hit() }.distinctBy { it.song.key }
            val lists = items.filterIsInstance<PlaylistInfoItem>().map { RemoteList(it.url, it.name, it.uploaderName.orEmpty(), it.thumbnails.best(), it.streamCount) }
            Results(if (extras && hits.any { it.views < 0 }) details(hits) else hits, lists)
        } catch (e: Exception) {
            if (kind == "playlists" || offline(e)) throw e
            apiSearch(text) ?: runCatching { Results(Backup.search(text)) }.getOrNull()?.takeIf { it.songs.isNotEmpty() } ?: throw e
        }
    }

    fun suggest(text: String): List<String> = runCatching { yt.suggestionExtractor.suggestionList(text) }.getOrDefault(emptyList())

    private fun api(path: String, key: String, vararg q: Pair<String, String>): JSONArray {
        val url = "https://www.googleapis.com/youtube/v3/$path".toHttpUrl().newBuilder().apply { q.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val request = Request.Builder().url(url).header("X-Goog-Api-Key", key).build()
        http.newCall(request).execute().use { if (!it.isSuccessful) throw IOException("API answered ${it.code}"); return JSONObject(it.text()).optJSONArray("items") ?: JSONArray() }
    }

    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

    /** Adds views and channel pictures with the user's API key: 2 quota units. Without a key, results are unchanged. */
    private fun details(hits: List<Hit>): List<Hit> {
        val key = Secrets.load("yt") ?: return hits
        return runCatching {
            val videos = api("videos", key, "part" to "snippet,statistics", "id" to hits.take(50).joinToString(",") { it.song.key.removePrefix("yt:") }).objects().associateBy { it.getString("id") }
            val channels = videos.values.map { it.getJSONObject("snippet").getString("channelId") }.distinct()
            val pictures = api("channels", key, "part" to "snippet", "id" to channels.joinToString(","), "maxResults" to "50").objects()
                .associate { it.getString("id") to it.getJSONObject("snippet").getJSONObject("thumbnails").getJSONObject("default").getString("url") }
            hits.map { h ->
                val v = videos[h.song.key.removePrefix("yt:")] ?: return@map h
                h.copy(views = v.optJSONObject("statistics")?.optString("viewCount")?.toLongOrNull() ?: -1, avatar = pictures[v.getJSONObject("snippet").getString("channelId")])
            }
        }.getOrDefault(hits)
    }

    /** Official search, used only when the normal one fails: 100 quota units. */
    private fun apiSearch(text: String): Results? {
        val key = Secrets.load("yt") ?: return null
        return runCatching {
            Results(details(api("search", key, "part" to "snippet", "type" to "video", "videoCategoryId" to "10", "maxResults" to "25", "q" to text).objects().map {
                val s = it.getJSONObject("snippet")
                val title = Platform.unescape(s.getString("title"))
                Hit(Song("yt:" + it.getJSONObject("id").getString("videoId"), title, s.getString("channelTitle"), "YouTube", 0, s.getJSONObject("thumbnails").getJSONObject("medium").getString("url")))
            }.filter { Song.valid(it.song.key) }))
        }.getOrNull()
    }

    /** Null when the key works, otherwise why not. */
    suspend fun checkKey(key: String): String? = withContext(Dispatchers.IO) {
        runCatching { api("videos", key.trim(), "part" to "id", "id" to "jNQXAC9IVRw") }.exceptionOrNull()
            ?.let { if (it.message?.startsWith("API") == true) "Google rejected this key. Check that YouTube Data API v3 is turned on for it." else explain(it) }
    }

    private class Entry(val info: StreamInfo, val at: Long)
    private val infos = ConcurrentHashMap<String, Entry>()
    /** A song keeps one format for the session, so a switch from Wi-Fi to mobile data cannot mix two files. */
    private val pinned = ConcurrentHashMap<String, Int>()

    private class Refusals(val count: Int, val at: Long = System.currentTimeMillis()) { val recent get() = System.currentTimeMillis() - at < 5 * 60_000 }
    private val refused = ConcurrentHashMap<String, Refusals>()

    /** Called when a stream address stopped working. From the second refusal in a row the two engines take turns. */
    fun forget(id: String) { infos.remove(id); Backup.forget(id); turn(id) }
    private fun turn(id: String) { refused.compute(id) { _, r -> Refusals(if (r?.recent == true) r.count + 1 else 1) } }
    fun backupsTurn(id: String) = refused[id]?.let { it.recent && it.count >= 2 && it.count % 2 == 0 } == true

    fun offline(e: Throwable) = generateSequence(e) { it.cause }.take(8).any { it is java.net.UnknownHostException || it is java.net.ConnectException || it is java.net.SocketTimeoutException }

    /** Runs the first engine, and the second if the first cannot answer. The first error is the one worth showing. */
    private fun either(id: String, backup: String, pin: String = "", first: () -> Picked): Picked {
        if (backupsTurn(id)) try { return Backup.pick(id, backup, pin) } catch (_: Exception) { turn(id) }
        return try { first() } catch (e: Exception) {
            if (e is SignInConfirmNotBotException) limitedAt = System.currentTimeMillis()
            if (offline(e) || e is PrivateContentException || e is AccountTerminatedException || e is PaidContentException) throw e
            runCatching { Backup.pick(id, backup, pin) }.getOrNull() ?: throw e
        }
    }

    fun audio(id: String, forFile: Boolean = false): Picked {
        val https = "[protocol=https]"
        val pin = pinned[id]?.takeIf { !forFile }?.let { "$it/" }.orEmpty()
        val wanted = when { forFile -> "ba[ext=m4a]$https"; Prefs.quality() == 0 -> "wa$https"; Prefs.quality() == 1 -> "ba[abr<=135]$https/ba$https"; else -> "ba$https" }
        return either(id, wanted, pin) { firstAudio(id, forFile) }.also { if (!forFile) pinned[id] = it.itag }
    }

    fun video(id: String): Picked = either(id, "bv[vcodec^=avc1][height<=${if (Platform.metered()) 360 else 720}][protocol=https]") { firstVideo(id) }

    private fun info(id: String): StreamInfo {
        infos[id]?.let { if (System.currentTimeMillis() - it.at < 3_600_000) return it.info }
        val fresh = StreamInfo.getInfo(yt, "https://www.youtube.com/watch?v=$id")
        if (infos.size > 60) infos.clear()
        infos[id] = Entry(fresh, System.currentTimeMillis())
        return fresh
    }

    /** Length of a song whose stream was looked up already, or 0. */
    fun length(id: String): Long = infos[id]?.info?.duration?.coerceAtLeast(0)?.times(1000) ?: 0

    private fun Stream.plain() = isUrl && deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP

    /** Quality is 0 (data saver), 1 (normal) or 2 (high). */
    private fun firstAudio(id: String, forFile: Boolean): Picked {
        val all = info(id).audioStreams.filter { it.plain() }
        val original = all.filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }.ifEmpty { all }
        val m4a = original.filter { it.format == MediaFormat.M4A }
        val quality = Prefs.quality()
        val pick = when {
            forFile -> m4a.maxByOrNull { it.averageBitrate }
            else -> original.find { it.itag == pinned[id] } ?: when (quality) {
                0 -> original.minByOrNull { it.averageBitrate }
                1 -> original.minByOrNull { abs(it.averageBitrate - 128) }
                else -> original.maxByOrNull { it.averageBitrate }
            }
        } ?: throw ContentNotAvailableException("No audio")
        return Picked(pick.content, pick.itag, pick.format?.mimeType ?: "audio/mp4")
    }

    private fun firstVideo(id: String): Picked {
        val want = if (Platform.metered()) 360 else 720
        val v = info(id).videoOnlyStreams.filter { it.plain() && it.format == MediaFormat.MPEG_4 && it.codec.orEmpty().startsWith("avc1") }
            .sortedBy { it.height }.let { l -> l.lastOrNull { it.height <= want } ?: l.firstOrNull() } ?: throw ContentNotAvailableException("No video")
        return Picked(v.content, v.itag, "video/mp4")
    }

    suspend fun song(id: String): Song = withContext(Dispatchers.IO) {
        val i = info(id)
        Song("yt:$id", i.name, i.uploaderName.removeSuffix(" - Topic"), "YouTube", i.duration.coerceAtLeast(0) * 1000, i.thumbnails.best())
    }

    /** Reads every page, up to 5000 songs. */
    suspend fun playlist(url: String): Pair<String, List<Song>> = withContext(Dispatchers.IO) {
        try { firstPlaylist(url) } catch (e: Exception) { if (offline(e)) throw e; runCatching { Backup.playlist(url) }.getOrNull()?.takeIf { it.second.isNotEmpty() } ?: throw e }
    }

    private fun firstPlaylist(url: String): Pair<String, List<Song>> {
        val first = PlaylistInfo.getInfo(yt, url)
        val out = LinkedHashMap<String, Song>()
        fun add(l: List<StreamInfoItem>) = l.forEach { i -> i.hit()?.let { out[it.song.key] = it.song } }
        add(first.relatedItems)
        var page = first.nextPage
        while (Page.isValid(page) && out.size < 5000) {
            val before = out.size
            val more = PlaylistInfo.getMoreItems(yt, url, page)
            add(more.items)
            page = more.nextPage
            if (out.size == before && more.items.isEmpty()) break
        }
        return first.name to out.values.toList()
    }

    private fun JSONObject.findList(): JSONObject? {
        if (optJSONArray("trackList") != null) return this
        for (k in keys()) (opt(k) as? JSONObject)?.findList()?.let { return it }
        return null
    }

    /** The page of a single song has no list, only the song. */
    private fun JSONObject.findTrack(): JSONObject? {
        if (optString("type") == "track" && optJSONArray("artists") != null) return this
        for (k in keys()) (opt(k) as? JSONObject)?.findTrack()?.let { return it }
        return null
    }

    fun parseSpotify(html: String): Pair<String, List<Wanted>> {
        val json = Regex("<script id=\"__NEXT_DATA__\"[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1) ?: throw IOException("Spotify page changed")
        val page = JSONObject(json)
        fun JSONObject.called(other: String) = optString("name").ifBlank { optString("title", other) }
        val list = page.findList() ?: page.findTrack()?.let { t ->
            val title = t.called("")
            if (title.isBlank()) throw ContentNotAvailableException("Song without a name")
            return title to listOf(Wanted(title, t.getJSONArray("artists").objects().joinToString(", ") { it.optString("name") }, t.optLong("duration")))
        } ?: throw ContentNotAvailableException("Private or missing playlist")
        return list.called("Spotify playlist") to list.getJSONArray("trackList").objects()
            .map { Wanted(it.getString("title"), it.optString("subtitle").replace('\u00a0', ' '), it.optLong("duration")) }
    }

    /** `kind` is track, album or playlist. Spotify only shows the first 100 songs of a list this way. */
    suspend fun spotify(kind: String, id: String) = withContext(Dispatchers.IO) { imitation?.spotify(kind, id) ?: parseSpotify(get("https://open.spotify.com/embed/$kind/$id".toHttpUrl())) }

    /** Null when nothing matches: no song is better than a wrong one. Throws when YouTube could not be asked, so the caller can try again. */
    suspend fun matchOne(w: Wanted): Song? = withContext(Dispatchers.IO) {
        var best: Match.Scored? = null
        var answered = false
        var problem: Exception? = null
        for ((text, kind) in Match.questions(w)) {
            val found = try { search(text, kind, extras = false).songs.map { it.song } } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                problem = e
                if (offline(e) || limited) break else continue
            }
            answered = true
            best = listOfNotNull(best, Match.best(w, found, video = kind != "music_songs")).maxByOrNull { it.points }
            if (best != null && best.points >= Match.enough(kind)) break
        }
        val p = problem
        // "Not found" is remembered, so it must not be said after a question that got no answer.
        if (best == null && p != null && (!answered || offline(p) || limited)) throw p
        best?.song
    }

    /** Copies of a song that may stand in for it, best first. */
    suspend fun others(w: Wanted): List<Song> = withContext(Dispatchers.IO) {
        val found = search("${w.title} ${w.artist}".trim(), "music_songs", extras = false).songs.map { it.song }
        listOfNotNull(Match.best(w, found)?.song) + found.take(8)
    }

    /** Null when SponsorBlock knows nothing about any of these videos. */
    fun sponsor(prefix: String): String? {
        val kinds = JSONArray(listOf("music_offtopic", "intro", "outro", "sponsor", "selfpromo", "interaction")).toString()
        val url = "https://sponsor.ajay.app/api/skipSegments/$prefix".toHttpUrl().newBuilder().addQueryParameter("categories", kinds).build()
        return http.newCall(Request.Builder().url(url).header("User-Agent", AGENT).build()).execute().use { if (it.code == 404) null else if (it.isSuccessful) it.text() else throw IOException("Server answered ${it.code}") }
    }

    /** YouTube tells nobody how many dislikes there are. "Return YouTube Dislike" counts its own users' and estimates the rest. It learns which song is asked about, so it is off until the owner wants it. */
    private fun disliked(id: String): Long = http.newCall(Request.Builder().url("https://returnyoutubedislikeapi.com/votes?videoId=$id").header("User-Agent", AGENT).build()).execute().use { if (it.isSuccessful) JSONObject(it.text()).optLong("dislikes", -1) else -1 }
    fun forgetAbouts() = abouts.clear()

    /** Views and channel picture for one song, without an API key. Also makes it start faster. */
    suspend fun look(h: Hit): Hit = withContext(Dispatchers.IO) {
        runCatching { info(h.song.key.removePrefix("yt:")) }.getOrNull()?.let { h.copy(views = it.viewCount, avatar = it.uploaderAvatars.best(60)) } ?: h
    }

    /** How a song is doing on YouTube. -1 where YouTube doesn't say. How often it was shared is known to its owner only. */
    class About(val views: Long, val likes: Long, val comments: Long, val live: Boolean = false, val dislikes: Long = -1)
    class Comment(val name: String, val text: String, val likes: Long, val picture: String?, val at: String)
    private val abouts = ConcurrentHashMap<String, Pair<Long, About>>()

    /** With an API key one small question answers it all. Without one, the page of the song knows most of it. */
    suspend fun about(id: String): About? = withContext(Dispatchers.IO) {
        abouts[id]?.let { (at, a) -> if (System.currentTimeMillis() - at < 1_800_000) return@withContext a }
        var live = false
        val asked = Secrets.load("yt")?.let { key -> runCatching {
            val s = api("videos", key, "part" to "statistics,snippet", "id" to id).objects().first().also { o -> live = o.optJSONObject("snippet")?.optString("liveBroadcastContent") == "live" }.getJSONObject("statistics")
            fun n(k: String) = s.optString(k).toLongOrNull() ?: -1L
            About(n("viewCount"), n("likeCount"), n("commentCount"), live)
        }.getOrNull() }
        val a = asked ?: if (limited) null else runCatching {
            val i = info(id)
            About(i.viewCount, i.likeCount, runCatching { talk(id).commentsCount.toLong() }.getOrDefault(-1L), i.streamType.name.contains("LIVE_STREAM") && !i.streamType.name.startsWith("POST"))
        }.getOrNull()
        a?.let { if (Prefs.dislikes()) About(it.views, it.likes, it.comments, it.live, runCatching { disliked(id) }.getOrDefault(-1L)) else it }?.also { if (abouts.size > 200) abouts.clear(); abouts[id] = System.currentTimeMillis() to it }
    }

    private fun talk(id: String) = org.schabi.newpipe.extractor.comments.CommentsInfo.getInfo(yt, "https://www.youtube.com/watch?v=$id")

    /** The comments YouTube shows first. Null when they are turned off. */
    suspend fun comments(id: String): List<Comment>? = withContext(Dispatchers.IO) {
        val asked = Secrets.load("yt")?.let { key -> runCatching {
            api("commentThreads", key, "part" to "snippet", "order" to "relevance", "maxResults" to "50", "textFormat" to "plainText", "videoId" to id).objects().map {
                val s = it.getJSONObject("snippet").getJSONObject("topLevelComment").getJSONObject("snippet")
                Comment(s.optString("authorDisplayName"), s.optString("textDisplay"), s.optLong("likeCount"), s.optString("authorProfileImageUrl").ifEmpty { null }, s.optString("publishedAt").take(10))
            }
        }.getOrNull() }
        asked ?: talk(id).run {
            if (isCommentsDisabled) null else relatedItems.map { c -> Comment(c.uploaderName.orEmpty(), Platform.unescape(c.commentText?.content.orEmpty().replace(Regex("<br\\s*/?>"), "\n").replace(Regex("<[^>]+>"), "")), c.likeCount.toLong(), c.uploaderAvatars.best(60), c.textualUploadDate.orEmpty()) }
        }
    }

    private val STAMP = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]")

    fun parseLyrics(text: String): List<LyricLine> = text.lines().flatMap { line ->
        val stamps = STAMP.findAll(line).toList()
        val words = line.replace(STAMP, "").trim()
        stamps.map { m ->
            val (min, sec, frac) = m.destructured
            LyricLine(min.toLong() * 60_000 + sec.toLong() * 1000 + (frac.padEnd(3, '0').toLongOrNull() ?: 0), words)
        }
    }.sortedBy { it.at }

    /** Lyrics from lrclib.net, which receives only the title and artist. */
    suspend fun lyrics(title: String, artist: String, durationMs: Long): List<LyricLine> = withContext(Dispatchers.IO) {
        val name = title.replace(Regex("\\s*[(\\[][^)\\]]*(official|video|audio|lyric|remaster|visuali[sz]er|4k|hd)[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE), "").removePrefix("$artist - ").trim()
        val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder().addQueryParameter("track_name", name).addQueryParameter("artist_name", artist).build()
        val all = JSONArray(get(url)).objects().sortedBy { abs(it.optDouble("duration", 0.0) * 1000 - durationMs) }
        fun JSONObject.str(k: String) = if (isNull(k)) null else optString(k).ifBlank { null }
        all.firstNotNullOfOrNull { it.str("syncedLyrics") }?.let(::parseLyrics)?.ifEmpty { null }
            ?: all.firstNotNullOfOrNull { it.str("plainLyrics") }?.lines()?.map { LyricLine(null, it) }.orEmpty()
    }
}

object Prefs {
    private val p by lazy { Platform.settings("ui") }
    fun quality(metered: Boolean = Platform.metered()) = if (metered) p.int("q_mobile", 0) else p.int("q_wifi", 2)
    fun setQuality(metered: Boolean, q: Int) { p[if (metered) "q_mobile" else "q_wifi"] = "$q" }
    fun wifiOnly() = p.on("dl_wifi", false)
    fun setWifiOnly(on: Boolean) { p["dl_wifi"] = "$on" }
    /** Seconds in which one song fades into the next. 0 is off. */
    fun fade() = p.int("fade", 0)
    fun setFade(s: Int) { p["fade"] = "$s" }
    fun sponsor() = p.on("sponsor", false)
    fun setSponsor(on: Boolean) { p["sponsor"] = "$on" }
    fun dislikes() = p.on("dislikes", false)
    fun setDislikes(on: Boolean) { p["dislikes"] = "$on"; Online.forgetAbouts() }
    /** Downloads stay inside the app and disappear with it. Phone only. */
    fun inside() = p.on("dl_inside", false)
    fun setInside(on: Boolean) { p["dl_inside"] = "$on" }
    /** How many songs an imported mix gets. */
    fun mix() = p.int("mix", MixLink.USUAL).takeIf { it in 1..MixLink.MOST } ?: MixLink.USUAL
    fun setMix(n: Int) { p["mix"] = "$n" }
}
