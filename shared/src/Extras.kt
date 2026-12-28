package app.sonora.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The sheets and pages around playlists: another song, repair, duplicates, mixes, the recap, backup and new versions.

/** A sheet with a name, what it is about, and its most important button in the corner. */
@Composable
private fun Sheeted(title: String, sub: String, close: () -> Unit, button: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    BackPress(true, close)
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) { Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold); Line(sub, MaterialTheme.typography.bodyMedium, MaterialTheme.colorScheme.onSurfaceVariant) }
            button()
        }
        content()
    }
}

@Composable
private fun Main(text: String, on: Boolean = true, act: () -> Unit) = Button(act, enabled = on, colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.surface)) { Text(text) }

@Composable
private fun Small(text: String, modifier: Modifier = Modifier.padding(20.dp, 8.dp)) = Text(text, modifier, MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

private fun about(s: Song) = listOf(s.artist, if (s.durationMs > 0) time(s.durationMs) else "").filter { it.isNotEmpty() }.joinToString(" • ")

@Composable
fun Overlay(vm: PlayerVm) {
    val close = { vm.over = null }
    fun list(id: Long) = vm.playlists.find { it.id == id }
    when (val o = vm.over) {
        is Over.Swap -> key(o) { SwapSheet(vm, o.song, o.playlist, close) }
        is Over.Repair -> list(o.playlist)?.let { RepairSheet(vm, it, close) }
        is Over.Twins -> list(o.playlist)?.let { TwinSheet(vm, it, close) }
        is Over.Refresh -> list(o.playlist)?.let { RefreshDialog(vm, it, close) }
        null -> {}
    }
}

// ---- Wrong song? Pick another

@Composable
private fun SwapSheet(vm: PlayerVm, s: Song, p: Playlist?, close: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var asked by remember { mutableStateOf<Pair<Wanted?, String>?>(null) }
    var found by remember { mutableStateOf<Pair<List<Song>, List<Song>>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { val w = vm.original(s, p); text = "${w.title} ${w.artist}".trim(); asked = w to text }
    var again by remember { mutableIntStateOf(0) }
    LaunchedEffect(asked, again) {
        val (w, t) = asked ?: return@LaunchedEffect
        found = null; problem = null
        try { found = vm.copies(s, w, t) } catch (e: Exception) { if (e is CancellationException) throw e; problem = Online.explain(e) }
    }
    fun go() { if (text.isNotBlank()) asked = null to text.trim() }
    Sheeted("Pick another song", "Instead of “${s.title}” by ${s.artist}", close) {
        SearchBox(text, { text = it }, "Search for the right song", Modifier.fillMaxWidth().padding(20.dp, 6.dp), done = ::go)
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(0.8f), contentPadding = PaddingValues(bottom = 24.dp)) {
            @Composable fun row(x: Song) = Row(Modifier.fillMaxWidth().clickable { close(); vm.swap(s, x, p) }.padding(20.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Art(x.art, 48.dp, name = x.title)
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) { Line(x.title); Line(about(x), MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant) }
                Icon(Icons.Default.SwapHoriz, "Use ${x.title}", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val f = found
            if (problem != null) item { Column(Modifier.fillMaxWidth().padding(32.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) { Text(problem!!, textAlign = TextAlign.Center); OutlinedButton({ again++ }) { Text("Try again") } } }
            else if (f == null) item { Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { CircularProgressIndicator() } }
            else if (f.first.isEmpty() && f.second.isEmpty()) item { Small("Nothing found. Try other words, for example only the title.") }
            else {
                items(f.first, key = { it.key }) { row(it) }
                if (f.second.isNotEmpty()) item { Text("Videos", Modifier.padding(20.dp, 14.dp, 20.dp, 4.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
                items(f.second, key = { it.key }) { row(it) }
            }
        }
    }
}

/** A row that can be ticked. `cover` is the picture in front. */
@Composable
private fun Tick(on: Boolean, title: String, sub: String, cover: Any?, note: String? = null, change: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox, onValueChange = change).padding(20.dp, 7.dp), verticalAlignment = Alignment.CenterVertically) {
    val c = MaterialTheme.colorScheme
    Art(cover, 48.dp, name = title)
    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
        Line(title); Line(sub, MaterialTheme.typography.bodySmall, c.onSurfaceVariant)
        if (note != null) Line(note, MaterialTheme.typography.bodySmall, c.primary)
    }
    Icon(if (on) Icons.Filled.CheckCircle else Icons.Outlined.Circle, null, tint = if (on) c.primary else c.onSurfaceVariant)
}

// ---- Repair from Spotify

@Composable
private fun RepairSheet(vm: PlayerVm, p: Playlist, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var link by rememberSaveable { mutableStateOf(p.spotify?.let { "https://open.spotify.com/$it" }.orEmpty()) }
    var plan by remember { mutableStateOf<Repair.Plan?>(null) }
    var problem by remember { mutableStateOf("") }
    var at by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    // Not read from `job`: an answer that comes at once is there before `job` is.
    var busy by remember { mutableStateOf(false) }
    val off = remember { mutableStateListOf<Repair.Change>() }
    fun start(file: PickedFile?) {
        if (busy) return
        problem = ""; at = null; busy = true
        job = scope.launch { val (found, why) = vm.compare(p, link, file) { n, all -> at = n to all }; plan = found; problem = why; busy = false }
    }
    val pick = rememberFilePicker { start(it) }
    val done = plan
    val left = done?.changes.orEmpty() - off.toSet()
    // Leaving the sheet stops the search. Nothing was changed until then.
    Sheeted("Repair from Spotify", p.name, close, { if (left.isNotEmpty()) Main("Change ${songs(left.size)}") { close(); vm.repair(p, left) } else if (done != null) Main("Done", act = close) }) {
        if (busy) Column(Modifier.fillMaxWidth().padding(20.dp, 16.dp, 20.dp, 32.dp), Arrangement.spacedBy(12.dp)) {
            val a = at
            if (a == null || a.second == 0) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ a.first.toFloat() / a.second }, Modifier.fillMaxWidth())
            Text(if (a == null) "Reading the original…" else "Checking songs that may be wrong: ${a.first} of ${a.second}")
            OutlinedButton({ job?.cancel(); busy = false; at = null }) { Text("Cancel") }
        }
        else if (done == null) Column(Modifier.fillMaxWidth().padding(20.dp, 4.dp, 20.dp, 32.dp), Arrangement.spacedBy(12.dp)) {
            Text(if (p.spotify == null) "Paste the link of the same playlist on Spotify. Sonora compares both and shows every change before anything is replaced." else "Sonora compares this playlist with its original and shows every change before anything is replaced.")
            OutlinedTextField(link, { link = it.trim() }, Modifier.fillMaxWidth().typing(), singleLine = true, label = { Text("Link of the Spotify playlist") }, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { if (link.isNotBlank()) start(null) }))
            if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Main("Compare", link.isNotBlank()) { start(null) }
                OutlinedButton({ pick() }) { Text("Use a playlist file") }
            }
            Small("Spotify shows only the first 100 songs behind a link. For a longer playlist, use the file of an export service.", Modifier)
        }
        else LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item { Small(when { done.changes.isEmpty() && done.lost.isEmpty() -> "All ${songs(done.total)} are right. Nothing to repair."; done.changes.isEmpty() -> "${done.right} of ${songs(done.total)} are right. For the others, nothing better was found."; else -> "${done.right} of ${songs(done.total)} are right. Untick what should stay as it is." }) }
            items(done.changes) { c -> Tick(c !in off, c.new.title, about(c.new), c.new.art, if (c.old == null) "Was missing" else "Instead of ${c.old.title} • ${c.old.artist}") { if (it) off -= c else off += c } }
            if (done.lost.isNotEmpty()) item { Small("Not found on YouTube Music: " + done.lost.joinToString(", ") { "${it.artist} – ${it.title}" }) }
        }
    }
}

