package app.sonora.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer

data class Band(val freq: Float, val gain: Float = 0f, val q: Float = 1.41f)

private val FREQS = listOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)

data class EqSettings(
    val enabled: Boolean = true,
    val preamp: Float = 0f,
    val bass: Float = 0f,
    val bands: List<Band> = FREQS.map { Band(it) },
    val treble: Float = 0f,
    /** 0 to 1: how much harder drums hit. */
    val beats: Float = 0f,
    /** 0 is mono, 1 is as recorded, 2 is twice as wide. */
    val width: Float = 1f,
    /** 0 to 1: the echo of a room. */
    val room: Float = 0f,
    /** -1 is only left, 1 is only right. */
    val balance: Float = 0f,
    /** Plays quiet and loud songs equally loud. */
    val level: Boolean = false,
) {
    /** The same sound for this listener: the two switches are not part of a preset. */
    fun like(s: EqSettings) = copy(enabled = s.enabled, level = s.level)

    fun toJson() = JSONObject().put("enabled", enabled).put("preamp", preamp.toDouble()).put("bass", bass.toDouble()).put("treble", treble.toDouble()).put("beats", beats.toDouble())
        .put("width", width.toDouble()).put("room", room.toDouble()).put("balance", balance.toDouble()).put("level", level)
        .put("bands", JSONArray(bands.map { JSONArray(listOf(it.freq.toDouble(), it.gain.toDouble(), it.q.toDouble())) }))

    companion object {
        fun parse(text: String?): EqSettings? = runCatching {
            val o = JSONObject(text!!)
            val b = o.getJSONArray("bands")
            val bands = List(b.length()) { i ->
                b.getJSONArray(i).let { Band(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(), it.getDouble(2).toFloat()) }
            }
            require(bands.size == FREQS.size)
            fun extra(name: String, or: Double) = o.optDouble(name, or).toFloat()  // not in versions before 0.5
            EqSettings(o.getBoolean("enabled"), o.getDouble("preamp").toFloat() + 0f, o.getDouble("bass").toFloat(), bands,
                extra("treble", 0.0), extra("beats", 0.0), extra("width", 1.0), extra("room", 0.0), extra("balance", 0.0), o.optBoolean("level"))
        }.getOrNull()
    }
}

/**
 * Current equalizer settings, shared by the screens and the audio thread. `state` is what is heard: the sound saved for
 * this song, or else the one for these headphones, or else the general one. Changes go to whichever is heard.
 */
object Eq {
    val state = MutableStateFlow(EqSettings())
    /** `song` and `output` tell what is playing and where; `mine` which of the two have a sound of their own. */
    data class Layers(val song: String? = null, val title: String = "", val output: String? = null, val ofSong: Boolean = false, val ofOutput: Boolean = false)
    val layers = MutableStateFlow(Layers())
    private var general = EqSettings()
    private var ofSong: EqSettings? = null
    private var ofOutput: EqSettings? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var writing: Job? = null
    val custom = MutableStateFlow<Map<String, EqSettings>>(emptyMap())
    private val prefs by lazy { Platform.settings("eq") }

