package app.sonora.player

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.basicMarquee
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.zIndex
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

enum class Tab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Default.Home), Explore("Explore", Icons.Default.Explore), Library("Library", Icons.Default.Bookmarks), Downloads("Downloads", Icons.Default.DownloadForOffline),
    Equalizer("Equalizer", Icons.Default.GraphicEq), Settings("Settings", Icons.Default.Settings), Search("Search", Icons.Default.Search),
}

fun songs(n: Int) = if (n == 1) "1 song" else "$n songs"

fun time(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Whether the app may read this device's music, and how to ask. */
class Access(val granted: Boolean, val request: () -> Unit, val openSettings: () -> Unit)

@Composable
fun Root(vm: PlayerVm, access: Access, shared: String?, taken: () -> Unit) {
    val tab = vm.tab
    // After Android closed the app to save memory, it opens again in the same section.
    var last by rememberSaveable { mutableStateOf(Tab.Home) }
    remember { if (!vm.canGoBack && last != Tab.Home && last != Tab.Search) vm.show(last); last }
    SideEffect { last = tab }
    val snack = remember { SnackbarHostState() }
    val focus = LocalFocusManager.current
    val kept = rememberSaveableStateHolder()
    fun show(t: Tab) {
        if (t != Tab.Search) focus.clearFocus()
        vm.show(t)
    }
    LaunchedEffect(Unit) { Messages.flow.collect { n -> snack.currentSnackbarData?.dismiss(); launch { if (snack.showSnackbar(n.text, n.action, duration = if (n.action != null) SnackbarDuration.Long else SnackbarDuration.Short) == SnackbarResult.ActionPerformed) n.act() } } }
    LaunchedEffect(vm.wish) { if (vm.wish != null) { show(Tab.Downloads); vm.downloadsView = 1; if (vm.wish == "downloads") vm.wish = null } }
    LaunchedEffect(shared) { if (shared != null) { vm.submit(shared); taken() } }
    val importing by Downloads.importing.collectAsState()
    var open by rememberSaveable { mutableStateOf(false) }
    // Scroll positions of steps that are gone are not needed any more.
    val visited = remember { HashSet<Long>() }
    LaunchedEffect(vm.trail.last()) { val here = vm.trail.map { it.id }.toSet(); (visited - here).forEach { kept.removeState("$it") }; visited.retainAll(here); visited += here }
    @Composable fun screen() {
        val at = vm.trail.last()
        val place = at.place
        // Each step keeps its scroll position for the way back. Sections keep theirs always.
        val key = if (place == null && tab != Tab.Search) tab.name else "${at.id}"
        // A new page fades in and moves up a little.
        val shown = remember(key) { Animatable(if (vm.style == Style.Classic) 1f else 0f) }
        val still = classic
        LaunchedEffect(key) { if (still) shown.snapTo(1f) else shown.animateTo(1f, tween(240)) }
        Box(Modifier.graphicsLayer { alpha = shown.value; translationY = (1f - shown.value) * 16.dp.toPx(); compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha }) { kept.SaveableStateProvider(key) {
            when (place) {
                is Place.Online -> PageScreen(vm, place.page)
                is Place.Mine -> MyListScreen(vm, place.id)
                is Place.Daily -> MixScreen(vm, place.name)
                null -> when (tab) {
                    Tab.Home -> HomeScreen(vm)
                    Tab.Explore -> ExploreScreen(vm)
                    Tab.Library -> LibraryScreen(vm)
                    Tab.Downloads -> DownloadsScreen(vm, access)
                    Tab.Search -> SearchScreen(vm)
                    Tab.Equalizer -> EqualizerScreen()
                    Tab.Settings -> SettingsScreen(vm)
                }
            }
        } }
    }
    @Composable fun bars() {
        SelectionBar(vm)
        UpdateBanner()
        importing?.let { Text(it, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(16.dp, 6.dp), MaterialTheme.colorScheme.onPrimaryContainer, maxLines = 1) }
        if (vm.picked.isEmpty()) vm.resume?.let { r ->
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).clickable { vm.continueHere() }.padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Devices, null, Modifier.padding(end = 12.dp).size(20.dp), MaterialTheme.colorScheme.onSecondaryContainer)
                Box(Modifier.weight(1f)) { Line("Continue from ${r.name}: ${r.songs[r.index].title}", MaterialTheme.typography.bodyMedium, MaterialTheme.colorScheme.onSecondaryContainer) }
                Icon(Icons.Default.Close, "Dismiss", Modifier.clickable { vm.dismissResume() }.size(20.dp), MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }
    }
    @Composable fun search(m: Modifier) = SearchBox(vm.query, { if (it.isNotEmpty() && tab != Tab.Search) show(Tab.Search); vm.type(it) }, if (Platform.mobile) "Search music" else "Search songs, albums, artists, podcasts",
        m, { if (tab != Tab.Search || vm.place != null) show(Tab.Search) }) { focus.clearFocus(); vm.submit() }
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val across = across()
        val all by rememberUpdatedState(across)
        val wide = across >= 840.dp
        // The song that is on, or was on last, colours the app. Pages of a playlist or album have a colour of their own.
        val behind = vm.now.item?.art ?: vm.recent.firstNotNullOfOrNull { vm.byKey[it]?.art }
        val home = tab == Tab.Home && vm.place == null
        val strength by animateFloatAsState(if (home) 0.9f else if (vm.place == null) 0.42f else 0.2f, if (Platform.mobile) tween(400) else androidx.compose.animation.core.snap())
        if (vm.style.scenic) Backdrop(behind, if (vm.style == Style.Dusk) strength * 0.8f else strength, if (wide) 0.8f else 0.62f)
        // One press, one step. A player that covers the page closes first; on the PC it stands beside the page and stays.
        BackPress(vm.canGoBack && (!open || wide && !Platform.mobile)) { focus.clearFocus(); vm.back() }
        BackPress(open && wide && Platform.mobile) { open = false }
        CompositionLocalProvider(LocalWide provides wide) {
            Scaffold(containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground, snackbarHost = { Snack(snack) }, bottomBar = {
                Column {
                    bars()
                    if (vm.now.item != null) MiniPlayer(vm, wide) { open = !open || !wide }
                    if (!wide) NavigationBar(containerColor = if (classic) MaterialTheme.colorScheme.surfaceContainer else Color.Transparent) {
                        listOf(Tab.Home, Tab.Explore, Tab.Library, Tab.Downloads).forEach { t ->
                            val here = tab == t || t == Tab.Explore && tab == Tab.Search
                            NavigationBarItem(here, { show(t) }, { Icon(t.icon, null) }, label = { Text(t.label, maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall, fontWeight = if (here && !classic) FontWeight.Bold else null) },
                                colors = if (classic) NavigationBarItemDefaults.colors() else NavigationBarItemDefaults.colors(selectedIconColor = MaterialTheme.colorScheme.primary, selectedTextColor = MaterialTheme.colorScheme.primary, indicatorColor = Color.Transparent))
                        }
                    }
                }
            }) { pad ->
                if (!wide) Column(Modifier.padding(pad).fillMaxSize().padding(top = LocalTop.current)) {
                    if (vm.place == null) Row(Modifier.zIndex(1f).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        search(Modifier.weight(1f))
                        RemoteButton(vm)
                        listOf(Tab.Equalizer, Tab.Settings).forEach { t -> IconButton({ show(t) }) { Icon(t.icon, t.label, tint = if (tab == t) MaterialTheme.colorScheme.primary else LocalContentColor.current) } }
                    }
                    screen()
                } else Row(Modifier.padding(pad).fillMaxSize()) {
                    val side = Panels.side(vm.style); val player = open && vm.now.item != null
                    // The page keeps its share: the player gives way first, then the sidebar.
                    val sideRoom = { all.value - Panels.PAGE - if (player) Panels.player.least else 0f }
                    val playerRoom = { all.value - Panels.PAGE - side.width(sideRoom()) }
                    Sidebar(vm, tab, side, sideRoom, ::show)
                    Edge(side, "Width of the sidebar", true, sideRoom)
                    Column(Modifier.weight(1f).fillMaxHeight().padding(top = LocalTop.current)) {
                        Box(Modifier.zIndex(1f).fillMaxWidth().padding(16.dp, if (LocalTop.current > 0.dp) 4.dp else 12.dp, 16.dp, 12.dp), Alignment.Center) { search(Modifier.widthIn(max = 620.dp).fillMaxWidth()) }
                        screen()
                    }
                    if (player) { Edge(Panels.player, "Width of the player", false, playerRoom); Box(Modifier.wide { Panels.player.width(playerRoom()) }) { NowPlaying(vm) } }
                }
            }
            if (open && !wide) ModalBottomSheet({ open = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), shape = if (LocalTop.current > 0.dp) androidx.compose.ui.graphics.RectangleShape else BottomSheetDefaults.ExpandedShape, dragHandle = null, contentWindowInsets = { if (classic) BottomSheetDefaults.modalWindowInsets else WindowInsets(0, 0, 0, 0) }) {
                Box { NowPlaying(vm) { open = false }; Snack(snack, Modifier.align(Alignment.BottomCenter)); LocalButtons.current(this) }
            }
            vm.saving?.let { SaveSheet(vm, it) { vm.saving = null } }
        }
    }
}

