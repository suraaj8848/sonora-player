package app.sonora.player

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsExchange
import com.sun.net.httpserver.HttpsParameters
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.tls.HeldCertificate
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.BindException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.withLock

/**
 * The meeting point of both devices, kept in the PC's own database. The PC's sync engine and the phone's both talk to
 * it. The rules are those of cloud/setup.sql: a change is stored only if it is newer than what is there.
 */
class Hub(private val sql: Sql, private val now: () -> Long = Clock::now) : Remote {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var bell = 0

    val id: String by lazy {
        sql.transaction { sql.rows("SELECT v FROM hubmeta WHERE k='id'") { it.str(0) }.firstOrNull() ?: UUID.randomUUID().toString().also { sql.exec("INSERT INTO hubmeta VALUES('id',?)", it) } }
    }
    fun seq() = sql.rows("SELECT COALESCE(MAX(seq),0) FROM hub") { it.long(0) }.first()

    override fun push(entries: List<Entry>): List<Entry> {
        if (entries.size > 500 || entries.any { it.id.length !in 3..200 || (it.data?.length ?: 0) > 500_000 || it.at <= 0 }) throw IOException("Bad batch")
        val (stored, news) = sql.transaction {
            val before = seq()
            var seq = before
            val at = now()
            for (e in entries) {
                val mine = sql.rows("SELECT at FROM hub WHERE id=?", e.id) { it.long(0) }.firstOrNull() ?: 0
                val time = minOf(e.at, at)
                if (time > mine) sql.exec("INSERT OR REPLACE INTO hub VALUES(?,?,?,?)", e.id, e.data, time, ++seq)
            }
            entries.map { e -> sql.rows("SELECT id, data, at, seq FROM hub WHERE id=?", e.id, read = ::entry).first() } to (seq > before)
        }
        if (news) ring()
        return stored
    }

    private fun entry(r: Row) = Entry(r.str(0), r.strOrNull(1), r.long(2), r.long(3))
    override fun pull(after: Long, limit: Int) = sql.rows("SELECT id, data, at, seq FROM hub WHERE seq>? ORDER BY seq LIMIT ${limit.coerceIn(1, 1000)}", after.toString(), read = ::entry)

    /** Wakes every phone that waits for news. */
    fun ring() = lock.withLock { bell++; changed.signalAll() }

    /** Returns when there is something newer than `after`, when the bell rings, or when the time is up. */
    fun await(after: Long, ms: Long, stop: () -> Boolean) = lock.withLock {
        val heard = bell
        var left = TimeUnit.MILLISECONDS.toNanos(ms)
        while (left > 0 && bell == heard && !stop() && seq() <= after) left = changed.awaitNanos(left)
    }
}

/** The PC's side of the link: shows the pairing code, admits paired phones only, and hands out phone updates. */
object PcLink : LinkSide {
    data class Device(val print: String, val name: String, val lastSync: Long, val online: Boolean)
    data class State(val devices: List<Device> = emptyList(), val invite: Invite? = null, val problem: String? = null, val version: String? = null)

