package app.sonora.player

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.Comment
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** 1234567 as "1.2M". */
fun short(n: Long): String = when {
    n < 1000 -> "$n"
    n < 9_950 -> "%.1fK".format(n / 1e3)
    n < 999_500 -> "%.0fK".format(n / 1e3)
    n < 9_950_000 -> "%.1fM".format(n / 1e6)
    n < 999_500_000 -> "%.0fM".format(n / 1e6)
    else -> "%.1fB".format(n / 1e9)
}

/** The room at both sides of the player. Everything in it begins at the same line. */
val EDGE get() = if (Platform.mobile) 16.dp else 24.dp

/** What is known about the song that is on, and nothing about the one before. Null while YouTube is being asked. */
@Composable
fun rememberAbout(song: Song?): Online.About? {
    var about by remember(song?.key) { mutableStateOf<Online.About?>(null) }
    LaunchedEffect(song?.key) { if (song?.online == true) { kotlinx.coroutines.delay(400); about = Online.about(song.key.removePrefix("yt:")) ?: Online.About(-1, -1, -1) } }
    return about
}

/** How far the download of a song is, in words. */
class Loading(val icon: ImageVector, val text: String, val name: String, val free: Boolean)
@Composable
fun rememberLoading(vm: PlayerVm, s: Song): Loading {
    val d = vm.downloads[s.key]
    return when {
        !s.online || d?.state == Download.DONE -> Loading(Icons.Outlined.DownloadDone, "Downloaded", "Already downloaded", false)
        d?.state == Download.QUEUED -> Loading(Icons.Outlined.Downloading, if (d.progress > 0) "${d.progress}%" else "Waiting", "Downloading", false)
        d?.state == Download.FAILED -> Loading(Icons.Outlined.Refresh, "Try again", "Download again", true)
        else -> Loading(Icons.Outlined.Download, "Download", "Download", true)
    }
}

/** Download as a single button, for the bar at the bottom. Grey and without effect once the song is there. */
@Composable
fun DownloadButton(vm: PlayerVm, s: Song) {
    val l = rememberLoading(vm, s)
    IconButton({ vm.download(listOf(s)) }, enabled = l.free) { Icon(l.icon, l.name) }
}

/** The heart puts a song into Liked songs. The message that follows leads to the other playlists. */
@Composable
fun Heart(vm: PlayerVm, s: Song, modifier: Modifier = Modifier) { val on = s.key in vm.liked
    IconButton({ vm.like(s) }, modifier) { Icon(if (on) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder, if (on) "Take out of Liked songs" else "Put into Liked songs", tint = if (on && classic) MaterialTheme.colorScheme.primary else LocalContentColor.current) } }

/** The line above the cover: close, sound or video, cast, and everything else. `over` is for when it lies on the cover. */
@Composable
fun PlayerTop(vm: PlayerVm, song: Song?, modifier: Modifier = Modifier, over: Boolean = false, close: (() -> Unit)?) {
    var menu by remember(song?.key) { mutableStateOf(false) }
    val video = vm.now.video; val c = MaterialTheme.colorScheme
    val back = if (over) Color.Black.copy(alpha = 0.6f) else Color.Transparent; val ink = if (over) Color.White else LocalContentColor.current
    CompositionLocalProvider(LocalContentColor provides ink) { Box(modifier.fillMaxWidth().padding(EDGE - 12.dp, 4.dp), Alignment.Center) {
        if (close != null) IconButton(close, Modifier.align(Alignment.CenterStart).background(back, CircleShape)) { Icon(Icons.Default.KeyboardArrowDown, "Close the player", Modifier.size(30.dp)) }
        Row(Modifier.clip(CircleShape).background(if (over) back else soft()).padding(2.dp)) {
            @Composable fun half(icon: ImageVector, name: String, on: Boolean, free: Boolean, act: () -> Unit) = Box(Modifier.clip(CircleShape).background(if (on) ink.copy(alpha = 0.25f) else Color.Transparent)
                .clickable(free, onClick = act).semantics(true) { contentDescription = name; role = Role.Tab; selected = on }.size(42.dp, 30.dp), Alignment.Center) { Icon(icon, null, Modifier.size(18.dp).alpha(if (free) 1f else 0.4f)) }
            half(Icons.Outlined.Headphones, "Sound only", !video, true) { vm.video(false) }
            half(Icons.Filled.SmartDisplay, "Video", video, song?.online == true) { vm.video(!video) }
        }
        Row(Modifier.align(Alignment.CenterEnd).background(back, CircleShape)) {
            CastButton(vm)
            if (song != null) IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "More options") }
        }
    } }
    if (menu && song != null) SongMenu(vm, song, null) { menu = false }
}

