package app.sonora.player

import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch

/** True when there is room for the sidebar, as on the PC. */
val LocalWide = staticCompositionLocalOf { false }

/** The width in dp, from the pixels: right after a zoom, `maxWidth` still belongs to the size before. */
@Composable
fun BoxWithConstraintsScope.across() = with(androidx.compose.ui.platform.LocalDensity.current) { constraints.maxWidth.toDp() }

@Composable
fun Chip(on: Boolean, click: () -> Unit, text: String, icon: @Composable (() -> Unit)? = null, end: @Composable (() -> Unit)? = null) {
    val c = MaterialTheme.colorScheme
    Surface(click, shape = if (classic) RoundedCornerShape(8.dp) else CircleShape, color = if (!on) soft() else if (classic) c.onSurface else c.primary, contentColor = if (!on) c.onSurface else if (classic) c.surface else c.onPrimary) {
        Row(Modifier.heightIn(min = 36.dp).padding(horizontal = if (classic) 12.dp else 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            icon?.invoke()
            Text(text, maxLines = 1, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            end?.invoke()
        }
    }
}

@Composable
fun Chips(content: @Composable RowScope.() -> Unit) = Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically, content)

/** The first four covers of a list as one picture. */
@Composable
fun Mosaic(arts: List<String>, size: Dp, name: String = "") {
    val four = arts.distinct().take(4)
    if (four.size < 4) return Art(four.firstOrNull(), size, name = name)
    Column(Modifier.size(size).clip(corner(size))) {
        four.chunked(2).forEach { two -> Row(Modifier.weight(1f)) { two.forEach { AsyncImage(it, null, Modifier.weight(1f).fillMaxHeight(), contentScale = ContentScale.Crop) } } }
    }
}

/** A drawn cover for the lists that have no picture of their own. */
@Composable
fun Drawn(a: Auto, size: Dp) = Box(Modifier.size(size).clip(corner(size)).then(if (classic) Modifier.background(Brush.verticalGradient(a.old)) else Modifier.background(a.colour)), Alignment.Center) {
    Icon(a.icon, null, Modifier.size(size * if (classic) 0.5f else 0.4f), Color.White)
}

/** The lists that fill themselves. */
class Auto(val id: Long, val name: String, val icon: ImageVector, val colour: Color, val old: List<Color>)
val AUTO = listOf(
    Auto(-1, "Liked songs", Icons.Default.ThumbUp, Color(0xFFB3263E), listOf(Color(0xFF8B6CF6), Color(0xFFFB64B6))),
    Auto(-2, "Recently played", Icons.Default.History, Color(0xFF2F5D8A), listOf(Color(0xFF0EA5E9), Color(0xFF2563EB))),
    Auto(-3, "Most played", Icons.AutoMirrored.Filled.TrendingUp, Color(0xFFB5622A), listOf(Color(0xFFF97316), Color(0xFFE11D48))),
    Auto(-5, "Forgotten favourites", Icons.Default.Restore, Color(0xFF56507A), listOf(Color(0xFFA855F7), Color(0xFF4338CA))),
    Auto(-4, "Downloaded songs", Icons.Default.Download, Color(0xFF2E7257), listOf(Color(0xFF10B981), Color(0xFF0F766E))),
)
fun PlayerVm.auto(id: Long) = when (id) { -1L -> liked; -2L -> recent; -5L -> forgotten; -4L -> downloads.values.filter { it.state == Download.DONE }.map { it.key }; else -> most }

@Composable
private fun Cover(size: Dp, title: String, sub: String, round: Boolean = false, click: () -> Unit, menu: (() -> Unit)? = null, art: @Composable () -> Unit) {
    Column(Modifier.width(size).card(menu, click, RoundedCornerShape(8.dp)), horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start) {
        Box {
            art()
            if (menu != null) IconButton(menu, Modifier.align(Alignment.TopEnd)) {
                Icon(Icons.Default.MoreVert, "More options for $title", Modifier.background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(4.dp), Color.White)
            }
        }
        val align = if (round) androidx.compose.ui.text.style.TextAlign.Center else null
        Text(title, Modifier.padding(top = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, textAlign = align)
        if (sub.isNotEmpty()) Text(sub, Modifier.padding(bottom = 4.dp), MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, textAlign = align)
    }
}

@Composable
private fun TileCover(vm: PlayerVm, t: Tile, all: List<Tile>, size: Dp, menu: (Song) -> Unit) =
    Cover(size, t.title, t.sub, t.round, { vm.go(t, all) }, t.song?.let { s -> { menu(s) } }) { SongArt(vm, t.song?.key, t.art, t.title, size, t.round) }

/** Plays a song together with the songs around it, or opens the page. */
fun PlayerVm.go(t: Tile, around: List<Tile>) {
    if (t.song == null) { t.page?.let { open(Place.Online(it)) }; return }
    val list = around.mapNotNull { it.song }.distinctBy { it.key }
    play(list, list.indexOfFirst { it.key == t.song.key }.coerceAtLeast(0))
}

@Composable
fun TileRow(vm: PlayerVm, t: Tile, all: List<Tile>, menu: (Song) -> Unit) {
    val s = t.song ?: return TileLine(vm, t, Modifier.clickable { vm.go(t, all) }, null)
    Swipe(Icons.Default.AddToQueue, { vm.enqueue(s) }) { TileLine(vm, t, Modifier.song(vm, s, { menu(s) }) { vm.go(t, all) }, if (vm.picked.isEmpty()) ({ menu(s) }) else null) }
}

@Composable
private fun TileLine(vm: PlayerVm, t: Tile, act: Modifier, menu: (() -> Unit)?) {
    val on = t.song != null && vm.now.key == t.song.key
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).then(act).padding(start = 16.dp, top = 6.dp, bottom = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Ticked(t.song != null && t.song.key in vm.picked, 56.dp) { SongArt(vm, t.song?.key, t.art, t.title, 56.dp, t.round) }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Line(t.title, MaterialTheme.typography.bodyLarge, if (on) MaterialTheme.colorScheme.primary else Color.Unspecified)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (t.avatar != null) AsyncImage(t.avatar, null, Modifier.padding(end = 6.dp).size(18.dp).clip(CircleShape))
                val state = t.song?.let { vm.downloads[it.key]?.state }
                if (state == Download.DONE) Icon(Icons.Default.DownloadDone, "Downloaded", Modifier.padding(end = 4.dp).size(16.dp), MaterialTheme.colorScheme.primary)
                Line(t.sub, MaterialTheme.typography.bodyMedium, MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (menu != null) IconButton(menu) { Icon(Icons.Default.MoreVert, "More options for ${t.title}") }
    }
}

@Composable
private fun ShelfTitle(title: String, small: String?, state: LazyListState?, more: (() -> Unit)?) {
    val scope = rememberCoroutineScope()
    Row(Modifier.fillMaxWidth().then(if (classic) Modifier else Modifier.heightIn(min = 84.dp)).padding(16.dp, 24.dp, 8.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            if (small != null) Line(small.uppercase(), MaterialTheme.typography.labelMedium, MaterialTheme.colorScheme.onSurfaceVariant)
            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = if (LocalWide.current) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        if (more != null && classic) OutlinedButton(more, contentPadding = PaddingValues(horizontal = 14.dp), modifier = Modifier.height(34.dp)) { Text("More") }
        else if (more != null) TextButton(more, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)) { Text("See all") }
        // A mouse cannot swipe. A touchpad can: see Sideways.kt.
        if (!Platform.mobile && state != null) {
            IconButton({ scope.launch { state.animateScrollToItem((state.firstVisibleItemIndex - 4).coerceAtLeast(0)) } }, enabled = state.canScrollBackward) { Icon(Icons.Default.ChevronLeft, "Back in $title") }
            IconButton({ scope.launch { state.animateScrollToItem(state.firstVisibleItemIndex + 4) } }, enabled = state.canScrollForward) { Icon(Icons.Default.ChevronRight, "On in $title") }
        }
    }
}

@Composable
private fun Cards(vm: PlayerVm, title: String, tiles: List<Tile>, menu: (Song) -> Unit, small: String? = null, more: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    val state = rememberLazyListState()
    val size = if (LocalWide.current) 176.dp else 148.dp
    Column(modifier) {
        if (title.isNotEmpty()) ShelfTitle(title, small, state, more)
        LazyRow(state = state, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) { items(tiles) { TileCover(vm, it, tiles, size, menu) } }
    }
}

/** The best match, with what else might be meant beside or below it. */
@Composable
private fun Top(vm: PlayerVm, tiles: List<Tile>, menu: (Song) -> Unit) {
    val t = tiles[0]
    val rest = tiles.drop(1)
    val c = MaterialTheme.colorScheme
    @Composable fun best(m: Modifier) = Row(m.clickable { vm.go(t, tiles) }.padding(20.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
        Art(t.art, if (LocalWide.current) 132.dp else 96.dp, round = t.round, name = t.title)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(t.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(t.sub, color = c.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Pill(Icons.Default.PlayArrow, "Play", true) { if (t.song != null) vm.go(t, tiles) else t.page?.let { vm.playPage(it) } }
        }
    }
    @Composable fun others(m: Modifier) = Column(m.padding(vertical = 8.dp)) {
        Text("YOU MAY ALSO BE INTERESTED IN", Modifier.padding(16.dp, 4.dp), c.onSurfaceVariant, maxLines = 1, style = MaterialTheme.typography.labelMedium)
        rest.forEach { TileRow(vm, it, rest, menu) }
    }
    val box = Modifier.fillMaxWidth().padding(16.dp, 8.dp).clip(RoundedCornerShape(12.dp)).then(if (classic) Modifier.background(Brush.verticalGradient(listOf(c.primaryContainer, c.surfaceContainer))) else Modifier.background(rememberTint(t.art, paint(t.title)).copy(alpha = 0.85f)))
    // Side by side only where both have room: an open player can leave little of a wide window.
    BoxWithConstraints { val room = with(androidx.compose.ui.platform.LocalDensity.current) { constraints.maxWidth.toDp() }; when {
        rest.isEmpty() -> best(box)
        room >= 640.dp -> Row(box, verticalAlignment = Alignment.CenterVertically) { best(Modifier.weight(1f)); others(Modifier.weight(1f).background(Color.Black.copy(alpha = 0.12f))) }
        else -> Column(box) { best(Modifier.fillMaxWidth()); others(Modifier) }
    } }
}

@Composable
fun Pill(icon: ImageVector, text: String, strong: Boolean = false, click: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Button(click, colors = if (strong) (if (classic) ButtonDefaults.buttonColors(c.onSurface, c.surface) else ButtonDefaults.buttonColors(c.primary, c.onPrimary)) else ButtonDefaults.buttonColors(soft(true), c.onSurface), contentPadding = PaddingValues(start = 14.dp, end = 18.dp)) {
        Icon(icon, null, Modifier.padding(end = 6.dp).size(20.dp)); Text(text, maxLines = 1, softWrap = false)
    }
}

/** Lays covers out in as many columns as fit. Only the visible lines are built. */
private fun <T> LazyListScope.grid(all: List<T>, columns: Int, cell: @Composable (T) -> Unit) = items(all.chunked(columns)) { line ->
    Row(Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 18.dp), Arrangement.spacedBy(16.dp)) { line.forEach { cell(it) } }
}

private fun LazyListScope.shelves(vm: PlayerVm, all: List<Shelf>, columns: Int, size: Dp, menu: (Song) -> Unit) = all.forEach { s ->
    val more = s.more?.let { r -> { vm.open(Place.Online(r)) } }
    when (s.kind) {
        "top" -> item { Top(vm, s.tiles, menu) }
        "cards" -> item { Cards(vm, s.title, s.tiles, menu, more = more) }
        "grid" -> { if (s.title.isNotEmpty()) item { ShelfTitle(s.title, null, null, more) }; grid(s.tiles, columns) { TileCover(vm, it, s.tiles, size, menu) } }
        "buttons" -> item {
            if (s.title.isNotEmpty()) ShelfTitle(s.title, null, null, more)
            if (classic) return@item FlowRow(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp), Arrangement.spacedBy(10.dp)) {
                (if (more != null) s.tiles.take(16) else s.tiles).forEach { t -> Chip(false, { vm.go(t, s.tiles) }, t.title) }
            }
            // Plain coloured cards, as many beside each other as fit.
            val wide = LocalWide.current; val violet = LocalStyle.current == Style.Studio
            val gallery = LocalStyle.current == Style.Gallery
            // Gallery puts covers of the other shelves behind the names, in the colour of the card.
            val covers = if (gallery) remember(all) { all.filter { it.kind == "cards" }.flatMap { it.tiles }.mapNotNull { it.art }.distinct() } else emptyList()
            val row = if (violet) (if (wide) 4 else 3) else if (wide) 5 else 2
            FlowRow(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp), Arrangement.spacedBy(10.dp), maxItemsInEachRow = row) {
                val shown = if (more != null) s.tiles.take(if (violet) row * 3 else if (wide) 10 else 8) else s.tiles
                shown.forEachIndexed { i, t ->
                    if (gallery) return@forEachIndexed Box(Modifier.weight(1f).height(if (wide) 104.dp else 88.dp).clip(RoundedCornerShape(10.dp)).background(paint(t.title)).clickable { vm.go(t, s.tiles) }) {
                        covers.getOrNull(i % covers.size.coerceAtLeast(1))?.let { art -> AsyncImage(remember(art) { picture(sharp(art) ?: art) }, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop, alpha = 0.75f, colorFilter = remember { androidx.compose.ui.graphics.ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(0f) }) }) }
                        Box(Modifier.matchParentSize().background(paint(t.title).copy(alpha = 0.5f)))
                        Box(Modifier.matchParentSize().background(Brush.verticalGradient(0.3f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.65f))))
                        Text(t.title, Modifier.align(Alignment.BottomStart).padding(12.dp, 10.dp), Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                    Box(Modifier.weight(1f).height(if (violet) 96.dp else if (wide) 76.dp else 62.dp).clip(RoundedCornerShape(6.dp)).background(paint(t.title)).clickable { vm.go(t, s.tiles) }.padding(14.dp, 10.dp), if (violet) Alignment.BottomStart else Alignment.TopStart) {
                        Text(t.title, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                }
                // The last line keeps its cards as wide as the others.
                repeat((row - shown.size % row) % row) { Spacer(Modifier.weight(1f)) }
            }
        }
        else -> { if (s.title.isNotEmpty()) item { ShelfTitle(s.title, null, null, more) }; items(s.tiles) { TileRow(vm, it, s.tiles, menu) } }
    }
}

/** Shows shelves of any kind, and asks for more when the end comes into view. */
@Composable
fun Shelves(vm: PlayerVm, page: Sheet?, fetch: () -> Unit, glow: Color? = null, first: LazyListScope.() -> Unit = {}) {
    val all = page?.shelves.orEmpty()
    val more = page?.more == true && page.stuck == null
    var menu by remember { mutableStateOf<Song?>(null) }
    val state = rememberLazyListState()
    val near by remember { derivedStateOf { state.layoutInfo.let { l -> (l.visibleItemsInfo.lastOrNull()?.index ?: 0) >= l.totalItemsCount - 6 } } }
    LaunchedEffect(near, all, more) { if (near && more) fetch() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val maxWidth = across()
        val aim = if (LocalWide.current) 184.dp else 158.dp
        val columns = ((maxWidth - 16.dp) / aim).toInt().coerceAtLeast(2)
        val size = (maxWidth - 16.dp) / columns - 16.dp
        if (glow != null && classic) Upward(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f), 300.dp)
        else if (glow != null) Glow(glow, state)
        LazyColumn(Modifier.fillMaxSize(), state, PaddingValues(bottom = 24.dp)) {
            first()
            shelves(vm, all, columns, size) { menu = it }
            if (more) item { Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp)) } }
            page?.stuck?.let { why ->
                item { Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) { Text("The rest could not be loaded. $why", Modifier.weight(1f, false)); Button(fetch) { Text("Try again") } } }
            }
        }
        ListScrollbar(state, Modifier.align(Alignment.CenterEnd))
    }
    menu?.let { SongMenu(vm, it, null) { menu = null } }
}