    val state = MutableStateFlow(State())
    private val saved by lazy { Platform.settings("link") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val db by lazy { Db.get() }
    val hub by lazy { Hub(db.sql) }
    override val engine: SyncEngine by lazy { SyncEngine(db, deviceId, Clock::now).also { it.account(hub.id) } }
    override val paired get() = state.value.devices.isNotEmpty()

    private val me: HeldCertificate get() = Wire.me
    private val print by lazy { Wire.print(me.certificate) }
    private val waiting = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
    private val seen = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private var pending: Job? = null
    private var server: HttpsServer? = null
    private var answers: DatagramSocket? = null
    private var port = 0
    private var expiry: Job? = null
    private var wrong = 0

    // ---- Remembered phones

    private fun load(name: String): Map<String, JSONObject> = JSONObject(saved[name] ?: "{}").let { o -> o.keys().asSequence().associateWith { o.getJSONObject(it) } }
    @Volatile private var known: Map<String, JSONObject> = emptyMap()
    @Volatile private var removed: Set<String> = emptySet()

    private fun store() {
        saved["devices"] = JSONObject(known).toString()
        saved["removed"] = JSONArray(removed.toList().takeLast(50)).toString()
        show()
    }

    private fun show() {
        val now = System.currentTimeMillis()
        state.value = state.value.copy(devices = known.map { (p, o) -> Device(p, o.getString("name"), o.optLong("last"), (waiting[p]?.get() ?: 0) > 0 || now - (seen[p] ?: 0) < 5000) }.sortedBy { it.name })
    }

    fun init() {
        known = load("devices")
        removed = runCatching { JSONArray(saved["removed"]).let { a -> List(a.length()) { a.getString(it) }.toSet() } }.getOrDefault(emptySet())
        show()
        state.value = state.value.copy(version = offer()?.optString("versionName"))
        engine
        if (known.isNotEmpty()) open()
        scope.launch { syncHere() }
        scope.launch { while (true) { delay(2000); if (known.isNotEmpty()) show() } }
    }

    // ---- This PC's own edits

    @Synchronized private fun syncHere() { if (engine.sync(hub)) { Downloads.bump(); Downloads.settle() } }

    override fun touch() {
        pending?.cancel()
        pending = scope.launch { engine.record(); delay(300); syncHere() }
    }

    /** Returns a sentence when no phone is there to sync with. */
    fun syncNow(): String {
        scope.launch { syncHere(); hub.ring() }
        val on = state.value.devices.filter { it.online }
        return if (on.isNotEmpty()) "Syncing with ${on.joinToString { it.name }}." else "Can't find ${state.value.devices.joinToString(" or ") { "“${it.name}”" }}. Open Sonora on it and use the same Wi-Fi."
    }

    // ---- Pairing

    /** This PC's addresses on real networks, leaving out Docker, virtual machines and VPNs. */
    fun addresses(): List<String> = System.getenv("SONORA_ADDRESS")?.split(',') ?: NetworkInterface.getNetworkInterfaces().toList()
        .filter { n -> runCatching { n.isUp && !n.isLoopback && !n.isPointToPoint && !n.isVirtual }.getOrDefault(false) && listOf("docker", "br-", "veth", "virbr", "vmnet", "vboxnet", "tun", "tap", "wg", "lxc").none { n.name.startsWith(it) } && !(windows && Regex("virtual|hyper-v|vmware|wsl|tap-|wireguard|wintun|vpn|bluetooth", RegexOption.IGNORE_CASE).containsMatchIn(n.displayName.orEmpty())) }
        .sortedBy { if (it.name.startsWith("w")) 0 else 1 }.flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().filter { !it.isLinkLocalAddress }.map { it.hostAddress }

    fun invite() {
        val hosts = addresses()
        if (hosts.isEmpty()) { state.value = state.value.copy(problem = "This PC is not on a network. Connect it to your Wi-Fi first."); return }
        try { open() } catch (e: IOException) { state.value = state.value.copy(problem = "The sync ports of this PC are in use by another program."); return }
        wrong = 0
        state.value = state.value.copy(invite = Invite(print, Wire.random(16), port, hosts, Platform.deviceName), problem = null)
        expiry?.cancel()
        expiry = scope.launch { delay(180_000); endInvite() }
    }

    fun endInvite() {
        expiry?.cancel()
        state.value = state.value.copy(invite = null, problem = null)
        if (known.isEmpty()) close()
    }

    @Synchronized private fun admit(cert: String, body: JSONObject): JSONObject? {
        val i = state.value.invite ?: return null
        if (!MessageDigest.isEqual(i.secret.toByteArray(), body.optString("secret").toByteArray())) { if (++wrong >= 5) endInvite(); return null }
        val name = body.optString("name").filter { !it.isISOControl() }.take(60).ifBlank { "Phone" }
        known = known + (cert to JSONObject().put("name", name))
        removed = removed - cert
        seen[cert] = System.currentTimeMillis()
        store()
        endInvite()
        Messages.show("Paired with $name.")
        return JSONObject().put("hub", hub.id)
    }

    @Synchronized fun unpair(cert: String) {
        known = known - cert
        removed = removed + cert
        store()
        // Ends its open request, so it learns at once.
        hub.ring()
    }

    // ---- The server

    private class Reply(val code: Int, val body: ByteArray = ByteArray(0))
    private fun ok(o: Any) = Reply(200, o.toString().toByteArray())

    /** The first check happens while connecting: a certificate nobody paired does not even get to speak. */
    private val trust = object : X509TrustManager {
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("Not a client")
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val p = Wire.print(chain?.firstOrNull() ?: throw CertificateException("No certificate"))
            if (p !in known && p !in removed && state.value.invite == null) throw CertificateException("Not paired")
        }
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }

