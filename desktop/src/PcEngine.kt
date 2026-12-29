package app.sonora.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * The PC's player: ffmpeg decodes, the Rust equalizer shapes, the desktop's sound server plays. Public functions may
 * be called from any thread.
 */
class PcEngine : Engine {
    private class Slot(@Volatile var song: Song) { var video = false }
    /** The next song, opened early. `frames` of it were mixed into the end of the last one. */
    private class Ready(val slot: Slot, val voice: Voice, val start: Long, var frames: Long = 0)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val saved = Platform.settings("queue")
    private val queue = mutableListOf<Slot>()
    /** The order songs are played in. Same as the queue unless shuffled. */
    private val order = mutableListOf<Slot>()
    private var current: Slot? = null
    private var shuffled = saved.on("shuffle", false)
    private var repeat = saved.int("repeat", Repeat.OFF)
    private var speed = 1f
    private var pitch = 1f
    private val wanted = MutableStateFlow(false)
    @Volatile private var opening = false
    /** The connection is slower than the song. */
    @Volatile private var starving = false
    private var job: Job? = null
    private val one = Mutex()
    @Volatile private var voice: Voice? = null
    /** A jump inside the song that plays. What the speaker still has of the old place is played while the new one is opened, so there is no pause. */
    private class Hop(val at: Long)
    @Volatile private var hop: Hop? = null
    /** The song whose play is counted already. A jump inside a song is not another play of it. */
    @Volatile private var counted: Slot? = null
    /** Another object every time a song begins. */
    @Volatile private var turn = Any()
    private val listener = Listener { song, month, plays, ms -> scope.launch { Db.get().hear(song, month, plays, ms) } }

    override val state = MutableStateFlow(Playback())
    /** Changes with every jump inside a song, so the picture can follow. */
    override val jumps = MutableStateFlow(0)
    val volume = MutableStateFlow(saved.int("volume", 100))

    // The clock: at time `stamp` the listener heard position `heard`.
    private class Clock(val heard: Double, val stamp: Long, val speed: Float, val running: Boolean, val end: Double)
    @Volatile private var clock = Clock(0.0, 0, 1f, false, 0.0)
    override val position: Long get() = clock.let { c -> (if (c.running) minOf(c.heard + (System.nanoTime() - c.stamp) / 1e6 * c.speed, c.end) else c.heard).toLong() }
    override val duration: Long get() = synchronized(this) { current?.let(::length) ?: 0 }
    /** Some lists do not say how long a song is; its stream does. */
    private fun length(s: Slot) = if (s.song.durationMs > 0 || !s.song.online) s.song.durationMs else Online.length(s.song.id)
    private fun still(ms: Long) { clock = Clock(ms.toDouble(), 0, 1f, false, 0.0) }

    init {
        restore()
        scope.launch { while (true) { delay(5000); if (state.value.playing) save() } }
        scope.launch { while (true) { delay(15_000); if (state.value.playing) bookmark() } }
        scope.launch { while (true) { if (state.value.playing || Eq.layers.value.output == null) runCatching { Eq.output(Outputs.now()) }; delay(8000) } }
        scope.launch {
            while (true) {
                delay(400)
                val now = clock.let { c -> c.running && wanted.value && !opening && System.nanoTime() - c.stamp > 1_000_000_000 }
                if (now != starving) { starving = now; show() }
            }
        }
        scope.launch {
            Sleep.at.collectLatest { at ->
                if (at == null) return@collectLatest
                delay(at - System.currentTimeMillis())
                pause()
                Sleep.at.value = null
            }
        }
    }

    @Synchronized private fun show() {
        val c = current
        state.value = Playback(c?.let(::queued), queue.indexOf(c).coerceAtLeast(0), wanted.value && c != null && !opening && !starving, wanted.value && (opening || starving), shuffled, repeat, speed, pitch, queue.map(::queued))
    }
    private fun queued(s: Slot) = Queued(s.song.key, s.song.title, s.song.artist, s.song.art, s.video)

    private fun bookmark() { if (opening) return; val (k, at, l) = synchronized(this) { Triple(current?.song?.key, position, duration) }; if (k != null) Places.keep(k, at, l) }
    /** Where a song starts by itself: where the listener left a long recording, or after a part that is skipped. */
    private fun begin(s: Slot): Long { Skips.prepare(s.song.key); return maxOf(Places.start(s.song.key), Skips.start(s.song.key)) }

