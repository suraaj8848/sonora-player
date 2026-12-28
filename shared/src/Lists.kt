package app.sonora.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Rows that are dragged by a handle. `order` holds the keys of the rows as they are shown right now. */
class Reorder(private val list: LazyListState, keys: List<Any>, private val drop: (List<Any>) -> Unit) {
    var order by mutableStateOf(keys); private set
    var held by mutableStateOf<Any?>(null); private set
    var shift by mutableFloatStateOf(0f); private set
    private var measured: Any? = null

    fun grab(key: Any) { held = key; shift = 0f }
    fun drag(dy: Float) {
        shift += dy
        val info = list.layoutInfo
        // The rows have not moved to their new places yet.
        if (info === measured) return
        val me = info.visibleItemsInfo.find { it.key == held } ?: return
        val middle = me.offset + shift + me.size / 2f
        val over = info.visibleItemsInfo.find { it.key != held && it.key in order && middle >= it.offset && middle < it.offset + it.size } ?: return
        val from = order.indexOf(held!!)
        val to = order.indexOf(over.key)
        if (from < 0) return
        order = order.toMutableList().apply { add(to, removeAt(from)) }
        shift += me.offset - if (to > from) over.offset + over.size - me.size else over.offset
        measured = info
        // Otherwise the list would follow the row it used to start with.
        list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
    }
    fun end() { if (held != null) { held = null; shift = 0f; drop(order) } }

    /** How far to scroll while a row is held at the edge of the screen. */
    fun edge(): Float {
        val info = list.layoutInfo
        val me = info.visibleItemsInfo.find { it.key == held } ?: return 0f
        val top = me.offset + shift
        return if (top < info.viewportStartOffset + 24) -14f else if (top + me.size > info.viewportEndOffset - 24) 14f else 0f
    }
}

@Composable
fun rememberReorder(list: LazyListState, keys: List<Any>, drop: (List<Any>) -> Unit): Reorder {
    val now by rememberUpdatedState(drop)
    val r = remember(keys) { Reorder(list, keys) { now(it) } }
    LaunchedEffect(r, r.held) { while (r.held != null) { val by = r.edge(); if (by != 0f) r.drag(list.scrollBy(by)); delay(16) } }
    return r
}

fun Modifier.dragged(r: Reorder, key: Any) = zIndex(if (r.held == key) 1f else 0f).graphicsLayer { if (r.held == key) { translationY = r.shift; shadowElevation = 12f } }

@Composable
fun Handle(r: Reorder, key: Any, title: String) = Icon(Icons.Default.DragHandle, "Drag $title", Modifier.pointerInput(r, key) {
    detectDragGestures({ r.grab(key) }, { r.end() }, { r.end() }) { change, by -> change.consume(); r.drag(by.y) }
}.padding(12.dp).size(24.dp), MaterialTheme.colorScheme.onSurfaceVariant)

/** Swiping to the right does `right`, to the left `left`. Only fingers swipe, so the PC shows the content as it is. */
@Composable
fun Swipe(icon: ImageVector, right: () -> Unit, left: (() -> Unit)? = null, leftIcon: ImageVector = icon, content: @Composable () -> Unit) {
    if (!Platform.mobile) return content()
    val x = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val far = with(LocalDensity.current) { 88.dp.toPx() }
    val c = MaterialTheme.colorScheme
    Box(Modifier.background(if (x.value == 0f) Color.Transparent else c.primaryContainer).draggable(rememberDraggableState { d -> scope.launch { x.snapTo((x.value + d).coerceIn(if (left == null) 0f else -far * 1.5f, far * 1.5f)) } }, Orientation.Horizontal,
        onDragStopped = { val at = x.value; if (at >= far) right() else if (at <= -far) left?.invoke(); x.animateTo(0f) })) {
        if (x.value != 0f) Icon(if (x.value > 0) icon else leftIcon, null, Modifier.align(if (x.value > 0) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = 28.dp), c.onPrimaryContainer.copy(alpha = (abs(x.value) / far).coerceIn(0f, 1f)))
        Box(Modifier.offset { IntOffset(x.value.roundToInt(), 0) }.background(if (x.value == 0f) Color.Transparent else c.surface)) { content() }
    }
}

// ---- Searching and sorting inside a list

val SORTS = listOf("My order", "Newest first", "Title", "Artist", "Length")

