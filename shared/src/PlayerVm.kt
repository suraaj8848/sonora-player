package app.sonora.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What the search box last asked for. */
sealed interface Search {
    data object Idle : Search
    data object Busy : Search
    data class Failed(val message: String) : Search
    data class Found(val sheet: Sheet) : Search
    /** A Spotify link, waiting for the user to choose what to do with it. */
    data class Spotify(val kind: String, val id: String) : Search
}

/** An online page on its way to the screen. */
sealed interface Load {
    data object Busy : Load
    data class Failed(val message: String) : Load
    data class Ready(val sheet: Sheet, val at: Long = System.currentTimeMillis()) : Load
}

/** Something opened on top of a section: an online page, or one of the user's lists. */
sealed interface Place {
    data class Online(val page: Ref) : Place
    /** Positive ids are the user's playlists; the negative ones are built in. */
    data class Mine(val id: Long) : Place
    data class Daily(val name: String) : Place
}

/** One search: what is in the box, what was asked, and what came back. */
class Look(kind: String = "all") {
    var text by mutableStateOf("")
    var kind by mutableStateOf(kind)
    var found by mutableStateOf<Search>(Search.Idle)
    /** What `found` answers. The text in the box may already be different. */
    var asked by mutableStateOf("")
    /** Counts the answers. */
    var count by mutableIntStateOf(0)
    /** Each search finishes by itself, so its results are there on the way back, even when the next one was faster. */
    var job: Job? = null
}

/** One step of the user's way: a section, or a page that was opened there. Pages opened from a search share its `look`. */
class Step(val tab: Tab, val place: Place?, val look: Look, val id: Long) {
    fun same(o: Step) = tab == o.tab && place == o.place && (tab != Tab.Search || look === o.look)
}

/** Everything the screens show and do. `scope` runs on the main thread. */
class PlayerVm(private val scope: CoroutineScope, val engine: Engine) {
    private val db = Db.get()
    private val prefs = Platform.settings("ui")

    var songs by mutableStateOf<List<Song>>(emptyList()); private set
    /** When each of these songs came to this device. */
    var added by mutableStateOf<Map<String, Long>>(emptyMap()); private set
    var byKey by mutableStateOf<Map<String, Song>>(emptyMap()); private set
    var loading by mutableStateOf(true); private set
    var liked by mutableStateOf<List<String>>(emptyList()); private set
    var playlists by mutableStateOf<List<Playlist>>(emptyList()); private set
    var recent by mutableStateOf<List<String>>(emptyList()); private set
    var most by mutableStateOf<List<String>>(emptyList()); private set
    var downloads by mutableStateOf<Map<String, Download>>(emptyMap()); private set
    var batches by mutableStateOf<List<Batch>>(emptyList()); private set
    var deleted by mutableStateOf<List<Deleted>>(emptyList()); private set
    var forgotten by mutableStateOf<List<String>>(emptyList()); private set
    var mixes by mutableStateOf<List<Mix>>(emptyList()); private set
    var releases by mutableStateOf<List<Releases.New>>(emptyList()); private set
    /** Something from outside wants to be shown: "downloads" or "cancel downloads". */
    var wish by mutableStateOf<String?>(null)
    var downloadsView by mutableIntStateOf(0)
    var now by mutableStateOf(Playback()); private set
    var saved by mutableStateOf<List<Saved>>(emptyList()); private set
    var style by mutableStateOf(Style.entries.find { it.name == prefs["style"] } ?: Style.Classic); private set
    var accent by mutableIntStateOf(prefs.int("accent", ACCENTS.indexOfFirst { it.first == "YouTube red" })); private set
    var mode by mutableIntStateOf(prefs.int("mode", 3)); private set
    /** Goes on with similar songs when the last online song of the queue starts. */
    var autoplay by mutableStateOf(prefs.on("autoplay", true)); private set

    val query get() = look.text
    val kind get() = look.kind
    val search get() = look.found
    val answers get() = look.count
    var suggestions by mutableStateOf<List<String>>(emptyList()); private set
    private var suggesting: Job? = null

    // ---- Where the user is, and the way back

    private var steps = System.currentTimeMillis()
    /** Every step from the start to what is on the screen now. Going back takes away exactly one. */
    val trail = mutableStateListOf(Step(Tab.Home, null, Look(), steps))
    val tab get() = trail.last().tab
    val place get() = trail.last().place
    private val look get() = trail.last().look

    private fun step(tab: Tab, place: Place?, look: Look) {
        quiet()
        trail += Step(tab, place, look, ++steps)
        // The start stays, so the way back always ends at Home.
        if (trail.size > 60) trail.removeAt(1)
        if (place is Place.Online) load(place.page)
    }