@Composable
private fun Snack(state: SnackbarHostState, modifier: Modifier = Modifier) = SnackbarHost(state, modifier) { d ->
    Snackbar(d, Modifier.widthIn(max = 560.dp), shape = RoundedCornerShape(14.dp), containerColor = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface, actionColor = MaterialTheme.colorScheme.inversePrimary)
}

@Composable
private fun Sidebar(vm: PlayerVm, tab: Tab, panel: SidePanel, room: () -> Float, show: (Tab) -> Unit) {
    val small = panel.small
    if (small && vm.style == Style.Studio) return Rail(vm, tab, show)
    var naming by remember { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    @Composable fun entry(title: String, sub: String, place: Place, pinned: Boolean = false) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (vm.place == place) soft(!classic) else Color.Transparent)
        .clickable { vm.open(place, Tab.Library) }.padding(12.dp, 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Line(title, MaterialTheme.typography.bodyMedium); Line(sub, MaterialTheme.typography.bodySmall, c.onSurfaceVariant) }
        if (pinned) Icon(Icons.Default.PushPin, "Pinned", Modifier.size(14.dp), c.primary)
    }
    Column(Modifier.wide { panel.width(room()) }.fillMaxHeight().background(if (classic) c.surface else c.background.copy(alpha = 0.45f)).padding(start = 8.dp, end = 8.dp, top = LocalTop.current)) {
        Row(Modifier.padding(top = if (LocalTop.current > 0.dp) 4.dp else 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ panel.fold(!small) }, Modifier.padding(horizontal = 4.dp)) { Icon(Icons.Default.Menu, "Make the sidebar ${if (small) "wide" else "small"}") }
            if (!small) { Image(Platform.logo(), null, Modifier.padding(horizontal = 6.dp).size(30.dp)); Text("Sonora", maxLines = 1, softWrap = false, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
        }
        val gallery = vm.style == Style.Gallery
        Tab.entries.filter { it != Tab.Search }.forEach { t ->
            val on = tab == t && vm.place == null
            if (gallery) return@forEach Row(Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(8.dp)).background(if (on) soft(true) else Color.Transparent).clickable { show(t) }.padding(horizontal = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)).background(if (on) c.primary else Color.Transparent), Alignment.Center) { Icon(t.icon, if (small) t.label else null, Modifier.size(22.dp), if (on) c.onPrimary else c.onSurface) }
                if (!small) Text(t.label, Modifier.padding(start = 14.dp), fontWeight = if (on) FontWeight.SemiBold else null)
            }
            Row(Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(if (classic) 8.dp else 6.dp)).background(if (!on) Color.Transparent else if (classic) c.surfaceContainerHigh else c.primary.copy(alpha = 0.16f)).clickable { show(t) }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(t.icon, if (small) t.label else null, tint = if (on) c.primary else c.onSurface)
                if (!small) Text(t.label, Modifier.padding(start = 20.dp), if (on && !classic) c.primary else c.onSurface, fontWeight = if (on && !classic) FontWeight.SemiBold else null)
            }
        }
        if (small) return@Column
        HorizontalDivider(Modifier.padding(16.dp, 14.dp))
        Button({ naming = true }, Modifier.fillMaxWidth().padding(horizontal = 4.dp), colors = ButtonDefaults.buttonColors(soft(), c.onSurface)) { Icon(Icons.Default.Add, null, Modifier.padding(end = 8.dp)); Text("New playlist") }
        LazyColumn(Modifier.padding(top = 8.dp).then(if (gallery) Modifier.weight(1f) else Modifier)) {
            item { entry("Liked songs", "Auto playlist", Place.Mine(-1)) }
            items(vm.playlists, key = { it.id }) { p -> entry(p.name, songs(vm.resolve(p.keys).size), Place.Mine(p.id), p.pinned) }
            items(vm.saved, key = { it.page.id }) { s -> entry(s.title, s.sub, Place.Online(s.page)) }
        }
        if (gallery) vm.now.item?.let { m ->
            HorizontalDivider(Modifier.padding(12.dp, 8.dp))
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 14.dp), Arrangement.spacedBy(8.dp)) {
                Text(if (vm.now.playing) "Now playing" else "Paused", color = c.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Art(m.art, 56.dp, name = m.title)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { Line(m.title, MaterialTheme.typography.bodyMedium); Line(m.artist, MaterialTheme.typography.bodySmall, c.onSurfaceVariant) }
                    Dancing(vm.now.playing, 18.dp, c.primary)
                }
            }
        }
    }
    if (naming) NameDialog("New playlist", "", { naming = false }) { vm.createPlaylist(it) }
}

