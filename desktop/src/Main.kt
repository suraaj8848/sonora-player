@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
package app.sonora.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import java.awt.Dimension
import java.io.File
import java.io.RandomAccessFile
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import kotlin.system.exitProcess

private const val QUIT = "--quit"

/** A second start brings the running app to the front, and hands over a link if it was given one. */
private object Single {
    private val address get() = UnixDomainSocketAddress.of(File(Platform.data, "app.sock").toPath())
    private var lock: java.nio.channels.FileLock? = null

    fun first(link: String?, wake: (String?) -> Unit): Boolean {
        lock = RandomAccessFile(File(Platform.data, "app.lock"), "rw").channel.tryLock()
        if (lock == null) {
            Windows.letOthersInFront()
            runCatching { SocketChannel.open(address).use { Channels.newOutputStream(it).write(link.orEmpty().toByteArray()) } }
            return false
        }
        File(Platform.data, "app.sock").delete()
        val s = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(address)
        Thread.startVirtualThread { while (true) runCatching { s.accept().use { c -> wake(Channels.newInputStream(c).readNBytes(2000).toString(Charsets.UTF_8).ifBlank { null }) } } }
        return true
    }
}

/** Limits for strangers on the network who connect and then say nothing. */
private fun harden() {
    // M_ARENA_MAX: glibc otherwise keeps a separate pool of memory for every thread.
    if (!windows) runCatching { com.sun.jna.Function.getFunction("c", "mallopt").invokeInt(arrayOf<Any>(-8, 2)) }
    System.setProperty("sun.net.httpserver.maxReqTime", "30")
    System.setProperty("sun.net.httpserver.maxConnections", "200")
    System.setProperty("sun.net.httpserver.idleInterval", "30")
}

/**
 * On Linux the graphics driver tidies up when a program ends, and waits for the screen connection while doing so. A thread
 * that Java has already stopped may hold it, and then Sonora would stay behind without a window and could not be opened again.
 * So after saving, also when the system asks it to end, it leaves without that tidying; the system frees everything anyway.
 */
private fun leaveSafely(engine: PcEngine) {
    if (!windows) Runtime.getRuntime().addShutdownHook(Thread {
        runCatching { engine.save() }
        com.sun.jna.Function.getFunction("c", "_exit").invokeVoid(arrayOf<Any>(0))
    })
}

fun startApp(): PcEngine {
    Eq.init()
    Online.init()
    PcLink.init()
    val engine = PcEngine()
    PcLink.player = engine
    Jobs.resume()
    return engine
}