    /** Starts `slot` from `at`, replacing whatever was going on. */
    private fun load(slot: Slot?, at: Long, play: Boolean = wanted.value): Unit = synchronized(this) {
        if (job?.isActive == true && clock.running) bookmark()
        job?.cancel()
        voice?.close()
        hop = null
        if (slot !== current || at == 0L) counted = null
        if (slot !== current) current?.video = false
        current = slot
        wanted.value = play && slot != null
        still(at)
        jumps.value++
        if (slot != null) Eq.playing(slot.song.key, slot.song.title)
        if (slot != null && wanted.value) { opening = true; job = scope.launch { one.withLock { run(slot, at) } } } else { opening = false; job = null }
        show()
        save()
    }

    private suspend fun run(first: Slot, start: Long) {
        // Checked before every change of what is current, so a run that was replaced never undoes the choice that replaced it.
        val me = currentCoroutineContext()
        var slot: Slot = first
        var from = start
        var failures = 0
        var next: Ready? = null
        // The jump this run is making.
        var mine: Hop? = null
        // A run that was replaced must not say anything about where the song is. That moved the bar back for a moment after every jump.
        fun landed() { if (mine != null) synchronized(this) { me.ensureActive(); if (hop === mine) hop = null; mine = null } }
        var speaker = try { Speaker.open() } catch (e: IOException) { Messages.show(e.message!!); wanted.value = false; opening = false; return show() }
        val eq = Native.create(RATE, 2)
        var applied: EqSettings? = null
        val chunk = ByteArray(RATE * FRAME / 50)
        val input = soundBuffer(chunk.size)
        val output = soundBuffer(chunk.size)
        // The last second of sound as decoded, so nothing is skipped when a pause throws away what was not heard yet.
        val history = ArrayDeque<ByteArray>()
        val other = ByteArray(chunk.size)
        if (start == 0L) { from = begin(slot); synchronized(this) { me.ensureActive(); still(from) } } else Skips.prepare(slot.song.key)
        fun send(raw: ByteArray, size: Int) {
            input.clear(); input.put(raw, 0, size)
            Eq.state.value.let { if (it !== applied) { Native.apply(eq, it); applied = it } }
            val ready = if (Native.process(eq, input, 0, output, size)) output else input
            loudness(ready, size)
            ready.position(0)
            speaker.write(ready, size)
        }
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                var played = 0L
                val ready = next?.takeIf { it.slot === slot && from == it.start && it.voice.song === slot.song }
                var v: Voice? = ready?.voice
                if (ready != null) played = ready.frames else next?.voice?.close()
                next = null
                var skipped: Long? = null
                if (slot.song.online) Fetch.stopAllBut(setOf(slot.song.id))
                history.clear()
                var problem: Exception? = null
                // While fading, a jump in volume would be heard.
                if (played == 0L) Native.restart(eq)
                try {
                    if (v == null) v = Voice(slot.song, from, speed, pitch)
                    voice = v
                    currentCoroutineContext().ensureActive()
                    while (true) {
                        if (hop !== mine && hop != null) break
                        if (!wanted.value) {
                            // During a jump, all that is still in the speaker belongs to the old place.
                            val behind = if (mine != null) 0 else speaker.behind()
                            speaker.flush()
                            listener.save()
                            val heard = from + (played - behind) * 1000.0 / RATE * v.speed
                            synchronized(this) { me.ensureActive(); if (hop === mine) still(heard.toLong().coerceAtLeast(from)) }
                            wanted.first { it }
                            var again = behind * FRAME
                            val rest = history.reversed().takeWhile { val need = again > 0; again -= it.size; need }.reversed()
                            rest.forEach { send(it, it.size) }
                        }
                        val size = v.read(chunk)
                        currentCoroutineContext().ensureActive()
                        if (size == 0) break
                        if (opening) synchronized(this) { me.ensureActive(); opening = false; show(); if (counted !== slot) { counted = slot; turn = Any(); val k = slot.song.key; scope.launch { Db.get().countPlay(k); Downloads.bump(); Link.touch() } } }
                        failures = 0
                        val length = length(slot)
                        val stop = if (length > 0) Skips.end(slot.song.key, length) else Long.MAX_VALUE
                        // Fades the start of the next song into the end of this one.
                        val fade = Prefs.fade() * 1000L
                        val left = stop - (from + played * 1000.0 / RATE * v.speed)
                        val n = next
                        if (n != null && fade > 0 && left < fade && !Sleep.song.value && n.slot !== slot && n.slot === after(slot)) {
                            val got = n.voice.read(other)
                            val at = (1 - left / fade).coerceIn(0.0, 1.0)
                            mix(chunk, size, other, got, kotlin.math.cos(at * Math.PI / 2).toFloat(), kotlin.math.sin(at * Math.PI / 2).toFloat())
                            n.frames += got / FRAME
                        }
                        history.addLast(chunk.copyOf(size))
                        if (history.size > 60) history.removeFirst()
                        send(chunk, size)
                        played += size / FRAME
                        val passed = size / FRAME * 1000.0 / RATE
                        listener.tick(turn, slot.song.key, if (length > 0) (stop - Skips.start(slot.song.key)).coerceAtLeast(1) else 0, passed, passed * v.speed)
                        val end = from + played * 1000.0 / RATE * v.speed
                        val heard = (end - speaker.behind() * 1000.0 / RATE * v.speed).coerceAtLeast(from.toDouble())
                        synchronized(this) { me.ensureActive(); landed(); if (hop == null) clock = Clock(heard, System.nanoTime(), v.speed, true, end) }
                        // The next song is opened early, so there is no gap.
                        if (next == null && length > 0 && end > stop - 8000 - fade) after(slot)?.let { s -> runCatching { val at = begin(s); next = Ready(s, Voice(s.song, at, speed, pitch), at) } }
                        if (end >= stop) break
                        Skips.at(slot.song.key, end.toLong())?.let { skipped = it.to }
                        if (skipped != null) break
                    }
                    if (played == 0L && from == 0L && skipped == null && hop === mine) throw IOException("Empty file")
                } catch (e: CancellationException) { throw e } catch (e: Speaker.Lost) {
                    // The desktop's sound server restarted, for example.
                    currentCoroutineContext().ensureActive()
                    val here = position
                    speaker.close()
                    v?.close()
                    speaker = reopen() ?: return finish(slot)
                    from = here
                    continue
                } catch (e: Exception) { currentCoroutineContext().ensureActive(); problem = e }
                v?.close()
                val to = hop
                if (to != null && to !== mine) { mine = to; from = to.at; continue }
                landed()
                if (problem != null) {
                    val here = position
                    if (slot.song.online && !gone(problem) && offline(problem)) {
                        val local = savedNext(slot)
                        if (local != null) {
                            Messages.show("No internet connection. Going on with songs that are on this PC.")
                            slot = local; counted = null; from = begin(slot)
                            synchronized(this) { me.ensureActive(); hop = null; current = slot; opening = true; still(from); jumps.value++; Eq.playing(slot.song.key, slot.song.title) }
                            show(); save()
                            continue
                        }
                        Messages.show("No internet connection. Playback continues when you are back online.")
                        opening = true; show()
                        do { delay(3000); wanted.first { it } } while (!online())
                        from = here
                        continue
                    }
                    if (slot.song.online && gone(problem)) {
                        val old = slot.song
                        val copy = try { Rescue.find(old) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                        if (copy != null) {
                            Rescue.swap(old, copy)
                            swap(old.key, copy)
                            Messages.show("“${old.title}” disappeared from YouTube. Sonora found another copy.")
                            from = here
                            continue
                        }
                    }
                    Messages.show(if (slot.song.online) Online.explain(problem) else if (problem.message == "Missing file") "“${slot.song.title}” is no longer on this PC." else "This file cannot be played.")
                    // A deleted or damaged file should not stop the queue, but a queue of only bad files must end.
                    val n = synchronized(this) { if (++failures >= queue.size || repeat == Repeat.ONE) null else after(slot) }
                    if (n == null) return finish(slot)
                    slot = n
                } else if (skipped != null && skipped!! < length(slot) - 1000) {
                    from = skipped!!
                    synchronized(this) { me.ensureActive(); still(from); jumps.value++ }
                    continue
                } else {
                    if (Places.long(length(slot))) Places.forget(slot.song.key)
                    val n = after(slot)
                    if (Sleep.song.value) {
                        speaker.drain()
                        Sleep.song.value = false
                        if (n == null) return finish(slot)
                        scope.launch { load(n, 0, false) }
                        return
                    }
                    if (n == null) { speaker.drain(); return finish(slot) }
                    slot = n
                    counted = null
                }
                from = next?.takeIf { it.slot === slot }?.start ?: begin(slot)
                synchronized(this) { me.ensureActive(); hop = null; if (slot !== current) current?.video = false; current = slot; opening = true; still(from); jumps.value++; Eq.playing(slot.song.key, slot.song.title) }
                show(); save()
            }
        } finally {
            listener.save()
            next?.voice?.close()
            voice?.close()
            speaker.close()
            Native.destroy(eq)
        }
    }

    private suspend fun reopen(): Speaker? {
        repeat(10) { delay(1000); try { return Speaker.open() } catch (_: IOException) {} }
        Messages.show("The sound output was lost.")
        return null
    }

    private suspend fun finish(slot: Slot) {
        val me = currentCoroutineContext()
        synchronized(this) { me.ensureActive(); hop?.let { return load(slot, it.at, true) }; job = null; wanted.value = false; opening = false; ended = true; still(length(slot)) }
        show(); save()
    }
    private var ended = false

    private fun offline(e: Throwable) = generateSequence(e) { it.cause }.take(8).any { it is java.net.UnknownHostException || it is java.net.ConnectException || it is java.net.SocketTimeoutException || it is java.net.NoRouteToHostException || it is java.net.SocketException } && !online()
    private fun online() = runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress("www.youtube.com", 443), 3000) } }.isSuccess

    /** What follows on its own when `slot` ends. */
    @Synchronized private fun after(slot: Slot): Slot? = when {
        repeat == Repeat.ONE -> slot
        else -> order.getOrNull(order.indexOf(slot) + 1) ?: if (repeat == Repeat.ALL) order.firstOrNull() else null
    }

    /** The next song in the queue that plays without internet. If there is none, saved songs are added behind the queue. */
    private fun savedNext(slot: Slot): Slot? {
        fun here(s: Song) = if (s.online) Downloads.file(s.key) != null else Platform.exists(s.key)
        val rest = synchronized(this) { order.drop(order.indexOf(slot) + 1) }
        rest.firstOrNull { here(it.song) }?.let { return it }
        val all = Library.load()
        val more = Db.get().downloads().filter { it.state == Download.DONE }.mapNotNull { all.byKey[it.key] }.filter(::here).shuffled().take(50).map(::Slot)
        if (more.isEmpty()) return null
        synchronized(this) { queue += more; order += more }
        return more[0]
    }

    /** Adds `b` to `a`, each with its own volume. */
    private fun mix(a: ByteArray, size: Int, b: ByteArray, got: Int, va: Float, vb: Float) {
        for (i in 0 until size - 1 step 2) {
            val x = ((a[i + 1].toInt() shl 8) or (a[i].toInt() and 255)).toShort() * va
            val y = if (i + 1 < got) ((b[i + 1].toInt() shl 8) or (b[i].toInt() and 255)).toShort() * vb else 0f
            val s = (x + y).roundToInt().coerceIn(-32768, 32767)
            a[i] = s.toByte(); a[i + 1] = (s shr 8).toByte()
        }
    }

    private fun loudness(b: ByteBuffer, size: Int) {
        val v = volume.value
        if (v >= 100) return
        // Squared, because ears hear loudness that way.
        val f = v * v / 10_000f
        for (i in 0 until size step 2) b.putShort(i, (b.getShort(i) * f).roundToInt().toShort())
    }
    fun volume(v: Int) { volume.value = v.coerceIn(0, 100); saved["volume"] = "${volume.value}" }

    // ---- Controls

    override fun play(list: List<Song>, start: Int, at: Long, shuffle: Boolean): Unit = synchronized(this) {
        queue.clear()
        list.forEach { queue += Slot(it) }
        shuffled = shuffle
        val s = queue.getOrNull(start) ?: queue.firstOrNull()
        arrange(s)
        ended = false
        load(s, at, true)
    }

    private fun arrange(first: Slot?) {
        order.clear()
        if (shuffled) { if (first != null) order += first; order += queue.filter { it !== first }.shuffled() } else order += queue
    }

    fun pause(): Unit = synchronized(this) { wanted.value = false; show(); scope.launch { delay(300); save(); bookmark(); if (Places.long(duration)) Link.touch() }; Unit }
    override fun toggle(): Unit = synchronized(this) {
        val c = current ?: return
        when {
            wanted.value -> pause()
            job?.isActive == true -> { wanted.value = true; show() }
            else -> { val at = if (ended) 0 else position; ended = false; load(c, at, true) }
        }
    }
    override fun next(): Unit = synchronized(this) {
        val i = order.indexOf(current ?: return)
        load(order.getOrNull(i + 1) ?: if (repeat == Repeat.ALL) order.first() else return, 0)
    }
    override fun previous(): Unit = synchronized(this) {
        val i = order.indexOf(current ?: return)
        if (position > 3000 || i <= 0) restart(current!!) else load(order[i - 1], 0)
    }
    /** From the very beginning, even in an episode the listener was in the middle of. */
    private fun restart(s: Slot) { Places.forget(s.song.key); still(0); load(s, 0) }
    override fun seek(ms: Long): Unit = synchronized(this) {
        ended = false
        val c = current ?: return
        if (ms <= 0) return restart(c)
        val at = ms.coerceIn(0, duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
        val before = hop
        if (!wanted.value || opening || starving || !clock.running && before == null || job?.isActive != true) return load(c, at)
        if (before == null) bookmark()
        val h = Hop(at); hop = h; still(at); jumps.value++
        // A second jump before the first one arrived: nobody waits for that place any more.
        if (before != null) voice?.close()
        // Only when the new place takes long, for example because it is not loaded yet.
        scope.launch { delay(250); synchronized(this@PcEngine) { if (hop === h && !opening) { opening = true; show() } } }
        save()
    }
    override fun jump(index: Int): Unit = synchronized(this) { load(queue.getOrNull(index) ?: return, 0, true) }
    override fun again(): Unit = synchronized(this) { load(current ?: return, 0) }
    override fun shuffle(on: Boolean): Unit = synchronized(this) { shuffled = on; saved["shuffle"] = "$on"; arrange(current); show() }
    override fun repeat(mode: Int): Unit = synchronized(this) { repeat = mode; saved["repeat"] = "$mode"; show() }
    override fun speed(speed: Float, pitch: Float): Unit = synchronized(this) {
        if (speed == this.speed && pitch == this.pitch) return
        this.speed = speed; this.pitch = pitch
        if (current != null && job?.isActive == true) load(current, position) else show()
    }
    override fun insert(index: Int, songs: List<Song>): Unit = synchronized(this) {
        if (songs.isEmpty()) return
        val added = songs.map(::Slot)
        val i = index.coerceIn(0, queue.size)
        val before = queue.getOrNull(i - 1)
        val end = i == queue.size
        queue.addAll(i, added)
        when {
            before == null -> order.addAll(0, added)
            !shuffled || !end || added.size == 1 && before === current -> order.addAll(order.indexOf(before) + 1, added)
            // One song at the end waits for its turn. More of the same list is mixed into what has not played yet.
            added.size == 1 -> order += added
            else -> { val from = order.indexOf(current) + 1; added.forEach { order.add((from..order.size).random(), it) } }
        }
        if (current == null) load(added[0], 0, false) else { show(); save() }
    }
    override fun remove(index: Int): Unit = synchronized(this) {
        val s = queue.getOrNull(index) ?: return
        val following = after(s).takeIf { it !== s } ?: order.getOrNull(order.indexOf(s) - 1)
        queue -= s; order -= s
        if (s === current) load(following?.takeIf { it in queue }, 0) else { show(); save() }
    }
    override fun move(from: Int, to: Int): Unit = synchronized(this) {
        if (from !in queue.indices || to !in queue.indices) return
        queue.add(to, queue.removeAt(from))
        if (!shuffled) arrange(current)
        show(); save()
    }
    override fun swap(old: String, song: Song): Unit = synchronized(this) { queue.filter { it.song.key == old }.forEach { it.song = song }; show(); save() }
    /** The sound carries on untouched; the picture is a second stream that follows it. */
    override fun video(on: Boolean, song: Song): Unit = synchronized(this) { current?.takeIf { it.song.key == song.key }?.video = on; show() }

    // ---- Kept between starts

    fun save(): Unit = synchronized(this) {
        if (queue.isEmpty()) return
        saved["keys"] = JSONArray(queue.map { it.song.key }).toString()
        saved["index"] = "${queue.indexOf(current).coerceAtLeast(0)}"
        saved["position"] = "$position"
    }

    private fun restore() {
        scope.launch {
            val keys = runCatching { JSONArray(saved["keys"] ?: return@launch).let { a -> List(a.length()) { a.getString(it) } } }.getOrDefault(emptyList())
            val at = saved.long("position", 0)
            val now = keys.getOrNull(saved.int("index", 0))
            Db.get().tidy(keys)
            val songs = Library.load().byKey.let { all -> keys.mapNotNull { all[it] } }
            synchronized(this@PcEngine) {
                if (songs.isEmpty() || queue.isNotEmpty()) return@launch
                songs.forEach { queue += Slot(it) }
                val s = queue.firstOrNull { it.song.key == now }
                arrange(s)
                load(s ?: queue.first(), if (s == null) 0 else at, false)
            }
        }
    }

    fun close() { save(); job?.cancel(); voice?.close() }
}