// ---- Duplicates

@Composable
private fun TwinSheet(vm: PlayerVm, p: Playlist, close: () -> Unit) {
    var groups by remember { mutableStateOf<List<List<Match.Twin>>?>(null) }
    val off = remember { mutableStateListOf<String>() }
    LaunchedEffect(Unit) { val l = vm.resolve(p.keys); groups = withContext(Dispatchers.Default) { Match.twins(l) } }
    val g = groups
    Sheeted("Duplicates", p.name, close, { if (off.isNotEmpty()) Main("Remove ${songs(off.size)}") { val gone = vm.resolve(off.toList()); close(); vm.removeFrom(p, gone) } else if (g != null) Main("Done", act = close) }) {
        if (g == null) Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { CircularProgressIndicator() }
        else LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (g.isEmpty()) item { Small("No song is in this playlist twice.") } else {
                val extra = g.flatMap(Match::extra).map { it.key }
                item { Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Small(if (g.size == 1) "1 song is here more than once. Tick what should go." else "${g.size} songs are here more than once. Tick what should go.", Modifier.weight(1f).padding(20.dp, 8.dp))
                    if (extra.isNotEmpty()) TextButton({ if (off.containsAll(extra)) off.clear() else off += extra - off.toSet() }) { Text(if (off.containsAll(extra)) "Clear" else "Tick extra copies") }
                } }
                g.forEachIndexed { i, l ->
                    if (i > 0) item { HorizontalDivider(Modifier.padding(20.dp, 6.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)) }
                    items(l, key = { it.song.key }) { t -> val k = t.song.key
                        Tick(k in off, t.song.title, about(t.song) + if (vm.downloads[k]?.state == Download.DONE) " • Downloaded" else "", t.song.art, t.version.ifEmpty { null }) { if (it) off += k else off -= k }
                    }
                }
            }
        }
    }
}

