package app.sonora.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer

fun Song.toMediaItem(video: Boolean = false): MediaItem = Platform.playUri(key, video).let { uri ->
    MediaItem.Builder().setMediaId(key).setUri(uri).setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album).setArtworkUri(art?.let(Uri::parse)).setIsPlayable(true).setIsBrowsable(false).build()).build()
}

private fun MediaItem.queued() = Queued(mediaId, "${mediaMetadata.title ?: ""}", "${mediaMetadata.artist ?: ""}", mediaMetadata.artworkUri?.toString(), requestMetadata.mediaUri?.getQueryParameter("video") == "1")

/** Controls the playback service, which keeps playing when the screens are gone. */
class MediaEngine(context: Context) : Engine {
    private val future = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
    var controller by mutableStateOf<MediaController?>(null); private set
    override val state = MutableStateFlow(Playback())
    override val jumps = MutableStateFlow(0)

    init {
        future.addListener({
            controller = runCatching { future.get() }.getOrNull()?.also { c ->
                c.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        snapshot(player, events.contains(Player.EVENT_TIMELINE_CHANGED)); if (events.contains(Player.EVENT_POSITION_DISCONTINUITY)) jumps.value++
                    }
                })
                snapshot(c, true)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun snapshot(p: Player, queueChanged: Boolean) {
        val queue = if (queueChanged) List(p.mediaItemCount) { p.getMediaItemAt(it).queued() } else state.value.queue
        state.value = Playback(p.currentMediaItem?.queued(), p.currentMediaItemIndex, p.isPlaying, p.playbackState == Player.STATE_BUFFERING && p.playWhenReady,
            p.shuffleModeEnabled, p.repeatMode, p.playbackParameters.speed, p.playbackParameters.pitch, queue)
    }

    override val position get() = controller?.currentPosition ?: 0
    override val duration get() = controller?.duration?.takeIf { it > 0 } ?: 0

    override fun play(list: List<Song>, start: Int, at: Long, shuffle: Boolean) {
        val c = controller ?: return
        c.shuffleModeEnabled = shuffle
        c.setMediaItems(list.map { it.toMediaItem() }, start, at)
        c.prepare()
        c.play()
    }

    override fun toggle() {
        val c = controller ?: return
        if (c.playWhenReady && c.playbackState != Player.STATE_IDLE && c.playbackState != Player.STATE_ENDED) return c.pause()
        if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition()
        c.prepare()
        c.play()
    }
    override fun next() { controller?.seekToNext() }
    override fun previous() { controller?.seekToPrevious() }
    override fun seek(ms: Long) { controller?.seekTo(ms) }
    override fun jump(index: Int) { controller?.let { it.seekToDefaultPosition(index); it.prepare(); it.play() } }
    override fun again() { controller?.let { it.seekToDefaultPosition(it.currentMediaItemIndex); it.prepare() } }
    override fun shuffle(on: Boolean) { controller?.shuffleModeEnabled = on }
    override fun repeat(mode: Int) { controller?.repeatMode = mode }
    override fun speed(speed: Float, pitch: Float) { controller?.playbackParameters = PlaybackParameters(speed, pitch) }
    override fun insert(index: Int, songs: List<Song>) { controller?.let { it.addMediaItems(index.coerceIn(0, it.mediaItemCount), songs.map { s -> s.toMediaItem() }); it.prepare() } }
    override fun remove(index: Int) { controller?.removeMediaItem(index) }
    override fun move(from: Int, to: Int) { controller?.moveMediaItem(from, to) }

    override fun swap(old: String, song: Song) {
        val c = controller ?: return
        for (i in 0 until c.mediaItemCount) if (c.getMediaItemAt(i).mediaId == old) c.replaceMediaItem(i, song.toMediaItem())
    }

    override fun video(on: Boolean, song: Song) {
        val c = controller ?: return
        val at = c.currentPosition
        c.replaceMediaItem(c.currentMediaItemIndex, song.toMediaItem(on))
        c.seekTo(at)
        // A paused song still shows its picture.
        if (on) c.prepare()
    }

    fun close() = MediaController.releaseFuture(future)
}

/** Runs decoded audio through the Rust equalizer. */
class EqProcessor : BaseAudioProcessor() {
    private var handle = 0L
    private var format = AudioProcessor.AudioFormat.NOT_SET
    private var applied: EqSettings? = null

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        if (handle == 0L || format != inputAudioFormat) {
            release()
            format = inputAudioFormat
            handle = Native.create(format.sampleRate, format.channelCount)
        }
        val s = Eq.state.value
        if (s !== applied) { Native.apply(handle, s); applied = s }
        val out = replaceOutputBuffer(size)
        if (Native.process(handle, inputBuffer, inputBuffer.position(), out, size)) {
            inputBuffer.position(inputBuffer.limit())
            out.position(0)
            out.limit(size)
        } else {
            out.put(inputBuffer)
            out.flip()
        }
    }

    /** Media3 calls this for every new song and after a jump. */
    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) { if (handle != 0L) Native.restart(handle) }

    override fun onReset() = release()

    private fun release() {
        if (handle != 0L) Native.destroy(handle)
        handle = 0L
        applied = null
    }
}
