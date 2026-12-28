package app.sonora.player

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

/** New versions from an imitated GitHub on a real phone. Only runs when the address of one is given: see .github/workflows/update.yml. */
class NewVersionTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private val feed = InstrumentationRegistry.getArguments().getString("feed")
    private fun look(at: String) = Versions.look(Online.http, "$feed/$at/latest", BuildConfig.VERSION_NAME, Updating.key, Updating::pick)

    @Test fun aForeignOrDamagedFileIsRefused() = runBlocking { assumeTrue(feed != null)
        val good = Versions.fetch(Online.http, look("good")!!, Updating.folder); Updating.check(c, good); assertTrue(good.length() > 1_000_000)
        // Everything about it is right, except who signed it.
        val f = Versions.fetch(Online.http, look("foreign")!!, Updating.folder); try { Updating.check(c, f); fail("a foreign signature was accepted") } catch (e: Versions.NotOurs) { assertTrue(e.message!!, "not signed by Sonora" in e.message!!) }
        try { Versions.fetch(Online.http, look("damaged")!!, Updating.folder); fail("a damaged file was accepted") } catch (e: Versions.NotOurs) { assertTrue("damaged" in e.message!!) }; assertTrue("nothing is left", Updating.folder.walk().none { it.isFile })
        try { look("strangers"); fail("a list signed by somebody else was accepted") } catch (_: Versions.NotOurs) {}
        assertEquals("Sonora-1.0.0.apk", Updating.pick("1.0.0", listOf("Sonora-1.0.0.apk", "Sonora-1.0.0-old-32bit-phones.apk"), listOf("arm64-v8a", "armeabi-v7a"))); assertEquals("Sonora-1.0.0-old-32bit-phones.apk", Updating.pick("1.0.0", listOf("Sonora-1.0.0.apk", "Sonora-1.0.0-old-32bit-phones.apk"), listOf("armeabi-v7a")))
    }

    /** Two presses, as a user does it. When it works, Android ends this test together with the app. */
    @Test fun theButtonInstallsTheNewVersion() { assumeTrue(feed != null)
        val i = InstrumentationRegistry.getInstrumentation(); val a = i.startActivitySync(c.packageManager.getLaunchIntentForPackage(c.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); Updating.feed = "$feed/good/latest"
        val said = java.util.Collections.synchronizedList(ArrayList<String>()); Thread { runBlocking { Messages.flow.collect { said += it.text } } }.apply { isDaemon = true }.start(); Thread.sleep(3000)
        fun until(what: String, f: () -> Boolean) { repeat(300) { if (f()) return; Thread.sleep(200) }; fail("$what. progress ${Versions.progress.value}, said $said") }
        i.runOnMainSync { Updates.press(a) }; until("not found") { Versions.offer.value != null && Versions.progress.value == null }
        i.runOnMainSync { Updates.press(a) }; until("no download") { Versions.progress.value?.startsWith("Downloading") == true || Versions.progress.value?.startsWith("Installing") == true }
        Thread.sleep(150_000); fail("still running. progress ${Versions.progress.value}, said $said")
    }
}
