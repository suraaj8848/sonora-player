package app.sonora.player

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import coil3.request.allowHardware
import coil3.toBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.ui.PlayerView
import java.io.File
import java.io.IOException
import java.net.DatagramSocket
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.SocketFactory

val Link: LinkSide get() = PhoneLink

private class AndroidSql(private val helper: SQLiteOpenHelper?, given: SQLiteDatabase? = null) : Sql {
    private val db by lazy { given ?: helper!!.writableDatabase }
    override fun exec(sql: String, vararg args: Any?) = if (args.isEmpty()) db.execSQL(sql) else db.execSQL(sql, args)
    override fun <T> rows(sql: String, vararg args: String, read: (Row) -> T): List<T> = db.rawQuery(sql, args).use { c ->
        val row = object : Row {
            override fun str(i: Int): String = c.getString(i)
            override fun strOrNull(i: Int): String? = c.getString(i)
            override fun long(i: Int) = c.getLong(i)
        }
        buildList { while (c.moveToNext()) add(read(row)) }
    }
    override fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try { return block().also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }
    override fun close() { helper?.close() }
}

/** A null name gives a database in memory, for tests. */
fun openSql(context: Context, name: String?): Sql = AndroidSql(object : SQLiteOpenHelper(context, name, null, Db.VERSION) {
    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)
    override fun onCreate(db: SQLiteDatabase) = Db.prepare(AndroidSql(null, db), 0)
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Db.prepare(AndroidSql(null, db), oldVersion)
})

object Platform {
    const val phone = true
    lateinit var app: Context; private set
    fun init(c: Context) { app = c.applicationContext }

    const val mobile = true
    /** The mouse pointer over an edge that can be dragged sideways. */
    val sideways = androidx.compose.ui.input.pointer.PointerIcon(android.view.PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW)
    const val device = "phone"
    const val emptyLibrary = "No music found on this phone yet."
    const val keyStorage = "encrypted on this phone"
    const val canShare = true
    val wallpaperColours = Build.VERSION.SDK_INT >= 31
    val code = BuildConfig.VERSION_CODE.toLong()
    const val version = BuildConfig.VERSION_NAME
    val cache: File get() = app.cacheDir
    val deviceName: String get() = Build.MODEL.take(60)
    private val net get() = app.getSystemService(ConnectivityManager::class.java)

    fun metered() = net.isActiveNetworkMetered
    /** Android brings the certificates of the internet itself. */
    fun trust(b: okhttp3.OkHttpClient.Builder) {}
    /** Android gives pictures back itself. */
    fun release(i: androidx.compose.ui.graphics.ImageBitmap) {}
    fun loadNative() = System.loadLibrary("music_jni")
    fun openDb(): Sql = openSql(app, "library.db")
    @Composable fun logo() = androidx.compose.ui.res.painterResource(R.drawable.logo)
    fun unescape(html: String) = android.text.Html.fromHtml(html, 0).toString()

    fun settings(name: String): Settings = object : Settings {
        private val p = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        // Versions before 0.5 stored numbers and switches with their own types.
        override fun get(k: String) = p.all[k]?.toString()
        override fun set(k: String, v: String?) = p.edit { if (v == null) remove(k) else putString(k, v) }
    }

    fun startDownloads() = Workers.downloads(app)
    fun startImports() = Workers.imports(app)

    fun copy(text: String): Boolean {
        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Song link", text))
        return Build.VERSION.SDK_INT < 33
    }
    fun share(text: String) = app.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    // ---- Files on this phone

    fun fileKey(uri: String) = uri.substringAfterLast('/')
    fun exists(uri: String) = if (uri.startsWith("file:")) File(uri.toUri().path!!).canRead() else runCatching { app.contentResolver.openFileDescriptor(uri.toUri(), "r")!!.close() }.isSuccess
    fun size(uri: String): Long = if (uri.startsWith("file:")) File(uri.toUri().path!!).length() else runCatching { app.contentResolver.openAssetFileDescriptor(uri.toUri(), "r")!!.use { it.length } }.getOrDefault(0L)
    fun delete(uri: String) { if (uri.startsWith("file:")) File(uri.toUri().path!!).delete() else app.contentResolver.delete(uri.toUri(), null, null) }

