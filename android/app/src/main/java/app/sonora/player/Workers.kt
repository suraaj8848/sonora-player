package app.sonora.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Hands long jobs to Android, which runs them again after a kill or a reboot. */
object Workers {
    fun downloads(c: Context) {
        val m = WorkManager.getInstance(c)
        fun queue(name: String, net: NetworkType) = m.enqueueUniqueWork(name, ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<DownloadWorker>().setConstraints(Constraints.Builder().setRequiredNetworkType(net).setRequiresStorageNotLow(true).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS).build())
        val db = Db.get()
        if (db.nextDownload(false) == null) return DownloadWorker.paused(c)
        c.getSystemService(NotificationManager::class.java).cancel(DownloadWorker.PAUSED)
        if (!Prefs.wifiOnly() && db.nextDownload(true) != null) queue("downloads", NetworkType.CONNECTED)
        // Automatic downloads always wait for Wi-Fi. When the first job has done everything, this one ends at once.
        queue("downloads-wifi", NetworkType.UNMETERED)
    }

    fun imports(c: Context) {
        WorkManager.getInstance(c).enqueueUniqueWork("imports", ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<ImportWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS).build())
    }
}

class DownloadWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun getForegroundInfo(): ForegroundInfo = info(note(applicationContext, "Preparing downloads", "").setProgress(100, 0, true).build())

    private fun info(n: Notification) = if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(RUNNING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(RUNNING, n)

    /** Android refuses this when the app is in the background; the download then runs as normal work. */
    private suspend fun show(r: Downloads.Report) {
        val n = note(applicationContext, "Downloading ${r.all}", r.title).setProgress(1000, ((r.all.done + r.percent / 100f) * 1000 / r.all.total.coerceAtLeast(1)).toInt(), false).setOngoing(true)
            .addAction(0, "Pause", press(applicationContext, "pause")).addAction(0, "Cancel", ask(applicationContext)).build()
        runCatching { setForeground(info(n)) }.onFailure { if (it is CancellationException) throw it }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) { if (Downloads.work(runAttemptCount < 5, ::show)) { paused(applicationContext); Result.success() } else Result.retry() }

    companion object {
        const val RUNNING = 7
        const val PAUSED = 8

        private fun note(c: Context, title: String, text: String): NotificationCompat.Builder {
            c.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("downloads", "Downloads", NotificationManager.IMPORTANCE_LOW))
            return NotificationCompat.Builder(c, "downloads").setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(title).setContentText(text).setOnlyAlertOnce(true).setContentIntent(open(c, false))
        }
        private fun press(c: Context, what: String) = PendingIntent.getBroadcast(c, 0, Intent(c, DownloadButtons::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE)
        /** Opens the app under Downloads. Cancelling needs an answer, which a notification cannot ask for. */
        private fun open(c: Context, cancel: Boolean) = PendingIntent.getActivity(c, if (cancel) 2 else 1, Intent(c, MainActivity::class.java).setAction(if (cancel) MainActivity.CANCEL_DOWNLOADS else MainActivity.DOWNLOADS), PendingIntent.FLAG_IMMUTABLE)
        private fun ask(c: Context) = open(c, true)

        /** While something is paused, the notification stays and offers Resume. */
        fun paused(c: Context) {
            val db = Db.get()
            val all = db.downloads().associateBy { it.key }
            val waiting = db.batches().filter { b -> b.paused && b.keys.any { all[it]?.state == Download.QUEUED } }
            val m = c.getSystemService(NotificationManager::class.java)
            if (waiting.isEmpty()) return m.cancel(PAUSED)
            val p = Downloads.progress(waiting, all)
            runCatching { m.notify(PAUSED, note(c, "Downloads paused", "$p").setSmallIcon(android.R.drawable.ic_media_pause).setProgress(p.total, p.done, false)
                .addAction(0, "Resume", press(c, "resume")).addAction(0, "Cancel", ask(c)).build()) }
        }
    }
}

/** Once a day: tells when a saved artist released something. */
class ReleaseWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!Releases.due()) return@withContext Result.success()
        val new = Releases.check()
        if (new.isEmpty()) return@withContext Result.success()
        val c = applicationContext
        val m = c.getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(NotificationChannel("releases", "New releases", NotificationManager.IMPORTANCE_DEFAULT))
        runCatching { m.notify(9, NotificationCompat.Builder(c, "releases").setSmallIcon(R.drawable.ic_note).setContentTitle("New from your artists").setContentText(Releases.say(new)).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(c, 3, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()) }
        Downloads.bump()
        Result.success()
    }
}

/** The buttons in the download notification. */
class DownloadButtons : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { Downloads.pauseAll(i.action == "pause") }
}

class ImportWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try { Imports.work(); Result.success() } catch (e: CancellationException) { throw e } catch (_: Exception) { Result.retry() }
    }
}
