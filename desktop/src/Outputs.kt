package app.sonora.player

/** Which speaker or headphones the desktop plays to. */
object Outputs {
    /** The name people know, or null for the PC's own speakers and when it cannot be told. */
    fun now(): String? = if (windows) named(WinMedia.output()) else describe(runTool("env", "LC_ALL=C", "pactl", "list", "sinks", seconds = 3), runTool("pactl", "get-default-sink", seconds = 3).trim())

    /** Windows says "headphones|name" or "other|name". The PC's own speakers have no equalizer of their own. */
    fun named(text: String?): String? {
        val (kind, name) = text?.split('|', limit = 2)?.takeIf { it.size == 2 } ?: return null
        // "Speakers (Realtek(R) Audio)": what is in the brackets is the device.
        val device = name.substringAfter('(', name).removeSuffix(")").trim().take(60).ifBlank { return null }
        val built = Regex("realtek|high definition audio|conexant|cirrus|intel", RegexOption.IGNORE_CASE).containsMatchIn(name)
        return if (built) (if (kind == "headphones") "Headphones" else null) else device
    }

    fun describe(text: String, sink: String): String? {
        val lines = text.split(Regex("(?m)^Sink #")).map { b -> b.lines().map { it.trim() } }.firstOrNull { "Name: $sink" in it } ?: return null
        fun value(name: String) = lines.firstOrNull { it.startsWith("$name: ") }?.removePrefix("$name: ")
        val port = value("Active Port").orEmpty()
        if ("pci" in sink && "hdmi" !in sink) return if ("headphone" in port || "headset" in port) "Headphones" else null
        return value("Description")?.take(60)?.ifBlank { null }?.takeIf { sink != "auto_null" }
    }
}
