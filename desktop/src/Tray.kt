package app.sonora.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.Struct
import org.freedesktop.dbus.Tuple
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.Position
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBus
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant
import java.awt.Image
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import javax.imageio.ImageIO

/** What the icon shows and offers. */
data class TrayView(val title: String?, val playing: Boolean) {
    val button get() = if (playing) "Pause" else "Play"
    val tip get() = if (title == null) "Sonora" else "Sonora: $title".take(120)
}

/** What the icon can do. */
class TrayActions(val open: () -> Unit, val toggle: () -> Unit, val next: () -> Unit, val quit: () -> Unit)

/**
 * The icon beside the clock. With it, closing the window only hides Sonora and the music plays on.
 * It is an addition: Sonora always opens as a normal window, and only the X hides it.
 */
object Tray {
    private val saved by lazy { Platform.settings("ui") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private var job: Job? = null
    private var begin: (() -> Job)? = null

    val on = MutableStateFlow(true)
    /** Not every desktop has a place for such icons. Without one a hidden window could not be brought back, so the X quits. */
    val there = MutableStateFlow(false)
    val keeps get() = on.value && there.value

    fun start(engine: PcEngine, actions: TrayActions) {
        on.value = saved.on("tray", true)
        begin = {
            scope.launch {
                try { (if (windows) ::windowsTray else ::linuxTray)(engine, actions) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Throwable) {} finally { there.value = false }
            }
        }
        if (on.value) job = begin?.invoke()
    }

    fun set(yes: Boolean) {
        if (yes == on.value) return
        on.value = yes
        saved["tray"] = "$yes"
        job?.cancel()
        job = if (yes) begin?.invoke() else null
    }

    /** Takes the icon away before the app ends; Windows would otherwise show it until the mouse touches it. */
    fun end() { val j = job ?: return; kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(1500) { j.cancel(); j.join() } } }

    /** Said once, so nobody wonders where the music comes from. */
    fun hidden() {
        if (saved.on("tray-told", false)) return
        saved["tray-told"] = "true"
        scope.launch(Dispatchers.IO) { runCatching { tell("Sonora is still running", "The icon beside the clock${if (windows) ", behind the small arrow," else ""} brings it back. In Settings you can choose that closing quits.") } }
    }

    internal fun views(engine: PcEngine) = engine.state.map { p -> TrayView(p.item?.let { "${it.title} • ${it.artist}" }, p.playing || p.loading) }.distinctUntilChanged()

    /** Small ones are drawn for their size, see design/icons.py. */
    internal fun picture(size: Int): BufferedImage = Tray::class.java.getResourceAsStream("/tray/$size.png")!!.use { ImageIO.read(it) }
}

private suspend fun windowsTray(engine: PcEngine, actions: TrayActions) {
    if (!java.awt.SystemTray.isSupported()) return
    fun ui(f: () -> Unit) = javax.swing.SwingUtilities.invokeAndWait(f)
    val play = java.awt.MenuItem("Play").apply { addActionListener { actions.toggle() } }
    val next = java.awt.MenuItem("Next").apply { addActionListener { actions.next() } }
    val menu = java.awt.PopupMenu().apply {
        add(play); add(next); addSeparator()
        add(java.awt.MenuItem("Open Sonora").apply { addActionListener { actions.open() } })
        add(java.awt.MenuItem("Quit").apply { addActionListener { actions.quit() } })
    }
    val sizes: Array<Image> = arrayOf(16, 20, 24, 32, 40, 48, 64).map { Tray.picture(it) }.toTypedArray()
    val icon = java.awt.TrayIcon(java.awt.image.BaseMultiResolutionImage(*sizes), "Sonora", menu).apply {
        isImageAutoSize = true
        addMouseListener(object : java.awt.event.MouseAdapter() { override fun mouseClicked(e: java.awt.event.MouseEvent) { if (e.button == java.awt.event.MouseEvent.BUTTON1) actions.open() } })
    }
    ui { java.awt.SystemTray.getSystemTray().add(icon) }
    try {
        Tray.there.value = true
        Tray.views(engine).collect { v -> ui { icon.toolTip = v.tip; play.label = v.button; play.isEnabled = v.title != null; next.isEnabled = v.title != null } }
    } finally { Tray.there.value = false; runCatching { ui { java.awt.SystemTray.getSystemTray().remove(icon) } } }
}

// ---- Linux: the desktop draws the icon and the menu itself, and asks for them over its message bus.