/** The slim sidebar of the Studio theme, with the names below the icons. */
@Composable
private fun Rail(vm: PlayerVm, tab: Tab, show: (Tab) -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.width(88.dp).fillMaxHeight().background(c.background.copy(alpha = 0.5f)).padding(top = LocalTop.current).verticalScroll(rememberScrollState()).padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Image(Platform.logo(), "Sonora", Modifier.padding(bottom = 12.dp).size(36.dp))
        Tab.entries.filter { it != Tab.Search }.forEach { t ->
            val on = tab == t && vm.place == null
            Column(Modifier.fillMaxWidth().background(if (on) c.primary.copy(alpha = 0.22f) else Color.Transparent).clickable { show(t) }.padding(vertical = 11.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                Icon(t.icon, null, tint = if (on) c.primary else c.onSurface)
                Text(t.label, color = if (on) c.primary else c.onSurface, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

/** A cover. Songs without one get a drawn cover in the colours of their `name`. */
@Composable
fun Art(model: Any?, size: Dp, modifier: Modifier = Modifier, round: Boolean = false, name: String = "", icon: Boolean = true) {
    var missing by remember(model) { mutableStateOf(model == null) }
    Box(modifier.size(size).clip(if (round) CircleShape else corner(size)).background(MaterialTheme.colorScheme.surfaceContainerHigh), Alignment.Center) {
        if (classic) Icon(if (round) Icons.Default.Person else Icons.Default.MusicNote, null, Modifier.size(size / 2), MaterialTheme.colorScheme.onSurfaceVariant)
        else if (missing) Box(Modifier.fillMaxSize().background(paint(name)), Alignment.Center) { if (icon) Icon(if (round) Icons.Default.Person else Icons.Default.MusicNote, null, Modifier.size(size / 2), Color.White.copy(alpha = 0.9f)) }
        if (model != null) Photo(model, size > 100.dp) { missing = true }
    }
}

/** A cover that fills its place. Large ones are fetched in a sharper version; without internet the small one has to do. */
@Composable
fun Photo(model: Any, large: Boolean, missing: () -> Unit = {}) {
    val fine = remember(model, large) { if (large) sharp(model) else null }
    var small by remember(model) { mutableStateOf(false) }
    val show = fine?.takeIf { !small } ?: model
    AsyncImage(remember(show) { picture(show) }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, onError = { if (show !== model) small = true else missing() })
}

private val SIZE = Regex("=w(\\d+)-h(\\d+)")
/** YouTube Music names the size of a cover in its address. Null if it is large already, or a picture of another kind. */
fun sharp(model: Any?): String? = (model as? String)?.takeIf { "googleusercontent.com/" in it || "ggpht.com/" in it }?.let { a ->
    SIZE.find(a)?.let { m -> val (w, h) = m.destructured; if (w == h && w.length < 5 && w.toInt() < 600) a.replaceRange(m.range, "=w720-h720") else null }
}

/** A cover the user chose travels inside the playlist as text. */
fun picture(model: Any?) = if (model is String && model.startsWith("data:")) runCatching { java.util.Base64.getDecoder().decode(model.substringAfter(',')) }.getOrNull() else model

@Composable
fun Line(text: String, style: androidx.compose.ui.text.TextStyle = LocalTextStyle.current, color: Color = Color.Unspecified, modifier: Modifier = Modifier) =
    Text(text, modifier, maxLines = 1, overflow = TextOverflow.Ellipsis, style = style, color = color)

@Composable
fun Header(text: String) = Text(text, Modifier.padding(16.dp, 16.dp, 16.dp, 8.dp), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)

@Composable
fun Message(icon: ImageVector, text: String, action: String? = null, onClick: () -> Unit = {}, more: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(56.dp), MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text(text, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (action != null) Button(onClick, Modifier.padding(top = 16.dp)) { Text(action) }
        more()
    }
}

@Composable
fun SongMenu(vm: PlayerVm, s: Song, playlist: Playlist?, close: () -> Unit) {
    var trimming by remember { mutableStateOf(false) }
    @Composable fun row(icon: ImageVector, text: String, keep: Boolean = false, act: () -> Unit) =
        ListItem({ Line(text) }, Modifier.clickable { act(); if (!keep) close() }, leadingContent = { Icon(icon, null) })
    BackPress(true, close)
    // Half open, its last rows would lie under Android's own buttons.
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            ListItem({ Line(s.title) }, supportingContent = { Line("${s.artist} • ${s.album}") }, leadingContent = { Art(s.art, 48.dp, name = s.title) })
            HorizontalDivider()
            row(Icons.AutoMirrored.Filled.PlaylistPlay, "Play next") { vm.playNext(s) }
            row(Icons.Default.CheckCircleOutline, "Select") { vm.pick(s) }
            row(Icons.Default.AddToQueue, "Add to queue") { vm.enqueue(s) }
            if (s.online) row(Icons.Default.Radio, "Start radio") { vm.radio(s) }
            val on = s.key in vm.liked
            row(if (on) Icons.Default.Favorite else Icons.Default.FavoriteBorder, if (on) "Remove from Liked songs" else "Add to Liked songs") { vm.like(s) }
            row(Icons.AutoMirrored.Filled.PlaylistAdd, "Add to playlist") { vm.saving = s }
            if (s.online) {
                if (vm.downloads[s.key]?.state == Download.DONE) row(Icons.Default.DeleteOutline, "Remove download") { vm.removeDownload(s) }
                else row(Icons.Default.Download, "Download") { vm.download(listOf(s)) }
                row(Icons.Default.Link, "Copy link") { if (Platform.copy(s.link)) Messages.show("Link copied.") }
                if (Platform.canShare) row(Icons.Default.Share, "Share") { Platform.share(s.link) }
            }
            if (!Places.long(s.durationMs)) row(Icons.Default.ContentCut, "Trim start and end", keep = true) { trimming = true }
            if (s.online) row(Icons.Default.Healing, "Find another copy") { vm.rescue(s) }
            if (playlist != null) {
                row(Icons.Default.ArrowUpward, "Move up") { vm.move(playlist, s, -1) }
                row(Icons.Default.ArrowDownward, "Move down") { vm.move(playlist, s, 1) }
                row(Icons.Default.RemoveCircleOutline, "Remove from this playlist") { vm.removeFrom(playlist, s) }
            }
        }
    }
    if (trimming) TrimDialog(s, if (vm.now.key == s.key) vm.duration else s.durationMs) { trimming = false; close() }
}

@Composable
private fun TrimDialog(s: Song, length: Long, close: () -> Unit) {
    var range by remember { mutableStateOf<ClosedFloatingPointRange<Float>?>(null) }
    val scope = rememberCoroutineScope()
    val total = length.toFloat().coerceAtLeast(1f)
    LaunchedEffect(Unit) { val (a, z) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Skips.trim(s.key) }; range = a.toFloat()..(if (z > 0) z.toFloat().coerceAtMost(total) else total) }
    val r = range ?: return
    fun save(a: Long, z: Long) { scope.launch { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Skips.trim(s.key, a, z) }; Messages.show(if (a == 0L && z == 0L) "“${s.title}” plays in full." else "“${s.title}” plays from ${time(a)} to ${time(if (z > 0) z else length)}."); close() } }
    AlertDialog(close, { TextButton({ save(if (r.start < 500) 0 else r.start.toLong(), if (r.endInclusive > total - 500) 0 else r.endInclusive.toLong()) }, enabled = length > 5000 && r.endInclusive - r.start > 3000) { Text("Save") } }, title = { Text("Trim start and end") },
        dismissButton = { Row { TextButton({ save(0, 0) }) { Text("Play in full") }; TextButton(close) { Text("Cancel") } } }, text = {
            Column {
                Text(if (length > 0) "Sonora then always plays only this part. The song itself is not changed." else "Play the song once first, so its length is known.")
                if (length > 0) {
                    RangeSlider(r, { range = it }, Modifier.padding(top = 12.dp), valueRange = 0f..total)
                    Row { Text(time(r.start.toLong()), Modifier.weight(1f)); Text(time(r.endInclusive.toLong())) }
                }
            }
        })
}

@Composable
fun NameDialog(title: String, initial: String, close: () -> Unit, save: (String) -> Unit) {
    var name by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(0, initial.length))) }
    val field = remember { androidx.compose.ui.focus.FocusRequester() }
    fun done() { if (name.text.isNotBlank()) { save(name.text.trim()); close() } }
    LaunchedEffect(Unit) { delay(100); runCatching { field.requestFocus() } }
    AlertDialog(close, { TextButton(::done, enabled = name.text.isNotBlank()) { Text("Save") } }, title = { Text(title) },
        dismissButton = { TextButton(close) { Text("Cancel") } },
        text = {
            OutlinedTextField(name, { if (it.text.length <= 100) name = it }, Modifier.focusRequester(field), singleLine = true, label = { Text("Name") },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done), keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { done() }))
        })
}