    /** When a music file came here. Known after `scan`. */
    @Volatile private var dates: Map<String, Long> = emptyMap()
    fun added(key: String): Long = dates[key] ?: 0L

    fun scan(): List<Song> = try {
        val cols = arrayOf("_id", "title", "artist", "album", "album_id", "duration", "date_added")
        val seen = HashMap<String, Long>()
        app.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols, "is_music != 0", null, null)?.use {
            buildList {
                while (it.moveToNext()) add(
                    // Android counts these in seconds.
                    Song(it.getLong(0).toString(), it.getString(1) ?: "Unknown title", clean(it, 2, "Unknown artist"),
                        clean(it, 3, "Unknown album"), it.getLong(5), "content://media/external/audio/albumart/${it.getLong(4)}").also { s -> seen[s.key] = it.getLong(6) * 1000 },
                )
            }
        }.orEmpty().also { dates = seen }
    } catch (_: SecurityException) {
        emptyList()
    }

    private fun clean(c: Cursor, i: Int, fallback: String) = c.getString(i).let { if (it.isNullOrBlank() || it == MediaStore.UNKNOWN_STRING) fallback else it }

    fun free(): Long = app.filesDir.usableSpace

    /** A picture as a square JPEG of at most 400 pixels. */
    fun shrink(b: ByteArray): ByteArray {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(b, 0, b.size, it) }
        // Reads a large photo in a smaller size right away, because all of it would not fit in memory.
        val i = BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = (minOf(size.outWidth, size.outHeight) / 400).coerceAtLeast(1) }) ?: throw IOException("Not a picture")
        val side = minOf(i.width, i.height)
        val square = Bitmap.createBitmap(i, (i.width - side) / 2, (i.height - side) / 2, side, side)
        return java.io.ByteArrayOutputStream().also { Bitmap.createScaledBitmap(square, minOf(side, 400), minOf(side, 400), true).compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    /** Copies a finished download to where downloads go now. Null if it is there already. */
    fun move(song: Song, uri: String): String? {
        if (Build.VERSION.SDK_INT < 29 || uri.startsWith("file:") == Prefs.inside()) return null
        val temp = File(cache, "move.m4a")
        try {
            app.contentResolver.openInputStream(uri.toUri())!!.use { i -> temp.outputStream().use { i.copyTo(it) } }
            return publish(song, temp)
        } finally { temp.delete() }
    }

    /** Moves a finished download into the phone's Music folder, or into the app's own storage if the user wants that. Returns its address. */
    fun publish(song: Song, temp: File): String {
        if (Build.VERSION.SDK_INT < 29 || Prefs.inside()) {
            // Android deletes these places together with the app.
            val dir = if (Prefs.inside()) File(app.filesDir, "downloads") else app.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: app.filesDir
            val f = File(dir.apply { mkdirs() }, song.id + ".m4a")
            temp.copyTo(f, overwrite = true)
            return Uri.fromFile(f).toString()
        }
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, Downloads.fileName(song))
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/Sonora")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = app.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Storage is unavailable")
        try {
            app.contentResolver.openOutputStream(uri)!!.use { o -> temp.inputStream().use { it.copyTo(o) } }
            app.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            app.contentResolver.delete(uri, null, null)
            throw e
        }
        return uri.toString()
    }

    // ---- Wi-Fi, for the link to the PC

    @Suppress("DEPRECATION")
    private fun wifi(): Network? = net.allNetworks.firstOrNull { n -> net.getNetworkCapabilities(n)?.let { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) } == true }
    /** Null when the phone itself is the hotspot; the normal route is right then. */
    fun lanSockets(): SocketFactory? = wifi()?.socketFactory
    fun bindLan(s: DatagramSocket) { wifi()?.bindSocket(s) }

    /** Null for anything that is not a well-formed key. */
    fun playUri(key: String, video: Boolean = false): Uri? {
        key.toLongOrNull()?.let { return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, it) }
        return if (Song.valid(key)) Uri.parse("sonora://yt/${key.drop(3)}" + if (video) "?video=1" else "") else null
    }
}