/** One half of a pill, or all of it. */
@Composable
private fun Part(icon: ImageVector, text: String?, name: String, free: Boolean = true, start: Int = 13, end: Int = 13, turned: Boolean = false, click: () -> Unit) =
    Row(Modifier.clickable(free, onClick = click).semantics(true) { contentDescription = name; role = Role.Button }.alpha(if (free) 1f else 0.45f).height(34.dp).padding(start = start.dp, end = end.dp), Arrangement.spacedBy(7.dp), Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(19.dp).graphicsLayer { if (turned) scaleX = -1f })
        if (text != null) Text(text, maxLines = 1, softWrap = false, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }

@Composable
private fun Pill(on: Boolean = false, content: @Composable RowScope.() -> Unit) { val c = MaterialTheme.colorScheme
    Surface(shape = CircleShape, color = if (on) c.onSurface else soft(), contentColor = if (on) c.surface else c.onSurface) { Row(verticalAlignment = Alignment.CenterVertically, content = content) } }

/** With a mouse there is nothing to swipe with: the wheel moves the row while it can move, and it can be pulled. */
@Composable
private fun Modifier.pulled(state: ScrollState): Modifier = if (Platform.mobile) this else { val scope = rememberCoroutineScope()
    draggable(rememberDraggableState { state.dispatchRawDelta(-it) }, Orientation.Horizontal).pointerInput(state) { awaitPointerEventScope { while (true) {
        val e = awaitPointerEvent(PointerEventPass.Initial); if (e.type != PointerEventType.Scroll) continue
        val d = e.changes.first().scrollDelta
        if (d.x == 0f && d.y != 0f && !e.keyboardModifiers.isShiftPressed && !e.keyboardModifiers.isCtrlPressed && (if (d.y > 0) state.canScrollForward else state.canScrollBackward)) { e.changes.forEach { it.consume() }; scope.launch { state.scrollBy(d.y * 48.dp.toPx()) } }
    } } } }

/** Everything that can be done with the song that is on, as in YouTube Music: one row that runs out of the picture and can be moved sideways. */
@Composable
fun Actions(vm: PlayerVm, song: Song?, about: Online.About?, lyrics: Boolean, modifier: Modifier = Modifier, show: (Boolean) -> Unit) {
    song ?: return
    val video = vm.now.video
    val state = rememberScrollState()
    val web = androidx.compose.ui.platform.LocalUriHandler.current
    var talk by remember(song.key) { mutableStateOf(false) }
    LaunchedEffect(song.key) { state.scrollTo(0) }
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides androidx.compose.ui.unit.Dp.Unspecified) {
        Row(modifier.fillMaxWidth().pulled(state).horizontalScroll(state).padding(horizontal = EDGE), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Pill {
                val on = song.key in vm.liked; val off = song.key in vm.disliked
                Part(if (on) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp, about?.likes?.takeIf { it >= 0 }?.let(::short), if (on) "Unlike" else "Like", end = 11) { vm.like(song) }
                Box(Modifier.size(1.dp, 20.dp).background(LocalContentColor.current.copy(alpha = 0.2f)))
                Part(if (off) Icons.Filled.ThumbDown else Icons.Outlined.ThumbDown, about?.dislikes?.takeIf { it >= 0 }?.let(::short), if (off) "Remove dislike" else "Dislike", start = 11) { vm.dislike(song) }
            }
            if (song.online) {
                // Gone when YouTube names no number: then there are none to read, or they are turned off.
                if (about == null || about.comments > 0) Pill { Part(Icons.AutoMirrored.Outlined.Comment, about?.comments?.let(::short), "Comments") { talk = true } }
                Pill { Part(Icons.AutoMirrored.Outlined.Reply, "Share", "Share", turned = true) { if (Platform.canShare) Platform.share(song.link) else if (Platform.copy(song.link)) Messages.show("Link copied.") } }
            }
            val l = rememberLoading(vm, song)
            Pill { Part(l.icon, l.text, l.name, l.free) { vm.download(listOf(song)) } }
            Pill { Part(Icons.AutoMirrored.Outlined.PlaylistAdd, "Save", "Save to a playlist") { vm.saving = song } }
            Pill(lyrics && !video) { Part(Icons.Outlined.FormatQuote, "Lyrics", "Lyrics") { vm.video(false); show(!lyrics || video) } }
            if (song.online) {
                Pill { Part(Icons.Outlined.Sensors, "Mix", "Start radio") { vm.radio(song) } }
                Pill { Part(Icons.Outlined.Forum, "Live chat", "Live chat", about?.live == true) { web.openUri("https://www.youtube.com/live_chat?is_popout=1&v=" + song.id) } }
            }
        }
    }
    if (talk) Comments(song, about) { talk = false }
}