// ---- Mixes

/** A whole number from 1 to 500. */
@Composable
fun NumberField(text: String, label: String, modifier: Modifier = Modifier, done: () -> Unit = {}, change: (String) -> Unit) {
    val wrong = MixLink.number(text) == null
    OutlinedTextField(text, change, modifier.typing(), singleLine = true, label = { Text(label) }, isError = wrong, supportingText = if (wrong) ({ Text(MixLink.ASK) }) else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { done() }))
}

/** Shown when a link to a mix was pasted. */
@Composable
fun MixCard(vm: PlayerVm, link: String) {
    var number by rememberSaveable(link) { mutableStateOf("${Prefs.mix()}") }
    val list = link.substringBefore(' '); val song = link.substringAfter(' ', "")
    fun go() { MixLink.number(number)?.let { vm.importMix(link, it) } }
    Message(Icons.Default.LibraryAdd, "YouTube mix found. It becomes a normal playlist that only changes when you want it to." + if (MixLink.personal(list)) " " + MixLink.PERSONAL else "") {
        NumberField(number, "Number of songs", Modifier.padding(top = 16.dp).width(240.dp), ::go) { number = it }
        Button(::go, Modifier.padding(top = 8.dp), enabled = MixLink.number(number) != null) { Text("Import as a playlist") }
        if (song.isNotEmpty()) OutlinedButton({ vm.submit("https://music.youtube.com/watch?v=$song") }) { Text("Only this song") }
    }
}

@Composable
private fun RefreshDialog(vm: PlayerVm, p: Playlist, close: () -> Unit) {
    var number by remember { mutableStateOf(p.mix?.substringBefore(' ')?.let(MixLink::number)?.toString() ?: "${Prefs.mix()}") }
    val n = MixLink.number(number)
    AlertDialog(close, { Column(horizontalAlignment = Alignment.End) {
        TextButton({ close(); vm.refreshMix(p, n!!, false) }, enabled = n != null) { Text("Add new songs") }
        TextButton({ close(); vm.refreshMix(p, n!!, true) }, enabled = n != null) { Text("Replace all") }
        TextButton(close) { Text("Cancel") }
    } }, title = { Text("Refresh from YouTube") }, text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("“Add new songs” keeps everything that is here. “Replace all” makes the playlist the way the mix is now." + if (MixLink.personal(p.mix.orEmpty().substringAfter(' '))) " " + MixLink.PERSONAL else "")
        NumberField(number, "Songs of the mix", Modifier.fillMaxWidth()) { number = it }
    } })
}

