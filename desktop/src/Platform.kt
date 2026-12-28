package app.sonora.player

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import coil3.toBitmap
import org.json.JSONObject
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.io.IOException
import java.net.DatagramSocket
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions
import java.sql.DriverManager
import java.util.concurrent.locks.ReentrantLock
import javax.net.SocketFactory
import kotlin.concurrent.withLock

val Link: LinkSide get() = PcLink

/** One connection for the whole app. The lock makes a transaction whole for every other thread too. */
class JdbcSql(file: File?) : Sql {
    private val lock = ReentrantLock()
    private val db = DriverManager.getConnection("jdbc:sqlite:" + (file?.path ?: ":memory:"))
    private var depth = 0

    init {
        // FULL: a change the phone was told about must survive a power cut.
        for (p in listOf("journal_mode=WAL", "synchronous=FULL", "foreign_keys=ON", "busy_timeout=5000")) db.createStatement().use { it.execute("PRAGMA $p") }
        val from = rows("PRAGMA user_version") { it.int(0) }.first()
        if (from > Db.VERSION) throw IOException("This library was made by a newer version of Sonora")
        if (from < Db.VERSION) transaction { Db.prepare(this, from); exec("PRAGMA user_version=${Db.VERSION}") }
        exec("CREATE TABLE IF NOT EXISTS file(path TEXT PRIMARY KEY, stamp INTEGER NOT NULL, title TEXT NOT NULL, artist TEXT NOT NULL, album TEXT NOT NULL, duration INTEGER NOT NULL, art TEXT)")
        exec("CREATE TABLE IF NOT EXISTS hub(id TEXT PRIMARY KEY, data TEXT, at INTEGER NOT NULL, seq INTEGER NOT NULL)")
        exec("CREATE INDEX IF NOT EXISTS hub_seq ON hub(seq)")
        exec("CREATE TABLE IF NOT EXISTS hubmeta(k TEXT PRIMARY KEY, v TEXT NOT NULL)")
    }

    override fun exec(sql: String, vararg args: Any?): Unit = lock.withLock {
        db.prepareStatement(sql).use { s -> args.forEachIndexed { i, a -> s.setObject(i + 1, a) }; s.execute() }
    }

    override fun <T> rows(sql: String, vararg args: String, read: (Row) -> T): List<T> = lock.withLock {
        db.prepareStatement(sql).use { s ->
            args.forEachIndexed { i, a -> s.setString(i + 1, a) }
            s.executeQuery().use { r ->
                val row = object : Row {
                    override fun str(i: Int): String = r.getString(i + 1)
                    override fun strOrNull(i: Int): String? = r.getString(i + 1)
                    override fun long(i: Int) = r.getLong(i + 1)
                }
                buildList { while (r.next()) add(read(row)) }
            }
        }
    }

    override fun <T> transaction(block: () -> T): T = lock.withLock {
        if (depth == 0) db.autoCommit = false
        depth++
        var ok = false
        try { return block().also { ok = true } } finally {
            if (--depth == 0) { try { if (ok) db.commit() else db.rollback() } finally { db.autoCommit = true } }
        }
    }

    override fun close() = lock.withLock { db.close() }
}

