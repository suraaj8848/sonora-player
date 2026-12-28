package app.sonora.player

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

private class Damaged : IOException()

data class Release(val code: Long, val name: String, val url: String, val sha256: String)

/** Updates the app from the paired PC, only when the user asks. Android itself refuses an APK that is not signed with the same key. */
object Updates {
    /** What is happening now, or null when nothing is. */
    val progress = MutableStateFlow<String?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wanted = false
    private val answer = Channel<String>(Channel.CONFLATED)
    private var last = 0L

    /** One press does everything. The first time, Android wants the user to allow updates from this app. */
    fun press(c: Context) {
        if (progress.value != null || Versions.progress.value != null) return
        if ((PhoneLink.offer.value != null || Versions.offer.value != null) && !canInstall(c)) {
            wanted = true
            // On top of Android's page, which covers the app's own messages. Newer versions say “Always allow”.
            android.widget.Toast.makeText(c, "Pick “Always allow” or “Allow from this source”, then go back.", android.widget.Toast.LENGTH_LONG).show()
            return c.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.fromParts("package", c.packageName, null)))
        }
        wanted = false
        // The PC is nearer. The internet is asked when it has the newer version, or when there is no PC.
        val near = PhoneLink.offer.value?.first; val far = Versions.offer.value
        if (near == null || far != null && Versions.newer(far.version, near)) return Versions.press({ Versions.progress.value = "Updating the online engine…"; engine() }) { f -> Updating.check(c, f); install(c.applicationContext, f) }
        progress.value = "Preparing…"
        scope.launch { try { Messages.show(run(c.applicationContext)) } finally { progress.value = null } }
    }

    /** Back from the settings page: carry on with the update that was asked for. */
    fun resume(c: Context) {
        if (!wanted) return
        if (canInstall(c)) return press(c)
        wanted = false
        Messages.show("Not updated: Android doesn't let Sonora install updates yet. Press Update and pick “Always allow”.")
    }

    fun parse(json: String, abis: List<String>, feed: HttpUrl, secureOnly: Boolean = !BuildConfig.DEBUG): Release {
        val o = JSONObject(json)
        val files = o.getJSONObject("apks")
        val f = files.getJSONObject(abis.firstOrNull { files.has(it) } ?: throw IOException("No version for this phone"))
        val url = feed.resolve(f.getString("url")) ?: throw IOException("Bad address")
        if (secureOnly && !url.isHttps) throw IOException("Insecure address")
        val sha = f.getString("sha256").lowercase()
        if (!Regex("[0-9a-f]{64}").matches(sha)) throw IOException("Bad checksum")
        return Release(o.getLong("versionCode"), o.getString("versionName"), url.toString(), sha)
    }

    /** Returns the newer release, or null when this is the newest. */
    fun check(feed: String, http: OkHttpClient): Release? = http.newCall(Request.Builder().url(feed).header("Cache-Control", "no-cache").build()).execute().use {
        if (!it.isSuccessful) throw IOException("Server answered ${it.code}")
        parse(it.body.string(), Build.SUPPORTED_ABIS.toList(), feed.toHttpUrl()).takeIf { r -> r.code > BuildConfig.VERSION_CODE }
    }

    fun download(c: Context, r: Release, http: OkHttpClient): File {
        val dir = File(c.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
        val apk = File(dir, "app.apk")
        val hash = MessageDigest.getInstance("SHA-256")
        http.newCall(Request.Builder().url(r.url).build()).execute().use { res ->
            if (!res.isSuccessful) throw IOException("Server answered ${res.code}")
            apk.outputStream().use { out ->
                val input = res.body.byteStream()
                val buffer = ByteArray(65536)
                var total = 0L
                val size = res.body.contentLength()
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > 300_000_000) throw IOException("Too large")
                    hash.update(buffer, 0, n)
                    out.write(buffer, 0, n)
                    if (size > 0) progress.value = "Downloading ${total * 100 / size}%"
                }
            }
        }
        if (hash.digest().joinToString("") { "%02x".format(it) } != r.sha256) { apk.delete(); throw Damaged() }
        val info = c.packageManager.getPackageArchiveInfo(apk.path, 0)
        if (info?.packageName != c.packageName) { apk.delete(); throw Damaged() }
        return apk
    }

    /** Returns what went wrong. When it works, Android closes the app before this returns. */
    private suspend fun install(c: Context, apk: File): String {
        // Android lets an app update itself without asking once in 30 seconds, so a second try waits for that.
        if (last > 0) delay(last + 31_000 - SystemClock.uptimeMillis())
        last = SystemClock.uptimeMillis()
        answer.tryReceive()
        val installer = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(c.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("app", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            s.commit(PendingIntent.getBroadcast(c, id, Intent(c, InstallReceiver::class.java), flags).intentSender)
        }
        return withTimeoutOrNull(120_000) { answer.receive() } ?: FAILED
    }

    const val FAILED = "The update was not installed. Your current version still works."
    fun failed() { answer.trySend(FAILED) }

    fun canInstall(c: Context) = c.packageManager.canRequestPackageInstalls()

    /** Installs the app version the PC offers. Returns a sentence for the user. */
    private suspend fun run(c: Context): String = withContext(Dispatchers.IO) {
        val offer = PhoneLink.offer.value
        if (offer != null) return@withContext try {
            val http = PhoneLink.http
            val r = check(offer.second, http)
            if (r == null) "The app is up to date." else {
                val apk = download(c, r, http)
                progress.value = "Installing… The app closes for a moment."
                install(c, apk)
            }
        } catch (e: CancellationException) { throw e } catch (_: Damaged) { "The update was damaged or altered, so it was not installed." }
        catch (_: Exception) { "The update stopped: the connection to your PC was lost. Press Update again." }
        engine()
    }

    private suspend fun engine() = try { if (Backup.update()) "Online engine updated to ${Backup.version()}." else "Everything is up to date." } catch (e: CancellationException) { throw e } catch (e: Exception) { "Online engine: " + Online.explain(e) }

    fun schedule(c: Context) {
        WorkManager.getInstance(c).enqueueUniquePeriodicWork("updates", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<UpdateWorker>(1, TimeUnit.DAYS).setInitialDelay(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build()).build())
        WorkManager.getInstance(c).enqueueUniquePeriodicWork("releases", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ReleaseWorker>(1, TimeUnit.DAYS).setInitialDelay(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build()).build())
    }
}

/** Once a day: keeps the online engine fresh. It never installs the app, because that would close it while in use. */
class UpdateWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        runCatching { Backup.update() }
        Result.success()
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                IntentCompat.getParcelableExtra(i, Intent.EXTRA_INTENT, Intent::class.java)?.let { runCatching { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> Updates.failed()
        }
    }
}

/** Android closes the app to update it, so this tells the user it is done. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val m = c.getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(NotificationChannel("updates", "Updates", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        runCatching { m.notify(8, NotificationCompat.Builder(c, "updates").setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle("Sonora is updated")
            .setContentText("Version ${BuildConfig.VERSION_NAME}. Tap to open.").setContentIntent(open).setAutoCancel(true).build()) }
    }
}
