package app.sonora.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ImageInfo
import java.io.File
import javax.swing.JFileChooser
import kotlin.math.roundToInt

@Composable
fun Code(text: String, modifier: Modifier = Modifier) {
    val bits = remember(text) { QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 4)) }
    // Always black on white, whatever the theme, so every camera can read it.
    Canvas(modifier.background(Color.White)) {
        val s = size.minDimension / bits.width
        for (y in 0 until bits.height) for (x in 0 until bits.width) if (bits[x, y]) drawRect(Color.Black, Offset(x * s, y * s), Size(s + 0.5f, s + 0.5f))
    }
}

@Composable
fun SyncSettings() {
    val s by PcLink.state.collectAsState()
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf<PcLink.Device?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.devices) { while (true) { now = System.currentTimeMillis(); delay(20_000) } }
    Column(Modifier.padding(16.dp, 8.dp)) {
        Text("Sync with your phone", style = MaterialTheme.typography.titleMedium)
        if (s.devices.isEmpty()) Text("Keeps online playlists, liked songs and history the same on both, directly over your Wi-Fi. Music files stay on their own device.", style = MaterialTheme.typography.bodySmall)
        s.devices.forEach { d ->
            Row(Modifier.padding(vertical = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Column(Modifier.widthIn(max = 460.dp)) {
                    Text("${d.name}. Last sync: ${ago(d.lastSync, now)}.")
                    Text(if (d.online) "Connected. Changes sync by themselves while both apps are open." else "Not found. Open Sonora on it and use the same Wi-Fi.",
                        color = if (d.online) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton({ asking = d }) { Text("Unpair") }
            }
        }
        s.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.devices.isNotEmpty()) Button({ Messages.show(PcLink.syncNow()) }) { Text("Sync now") }
            val pair = { scope.launch(Dispatchers.IO) { PcLink.invite() }; Unit }
            if (s.devices.isEmpty()) Button(pair) { Text("Pair a phone") } else OutlinedButton(pair) { Text("Pair another phone") }
        }
    }
    s.invite?.let { i ->
        AlertDialog({ PcLink.endInvite() }, { TextButton({ PcLink.endInvite() }) { Text("Cancel") } }, title = { Text("Pair your phone") }, text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("On your phone, open Sonora → Settings → Sync with your PC → Scan the PC's code. Both must be on the same Wi-Fi.")
                Code(i.toString(), Modifier.padding(top = 16.dp).size(300.dp))
                Text("The code works once, for 3 minutes.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
            }
        })
    }
    asking?.let { d ->
        AlertDialog({ asking = null }, { TextButton({ PcLink.unpair(d.print); asking = null }) { Text("Unpair") } }, dismissButton = { TextButton({ asking = null }) { Text("Cancel") } },
            title = { Text("Unpair ${d.name}?") }, text = { Text("Your playlists stay on both devices, but they no longer sync.") })
    }
}

@Composable
fun DeviceSettings(vm: PlayerVm) {
    var folders by remember { mutableStateOf(LocalMusic.folders) }
    fun set(l: List<String>) { LocalMusic.folders = l; folders = LocalMusic.folders; vm.refresh() }
    val tray by Tray.on.collectAsState()
    val there by Tray.there.collectAsState()
    Toggle("Keep playing when I close the window", when {
        !tray -> "Closing the window quits Sonora."
        there -> "The X hides Sonora, and the icon beside the clock${if (windows) " (perhaps behind the small arrow)" else ""} brings it back. There you can also pause, skip and quit."
        else -> "This desktop has no place for such an icon, so closing the window quits Sonora."
    }, tray, Tray::set)
    Column(Modifier.padding(16.dp, 8.dp)) {
        Text("Music folders", style = MaterialTheme.typography.titleMedium)
        folders.forEach { f ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(f, Modifier.weight(1f, fill = false))
                IconButton({ set(folders - f) }) { Icon(Icons.Default.Close, "Remove $f") }
            }
        }
        OutlinedButton({
            val c = JFileChooser(System.getProperty("user.home")).apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY; dialogTitle = "Add a music folder" }
            if (c.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) set(folders + c.selectedFile.path)
        }) { Text("Add folder") }
    }
}

