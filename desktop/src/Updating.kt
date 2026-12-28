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
    val able: Boolean get() = program != null && (windows || File("/usr/bin/apt-get").exists())
    val folder get() = File(Platform.data, "update")
    /** Closes the app the usual way. */
    @Volatile var quit: () -> Unit = {}

    fun pick(version: String, names: List<String>): String? = (if (windows) "Sonora-$version-windows.exe" else "sonora_${version}_amd64.deb").takeIf { it in names }

    private fun run(vararg c: String) = ProcessBuilder(*c).directory(File(System.getProperty("java.io.tmpdir"))).redirectErrorStream(true).start().run { outputStream.close(); val said = inputStream.readBytes().toString(Charsets.UTF_8); waitFor() to said }

    /** Returns what went wrong, or null when the new version is about to open. */
    fun install(f: File): String? = if (windows) windows(f) else linux(f)

    /**
     * The package ends a running Sonora before it replaces files. So a helper outside of Sonora does the work and opens the new version.
     * With the rights of the system, it takes a copy that nobody else can change and checks that one once more.
     */
    private fun linux(f: File): String? {
        val root = "t=\$(mktemp -d) && cp \"\$1\" \"\$t/sonora.deb\" && echo \"\$2  \$t/sonora.deb\" | sha256sum -c --quiet && chmod 755 \"\$t\" && DEBIAN_FRONTEND=noninteractive apt-get install -y -q -o DPkg::Lock::Timeout=60 \"\$t/sonora.deb\"; c=\$?; rm -rf \"\$t\"; exit \$c"
        val helper = "pkexec /bin/sh -c \"\$1\" sh \"\$2\" \"\$3\" > \"\$4\" 2>&1 || exit \$?; ( i=0; while kill -0 \$5 2> /dev/null && [ \$i -lt 60 ]; do sleep 0.5; i=\$((i+1)); done; cd /; exec env -u LD_LIBRARY_PATH -u _JPACKAGE_LAUNCHER \"\$6\" ) > /dev/null 2>&1 &"
        val log = File(f.parentFile, "log")
        val sum = Versions.offer.value?.sha256 ?: return null
        val code = try {
            ProcessBuilder("/bin/sh", "-c", helper, "sh", root, f.path, sum, log.path, "${ProcessHandle.current().pid()}", program!!.path).directory(File("/"))
                .redirectInput(File("/dev/null")).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start().waitFor()
        } catch (_: java.io.IOException) { 127 }
        return when (code) {
            0 -> { quit(); null }
            // 126: the window for the password was closed. 127: there is nothing on this system that could ask for it.
            126 -> "Not updated: installing needs your password. Your current version still works."
            127 -> "This system cannot ask for your password here. Open a terminal and run: sudo apt install ${f.path}"
            else -> "The update was not installed. Your current version still works. " + runCatching { log.readLines().lastOrNull { it.startsWith("E:") } }.getOrNull().orEmpty()
        }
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
