package app.sonora.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature

/** A newer version of the app that waits on GitHub. `notes` says what is new. */
data class Newer(val version: String, val file: String, val url: String, val size: Long, val sha256: String, val notes: String)

/**
 * New versions from the project's page on GitHub. Each release has a list of its files with their check sums, and the list
 * is signed with the key of the app. That key is on no server, so nobody else can make a list Sonora believes.
 */
object Versions {
    const val FEED = "https://api.github.com/repos/suraaj8848/sonora-player/releases/latest"
    const val SUMS = "SHA256SUMS.txt"
    const val SIGNED = "SHA256SUMS.sig"
    private const val MOST = 600_000_000L

    /** It is not what it says it is. */
    class NotOurs(why: String) : IOException(why)
    class NoRoom(need: Long) : IOException("Not enough room: ${size(need)} is needed.")

    val offer = MutableStateFlow<Newer?>(null)
    /** What is happening now, or null when nothing is. */
    val progress = MutableStateFlow<String?>(null)
    /** Only while it can still be stopped. */
    val stoppable = MutableStateFlow(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val saved by lazy { Platform.settings("engine") }

    private fun numbers(v: String) = v.removePrefix("v").split('.').map { it.toIntOrNull() ?: -1 }
    /** Compares "0.10.0" with "0.9.3" as numbers. */
    fun newer(a: String, than: String): Boolean {
        val x = numbers(a); val y = numbers(than)
        if (x.size != 3 || x.any { it < 0 }) return false
        for (i in 0..2) { val d = x[i] - (y.getOrNull(i) ?: 0); if (d != 0) return d > 0 }
        return false
    }

    fun signed(list: ByteArray, by: ByteArray, key: PublicKey) = runCatching { Signature.getInstance("SHA256withRSA").run { initVerify(key); update(list); verify(by) } }.getOrDefault(false)

    private fun text(http: OkHttpClient, url: String, most: Int = 2_000_000): ByteArray = http.newCall(Request.Builder().url(url).header("User-Agent", "Sonora").header("Cache-Control", "no-cache").build()).execute().use {
        if (!it.isSuccessful) throw IOException("Server answered ${it.code}")
        val s = it.body.source()
        if (s.request(most + 1L)) throw IOException("Response too large")
        s.readByteArray()
    }

    /** The version that is newer than `now`, or null when there is none for this device. `pick` chooses the file among the names. */
    fun look(http: OkHttpClient, feed: String, now: String, key: PublicKey, pick: (version: String, names: List<String>) -> String?): Newer? {
        val o = JSONObject(text(http, feed).toString(Charsets.UTF_8))
        val version = o.getString("tag_name").removePrefix("v")
        if (o.optBoolean("draft") || o.optBoolean("prerelease") || !newer(version, now)) return null
        val files = o.getJSONArray("assets").let { a -> List(a.length()) { a.getJSONObject(it) } }.associateBy { it.getString("name") }
        val name = pick(version, files.keys.toList()) ?: return null
        fun address(n: String) = files[n]?.getString("browser_download_url") ?: throw NotOurs("This release has no signed list of its files, so it is not installed.")
        val list = text(http, address(SUMS))
        if (!signed(list, text(http, address(SIGNED), 10_000), key)) throw NotOurs("The list of files is not signed by Sonora, so nothing is installed.")
        val lines = list.toString(Charsets.UTF_8).lines()
        // The version stands in the signed list too, so an old list cannot be shown as a new one.
        if (lines.firstOrNull()?.trim() != "Sonora $version") throw NotOurs("The list of files belongs to another version, so nothing is installed.")
        val sum = Backup.checksum(lines.drop(1).joinToString("\n"), name) ?: throw NotOurs("The file is not in the signed list, so it is not installed.")
        return Newer(version, name, address(name), files.getValue(name).optLong("size"), sum, o.optString("body").take(4000))
    }

    /** Fetches the file into `folder` and checks it. Whatever goes wrong, no half file is left. */
    suspend fun fetch(http: OkHttpClient, n: Newer, folder: File, room: () -> Long = { folder.usableSpace }, tell: (Int) -> Unit = {}): File = withContext(Dispatchers.IO) {
        folder.deleteRecursively()
        if (!folder.mkdirs() && !folder.isDirectory) throw IOException("The folder for the update cannot be written.")
        if (n.size > MOST) throw IOException("Too large")
        val need = n.size * 2 + 50_000_000
        if (room() < need) throw NoRoom(need)
        val part = File(folder, "part")
        var ok = false
        try {
            val hash = MessageDigest.getInstance("SHA-256"); var total = 0L
            http.newCall(Request.Builder().url(n.url).header("User-Agent", "Sonora").build()).execute().use { r ->
                if (!r.isSuccessful) throw IOException("Server answered ${r.code}")
                val input = r.body.byteStream(); val b = ByteArray(128 * 1024); var said = -1
                part.outputStream().use { out ->
                    while (true) {
                        ensureActive()
                        val k = input.read(b)
                        if (k < 0) break
                        total += k
                        if (total > MOST || n.size > 0 && total > n.size) throw NotOurs("The update is not the file it should be, so it was not installed.")
                        hash.update(b, 0, k); out.write(b, 0, k)
                        val now = if (n.size > 0) (total * 100 / n.size).toInt() else 0
                        if (now != said) { said = now; tell(now) }
                    }
                }
            }
            if (n.size > 0 && total < n.size) throw IOException("The download broke off.")
            if (hash.digest().joinToString("") { "%02x".format(it) } != n.sha256) throw NotOurs("The update was damaged or altered, so it was not installed.")
            val whole = File(folder, n.file.substringAfterLast('/').substringAfterLast('\\'))
            if (!part.renameTo(whole)) throw IOException("The update could not be written.")
            ok = true
            whole
        } finally { if (!ok) folder.deleteRecursively() }
    }

    /** A sentence for the user. */
    fun explain(e: Throwable): String = when {
        e is NotOurs || e is NoRoom -> e.message!!
        Online.offline(e) -> "No internet connection. Your current version still works."
        e.message.orEmpty().let { "No space" in it || "ENOSPC" in it || "not enough space" in it } -> "Not enough room for the update. Your current version still works."
        e.message?.startsWith("Server answered 404") == true -> "There is no newer version."
        e.message?.startsWith("Server answered 403") == true || e.message?.startsWith("Server answered 429") == true -> "GitHub is busy. Try again in an hour."
        else -> "The update stopped: ${e.message ?: "the connection was lost"}. Your current version still works."
    }

    private fun check() = look(Online.http, Updating.feed, Platform.version, Updating.key, Updating::pick)

    /** Looks once a day, without a word when nothing is new or something fails. */
    fun daily() { if (System.currentTimeMillis() - saved.long("looked", 0) < 86_400_000L * 9 / 10 || !Updating.able) return
        scope.launch { try { offer.value = check()?.takeIf { it.version != saved["later"] }; saved["looked"] = "${System.currentTimeMillis()}" } catch (e: CancellationException) { throw e } catch (_: Exception) {} } }

    /** The button: looks for a new version, or gets the one that was found. `nothing` is done and said when there is none. */
    @Synchronized fun press(nothing: suspend () -> String = { "Sonora is up to date." }, install: suspend (File) -> String?) {
        if (progress.value != null) return
        progress.value = "Looking for a new version…"
        job = scope.launch {
            try {
                val n = offer.value
                if (n == null) {
                    // Found just now: the user sees what it is before anything big is fetched.
                    offer.value = check()
                    saved["looked"] = "${System.currentTimeMillis()}"
                    if (offer.value == null) Messages.show(nothing())
                    return@launch
                }
                stoppable.value = true
                progress.value = "Downloading 0%"
                val f = fetch(Online.http, n, Updating.folder) { progress.value = "Downloading $it%" }
                stoppable.value = false
                progress.value = "Installing… Sonora closes for a moment."
                install(f)?.let { Messages.show(it) }
            } catch (e: CancellationException) { Messages.show("Update stopped. Your current version still works.") } catch (e: Exception) { Messages.show(explain(e)) } finally { stoppable.value = false; progress.value = null }
        }
    }
    /** Not now. The next version asks again. */
    fun later() { saved["later"] = offer.value?.version ?: return; offer.value = null }
    fun stop() { if (stoppable.value) job?.cancel() }
}
