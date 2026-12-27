package app.sonora.player

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/** The real server and the real client over real TLS, on this machine's loopback address. */
class LinkTest {
    private fun held() = HeldCertificate.Builder().ecdsa256().duration(1, TimeUnit.DAYS).build()
    private inner class Phone(val held: HeldCertificate = held()) {
        val db = Db(memorySql())
        val engine = SyncEngine(db, Wire.random(8))
        fun client(print: String) = LinkClient(print, held) { null }
        fun pair(i: Invite = PcLink.state.value.invite!!): LinkClient = client(i.print).also { engine.account(it.pair(i, "Test phone").getString("hub")) }
    }
    private fun invite(): Invite { PcLink.invite(); return PcLink.state.value.invite!! }
    private fun fails(what: String, f: () -> Any?): Throwable { val e = runCatching(f).exceptionOrNull(); assertNotNull("$what should fail", e); return e!! }

    @Before fun clean() { PcLink.endInvite(); PcLink.state.value.devices.forEach { PcLink.unpair(it.print) } }

    @Test fun codeSurvivesBeingShownAndScanned() {
        val i = Invite("ab".repeat(32), "cd".repeat(16), 47655, listOf("192.168.1.28", "10.0.0.5"), "My PC / ünï, 100%")
        assertEquals(i, Invite.parse(i.toString()))
        for (bad in listOf("", "https://example.com", "SONORA1/xx/yy/1/1.1.1.1/a", i.toString().replace("47655", "99999"))) assertNull(bad, Invite.parse(bad))
    }

    @Test fun pairingWorksOnceAndOnlyWithTheRightCode() {
        val i = invite()
        val thief = Phone()
        assertTrue(fails("wrong code") { thief.pair(i.copy(secret = "0".repeat(32))) } is Unpaired)
        assertTrue("wrong code must not pair", PcLink.state.value.devices.isEmpty())
        Phone().pair(i)
        assertEquals(listOf("Test phone"), PcLink.state.value.devices.map { it.name })
        assertNull("the code closes after use", PcLink.state.value.invite)
        fails("used code") { thief.pair(i) }
        assertEquals(1, PcLink.state.value.devices.size)
    }

    /** The phone sees and steers what the PC plays; a stranger does neither. */
    @Test fun aPairedPhoneIsARemoteControl() {
        val e = PcEngine(); PcLink.player = e
        try {
            val c = Phone().pair(invite())
            fun cmd(what: String, n: Long = 0) = c.player(JSONObject().put("do", what).put("n", n))
            assertEquals("", c.player().getString("title"))
            val list = (1..3).map { Song("yt:" + "remote%05d".format(it), "Remote $it", "Far", "YouTube", 100_000, null) }
            c.player(JSONObject().put("do", "play").put("songs", org.json.JSONArray(list.map { it.toJson() } + JSONObject().put("k", "file:/etc/passwd").put("t", "x"))).put("index", 1).put("n", 0))
            c.player().let { assertEquals("Remote 2", it.getString("title")); assertEquals("only online songs are taken", 3, it.getJSONArray("queue").length()) }
            cmd("pause"); assertEquals("Remote 3", cmd("next").getString("title")); assertEquals("Remote 1", cmd("jump", 0).getString("title")); assertEquals(40, cmd("volume", 40).getInt("volume"))
            cmd("like").let { assertTrue("liked: $it", it.getBoolean("liked")) }; cmd("like").let { assertTrue("not liked any more: $it", !it.getBoolean("liked")) }
            val twice = JSONObject().put("do", "like").put("id", "same"); c.player(twice); assertTrue("sent twice, done once", c.player(twice).getBoolean("liked")); cmd("like")
            cmd("nonsense"); cmd("jump", 99)
            assertEquals(Repeat.ALL, cmd("repeat").getInt("repeat")); cmd("volume", 100)
            PcLink.unpair(PcLink.state.value.devices[0].print); assertTrue(fails("after unpairing") { c.player() } is Unpaired)
        } finally { PcLink.player = null; e.pause(); e.close() }
    }

    @Test fun guessingClosesTheCode() {
        val i = invite()
        val c = Phone()
        repeat(5) { fails("guess $it") { c.pair(i.copy(secret = Wire.random(16))) } }
        fails("right code after five wrong ones") { Phone().pair(i) }
        assertTrue(PcLink.state.value.devices.isEmpty())
    }