@Composable
private fun Level(label: String, value: Float, range: ClosedFloatingPointRange<Float>, text: String, change: (Float) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        Row { Text(label, Modifier.weight(1f)); Text(text, color = MaterialTheme.colorScheme.primary) }
        Bar(value, change, range = range)
    }
}

private fun db(v: Float) = "%+.1f dB".format(v)
private fun part(v: Float) = "${(v * 100).roundToInt()}%"
/** Lets a slider catch on its middle, which is hard to hit otherwise. */
private fun near(v: Float, middle: Float) = if (kotlin.math.abs(v - middle) < 0.05f) middle else v
private fun hz(v: Float) = if (v >= 1000) "%.1f kHz".format(v / 1000) else "${v.roundToInt()} Hz"

@Composable
private fun EqualizerScreen() {
    val s by Eq.state.collectAsState()
    val custom by Eq.custom.collectAsState()
    val layers by Eq.layers.collectAsState()
    var expanded by rememberSaveable { mutableIntStateOf(-1) }
    val upright = LocalStyle.current.upright; val bars = LocalStyle.current == Style.Gallery
    var naming by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Header("Equalizer") }
                Switch(s.enabled, { Eq.set(s.copy(enabled = it)) })
            }
            if (layers.song != null) ListItem({ Text("Remember for this song") }, supportingContent = { Line(layers.title) }, trailingContent = { Switch(layers.ofSong, { Eq.remember(true, it) }) })
            layers.output?.let { o -> ListItem({ Text("Remember for these headphones") }, supportingContent = { Line(o) }, trailingContent = { Switch(layers.ofOutput, { Eq.remember(false, it) }) }) }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
                (Eq.presets + custom).forEach { (name, p) ->
                    val same = p.like(s) == s
                    Chip(same, { Eq.set(p.like(s)) }, name,
                        end = if (name in custom) ({ Icon(Icons.Default.Close, "Delete $name", Modifier.size(18.dp).clickable { Eq.deletePreset(name) }) }) else null)
                }
                Chip(false, { naming = true }, "Save as preset", { Icon(Icons.Default.Add, null, Modifier.size(18.dp)) })
            }
            Spacer(Modifier.height(16.dp))
            if (bars) Shape(s)
            if (upright) Uprights(s)
            Level("Preamp", s.preamp, -15f..15f, db(s.preamp)) { Eq.set(s.copy(preamp = it)) }
            Level("Bass boost", s.bass, 0f..15f, db(s.bass)) { Eq.set(s.copy(bass = it)) }
            Level("Beats", s.beats, 0f..1f, part(s.beats)) { Eq.set(s.copy(beats = it)) }
            Level("Treble", s.treble, -15f..15f, db(s.treble)) { Eq.set(s.copy(treble = it)) }
            Level("Stereo width", s.width, 0f..2f, if (s.width < 0.01f) "Mono" else part(s.width)) { Eq.set(s.copy(width = near(it, 1f))) }
            Level("Room", s.room, 0f..1f, part(s.room)) { Eq.set(s.copy(room = it)) }
            Level("Balance", s.balance, -1f..1f, if (s.balance == 0f) "Centre" else (if (s.balance < 0) "Left " else "Right ") + part(kotlin.math.abs(s.balance))) { Eq.set(s.copy(balance = near(it, 0f))) }
            ListItem({ Text("Even volume") }, supportingContent = { Text("Plays quiet and loud songs equally loud.") }, trailingContent = { Switch(s.level, { Eq.set(s.copy(level = it)) }) })
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
        }
        // With standing sliders the bands to tune stand in one row as well.
        if (upright) item {
            Text("Fine tuning", Modifier.padding(16.dp, 8.dp), style = MaterialTheme.typography.titleSmall)
            Chips { s.bands.forEachIndexed { i, b -> Chip(expanded == i, { expanded = if (expanded == i) -1 else i }, hz(b.freq)) } }
        }
        itemsIndexed(s.bands) { i, b ->
            fun set(n: Band) = Eq.set(s.copy(bands = s.bands.toMutableList().also { it[i] = n }))
            if (!upright) Level(hz(b.freq), b.gain, -15f..15f, db(b.gain)) { set(b.copy(gain = it)) }
            if (!upright) TextButton({ expanded = if (expanded == i) -1 else i }, Modifier.padding(horizontal = 8.dp)) { Text(if (expanded == i) "Hide fine tuning" else "Fine tune") }
            if (expanded == i) {
                Level("Frequency", kotlin.math.log10(b.freq), 1.302f..4.301f, hz(b.freq)) { set(b.copy(freq = Math.pow(10.0, it.toDouble()).toFloat())) }
                Level("Width (Q)", b.q, 0.3f..8f, "%.2f".format(b.q)) { set(b.copy(q = it)) }
            }
        }
    }
    if (naming) NameDialog("Save preset", "", { naming = false }) { if (it !in Eq.presets) Eq.savePreset(it) }
}

