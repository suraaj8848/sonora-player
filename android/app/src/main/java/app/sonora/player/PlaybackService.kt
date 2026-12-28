package app.sonora.player

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import androidx.core.content.edit
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Platform.init(this)
        Eq.init()
        Online.init()
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { Thread { Online.networkChanged() }.start() }
        })
        PhoneLink.init()
        Downloads.settle()
        // Google sync through a server is switched off: this build has no server address, and Wi-Fi sync replaces it.
        if (Cloud.configured) Cloud.init(this)
        Updates.schedule(this)
    }
}

val LIKE = SessionCommand("app.sonora.LIKE", Bundle.EMPTY)

/** The name of the headphones or speaker that is connected, or null when the phone itself plays. */
private fun headphones(m: AudioManager): String? = m.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstNotNullOfOrNull { d ->
    when (d.type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_USB_HEADSET -> "${d.productName}".ifBlank { "Headphones" }
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Headphones with a cable"
        else -> null
    }
}?.take(60)

class PlaybackService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: MediaSession? = null
    private var network: ConnectivityManager.NetworkCallback? = null
    private var outputs: AudioDeviceCallback? = null
    private var lastCounted: String? = null
    private val prefs by lazy { getSharedPreferences("queue", Context.MODE_PRIVATE) }

    private fun renderers() = object : DefaultRenderersFactory(this) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(EqProcessor())).build()
    }

    private fun online(): Boolean = getSystemService(ConnectivityManager::class.java).let { m -> m.getNetworkCapabilities(m.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true }

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this, renderers()).setMediaSourceFactory(Sources(this))
            .setSeekBackIncrementMs(15_000).setSeekForwardIncrementMs(30_000)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        Shuffle.on(player)
        player.repeatMode = prefs.getInt("repeat", Player.REPEAT_MODE_OFF)
        player.shuffleModeEnabled = prefs.getBoolean("shuffle", false)
        var failures = 0
        // Another object every time a song begins.
        var turn = Any(); var turnOf: String? = null; var looked = 0L
        val listener = Listener { song, month, plays, ms -> scope.launch(Dispatchers.IO) { Db.get().hear(song, month, plays, ms) } }
        val retried = mutableMapOf<String, Int>()
        var offline = false
        val tail = Tail(player)
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED || turnOf != mediaItem?.mediaId) turn = Any()
                turnOf = mediaItem?.mediaId
                saveQueue(player)
                Eq.playing(mediaItem?.mediaId, "${mediaItem?.mediaMetadata?.title ?: ""}")
                buttons(player)
                Widget.show(this@PlaybackService, player)
                val id = mediaItem?.mediaId ?: return
                scope.launch {
                    // Where the listener left a long recording, or behind a part that is skipped.
                    val from = withContext(Dispatchers.IO) { Skips.prepare(id); maxOf(Places.start(id), Skips.start(id)) }
                    if (from > 0 && player.currentMediaItem?.mediaId == id && player.currentPosition < 3000 && reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) player.seekTo(from)
                }
                // Switching to video replaces the item, which is not a new play.
                if (!player.playWhenReady || reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && lastCounted == id) return
                lastCounted = id
                scope.launch(Dispatchers.IO) { Db.get().countPlay(id) }
            }

            override fun onRepeatModeChanged(repeatMode: Int) = prefs.edit { putInt("repeat", repeatMode) }
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = prefs.edit { putBoolean("shuffle", shuffleModeEnabled) }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) { failures = 0; retried.clear() }
                saveQueue(player)
                if (!isPlaying) { bookmark(player, true); listener.save() }
                looked = 0
                Widget.show(this@PlaybackService, player)
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) Sleep.song.value = false
            }
            override fun onPlaybackStateChanged(playbackState: Int) { if (playbackState == Player.STATE_ENDED) Sleep.song.value = false; if (playbackState == Player.STATE_READY) buttons(player) }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val key = player.currentMediaItem?.mediaId.orEmpty()
                if (key.startsWith("yt:")) {
                    if (getSystemService(ConnectivityManager::class.java).activeNetwork == null || Online.offline(error) && !online()) {
                        offline = true
                        scope.launch {
                            if (player.repeatMode != Player.REPEAT_MODE_ONE && savedNext(player)) { offline = false; Messages.show("No internet connection. Going on with songs that are on this phone.") }
                            else Messages.show("No internet connection. Playback continues when you are back online.")
                        }
                        return
                    }
                    val gone = generateSequence<Throwable>(error) { it.cause }.any { it is ContentNotAvailableException }
                    val tries = retried[key] ?: 0
                    if (!gone && !refused(error) && tries < 1) {
                        // Ask for a new address and carry on from the same place. Refused ones were replaced already.
                        retried[key] = tries + 1
                        Online.forget(key.removePrefix("yt:"))
                        player.prepare()
                        return
                    }
                    if (gone) { scope.launch { if (!rescue(player, key)) skip(Online.explain(error)) }; return }
                    skip(if (refused(error)) Online.NOT_SENT else Online.explain(error))
                } else skip("This file cannot be played.")
            }

            /** A deleted or damaged file should not stop the queue, but a queue of only bad files must end. */
            private fun skip(why: String) {
                Messages.show(why)
                if (++failures < player.mediaItemCount && player.hasNextMediaItem() && player.repeatMode != Player.REPEAT_MODE_ONE) {
                    player.seekToNextMediaItem()
                    player.prepare()
                }
            }
        })
        scope.launch {
            var ticks = 0
            while (true) {
                delay(if (player.isPlaying) 100 else 500)
                if (!player.isPlaying) continue
                val key = player.currentMediaItem?.mediaId ?: continue
                val length = player.duration.takeIf { it > 0 }
                val at = player.currentPosition
                val end = length?.let { Skips.end(key, it) }
                val now = android.os.SystemClock.elapsedRealtime()
                // The loop comes by ten times a second. A longer gap was no listening, and a jump in the song is none either.
                if (looked > 0 && now - looked < 3000) { val passed = (now - looked).toDouble(); listener.tick(turn, key, if (end == null) 0 else (end - Skips.start(key)).coerceAtLeast(1), passed, passed * player.playbackParameters.speed) }
                looked = now
                if (end != null && end < length - 1000 && at >= end) { next(player); continue }
                Skips.at(key, at)?.let { s -> if (length == null || s.to < length - 1000) player.seekTo(s.to) else next(player) }
                if (end != null) tail.watch(at, end)
                if (++ticks % 150 == 0) bookmark(player, false)
            }
        }
        scope.launch { Sleep.song.collect { player.pauseAtEndOfMediaItems = it } }
        scope.launch { Downloads.changed.collect { buttons(player) } }
        val sound = getSystemService(AudioManager::class.java)
        outputs = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = Eq.output(headphones(sound))
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = Eq.output(headphones(sound))
        }.also { sound.registerAudioDeviceCallback(it, null) }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(open).setCallback(Callback()).build()
        network = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch(Dispatchers.Main) { if (offline) { offline = false; player.prepare() } }
            }
        }.also { getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(it) }
        restoreQueue(player)
        buttons(player)
        scope.launch {
            // A sudden kill then loses at most a few seconds of position.
            while (true) {
                delay(5000)
                if (player.isPlaying) prefs.edit { putLong("position", player.currentPosition) }
            }
        }
        scope.launch {
            Sleep.at.collectLatest { at ->
                if (at == null) return@collectLatest
                delay(at - System.currentTimeMillis())
                player.pause()
                Sleep.at.value = null
            }
        }
    }

    /** Other apps can connect, so items are rebuilt from a song id and any other address is dropped. */
    private inner class Callback : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(LIKE).build()).build()

        /** Play was pressed on a headset or the widget while the app was closed. */
        override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, isForPlayback: Boolean): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val f = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            scope.launch { val r = remembered(); if (r == null) f.setException(UnsupportedOperationException("Nothing was playing")) else f.set(r) }
            return f
        }

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            if (customCommand.customAction == LIKE.customAction) like(session.player.currentMediaItem?.mediaId)
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> = Futures.immediateFuture(
            mediaItems.mapNotNull { item ->
                val video = item.requestMetadata.mediaUri?.takeIf { it.scheme == "sonora" }?.getQueryParameter("video") == "1"
                Platform.playUri(item.mediaId, video)?.let { item.buildUpon().setUri(it).build() }
            },
        )
    }

    // ---- What the notification offers

    private var shown = ""
    /** The heart, and for long recordings 15 seconds back and 30 forward. */
    private fun buttons(p: Player) {
        val key = p.currentMediaItem?.mediaId ?: return
        val long = Places.long(p.duration.coerceAtLeast(0))
        scope.launch {
            val liked = withContext(Dispatchers.IO) { Db.get().isLiked(key) }
            val now = "$key $liked $long"
            if (now == shown) return@launch
            shown = now
            val heart = CommandButton.Builder(if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED).setDisplayName(if (liked) "Unlike" else "Like").setSessionCommand(LIKE).build()
            session?.setMediaButtonPreferences(if (!long) listOf(heart) else listOf(
                CommandButton.Builder(CommandButton.ICON_SKIP_BACK_15).setDisplayName("15 seconds back").setPlayerCommand(Player.COMMAND_SEEK_BACK).setSlots(CommandButton.SLOT_BACK).build(),
                CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_30).setDisplayName("30 seconds forward").setPlayerCommand(Player.COMMAND_SEEK_FORWARD).setSlots(CommandButton.SLOT_FORWARD).build(), heart))
            Widget.show(this@PlaybackService, p)
        }
    }

    private fun like(key: String?) {
        if (key == null) return
        scope.launch {
            withContext(Dispatchers.IO) { val db = Db.get(); db.setLiked(key, !db.isLiked(key)) }
            Downloads.bump(); Downloads.settle(); Link.touch()
        }
    }

    // ---- Playing on when something is in the way

    private fun next(p: Player) {
        val stop = Sleep.song.value
        if (p.repeatMode == Player.REPEAT_MODE_ONE) p.seekToDefaultPosition()
        else if (p.hasNextMediaItem()) p.seekToNextMediaItem()
        else { p.pause(); p.seekToDefaultPosition() }
        if (stop) { p.pause(); Sleep.song.value = false }
    }

    /** Goes to the next song that is on the phone. Without one in the queue, saved songs are added behind it. */
    private suspend fun savedNext(p: Player): Boolean {
        val places = generateSequence(p.currentMediaItemIndex) { i -> p.currentTimeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, p.shuffleModeEnabled).takeIf { it != C.INDEX_UNSET } }.drop(1).take(5000).toList()
        val keys = places.map { p.getMediaItemAt(it).mediaId }
        val (found, more) = withContext(Dispatchers.IO) {
            val i = keys.indexOfFirst { !it.startsWith("yt:") || Downloads.file(it) != null }
            if (i >= 0) return@withContext i to emptyList()
            val all = Library.load().byKey
            -1 to Db.get().downloads().filter { it.state == Download.DONE && it.uri?.let(Platform::exists) == true }.mapNotNull { all[it.key] }.shuffled().take(50)
        }
        val to = if (found >= 0) places[found] else if (more.isNotEmpty()) p.mediaItemCount.also { p.addMediaItems(more.map { it.toMediaItem() }) } else return false
        p.seekToDefaultPosition(to)
        p.prepare()
        return true
    }

    private suspend fun rescue(p: Player, key: String): Boolean {
        val old = withContext(Dispatchers.IO) { Db.get().track(key) } ?: return false
        val copy = try { Rescue.find(old) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null } ?: return false
        withContext(Dispatchers.IO) { Rescue.swap(old, copy) }
        for (i in 0 until p.mediaItemCount) if (p.getMediaItemAt(i).mediaId == key) p.replaceMediaItem(i, copy.toMediaItem())
        p.prepare()
        Messages.show("“${old.title}” disappeared from YouTube. Sonora found another copy.")
        return true
    }

    private fun bookmark(p: Player, tell: Boolean) {
        val key = p.currentMediaItem?.mediaId ?: return
        val at = p.currentPosition
        val length = p.duration
        if (!Places.long(length)) return
        scope.launch(Dispatchers.IO) { Places.keep(key, at, length); if (tell) Link.touch() }
    }

    /**
     * Lets a song fade out while the next one is already playing: a second player, unknown to everything else, plays
     * the end of the old song.
     */
    private inner class Tail(private val main: ExoPlayer) {
        private var old: ExoPlayer? = null
        private var key: String? = null
        private var from = 0L
        private var fading: kotlinx.coroutines.Job? = null
        private var mine = false

        init {
            main.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) { if (!main.playWhenReady) stop() }
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { if (mine) mine = false else stop() }
                override fun onPositionDiscontinuity(was: Player.PositionInfo, now: Player.PositionInfo, reason: Int) { if (reason == Player.DISCONTINUITY_REASON_SEEK && !mine && was.mediaItemIndex == now.mediaItemIndex && fading == null) stop() }
            })
        }

        fun stop() {
            fading?.cancel(); fading = null
            old?.release(); old = null; key = null
            main.volume = 1f
        }

        /** Called ten times a second. */
        fun watch(at: Long, end: Long) {
            if (fading != null) return
            val fade = Prefs.fade() * 1000L
            val now = main.currentMediaItem ?: return
            val video = now.requestMetadata.mediaUri?.getQueryParameter("video") == "1"
            if (fade == 0L || video || Sleep.song.value || main.repeatMode == Player.REPEAT_MODE_ONE || !main.hasNextMediaItem() || end < fade * 3) return
            val left = end - at
            if (left > fade + 5000) { if (old != null) stop(); return }
            if (old == null || key != now.mediaId) {
                old?.release()
                key = now.mediaId
                from = maxOf(end - fade, at + 1500)
                if (end - from < 1000) return
                old = ExoPlayer.Builder(this@PlaybackService, renderers()).setMediaSourceFactory(Sources(this@PlaybackService)).build().apply { playbackParameters = main.playbackParameters; setMediaItem(now, from); prepare() }
            }
            val o = old ?: return
            if (at < from || o.playbackState != Player.STATE_READY) return
            // The old song goes on in the second player from the same moment, and the next one starts.
            o.volume = 1f
            o.play()
            main.volume = 0f
            mine = true
            main.seekToNextMediaItem()
            val length = (end - at).coerceIn(500, fade)
            fading = scope.launch {
                val start = System.nanoTime()
                while (true) {
                    val part = ((System.nanoTime() - start) / 1e6 / length).toFloat()
                    if (part >= 1f) break
                    main.volume = kotlin.math.sin(part * Math.PI / 2).toFloat()
                    o.volume = kotlin.math.cos(part * Math.PI / 2).toFloat()
                    delay(40)
                }
                fading = null
                stop()
            }
        }
    }

    private fun saveQueue(p: Player) {
        if (p.mediaItemCount == 0) return
        prefs.edit {
            putString("ids", (0 until p.mediaItemCount).joinToString(",") { p.getMediaItemAt(it).mediaId })
            putInt("index", p.currentMediaItemIndex)
            putLong("position", p.currentPosition)
        }
    }

    /** What was playing when the player last stopped. */
    private suspend fun remembered(): MediaSession.MediaItemsWithStartPosition? {
        val ids = prefs.getString("ids", null)?.split(',') ?: return null
        val current = ids.getOrNull(prefs.getInt("index", 0))
        val position = prefs.getLong("position", 0)
        val byId = withContext(Dispatchers.IO) { Db.get().tidy(ids); Library.load().byKey }
        val songs = ids.mapNotNull { byId[it] }.ifEmpty { return null }
        val index = songs.indexOfFirst { it.key == current }
        return MediaSession.MediaItemsWithStartPosition(songs.map { it.toMediaItem() }, index.coerceAtLeast(0), if (index < 0) 0 else position)
    }

    private fun restoreQueue(p: Player) {
        scope.launch {
            val r = remembered() ?: return@launch
            if (p.mediaItemCount > 0) return@launch
            p.setMediaItems(r.mediaItems, r.startIndex, r.startPositionMs)
            // An online song loads when the user presses play, not every time the app opens.
            if (!r.mediaItems[r.startIndex].mediaId.startsWith("yt:") || p.playWhenReady) p.prepare()
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        network?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        outputs?.let { getSystemService(AudioManager::class.java).unregisterAudioDeviceCallback(it) }
        session?.run { saveQueue(player); player.release(); release() }
        session = null
        super.onDestroy()
    }
}