    /** Ends typing: the box shows again what the results belong to. */
    private fun quiet() {
        suggesting?.cancel()
        suggestions = emptyList()
        if (look.asked.isNotEmpty()) look.text = look.asked
    }

    /** Goes to a section. Asking for Home while it is on the screen refreshes it. */
    fun show(t: Tab) {
        if (tab == t && place == null) { if (t == Tab.Home) load(Music.HOME, again = true); return }
        step(t, null, if (t == Tab.Search && tab == Tab.Search) look else Look())
    }

    /** Opens a page, in the section on the screen or in another one. */
    fun open(p: Place, from: Tab = tab) { if (place != p) step(from, p, if (from == tab) look else Look()) }

    /** A link leads straight to its page, so the empty search it was pasted into is no step of its own. */
    private fun follow(r: Ref) { val pasted = trail.last(); open(Place.Online(r)); trail.remove(pasted) }

    val canGoBack get() = trail.size > 1

    /** One step back. While something else is being typed over a search, that is the step. */
    fun back() {
        val typing = tab == Tab.Search && place == null && look.asked.isNotEmpty() && look.text != look.asked
        if (!typing && canGoBack) trail.removeAt(trail.lastIndex)
        quiet()
        (place as? Place.Online)?.let { load(it.page) }
    }

    /** Takes a page that no longer exists out of the way back. */
    fun drop(p: Place) {
        trail.removeAll { it.place == p }
        for (i in trail.lastIndex downTo 1) if (trail[i].same(trail[i - 1])) trail.removeAt(i)
        quiet()
        (place as? Place.Online)?.let { load(it.page) }
    }

    val pages = mutableStateMapOf<Ref, Load>()
    private val fetching = HashMap<Ref, Job>()
    /** Songs like one the user plays often, for the home page. */
    var similar by mutableStateOf<Pair<Song, List<Song>>?>(null); private set

    /** Offered as "Continue from …" when the other device played something more recently. */
    var resume by mutableStateOf<Resume?>(null); private set

    private var remembering: Job? = null

    /** Notes what is playing so the other device can carry on: on every new song and every pause. */
    private fun remember(was: Playback, p: Playback) {
        if (p.item == null || !Link.paired || p.key == was.key && (p.playing || !was.playing)) return
        remembering?.cancel()
        remembering = scope.launch {
            delay(1500)
            val at = engine.position
            val songs = resolve(p.queue.map { it.key })
            withContext(Dispatchers.IO) { Link.playing(songs, songs.indexOfFirst { it.key == p.key }, at) }
            Link.touch()
        }
    }

    fun dismissResume() {
        prefs["resumeSeen"] = "${resume?.at ?: 0}"
        resume = null
    }

    fun continueHere() {
        val r = resume ?: return
        dismissResume()
        keep(r.songs)
        engine.play(r.songs, r.index, r.position, false)
    }

    val position get() = engine.position
    val duration: Long get() = engine.duration.takeIf { it > 0 } ?: now.key?.let { byKey[it] }?.durationMs ?: 0

    fun refresh() = scope.launch { reloadAll() }

    /** Several reads can go on at once, and an older one can end last. Each takes a number when it starts, and what is older than what the screens show is dropped. */
    private class Order { private val given = java.util.concurrent.atomic.AtomicLong(); private var shown = 0L; fun next() = given.incrementAndGet(); fun newer(n: Long) = (n > shown).also { if (it) shown = n } }
    private val libraryOrder = Order()
    private val listOrder = Order()

    private suspend fun reloadAll() {
        val number = libraryOrder.next()
        val found = withContext(Dispatchers.IO) { Library.load() }
        if (!libraryOrder.newer(number)) return
        songs = found.here; added = found.added
        // A song tapped a moment ago may not be in the database yet.
        byKey = byKey.filterValues { it.online && it.key !in found.byKey } + found.byKey
        loading = false
        change(edited = false) {}.join()
    }

    private class Fresh(val liked: List<String>, val recent: List<String>, val most: List<String>, val lists: List<Playlist>, val downloads: List<Download>, val saved: List<Saved>, val resume: Resume?,
        val batches: List<Batch>, val deleted: List<Deleted>, val forgotten: List<String>)

    /** Runs a database change off the main thread, then refreshes what the screens show. */
    private fun change(edited: Boolean = true, block: () -> Unit) = scope.launch {
        var number = 0L
        val f = withContext(Dispatchers.IO) {
            block()
            number = listOrder.next()
            Fresh(db.liked(), db.recent(), db.mostPlayed(), db.playlists(), db.downloads(), db.saved(), Link.engine.resume(), db.batches(), db.deleted(), db.forgotten())
        }
        if (listOrder.newer(number)) show(f)
        if (edited) { Link.touch(); Downloads.settle() }
    }