/** The bands of the equalizer beside each other. */
@Composable
private fun Uprights(s: EqSettings) = Row(Modifier.fillMaxWidth().padding(8.dp, 0.dp, 8.dp, 12.dp)) {
    s.bands.forEachIndexed { i, b -> Upright(hz(b.freq), b.gain, -15f..15f, db(b.gain), Modifier.weight(1f)) { g -> Eq.set(s.copy(bands = s.bands.toMutableList().also { it[i] = b.copy(gain = g) })) } }
}

/** What the bands do to the sound, from the low notes on the left to the high ones on the right. */
@Composable
private fun Shape(s: EqSettings) {
    val c = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 14.dp).height(84.dp).drawBehind {
        val n = (size.width / 7.dp.toPx()).toInt().coerceAtLeast(2); val last = s.bands.lastIndex
        repeat(n) { k ->
            val at = (k + 0.5f) / n * s.bands.size - 0.5f; val i = kotlin.math.floor(at).toInt().coerceIn(0, last); val part = (at - i).coerceIn(0f, 1f)
            val gain = s.bands[i].gain * (1 - part) + s.bands[(i + 1).coerceAtMost(last)].gain * part
            val h = size.height * (0.08f + 0.92f * ((gain + 15f) / 30f).coerceIn(0f, 1f)); val x = (k + 0.5f) * size.width / n
            drawLine(if (s.enabled) c.primary else c.onSurface.copy(alpha = 0.3f), Offset(x, size.height), Offset(x, size.height - h), 3.dp.toPx(), StrokeCap.Round)
        }
    })
}

/** A slider that stands up. Dragging or tapping anywhere on it sets the value. */
@Composable
private fun Upright(label: String, value: Float, range: ClosedFloatingPointRange<Float>, text: String, modifier: Modifier, change: (Float) -> Unit) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    val c = MaterialTheme.colorScheme
    val act by rememberUpdatedState(change)
    val part = ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
    Text(text.removeSuffix(" dB"), color = c.primary, maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall)
    Box(Modifier.padding(vertical = 6.dp).fillMaxWidth().height(170.dp)
        .semantics { contentDescription = label; progressBarRangeInfo = androidx.compose.ui.semantics.ProgressBarRangeInfo(value, range); setProgress { act(it.coerceIn(range)); true } }
        .pointerInput(range) {
            val edge = 9.dp.toPx()
            fun set(y: Float) = act(range.start + (1f - ((y - edge) / (size.height - 2 * edge)).coerceIn(0f, 1f)) * (range.endInclusive - range.start))
            awaitEachGesture {
                val down = awaitFirstDown(); down.consume(); set(down.position.y)
                verticalDrag(down.id) { it.consume(); set(it.position.y) }
            }
        }.drawBehind {
            val r = 7.dp.toPx(); val edge = 9.dp.toPx(); val x = size.width / 2; val y = edge + (1f - part) * (size.height - 2 * edge)
            drawLine(c.onSurface.copy(alpha = 0.2f), Offset(x, edge), Offset(x, size.height - edge), 4.dp.toPx(), StrokeCap.Round)
            drawLine(c.primary, Offset(x, y), Offset(x, size.height - edge), 4.dp.toPx(), StrokeCap.Round)
            drawCircle(c.primary, r, Offset(x, y))
        })
    Text(label.removeSuffix(" Hz").replace(".0 kHz", "k").replace(" kHz", "k"), maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall)
}