/** What is on this device has no order of its own, so it begins with the title. */
val DOWNLOAD_SORTS = listOf("Title", "Newest first", "Oldest first", "Artist", "Album", "Length")
fun sortDownloads(list: List<Song>, how: Int, added: Map<String, Long>): List<Song> {
    val az = String.CASE_INSENSITIVE_ORDER
    val byTitle = compareBy<Song, String>(az) { it.title }
    return list.sortedWith(when (how) {
        1 -> compareByDescending<Song> { added[it.key] ?: 0L }.then(byTitle)
        // Songs without a date come last either way.
        2 -> compareBy<Song> { added[it.key]?.takeIf { t -> t > 0 } ?: Long.MAX_VALUE }.then(byTitle)
        3 -> compareBy<Song, String>(az) { it.artist }.then(byTitle)
        4 -> compareBy<Song, String>(az) { it.album }.then(byTitle)
        5 -> compareBy<Song> { it.durationMs }.then(byTitle)
        else -> byTitle
    })
}
val GROUP_SORTS = listOf("Name", "Most songs", "Newest first")
fun sortGroups(groups: Map<String, List<Song>>, how: Int, added: Map<String, Long>): List<Pair<String, List<Song>>> {
    val named = groups.toSortedMap(String.CASE_INSENSITIVE_ORDER).toList()
    return when (how) {
        1 -> named.sortedByDescending { it.second.size }
        2 -> named.sortedByDescending { (_, songs) -> songs.maxOf { added[it.key] ?: 0L } }
        else -> named
    }
}

class Finder(private val vm: PlayerVm, private val id: String) {
    var text by mutableStateOf("")
    var open by mutableStateOf(false)
    var how by mutableIntStateOf(vm.sorting(id)); private set
    fun sort(n: Int) { how = n; vm.sort(id, n) }
    /** Only the user's own order can be changed by dragging. */
    val own get() = how == 0 && text.isBlank()
    fun apply(list: List<Song>): List<Song> {
        val q = text.trim()
        val found = if (q.isEmpty()) list else list.filter { it.title.contains(q, true) || it.artist.contains(q, true) || it.album.contains(q, true) }
        return when (how) {
            1 -> found.reversed()
            2 -> found.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
            3 -> found.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.artist })
            4 -> found.sortedBy { it.durationMs }
            else -> found
        }
    }
}

@Composable
fun rememberFinder(vm: PlayerVm, id: String) = remember(id) { Finder(vm, id) }

@Composable
fun SortButton(names: List<String>, now: Int, pick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)) { Icon(Icons.AutoMirrored.Filled.Sort, "Sort", Modifier.padding(end = 6.dp).size(18.dp)); Text(names[now]) }
        DropdownMenu(open, { open = false }) { names.forEachIndexed { i, n -> DropdownMenuItem({ Text(n) }, { open = false; pick(i) }, trailingIcon = { if (i == now) Icon(Icons.Default.Check, null) }) } }
    }
}

@Composable
fun Tools(f: Finder) {
    if (f.open) SearchBox(f.text, { f.text = it }, "Find in this list", Modifier.fillMaxWidth().padding(16.dp, 4.dp))
    Row(Modifier.padding(start = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        SortButton(SORTS, f.how, f::sort)
        Spacer(Modifier.weight(1f))
        IconButton({ f.open = !f.open; f.text = "" }) { Icon(if (f.open) Icons.Default.SearchOff else Icons.Default.Search, if (f.open) "Close search in this list" else "Find in this list") }
    }
}

// ---- Song rows

/** What a mouse is expected to do: the right button opens the menu, Ctrl and a click selects. */
@Composable
private fun Modifier.mouse(menu: () -> Unit, pick: () -> Unit): Modifier {
    if (Platform.mobile) return this
    val open by rememberUpdatedState(menu)
    val select by rememberUpdatedState(pick)
    return pointerInput(Unit) {
        awaitPointerEventScope {
            // The menu opens on letting go. Opened on pressing, it would take the letting go for a click on its first entry.
            var right = false
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                val act = when (e.type) {
                    PointerEventType.Press -> { right = e.buttons.isSecondaryPressed; if (!right && e.keyboardModifiers.isCtrlPressed) select else if (right) null else continue }
                    PointerEventType.Release -> if (right) { right = false; open } else continue
                    else -> continue
                }
                e.changes.forEach { it.consume() }
                act?.invoke()
            }
        }
    }
}

