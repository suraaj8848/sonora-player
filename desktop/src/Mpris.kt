package app.sonora.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant
import java.io.File

@DBusInterfaceName("org.mpris.MediaPlayer2")
interface MprisApp : DBusInterface {
    fun Raise()
    fun Quit()
}

@DBusInterfaceName("org.mpris.MediaPlayer2.Player")
interface MprisPlayer : DBusInterface {
    fun Next()
    fun Previous()
    fun Pause()
    fun PlayPause()
    fun Stop()
    fun Play()
    fun Seek(offset: Long)
    fun SetPosition(track: DBusPath, position: Long)
    fun OpenUri(uri: String)
}

/** Lets the desktop's media widget, lock screen, headset buttons and media keys control the player. */
class Mpris private constructor(private val engine: PcEngine, private val raise: () -> Unit) : MprisApp, MprisPlayer, Properties {
    override fun getObjectPath() = PATH
    override fun Raise() = raise()
    override fun Quit() {}
    override fun Next() = engine.next()
    override fun Previous() = engine.previous()
    override fun Pause() = engine.pause()
    override fun PlayPause() = engine.toggle()
    override fun Stop() = engine.pause()
    override fun Play() { if (!engine.state.value.playing) engine.toggle() }
    override fun Seek(offset: Long) = engine.seek(engine.position + offset / 1000)
    override fun SetPosition(track: DBusPath, position: Long) = engine.seek(position / 1000)
    override fun OpenUri(uri: String) {}

    private fun app(): Map<String, Variant<*>> = mapOf("CanQuit" to Variant(false), "CanRaise" to Variant(true), "HasTrackList" to Variant(false), "Identity" to Variant("Sonora"), "DesktopEntry" to Variant("sonora-sonora"),
        "SupportedUriSchemes" to Variant(emptyArray<String>(), "as"), "SupportedMimeTypes" to Variant(emptyArray<String>(), "as"))

    private fun player(p: Playback = engine.state.value): Map<String, Variant<*>> {
        val some = p.item != null
        val about = LinkedHashMap<String, Variant<*>>()
        p.item?.let {
            about["mpris:trackid"] = Variant(DBusPath("$PATH/track/${p.index}"))
            about["mpris:length"] = Variant(engine.duration * 1000)
            about["xesam:title"] = Variant(it.title)
            about["xesam:artist"] = Variant(arrayOf(it.artist), "as")
            it.art?.let { a -> about["mpris:artUrl"] = Variant(if (a.startsWith("/")) File(a).toURI().toString().replaceFirst("file:/", "file:///") else a) }
        }
        return mapOf("PlaybackStatus" to Variant(if (p.playing || p.loading) "Playing" else if (some) "Paused" else "Stopped"), "Rate" to Variant(p.speed.toDouble()), "Metadata" to Variant(about, "a{sv}"),
            "Volume" to Variant(engine.volume.value / 100.0), "Position" to Variant(engine.position * 1000), "MinimumRate" to Variant(0.5), "MaximumRate" to Variant(2.0),
            "CanGoNext" to Variant(some), "CanGoPrevious" to Variant(some), "CanPlay" to Variant(some), "CanPause" to Variant(some), "CanSeek" to Variant(some), "CanControl" to Variant(true))
    }

    @Suppress("UNCHECKED_CAST")
    override fun <A> Get(name: String, property: String): A = GetAll(name)[property] as A
    override fun <A> Set(name: String, property: String, value: A) {
        if (property == "Volume") ((value as? Variant<*>)?.value ?: value).let { if (it is Double) engine.volume((it * 100).toInt()) }
    }
    override fun GetAll(name: String): Map<String, Variant<*>> = if (name.endsWith(".Player")) player() else app()

    companion object {
        private const val PATH = "/org/mpris/MediaPlayer2"

        /** Without a desktop session there is nothing to connect to, and the app works as before. */
        fun start(engine: PcEngine, raise: () -> Unit) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                val bus: DBusConnection = runCatching { DBusConnectionBuilder.forSessionBus().build() }.getOrNull() ?: return@launch
                val me = Mpris(engine, raise)
                runCatching { bus.exportObject(PATH, me); bus.requestBusName("org.mpris.MediaPlayer2.sonora") }.onFailure { return@launch }
                engine.state.collect { p ->
                    val news = me.player(p) - listOf("Position", "MinimumRate", "MaximumRate")
                    runCatching { bus.sendMessage(Properties.PropertiesChanged(PATH, "org.mpris.MediaPlayer2.Player", news, emptyList())) }
                }
            }
        }
    }
}