@Composable fun UpdateBanner() = VersionBanner { Versions.press { Updating.install(it) } }
@Composable fun RemoteButton(vm: PlayerVm) {}
/** This PC is what a phone casts to. */
@Composable fun CastButton(vm: PlayerVm) = IconButton({ Messages.show("Your phone can control this PC: press the same button there.", "Pair a phone") { vm.show(Tab.Settings) } }) { Icon(Icons.Default.Cast, "Cast", Modifier.size(22.dp)) }

@Composable
fun UpdateSettings() {
    val s by PcLink.state.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var engine by remember { mutableStateOf(Backup.version()) }
    Column(Modifier.padding(16.dp, 8.dp)) {
        Text("Updates", style = MaterialTheme.typography.titleMedium)
        Text("Version ${Platform.version}. Online engine: $engine. " + (s.version?.let { "Your phone can update itself to version $it from this PC." } ?: ""), style = MaterialTheme.typography.bodySmall)
        if (Updating.able) VersionButtons(false, "Look for a new version", false) { Versions.press { Updating.install(it) } }
        OutlinedButton({
            busy = true
            scope.launch {
                Messages.show(withContext(Dispatchers.IO) { try { if (Backup.update()) "Online engine updated." else "Online engine is up to date." } catch (e: Exception) { "Online engine: " + Online.explain(e) } })
                engine = Backup.version()
                busy = false
            }
        }, enabled = !busy) { Text(if (busy) "Updating…" else "Update online engine") }
    }
}

@Composable
fun Volume(vm: PlayerVm) {
    val e = vm.engine as? PcEngine ?: return
    val v by e.volume.collectAsState()
    Row(Modifier.width(170.dp).padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Filled.VolumeUp, "Volume", Modifier.padding(end = 4.dp))
        Bar(v / 100f, { e.volume((it * 100).roundToInt()) })
    }
}

@Composable
fun ListScrollbar(state: LazyListState, modifier: Modifier) = VerticalScrollbar(rememberScrollbarAdapter(state), modifier.fillMaxHeight(),
    style = androidx.compose.foundation.LocalScrollbarStyle.current.copy(unhoverColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f), hoverColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)))

@Composable
fun rememberFilePicker(pictures: Boolean = false, picked: (PickedFile) -> Unit): () -> Unit = { Files.open(pictures)?.let { f -> picked(PickedFile(f.name) { f.inputStream() }) } }

/** Asks where a file should go, and writes it there. */
@Composable
fun rememberFileSaver(done: (Boolean) -> Unit): (name: String, bytes: ByteArray) -> Unit = { name, bytes ->
    Files.save(name)?.let { f -> done(runCatching { f.writeBytes(bytes) }.isSuccess) }
}

/** The windows of the system that ask for a file. Tests answer in their place. */
object Files {
    var save: (String) -> java.io.File? = { name ->
        val c = JFileChooser(System.getProperty("user.home")).apply { dialogTitle = "Save the backup"; selectedFile = java.io.File(currentDirectory, name) }
        if (c.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) c.selectedFile else null
    }
    var open: (Boolean) -> java.io.File? = { pictures ->
        val c = JFileChooser(System.getProperty("user.home")).apply { dialogTitle = if (pictures) "Choose a picture" else "Choose a file"; if (pictures) fileFilter = javax.swing.filechooser.FileNameExtensionFilter("Pictures", "jpg", "jpeg", "png", "gif", "bmp") }
        if (c.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) c.selectedFile else null
    }
}

private const val W = 1280
private const val H = 720
private const val FPS = 30

/**
 * The picture of a video that is on right now. One picture is 3.6 MB outside of Java's own memory, and there are 30 a second.
 * Java does not see how much that is and would clean up far too late, so each one is given back when the next one comes.
 */
