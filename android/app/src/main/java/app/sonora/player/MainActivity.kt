package app.sonora.player

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope

/** Keeps the player state alive while Android recreates the screen. */
class Holder(app: Application) : AndroidViewModel(app) {
    private val engine = MediaEngine(app)
    val vm = PlayerVm(viewModelScope, engine)
    override fun onCleared() = engine.close()
}

class MainActivity : ComponentActivity() {
    private val holder: Holder by viewModels()
    private val vm get() = holder.vm
    private val audio = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    private var granted by mutableStateOf(false)
    private var shared by mutableStateOf<String?>(null)
    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { check() }

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = PhoneLink.hurry()
    }

    private fun check() {
        granted = checkSelfPermission(audio) == PackageManager.PERMISSION_GRANTED
        // Online playlists and downloads need no permission.
        vm.refresh()
    }

    private fun request() = ask.launch(if (Build.VERSION.SDK_INT >= 33) arrayOf(audio, Manifest.permission.POST_NOTIFICATIONS) else arrayOf(audio))

    private fun openSettings() = startActivity(Intent(ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) take(intent)
        if (savedInstanceState == null && checkSelfPermission(audio) != PackageManager.PERMISSION_GRANTED) request()
        // Before Android 9 something always has the focus, by itself the search box, and then the keyboard pops up. The frame around the app takes it instead.
        if (Build.VERSION.SDK_INT < 28) findViewById<android.view.View>(android.R.id.content).isFocusableInTouchMode = true
        setContent {
            // A new size needs new measures everywhere, dialogs and menus included. The page and the music stay.
            LaunchedEffect(Zoom.percent) { if (Zoom.percent != size) recreate() }
            val lens = remember { Lens() }
            Magnified(lens) { AppTheme(vm.accent, vm.mode, vm.style) { Root(vm, Access(granted, ::request, ::openSettings), shared) { shared = null } } }
        }
    }

    /** The size this screen was made with. */
    private var size = 100
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        size = Zoom.percent
        if (size != 100) applyOverrideConfiguration(Configuration().apply { fontScale = 0f; densityDpi = base.resources.configuration.densityDpi * size / 100 })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    /** Text shared from another app: its first link if it has one. */
    private fun take(i: Intent?) {
        if (Cloud.configured && Cloud.finish(i)) return
        if (i?.action == DOWNLOADS) vm.wish = "downloads"
        if (i?.action == CANCEL_DOWNLOADS) vm.wish = "cancel downloads"
        if (i?.action != Intent.ACTION_SEND) return
        val text = i.getStringExtra(Intent.EXTRA_TEXT)?.take(2000) ?: return
        shared = Regex("https?://\\S+").find(text)?.value ?: text
    }

    /** Also picks up songs added, or permission changed, while the app was in the background. */
    override fun onStart() {
        super.onStart()
        check()
        PhoneLink.foreground(true)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
        Updates.resume(this)
    }

    companion object {
        const val DOWNLOADS = "app.sonora.DOWNLOADS"
        const val CANCEL_DOWNLOADS = "app.sonora.CANCEL_DOWNLOADS"
    }

    override fun onStop() {
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
        PhoneLink.foreground(false)
        super.onStop()
    }
}
