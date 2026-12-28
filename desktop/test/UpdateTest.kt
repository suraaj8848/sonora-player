package app.sonora.player

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files as F
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature

/** New versions from an imitated GitHub: only what is signed, whole and newer is ever kept. */
class UpdateTest {
    private val ours = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair(); private val theirs = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val app = ByteArray(3_000_000).also { kotlin.random.Random(1).nextBytes(it) }
    private val folder = F.createTempDirectory("update").toFile().resolve("update")
    private fun hex(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private val files = HashMap<String, ByteArray>(); @Volatile private var cut = -1; @Volatile private var slow = false
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { executor = java.util.concurrent.Executors.newCachedThreadPool(); createContext("/") { x ->
        val b = files[x.requestURI.path.drop(1)]; if (b == null) x.sendResponseHeaders(404, -1) else { x.sendResponseHeaders(200, b.size.toLong())
            runCatching { x.responseBody.use { o -> var at = 0; while (at < b.size) { if (cut in 0..at) throw java.io.IOException("cut"); val n = minOf(50_000, b.size - at); o.write(b, at, n); o.flush(); at += n; if (slow) Thread.sleep(30) } } } }; x.close() }; start() }
    private val at = "http://127.0.0.1:${server.address.port}"
    @After fun end() { server.stop(0); folder.parentFile.deleteRecursively() }

    private fun release(v: String, name: String = "Sonora-$v.apk", bytes: ByteArray = app, signer: java.security.KeyPair = ours, says: String = v, listed: ByteArray = bytes, sums: Boolean = true) {
        val list = "Sonora $says\n${hex(listed)}  $name\n".toByteArray(); files[name] = bytes
        files[Versions.SUMS] = list; files[Versions.SIGNED] = Signature.getInstance("SHA256withRSA").run { initSign(signer.private); update(list); sign() }
        fun a(n: String) = JSONObject().put("name", n).put("size", files.getValue(n).size).put("browser_download_url", "$at/$n")
        files["latest"] = JSONObject().put("tag_name", "v$v").put("body", "New things").put("assets", JSONArray(listOf(a(name)) + if (sums) listOf(a(Versions.SUMS), a(Versions.SIGNED)) else emptyList())).toString().toByteArray()
    }
    private fun look(now: String = "0.8.0") = Versions.look(Online.http, "$at/latest", now, ours.public) { v, names -> "Sonora-$v.apk".takeIf { it in names } }
    private fun refused(what: String, f: () -> Unit) { try { f(); fail("accepted: $what") } catch (e: Versions.NotOurs) { assertTrue(e.message!!.contains("installed")) } }
    private fun empty() = assertFalse("nothing is left behind", folder.exists() && folder.walk().any { it.isFile })

    @Test fun aNewVersionIsFoundAndFetched() = runBlocking {
        release("0.9.0"); val n = look()!!; assertEquals("0.9.0", n.version); assertEquals("New things", n.notes); val said = ArrayList<Int>()
        val f = Versions.fetch(Online.http, n, folder) { said += it }; assertTrue(f.readBytes().contentEquals(app)); assertEquals("Sonora-0.9.0.apk", f.name); assertEquals(100, said.last()); assertEquals(said.sorted(), said)
        assertNull("the same version", look("0.9.0")); assertNull("an older one", look("0.10.0")); release("0.10.0"); assertEquals("0.10.0", look("0.9.3")!!.version)
        release("1.0.0", name = "Sonora-1.0.0.zip"); assertNull("nothing for this system", look())
        files["latest"] = JSONObject().put("tag_name", "nonsense").put("assets", JSONArray()).toString().toByteArray(); assertNull(look())
    }

    @Test fun onlyWhatWeSignedIsTaken() = runBlocking {
        release("0.9.0", signer = theirs); refused("signed by somebody else") { look() }
        release("0.9.0", sums = false); refused("not signed") { look() }
        release("0.9.0", says = "0.8.5"); refused("an old list as a new version") { look() }
        release("0.9.0"); files[Versions.SUMS] = files[Versions.SUMS]!!.toString(Charsets.UTF_8).replace(hex(app), "0".repeat(64)).toByteArray(); refused("a changed list") { look() }
        release("0.9.0"); files[Versions.SIGNED] = "x".toByteArray(); refused("a broken signature") { look() }
        // The list is ours, the file is not.
        val bad = app.copyOf().also { it[1_500_000] = (it[1_500_000] + 1).toByte() }; release("0.9.0", bytes = bad, listed = app); val n = look()!!
        try { Versions.fetch(Online.http, n, folder); fail("accepted a damaged file") } catch (e: Versions.NotOurs) {}; empty()
        release("0.9.0", bytes = app + app, listed = app); val long = look()!!.copy(size = app.size.toLong()); try { Versions.fetch(Online.http, long, folder); fail("accepted a longer file") } catch (e: Versions.NotOurs) {}; empty()
        assertTrue("the key in the app can check", Updating.key.algorithm == "RSA" && Updating.key.encoded.size > 500)
    }

    @Test fun brokenDownloadsDoNoHarm() = runBlocking {
        release("0.9.0"); val n = look()!!
        cut = 1_000_000; try { Versions.fetch(Online.http, n, folder); fail("half a file") } catch (e: Exception) { assertTrue(Versions.explain(e), "still works" in Versions.explain(e)) }; empty(); cut = -1
        try { Versions.fetch(Online.http, n, folder, room = { 10 }); fail("no room") } catch (e: Versions.NoRoom) { assertTrue(Versions.explain(e).startsWith("Not enough room")) }; empty()
        slow = true; val job = async { runCatching { Versions.fetch(Online.http, n, folder) } }; delay(500); assertTrue(File(folder, "part").exists()); job.cancel(); job.join(); empty(); slow = false
        files.remove(n.file); try { Versions.fetch(Online.http, n, folder); fail("404") } catch (e: Exception) { assertEquals("There is no newer version.", Versions.explain(e)) }; empty()
        val away = "http://127.0.0.1:1/latest"; try { Versions.look(Online.http, away, "0.8.0", ours.public) { _, _ -> "x" }; fail("offline") } catch (e: Exception) { assertTrue(Versions.explain(e).startsWith("No internet")) }
        assertTrue(Versions.explain(java.io.IOException("write failed: ENOSPC (No space left on device)")).startsWith("Not enough room")); release("0.9.0"); assertTrue(Versions.fetch(Online.http, look()!!, folder).exists())
    }

    /** A real full disk, when the test may use a small one. */
    @Test fun aFullDiskDoesNoHarm() = runBlocking {
        val small = System.getenv("SONORA_SMALL_DISK")?.let(::File) ?: return@runBlocking println("no small disk here"); val at = File(small, "update")
        release("0.9.0"); try { Versions.fetch(Online.http, look()!!, at, room = { Long.MAX_VALUE }); fail("it cannot fit") } catch (e: Exception) { assertTrue(Versions.explain(e), Versions.explain(e).startsWith("Not enough room")) }
        assertFalse(at.exists() && at.walk().any { it.isFile })
    }
}
