package app.sonora.player

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.view.KeyEvent
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.graphics.drawable.toBitmap
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import coil3.asDrawable
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.transformations
import coil3.transform.RoundedCornersTransformation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import android.os.Bundle

/** The player on the home screen. It keeps the last song, so it is not empty while the app is closed. */
class Widget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = draw(c, false)

    override fun onReceive(c: Context, i: Intent) {
        val what = i.action?.takeIf { it.startsWith(PRESS) }?.removePrefix(PRESS) ?: return super.onReceive(c, i)
        val app = c.applicationContext
        val wait = goAsync()
        // Connecting starts the player if the app was closed, with the queue it had.
        val f = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
        f.addListener({
            runCatching {
                val p = f.get()
                when (what) {
                    // From the background Android 15 gives sound only to a service that was started in the foreground.
                    "play" -> if (on(p)) p.pause() else ContextCompat.startForegroundService(app, Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(ComponentName(app, PlaybackService::class.java))
                        .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY)))
                    "next" -> p.seekToNext()
                    "prev" -> p.seekToPrevious()
                    "like" -> p.sendCustomCommand(LIKE, Bundle.EMPTY)
                }
            }
            // The last command needs a moment to arrive.
            android.os.Handler(app.mainLooper).postDelayed({ MediaController.releaseFuture(f); wait.finish() }, 1500)
        }, ContextCompat.getMainExecutor(app))
    }

    companion object {
        private const val PRESS = "app.sonora.widget."
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var drawing: Job? = null
        private var last: Pair<String, Bitmap>? = null

        private fun saved(c: Context) = c.getSharedPreferences("widget", Context.MODE_PRIVATE)
        private fun ids(c: Context) = AppWidgetManager.getInstance(c).getAppWidgetIds(ComponentName(c, Widget::class.java))

        fun show(c: Context, p: Player) {
            val m = p.currentMediaItem ?: return
            saved(c).edit { putString("key", m.mediaId); putString("title", "${m.mediaMetadata.title ?: ""}"); putString("artist", "${m.mediaMetadata.artist ?: ""}"); putString("art", m.mediaMetadata.artworkUri?.toString()) }
            draw(c, on(p))
        }
        /** Loading is not a pause: after a jump the button would change for a moment. */
        private fun on(p: Player) = p.isPlaying || p.playWhenReady && p.playbackState == Player.STATE_BUFFERING

        private fun draw(c: Context, playing: Boolean) {
            val app = c.applicationContext
            if (ids(app).isEmpty()) return
            drawing?.cancel()
            drawing = scope.launch {
                val s = saved(app)
                val v = RemoteViews(app.packageName, R.layout.widget)
                v.setTextViewText(R.id.title, s.getString("title", null)?.ifEmpty { null } ?: "Sonora")
                v.setTextViewText(R.id.artist, s.getString("artist", null)?.ifEmpty { null } ?: "Nothing playing")
                v.setImageViewResource(R.id.play, if (playing) R.drawable.w_pause else R.drawable.w_play)
                val key = s.getString("key", null)
                val liked = key != null && kotlinx.coroutines.withContext(Dispatchers.IO) { Db.get().isLiked(key) }
                v.setImageViewResource(R.id.like, if (liked) R.drawable.w_liked else R.drawable.w_like)
                for ((id, what) in listOf(R.id.play to "play", R.id.next to "next", R.id.prev to "prev", R.id.like to "like"))
                    v.setOnClickPendingIntent(id, PendingIntent.getBroadcast(app, 0, Intent(app, Widget::class.java).setAction(PRESS + what), PendingIntent.FLAG_IMMUTABLE))
                v.setOnClickPendingIntent(R.id.all, PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
                val art = s.getString("art", null)
                val picture = if (art == null) null else last?.takeIf { it.first == art }?.second ?: load(app, art)?.also { last = art to it }
                if (picture != null) v.setImageViewBitmap(R.id.art, picture) else v.setImageViewResource(R.id.art, R.drawable.w_note)
                AppWidgetManager.getInstance(app).updateAppWidget(ids(app), v)
            }
        }

        private suspend fun load(c: Context, art: String): Bitmap? =
            (coil3.SingletonImageLoader.get(c).execute(ImageRequest.Builder(c).data(art).size(160).allowHardware(false).transformations(RoundedCornersTransformation(20f)).build()) as? SuccessResult)?.image?.asDrawable(c.resources)?.toBitmap()
    }
}
