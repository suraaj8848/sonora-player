package app.sonora.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun views(n: Long): String = when {
    n < 0 -> ""
    n < 1000 -> "$n views"
    n < 1_000_000 -> "%.1fK views".format(n / 1e3)
    n < 1_000_000_000 -> "%.1fM views".format(n / 1e6)
    else -> "%.1fB views".format(n / 1e9)
}

@Composable
fun SearchBox(text: String, type: (String) -> Unit, hint: String, modifier: Modifier = Modifier, tapped: () -> Unit = {}, done: () -> Unit = {}) {
    val touches = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val act by rememberUpdatedState(tapped)
    // Focus alone means nothing: with a keyboard attached, Android gives it to the first field by itself.
    LaunchedEffect(touches) { touches.interactions.collect { if (it is androidx.compose.foundation.interaction.PressInteraction.Press) act() } }
    val c = MaterialTheme.colorScheme
    TextField(text, type, modifier.typing(), interactionSource = touches, singleLine = true, shape = androidx.compose.foundation.shape.CircleShape, placeholder = { Line(hint) }, leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = { if (text.isNotEmpty()) IconButton({ type("") }) { Icon(Icons.Default.Close, "Clear") } },
        colors = TextFieldDefaults.colors(focusedContainerColor = soft(true), unfocusedContainerColor = soft(), focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { done() }))
}