/** Writes the whole file or nothing, and only the owner can read it. */
fun File.replaceWith(text: String) {
    // On Windows the folder already belongs to its user alone.
    val temp = if (windows) Files.createTempFile(parentFile.toPath(), name, ".tmp") else Files.createTempFile(parentFile.toPath(), name, ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
    try {
        Files.writeString(temp, text)
        FileChannel.open(temp, WRITE).use { it.force(true) }
        // Virus scanners on Windows hold new files for a moment.
        for (i in 1..if (windows) 20 else 1) try { Files.move(temp, toPath(), ATOMIC_MOVE); break } catch (e: java.nio.file.FileSystemException) { if (!windows || i == 20) throw e; Thread.sleep(25L * i) }
    } finally { Files.deleteIfExists(temp) }
}

private class FileSettings(private val file: File) : Settings {
    private val o = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
    @Synchronized override fun get(k: String): String? = o.opt(k) as? String
    @Synchronized override fun set(k: String, v: String?) { if (get(k) == v) return; o.put(k, v); file.replaceWith(o.toString()) }
}

object Platform {
    const val phone = false
    private fun private(f: File) = f.apply { if (!exists()) if (windows) mkdirs() else Files.createDirectories(toPath(), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))) }
    private fun env(k: String) = System.getenv(k)?.ifBlank { null }
    private val home = File(System.getProperty("user.home"))

    private val local by lazy { File(env("LOCALAPPDATA") ?: "$home/AppData/Local", "Sonora") }

    /** Tests set SONORA_HOME, so they never touch the owner's library. */
    val data: File by lazy { private(env("SONORA_HOME")?.let { File(it, "data") } ?: if (windows) File(local, "data") else File(env("XDG_DATA_HOME") ?: "$home/.local/share", "sonora")) }
    val cache: File by lazy { private(env("SONORA_HOME")?.let { File(it, "cache") } ?: if (windows) File(local, "cache") else File(env("XDG_CACHE_HOME") ?: "$home/.cache", "sonora")) }
    val music: File by lazy {
        env("SONORA_HOME")?.let { return@lazy File(it, "Music").apply { mkdirs() } }
        if (windows) return@lazy Windows.music() ?: File(home, "Music")
        val config = File(env("XDG_CONFIG_HOME") ?: "$home/.config", "user-dirs.dirs")
        runCatching { Regex("XDG_MUSIC_DIR=\"(.+)\"").find(config.readText())!!.groupValues[1].replace("\$HOME", home.path) }.map(::File).getOrDefault(File(home, "Music"))
    }
    /** Files packed with the app: the sound engine and the phone app it can hand out. */
    val resources: File by lazy { File(env("SONORA_RESOURCES") ?: System.getProperty("compose.application.resources.dir") ?: "resources") }

    const val mobile = false
    /** The mouse pointer over an edge that can be dragged sideways. */
    val sideways = androidx.compose.ui.input.pointer.PointerIcon(java.awt.Cursor(java.awt.Cursor.E_RESIZE_CURSOR))
    const val device = "PC"
    const val emptyLibrary = "No music found in your Music folder yet. You can add more folders in Settings."
    const val keyStorage = "readable only by your user on this PC"
    const val canShare = false
    const val wallpaperColours = false
    val version: String = System.getProperty("sonora.version", "dev")
    val code = System.getProperty("sonora.code", "0").toLong()
    val deviceName: String by lazy { env("SONORA_NAME") ?: (if (windows) env("COMPUTERNAME") else null) ?: runCatching { File("/etc/hostname").readText().trim() }.getOrNull()?.ifBlank { null } ?: "PC" }

    private val open = HashMap<String, Settings>()
    @Synchronized fun settings(name: String): Settings = open.getOrPut(name) { FileSettings(File(data, "$name.json")) }
    fun openDb(): Sql = JdbcSql(File(data, "library.db"))
    fun loadNative() = System.load(File(resources, if (windows) "music_jni.dll" else "libmusic_jni.so").absolutePath)
    fun trust(b: okhttp3.OkHttpClient.Builder) { if (windows) Windows.trust(b) }
    /** Gives the memory of a picture back that is no longer drawn. */
    fun release(i: androidx.compose.ui.graphics.ImageBitmap) = i.asSkiaBitmap().close()
    fun metered() = false
    private val sonora by lazy { Platform::class.java.getResourceAsStream("/logo.png")!!.use { androidx.compose.ui.graphics.painter.BitmapPainter(androidx.compose.ui.res.loadImageBitmap(it), filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium) } }
    @androidx.compose.runtime.Composable fun logo(): androidx.compose.ui.graphics.painter.Painter = sonora
    fun unescape(html: String) = Regex("&(#x?[0-9a-fA-F]+|amp|lt|gt|quot|apos);").replace(html) { m ->
        when (val v = m.groupValues[1]) { "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"
            else -> runCatching { String(Character.toChars(if (v[1] in "xX") v.drop(2).toInt(16) else v.drop(1).toInt())) }.getOrDefault(m.value) }
    }

    fun startDownloads() = Jobs.downloads()
    fun startImports() = Jobs.imports()
    fun copy(text: String): Boolean { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null); return true }
    fun share(text: String) { copy(text) }

    fun fileKey(uri: String) = uri
    fun exists(uri: String) = File(uri.removePrefix("file:")).canRead()
    fun size(uri: String) = File(uri.removePrefix("file:")).length()
    fun delete(uri: String) = Leftovers.delete(File(uri.removePrefix("file:")))
    fun scan(): List<Song> = LocalMusic.scan()
    /** When a music file came here, as far as the file knows. */
    fun added(key: String): Long = if (key.startsWith("file:")) File(key.removePrefix("file:")).lastModified() else 0
    fun publish(song: Song, temp: File): String = LocalMusic.publish(song, temp)
    /** Only the phone has two places for downloads. */
    fun move(song: Song, uri: String): String? = null
    /** A picture as a square JPEG of at most 400 pixels. */
    fun shrink(b: ByteArray): ByteArray {
        val i = javax.imageio.ImageIO.read(b.inputStream()) ?: throw IOException("Not a picture")
        val side = minOf(i.width, i.height)
        val to = minOf(side, 400)
        val out = java.awt.image.BufferedImage(to, to, java.awt.image.BufferedImage.TYPE_INT_RGB)
        out.createGraphics().apply { setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC); val x = (i.width - side) / 2; val y = (i.height - side) / 2; drawImage(i, 0, 0, to, to, x, y, x + side, y + side, null); dispose() }
        return java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(out, "jpg", it) }.toByteArray()
    }
    fun free(): Long = music.apply { mkdirs() }.usableSpace

    fun lanSockets(): SocketFactory? = null
    fun bindLan(s: DatagramSocket) {}
}