    val presets: Map<String, EqSettings> = mapOf(
        "Flat" to gains(0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
        "Bass" to gains(6, 5, 4, 2, 0, 0, 0, 0, 0, 0),
        "Treble" to gains(0, 0, 0, 0, 0, 1, 2, 4, 5, 6),
        "Vocal" to gains(-3, -2, -1, 1, 3, 4, 4, 2, 0, -1),
        "Rock" to gains(5, 4, 2, 0, -1, 0, 2, 3, 4, 4),
        "Pop" to gains(-1, 0, 2, 3, 4, 3, 1, 0, 0, -1),
        "Hip-hop" to gains(6, 5, 2, 3, -1, -1, 1, 0, 2, 3),
        "Electronic" to gains(5, 4, 1, 0, -2, 1, 0, 2, 4, 5),
        "Classical" to gains(3, 2, 1, 0, 0, 0, -1, 1, 2, 3),
        "Party" to gains(4, 4, 2, 0, -1, 0, 1, 2, 3, 3).copy(beats = 0.7f),
        "Live" to gains(1, 1, 0, 0, 1, 1, 1, 1, 0, 0).copy(room = 0.5f, width = 1.3f),
    )

    /** The preamp drops by the largest boost, so presets do not lean on the limiter. */
    private fun gains(vararg g: Int) =
        EqSettings(preamp = 0f - g.max().coerceAtLeast(0), bands = FREQS.zip(g.toList()) { f, x -> Band(f, x.toFloat()) })

    fun init() {
        EqSettings.parse(prefs["current"])?.let { general = it; state.value = it }
        custom.value = runCatching {
            val o = JSONObject(prefs["custom"] ?: "{}")
            o.keys().asSequence().mapNotNull { k -> EqSettings.parse(o.getString(k))?.let { k to it } }.toMap()
        }.getOrDefault(emptyMap())
    }

    @Synchronized private fun show() {
        val l = layers.value
        layers.value = l.copy(ofSong = ofSong != null, ofOutput = ofOutput != null)
        // The switch on top counts for everything.
        state.value = (ofSong ?: ofOutput ?: general).copy(enabled = general.enabled)
    }

    /** Called when another song starts. */
    @Synchronized fun playing(key: String?, title: String) {
        if (key == layers.value.song) return
        finishWriting()
        layers.value = layers.value.copy(song = key, title = title)
        ofSong = key?.let { EqSettings.parse(Db.get().extra("e:$it")) }
        show()
    }

    /** Called when sound goes somewhere else. Null stands for the built-in speaker. */
    @Synchronized fun output(name: String?) {
        if (name == layers.value.output) return
        layers.value = layers.value.copy(output = name)
        ofOutput = name?.let { EqSettings.parse(prefs["out:$it"]) }
        show()
    }

    @Synchronized fun set(s: EqSettings) {
        when { ofSong != null -> ofSong = s; ofOutput != null -> ofOutput = s; else -> general = s }
        if (general.enabled != s.enabled) general = general.copy(enabled = s.enabled)
        show()
        // A slider sends many changes a second.
        writing?.cancel()
        writing = scope.launch { delay(400); write() }
    }
    private fun finishWriting() { if (writing?.isActive == true) { writing?.cancel(); write() } }
    @Synchronized private fun write() {
        val l = layers.value
        prefs["current"] = general.toJson().toString()
        l.output?.let { prefs["out:$it"] = ofOutput?.toJson()?.toString() }
        l.song?.let { k -> val new = ofSong?.toJson()?.toString(); if (Db.get().extra("e:$k") != new) { Db.get().setExtra("e:$k", new); Link.touch() } }
    }

    /** Starts or stops remembering a sound of its own for the song that plays, or for the headphones in use. */
    @Synchronized fun remember(song: Boolean, on: Boolean) {
        if (song) ofSong = if (on) state.value else null else ofOutput = if (on) state.value else null
        show()
        writing?.cancel()
        scope.launch { write() }
    }

    fun savePreset(name: String) = storeCustom(custom.value + (name to state.value))
    fun deletePreset(name: String) = storeCustom(custom.value - name)

    private fun storeCustom(m: Map<String, EqSettings>) {
        custom.value = m
        prefs["custom"] = JSONObject(m.mapValues { it.value.toJson().toString() }).toString()
    }
}

object Native {
    init { Platform.loadNative() }
    /** Flat form of the settings, as `apply` takes them. */
    fun apply(handle: Long, s: EqSettings) = apply(handle, s.enabled, s.level, (listOf(s.preamp, s.bass, s.treble, s.beats, s.width, s.room, s.balance) + s.bands.flatMap { listOf(it.freq, it.gain, it.q) }).toFloatArray())
    external fun create(rate: Int, channels: Int): Long
    external fun destroy(handle: Long)
    external fun parseLink(text: String): String?
    /** See `Music`. */
    external fun readPage(answer: ByteArray): String?
    external fun apply(handle: Long, enabled: Boolean, level: Boolean, values: FloatArray)
    /** A new song starts. */
    external fun restart(handle: Long)
    external fun process(handle: Long, input: ByteBuffer, offset: Int, output: ByteBuffer, length: Int): Boolean
}
