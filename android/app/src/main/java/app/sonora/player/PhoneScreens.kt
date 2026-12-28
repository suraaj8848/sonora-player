package app.sonora.player

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

@Composable
fun SyncSettings() {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by PhoneLink.state.collectAsState()
    var pairing by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf<Pc?>(null) }
    // Keeps "5 minutes ago" true while the screen is open.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.lastSync) { while (true) { now = System.currentTimeMillis(); delay(20_000) } }
    val scan = rememberLauncherForActivityResult(ScanContract()) { r ->
        val text = r.contents ?: return@rememberLauncherForActivityResult
        pairing = true
        scope.launch {
            val problem = withContext(Dispatchers.IO) { PhoneLink.pair(text) }
            pairing = false
            Messages.show(problem ?: "Paired with ${PhoneLink.state.value.name}.")
        }
    }
    fun openScanner() = scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("Point at the code in Sonora on your PC").setBeepEnabled(false).setOrientationLocked(false))
    val allow = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) openScanner() else Messages.show("Without the “Nearby devices” permission the phone can't reach your PC.")
    }
    // Android 17 asks before an app may talk to other devices on the Wi-Fi.
    fun begin() { if (Build.VERSION.SDK_INT >= 37 && c.checkSelfPermission(LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) allow.launch(LOCAL_NETWORK) else openScanner() }
    Column(Modifier.padding(16.dp, 8.dp)) {
        Text("Sync with your PC", style = MaterialTheme.typography.titleMedium)
        if (!s.paired) {
            Text(s.problem ?: "Keeps online playlists, liked songs and history the same on both, directly over your Wi-Fi. Music files stay on their own device. On the PC, open Settings and press “Pair a phone”.", style = MaterialTheme.typography.bodySmall)
            Button(::begin, enabled = !pairing) { Text(if (pairing) "Pairing…" else "Scan the PC's code") }
            return@Column
        }
        s.pcs.sortedBy { it.name }.forEach { p ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${p.name}. Last sync: ${ago(p.last, now)}.", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton({ asking = p }) { Text("Unpair") }
            }
        }
        Text(when { s.problem != null -> s.problem!!; s.online && !s.busy -> "Connected with ${s.name}. Changes sync by themselves while both apps are open."; else -> "Looking for your PC…" },
            color = if (s.problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ PhoneLink.syncNow() }) { Text("Sync now") }
            OutlinedButton(::begin, enabled = !pairing) { Text(if (pairing) "Pairing…" else "Add a PC") }
        }
    }
    asking?.let { p -> AlertDialog({ asking = null }, { TextButton({ asking = null; PhoneLink.unpair(p.print) }) { Text("Unpair") } }, dismissButton = { TextButton({ asking = null }) { Text("Cancel") } },
        title = { Text("Unpair ${p.name}?") }, text = { Text("Your playlists stay on both devices, but they no longer sync.") }) }
}

/** Shown on every screen as soon as the PC has a newer version. */
@Composable
fun UpdateBanner() {
    val c = LocalContext.current
    val offer by PhoneLink.offer.collectAsState()
    val progress by Updates.progress.collectAsState()
    val o = offer ?: return VersionBanner { Updates.press(c) }
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(progress ?: "Version ${o.first} is ready", Modifier.weight(1f), MaterialTheme.colorScheme.onPrimaryContainer)
        Button({ Updates.press(c) }, enabled = progress == null) { Text("Update") }
    }
}

@Composable
fun UpdateSettings() {
    val c = LocalContext.current
    val offer by PhoneLink.offer.collectAsState()
    val progress by Updates.progress.collectAsState()
    Column(Modifier.padding(16.dp, 8.dp)) {
        Text("Updates", style = MaterialTheme.typography.titleMedium)
        Text(progress ?: "Version ${BuildConfig.VERSION_NAME}. Online engine: ${Backup.version()}. " + (offer?.let { "Version ${it.first} is ready on your PC." } ?: "New versions come from the project's page on GitHub, or from your paired PC."), style = MaterialTheme.typography.bodySmall)
        VersionButtons(progress != null, "Look for updates", offer != null) { Updates.press(c) }
    }
}

/** Shown while the PC is connected: the phone as its remote control. */
@Composable
fun RemoteButton(vm: PlayerVm) {
    val s by PhoneLink.state.collectAsState()
    var open by remember { mutableStateOf(false) }
    if (s.paired && s.online) IconButton({ open = true }) { Icon(Icons.Default.Cast, "Control ${s.name}") }
    if (open) RemoteSheet(vm, s.name) { open = false }
}

