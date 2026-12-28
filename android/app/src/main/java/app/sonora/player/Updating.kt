package app.sonora.player

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.ByteArrayInputStream
import java.io.File
import java.security.PublicKey
import java.security.cert.Certificate
import java.security.cert.CertificateFactory

/** How a new version gets onto this phone. */
object Updating {
    /** Tests put another address here. */
    @Volatile var feed = Versions.FEED
    const val able = true
    val folder get() = File(Platform.app.cacheDir, "github")

    @Suppress("DEPRECATION")
    private fun signers(p: PackageInfo?): List<Certificate> {
        val all = if (Build.VERSION.SDK_INT >= 28) p?.signingInfo?.apkContentsSigners else p?.signatures
        return all.orEmpty().map { CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(it.toByteArray())) }
    }
    @Suppress("DEPRECATION")
    private val how = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    private fun mine(c: Context = Platform.app) = signers(c.packageManager.getPackageInfo(c.packageName, how))
    /** The app knows its own signature, so it also knows whose list of files to believe. */
    val key: PublicKey get() = mine().first().publicKey

    fun pick(version: String, names: List<String>): String? = pick(version, names, Build.SUPPORTED_ABIS.toList())
    fun pick(version: String, names: List<String>, abis: List<String>): String? = when {
        "arm64-v8a" in abis -> "Sonora-$version.apk"
        "armeabi-v7a" in abis -> "Sonora-$version-old-32bit-phones.apk"
        else -> null
    }?.takeIf { it in names }

    /** Android would refuse a foreign app as well. Asked here first, the user gets a clear answer instead of a system error. */
    fun check(c: Context, f: File) {
        val p = c.packageManager.getPackageArchiveInfo(f.path, how)
        val by = signers(p).toSet()
        if (p?.packageName != c.packageName || by.isEmpty() || by != mine(c).toSet()) throw Versions.NotOurs("This update is not signed by Sonora, so it was not installed.")
    }

    fun clean() { runCatching { folder.deleteRecursively() } }
}