private class Film {
    private val info = ImageInfo.makeN32(W, H, ColorAlphaType.OPAQUE)
    private var image: org.jetbrains.skia.Image? = null
    private var closed = false
    /** Goes up with every picture. Only drawing reads it, so nothing else on the page is worked out again. */
    val number = mutableIntStateOf(0)
    @Synchronized fun put(b: ByteArray) {
        if (closed) return
        val fresh = org.jetbrains.skia.Image.makeRaster(info, b, W * 4)
        image?.close()
        image = fresh
        number.intValue++
    }
    /** What was drawn keeps its own hold on the picture, so closing ours does not hurt it. */
    @Synchronized fun draw(c: org.jetbrains.skia.Canvas, width: Float, height: Float) {
        val i = image ?: return
        val f = minOf(width / W, height / H)
        c.drawImageRect(i, org.jetbrains.skia.Rect.makeWH(W.toFloat(), H.toFloat()), org.jetbrains.skia.Rect.makeXYWH((width - W * f) / 2, (height - H * f) / 2, W * f, H * f), org.jetbrains.skia.SamplingMode.LINEAR, null, true)
    }
    @Synchronized fun close() { closed = true; image?.close(); image = null }
}

/** Shows the picture of an online song, frame by frame, in step with the sound. */
@Composable
fun VideoSurface(vm: PlayerVm, modifier: Modifier) {
    val e = vm.engine as? PcEngine ?: return
    val jump by e.jumps.collectAsState()
    val id = vm.now.key?.removePrefix("yt:") ?: return
    val screen = remember { Film() }
    DisposableEffect(Unit) { onDispose { screen.close() } }
    val begun by remember { derivedStateOf { screen.number.intValue > 0 } }
    LaunchedEffect(id, jump) {
        withContext(Dispatchers.IO) {
            try { while (isActive && !film(id, e, screen::put)) delay(500) } catch (x: kotlinx.coroutines.CancellationException) { throw x } catch (x: Exception) { Messages.show("Video: " + Online.explain(x)) }
        }
    }
    Box(modifier, Alignment.Center) {
        if (begun) androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) { screen.number.intValue; screen.draw(drawContext.canvas.nativeCanvas, size.width, size.height) } else CircularProgressIndicator()
    }
}

/** Returns true at the end of the video, false when it fell too far behind and should start again. */
private suspend fun film(id: String, e: PcEngine, show: (ByteArray) -> Unit): Boolean {
    val url = Online.video(id).url
    val from = e.position
    val p = process("ffmpeg", "-nostdin", "-v", "error", "-user_agent", Online.AGENT, "-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "10", "-ss", "%d.%03d".format(from / 1000, from % 1000), "-i", url,
        "-an", "-vf", "fps=$FPS,scale=$W:$H:force_original_aspect_ratio=decrease,pad=$W:$H:(ow-iw)/2:(oh-ih)/2", "-pix_fmt", "bgra", "-f", "rawvideo", "pipe:1").redirectError(ProcessBuilder.Redirect.DISCARD).start()
    // Closing the program is what ends a read that is waiting for the network.
    val context = kotlinx.coroutines.currentCoroutineContext()
    val guard = kotlinx.coroutines.CoroutineScope(context).launch { try { kotlinx.coroutines.awaitCancellation() } finally { p.destroyForcibly() } }
    try {
        val b = ByteArray(W * H * 4)
        var n = 0L
        while (context.isActive) {
            if (p.inputStream.readNBytes(b, 0, b.size) < b.size) return n > 0 || p.waitFor() == 0
            val at = from + n++ * 1000 / FPS
            // Ahead of the sound: wait. A paused song shows its first frame and stays there.
            if (n > 1) while (context.isActive && e.position < at) delay(5)
            val late = e.position - at
            if (late > 6000) return false
            if (late < 120 || n % 10 == 0L) show(b)
        }
        return true
    } finally { guard.cancel(); p.destroyForcibly() }
}