    @Synchronized private fun open() {
        if (server != null) return
        val bind = System.getenv("SONORA_BIND")
        for (p in Wire.PORTS) {
            val s = try { HttpsServer.create(if (bind != null) InetSocketAddress(bind, p) else InetSocketAddress(p), 50) } catch (_: BindException) { continue }
            val u = try { DatagramSocket(if (bind != null) InetSocketAddress(bind, p) else InetSocketAddress(p)) } catch (_: BindException) { s.stop(0); continue }
            val tls = Wire.tls(me, trust)
            s.httpsConfigurator = object : HttpsConfigurator(tls) {
                override fun configure(params: HttpsParameters) = params.setSSLParameters(sslContext.defaultSSLParameters.apply { needClientAuth = true; protocols = arrayOf("TLSv1.3", "TLSv1.2") })
            }
            s.executor = Executors.newVirtualThreadPerTaskExecutor()
            s.createContext("/") { x -> x.use { handle(it) } }
            s.start()
            server = s; answers = u; port = p
            Thread.startVirtualThread { answer(u) }
            return
        }
        throw IOException("No free port")
    }

    @Synchronized private fun close() { server?.stop(0); answers?.close(); server = null; answers = null }

    /** Helps a paired phone find this PC again after its address changed. */
    private fun answer(u: DatagramSocket) {
        val ask = "sonora?${print.take(16)}"
        val say = "sonora!${print.take(16)} $port".toByteArray()
        while (!u.isClosed) try {
            val p = DatagramPacket(ByteArray(64), 64)
            u.receive(p)
            if (String(p.data, 0, p.length) == ask) u.send(DatagramPacket(say, say.size, p.socketAddress))
        } catch (_: IOException) { if (!u.isClosed) Thread.sleep(200) }
    }

    private fun handle(x: HttpExchange) {
        val cert = runCatching { Wire.print((x as HttpsExchange).sslSession.peerCertificates[0] as X509Certificate) }.getOrNull()
        val path = x.requestURI.path
        val q = x.requestURI.query.orEmpty().split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
        fun body() = x.requestBody.readNBytes(16_000_000).toString(Charsets.UTF_8)
        val r = try {
            when {
                cert == null -> Reply(403)
                path == "/pair" && x.requestMethod == "POST" -> admit(cert, JSONObject(x.requestBody.readNBytes(4000).toString(Charsets.UTF_8)))?.let(::ok) ?: Reply(410)
                // The second check happens on every request, so unpairing also ends connections that are already open.
                cert !in known -> Reply(if (cert in removed) 410 else 403)
                path == "/hello" -> ok(JSONObject().also { q["now"]?.toLongOrNull()?.let { t -> if (!Clock.sure && t > 1_790_000_000_000) Clock.heard(t) } }.put("hub", hub.id).put("seq", hub.seq()).put("name", Platform.deviceName).put("now", Clock.now())
                    .also { o -> offer()?.let { o.put("app", it.getLong("versionCode")).put("appName", it.getString("versionName")) } })
                path == "/push" -> ok(Wire.json(hub.push(Wire.entries(body())))).also { scope.launch { syncHere() } }
                path == "/pull" -> ok(Wire.json(hub.pull(q["after"]!!.toLong(), q["limit"]!!.toInt())))
                path == "/wait" -> wait(cert, q["after"]!!.toLong())
                path == "/bye" -> { synchronized(this) { known = known - cert; removed = removed + cert; store() }; Reply(200) }
                path == "/player" -> { if (x.requestMethod == "POST") command(JSONObject(body())); player?.let { ok(remote(it)) } ?: Reply(404) }
                path == "/update" -> offer()?.let(::ok) ?: Reply(404)
                path.startsWith("/apk/") -> return send(x, path.removePrefix("/apk/"))
                else -> Reply(404)
            }
        } catch (e: Exception) { if (e !is IOException) System.err.println("Link: $e"); Reply(400) }
        if (cert != null && cert in known) seen[cert] = System.currentTimeMillis()
        x.sendResponseHeaders(r.code, if (r.body.isEmpty()) -1 else r.body.size.toLong())
        if (r.body.isNotEmpty()) x.responseBody.write(r.body)
    }