@Composable
fun HomeScreen(vm: PlayerVm) {
    var mood by rememberSaveable { mutableStateOf<String?>(null) }
    val home = vm.pages[Music.HOME]
    LaunchedEffect(Unit) { vm.load(Music.HOME) }
    LaunchedEffect(vm.byKey.isEmpty()) { vm.suggest(); if (vm.byKey.isNotEmpty()) vm.daily() }
    val chips = (home as? Load.Ready)?.sheet?.chips.orEmpty()
    val page = chips.find { it.first == mood }?.second ?: Music.HOME
    LaunchedEffect(page) { vm.load(page) }
    val load = vm.pages[page]
    val sheet = (load as? Load.Ready)?.sheet
    val again = remember(vm.recent, vm.byKey) { vm.resolve(vm.recent).take(20).map(Music::tile) }
    var menu by remember { mutableStateOf<Song?>(null) }
    val hour = remember { java.time.LocalTime.now().hour }
    val old = classic; val style = vm.style; val broad = LocalWide.current
    Shelves(vm, sheet, { vm.morePage(page) }, if (old) Color.Black else null) {
        if (!old) item {
            // The cover of this song is the picture behind the page.
            val song = vm.now.item?.let { it.title to it.artist } ?: vm.recent.firstNotNullOfOrNull { vm.byKey[it] }?.let { it.title to it.artist }
            Column(Modifier.fillMaxWidth().padding(16.dp, if (!style.scenic) 12.dp else if (style == Style.Dusk) 28.dp else if (LocalWide.current) 56.dp else 44.dp, 16.dp, 12.dp), Arrangement.spacedBy(4.dp)) {
                Text(greeting(hour), style = if (LocalWide.current) MaterialTheme.typography.displaySmall else MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                if (song != null) Line((if (vm.now.playing) "Playing " else "Last played: ") + song.first + " • " + song.second, MaterialTheme.typography.bodyLarge)
                if (style == Style.Studio) Button({ vm.anything() }, Modifier.padding(top = 12.dp), colors = ButtonDefaults.buttonColors(Color.White, Color(0xFF15151B)), contentPadding = PaddingValues(20.dp, 12.dp)) { Icon(Icons.Default.PlayArrow, null, Modifier.padding(end = 8.dp)); Text("Play something", fontWeight = FontWeight.Bold) }
            }
        }
        if (chips.isNotEmpty()) item { Chips { chips.forEach { (name, _) -> Chip(mood == name, { mood = if (mood == name) null else name }, name) } } }
        if (page == Music.HOME) {
            // Dusk starts with one large list.
            if (style == Style.Dusk) vm.mixes.firstOrNull()?.let { m -> item { Featured(vm, "Made for you", m.name, m.about, m.songs.firstOrNull { it.art != null }?.art, "Play", { vm.play(m.songs) }) { vm.open(Place.Daily(m.name)) } } }
            val pair = style == Style.Gallery && broad && again.size > 2 && vm.mixes.isNotEmpty()
            if (style == Style.Gallery && !broad) again.firstOrNull()?.let { t -> item { Featured(vm, "Continue listening", t.title, t.sub, t.art, "Play", { vm.go(t, again) }) { vm.go(t, again) } } }
            @Composable fun mixes(modifier: Modifier = Modifier) {
                val size = if (LocalWide.current) 176.dp else 148.dp
                Column(modifier) {
                    val row = rememberLazyListState()
                    ShelfTitle("Made for you", null, row, null)
                    LazyRow(state = row, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) { items(vm.mixes) { m -> Cover(size, m.name, m.about, click = { vm.open(Place.Daily(m.name)) }) { Mosaic(m.songs.mapNotNull { it.art }, size) } } }
                }
            }
            // Gallery has these two beside each other on the PC.
            if (pair) item { Row { Cards(vm, "Listen again", again, { menu = it }, modifier = Modifier.weight(1f)); mixes(Modifier.weight(1f)) } }
            else {
                if (again.isNotEmpty()) item { Cards(vm, "Listen again", again, { menu = it }) }
                if (vm.mixes.isNotEmpty()) item { mixes() }
            }
            if (vm.releases.isNotEmpty()) item { Cards(vm, "New from your artists", vm.releases.map { Tile(it.title, "${it.artist} • ${it.sub}", it.art, false, null, it.page) }, { menu = it }) }
            if (vm.forgotten.isNotEmpty()) item { Cards(vm, "Forgotten favourites", vm.resolve(vm.forgotten).take(20).map(Music::tile), { menu = it }, small = "Not played for a while") }
            vm.similar?.let { (seed, songs) -> if (songs.isNotEmpty()) item { Cards(vm, seed.title, songs.map(Music::tile), { menu = it }, small = "Similar to") } }
        }
        when (load) {
            is Load.Failed -> item { Notice(load.message) { vm.load(page) } }
            is Load.Ready -> {}
            else -> item { Waiting(cards = true) }
        }
    }
    menu?.let { SongMenu(vm, it, null) { menu = null } }
}

@Composable
private fun Notice(text: String, again: () -> Unit) = Column(Modifier.fillMaxWidth().padding(32.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
    Icon(Icons.Default.CloudOff, null, Modifier.size(48.dp), MaterialTheme.colorScheme.primary)
    Text(text)
    Text("Your own music is under Downloads.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    Button(again) { Text("Try again") }
}

/** One album or list, large, on its own cover. */
@Composable
private fun Featured(vm: PlayerVm, label: String, title: String, sub: String, art: String?, act: String, play: () -> Unit, open: () -> Unit) {
    val wide = LocalWide.current
    val tint = rememberTint(art, paint(title))
    OnTint(tint) { Box(Modifier.fillMaxWidth().padding(16.dp, 8.dp).height(if (wide) 220.dp else 196.dp).clip(RoundedCornerShape(12.dp)).background(tint).clickable(onClick = open)) {
        MaterialTheme(MaterialTheme.colorScheme.copy(background = tint), typography = MaterialTheme.typography) { if (vm.style.scenic) Backdrop(art, 0.8f, 1.5f) }
        Row(Modifier.fillMaxSize().padding(20.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = if (wide) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Line(sub, MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                Pill(Icons.Default.PlayArrow, act, true, play)
            }
            Art(art, if (wide) 180.dp else 124.dp, name = title)
        }
    } }
}

@Composable
fun ExploreScreen(vm: PlayerVm) {
    LaunchedEffect(Unit) { vm.load(Music.EXPLORE) }
    when (val l = vm.pages[Music.EXPLORE]) {
        is Load.Ready -> Shelves(vm, l.sheet, { vm.morePage(Music.EXPLORE) }) { item { Header("Explore"); if (!classic) l.sheet.shelves.firstNotNullOfOrNull { s -> s.tiles.firstOrNull { it.page != null && it.art != null } }?.let { t -> Featured(vm, "New release", t.title, t.sub, t.art, "Play album", { t.page?.let(vm::playPage) }) { vm.go(t, listOf(t)) } } } }
        is Load.Failed -> Column { Header("Explore"); Notice(l.message) { vm.load(Music.EXPLORE) } }
        else -> Column { Header("Explore"); Waiting(cards = true) }
    }
}

/** The heading of a playlist, album, artist or podcast. */
@Composable
private fun Heading(title: String, sub: String, about: String = "", art: @Composable (Dp) -> Unit, actions: @Composable FlowRowScope.() -> Unit) {
    val wide = LocalWide.current
    var all by remember { mutableStateOf(false) }
    @Composable fun words() = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, maxLines = 3, overflow = TextOverflow.Ellipsis, style = if (wide) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        if (sub.isNotEmpty()) Text(sub, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (about.isNotEmpty()) Text(about, Modifier.clickable { all = !all }, MaterialTheme.colorScheme.onSurfaceVariant, maxLines = if (all) 60 else 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically, content = actions)
    }
    if (wide) Row(Modifier.padding(16.dp, 8.dp, 16.dp, 20.dp), Arrangement.spacedBy(28.dp), Alignment.CenterVertically) { art(200.dp); words() }
    else Column(Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 12.dp), Arrangement.spacedBy(14.dp)) { Box(Modifier.fillMaxWidth(), Alignment.Center) { if (classic) art(180.dp) else Box(Modifier.shadow(20.dp, RoundedCornerShape(10.dp), ambientColor = Color.Black, spotColor = Color.Black)) { art(208.dp) } }; words() }
}

@Composable
private fun Back(vm: PlayerVm) = IconButton(vm::back, Modifier.padding(4.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }

@Composable
fun PageScreen(vm: PlayerVm, page: Ref) {
    when (val l = vm.pages[page]) {
        is Load.Failed -> Column { Back(vm); Notice(l.message) { vm.load(page) } }
        is Load.Ready -> {
            val s = l.sheet
            val list = s.songs
            Shelves(vm, s, { vm.morePage(page) }, if (s.title.isEmpty()) null else rememberTint(s.art ?: list.firstOrNull()?.art, paint(s.title))) {
                item {
                    Back(vm)
                    if (s.title.isNotEmpty()) Heading(s.title, s.sub, s.about, { if (s.art != null) Art(s.art, it, round = s.round || page.id.startsWith("UC"), name = s.title) else Mosaic(list.mapNotNull { x -> x.art }, it, s.title) }) {
                        if (list.isNotEmpty()) {
                            Pill(Icons.Default.PlayArrow, "Play", true) { vm.playSheet(page) }
                            Pill(Icons.Default.Shuffle, "Shuffle") { vm.playSheet(page, shuffle = true) }
                        }
                        if (Music.keepable(page)) {
                            val kept = vm.isSaved(page)
                            Pill(if (kept) Icons.Default.BookmarkAdded else Icons.Default.BookmarkAdd, if (kept) "Saved" else "Save") { vm.toggleSaved(page, s) }
                        }
                        if (list.isNotEmpty() && !page.id.startsWith("UC")) {
                            Pill(Icons.Default.LibraryAdd, "Add to my playlists") { vm.whole(page) { vm.createPlaylist(it.title.take(100), it.songs, page.id); Messages.show("Added to your playlists: ${songs(it.songs.size)}.") } }
                            Pill(Icons.Default.Download, "Download all") { vm.whole(page) { vm.download("o:${page.id}", it.title.take(100), it.songs) } }
                        }
                    }
                }
                l.old?.let { o -> item {
                    Column(Modifier.padding(16.dp, 4.dp, 16.dp, 12.dp).widthIn(max = 860.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(soft()).padding(16.dp, 12.dp), Arrangement.spacedBy(8.dp)) {
                        Text(o.text, style = MaterialTheme.typography.bodyMedium)
                        if (o.lost) Pill(Icons.Default.LibraryAdd, "Keep as my own playlist", true) { vm.rescuePage(page) } else Pill(Icons.Default.Refresh, "Try again") { vm.load(page) }
                    }
                } }
                vm.batch("o:${page.id}")?.let { b -> item { DownloadBar(vm, listOf(b), s.title, Modifier.padding(16.dp, 4.dp)) } }
                if (s.shelves.isEmpty()) item { Text("Nothing here.", Modifier.padding(24.dp)) }
            }
        }
        else -> Column { Back(vm); Waiting(cards = false) }
    }
}

@Composable
fun MixScreen(vm: PlayerVm, name: String) {
    val m = vm.mixes.find { it.name == name } ?: return LaunchedEffect(Unit) { vm.drop(Place.Daily(name)) }
    Songs(vm, m.songs, bar = false, glow = rememberTint(m.songs.firstOrNull()?.art, paint(m.name))) {
        Back(vm)
        Heading(m.name, "Made for you • " + songs(m.songs.size), "${m.about}. A new one every day.", { Mosaic(m.songs.mapNotNull { it.art }, it) }) {
            Pill(Icons.Default.PlayArrow, "Play", true) { vm.play(m.songs) }
            Pill(Icons.Default.Shuffle, "Shuffle") { vm.play(m.songs, shuffle = true) }
            Pill(Icons.Default.LibraryAdd, "Add to my playlists") { vm.createPlaylist(m.name, m.songs); Messages.show("Added to your playlists: ${songs(m.songs.size)}.") }
        }
    }
}

@Composable
fun MyListScreen(vm: PlayerVm, id: Long) {
    var renaming by remember { mutableStateOf(false) }
    var lost by remember(id) { mutableStateOf<List<String>>(emptyList()) }
    val mine = vm.playlists.find { it.id == id }
    val auto = AUTO.find { it.id == id }
    LaunchedEffect(id) { vm.reload() }
    LaunchedEffect(id, vm.playlists) { if (id > 0) vm.missing(id) { lost = it } }
    // Deleted here or on the other device.
    if (mine == null && auto == null) { LaunchedEffect(Unit) { vm.drop(Place.Mine(id)) }; return }
    val find = rememberFinder(vm, "list$id")
    val all = vm.resolve(mine?.keys ?: vm.auto(id))
    val list = remember(all, find.text, find.how) { find.apply(all) }
    val name = mine?.name ?: auto!!.name
    val job = if (id > 0) "p:$id" else "a:$id"
    val batch = vm.batch(job)
    val picture = rememberFilePicker(true) { f -> if (mine != null) vm.cover(mine, f) }
    var more by remember { mutableStateOf(false) }
    Songs(vm, list, mine, bar = false, sortable = mine != null && find.own, glow = rememberTint(if (auto != null) null else mine?.art ?: all.firstOrNull { it.art != null }?.art, auto?.colour ?: paint(name))) {
        Back(vm)
        Heading(name, (if (mine != null) "Playlist • " else "Auto playlist • ") + songs(all.size), art = { if (mine != null) PlaylistArt(vm, mine, it) else Drawn(auto!!, it) }) {
            if (list.isNotEmpty()) {
                Pill(Icons.Default.PlayArrow, "Play", true) { vm.play(list) }
                Pill(Icons.Default.Shuffle, "Shuffle") { vm.play(list, shuffle = true) }
                if (batch == null && id != -4L && all.any { it.online }) IconButton({ vm.download(job, name, all) }) { Icon(Icons.Default.Download, "Download all") }
            }
            if (mine != null || id == -1L) Box {
                IconButton({ more = true }) { Icon(Icons.Default.MoreVert, "More options for $name") }
                DropdownMenu(more, { more = false }) {
                    @Composable fun entry(icon: ImageVector, text: String, act: () -> Unit) = DropdownMenuItem({ Text(text) }, { more = false; act() }, leadingIcon = { Icon(icon, null) })
                    entry(Icons.Default.DownloadForOffline, if (batch?.auto == true) "Stop keeping it downloaded" else "Keep it downloaded") { vm.automatic(job, name, all, batch?.auto != true) }
                    entry(Icons.Default.AddToQueue, "Add to queue") { vm.enqueue(list) }
                    if (mine != null) {
                        entry(Icons.Default.PushPin, if (mine.pinned) "Unpin" else "Pin to the top") { vm.pin(mine) }
                        entry(Icons.Default.Image, "Choose cover picture") { picture() }
                        if (mine.art != null) entry(Icons.Default.HideImage, "Remove cover picture") { vm.cover(mine, null) }
                        if (mine.source != null) entry(Icons.Default.Sync, "Get new songs from the original") { vm.renew(mine) }
                        if (mine.mix != null) entry(Icons.Default.Sync, "Refresh from YouTube") { vm.over = Over.Refresh(id) }
                        if (all.size > 1) entry(Icons.Default.ContentCopy, "Find duplicates") { vm.over = Over.Twins(id) }
                        if (mine.source == null && mine.mix == null && all.isNotEmpty()) entry(Icons.Default.Build, "Repair from Spotify") { vm.over = Over.Repair(id) }
                        entry(Icons.Default.Edit, "Rename") { renaming = true }
                        entry(Icons.Default.Delete, "Delete") { vm.drop(Place.Mine(id)); vm.deletePlaylist(mine) }
                    }
                }
            }
        }
        if (batch != null) DownloadBar(vm, listOf(batch), name, Modifier.padding(16.dp, 4.dp))
        if (batch?.auto == true) Text("Kept downloaded: new songs are fetched on Wi-Fi.", Modifier.padding(20.dp, 2.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        if (lost.isNotEmpty()) Text("Not found: " + lost.joinToString(", "), Modifier.padding(16.dp, 4.dp), maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        if (all.size > 1) Tools(find)
        if (list.isEmpty()) Text(if (all.isEmpty()) "Nothing here yet." else "Nothing matches.", Modifier.padding(16.dp))
    }
    if (mine != null && renaming) NameDialog("Rename playlist", mine.name, { renaming = false }) { vm.renamePlaylist(mine.id, it) }
}

private val SHELVES = listOf("Playlists" to "VL", "Podcasts" to "MPSP", "Albums" to "MPREb_", "Artists" to "UC")

@Composable
fun LibraryScreen(vm: PlayerVm) {
    var only by rememberSaveable { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf(false) }
    var file by remember { mutableStateOf<PickedFile?>(null) }
    val pick = rememberFilePicker { file = it }
    var text by rememberSaveable { mutableStateOf("") }
    var how by remember { mutableIntStateOf(vm.sorting("library")) }
    var all by remember { mutableStateOf(false) }
    var bin by remember { mutableStateOf(false) }
    val lists = only == null || only == "Playlists"
    val saved = vm.saved.filter { s -> only == null || s.page.id.startsWith(SHELVES.first { it.first == only }.second) }
    class Cell(val title: String, val sub: String, val round: Boolean, val open: Place, val pinned: Boolean = false, val auto: Auto? = null, val art: @Composable (Dp) -> Unit)
    val cells = ((if (lists) AUTO.map { a -> Cell(a.name, "Auto playlist • " + songs(vm.resolve(vm.auto(a.id)).size), false, Place.Mine(a.id), auto = a) { Drawn(a, it) } } +
        vm.playlists.map { p -> val l = vm.resolve(p.keys); Cell(p.name, "Playlist • " + songs(l.size), false, Place.Mine(p.id), p.pinned) { PlaylistArt(vm, p, it) } } else emptyList()) +
        saved.map { s -> Cell(s.title, s.sub, s.round, Place.Online(s.page)) { Art(s.art, it, round = s.round, name = s.title) } })
        .filter { text.isBlank() || it.title.contains(text.trim(), true) }.let { l -> if (how == 1) l.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }) else l }.sortedBy { !it.pinned }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val maxWidth = across()
        val columns = ((maxWidth - 16.dp) / if (LocalWide.current) 184.dp else 158.dp).toInt().coerceAtLeast(2)
        val size = (maxWidth - 16.dp) / columns - 16.dp
        val state = rememberLazyListState()
        LazyColumn(Modifier.fillMaxSize(), state) {
            item {
                Header("Library")
                Chips { SHELVES.forEach { (name, _) -> Chip(only == name, { only = if (only == name) null else name }, name) } }
                FlowRow(Modifier.padding(16.dp, 4.dp, 16.dp, 8.dp), Arrangement.spacedBy(8.dp)) {
                    Pill(Icons.Default.Add, "New playlist") { naming = true }
                    Pill(Icons.Default.UploadFile, "Import from file") { pick() }
                    Pill(Icons.Default.Download, "Download my library") { all = true }
                    Pill(Icons.Default.Insights, "Listening recap") { vm.open(Place.Recap) }
                    if (vm.deleted.isNotEmpty()) Pill(Icons.Default.RestoreFromTrash, "Recently deleted") { bin = true }
                }
                Row(Modifier.padding(start = 16.dp, end = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    SearchBox(text, { text = it }, "Find in your library", Modifier.weight(1f).widthIn(max = 460.dp))
                    SortButton(listOf("Standard", "Name"), how) { how = it; vm.sort("library", it) }
                }
                if (cells.isEmpty()) Text(if (text.isNotBlank()) "Nothing matches." else "Nothing saved here yet. Open one in Search or Explore and press Save.", Modifier.padding(16.dp))
            }
            val style = vm.style
            if (style == Style.Studio) items(cells) { c ->
                // One below the other, with a small cover.
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { vm.open(c.open) }.padding(16.dp, 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    c.art(56.dp)
                    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) { Line(c.title, MaterialTheme.typography.bodyLarge); Line(c.sub, MaterialTheme.typography.bodyMedium, MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (c.pinned) Icon(Icons.Default.PushPin, "Pinned", Modifier.padding(end = 8.dp).size(16.dp), MaterialTheme.colorScheme.primary)
                }
                return@items
            }
            // Dusk shows the lists that fill themselves as large tiles.
            if (style == Style.Dusk) grid(cells.filter { it.auto != null }, columns) { c ->
                Column(Modifier.width(size).height(112.dp).clip(RoundedCornerShape(8.dp)).background(c.auto!!.colour).clickable { vm.open(c.open) }.padding(14.dp)) {
                    Icon(c.auto.icon, null, Modifier.size(28.dp), Color.White); Spacer(Modifier.weight(1f))
                    Line(c.title, MaterialTheme.typography.titleSmall, Color.White); Line(c.sub.substringAfter("• "), MaterialTheme.typography.bodySmall, Color.White.copy(alpha = 0.85f))
                }
            }
            // Gallery: wide pictures with a sign for the kind of list.
            if (style == Style.Gallery) return@LazyColumn grid(cells, columns) { c ->
                Column(Modifier.width(size).clip(RoundedCornerShape(10.dp)).clickable { vm.open(c.open) }) {
                    Box(Modifier.size(size, size * 0.72f).clip(RoundedCornerShape(10.dp)), Alignment.Center) {
                        Box(Modifier.requiredSize(size)) { c.art(size) }
                        if (c.auto == null) Icon(if (c.pinned) Icons.Default.PushPin else if (c.round) Icons.Default.Person else Icons.AutoMirrored.Filled.QueueMusic, if (c.pinned) "Pinned" else null, Modifier.align(Alignment.BottomStart).padding(8.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(6.dp).size(16.dp), Color.White)
                    }
                    Spacer(Modifier.height(8.dp)); Line(c.title, MaterialTheme.typography.titleSmall); Line(c.sub.substringAfter("• "), MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (style != Style.Studio) grid(if (style == Style.Dusk) cells.filter { it.auto == null } else cells, columns) { c -> Cover(size, c.title, c.sub, c.round, { vm.open(c.open) }) { c.art(size); if (c.pinned) Icon(Icons.Default.PushPin, "Pinned", Modifier.padding(8.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(5.dp).size(16.dp), Color.White) } }
        }
        ListScrollbar(state, Modifier.align(Alignment.CenterEnd))
    }
    if (naming) NameDialog("New playlist", "", { naming = false }) { vm.createPlaylist(it) }
    if (all) LibraryDownload(vm) { all = false }
    if (bin) AlertDialog({ bin = false }, { TextButton({ bin = false }) { Text("Close") } }, title = { Text("Recently deleted") }, text = {
        LazyColumn {
            item { Text("Playlists stay here for 30 days.", Modifier.padding(bottom = 8.dp)) }
            items(vm.deleted, key = { it.id }) { d ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Line(d.name, MaterialTheme.typography.bodyLarge); Text("${songs(d.songs)} • deleted ${ago(d.at)}", style = MaterialTheme.typography.bodySmall) }
                    TextButton({ vm.restore(d) }) { Text("Restore") }
                    IconButton({ vm.forget(d) }) { Icon(Icons.Default.DeleteForever, "Delete ${d.name} for good") }
                }
            }
            if (vm.deleted.isEmpty()) item { Text("Nothing here.") }
        }
    })
    file?.let { f ->
        AlertDialog({ file = null }, { TextButton({ vm.importFile(f, true); file = null }) { Text("Add and download") } }, title = { Text("Import playlist") },
            text = { Text("Works with a Google Takeout archive of YouTube Music (all playlists at once), and with playlist files from other services, whose songs are matched to YouTube Music. Long lists take a while and continue in the background.") }, dismissButton = { TextButton({ vm.importFile(f, false); file = null }) { Text("Add for online") } })
    }
}

/** Everything that plays without internet: music files on this device, and downloaded songs. */
@Composable
fun DownloadsScreen(vm: PlayerVm, access: Access) {
    var query by rememberSaveable { mutableStateOf("") }
    val view = vm.downloadsView
    var all by remember { mutableStateOf(false) }
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    BackPress(group != null) { group = null }
    val byArtist = view == 2
    val waiting = vm.downloads.values.count { it.state == Download.QUEUED }
    var how by remember { mutableIntStateOf(vm.sorting("downloads").coerceIn(DOWNLOAD_SORTS.indices)) }
    var groupsHow by remember { mutableIntStateOf(vm.sorting("download groups").coerceIn(GROUP_SORTS.indices)) }
    // Downloaded playlists do have an order of their own. That tab begins with it and remembers its own choice.
    var mixedHow by remember { mutableIntStateOf(vm.sorting("downloaded").coerceIn(0, DOWNLOAD_SORTS.size)) }
    @Composable fun sorter() = Row(Modifier.padding(start = 4.dp)) {
        if (view == 1) SortButton(listOf(SORTS[0]) + DOWNLOAD_SORTS, mixedHow) { mixedHow = it; vm.sort("downloaded", it) }
        else SortButton(DOWNLOAD_SORTS, how) { how = it; vm.sort("downloads", it) }
    }
    fun ordered(l: List<Song>) = if (view != 1) sortDownloads(l, how, vm.added) else if (mixedHow == 0) l else sortDownloads(l, mixedHow - 1, vm.added)
    val list = remember(vm.songs, vm.added, query, view, group, how, mixedHow) {
        val q = query.trim()
        ordered(vm.songs.filter {
            (q.isEmpty() || it.title.contains(q, true) || it.artist.contains(q, true) || it.album.contains(q, true)) && (view != 1 || it.online) &&
                (group == null || (if (byArtist) it.artist else it.album) == group)
        })
    }
    @Composable fun top() = Column {
        Header("Downloads")
        Text("Plays without internet: music on this ${if (Platform.mobile) "phone" else "PC"} and songs you downloaded." + if (waiting > 0) " ${songs(waiting)} on the way." else "",
            Modifier.padding(horizontal = 16.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Chips {
            listOf("Songs", "Downloaded", "Artists", "Albums").forEachIndexed { i, s -> Chip(view == i, { vm.downloadsView = i; group = null }, s) }
        }
        SearchBox(query, { query = it }, "Find in your music", Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 8.dp))
        if (!access.granted) Row(Modifier.padding(16.dp, 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text("Allow access to music so Sonora can find the songs on this phone.", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Button(access.request) { Text("Allow access") }
            TextButton(access.openSettings) { Text("Open settings") }
        }
        group?.let { g ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ group = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Line(g, MaterialTheme.typography.titleLarge)
            }
        }
        if (vm.loading) Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { CircularProgressIndicator() }
        else if (list.isEmpty() && (view != 1 || vm.batches.isEmpty() || query.isNotBlank())) Text(when { query.isNotBlank() -> "Nothing matches."; !access.granted && view != 1 -> ""; view == 1 -> "No downloaded songs yet. Use Download in the menu of any online song."; else -> Platform.emptyLibrary }, Modifier.padding(16.dp, 24.dp))
    }
    val (groups, singles) = remember(vm.batches) { once(vm.batches) }
    if (vm.wish == "cancel downloads") EndDownload(vm, vm.batches, "All downloads") { vm.wish = null }
    if (all) LibraryDownload(vm) { all = false }
    if (view == 1 && query.isBlank()) {
        var open by rememberSaveable { mutableStateOf<String?>(null) }
        var menu by remember { mutableStateOf<Song?>(null) }
        val state = rememberLazyListState()
        val alone = ordered(vm.resolve(singles.flatMap { it.keys }))
        Box {
            LazyColumn(Modifier.fillMaxSize(), state, PaddingValues(bottom = 24.dp)) {
                item { top() }
                item {
                    FlowRow(Modifier.padding(16.dp, 0.dp, 16.dp, 8.dp), Arrangement.spacedBy(8.dp)) {
                        if (list.isNotEmpty()) { Pill(Icons.Default.PlayArrow, "Play", true) { vm.play(list) }; Pill(Icons.Default.Shuffle, "Shuffle") { vm.play(list, shuffle = true) } }
                        Pill(Icons.Default.Download, "Download my library") { all = true }
                    }
                    if (vm.batches.size > 1) DownloadBar(vm, vm.batches, "all downloads", Modifier.padding(16.dp, 4.dp), "Everything")
                    if (list.size > 1) sorter()
                }
                if (groups.isNotEmpty()) item { ShelfTitle("Playlists", null, null, null) }
                groups.forEach { (b, own) ->
                    item(b.id) {
                        Row(Modifier.padding(16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            DownloadBar(vm, listOf(b), b.name, Modifier.weight(1f), b.name)
                            IconButton({ open = if (open == b.id) null else b.id }) { Icon(if (open == b.id) Icons.Default.ExpandLess else Icons.Default.ExpandMore, (if (open == b.id) "Hide" else "Show") + " songs of ${b.name}") }
                        }
                    }
                    if (open == b.id) {
                        val mine = ordered(vm.resolve(own))
                        items(mine, key = { b.id + it.key }) { s -> SongRow(vm, s, { menu = s }) { val whole = ordered(vm.resolve(b.keys)); vm.play(whole, whole.indexOfFirst { it.key == s.key }.coerceAtLeast(0)) } }
                        if (own.size < b.keys.size) item { Text("${songs(b.keys.size - own.size)} more of this list are shown under an older download above. They are stored only once.", Modifier.padding(20.dp, 6.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
                    }
                }
                if (alone.isNotEmpty()) { item { ShelfTitle("Single songs", null, null, null) }; items(alone, key = { it.key }) { s -> SongRow(vm, s, { menu = s }) { vm.play(alone, alone.indexOf(s)) } } }
            }
            ListScrollbar(state, Modifier.align(Alignment.CenterEnd))
        }
        menu?.let { SongMenu(vm, it, null) { menu = null } }
        return
    }
    if (view < 2 || group != null) return Songs(vm, list, null, tools = { sorter() }) { top() }
    val named = remember(list, view, groupsHow, vm.added) { sortGroups(list.groupBy { if (byArtist) it.artist else it.album }, groupsHow, vm.added) }
    LazyColumn(Modifier.fillMaxSize()) {
        item { top(); if (named.size > 1) Row(Modifier.padding(start = 4.dp)) { SortButton(GROUP_SORTS, groupsHow) { groupsHow = it; vm.sort("download groups", it) } } }
        items(named, key = { it.first }) { (name, songs) ->
            Row(Modifier.fillMaxWidth().clickable { group = name }.padding(16.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Art(songs[0].art, 56.dp, round = byArtist)
                Column(Modifier.padding(start = 14.dp)) { Line(name, MaterialTheme.typography.bodyLarge); Text(songs(songs.size), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}