/** Clicking plays the song, or ticks it while others are ticked. A long press ticks it, and a mouse has its own ways. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.song(vm: PlayerVm, s: Song, menu: () -> Unit, play: () -> Unit): Modifier =
    background(if (s.key in vm.picked) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else Color.Transparent)
        .mouse(menu) { vm.pick(s) }.combinedClickable(onLongClick = { vm.pick(s) }) { if (vm.picked.isNotEmpty()) vm.pick(s) else play() }

/** On a card, a long press and the right button open the menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.card(menu: (() -> Unit)?, click: () -> Unit, shape: androidx.compose.ui.graphics.Shape): Modifier {
    val touch = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val down by touch.collectIsPressedAsState()
    val size by animateFloatAsState(if (down && !classic) 0.97f else 1f)
    val m = graphicsLayer { scaleX = size; scaleY = size }.clip(shape)
    return if (menu == null) m.clickable(touch, LocalIndication.current, onClick = click) else m.mouse(menu, click).combinedClickable(touch, LocalIndication.current, onLongClick = menu, onClick = click)
}

/** The picture of a song, or a tick while it is selected. */
@Composable
fun Ticked(on: Boolean, size: Dp, art: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    if (on) Box(Modifier.size(size).clip(CircleShape).background(c.primary), Alignment.Center) { Icon(Icons.Default.Check, "Selected", tint = c.onPrimary) } else art()
}

@Composable
fun SongRow(vm: PlayerVm, s: Song, menu: () -> Unit, modifier: Modifier = Modifier, end: @Composable () -> Unit = {}, play: () -> Unit) {
    val on = vm.now.key == s.key
    val picking = vm.picked.isNotEmpty()
    val picked = s.key in vm.picked
    val c = MaterialTheme.colorScheme
    Swipe(Icons.Default.AddToQueue, { vm.enqueue(s) }) {
        Row(modifier.fillMaxWidth().song(vm, s, menu, play).padding(start = 16.dp, top = 6.dp, bottom = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Ticked(picked, 50.dp) { SongArt(vm, s.key, s.art, s.title, 50.dp) }
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Line(s.title, MaterialTheme.typography.bodyLarge, if (on) c.primary else Color.Unspecified)
                Line(listOf(s.artist, if (s.durationMs > 0) time(s.durationMs) else "", vm.downloadNote(s)).filter { it.isNotEmpty() }.joinToString(" • "), MaterialTheme.typography.bodyMedium, c.onSurfaceVariant)
            }
            end()
            if (!picking) IconButton(menu) { Icon(Icons.Default.MoreVert, "More options for ${s.title}") }
        }
    }
}

fun PlayerVm.downloadNote(s: Song): String {
    val d = downloads[s.key] ?: return ""
    return when (d.state) {
        Download.DONE -> "Downloaded"
        Download.FAILED -> d.error ?: "Download failed"
        else -> if (batches.none { !it.paused && s.key in it.keys }) "Paused" else if (d.progress > 0) "${d.progress}%" else "Waiting"
    }
}