/** How many songs a mix gets, in the settings. A wrong number is not saved. */
@Composable
fun MixSetting() {
    var text by remember { mutableStateOf("${Prefs.mix()}") }
    Row(Modifier.fillMaxWidth().padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) { Text("Songs to import from a mix", style = MaterialTheme.typography.bodyLarge); Text("Mixes on YouTube have no end. Normal playlists are always imported completely.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
        NumberField(text, "1 to ${MixLink.MOST}", Modifier.width(150.dp)) { text = it; MixLink.number(it)?.let(Prefs::setMix) }
    }
}

// ---- Listening recap

@Composable
fun RecapScreen(vm: PlayerVm) {
    var all by remember { mutableStateOf<List<Heard>?>(null) }
    var menu by remember { mutableStateOf<Song?>(null) }
    LaunchedEffect(vm.now.key) { all = withContext(Dispatchers.IO) { Db.get().heard() } }
    val heard = all ?: return
    val months = Recap.months(heard); val years = Recap.years(heard)
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val period = chosen?.takeIf { it in months || it in years } ?: months.firstOrNull()
    val r = remember(heard, period, vm.byKey) { period?.let { Recap.of(heard, it, vm.byKey) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Row(verticalAlignment = Alignment.CenterVertically) { IconButton(vm::back, Modifier.padding(4.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }; Text("Listening recap", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) } }
        if (r == null) item { Message(Icons.Default.Insights, "Nothing here yet. Play some music, and your top songs, artists and hours appear here month by month.") }
        else {
            item { Chips { (years.filter { y -> months.count { it.startsWith(y) } > 0 } + months).forEach { m -> Chip(m == period, { chosen = m }, Recap.name(m)) } } }
            item { BoxWithConstraints { val wide = maxWidth > 480.dp; FlowRow(Modifier.padding(16.dp, 12.dp, 16.dp, 8.dp), Arrangement.spacedBy(if (wide) 40.dp else 28.dp), Arrangement.spacedBy(12.dp)) {
                @Composable fun number(big: String, small: String) = Column(Modifier.semantics(true) { contentDescription = "$big $small" }) { Text(big, style = if (wide) MaterialTheme.typography.displaySmall else MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold); Text(small, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
                number(Recap.hours(r.ms), "listened"); number("${r.plays}", if (r.plays == 1) "song played" else "songs played"); number("${r.artists.size}", if (r.artists.size == 1) "artist" else "artists")
            } } }
            val top = r.songs.take(50)
            if (top.isNotEmpty()) item { FlowRow(Modifier.padding(16.dp, 8.dp), Arrangement.spacedBy(8.dp)) {
                Pill(Icons.Default.PlayArrow, "Play", true) { vm.play(top.map { it.first }) }
                Pill(Icons.Default.LibraryAdd, "Add to my playlists") { vm.createPlaylist("Top songs ${Recap.name(period!!)}", top.map { it.first }); Messages.show("Added to your playlists: ${songs(top.size)}.") }
            } }
            if (r.artists.isNotEmpty()) {
                item { Title("Top artists") }
                item { LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) { itemsIndexed(r.artists.take(20)) { i, a ->
                    Column(Modifier.width(116.dp).clip(MaterialTheme.shapes.medium).clickable { vm.submit(a.name, "artists") }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Art(a.art, 108.dp, round = true, name = a.name); Spacer(Modifier.height(8.dp))
                        Text("${i + 1}. ${a.name}", maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleSmall)
                        Line(times(a.plays), MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } } }
            }
            if (top.isNotEmpty()) {
                item { Title("Top songs") }
                itemsIndexed(top, key = { _, s -> s.first.key }) { i, (s, n) -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", Modifier.padding(start = 16.dp).width(28.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium)
                    SongRow(vm, s, { menu = s }, Modifier.weight(1f), { Text(times(n), Modifier.padding(horizontal = 8.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }) { vm.play(top.map { it.first }, i) }
                } }
            } else item { Small("No song was heard for long enough to count. A song counts after half of it, or after four minutes.") }
            item { Small("Counted since ${Recap.name(months.last())}, on your paired devices only. Nothing of this leaves them. A song counts after half of it, or after four minutes.", Modifier.padding(16.dp, 16.dp)) }
        }
    }
    menu?.let { SongMenu(vm, it, null) { menu = null } }
}
private fun times(n: Int) = if (n == 1) "Once" else "$n times"
@Composable private fun Title(text: String) = Text(text, Modifier.padding(16.dp, 16.dp, 16.dp, 10.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

// ---- Backup

@Composable
fun BackupSettings(vm: PlayerVm) {
    val scope = rememberCoroutineScope()
    var found by remember { mutableStateOf<Vault.Content?>(null) }
    var settings by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    val save = rememberFileSaver { ok -> Messages.show(if (ok) "Backup saved." else "The backup could not be saved there. Try another folder.") }
    val open = rememberFilePicker { f ->
        busy = true
        scope.launch { try { found = withContext(Dispatchers.IO) { Vault.read(f.open().use { it.readAtMost(100_000_000) }) } } catch (e: Exception) { if (e is CancellationException) throw e; Messages.show((e as? Vault.Damaged)?.message ?: "That file could not be read. Nothing was changed.") } finally { busy = false } }
    }
    Column(Modifier.padding(16.dp, 8.dp), Arrangement.spacedBy(8.dp)) {
        Text("Backup", style = MaterialTheme.typography.titleMedium)
        Text("One file with your playlists, likes, saved pages, listening history and settings. Your API key and your music files are never in it.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ busy = true; scope.launch { try { val b = vm.backup(); save(Vault.name(), b) } catch (e: Exception) { if (e is CancellationException) throw e; Messages.show("The backup could not be made.") } finally { busy = false } } }, enabled = !busy) { Text("Save a backup") }
            OutlinedButton({ open() }, enabled = !busy) { Text("Restore from a file") }
        }
    }
    found?.let { c ->
        AlertDialog({ found = null }, { TextButton({ found = null; vm.restoreBackup(c, settings) }) { Text("Restore") } }, dismissButton = { TextButton({ found = null }) { Text("Cancel") } }, title = { Text("Restore this backup?") }, text = { Column {
            Text("Saved ${ago(c.at)}: ${if (c.playlists == 1) "1 playlist" else "${c.playlists} playlists"} with ${songs(c.songs)}, and ${songs(c.liked)} you like. What is missing here is added. Nothing is deleted.")
            Row(Modifier.fillMaxWidth().padding(top = 12.dp).toggleable(settings, role = Role.Checkbox) { settings = it }, verticalAlignment = Alignment.CenterVertically) { Checkbox(settings, null); Text("Use its settings too", Modifier.padding(start = 12.dp)) }
        } })
    }
}

// ---- New versions

/** Shown on every screen when GitHub has a newer version. */
@Composable
fun VersionBanner(press: () -> Unit) {
    val n by Versions.offer.collectAsState()
    val progress by Versions.progress.collectAsState()
    val stoppable by Versions.stoppable.collectAsState()
    val o = n ?: return
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(c.primaryContainer).padding(16.dp, 4.dp, 4.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(progress ?: "Version ${o.version} is ready", Modifier.weight(1f), c.onPrimaryContainer, maxLines = 2)
        if (progress == null) { Button(press) { Text("Update") }; IconButton(Versions::later) { Icon(Icons.Default.Close, "Not now", Modifier.size(20.dp), c.onPrimaryContainer) } }
        else if (stoppable) TextButton(Versions::stop) { Text("Cancel", color = c.onPrimaryContainer) }
    }
}

/** The same in the settings, where it can also be looked for. `near` says that the paired PC has a newer version. */
@Composable
fun VersionButtons(busy: Boolean, look: String, near: Boolean, press: () -> Unit) {
    val n by Versions.offer.collectAsState()
    val progress by Versions.progress.collectAsState()
    val stoppable by Versions.stoppable.collectAsState()
    n?.let { o ->
        Text("Version ${o.version} is ready" + (if (o.size > 0) " (${size(o.size)})" else "") + ".", style = MaterialTheme.typography.bodyMedium)
        val notes = o.notes.lines().filter { it.isNotBlank() }.take(8).joinToString("\n") { it.trim().trimStart('#', ' ') }
        if (notes.isNotEmpty()) Text(notes, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
    progress?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(press, enabled = !busy && progress == null) { Text(if (busy || progress != null) "Updating…" else if (n != null || near) "Update now" else look) }
        if (stoppable) OutlinedButton(Versions::stop) { Text("Cancel") }
    }
}