fun main(args: Array<String>) {
    harden()
    if (windows) runCatching { Native; WinMedia.name(); javax.swing.UIManager.setLookAndFeel(javax.swing.UIManager.getSystemLookAndFeelClassName()) }
    var link by mutableStateOf(args.firstOrNull { it.startsWith("http") })
    var wake by mutableStateOf(0)
    var shown by mutableStateOf(true)
    var over by mutableStateOf(false)
    fun open() { shown = true; wake++ }
    // The setup of a new version closes Sonora this way, because the X may only hide it.
    val leave = "--quit" in args
    if (!Single.first(if (leave) QUIT else link) { l -> if (l == QUIT) over = true else { if (l != null) link = l; open() } } || leave) exitProcess(0)
    // The database unpacks a part of itself at every start. In a place of its own the one from before can go; nobody else uses it.
    File(Platform.cache, "run").let { it.deleteRecursively(); it.mkdirs(); System.setProperty("org.sqlite.tmpdir", it.path) }
    // Whoever asks first for this gives the window its name in the taskbar, so it must be here and not in some other thread.
    java.awt.Toolkit.getDefaultToolkit()
    val engine = startApp()
    Updating.quit = { over = true }
    Updating.clean()
    leaveSafely(engine)
    val vm = PlayerVm(MainScope(), engine)
    if (!windows) Mpris.start(engine, ::open)
    Tray.start(engine, TrayActions(::open, { engine.toggle() }, { engine.next() }, { over = true }))
    val icon = Thread.currentThread().contextClassLoader.getResourceAsStream("icon.png")?.use { BitmapPainter(loadImageBitmap(it)) }
    val back = mutableListOf<Way>()
    application(exitProcessOnExit = false) {
        // Small or enlarged screens have less room than the usual size, and part of it belongs to the taskbar.
        val room = remember { runCatching { java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }.getOrNull()?.takeIf { it.width > 300 && it.height > 300 } ?: java.awt.Rectangle(0, 0, 1180, 760) }
        val size = Dimension(minOf(1180, room.width), minOf(760, room.height))
        val window = rememberWindowState(size = DpSize(size.width.dp, size.height.dp),
            position = if (windows) androidx.compose.ui.window.WindowPosition((room.x + (room.width - size.width) / 2).dp, (room.y + (room.height - size.height) / 2).dp) else androidx.compose.ui.window.WindowPosition.PlatformDefault)
        LaunchedEffect(over) { if (over) exitApplication() }
        // Only the X hides the window, and only while there is an icon to bring it back.
        val close = { if (Tray.keeps) { shown = false; Tray.hidden() } else exitApplication() }
        Window(close, window, visible = shown, decoration = if (windows) androidx.compose.ui.window.WindowDecoration.SystemDefault else androidx.compose.ui.window.WindowDecoration.Undecorated(0.dp), title = vm.now.item?.let { "${it.title} • ${it.artist}" } ?: "Sonora", icon = icon, onPreviewKeyEvent = Zoom::key, onKeyEvent = { e ->
            if (e.type != KeyEventType.KeyDown) return@Window false
            // Windows already sends these to its media controls, and pressing pause twice changes nothing.
            if (windows && (e.key == Key.MediaPlayPause || e.key == Key.MediaNext || e.key == Key.MediaPrevious)) return@Window false
            when {
                e.key == Key.Spacebar && !Typing.on || e.key == Key.MediaPlayPause -> vm.toggle()
                e.key == Key.MediaNext || e.isCtrlPressed && e.key == Key.DirectionRight -> vm.next()
                e.key == Key.MediaPrevious || e.isCtrlPressed && e.key == Key.DirectionLeft -> vm.previous()
                e.isCtrlPressed && e.key == Key.DirectionUp -> engine.volume(engine.volume.value + 5)
                e.isCtrlPressed && e.key == Key.DirectionDown -> engine.volume(engine.volume.value - 5)
                e.key == Key.Escape && lens.reset() -> {}
                e.key == Key.Escape -> back.lastOrNull { it.on }?.back?.invoke() ?: return@Window false
                else -> return@Window false
            }
            true
        }) {
            remember { this.window.minimumSize = Dimension(minOf(420, room.width), minOf(560, room.height)) }
            remember { Bar.start(this.window, close) }
            LaunchedEffect(Unit) { Sideways.listen(this@Window.window) }
            // On Windows `win.rs` catches the pinch.
            LaunchedEffect(Unit) { if (windows) runCatching { WinMedia.begin(engine, this@Window.window) } else Pinch.listen(this@Window.window, act = lens::pinch) }
            LaunchedEffect(Unit) {
                // Playing in the background needs far less memory than browsing did.
                val focused = kotlinx.coroutines.flow.callbackFlow {
                    val l = object : java.awt.event.WindowFocusListener { override fun windowGainedFocus(e: java.awt.event.WindowEvent) { trySend(true) }; override fun windowLostFocus(e: java.awt.event.WindowEvent) { trySend(false) } }
                    this@Window.window.addWindowFocusListener(l); awaitClose { this@Window.window.removeWindowFocusListener(l) }
                }
                focused.collectLatest { if (!it) { delay(20_000); coil3.SingletonImageLoader.get(coil3.PlatformContext.INSTANCE).memoryCache?.clear(); System.gc() } }
            }
            LaunchedEffect(wake) { if (wake > 0) { window.isMinimized = false; this@Window.window.toFront(); this@Window.window.requestFocus() } }
            CompositionLocalProvider(LocalBack provides back) { AppTheme(vm.accent, vm.mode, vm.style) { NativeFrame(this@Window.window); Framed { LeavesFields { Zoomed(Bar.HEIGHT.dp) { Root(vm, Access(true, {}, {}), link) { link = null } } } } } }
        }
    }
    Tray.end()
    engine.close()
    exitProcess(0)
}