    /** A phone asks for news only after it has sent and received everything, so this marks a finished sync. */
    private fun wait(cert: String, after: Long): Reply {
        if (after >= hub.seq()) synchronized(this) { known[cert]?.let { it.put("last", System.currentTimeMillis()); store() } }
        val n = waiting.getOrPut(cert) { AtomicInteger() }
        n.incrementAndGet()
        show()
        try { hub.await(after, 15_000) { cert !in known } } finally { n.decrementAndGet(); seen[cert] = System.currentTimeMillis() }
        return if (cert in known) ok(JSONObject().put("seq", hub.seq())) else Reply(410)
    }

    // ---- The phone as remote control

    @Volatile var player: PcEngine? = null

    private fun remote(e: PcEngine): JSONObject {
        val p = e.state.value
        return JSONObject().put("name", Platform.deviceName).put("title", p.item?.title.orEmpty()).put("artist", p.item?.artist.orEmpty()).put("art", p.item?.art?.takeIf { it.startsWith("https://") }.orEmpty()).put("key", p.key.orEmpty())
            .put("playing", p.playing || p.loading).put("position", e.position).put("duration", e.duration).put("volume", e.volume.value).put("shuffle", p.shuffle).put("repeat", p.repeat).put("index", p.index)
            .put("liked", p.key?.let(db::isLiked) == true).put("queue", JSONArray(p.queue.take(500).map { JSONObject().put("k", it.key).put("t", it.title).put("a", it.artist) }))
    }

    private val done = LinkedHashSet<String>()

    private fun command(o: JSONObject) {
        val e = player ?: return
        val id = o.optString("id")
        if (id.isNotEmpty()) synchronized(done) { if (!done.add(id)) return; if (done.size > 100) done.remove(done.first()) }
        val n = o.optLong("n")
        when (o.optString("do")) {
            "toggle" -> e.toggle(); "next" -> e.next(); "previous" -> e.previous(); "seek" -> e.seek(n); "volume" -> e.volume(n.toInt()); "jump" -> e.jump(n.toInt())
            "shuffle" -> e.shuffle(!e.state.value.shuffle); "repeat" -> e.repeat((e.state.value.repeat + 2) % 3); "pause" -> e.pause()
            "like" -> e.state.value.key?.let { k -> db.setLiked(k, !db.isLiked(k)); Downloads.bump(); touch() }
            "play" -> songsOf(o.getJSONArray("songs")).take(500).let { l -> if (l.isNotEmpty()) { db.saveTracks(l); Downloads.bump(); e.play(l, o.optInt("index").coerceIn(l.indices), n.coerceAtLeast(0), false) } }
        }
    }

    // ---- Phone updates

    private val shelf get() = File(System.getenv("SONORA_PHONE_APPS") ?: File(Platform.resources, "phone").path)
    /** The phone app packed with this PC app, as a list the phone's updater understands. */
    private fun offer(): JSONObject? = runCatching { JSONObject(File(shelf, "update.json").readText()) }.getOrNull()

    private fun send(x: HttpExchange, abi: String) {
        val f = File(shelf, "$abi.apk")
        if (!Regex("[a-z0-9_-]{3,20}").matches(abi) || !f.isFile) return x.sendResponseHeaders(404, -1)
        x.sendResponseHeaders(200, f.length())
        f.inputStream().use { it.copyTo(x.responseBody, 65536) }
    }
}