/** A group of settings that belong together. */
@Composable
fun Panel(content: @Composable ColumnScope.() -> Unit) = Surface(Modifier.padding(16.dp, 6.dp).widthIn(max = 860.dp).fillMaxWidth(), RoundedCornerShape(if (classic) 20.dp else 12.dp), if (classic) MaterialTheme.colorScheme.surfaceContainer else soft()) {
    Column(Modifier.padding(vertical = 8.dp), content = content)
}

/** One setting that is on or off. */
@Composable
fun Toggle(title: String, about: String?, on: Boolean, change: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth().clickable { change(!on) }.padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).padding(end = 16.dp)) { Text(title, style = MaterialTheme.typography.bodyLarge); if (about != null) Text(about, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
    Switch(on, change)
}

@Composable
private fun SettingsScreen(vm: PlayerVm) {
    val sleep by Sleep.at.collectAsState()
    val end by Sleep.song.collectAsState()
    var fade by remember { mutableIntStateOf(Prefs.fade()) }
    var sponsor by remember { mutableStateOf(Prefs.sponsor()) }
    var dislikes by remember { mutableStateOf(Prefs.dislikes()) }
    Column(Modifier.verticalScroll(rememberScrollState()).fillMaxSize().padding(bottom = 16.dp)) {
        Header("Settings")
        Panel {
            StylePicker(vm.style, vm::style)
            Section("Colour") { ACCENTS.forEachIndexed { i, (name, c) ->
                Chip(vm.accent == i, { vm.theme(newAccent = i) }, name, {
                    Box(Modifier.size(16.dp).background(if (c == Color.Unspecified) MaterialTheme.colorScheme.tertiary else c, CircleShape)) })
            } }
            Section("Appearance") { MODES.forEachIndexed { i, n -> Chip(vm.mode == i, { vm.theme(newMode = i) }, n) } }
            SizeSlider()
        }
        Panel {
            Section("Sleep timer") {
                Chip(end, { Sleep.song.value = !end }, "End of this song")
                listOf(15, 30, 45, 60, 90).forEach { m -> Chip(false, { Sleep.at.value = System.currentTimeMillis() + m * 60_000L }, "$m min") }
                if (sleep != null) Chip(true, { Sleep.at.value = null }, "On, tap to cancel")
            }
        }
        Panel {
            Level("Crossfade", fade.toFloat(), 0f..12f, if (fade == 0) "Off" else "$fade s") { fade = it.roundToInt(); Prefs.setFade(fade) }
            Level("Speed", vm.now.speed, 0.5f..2f, "%.2f×".format(vm.now.speed)) { vm.speed(it, vm.now.pitch) }
            Level("Pitch", vm.now.pitch, 0.5f..2f, "%.2f×".format(vm.now.pitch)) { vm.speed(vm.now.speed, it) }
            TextButton({ vm.speed(1f, 1f) }, Modifier.padding(horizontal = 8.dp)) { Text("Reset speed and pitch") }
            Toggle("Autoplay", "When the queue ends with an online song, go on with similar ones.", vm.autoplay, vm::keepPlaying)
            Toggle("Show the number of dislikes", "YouTube keeps it secret. The free community service Return YouTube Dislike estimates it, and learns which songs you play.", dislikes) { dislikes = it; Prefs.setDislikes(it) }
            Toggle("Skip non-music parts", "Jumps over intros and chatter in music videos. Uses SponsorBlock, a free community service, so it only works on songs people have marked.", sponsor) { sponsor = it; Prefs.setSponsor(it); vm.now.key?.let { k -> Downloads.background { Skips.prepare(k) } } }
        }
        Panel { SyncSettings() }
        OnlineSettings(vm)
        Panel { DeviceSettings(vm); ListItem({ Text("Rescan music") }, Modifier.clickable { vm.refresh() }, supportingContent = { Text("${vm.songs.size} songs found") }, leadingContent = { Icon(Icons.Default.Refresh, null) }, colors = ListItemDefaults.colors(containerColor = Color.Transparent)) }
        Panel { UpdateSettings() }
    }
}

@Composable
fun Section(title: String, content: @Composable FlowRowScope.() -> Unit) {
    Column(Modifier.padding(16.dp, 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        FlowRow(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
private fun MiniPlayer(vm: PlayerVm, wide: Boolean, open: () -> Unit) {
    if (classic) return ClassicMini(vm, wide, open)
    val style = vm.style
    val m = vm.now.item ?: return
    @Composable fun row() = Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Art(m.art, 44.dp, name = m.title)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(m.title, if (Platform.mobile) Modifier.basicMarquee(iterations = 1) else Modifier, maxLines = 1, overflow = if (Platform.mobile) TextOverflow.Clip else TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Line(m.artist, MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (wide) {
            Box(Modifier.weight(1.4f)) { Seek(vm) }
            IconButton(vm::toggleShuffle) { Icon(Icons.Default.Shuffle, "Shuffle", tint = if (vm.now.shuffle) MaterialTheme.colorScheme.primary else LocalContentColor.current) }
            IconButton(vm::previous) { Icon(Icons.Default.SkipPrevious, "Previous") }
        }
        if (vm.now.loading) CircularProgressIndicator(Modifier.size(24.dp)) else if (wide) FilledIconButton(vm::toggle, colors = IconButtonDefaults.filledIconButtonColors(MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.surface)) { Icon(if (vm.now.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (vm.now.playing) "Pause" else "Play") } else IconButton(vm::toggle) { Icon(if (vm.now.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (vm.now.playing) "Pause" else "Play") }
        IconButton(vm::next) { Icon(Icons.Default.SkipNext, "Next") }
        if (wide) {
            vm.byKey[m.key]?.takeIf { it.online }?.let { Heart(vm, it); DownloadButton(vm, it) }
            IconButton(open) { Icon(Icons.AutoMirrored.Filled.QueueMusic, "Lyrics, video and queue") }
            Volume(vm)
        }
    }
    if (wide) {
        // Floating in Cinema, fixed in the others. Studio has the progress along its upper edge.
        val at = rememberPosition(vm); val ink = MaterialTheme.colorScheme.primary
        val place = if (style == Style.Cinema) Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp) else Modifier
        val edge = if (style != Style.Studio) Modifier else Modifier.drawWithContent { drawContent(); val all = vm.duration; if (all > 0) drawRect(ink, size = size.copy(width = size.width * (at.longValue.toFloat() / all).coerceIn(0f, 1f), height = 2.dp.toPx())) }
        return Surface(place.then(edge), if (style == Style.Cinema) RoundedCornerShape(10.dp) else androidx.compose.ui.graphics.RectangleShape, if (style.scenic) MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f) else MaterialTheme.colorScheme.surfaceContainerHigh) { Box(Modifier.padding(horizontal = 4.dp)) { row() } }
    }
    // On the phone it is a card in the colour of the cover, with the progress as a thin line.
    val tint = rememberTint(m.art, paint(m.title))
    val at = rememberPosition(vm)
    OnTint(tint) {
        Box(Modifier.padding(horizontal = 8.dp, vertical = 4.dp).clip(RoundedCornerShape(8.dp)).background(tint)) {
            Swipe(Icons.Default.SkipPrevious, vm::previous, vm::next, Icons.Default.SkipNext) { row() }
            val ink = LocalContentColor.current
            Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 10.dp).fillMaxWidth().height(2.dp).drawBehind {
                drawRect(ink.copy(alpha = 0.2f)); val whole = vm.duration
                if (whole > 0) drawRect(ink, size = size.copy(width = size.width * (at.longValue.toFloat() / whole).coerceIn(0f, 1f)))
            })
        }
    }
}

@Composable
fun Seek(vm: PlayerVm) {
    var pos by rememberPosition(vm)
    var drag by remember { mutableStateOf<Float?>(null) }
    val length = vm.duration
    val total = length.coerceAtLeast(1)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(time(drag?.let { (it * total).toLong() } ?: pos), style = MaterialTheme.typography.bodySmall)
        Bar(drag ?: if (length > 0) (pos.toFloat() / total).coerceIn(0f, 1f) else 0f, { drag = it }, Modifier.weight(1f).padding(horizontal = 8.dp), enabled = length > 0, done = {
            drag?.let { pos = (it * total).toLong(); vm.seek(pos) }
            drag = null
        })
        Text(if (length > 0) time(length) else "", style = MaterialTheme.typography.bodySmall)
    }
}

/** The same in the big player: a thin line over the whole width, the times below it. A knob is there only while it is moved or pointed at. */
@Composable
fun SeekLine(vm: PlayerVm, modifier: Modifier = Modifier) {
    var pos by rememberPosition(vm)
    var drag by remember { mutableStateOf<Float?>(null) }
    val length = vm.duration; val total = length.coerceAtLeast(1)
    Column(modifier) {
        Bar(drag ?: if (length > 0) (pos.toFloat() / total).coerceIn(0f, 1f) else 0f, { drag = it }, Modifier.fillMaxWidth().height(24.dp), enabled = length > 0, plain = true, done = { drag?.let { pos = (it * total).toLong(); vm.seek(pos) }; drag = null })
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { val c = MaterialTheme.colorScheme.onSurfaceVariant
            Text(time(drag?.let { (it * total).toLong() } ?: pos), color = c, style = MaterialTheme.typography.bodySmall)
            Text(if (length > 0) time(length) else "", color = c, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun Jump(icon: ImageVector, seconds: String, name: String, act: () -> Unit) = IconButton(act) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) { Icon(icon, name, Modifier.size(24.dp)); Text(seconds, style = MaterialTheme.typography.labelSmall) }
}

/** The queue, whose rows can be dragged. The same song can be in it twice, so rows are known by their place. */
@Composable
fun rememberQueue(vm: PlayerVm, state: androidx.compose.foundation.lazy.LazyListState): Reorder = rememberReorder(state, remember(vm.now.queue) { vm.now.queue.indices.toList() }) { o ->
    val from = o.indices.firstOrNull { o[it] != it }
    if (from != null) { val to = o.indices.last { o[it] != it }; if (o[from] == from + 1 && o[to] == from) vm.moveInQueue(from, to) else vm.moveInQueue(to, from) }
}

/** A button that stays on. A dot below shows it, because the page itself has the colour of the cover. */
@Composable
private fun Stay(on: Boolean, icon: ImageVector, name: String, act: () -> Unit) = IconButton(act) {
    Box(contentAlignment = Alignment.Center) {
        Icon(icon, name, tint = LocalContentColor.current.copy(alpha = if (on) 1f else 0.6f))
        if (on) Box(Modifier.offset(y = 17.dp).size(4.dp).background(LocalContentColor.current, CircleShape))
    }
}

/** `close` is there when the player covers the whole screen. */
/** A long title rolls by on the phone. The PC has room for a second line, and a moving line would draw the whole window again and again. */
@Composable
private fun Title(text: String, align: TextAlign) = Text(text, if (Platform.mobile) Modifier.basicMarquee(iterations = 3) else Modifier, maxLines = if (Platform.mobile) 1 else 2, overflow = if (Platform.mobile) TextOverflow.Clip else TextOverflow.Ellipsis,
    textAlign = align, style = if (Platform.mobile) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

@Composable
private fun NowPlaying(vm: PlayerVm, close: (() -> Unit)? = null) {
    if (classic) return ClassicPlayer(vm, LocalTop.current, close)
    val style = vm.style
    val n = vm.now
    val m = n.item ?: return
    val song = n.key?.let { vm.byKey[it] }
    val about = rememberAbout(song)
    val who = listOfNotNull(m.artist, about?.views?.takeIf { it >= 0 }?.let(::views)).joinToString(" • ")
    var lyrics by rememberSaveable { mutableStateOf(false) }
    val long = Places.long(vm.duration)
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    val order = rememberQueue(vm, state)
    val tint = rememberTint(m.art, paint(m.title))
    val deep = lerp(tint, MaterialTheme.colorScheme.background, 0.8f)
    // A little smaller while the song is paused.
    val breath by animateFloatAsState(if (n.playing || n.loading) 1f else 0.94f, tween(250))
    OnTint(tint) { BoxWithConstraints(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(tint, deep)))) {
        if (style.scenic) MaterialTheme(MaterialTheme.colorScheme.copy(background = deep), typography = MaterialTheme.typography) { Backdrop(m.art, 0.75f, 0.95f) }
        val (maxWidth, maxHeight) = with(LocalDensity.current) { constraints.maxWidth.toDp() to constraints.maxHeight.toDp() }
        val gallery = style == Style.Gallery; val centred = gallery || style == Style.Dusk
        val wideCover = if (gallery) minOf(maxWidth * 1.15f, maxHeight * 0.54f).coerceAtLeast(160.dp) else minOf(maxWidth, maxHeight * 0.46f).coerceAtLeast(160.dp)
        val cover = minOf(maxWidth - 56.dp, maxHeight * 0.44f, 380.dp).coerceAtLeast(160.dp)
        LazyColumn(Modifier.fillMaxSize().then(if (close == null) (if (centred && !n.video && !(lyrics && song != null)) Modifier else Modifier.padding(top = LocalTop.current)) else if (!gallery) Modifier.statusBarsPadding().padding(top = LocalTop.current) else Modifier), state, horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = WindowInsets.navigationBars.asPaddingValues().takeIf { close != null } ?: PaddingValues(bottom = 16.dp)) {
            item {
                val cover0 = gallery && !n.video && !(lyrics && song != null)
                val bare = close == null && centred && !n.video && !(lyrics && song != null) // The colours of the cover begin at the very top.
                if (!cover0) PlayerTop(vm, song, if (gallery && close != null) Modifier.statusBarsPadding().padding(top = LocalTop.current) else if (bare) Modifier.padding(top = LocalTop.current) else Modifier, close = close)
                when {
                    n.video -> Video(vm)
                    lyrics && song != null -> Lyrics(vm, song, cover.coerceAtLeast(300.dp))
                    centred -> Box { Crossfade(m.art to m.title, Modifier.fillMaxWidth(), tween(400)) { (art, name) ->
                        // As wide as the player, running out into the page.
                        Box(Modifier.fillMaxWidth().height(wideCover).graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }.drawWithContent { drawContent(); drawRect(Brush.verticalGradient(0.7f to Color.Black, 1f to Color.Transparent), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn) }, Alignment.Center) {
                            Box(Modifier.fillMaxSize().background(paint(name)))
                            if (art != null) Photo(art, true)
                        }
                    }
                        if (gallery) PlayerTop(vm, song, (if (close != null) Modifier.statusBarsPadding() else Modifier).padding(top = LocalTop.current + 2.dp), true, close)
                    }
                    else -> Crossfade(m.art to m.title, Modifier.padding(top = 12.dp), tween(400)) { (art, name) ->
                        Art(art, cover, Modifier.graphicsLayer { scaleX = breath; scaleY = breath }.shadow(28.dp, corner(cover), ambientColor = Color.Black, spotColor = Color.Black), name = name)
                    }
                }
                if (centred) Column(Modifier.fillMaxWidth().padding(EDGE, 14.dp, EDGE, 6.dp), Arrangement.spacedBy(2.dp), Alignment.CenterHorizontally) {
                    // As much room on the left as the heart takes on the right, so the title is in the middle.
                    Box(Modifier.fillMaxWidth(), Alignment.Center) { Box(Modifier.padding(horizontal = 40.dp)) { Title(m.title, TextAlign.Center) }; if (song != null) Heart(vm, song, Modifier.align(Alignment.CenterEnd).offset(x = 12.dp)) }
                    Line(who, MaterialTheme.typography.bodyLarge, MaterialTheme.colorScheme.onSurfaceVariant)
                } else Row(Modifier.padding(EDGE, 18.dp, EDGE, 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                        Title(m.title, if (centred) TextAlign.Center else TextAlign.Start)
                        Line(who, MaterialTheme.typography.bodyLarge, MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (song != null) Heart(vm, song, Modifier.offset(x = 12.dp))
                }
                Actions(vm, song, about, lyrics, Modifier.padding(top = 6.dp, bottom = 8.dp)) { lyrics = it }
                SeekLine(vm, Modifier.padding(horizontal = EDGE))
                Row(Modifier.fillMaxWidth().padding(EDGE - 12.dp, 4.dp, EDGE - 12.dp, 18.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Stay(n.shuffle, Icons.Default.Shuffle, "Shuffle", vm::toggleShuffle)
                    IconButton(vm::previous) { Icon(Icons.Default.SkipPrevious, "Previous", Modifier.size(38.dp)) }
                    if (long) Jump(Icons.Default.Replay, "15", "15 seconds back", vm::back15)
                    FilledIconButton(vm::toggle, Modifier.size(72.dp)) { if (n.loading) CircularProgressIndicator(Modifier.size(32.dp), LocalContentColor.current) else Icon(if (n.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (n.playing) "Pause" else "Play", Modifier.size(40.dp)) }
                    if (long) Jump(Icons.Default.Refresh, "30", "30 seconds forward", vm::on30)
                    IconButton(vm::next) { Icon(Icons.Default.SkipNext, "Next", Modifier.size(38.dp)) }
                    Stay(n.repeat != Repeat.OFF, if (n.repeat == Repeat.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat, "Repeat", vm::cycleRepeat)
                }
                Text("Up next", Modifier.fillMaxWidth().padding(EDGE, 8.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            items(order.order, key = { it }) { k ->
                val i = k as Int
                val q = n.queue.getOrNull(i) ?: return@items
                Row(Modifier.dragged(order, k).fillMaxWidth().background(if (order.held == k) tint else Color.Transparent).clickable { vm.jump(i) }.padding(start = EDGE, top = 6.dp, bottom = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    SongArt(vm, q.key, q.art, q.title, 44.dp, on = i == n.index)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { Text(q.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (i == n.index) FontWeight.Bold else FontWeight.Normal); Line(q.artist, MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant) }
                    IconButton({ vm.removeFromQueue(i) }) { Icon(Icons.Default.Close, "Remove ${q.title}") }
                    Handle(order, k, q.title)
                }
            }
        }
    } }
}