    private fun show(f: Fresh) {
        liked = f.liked
        recent = f.recent
        most = f.most
        playlists = f.lists
        downloads = f.downloads.associateBy { it.key }
        saved = f.saved
        batches = f.batches
        deleted = f.deleted
        forgotten = f.forgotten
        resume = f.resume?.takeIf { it.at > prefs.long("resumeSeen", 0) && !now.playing }
    }

    fun reload() = change(edited = false) {}

    /** How a list is sorted, remembered per list. */
    fun sorting(list: String) = prefs.int("sort:$list", 0)
    fun sort(list: String, how: Int) { prefs["sort:$list"] = if (how == 0) null else "$how" }

    /** Online songs are remembered the moment the user does something with them. */
    private fun keep(list: List<Song>) {
        val fresh = list.filter { it.online && it.key !in byKey }
        if (fresh.isEmpty()) return
        byKey = byKey + fresh.associateBy { it.key }
        scope.launch(Dispatchers.IO) { db.saveTracks(fresh) }
    }

    fun resolve(keys: List<String>) = keys.mapNotNull { byKey[it] }

    /** Goes up whenever something else is played from here. */
    private var turn = 0

    fun play(list: List<Song>, start: Int = 0, shuffle: Boolean = false, at: Long = 0) {
        if (list.isEmpty()) return
        keep(list)
        turn++
        engine.play(list, if (shuffle) list.indices.random() else start, at, shuffle)
    }

    fun toggle() = engine.toggle()
    fun next() = engine.next()
    fun previous() = engine.previous()
    fun seek(ms: Long) = engine.seek(ms)
    fun jump(index: Int) = engine.jump(index)
    fun toggleShuffle() = engine.shuffle(!now.shuffle)
    fun cycleRepeat() = engine.repeat((now.repeat + 2) % 3)
    fun speed(speed: Float, pitch: Float) = engine.speed(speed, pitch)
    fun playNext(s: Song) { keep(listOf(s)); engine.insert(if (now.queue.isEmpty()) 0 else now.index + 1, listOf(s)); Messages.show("Plays next.") }
    fun enqueue(list: List<Song>) { keep(list); engine.insert(now.queue.size, list); Messages.show(if (list.size == 1) "Added to the queue." else "Added ${songs(list.size)} to the queue.") }
    fun enqueue(s: Song) = enqueue(listOf(s))
    fun removeFromQueue(index: Int) {
        val s = now.queue.getOrNull(index)?.let { byKey[it.key] }
        engine.remove(index)
        if (s != null) Messages.show("Removed from the queue.", "Undo") { engine.insert(index, listOf(s)) }
    }
    fun moveInQueue(from: Int, to: Int) { if (to in now.queue.indices) engine.move(from, to) }

    fun video(on: Boolean) {
        val s = now.key?.let { byKey[it] } ?: return
        if (s.online && now.video != on) engine.video(on, s)
    }