object Secrets {
    private val saved by lazy { Platform.settings("secrets") }
    fun save(value: String, name: String) { saved[name] = value.ifBlank { null } }
    fun load(name: String) = saved[name]
}

@Composable fun wallpaperScheme(dark: Boolean): ColorScheme = error("Not offered")
@Composable fun SystemBars(dark: Boolean) {}

/** A small copy of a picture. The big one in the memory of the picture loader stays as it is. */
suspend fun pixels(context: coil3.PlatformContext, data: Any, size: Int = 40): Pixels? {
    val r = coil3.request.ImageRequest.Builder(context).data(data).size(size).memoryCachePolicy(coil3.request.CachePolicy.DISABLED).build()
    val b = (coil3.SingletonImageLoader.get(context).execute(r) as? coil3.request.SuccessResult)?.image?.toBitmap() ?: return null
    return Pixels(b.width, b.height, IntArray(b.width * b.height) { b.getColor(it % b.width, it / b.width) })
}
fun Pixels.image(): androidx.compose.ui.graphics.ImageBitmap = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB).also { it.setRGB(0, 0, w, h, all, 0, w) }.toComposeImageBitmap()

/** Every system has another font of its own. With this one Classic looks the same on all of them. */
val CLASSIC_FONT = androidx.compose.ui.text.font.FontFamily(listOf(400 to "Regular", 500 to "Medium", 600 to "SemiBold", 700 to "Bold").map { (w, n) -> androidx.compose.ui.text.platform.Font("fonts/NotoSans-$n.ttf", androidx.compose.ui.text.font.FontWeight(w)) })

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val FONT = androidx.compose.ui.text.font.FontFamily(listOf(400, 500, 600, 700).map { w ->
    androidx.compose.ui.text.platform.Font("figtree.ttf", androidx.compose.ui.text.font.FontWeight(w), variationSettings = androidx.compose.ui.text.font.FontVariation.Settings(androidx.compose.ui.text.font.FontVariation.weight(w)))
})

@Composable fun BackPress(enabled: Boolean, back: () -> Unit) {
    // Escape works like the phone's back button.
    val stack = LocalBack.current
    val mine = androidx.compose.runtime.remember { Way(enabled, back) }
    androidx.compose.runtime.SideEffect { mine.on = enabled; mine.back = back }
    androidx.compose.runtime.DisposableEffect(stack) { stack += mine; onDispose { stack -= mine } }
}
/** Something that can be closed or left. The newest one that is `on` goes first. */
class Way(var on: Boolean, var back: () -> Unit)
val LocalBack = androidx.compose.runtime.staticCompositionLocalOf { mutableListOf<Way>() }