@DBusInterfaceName("org.kde.StatusNotifierWatcher")
interface TrayWatcher : DBusInterface { fun RegisterStatusNotifierItem(service: String) }

@DBusInterfaceName("org.kde.StatusNotifierItem")
interface TrayItem : DBusInterface {
    fun Activate(x: Int, y: Int)
    fun SecondaryActivate(x: Int, y: Int)
    fun ContextMenu(x: Int, y: Int)
    fun Scroll(delta: Int, direction: String)
    class NewToolTip(path: String) : DBusSignal(path)
    class NewTitle(path: String) : DBusSignal(path)
}

class TrayNode(@field:Position(0) @JvmField val id: Int, @field:Position(1) @JvmField val about: Map<String, Variant<*>>, @field:Position(2) @JvmField val inside: List<Variant<*>>) : Struct()
class TrayAbout(@field:Position(0) @JvmField val id: Int, @field:Position(1) @JvmField val about: Map<String, Variant<*>>) : Struct()
class TrayClick(@field:Position(0) @JvmField val id: Int, @field:Position(1) @JvmField val what: String, @field:Position(2) @JvmField val data: Variant<*>, @field:Position(3) @JvmField val time: UInt32) : Struct()
class TrayPicture(@field:Position(0) @JvmField val width: Int, @field:Position(1) @JvmField val height: Int, @field:Position(2) @JvmField val data: ByteArray) : Struct()
class TrayTip(@field:Position(0) @JvmField val icon: String, @field:Position(1) @JvmField val pictures: List<TrayPicture>, @field:Position(2) @JvmField val title: String, @field:Position(3) @JvmField val text: String) : Struct()
class TrayLayout<A, B>(@field:Position(0) @JvmField val revision: A, @field:Position(1) @JvmField val root: B) : Tuple()
class TrayShown<A, B>(@field:Position(0) @JvmField val changed: A, @field:Position(1) @JvmField val unknown: B) : Tuple()

@DBusInterfaceName("com.canonical.dbusmenu")
interface TrayMenu : DBusInterface {
    fun GetLayout(parent: Int, depth: Int, names: List<String>): TrayLayout<UInt32, TrayNode>
    fun GetGroupProperties(ids: List<Int>, names: List<String>): List<TrayAbout>
    fun GetProperty(id: Int, name: String): Variant<*>
    fun Event(id: Int, what: String, data: Variant<*>, time: UInt32)
    fun EventGroup(events: List<TrayClick>): List<Int>
    fun AboutToShow(id: Int): Boolean
    fun AboutToShowGroup(ids: List<Int>): TrayShown<List<Int>, List<Int>>
    class LayoutUpdated(path: String, @JvmField val revision: UInt32, @JvmField val parent: Int) : DBusSignal(path, revision, parent)
}

private const val ITEM = "/StatusNotifierItem"
private const val MENU = "/MenuBar"
private const val WATCHER = "org.kde.StatusNotifierWatcher"

private class LinuxItem(private val actions: TrayActions) : TrayItem, Properties {
    @Volatile var view = TrayView(null, false)
    private val pictures = listOf(16, 22, 24, 32, 48, 64).map { s ->
        val i = Tray.picture(s)
        val b = ByteBuffer.allocate(i.width * i.height * 4)
        for (y in 0 until i.height) for (x in 0 until i.width) b.putInt(i.getRGB(x, y))
        TrayPicture(i.width, i.height, b.array())
    }
    override fun getObjectPath() = ITEM
    override fun Activate(x: Int, y: Int) = actions.open()
    override fun SecondaryActivate(x: Int, y: Int) = actions.toggle()
    override fun ContextMenu(x: Int, y: Int) {}
    override fun Scroll(delta: Int, direction: String) {}
    override fun GetAll(name: String): Map<String, Variant<*>> = mapOf("Category" to Variant("ApplicationStatus"), "Id" to Variant("sonora"), "Title" to Variant("Sonora"), "Status" to Variant("Active"), "WindowId" to Variant(0),
        "IconName" to Variant(""), "IconThemePath" to Variant(""), "IconPixmap" to Variant(pictures, "a(iiay)"), "OverlayIconName" to Variant(""), "AttentionIconName" to Variant(""),
        "ToolTip" to Variant(TrayTip("", emptyList(), "Sonora", view.title.orEmpty()), "(sa(iiay)ss)"), "ItemIsMenu" to Variant(false), "Menu" to Variant(DBusPath(MENU)))
    @Suppress("UNCHECKED_CAST") override fun <A> Get(name: String, property: String): A = GetAll(name)[property] as A
    override fun <A> Set(name: String, property: String, value: A) {}
}