    fun like(s: Song) = like(listOf(s), s.key !in liked)
    fun like(list: List<Song>, on: Boolean, quiet: Boolean = false) {
        keep(list)
        fun set(on: Boolean) = change { db.saveTracks(list); list.forEach { db.setLiked(it.key, on) } }
        set(on)
        val what = if (list.size == 1) "" else songs(list.size) + " "
        if (on && disliked.any { k -> list.any { it.key == k } }) keepDisliked(disliked - list.map { it.key }.toSet())
        if (quiet) return
        // One more tap on the thumb takes it back, so the button leads to the other lists.
        if (on && list.size == 1) Messages.show("Added to Liked songs.", "Change") { saving = list[0] }
        else Messages.show(if (on) "Added ${what}to Liked songs." else "Removed ${what}from Liked songs.", "Undo") { set(!on) }
    }
    /** The song whose lists are being chosen. */
    var saving by mutableStateOf<Song?>(null)
    /** Songs that no mix brings any more. Known on this device only. */
    var disliked by mutableStateOf(prefs["disliked"].orEmpty().split("\n").filter { it.isNotEmpty() }.toSet()); private set
    private fun keepDisliked(all: Set<String>) { disliked = all; prefs["disliked"] = all.joinToString("\n") }
    fun dislike(s: Song) {
        if (s.key in disliked) return keepDisliked(disliked - s.key)
        val was = s.key in liked
        keepDisliked(disliked + s.key)
        if (was) like(listOf(s), false, quiet = true)
        if (now.key == s.key) next()
        Messages.show("Skipped. Mixes won't bring this song again.", "Undo") { keepDisliked(disliked - s.key); if (was) like(listOf(s), true, quiet = true) }
    }
    /** `source` is the page the songs come from, so newer songs can be fetched later. */
    fun createPlaylist(name: String, first: List<Song> = emptyList(), source: String? = null) {
        keep(first)
        change {
            db.saveTracks(first)
            val id = db.createPlaylist(name)
            db.setItems(id, first.map { it.key })
            if (source != null) db.setSource(id, source, first.map { it.key })
        }
    }
    fun renamePlaylist(id: Long, name: String) = change { db.renamePlaylist(id, name) }
    fun deletePlaylist(p: Playlist) {
        var number: Long? = null
        change { number = db.deletePlaylist(p.id) }
        Messages.show("Deleted “${p.name}”.", "Undo") { change { number?.let(db::restore); Platform.startDownloads() } }
    }
    fun restore(d: Deleted) { change { db.restore(d.id); Platform.startDownloads() }; Messages.show("“${d.name}” is back in your library.") }
    fun forget(d: Deleted) = change { db.forget(d.id) }
    fun addTo(p: Playlist, s: Song) = addTo(p, listOf(s))
    fun addTo(p: Playlist, list: List<Song>, quiet: Boolean = false) {
        keep(list)
        val fresh = list.filter { it.key !in p.keys }
        if (fresh.isEmpty()) return Messages.show("Already in “${p.name}”.")
        change { db.saveTracks(fresh); db.sql.transaction { fresh.forEach { db.addItem(p.id, it.key) } } }
        if (!quiet) Messages.show("Added ${if (fresh.size == 1) "" else songs(fresh.size) + " "}to “${p.name}”.", "Undo") { reorder(p.id) { l -> l - fresh.map { it.key }.toSet() } }
    }
    fun removeFrom(p: Playlist, s: Song) = removeFrom(p, listOf(s))
    fun removeFrom(p: Playlist, list: List<Song>, quiet: Boolean = false) {
        val gone = list.map { it.key }.toSet()
        reorder(p.id) { it - gone }
        // Back in their old places, and songs added in the meantime stay.
        if (!quiet) Messages.show("Removed ${if (gone.size == 1) "" else songs(gone.size) + " "}from “${p.name}”.", "Undo") { reorder(p.id) { now -> p.keys.filter { it in gone || it in now } + (now - p.keys.toSet()) } }
    }
    private fun reorder(id: Long, how: (List<String>) -> List<String>) = change { db.playlists().find { it.id == id }?.let { db.setItems(id, how(it.keys)) } }
    /** Puts a dragged song before or after another one. */
    fun place(p: Playlist, order: List<String>) = reorder(p.id) { now -> order.filter { it in now } + (now - order.toSet()) }
    fun move(p: Playlist, s: Song, by: Int) = reorder(p.id) { l -> val i = l.indexOf(s.key); val to = i + by; if (i < 0 || to !in l.indices) l else l.toMutableList().apply { add(to, removeAt(i)) } }
    fun pin(p: Playlist) = change { db.note(p.id, "pin", !p.pinned) }
    fun cover(p: Playlist, art: String?) = change { db.note(p.id, "art", art) }
    /** A picture file, made small enough to travel with the playlist. */
    fun cover(p: Playlist, f: PickedFile) = scope.launch {
        val small = withContext(Dispatchers.IO) { runCatching { Platform.shrink(f.open().use { it.readAtMost(40_000_000) }) }.getOrNull() }
        if (small == null) Messages.show("That file is not a picture Sonora can read.") else cover(p, "data:image/jpeg;base64," + java.util.Base64.getEncoder().encodeToString(small))
    }

    /** Adds songs that the original playlist got since. Songs the user removed here stay removed. */
    fun renew(p: Playlist) = scope.launch {
        Messages.show("Looking for new songs…")
        try { val n = Renew.playlist(p); Messages.show(if (n == 0) "No new songs in the original." else "Added ${songs(n)} to “${p.name}”."); change {} } catch (e: Exception) { if (e is CancellationException) throw e; Messages.show(Online.explain(e)) }
    }

    // ---- Several songs at once

    /** Keys of the songs that are ticked. Empty means nothing is being selected. */
    val picked = mutableStateListOf<String>()
    fun pick(s: Song) { keep(listOf(s)); if (!picked.remove(s.key)) picked += s.key }
    val pickedSongs get() = resolve(picked)

    // ---- Downloads

    fun batch(id: String) = batches.find { it.id == id }
    private fun canDownload(list: List<Song>): Boolean {
        if (list.any { it.online }) return true
        Messages.show("Nothing to download here.")
        return false
    }
    private fun saysStart(n: Int) = Messages.show(if (Prefs.wifiOnly() && Platform.metered()) "Queued. Downloads start on Wi-Fi." else "Downloading ${songs(n)}.")