/** Small secrets, encrypted with a key that never leaves the phone's secure storage. */
object Secrets {
    private const val ALIAS = "sonora-secrets"
    private val prefs by lazy { Platform.settings("secrets") }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    fun save(value: String, name: String) {
        if (value.isBlank()) { prefs[name] = null; return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        prefs[name] = Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray()), Base64.NO_WRAP)
    }

    fun load(name: String): String? = runCatching {
        val sealed = Base64.decode(prefs[name] ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12)) }
        String(cipher.doFinal(sealed, 12, sealed.size - 12))
    }.getOrNull()
}

@Composable
fun wallpaperScheme(dark: Boolean): ColorScheme = LocalContext.current.let { if (Build.VERSION.SDK_INT < 31) error("Not offered") else if (dark) dynamicDarkColorScheme(it) else dynamicLightColorScheme(it) }

/** A small copy of a picture. The big one in the memory of the picture loader stays as it is. */
suspend fun pixels(context: coil3.PlatformContext, data: Any, size: Int = 40): Pixels? {
    val r = coil3.request.ImageRequest.Builder(context).data(data).size(size).memoryCachePolicy(coil3.request.CachePolicy.DISABLED).allowHardware(false).build()
    val b = (coil3.SingletonImageLoader.get(context).execute(r) as? coil3.request.SuccessResult)?.image?.toBitmap() ?: return null
    return Pixels(b.width, b.height, IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) })
}
fun Pixels.image(): androidx.compose.ui.graphics.ImageBitmap = Bitmap.createBitmap(all, w, h, Bitmap.Config.ARGB_8888).asImageBitmap()

/** The phone's own font. */
val CLASSIC_FONT: androidx.compose.ui.text.font.FontFamily = androidx.compose.ui.text.font.FontFamily.Default

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val FONT = androidx.compose.ui.text.font.FontFamily(listOf(400, 500, 600, 700).map { w ->
    androidx.compose.ui.text.font.Font(R.font.figtree, androidx.compose.ui.text.font.FontWeight(w), variationSettings = androidx.compose.ui.text.font.FontVariation.Settings(androidx.compose.ui.text.font.FontVariation.weight(w)))
})

@Composable
fun SystemBars(dark: Boolean) {
    val window = (LocalContext.current as? android.app.Activity)?.window ?: return
    LaunchedEffect(dark) {
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).run {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}

@Composable
fun BackPress(enabled: Boolean, back: () -> Unit) = BackHandler(enabled, back)

@Composable
fun rememberFilePicker(pictures: Boolean = false, picked: (PickedFile) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val r = Platform.app.contentResolver
        val name = runCatching { r.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()
        picked(PickedFile(name) { r.openInputStream(uri) ?: throw IOException("No file") })
    }
    return { launcher.launch(arrayOf(if (pictures) "image/*" else "*/*")) }
}

/** Asks where a file should go, and writes it there. */
@Composable
fun rememberFileSaver(done: (Boolean) -> Unit): (name: String, bytes: ByteArray) -> Unit {
    val waiting = remember { arrayOfNulls<ByteArray>(1) }
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val b = waiting[0]; waiting[0] = null
        if (uri != null && b != null) scope.launch { done(withContext(Dispatchers.IO) { runCatching { Platform.app.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(b) } }.isSuccess }) }
    }
    return { name, bytes -> waiting[0] = bytes; launcher.launch(name) }
}

@Composable
fun VideoSurface(vm: PlayerVm, modifier: Modifier) {
    val player = (vm.engine as MediaEngine).controller
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.video(false) }
    AndroidView({ PlayerView(it).apply { useController = false } }, modifier, update = { it.player = player }, onRelease = { it.player = null })
}

// The phone has its own volume buttons and scrolls by touch.
@Composable fun Volume(vm: PlayerVm) {}
@Composable fun ListScrollbar(state: LazyListState, modifier: Modifier) {}
@Composable fun DeviceSettings(vm: PlayerVm) {}