    @Test fun strangersAreRefused() {
        val good = Phone()
        val c = good.pair(invite())
        assertTrue(c.hello(listOf(c.address!!)).has("hub"))
        val print = c.print
        // A stranger who knows the address and the PC's certificate, but was never paired.
        val s = Phone().client(print)
        fails("stranger") { s.hello(listOf(c.address!!)) }
        // Even while the PC shows a code for somebody else, nothing but pairing is open.
        invite()
        for (path in listOf("/hello", "/pull?after=0&limit=9", "/wait?after=0", "/update", "/apk/arm64-v8a")) assertEquals(path, 403, raw(held(), c.address!!, path))
        PcLink.endInvite()
        // Without any certificate, and with a certificate but no pairing: the connection itself fails.
        fails("no certificate") { raw(null, c.address!!, "/hello") }
        fails("unknown certificate") { raw(held(), c.address!!, "/hello") }
        assertTrue("the paired phone still works", c.hello(listOf(c.address!!)).has("hub"))
    }

    private fun raw(held: HeldCertificate?, address: String, path: String): Int {
        val any = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) {}
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }
        val ssl = if (held != null) Wire.tls(held, any) else javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, arrayOf(any), null) }
        return OkHttpClient.Builder().sslSocketFactory(ssl.socketFactory, any).hostnameVerifier { _, _ -> true }.build().newCall(Request.Builder().url("https://$address$path").build()).execute().use { it.code }
    }

    @Test fun aFakePcIsRefused() {
        val c = Phone().pair(invite())
        // Same address, but the phone expects a different certificate.
        fails("wrong PC") { Phone().client("0".repeat(64)).hello(listOf(c.address!!)) }
    }

    @Test fun playlistsTravelBothWaysAndUnpairingCutsTheLine() {
        val phone = Phone()
        fun song(n: Int) = Song("yt:" + "test%07d".format(n), "Söng “$n” 🎵", "A & B", "", 1000, "https://x/y.jpg")
        val c = phone.pair(invite())
        val list = phone.db.createPlaylist("From phone")
        phone.db.saveTracks((1..450).map(::song)); phone.db.setItems(list, (1..450).map { song(it).key }); phone.db.setLiked(song(3).key, true)
        phone.engine.sync(c)
        until("the PC shows it") { Db.get().playlists().any { it.name == "From phone" && it.keys == (1..450).map { n -> song(n).key } } }
        assertTrue(song(3).key in Db.get().liked())
        assertEquals("Söng “7” 🎵", Db.get().tracks().first { it.key == song(7).key }.title)

        // A change on the PC wakes the waiting phone at once.
        var woke = 0L
        val t = thread { c.await(phone.engine.cursor); woke = System.nanoTime() }
        Thread.sleep(500); assertEquals(0L, woke)
        val start = System.nanoTime()
        Db.get().renamePlaylist(Db.get().playlists().first { it.name == "From phone" }.id, "Renamed on PC"); PcLink.touch()
        t.join(5000); assertTrue("took ${(woke - start) / 1_000_000} ms", woke - start in 1..2_000_000_000)
        phone.engine.sync(c); assertEquals(listOf("Renamed on PC"), phone.db.playlists().map { it.name }.filter { it != "Mix" })
        until("the last sync time is noted") { runCatching { thread { c.await(phone.engine.cursor) } }; Thread.sleep(200); PcLink.state.value.devices[0].lastSync > 0 }

        // Unpairing on the PC ends an open request immediately and everything after it.
        var end: Throwable? = null
        val w = thread { end = runCatching { c.await(Long.MAX_VALUE / 2) }.exceptionOrNull() }
        Thread.sleep(500); PcLink.unpair(PcLink.state.value.devices[0].print); w.join(3000)
        assertTrue("$end", end is Unpaired)
        assertTrue(fails("sync after unpairing") { phone.engine.sync(c) } is Unpaired)
        assertTrue(fails("hello after unpairing") { c.hello(listOf(c.address!!)) } is Unpaired)
        assertEquals("playlists stay", 1, phone.db.playlists().size)
        // Pairing again with a new code works.
        phone.pair(invite()); assertEquals(1, PcLink.state.value.devices.size)
    }

    /** Linux and Windows on one PC often read its clock differently, so one of them is hours off. Certificates are then "from the future" or older than the clock. */
    @Test fun aWrongClockDoesNotStopPairing() {
        for (hours in listOf(6L, -6L, 30L * 24)) {
            val from = System.currentTimeMillis() + hours * 3_600_000
            val c = Phone(HeldCertificate.Builder().ecdsa256().validityInterval(from, from + 36_500L * 86_400_000).build()).pair(invite())
            assertTrue("$hours hours", c.hello(listOf(c.address!!)).has("hub"))
        }
        val old = Phone(HeldCertificate.Builder().ecdsa256().validityInterval(1_000_000_000_000, 1_100_000_000_000).build()).pair(invite())
        assertTrue("a certificate that ran out", old.hello(listOf(old.address!!)).has("hub"))
    }

    /** Until 0.7.1 each connection on Windows waited five seconds for the name of the phone, and the phone gave up. */
    @Test fun nobodyAsksForTheNameOfAPhone() {
        val t = System.nanoTime()
        assertEquals("10.9.8.7", java.net.InetAddress.getByAddress(byteArrayOf(10, 9, 8, 7)).hostName)
        assertTrue("took ${(System.nanoTime() - t) / 1_000_000} ms", System.nanoTime() - t < 200_000_000)
        assertEquals("127.0.0.1", java.net.InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)).hostName)
        assertTrue("addresses are still found", java.net.InetAddress.getByName("localhost").isLoopbackAddress)
    }

    /** A PC whose data is gone doesn't know the phone. The phone must hear that, not "use the same Wi-Fi". */
    @Test fun aForgottenPhoneIsToldSo() {
        val a = Phone(); val c = a.pair(invite()); val b = Phone().pair(invite())
        val at = c.address!!; val stranger = Phone().client(c.print)
        assertTrue(fails("never paired") { stranger.hello(listOf(at)) } is Stranger)
        invite(); assertTrue(fails("never paired, while a code is shown") { Phone().client(c.print).hello(listOf(at)) } is Stranger); PcLink.endInvite()
        assertTrue("another PC at that address is just not found", fails("wrong PC") { Phone().client("0".repeat(64)).hello(listOf(at)) } is NotFound)
        assertTrue("the paired phone still works", c.hello(listOf(at)).has("hub"))
        assertTrue(b.hello(listOf(at)).has("hub"))
    }

    @Test fun theRealTimeWinsOverAWrongClock() {
        var wall = 1_800_000_000_000; var nano = 5_000_000_000L
        fun pass(ms: Long) { wall += ms; nano += ms * 1_000_000 }
        val real = wall + 20_700_000 // 5 hours 45 minutes, as on the owner's PC
        val t = TrueTime({ wall }, { nano })
        assertEquals("nobody said anything yet", wall, t.now()); assertTrue(!t.sure)
        t.heard(real); assertEquals(real, t.now()); assertTrue(t.sure)
        pass(60_000); assertEquals(real + 60_000, t.now())
        wall += 3_600_000; assertEquals("asleep for an hour", real + 3_660_000, t.now())
        val u = TrueTime({ wall }, { nano }); val r = wall + 20_700_000
        u.heard(r); pass(5000); wall += 20_700_400
        assertEquals("the system put its clock right", wall, u.now()); pass(1000); assertEquals(wall, u.now())
        u.heard(wall + 4000); assertEquals("a few seconds don't matter", wall, u.now())
    }

    @Test fun thePhoneTellsThePcTheTime() {
        val c = Phone().pair(invite())
        val o = c.hello(listOf(c.address!!)); assertTrue(kotlin.math.abs(o.getLong("now") - Clock.now()) < 5000); assertEquals(0L, c.offset)
    }

    @Test fun thePhoneCanLeave() {
        val c = Phone().pair(invite())
        c.bye()
        assertTrue(PcLink.state.value.devices.isEmpty())
        fails("after leaving") { c.hello(listOf(c.address!!)) }
    }

    @Test fun nonsenseDoesNotHurtThePc() {
        val held = held()
        val p = Phone(held); val c = p.pair(invite())
        for (path in listOf("/pull", "/pull?after=x&limit=1", "/pull?after=0&limit=99999999999", "/wait?after=", "/apk/../../../etc/passwd", "/apk/nope", "/nope", "/push")) assertTrue(path, raw(held, c.address!!, path) in listOf(400, 404))
        assertTrue(fails("huge entry") { c.push(listOf(Entry("k:yt:aaaaaaaaaaa", "x".repeat(600_000), 1))) } is IOException)
        assertTrue(fails("strange entry") { c.push(listOf(Entry("x", "{}", 1))) } is IOException)
        assertEquals("a time in the future is brought back to now", true, c.push(listOf(Entry("k:yt:aaaaaaaaaaa", null, Long.MAX_VALUE)))[0].at <= System.currentTimeMillis())
        assertTrue(c.hello(listOf(c.address!!)).has("seq"))
    }

    private fun until(what: String, f: () -> Boolean) { repeat(100) { if (f()) return; Thread.sleep(100) }; throw AssertionError("not reached: $what") }

    companion object {
        init { PcLink.init() }
        @AfterClass @JvmStatic fun end() { PcLink.endInvite() }
    }
}