    /** Single songs, each for itself. */
    fun download(list: List<Song>) {
        keep(list)
        val wanted = list.filter { it.online && downloads[it.key]?.state != Download.DONE }
        if (wanted.isEmpty()) return Messages.show("Already downloaded.")
        Downloads.add(wanted)
        saysStart(wanted.size)
    }
    /** A whole list as one download, with its own controls. */
    fun download(id: String, name: String, list: List<Song>) {
        if (!canDownload(list)) return
        keep(list)
        Downloads.start(id, name, list)
        val missing = list.count { it.online && downloads[it.key]?.state != Download.DONE }
        if (missing > 0) saysStart(missing) else Messages.show("Already downloaded.")
    }
    fun automatic(id: String, name: String, list: List<Song>, on: Boolean) {
        keep(list)
        Downloads.automatic(id, name, list, on)
        Messages.show(if (on) "“$name” stays downloaded. New songs are fetched on Wi-Fi." else "“$name” no longer downloads new songs by itself.")
    }
    fun removeDownload(s: Song) {
        batches.find { it.auto && s.key in it.keys }?.let { return Messages.show("“${it.name}” is kept downloaded, and this song is in it.") }
        Downloads.remove(s.key) { was -> Messages.show("Download removed.", "Undo") { Downloads.putBack(s.key, was) } }
    }

    /** Every playlist with online songs, and liked songs: what "Download my library" would fetch. */
    fun wholeLibrary(): List<Triple<String, String, List<Song>>> = (playlists.map { Triple("p:${it.id}", it.name, resolve(it.keys)) } + Triple("a:-1", "Liked songs", resolve(liked)))
        .map { (id, name, l) -> Triple(id, name, l.filter { it.online }) }.filter { it.third.isNotEmpty() }
    fun downloadLibrary() {
        val all = wholeLibrary()
        all.forEach { (id, name, l) -> Downloads.start(id, name, l) }
        saysStart(all.flatMap { it.third }.map { it.key }.distinct().count { downloads[it]?.state != Download.DONE })
    }
    fun import(kind: String, value: String, download: Boolean) { Downloads.import(kind, value, download) { Messages.show(it) } }

    /** What was searched for, newest first. */
    var searches by mutableStateOf(prefs["searches"]?.split('\n')?.filter { it.isNotBlank() }.orEmpty()); private set
    private fun remember(text: String) { val t = text.trim().replace('\n', ' ').take(200); storeSearches((listOf(t) + searches.filter { !it.equals(t, true) }).take(15)) }
    fun forgetSearch(text: String?) = storeSearches(if (text == null) emptyList() else searches - text)
    private fun storeSearches(l: List<String>) { searches = l; prefs["searches"] = l.joinToString("\n").ifEmpty { null } }

    fun type(text: String) {
        look.text = text
        suggesting?.cancel()
        if (text.isBlank()) { suggestions = emptyList(); return }
        suggesting = scope.launch {
            delay(300)
            if (Native.parseLink(text)?.startsWith("search|") == true) suggestions = withContext(Dispatchers.IO) { Online.suggest(text.trim()) }
        }
    }