/** The same in the player, where it is always there. */
@Composable
fun CastButton(vm: PlayerVm) {
    val s by PhoneLink.state.collectAsState()
    var open by remember { mutableStateOf(false) }
    IconButton({ if (s.paired && s.online) open = true else Messages.show(if (s.paired) "“${s.name}” is not reachable. Open Sonora there, in the same Wi-Fi." else "Pair a PC in Settings first, then you can control its music here.") }) { Icon(Icons.Default.Cast, "Cast", Modifier.size(22.dp)) }
    if (open) RemoteSheet(vm, s.name) { open = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RemoteSheet(vm: PlayerVm, name: String, close: () -> Unit) {
    var o by remember { mutableStateOf<JSONObject?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var drag by remember { mutableStateOf<Float?>(null) }
    var loud by remember { mutableStateOf<Float?>(null) }
    suspend fun ask(c: JSONObject? = null) = try { o = PhoneLink.player(c); problem = null } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { problem = "“$name” does not answer. Sonora must be open on it, in the same version as here." }
    fun send(what: String, n: Long = 0) { scope.launch { ask(JSONObject().put("do", what).put("n", n)); delay(300); ask() } }
    LaunchedEffect(Unit) { while (true) { ask(); delay(1000) } }
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val p = o
        LazyColumn(horizontalAlignment = Alignment.CenterHorizontally) {
            item {
                Text("Playing on $name", style = MaterialTheme.typography.titleMedium)
                problem?.let { Text(it, Modifier.padding(24.dp, 8.dp), MaterialTheme.colorScheme.error) }
            }
            if (p != null) {
                val some = p.getString("title").isNotEmpty()
                val total = p.getLong("duration").coerceAtLeast(1)
                item {
                    Art(p.getString("art").ifEmpty { null }, 200.dp, Modifier.padding(top = 16.dp), name = p.getString("title"))
                    Row(Modifier.padding(24.dp, 16.dp, 12.dp, 0.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Line(if (some) p.getString("title") else "Nothing playing", MaterialTheme.typography.titleLarge); Line(p.getString("artist")) }
                        if (some) IconButton({ send("like") }) { Icon(if (p.getBoolean("liked")) Icons.Default.Favorite else Icons.Default.FavoriteBorder, if (p.getBoolean("liked")) "Unlike on the PC" else "Like on the PC", tint = MaterialTheme.colorScheme.primary) }
                    }
                    Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(time(drag?.let { (it * total).toLong() } ?: p.getLong("position")), style = MaterialTheme.typography.bodySmall)
                        Bar(drag ?: (p.getLong("position").toFloat() / total).coerceIn(0f, 1f), { drag = it }, Modifier.weight(1f).padding(horizontal = 8.dp), enabled = some, done = { drag?.let { send("seek", (it * total).toLong()) }; drag = null })
                        Text(time(p.getLong("duration")), style = MaterialTheme.typography.bodySmall)
                    }
                    Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                        IconButton({ send("shuffle") }) { Icon(Icons.Default.Shuffle, "Shuffle on the PC", tint = if (p.getBoolean("shuffle")) MaterialTheme.colorScheme.primary else LocalContentColor.current) }
                        IconButton({ send("previous") }) { Icon(Icons.Default.SkipPrevious, "Previous on the PC", Modifier.size(36.dp)) }
                        FilledIconButton({ send("toggle") }, Modifier.size(68.dp), enabled = some) { Icon(if (p.getBoolean("playing")) Icons.Default.Pause else Icons.Default.PlayArrow, if (p.getBoolean("playing")) "Pause the PC" else "Play on the PC", Modifier.size(36.dp)) }
                        IconButton({ send("next") }) { Icon(Icons.Default.SkipNext, "Next on the PC", Modifier.size(36.dp)) }
                        IconButton({ send("repeat") }) { Icon(if (p.getInt("repeat") == Repeat.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat, "Repeat on the PC", tint = if (p.getInt("repeat") == Repeat.OFF) LocalContentColor.current else MaterialTheme.colorScheme.primary) }
                    }
                    Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.AutoMirrored.Filled.VolumeUp, null)
                        Bar(loud ?: (p.getInt("volume") / 100f), { loud = it }, Modifier.weight(1f).padding(start = 12.dp), done = { loud?.let { send("volume", (it * 100).toLong()) }; loud = null })
                    }
                    FlowRow(Modifier.padding(16.dp, 8.dp), Arrangement.spacedBy(8.dp)) {
                        val here = vm.resolve(vm.now.queue.map { it.key }).filter { it.online }
                        if (here.isNotEmpty()) Pill(Icons.Default.Computer, "Play my queue there") {
                            val at = vm.position
                            val list = here.take(500)
                            val c = JSONObject().put("do", "play").put("songs", JSONArray(list.map { it.toJson() })).put("index", list.indexOfFirst { it.key == vm.now.key }.coerceAtLeast(0)).put("n", at)
                            if (vm.now.playing) vm.toggle()
                            scope.launch { ask(c) }
                        }
                        if (p.getString("key").startsWith("yt:")) Pill(Icons.Default.PhoneAndroid, "Play it here") {
                            val q = p.getJSONArray("queue").let { a -> List(a.length()) { a.getJSONObject(it) } }.filter { it.getString("k").startsWith("yt:") }
                            val list = q.map { x -> vm.byKey[x.getString("k")] ?: Song(x.getString("k"), x.getString("t"), x.getString("a"), "YouTube", 0, null) }
                            send("pause")
                            vm.play(list, list.indexOfFirst { it.key == p.getString("key") }.coerceAtLeast(0), at = p.getLong("position"))
                            close()
                        }
                    }
                }
                val q = p.getJSONArray("queue")
                items(q.length()) { i -> val x = q.getJSONObject(i); ListItem({ Line(x.getString("t"), color = if (i == p.getInt("index")) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Unspecified) }, Modifier.clickable { send("jump", i.toLong()) }, supportingContent = { Line(x.getString("a")) }) }
            }
        }
    }
}