/** `bar` shows the Play and Shuffle buttons; `first` goes above everything and scrolls with it. With `sortable`, rows of the playlist can be dragged. */
@Composable
fun Songs(vm: PlayerVm, list: List<Song>, playlist: Playlist? = null, bar: Boolean = true, sortable: Boolean = false, glow: Color? = null, tools: (@Composable () -> Unit)? = null, first: @Composable () -> Unit = {}) {
    var menu by remember { mutableStateOf<Song?>(null) }
    val state = rememberLazyListState()
    val keys = remember(list) { list.map { it.key } }
    val order = rememberReorder(state, keys) { o -> if (playlist != null) vm.place(playlist, o.map { "$it" }) }
    val byKey = remember(list) { list.associateBy { it.key } }
    val shown = order.order.mapNotNull { byKey[it] }
    Box { if (glow != null && !classic) Glow(glow, state); LazyColumn(Modifier.fillMaxSize(), state) {
        item { Column(Modifier.fillMaxWidth()) { first() } }
        if (bar && list.isNotEmpty()) item {
            Row(Modifier.padding(16.dp, 0.dp, 16.dp, 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Pill(Icons.Default.PlayArrow, "Play", true) { vm.play(list) }
                Pill(Icons.Default.Shuffle, "Shuffle") { vm.play(list, shuffle = true) }
                Text(songs(list.size), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (tools != null && list.size > 1) item { tools() }
        itemsIndexed(shown, key = { _, s -> s.key }) { i, s ->
            SongRow(vm, s, { menu = s }, Modifier.dragged(order, s.key), { if (sortable && vm.picked.isEmpty()) Handle(order, s.key, s.title) }) { vm.play(shown, i) }
        }
    }; ListScrollbar(state, Modifier.align(Alignment.CenterEnd)) }
    menu?.let { SongMenu(vm, it, playlist) { menu = null } }
}

/** What to do with the ticked songs. Shown at the bottom, on every screen. */
@Composable
fun SelectionBar(vm: PlayerVm) {
    if (vm.picked.isEmpty()) return
    BackPress(true) { vm.picked.clear() }
    var adding by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    val mine = (vm.place as? Place.Mine)?.let { p -> vm.playlists.find { it.id == p.id } }
    val songs = vm.pickedSongs
    fun done(act: () -> Unit) { act(); vm.picked.clear() }
    Surface(color = c.primaryContainer, contentColor = c.onPrimaryContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ vm.picked.clear() }) { Icon(Icons.Default.Close, "Stop selecting") }
            Text("${vm.picked.size} selected", Modifier.weight(1f), maxLines = 1, fontWeight = FontWeight.Medium)
            IconButton({ done { vm.enqueue(songs) } }) { Icon(Icons.Default.AddToQueue, "Add selected to queue") }
            IconButton({ adding = true }) { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, "Add selected to a playlist") }
            IconButton({ done { vm.like(songs, true) } }) { Icon(Icons.Default.FavoriteBorder, "Like selected") }
            if (songs.any { it.online }) IconButton({ done { vm.download(songs) } }) { Icon(Icons.Default.Download, "Download selected") }
            if (mine != null) IconButton({ done { vm.removeFrom(mine, songs) } }) { Icon(Icons.Default.RemoveCircleOutline, "Remove selected from this playlist") }
        }
    }
    if (adding) PlaylistPicker(vm, songs, { naming = true }) { adding = false; vm.picked.clear() }
    if (naming) NameDialog("New playlist", "", { naming = false }) { vm.createPlaylist(it, songs); Messages.show("Added ${songs(songs.size)} to “$it”."); adding = false; vm.picked.clear() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaylistPicker(vm: PlayerVm, songs: List<Song>, new: () -> Unit, close: () -> Unit) = ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    LazyColumn {
        item { ListItem({ Text("New playlist") }, Modifier.clickable { new() }, leadingContent = { Icon(Icons.Default.Add, null) }) }
        itemsIndexed(vm.playlists) { _, p -> ListItem({ Line(p.name) }, Modifier.clickable { vm.addTo(p, songs); close() }, supportingContent = { Text(songs(p.keys.size)) }, leadingContent = { PlaylistArt(vm, p, 40.dp) }) }
    }
}

/** The cover the user chose, or the first four covers of its songs. */
@Composable
fun PlaylistArt(vm: PlayerVm, p: Playlist, size: androidx.compose.ui.unit.Dp) = if (p.art != null) Art(p.art, size, name = p.name) else Mosaic(vm.resolve(p.keys.take(40)).mapNotNull { it.art }, size, p.name)

// ---- Downloads

fun size(bytes: Long) = when {
    bytes < 1_000_000 -> "${bytes / 1000} KB"
    bytes < 1_000_000_000 -> "${bytes / 1_000_000} MB"
    else -> "%.1f GB".format(bytes / 1e9)
}

/** Progress and buttons for some downloads: one playlist, one song, or everything. */
@Composable
fun DownloadBar(vm: PlayerVm, batches: List<Batch>, name: String, modifier: Modifier = Modifier, title: String? = null) {
    if (batches.all { it.keys.isEmpty() && it.coming == 0 }) return
    var ending by remember { mutableStateOf(false) }
    val p = Downloads.progress(batches, vm.downloads)
    val ids = batches.map { it.id }
    val paused = p.left > 0 && batches.filter { b -> b.coming > 0 || b.keys.any { vm.downloads[it]?.state == Download.QUEUED } }.all { it.paused }
    val c = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), RoundedCornerShape(14.dp), c.surfaceContainerHigh) {
        Column(Modifier.padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    if (title != null) Line(title, MaterialTheme.typography.titleMedium)
                    Text(when { p.left > 0 && paused -> "Paused • $p"; p.left > 0 -> "Downloading $p"; p.failed > 0 -> "Downloaded $p"; else -> "Downloaded • $p • ${size(p.bytes)}" }, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                    if (p.failed > 0) Text("${p.failed} failed", color = c.error, style = MaterialTheme.typography.bodySmall)
                }
                if (p.failed > 0) TextButton({ Downloads.retry(ids) }) { Text("Try again") }
                if (p.left > 0) {
                    if (paused) IconButton({ Downloads.pause(ids, false) }) { Icon(Icons.Default.PlayArrow, "Resume download of $name") }
                    else IconButton({ Downloads.pause(ids, true) }) { Icon(Icons.Default.Pause, "Pause download of $name") }
                }
                IconButton({ ending = true }) { Icon(if (p.left > 0) Icons.Default.Close else Icons.Default.DeleteOutline, if (p.left > 0) "Cancel download of $name" else "Remove download of $name") }
            }
            if (p.left > 0) LinearProgressIndicator({ p.part }, Modifier.fillMaxWidth().padding(end = 10.dp, bottom = 8.dp).height(5.dp).clip(CircleShape))
        }
    }
    if (ending) EndDownload(vm, batches, name) { ending = false }
}