    /** Searches. Another question is another step, so the one before can be reached again. The chips only narrow the same question. */
    fun submit(text: String = query, newKind: String = kind) {
        if (tab != Tab.Search || place != null || look.asked.isNotEmpty() && look.asked != text) step(Tab.Search, null, Look())
        quiet()
        val l = look
        l.text = text
        l.kind = newKind
        l.job?.cancel()
        val (what, value) = (Native.parseLink(text) ?: "empty|").split('|', limit = 2)
        if (what == "empty") { l.asked = ""; l.found = Search.Idle; return }
        l.asked = text
        l.found = Search.Busy
        l.count++
        if (what == "search") remember(text)
        l.job = scope.launch {
            l.found = try {
                when (what) {
                    "search" -> {
                        val mine = if (newKind == "all") inLibrary(value) else emptyList()
                        try { Search.Found(find(value, newKind).let { it.copy(shelves = mine + it.shelves) }).also { fillIn(l, it) } } catch (e: Exception) {
                            if (e is CancellationException || mine.isEmpty()) throw e
                            Messages.show(Online.explain(e))
                            Search.Found(Sheet(mine))
                        }
                    }
                    "video" -> Search.Found(Sheet(listOf(Shelf("", "loose", null, listOf(Music.tile(Online.song(value)))))))
                    "playlist", "page" -> { if (look === l && place == null) follow(Ref(if (what == "page") value else "VL$value")); Search.Idle }
                    "unsupported" -> Search.Failed("That link is not supported. Use a YouTube, YouTube Music or Spotify link.")
                    // One song needs no playlist: it is shown like a found song.
                    "spotify-track" -> Online.spotify("track", value).second.firstOrNull()?.let { w ->
                        Online.matchOne(w)?.let { Search.Found(Sheet(listOf(Shelf("", "loose", null, listOf(Music.tile(it)))))) } ?: Search.Failed("“${w.title}” by ${w.artist} was not found on YouTube Music.")
                    } ?: Search.Failed("This song is not available.")
                    else -> Search.Spotify(what, value)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Search.Failed(Online.explain(e))
            }
        }
    }

    /** What the user already has: by title or artist, and by a remembered line of the lyrics. */
    private suspend fun inLibrary(text: String): List<Shelf> = withContext(Dispatchers.IO) {
        val words = Words.plain(text).split(' ').filter { it.isNotEmpty() }
        val own = (liked + playlists.flatMap { it.keys } + downloads.keys + songs.map { it.key }).toSet()
        val named = byKey.values.filter { s -> s.key in own && Words.plain("${s.title} ${s.artist}").let { t -> words.isNotEmpty() && words.all { it in t } } }.take(4)
        val sung = Words.find(text).filter { l -> named.none { it.key == l.key } }.mapNotNull { l -> byKey[l.key]?.let { Music.tile(it).copy(sub = "“${l.line.take(80)}” • ${it.artist}") } }
        listOfNotNull(if (named.isEmpty()) null else Shelf("In your library", "rows", null, named.map(Music::tile)), if (sung.isEmpty()) null else Shelf("Songs of yours with these words", "rows", null, sung))
    }

    /** Without an API key, looks up views and pictures one by one. Only on Wi-Fi, because it costs data. */
    private fun fillIn(l: Look, found: Search.Found) {
        val bare = found.sheet.shelves.flatMap { it.tiles }.filter { it.song != null && it.avatar == null }.take(8)
        if (bare.isEmpty() || Platform.metered()) return
        scope.launch {
            // Somebody who types the next search right away does not need these.
            delay(700)
            for (t in bare) {
                if (Online.limited) return@launch
                val full = Online.look(Hit(t.song!!))
                if (full.avatar == null && full.views < 0) continue
                val shown = l.found as? Search.Found ?: return@launch
                if (shown.sheet.shelves.none { s -> s.tiles.any { it.song?.key == t.song.key } }) return@launch
                val counted = t.sub.contains(" views") || t.sub.contains(" plays")
                val better = t.copy(avatar = full.avatar, sub = if (counted || full.views < 0) t.sub else t.sub + " • " + views(full.views))
                l.found = Search.Found(shown.sheet.copy(shelves = shown.sheet.shelves.map { s -> s.copy(tiles = s.tiles.map { if (it.song?.key == t.song.key) better else it }) }))
            }
        }
    }

    private fun sheet(r: Results) = Sheet(listOf(Shelf("", "loose", null,
        r.songs.map { h -> Music.tile(h.song).let { t -> t.copy(avatar = h.avatar, sub = if (h.views < 0) t.sub else t.sub + " • " + views(h.views)) } } +
            r.lists.map { l -> Tile(l.title, listOf(l.by, if (l.count > 0) songs(l.count.toInt()) else "").filter { it.isNotEmpty() }.joinToString(" • "), l.art, false, null, Ref("VL" + l.url.substringAfter("list=").substringBefore('&'))) })))

    /** Songs and videos go through the engine that also knows views and channel pictures. Everything else has only one way in. */
    private suspend fun find(text: String, kind: String): Sheet {
        if (kind == "music_songs" || kind == "videos") return sheet(Online.search(text, kind))
        return try { Music.search(text, kind) } catch (e: Exception) {
            if (e is CancellationException || Online.offline(e) || kind != "all" && kind != "playlists") throw e
            if (Online.limited) Messages.show("YouTube is limiting requests, so this shows less than usual for a while.")
            sheet(Online.search(text, if (kind == "all") "music_songs" else kind))
        }
    }

    private var more: Job? = null

    /** The next results, once the end of the list comes into view. */
    fun moreResults() {
        val l = look
        val s = (l.found as? Search.Found)?.sheet ?: return
        if (!s.more || more?.isActive == true) return
        more = scope.launch {
            val longer = longer(s)
            if ((l.found as? Search.Found)?.sheet?.next == s.next) l.found = Search.Found(longer)
        }
    }

    /** Fetches a page unless it is already here and recent. */
    fun load(r: Ref, again: Boolean = false) {
        val old = pages[r]
        if (fetching[r]?.isActive == true || !again && old is Load.Ready && System.currentTimeMillis() - old.at < 3 * 3_600_000) return
        if (old !is Load.Ready) pages[r] = Load.Busy
        fetching[r] = scope.launch {
            try {
                if (r == Music.HOME) return@launch loadHome(old)
                val s = Music.open(r)
                if (pages.size > 40) pages.keys.filter { k -> k != Music.HOME && k != Music.EXPLORE && trail.none { it.place == Place.Online(k) } }.forEach(pages::remove)
                pages[r] = Load.Ready(s)
                finish(r, s)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (pages[r] !is Load.Ready) pages[r] = Load.Failed(Online.explain(e))
            }
        }
    }

    /** The next part of a page. Without a connection the page stays as it is and says so. */
    private suspend fun longer(s: Sheet) = try { Music.more(s.copy(stuck = null)) } catch (e: Exception) { if (e is CancellationException) throw e; s.copy(stuck = Online.explain(e)) }

    /** A playlist is one thing to the user, so all of it is fetched. */
    private suspend fun finish(r: Ref, first: Sheet) {
        var s = first
        while (r.id.startsWith("VL") && !Music.endless(r) && s.next != null && s.stuck == null && s.songs.size < 5000) { s = longer(s); pages[r] = Load.Ready(s) }
    }

    /** Runs `act` with every song of a page, also when only the first part is on the screen yet. */
    fun whole(r: Ref, act: (Sheet) -> Unit) = scope.launch {
        if (fetching[r]?.isActive == true) { Messages.show("Getting the rest of the list…"); fetching[r]?.join() }
        val s = (pages[r] as? Load.Ready)?.sheet ?: return@launch
        if (s.stuck != null) Messages.show("The rest of the list could not be loaded. " + s.stuck) else act(s)
    }

    /** Plays a page at once with the songs that are here, and adds the rest of a long playlist when it arrives. */
    fun playSheet(r: Ref, shuffle: Boolean = false) {
        val first = (pages[r] as? Load.Ready)?.sheet?.songs ?: return
        play(first, shuffle = shuffle)
        val mine = turn
        val rest = fetching[r]?.takeIf { it.isActive } ?: return
        scope.launch {
            rest.join()
            val all = (pages[r] as? Load.Ready)?.sheet?.songs ?: return@launch
            // `now` follows the player a moment later. When the rest arrives at once, the list is not in there yet.
            val keys = first.map { it.key }.toSet()
            fun here() = now.queue.any { it.key in keys }
            withTimeoutOrNull(5000) { while (mine == turn && !here()) delay(50) }
            // Only while this list is still the one that plays.
            if (mine == turn && here() && all.size > first.size) engine.insert(now.queue.size, all.drop(first.size).also(::keep))
        }
    }

    /** The last home page is kept on the device, so the app opens with something on the screen, even without internet. */
    private suspend fun loadHome(old: Load?) {
        val kept = Platform.settings("pages")
        if (old !is Load.Ready) withContext(Dispatchers.IO) { runCatching { kept["home"]?.let(Music::parse) }.getOrNull() }?.let { pages[Music.HOME] = Load.Ready(it.copy(after = null), 0) }
        val raw = Music.raw(Music.HOME)
        pages[Music.HOME] = Load.Ready(Music.parse(raw))
        withContext(Dispatchers.IO) { kept["home"] = raw }
    }

    /** Opens a page and plays its songs as soon as the first of them are there. */
    fun playPage(r: Ref) {
        open(Place.Online(r))
        scope.launch {
            while (pages[r] is Load.Busy) delay(50)
            if (place == Place.Online(r)) playSheet(r)
        }
    }

    fun morePage(r: Ref) {
        val s = (pages[r] as? Load.Ready)?.sheet ?: return
        if (!s.more || fetching[r]?.isActive == true) return
        fetching[r] = scope.launch { val l = longer(s); pages[r] = Load.Ready(l); finish(r, l) }
    }

    private var daily: Job? = null
    /** What is made once a day: mixes, and a look at what saved artists released. */
    fun daily() {
        if (daily?.isActive == true) return
        daily = scope.launch {
            mixes = withContext(Dispatchers.IO) { Mixes.kept() }
            releases = withContext(Dispatchers.IO) { Releases.recent() }
            Words.collect()
            if (Online.limited) return@launch
            try {
                if (Mixes.old()) mixes = withContext(Dispatchers.IO) { Mixes.make(resolve(most)) }
                if (Releases.due() && saved.any { it.page.id.startsWith("UC") }) { val new = Releases.check(); if (new.isNotEmpty()) Messages.show(Releases.say(new)); releases = withContext(Dispatchers.IO) { Releases.recent() } }
            } catch (e: Exception) { if (e is CancellationException) throw e }
        }
    }

    /** Looks for another copy of a song, for example when the one that is saved stopped working. */
    fun rescue(s: Song) {
        Messages.show("Looking for another copy…")
        scope.launch {
            try {
                val copy = withContext(Dispatchers.IO) { Rescue.find(s, again = true) } ?: return@launch Messages.show("No other copy of “${s.title}” was found.")
                withContext(Dispatchers.IO) { Rescue.swap(s, copy) }
                byKey = byKey + (copy.key to copy)
                engine.swap(s.key, copy)
                Messages.show("“${s.title}” now plays from another copy, in all your playlists.", "Undo") { scope.launch { withContext(Dispatchers.IO) { Rescue.swap(copy, s) }; engine.swap(copy.key, s) } }
            } catch (e: Exception) { if (e is CancellationException) throw e; Messages.show(Online.explain(e)) }
        }
    }

    fun back15() = engine.seek((position - 15_000).coerceAtLeast(1))
    fun on30() = engine.seek((position + 30_000).coerceAtMost((duration - 1000).coerceAtLeast(1)))

    /** Home rows that come from what the user listens to. */
    fun suggest() {
        val seed = (most.take(5) + liked.take(5)).distinct().mapNotNull { byKey[it] }.filter { it.online }.randomOrNull() ?: return
        if (similar != null || Online.limited) return
        scope.launch { similar = try { seed to Music.radio(seed).filter { it.key !in disliked }.take(20) } catch (e: Exception) { if (e is CancellationException) throw e; null } }
    }

    fun radio(s: Song) {
        Messages.show("Starting a radio from ${s.title}.")
        scope.launch {
            try { play(listOf(s) + Music.radio(s).filter { it.key !in disliked }) } catch (e: Exception) { if (e is CancellationException) throw e; Messages.show(Online.explain(e)) }
        }
    }

    fun keepPlaying(on: Boolean) { autoplay = on; prefs["autoplay"] = "$on" }

    private var adding: Job? = null

    private fun goOn(was: Playback, p: Playback) {
        val key = p.key ?: return
        // Some lists do not say how long a song is. The player knows once it plays.
        val s = byKey[key]
        if (s != null && s.online && s.durationMs == 0L && p.playing && engine.duration > 0) {
            val full = s.copy(durationMs = engine.duration)
            byKey = byKey + (key to full)
            scope.launch(Dispatchers.IO) { db.saveTracks(listOf(full)) }
        }
        if (!autoplay || !p.playing || p.index != p.queue.lastIndex || p.repeat != Repeat.OFF || p.shuffle || s?.online != true || adding?.isActive == true) return
        if (was.key == key && was.playing) return
        adding = scope.launch {
            val list = try { Music.radio(s) } catch (e: Exception) { if (e is CancellationException) throw e; return@launch }
            if (now.key != key) return@launch
            val here = now.queue.map { it.key }.toSet()
            engine.insert(now.queue.size, list.filter { it.key !in here && it.key !in disliked }.take(25).also(::keep))
        }
    }

    fun isSaved(r: Ref) = saved.any { it.page.id == r.id }
    fun toggleSaved(r: Ref, s: Sheet) { val on = !isSaved(r); change { if (on) db.save(Saved(r, s.title, s.sub.ifEmpty { if (r.id.startsWith("MPSP")) "Podcast" else "" }, s.art ?: s.songs.firstOrNull()?.art, s.round || r.id.startsWith("UC"))) else db.unsave(r.id) }; if (on) Messages.show("Saved to your library.") else Messages.show("Removed from your library.", "Undo") { toggleSaved(r, s) } }

    fun importFile(f: PickedFile, download: Boolean) { Downloads.importFile(f.name, f.open, download) { Messages.show(it) } }
    fun missing(playlist: Long, show: (List<String>) -> Unit) { scope.launch { show(withContext(Dispatchers.IO) { db.missing(playlist) }) } }

    fun theme(newAccent: Int = accent, newMode: Int = mode) {
        accent = newAccent
        mode = newMode
        prefs["accent"] = "$newAccent"
        prefs["mode"] = "$newMode"
    }
    fun style(s: Style) { style = s; prefs["style"] = s.name }

    /** Something to listen to for people who don't want to choose. */
    fun anything() {
        val list = mixes.firstOrNull()?.songs?.ifEmpty { null } ?: resolve(recent).ifEmpty { null } ?: resolve(liked).ifEmpty { null } ?: songs.ifEmpty { null }
        if (list != null) return play(list, shuffle = true)
        (pages[Music.HOME] as? Load.Ready)?.sheet?.shelves?.firstNotNullOfOrNull { s -> s.tiles.firstNotNullOfOrNull { it.page } }?.let(::playPage) ?: Messages.show("Nothing to play yet. Search for a song first.")
    }

    // Last, because on Android both begin at once, before the lines below them have run.
    init {
        scope.launch { engine.state.collect { val was = now; now = it; remember(was, it); goOn(was, it) } }
        scope.launch { Downloads.changed.collect { reloadAll() } }
    }
}

/** A file the user chose. */
class PickedFile(val name: String?, val open: () -> java.io.InputStream)
