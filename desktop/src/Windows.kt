package app.sonora.player

import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.PointerByReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** The PC app runs on Linux and on Windows. What differs is here, or asks this. */
val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")

/** The programs Sonora needs come with it on Windows; on Linux the package manager brings them. */
fun program(name: String): String = if (!windows) name else File(Platform.resources, if (name == "python3") "python/python.exe" else "tools/$name.exe").path

/** Starts a program with exactly these arguments. */
fun process(vararg command: String): ProcessBuilder = ProcessBuilder(listOf(program(command[0])) + command.drop(1).map { if (windows) quoted(it) else it }).apply {
    // A new Windows fetches certificates only when its own programs ask for them, so Python would refuse YouTube there.
    if (windows && command[0] == "python3") Windows.certificates()?.let { environment()["SSL_CERT_FILE"] = it.path }
}

/** Windows hands over one long line, which every program takes apart again by these rules. Java leaves an argument alone that is in quotes already. */
fun quoted(a: String): String {
    if (a.isNotEmpty() && a.none { it == '"' || it.isWhitespace() }) return a
    val out = StringBuilder("\"")
    var slashes = 0
    for (c in a) {
        if (c == '\\') { slashes++; continue }
        // Backslashes only count double when a quote follows.
        repeat(if (c == '"') slashes * 2 + 1 else slashes) { out.append('\\') }
        slashes = 0
        out.append(c)
    }
    repeat(slashes * 2) { out.append('\\') }
    return out.append('"').toString()
}

object Windows {
    private fun certificates(s: KeyStore) = s.aliases().toList().mapNotNull { s.getCertificate(it) as? X509Certificate }
    /** The certificates that come with Sonora. */
    private val own by lazy { TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }.trustManagers.filterIsInstance<X509TrustManager>().first().acceptedIssuers.toList() }

    /** Sonora's own certificates for programs that want them as a file. */
    @Synchronized fun certificates(): File? = runCatching {
        val f = File(Platform.cache, "certificates.pem")
        val text = own.joinToString("") { "-----BEGIN CERTIFICATE-----\n" + Base64.getMimeEncoder(64, byteArrayOf(10)).encodeToString(it.encoded) + "\n-----END CERTIFICATE-----\n" }
        if (!f.exists() || f.length() != text.length.toLong()) f.replaceWith(text)
        f
    }.getOrNull()

    /** Virus scanners and company networks look into encrypted connections with a certificate they put into Windows. Sonora accepts those as every browser does. */
    fun trust(b: okhttp3.OkHttpClient.Builder) {
        runCatching {
            val more = certificates(KeyStore.getInstance("Windows-ROOT").apply { load(null, null) })
            val all = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
            (own + more).distinct().forEachIndexed { i, c -> all.setCertificateEntry("$i", c) }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(all) }.trustManagers.filterIsInstance<X509TrustManager>().first()
            b.sslSocketFactory(SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory, trust)
        }
    }

    /** The owner may have moved the Music folder, or OneDrive did. */
    fun music(): File? = runCatching {
        val id = Memory(16).apply { setInt(0, 0x4BD8D571); setShort(4, 0x6D19); setShort(6, 0x48D3); write(8, byteArrayOf(0xBE.toByte(), 0x97.toByte(), 0x42, 0x22, 0x20, 0x08, 0x0E, 0x43), 0, 8) }
        val at = PointerByReference()
        if (Function.getFunction("shell32", "SHGetKnownFolderPath").invokeInt(arrayOf(id, 0, Pointer.NULL, at)) != 0) return null
        try { File(at.value.getWideString(0)) } finally { Function.getFunction("ole32", "CoTaskMemFree").invokeVoid(arrayOf(at.value)) }
    }.getOrNull()

    /** Windows lets a program come to the front only when the one in front allows it. */
    fun letOthersInFront() { if (windows) runCatching { Function.getFunction("user32", "AllowSetForegroundWindow").invokeInt(arrayOf(-1)) } }
}

/** The "now playing" box of Windows with its media keys, and notifications. The other half is `win.rs`. */
object WinMedia {
    private var engine: PcEngine? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @JvmName("start") external fun start(window: Long): Boolean
    external fun show(title: String, artist: String, art: String, state: Int, at: Long, length: Long): Boolean
    external fun output(): String?
    external fun name()
    external fun frame(window: Long, bar: Int, button: Int, dark: Boolean)
    external fun say(title: String, line: String): Boolean

    private val fingers = Pinch.Hand(lens::pinch)
    private fun float(l: Long) = Float.fromBits(l.toInt()).toDouble()

    /** Called by Windows when a key or a button was pressed, (6) when two fingers move sideways, or (7) apart, both as a wheel. A touchpad says it better: (8) apart, (10) together. (9) is the pointer on the middle button of the window. */
    @Suppress("unused") fun press(what: Int, at: Long) {
        if (what == 6) return Sideways.moved(at / 120.0)
        if (what == 7) return java.awt.EventQueue.invokeLater { lens.pinched(at / 120.0) }
        if (what == 8) return Pinch.Phase.entries.getOrNull((at shr 32).toInt())?.let { fingers.give(it, Pinch.Move(float(at))) } ?: Unit
        if (what == 9) return java.awt.EventQueue.invokeLater { if (at != 0L) Bar.over = Bar.Part.Maximize else if (Bar.over == Bar.Part.Maximize) Bar.over = null }
        if (what == 10) return Sideways.slid(float(at shr 32), float(at))
        val e = engine ?: return
        when (what) { 1 -> if (!e.state.value.playing) e.toggle(); 2 -> e.pause(); 3 -> e.next(); 4 -> e.previous(); 5 -> e.seek(at) }
    }

    fun begin(player: PcEngine, window: java.awt.Window) {
        engine = player
        val id = Native.getWindowID(window)
        scope.launch {
            if (!start(id)) return@launch
            player.state.collectLatest { p ->
                while (true) {
                    val m = p.item
                    show(m?.title.orEmpty(), m?.artist.orEmpty(), m?.art.orEmpty(), if (m == null) 0 else if (p.playing || p.loading) 1 else 2, player.position, player.duration)
                    // Windows counts on by itself, and hears now and then where the song really is.
                    if (!p.playing) break
                    delay(5000)
                }
            }
        }
    }
}

/** Windows does not delete a file that is in use, such as the song that is playing. Those go as soon as they are free, also after a restart. */
object Leftovers {
    private val saved by lazy { Platform.settings("leftovers") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var busy = false
    @Synchronized private fun all() = saved["files"].orEmpty().split('\n').filter { it.isNotEmpty() }
    @Synchronized private fun keep(l: List<String>) { saved["files"] = l.joinToString("\n").ifEmpty { null } }

    /** Files that are gone for the app, though Windows still has them. */
    fun waiting(): Set<String> = if (windows) all().toSet() else emptySet()

    fun delete(f: File) {
        if (f.delete() || !windows || !f.exists()) return
        synchronized(this) { keep((all() + f.path).distinct()) }
        resume()
    }

    @Synchronized fun resume() {
        if (!windows || busy || all().isEmpty()) return
        busy = true
        scope.launch {
            while (true) {
                synchronized(this@Leftovers) { keep(all().filter { File(it).run { exists() && !delete() } }); if (all().isEmpty()) { busy = false; return@launch } }
                delay(3000)
            }
        }
    }
}