private class LinuxMenu(private val actions: TrayActions) : TrayMenu, Properties {
    @Volatile var view = TrayView(null, false)
    @Volatile var revision = 1L
    override fun getObjectPath() = MENU
    private fun about(id: Int): Map<String, Variant<*>> {
        fun entry(label: String, on: Boolean = true) = mapOf("label" to Variant(label), "enabled" to Variant(on), "visible" to Variant(true))
        return when (id) {
            0 -> mapOf("children-display" to Variant("submenu"))
            1 -> entry(view.button, view.title != null)
            2 -> entry("Next", view.title != null)
            3 -> mapOf("type" to Variant("separator"), "visible" to Variant(true))
            4 -> entry("Open Sonora")
            5 -> entry("Quit")
            else -> emptyMap()
        }
    }
    override fun GetLayout(parent: Int, depth: Int, names: List<String>) = TrayLayout(UInt32(revision),
        TrayNode(parent, about(parent), if (parent != 0 || depth == 0) emptyList() else (1..5).map { Variant(TrayNode(it, about(it), emptyList()), "(ia{sv}av)") }))
    override fun GetGroupProperties(ids: List<Int>, names: List<String>) = ids.ifEmpty { (0..5).toList() }.filter { it in 0..5 }.map { TrayAbout(it, about(it)) }
    override fun GetProperty(id: Int, name: String): Variant<*> = about(id)[name] ?: Variant("")
    override fun Event(id: Int, what: String, data: Variant<*>, time: UInt32) {
        if (what != "clicked") return
        when (id) { 1 -> actions.toggle(); 2 -> actions.next(); 4 -> actions.open(); 5 -> actions.quit() }
    }
    override fun EventGroup(events: List<TrayClick>): List<Int> { events.forEach { Event(it.id, it.what, it.data, it.time) }; return events.map { it.id }.filter { it !in 0..5 } }
    override fun AboutToShow(id: Int) = false
    override fun AboutToShowGroup(ids: List<Int>) = TrayShown(emptyList<Int>(), ids.filter { it !in 0..5 })
    override fun GetAll(name: String): Map<String, Variant<*>> = mapOf("Version" to Variant(UInt32(3)), "TextDirection" to Variant("ltr"), "Status" to Variant("normal"), "IconThemePath" to Variant(emptyArray<String>(), "as"))
    @Suppress("UNCHECKED_CAST") override fun <A> Get(name: String, property: String): A = GetAll(name)[property] as A
    override fun <A> Set(name: String, property: String, value: A) {}
}

private suspend fun linuxTray(engine: PcEngine, actions: TrayActions) {
    // A connection of its own: when it closes, the desktop takes the icon away.
    val bus: DBusConnection = DBusConnectionBuilder.forSessionBus().withShared(false).build()
    val name = "org.kde.StatusNotifierItem-${ProcessHandle.current().pid()}-1"
    try {
        val item = LinuxItem(actions)
        val menu = LinuxMenu(actions)
        bus.exportObject(ITEM, item)
        bus.exportObject(MENU, menu)
        bus.requestBusName(name)
        fun register() {
            Tray.there.value = runCatching {
                bus.getRemoteObject(WATCHER, "/StatusNotifierWatcher", TrayWatcher::class.java, false).RegisterStatusNotifierItem(name)
                // A watcher without a panel would swallow the icon.
                bus.getRemoteObject(WATCHER, "/StatusNotifierWatcher", Properties::class.java, false).Get<Boolean>(WATCHER, "IsStatusNotifierHostRegistered")
            }.getOrDefault(false)
        }
        // The panel can start after Sonora, or start again after a crash.
        bus.addSigHandler(DBus.NameOwnerChanged::class.java) { s ->
            if (s.name == WATCHER) { if (s.newOwner.isEmpty()) Tray.there.value = false else Thread.startVirtualThread { Thread.sleep(500); register(); } }
        }
        register()
        Tray.views(engine).collect { v ->
            item.view = v; menu.view = v; menu.revision++
            runCatching { bus.sendMessage(TrayItem.NewToolTip(ITEM)); bus.sendMessage(TrayMenu.LayoutUpdated(MENU, UInt32(menu.revision), 0)) }
        }
    } finally { Tray.there.value = false; runCatching { bus.disconnect() } }
}
