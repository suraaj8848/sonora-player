package app.sonora.player

import java.io.File
import java.security.KeyFactory
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** How a new version gets onto this PC. */
object Updating {
    val feed: String get() = System.getenv("SONORA_FEED") ?: Versions.FEED
    /** The public half of the key that signs the phone app. What it signed can be checked with it, but nothing can be signed. */
    val key: PublicKey by lazy {
        val text = Updating::class.java.getResourceAsStream("/sonora.pub")!!.use { it.readBytes().toString(Charsets.UTF_8) }
        KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(text.lines().filter { !it.startsWith("-") }.joinToString(""))))
    }
    private val program: File? by lazy { ProcessHandle.current().info().command().orElse(null)?.let(::File)?.takeIf { it.nameWithoutExtension.equals("sonora", true) } }
    /** Only an installed app can be replaced by its setup. */
    val able: Boolean get() = program != null
    val folder get() = File(Platform.data, "update")
    /** Closes the app the usual way. */
    @Volatile var quit: () -> Unit = {}

    fun pick(version: String, names: List<String>): String? = (if (windows) "Sonora-$version-windows.exe" else "sonora_${version}_amd64.deb").takeIf { it in names }

    private fun run(vararg c: String) = ProcessBuilder(*c).directory(File(System.getProperty("java.io.tmpdir"))).redirectErrorStream(true).start().run { outputStream.close(); val said = inputStream.readBytes().toString(Charsets.UTF_8); waitFor() to said }

    /** Returns what went wrong, or null when the new version is about to open. */
    fun install(f: File): String? = if (windows) windows(f) else linux(f)

    private fun linux(f: File): String? {
        val (code, said) = try { run("pkexec", "/usr/bin/apt-get", "install", "-y", "-q", f.path) } catch (_: java.io.IOException) { 127 to "" }
        // 126: the window for the password was closed. 127: there is nothing on this system that could ask for it.
        if (code == 126) return "Not updated: installing needs your password. Your current version still works."
        if (code == 127) return "This system cannot ask for your password here. Open a terminal and run: sudo apt install ${f.path}"
        if (code != 0) return "The update was not installed. Your current version still works. " + said.lines().lastOrNull { it.startsWith("E:") }.orEmpty()
        f.parentFile.deleteRecursively()
        // The new one can only start when this one is gone.
        ProcessBuilder("/bin/sh", "-c", "while kill -0 ${ProcessHandle.current().pid()} 2>/dev/null; do sleep 0.3; done; exec ${program?.path ?: "/opt/sonora/bin/sonora"}")
            .directory(File("/")).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        quit()
        return null
    }

    /** The setup closes Sonora itself. A helper outside of Sonora waits for its end and opens the new version, without the rights of the setup. */
    private fun windows(f: File): String? {
        fun quoted(s: String) = "'" + s.replace("'", "''") + "'"
        val script = "try { \$p = Start-Process -FilePath ${quoted(f.path)} -ArgumentList '/S' -Verb RunAs -PassThru -Wait } catch { exit 5 }; Start-Process -FilePath ${quoted(program!!.path)}; exit \$p.ExitCode"
        val (code, _) = run("powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", script)
        // Still here, so the setup never closed this window.
        return if (code == 5) "Not updated: Windows was not allowed to install it. Your current version still works." else "The update was not installed. Your current version still works."
    }

    /** What an update left behind. */
    fun clean() { runCatching { folder.deleteRecursively() } }
}
