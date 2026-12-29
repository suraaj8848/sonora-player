package app.sonora.player

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Short messages for the user, from any part of the app. */
object Messages {
    /** `action` is the word on the button, such as Undo. */
    class Note(val text: String, val action: String? = null, val act: () -> Unit = {})
    val flow = MutableSharedFlow<Note>(extraBufferCapacity = 8)
    fun show(text: String, action: String? = null, act: () -> Unit = {}) { flow.tryEmit(Note(text, action, act)) }
}

/** Wall-clock time at which playback pauses, or null when the timer is off. */
object Sleep {
    val at = MutableStateFlow<Long?>(null)
    /** Pauses when the song that is playing ends. */
    val song = MutableStateFlow(false)
}

object Repeat { const val OFF = 0; const val ONE = 1; const val ALL = 2 }

/** One place in the queue. */
data class Queued(val key: String, val title: String, val artist: String, val art: String?, val video: Boolean = false)

data class Playback(
    val item: Queued? = null, val index: Int = 0, val playing: Boolean = false, val loading: Boolean = false, val shuffle: Boolean = false,
    val repeat: Int = Repeat.OFF, val speed: Float = 1f, val pitch: Float = 1f, val queue: List<Queued> = emptyList(),
) {
    val key get() = item?.key
    val video get() = item?.video == true
    /** The song goes on. A jump or a slow connection is not a pause. */
    val on get() = playing || loading
}

/** What plays the sound: Media3 on the phone, ffmpeg on the PC. */
interface Engine {
    val state: StateFlow<Playback>
    val position: Long
    /** 0 while unknown. */
    val duration: Long
    /** Changes with every jump inside a song, so that whatever shows the place can follow at once. */
    val jumps: StateFlow<Int>
    fun play(list: List<Song>, start: Int, at: Long, shuffle: Boolean)
    fun toggle()
    fun next()
    fun previous()
    fun seek(ms: Long)
    fun jump(index: Int)
    /** Begins the current song anew, playing or paused as it was. */
    fun again()
    fun shuffle(on: Boolean)
    fun repeat(mode: Int)
    fun speed(speed: Float, pitch: Float)
    fun insert(index: Int, songs: List<Song>)
    fun remove(index: Int)
    fun move(from: Int, to: Int)
    /** Puts another copy in the place of a song that is gone. */
    fun swap(old: String, song: Song)
    /** Swaps the current song between sound only and video, keeping the position. */
    fun video(on: Boolean, song: Song)
}