@Composable
fun SearchScreen(vm: PlayerVm) {
    val focus = LocalFocusManager.current
    fun go(text: String = vm.query, kind: String = vm.kind) { focus.clearFocus(); vm.submit(text, kind) }
    Column(Modifier.fillMaxSize()) {
        Chips { Music.KINDS.forEach { (k, label) -> Chip(vm.kind == k, { go(kind = k) }, label) } }
        if (vm.suggestions.isNotEmpty()) {
            LazyColumn { items(vm.suggestions) { s ->
                Row(Modifier.fillMaxWidth().clickable { go(s) }.padding(20.dp, 14.dp), Arrangement.spacedBy(20.dp)) { Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant); Line(s) }
            } }
            return@Column
        }
        // An emptied box shows the recent searches. The results are still there when the text comes back.
        when (val r = if (vm.query.isBlank()) Search.Idle else vm.search) {
            Search.Idle -> if (vm.searches.isNotEmpty() && vm.query.isBlank()) LazyColumn {
                item { Row(Modifier.fillMaxWidth().padding(20.dp, 8.dp, 8.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) { Text("Recent searches", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold); TextButton({ vm.forgetSearch(null) }) { Text("Clear all") } } }
                items(vm.searches, key = { it }) { s ->
                    Row(Modifier.fillMaxWidth().clickable { go(s) }.padding(start = 20.dp, end = 8.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
                        Icon(Icons.Default.History, null, tint = MaterialTheme.colorScheme.onSurfaceVariant); Box(Modifier.weight(1f)) { Line(s) }
                        IconButton({ vm.forgetSearch(s) }) { Icon(Icons.Default.Close, "Forget $s", Modifier.size(18.dp)) }
                    }
                }
            } else Message(Icons.Default.TravelExplore, "Search songs, albums, artists, playlists and podcasts, or paste a YouTube, YouTube Music or Spotify link.")
            Search.Busy -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            is Search.Failed -> Message(Icons.Default.CloudOff, r.message, "Try again", { go() })
            is Search.Spotify -> Message(Icons.Default.LibraryAdd, "Spotify link found. Its songs are matched to YouTube Music, so a few may differ. Spotify shows only the first 100 songs of a playlist. For longer ones, use Library → Import from file.",
                "Add for online playing", { vm.import(r.kind, r.id, false) }) { OutlinedButton({ vm.import(r.kind, r.id, true) }) { Text("Add and download all") } }
            is Search.Mix -> MixCard(vm, r.link)
            is Search.Found -> if (r.sheet.shelves.all { it.tiles.isEmpty() }) Message(Icons.Default.SearchOff, "Nothing found.")
                // A new search starts at the top of the list.
                else key(vm.answers) { Shelves(vm, r.sheet, vm::moreResults) }
        }
    }
}

@Composable
fun Video(vm: PlayerVm) {
    // Leaving this screen goes back to sound only, so video never uses data unseen.
    DisposableEffect(Unit) { onDispose { vm.video(false) } }
    VideoSurface(vm, Modifier.fillMaxWidth().aspectRatio(16 / 9f).background(Color.Black))
}

@Composable
fun Lyrics(vm: PlayerVm, song: Song, height: androidx.compose.ui.unit.Dp = 320.dp) {
    var lines by remember(song.key) { mutableStateOf<List<LyricLine>?>(null) }
    var error by remember(song.key) { mutableStateOf<String?>(null) }
    var pos by remember { mutableLongStateOf(0) }
    LaunchedEffect(song.key) {
        try { lines = Online.lyrics(song.title, song.artist, song.durationMs).also { l -> Downloads.background { Words.keep(song.key, l) } } } catch (e: Exception) { if (e is CancellationException) throw e; error = Online.explain(e) }
    }
    LaunchedEffect(Unit) { while (true) { pos = vm.position; delay(250) } }
    val l = lines
    Box(Modifier.fillMaxWidth().height(height), Alignment.Center) {
        when {
            error != null -> Text(error!!)
            l == null -> CircularProgressIndicator()
            l.isEmpty() -> Text("No lyrics found for this song.")
            else -> {
                val state = rememberLazyListState()
                val current = l.indexOfLast { it.at != null && it.at <= pos }
                LaunchedEffect(current) { if (current >= 0) state.animateScrollToItem((current - 1).coerceAtLeast(0)) }
                LazyColumn(Modifier.fillMaxSize(), state) {
                    itemsIndexed(l) { i, line ->
                        Text(line.text.ifEmpty { "♪" }, Modifier.fillMaxWidth().clickable(enabled = line.at != null) { vm.seek(line.at!!) }.padding(if (classic) 24.dp else 28.dp, if (classic) 8.dp else 9.dp),
                            style = if (classic) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall, fontWeight = if (i == current || !classic) FontWeight.Bold else FontWeight.Normal,
                            color = if (classic) (if (i == current) MaterialTheme.colorScheme.primary else LocalContentColor.current.copy(alpha = 0.6f)) else androidx.compose.animation.animateColorAsState(LocalContentColor.current.copy(alpha = if (i == current || current < 0) 1f else 0.45f)).value)
                    }
                }
            }
        }
    }
}

@Composable
fun OnlineSettings(vm: PlayerVm) {
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf<Boolean?>(null) }
    var key by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var mobile by remember { mutableIntStateOf(Prefs.quality(true)) }
    var wifi by remember { mutableIntStateOf(Prefs.quality(false)) }
    var only by remember { mutableStateOf(Prefs.wifiOnly()) }
    LaunchedEffect(Unit) { saved = withContext(Dispatchers.IO) { Secrets.load("yt") != null } }
    Panel { Column(Modifier.padding(16.dp, 8.dp)) {
        Text("YouTube API key", style = MaterialTheme.typography.titleMedium)
        Text(if (saved == true) "A key is saved, ${Platform.keyStorage}." else "Optional. Adds views and channel pictures to song results, and a backup search.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(key, { key = it.trim() }, Modifier.fillMaxWidth().typing(), singleLine = true, label = { Text("Paste key") }, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done, keyboardType = androidx.compose.ui.text.input.KeyboardType.Password))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({
                checking = true
                scope.launch {
                    val problem = Online.checkKey(key)
                    if (problem == null) { withContext(Dispatchers.IO) { Secrets.save(key.trim(), "yt") }; key = ""; saved = true }
                    Messages.show(problem ?: "Key saved. It works.")
                    checking = false
                }
            }, enabled = key.isNotBlank() && !checking) { Text(if (checking) "Checking…" else "Check and save") }
            if (saved == true) TextButton({ scope.launch { withContext(Dispatchers.IO) { Secrets.save("", "yt") }; saved = false } }) { Text("Remove key") }
        }
    } }
    Panel {
    val names = listOf("Data saver", "Normal", "High")
    if (Platform.mobile) Section("Sound quality on mobile data") { names.forEachIndexed { i, n -> Chip(mobile == i, { mobile = i; Prefs.setQuality(true, i) }, n) } }
    Section(if (Platform.mobile) "Sound quality on Wi-Fi" else "Sound quality") { names.forEachIndexed { i, n -> Chip(wifi == i, { wifi = i; Prefs.setQuality(false, i) }, n) } }
    if (Platform.mobile) {
        Toggle("Download only on Wi-Fi", null, only) { only = it; Prefs.setWifiOnly(it); Platform.startDownloads() }
        var inside by remember { mutableStateOf(Prefs.inside()) }
        Toggle("Keep downloads inside the app only", "They disappear when you uninstall Sonora. Other music players can't see these songs, and “Clear data” in Android's settings deletes them too.", inside) { inside = it; Prefs.setInside(it); Downloads.moveAll() }
    }
    MixSetting()
    var wiping by remember { mutableStateOf(false) }
    OutlinedButton({ wiping = true }, Modifier.padding(16.dp, 8.dp)) { Icon(Icons.Default.DeleteOutline, null, Modifier.padding(end = 8.dp)); Text("Delete all downloads") }
    if (wiping) AlertDialog({ wiping = false }, { TextButton({ Downloads.removeAll(); wiping = false; Messages.show("All downloads deleted.") }) { Text("Delete all") } }, dismissButton = { TextButton({ wiping = false }) { Text("Cancel") } },
        title = { Text("Delete all downloads?") }, text = { Text("Every song Sonora downloaded is deleted from this ${Platform.device}. Your playlists stay and play online. Your own music files are not touched.") })
    }
}

/** "just now", "5 minutes ago" or a date. */
fun ago(t: Long, now: Long = System.currentTimeMillis()): String {
    val m = (now - t) / 60_000
    return when {
        t == 0L -> "never"
        m < 1 -> "just now"
        m < 60 -> if (m == 1L) "1 minute ago" else "$m minutes ago"
        m < 1440 -> (m / 60).let { if (it == 1L) "1 hour ago" else "$it hours ago" }
        else -> java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(t))
    }
}