/** Where a song is kept. Every tap counts at once, and several lists can be ticked in one go. */
@Composable
fun SaveSheet(vm: PlayerVm, s: Song, close: () -> Unit) {
    var naming by remember { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    @Composable fun row(name: String, sub: String, on: Boolean, front: @Composable () -> Unit, act: () -> Unit) =
        Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox) { act() }.padding(20.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)).background(c.onSurface.copy(alpha = 0.1f)), Alignment.Center) { front() }
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) { Line(name); Line(sub, MaterialTheme.typography.bodySmall, c.onSurfaceVariant) }
            Icon(if (on) Icons.Filled.CheckCircle else Icons.Outlined.Circle, null, tint = if (on) c.primary else c.onSurfaceVariant)
        }
    BackPress(true, close)
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("Save to", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold); Line(s.title, MaterialTheme.typography.bodyMedium, c.onSurfaceVariant) }
            Button(close, colors = ButtonDefaults.buttonColors(c.onSurface, c.surface)) { Text("Done") }
        }
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item { Row(Modifier.fillMaxWidth().clickable { naming = true }.padding(20.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)).background(c.onSurface.copy(alpha = 0.1f)), Alignment.Center) { Icon(Icons.Default.Add, null) }; Text("New playlist", Modifier.padding(horizontal = 14.dp)) } }
            item { val on = s.key in vm.liked; row("Liked songs", songs(vm.liked.size), on, { Icon(Icons.Filled.ThumbUp, null) }) { vm.like(listOf(s), !on, quiet = true) } }
            items(vm.playlists, key = { it.id }) { p -> val on = s.key in p.keys
                row(p.name, songs(p.keys.size), on, { val art = p.art ?: p.keys.firstNotNullOfOrNull { vm.byKey[it]?.art }; if (art != null) Art(art, 48.dp) else Icon(Icons.AutoMirrored.Filled.QueueMusic, null) }) { if (on) vm.removeFrom(p, listOf(s), quiet = true) else vm.addTo(p, listOf(s), quiet = true) } }
        }
    }
    if (naming) NameDialog("New playlist", "", { naming = false }) { vm.createPlaylist(it, listOf(s)); close() }
}

@Composable
private fun Comments(song: Song, about: Online.About?, close: () -> Unit) {
    var list by remember { mutableStateOf<List<Online.Comment>?>(null) }
    var word by remember { mutableStateOf("") }
    var again by remember { mutableIntStateOf(0) }
    LaunchedEffect(again) {
        word = ""; list = null
        try { list = Online.comments(song.key.removePrefix("yt:")); if (list == null) word = "Comments are turned off for this song." else if (list!!.isEmpty()) word = "No comments yet." }
        catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; word = Online.explain(e) }
    }
    val c = MaterialTheme.colorScheme
    BackPress(true, close)
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text("Comments" + (about?.comments?.takeIf { it > 0 }?.let { " • " + short(it) } ?: ""), Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Line(song.title, MaterialTheme.typography.bodyMedium, c.onSurfaceVariant, Modifier.padding(20.dp, 2.dp, 20.dp, 10.dp))
        val all = list.orEmpty()
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(0.8f), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (all.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(32.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                    if (word.isEmpty()) CircularProgressIndicator() else { Text(word); if (list == null && "turned off" !in word) OutlinedButton({ again++ }) { Text("Try again") } }
                }
            }
            items(all) { k ->
                Row(Modifier.fillMaxWidth().padding(20.dp, 10.dp)) {
                    Art(k.picture, 36.dp, round = true, name = k.name)
                    Column(Modifier.weight(1f).padding(start = 14.dp), Arrangement.spacedBy(3.dp)) {
                        Line(listOf(k.name, k.at).filter { it.isNotBlank() }.joinToString(" • "), MaterialTheme.typography.labelMedium, c.onSurfaceVariant)
                        Text(k.text, style = MaterialTheme.typography.bodyMedium)
                        if (k.likes > 0) Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.ThumbUp, "Likes", Modifier.padding(end = 6.dp).size(13.dp), c.onSurfaceVariant); Text(short(k.likes), color = c.onSurfaceVariant, style = MaterialTheme.typography.labelMedium) }
                    }
                }
            }
        }
    }
}