@Composable
fun EndDownload(vm: PlayerVm, batches: List<Batch>, name: String, close: () -> Unit) {
    val p = Downloads.progress(batches, vm.downloads)
    val ids = batches.map { it.id }
    val going = p.left > 0
    // Songs that another download still needs are not deleted.
    AlertDialog(close, {
        Column(horizontalAlignment = Alignment.End) {
            if (going && p.done > 0) TextButton({ Downloads.cancel(ids, true); close() }) { Text("Cancel, keep ${songs(p.done)}") }
            TextButton({ Downloads.cancel(ids, false); close() }) { Text(if (going) (if (p.done > 0) "Cancel and remove them" else "Cancel download") else "Remove") }
            TextButton(close) { Text(if (going) "Go on downloading" else "Keep") }
        }
    }, title = { Text(if (going) "Cancel download?" else "Remove download?") },
        text = { Text(if (going) "$name: $p already on this ${Platform.device}. " + (if (p.done > 0) "Keep or remove them?" else "") else "$name: ${size(p.bytes)} will be deleted from this ${Platform.device}. Everything stays in your playlists and plays online.") })
}

/** Asks before the whole library is fetched, and says how much room it takes. */
@Composable
fun LibraryDownload(vm: PlayerVm, close: () -> Unit) {
    val all = remember { vm.wholeLibrary() }
    val missing = remember { all.flatMap { it.third }.distinctBy { it.key }.filter { vm.downloads[it.key]?.state != Download.DONE } }
    val need = Downloads.estimate(missing)
    val free by produceState(-1L) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Platform.free() } }
    val fits = free < 0 || need + 300_000_000 < free
    AlertDialog(close, { TextButton({ vm.downloadLibrary(); close() }, enabled = missing.isNotEmpty() && fits) { Text("Download") } }, dismissButton = { TextButton(close) { Text("Close") } }, title = { Text("Download my library") }, text = {
        Text(when {
            all.isEmpty() -> "Your playlists and Liked songs have no online songs yet."
            missing.isEmpty() -> "Everything in your playlists and Liked songs is already downloaded."
            else -> "${songs(missing.size)} from your playlists and Liked songs, about ${size(need)}." + (if (free >= 0) " ${size(free)} is free on this ${Platform.device}." else "") + if (!fits) " That is not enough room." else ""
        })
    })
}

/** Each downloaded song once: under the oldest playlist that has it, or by itself when it is in none. */
fun once(batches: List<Batch>): Pair<List<Pair<Batch, List<String>>>, List<Batch>> {
    val seen = HashSet<String>()
    val groups = batches.filter { !it.single }.map { b -> b to b.keys.filter(seen::add) }
    return groups to batches.filter { b -> b.single && b.keys.any { it !in seen } }
}

/** A thin line with a round knob. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Bar(value: Float, change: (Float) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, range: ClosedFloatingPointRange<Float> = 0f..1f, plain: Boolean = false, done: (() -> Unit)? = null) {
    val c = MaterialTheme.colorScheme
    val colours = SliderDefaults.colors(activeTrackColor = if (plain) c.onSurface else c.primary, inactiveTrackColor = c.onSurface.copy(alpha = 0.2f), disabledActiveTrackColor = c.onSurface.copy(alpha = 0.2f), disabledInactiveTrackColor = c.onSurface.copy(alpha = 0.2f))
    val state = remember(range) { SliderState(value, 0, range) }
    state.value = value
    val touch = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val held by touch.collectIsDraggedAsState(); val near by touch.collectIsHoveredAsState(); val down by touch.collectIsPressedAsState()
    Slider(state, change, if (plain) modifier.hoverable(touch) else modifier, enabled, onValueChangeFinished = done, colors = colours, interactionSource = touch,
        thumb = { if (plain) Box(Modifier.size(1.dp, 20.dp).drawBehind { if (held || near || down) drawCircle(c.onSurface, 6.dp.toPx()) }) else Box(Modifier.size(20.dp), Alignment.Center) { if (enabled) Box(Modifier.size(14.dp).clip(CircleShape).background(c.primary)) } },
        track = { SliderDefaults.Track(it, Modifier.height(if (plain) 3.dp else 4.dp), enabled, colours, drawStopIndicator = null, thumbTrackGapSize = 0.dp) })
}
