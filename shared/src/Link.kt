package app.sonora.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.tls.HeldCertificate
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Direct Wi-Fi link between the phone and the PC. Each device has its own key and certificate. Pairing teaches each
 * side the other's certificate, and afterwards both refuse every other one, so nothing else on the Wi-Fi can read
 * or join the connection.
 */
object Wire {
    /** The PC listens on the first free one, for the link itself and for "where are you" calls. */
    val PORTS = 47655..47659

    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    fun print(c: X509Certificate) = hex(MessageDigest.getInstance("SHA-256").digest(c.encoded))
    fun random(bytes: Int) = hex(ByteArray(bytes).also { SecureRandom().nextBytes(it) })

    /** This device's own certificate, made on first use. The key is stored encrypted on the phone and private to the user on the PC. */
    val me: HeldCertificate by lazy {
        Secrets.load("link")?.let { runCatching { HeldCertificate.decode(it) }.getOrNull() } ?: HeldCertificate.Builder().commonName("Sonora").ecdsa256()
            .duration(36_500, TimeUnit.DAYS).build().also { Secrets.save(it.certificatePem() + it.privateKeyPkcs8Pem(), "link") }
    }

    fun tls(held: HeldCertificate, trust: X509TrustManager): SSLContext {
        val none = CharArray(0)
        val store = KeyStore.getInstance("PKCS12").apply { load(null, none); setKeyEntry("me", held.keyPair.private, none, arrayOf(held.certificate)) }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, none) }.keyManagers
        return SSLContext.getInstance("TLS").apply { init(keys, arrayOf(trust), null) }
    }

    fun json(e: List<Entry>) = JSONArray(e.map { JSONObject().put("id", it.id).put("data", it.data ?: JSONObject.NULL).put("at", it.at).put("seq", it.seq) })
    fun entries(text: String) = JSONArray(text).let { a -> List(a.length()) { i -> a.getJSONObject(i).let { Entry(it.getString("id"), if (it.isNull("data")) null else it.getString("data"), it.getLong("at"), it.optLong("seq")) } } }
}

/** What the QR code says. The secret works once and only while the code is on the screen. */
data class Invite(val print: String, val secret: String, val port: Int, val hosts: List<String>, val name: String) {
    override fun toString() = "SONORA1/$print/$secret/$port/${hosts.joinToString(",")}/${URLEncoder.encode(name, "UTF-8")}"

    companion object {
        private val shape = Regex("SONORA1/([0-9a-f]{64})/([0-9a-f]{32})/(\\d{4,5})/([0-9.,]{7,200})/([^/]{0,200})")
        fun parse(text: String): Invite? = shape.matchEntire(text.trim())?.destructured?.let { (p, s, port, hosts, name) ->
            Invite(p, s, port.toInt().takeIf { it in 1024..65535 } ?: return null, hosts.split(',').filter { it.isNotEmpty() }.take(8), runCatching { URLDecoder.decode(name, "UTF-8") }.getOrDefault("PC").take(60))
        }
    }
}

class Unpaired : IOException("Unpaired")
class NotFound : IOException("Not found")
/** The right PC is there, but it does not know this phone, for example after its data was deleted. */
class Stranger : IOException("Stranger")

/** The phone's end: speaks to one known PC and nothing else. */
class LinkClient(val print: String, held: HeldCertificate = Wire.me, private val sockets: () -> javax.net.SocketFactory? = Platform::lanSockets) : Remote {
    /** The right PC has shown its certificate during this call. */
    @Volatile private var met = false
    private val trust = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("Not a server")
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) { if (chain.isNullOrEmpty() || Wire.print(chain[0]) != print) throw CertificateException("Not the paired PC"); met = true }
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }
    private val ssl = Wire.tls(held, trust)
    // The certificate check above is stricter than a name check, and a home PC has no name to check.
    private val base = OkHttpClient.Builder().sslSocketFactory(ssl.socketFactory, trust).hostnameVerifier { _, _ -> true }.followRedirects(false)
        .connectTimeout(3, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).writeTimeout(15, TimeUnit.SECONDS).build()

    /** Android may prefer mobile data over a Wi-Fi without internet, so the link asks for the Wi-Fi itself. */
    val http: OkHttpClient get() = sockets()?.let { base.newBuilder().socketFactory(it).build() } ?: base
    private var client = base
    @Volatile var address: String? = null; private set
    /** PC clock minus this clock, when they differ enough to matter for "newest edit wins". */
    @Volatile var offset = 0L; private set

    private fun call(path: String, body: String? = null, host: String = address ?: throw NotFound(), wait: Long = 15): String {
        val c = client.newBuilder().readTimeout(wait, TimeUnit.SECONDS).build()
        val r = Request.Builder().url("https://$host$path").apply { if (body != null) post(body.toRequestBody("application/json".toMediaType())) }.build()
        val call = c.newCall(r)
        active += call
        try { call.execute().use {
            if (it.code == 410) throw Unpaired()
            if (it.code == 403) throw Stranger()
            if (!it.isSuccessful) throw IOException("PC answered ${it.code}")
            return it.body.string()
        } } finally { active -= call }
    }

    private val active = java.util.concurrent.ConcurrentHashMap.newKeySet<okhttp3.Call>()
    /** Ends every request of the link at once. An app update that is downloading carries on. */
    fun stop() = active.forEach { it.cancel() }

    /** Asks every address at once and keeps the first that answers with the right certificate. PCs before 0.7.2 take five seconds on Windows. */
    private fun first(hosts: List<String>, path: String, body: String?): String? {
        if (hosts.isEmpty()) return null
        val pool = Executors.newFixedThreadPool(hosts.size)
        try {
            met = false
            val race = ExecutorCompletionService<Pair<String, String>>(pool)
            hosts.forEach { h -> race.submit(Callable { h to call(path, body, h, 12) }) }
            var gone: IOException? = null
            repeat(hosts.size) {
                try { val (h, answer) = race.take().get(); address = h; return answer }
                catch (e: java.util.concurrent.ExecutionException) {
                    val c = e.cause
                    if (c is Unpaired) gone = c
                    // The PC hangs up without a word on a certificate it does not know.
                    else if (c is Stranger || met && c is IOException && c !is java.io.InterruptedIOException) gone = gone ?: Stranger()
                }
            }
            gone?.let { throw it }
            return null
        } finally { pool.shutdownNow() }
    }

    fun pair(i: Invite, name: String): JSONObject {
        client = http
        return JSONObject(first(i.hosts.map { "$it:${i.port}" }, "/pair", JSONObject().put("secret", i.secret).put("name", name).toString()) ?: throw NotFound())
    }

    /** Finds the PC at its last addresses, or by calling out on the Wi-Fi if it moved. Routers may block such calls, so its other ports are tried too. */
    fun hello(known: List<String>): JSONObject {
        client = http
        // The PC may have no internet and a wrong clock, so it is told the time if this phone is sure of it.
        fun path() = if (Clock.sure) "/hello?now=${Clock.now()}" else "/hello"
        val o = JSONObject(first(known, path(), null) ?: first((search() + nearby(known)).distinct() - known.toSet(), path(), null) ?: throw NotFound())
        val answered = Clock.now()
        // The PC writes the time just before it answers.
        val apart = o.getLong("now") - answered
        offset = if (kotlin.math.abs(apart) > 10_000) apart else 0
        return o
    }

    private fun nearby(known: List<String>) = known.map { it.substringBeforeLast(':') }.distinct().take(2).flatMap { h -> Wire.PORTS.map { "$h:$it" } }

    /** The question names the PC by a hash of its public certificate, so it tells a stranger nothing useful. */
    private fun search(): List<String> = runCatching {
        DatagramSocket(null).use { s ->
            s.broadcast = true
            s.soTimeout = 300
            Platform.bindLan(s)
            s.bind(InetSocketAddress(0))
            val ask = "sonora?${print.take(16)}".toByteArray()
            val everywhere = NetworkInterface.getNetworkInterfaces().toList().filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast }.toSet() + InetAddress.getByName("255.255.255.255")
            val found = LinkedHashSet<String>()
            repeat(4) {
                for (to in everywhere) for (port in Wire.PORTS) runCatching { s.send(DatagramPacket(ask, ask.size, to, port)) }
                val until = System.currentTimeMillis() + 300
                while (System.currentTimeMillis() < until) {
                    val p = DatagramPacket(ByteArray(64), 64)
                    try { s.receive(p) } catch (_: java.net.SocketTimeoutException) { break }
                    Regex("sonora!${print.take(16)} (\\d{4,5})").matchEntire(String(p.data, 0, p.length))?.let { found += p.address.hostAddress!! + ":" + it.groupValues[1] }
                }
                if (found.isNotEmpty()) return@use found.toList()
            }
            found.toList()
        }
    }.getOrDefault(emptyList())

    override fun push(entries: List<Entry>) = Wire.entries(call("/push", Wire.json(entries).toString()))
    override fun pull(after: Long, limit: Int) = Wire.entries(call("/pull?after=$after&limit=$limit"))
    /** Returns when the PC has something new, or after a while. */
    fun await(after: Long) = JSONObject(call("/wait?after=$after", wait = 40))
    fun bye() { call("/bye", "{}") }
    /** Shows what the PC plays, after doing `command` if there is one. The number lets the PC tell a command that got sent twice, after a dropped connection, from a second one. */
    fun player(command: JSONObject? = null): JSONObject {
        if (command != null && !command.has("id")) command.put("id", Wire.random(8))
        return JSONObject(call("/player", command?.toString(), wait = 5))
    }
}

/** What the shared screens need to know about the link, on either device. */
interface LinkSide {
    val engine: SyncEngine
    val paired: Boolean
    /** Called after any edit. Notes the time at once, then sends when the user pauses. */
    fun touch()
    fun playing(songs: List<Song>, index: Int, position: Long) { if (paired) engine.playing(Platform.deviceName, songs, index, position) }
}

/** Stays the same across pairings, so listening history is never counted twice. */
val deviceId: String by lazy { Platform.settings("link").let { s -> s["device"] ?: Wire.random(8).also { s["device"] = it } } }

/** One PC this phone is paired with. Linux and Windows on the same machine count as two. */
class Pc(val print: String, val name: String, val hosts: List<String>, val last: Long, val hub: String?) {
    fun copy(name: String = this.name, hosts: List<String> = this.hosts, last: Long = this.last, hub: String? = this.hub) = Pc(print, name, hosts, last, hub)
    fun json(): JSONObject = JSONObject().put("print", print).put("name", name).put("hosts", hosts.joinToString(",")).put("last", last).put("hub", hub ?: "")
    companion object {
        fun of(o: JSONObject) = Pc(o.getString("print"), o.optString("name").ifEmpty { "PC" }, o.optString("hosts").split(',').filter { it.isNotEmpty() }, o.optLong("last"), o.optString("hub").ifEmpty { null })
    }
}

/** The phone's side: pairing, automatic sync and its status. */
object PhoneLink : LinkSide {
    /** `name` and `lastSync` belong to the PC that is connected, or was last. */
    data class State(val paired: Boolean = false, val name: String = "", val online: Boolean = false, val busy: Boolean = false, val lastSync: Long = 0, val problem: String? = null, val pcs: List<Pc> = emptyList())

    val state = MutableStateFlow(State())
    /** Newer app version the PC offers, with the address of its update list. */
    val offer = MutableStateFlow<Pair<String, String>?>(null)
    private val saved by lazy { Platform.settings("link") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** The PC that answered last. */
    @Volatile private var client: LinkClient? = null
    private val clients = java.util.concurrent.ConcurrentHashMap<String, LinkClient>()
    private fun client(p: Pc) = clients.getOrPut(p.print) { LinkClient(p.print) }
    private val kick = Channel<Unit>(Channel.CONFLATED)
    private var loop: Job? = null
    private var pending: Job? = null

    override val paired get() = state.value.paired
    override val engine: SyncEngine by lazy { SyncEngine(Db.get(), deviceId) { Clock.now() + (client?.offset ?: 0) } }
    val http get() = client?.http ?: throw NotFound()

    /** The PC used last stands first. */
    @Volatile private var pcs: List<Pc> = emptyList()

    fun init() {
        pcs = saved["pcs"]?.let { t -> runCatching { JSONArray(t).let { a -> List(a.length()) { Pc.of(a.getJSONObject(it)) } } }.getOrNull() }
            // Versions before 0.7.0 knew one PC only.
            ?: saved["print"]?.let { listOf(Pc(it, saved["name"] ?: "PC", saved["hosts"].orEmpty().split(',').filter { h -> h.isNotEmpty() }, saved.long("last", 0), engine.user)) }.orEmpty()
        val p = pcs.firstOrNull() ?: return
        client = client(p)
        state.value = State(true, p.name, lastSync = p.last, pcs = pcs)
    }

    @Synchronized private fun keep(list: List<Pc>) {
        pcs = list
        saved["pcs"] = if (list.isEmpty()) null else JSONArray(list.map { it.json() }).toString()
        listOf("print", "hosts", "name", "last").forEach { saved[it] = null }
        state.value = state.value.copy(paired = list.isNotEmpty(), pcs = list)
    }
    @Synchronized private fun first(p: Pc) = keep(listOf(p) + pcs.filter { it.print != p.print })

    /** Returns a sentence for the user, or null when it worked. */
    fun pair(text: String): String? {
        val invite = Invite.parse(text) ?: return "That is not a Sonora pairing code."
        return try {
            val c = LinkClient(invite.print)
            val hub = c.pair(invite, Platform.deviceName).getString("hub")
            halt()
            turn(pcs.firstOrNull { it.print == invite.print } ?: Pc(invite.print, invite.name, emptyList(), 0, null), hub, null)
            clients[invite.print] = c
            client = c
            first(Pc(invite.print, invite.name, (listOfNotNull(c.address) + invite.hosts.map { "$it:${invite.port}" }).distinct(), 0, hub))
            state.value = State(true, invite.name, pcs = pcs)
            foreground(true)
            null
        } catch (_: NotFound) { "Can't reach your PC. Check that both are on the same Wi-Fi." }
        catch (_: Unpaired) { "That code has expired. Show a new one on the PC." }
        catch (_: Exception) { "Pairing did not work. Show a new code on the PC and try again." }
    }

    /** Ends the loop and waits until it is really over. */
    private fun halt() {
        val old = synchronized(this) { loop.also { loop = null } } ?: return
        old.cancel()
        clients.values.forEach { it.stop() }
        kotlinx.coroutines.runBlocking { old.join() }
    }

    /** Makes the engine continue where it was with this PC. */
    private fun turn(p: Pc, hub: String, seq: Long?) {
        if (pcs.none { it.print != p.print }) {
            // A PC that lost its data starts a new history; ours is merged into it instead of being deleted.
            // The same goes for a PC whose data was put back from an older copy.
            if (seq != null && engine.cursor > seq) engine.forgetAccount()
            return engine.account(hub)
        }
        engine.visit(hub)
        if (seq != null && engine.cursor > seq) engine.restart()
        if (p.hub != null && p.hub != hub) engine.forget(p.hub, hub)
    }

    private fun forget(p: Pc, message: String?) {
        val rest = pcs.filter { it.print != p.print }
        clients.remove(p.print)
        // Another PC may be known without ever having answered under its present name.
        p.hub?.let { engine.forget(it, rest.firstNotNullOfOrNull { r -> r.hub }) } ?: if (rest.isEmpty()) engine.forgetAccount() else Unit
        keep(rest)
        if (client?.print == p.print) { offer.value = null; client = rest.firstOrNull()?.let(::client) }
        state.value = rest.firstOrNull().let { r -> State(r != null, r?.name.orEmpty(), lastSync = r?.last ?: 0, problem = message, pcs = rest) }
    }

    /** Playlists stay on this device. The PC is told if it can be reached. */
    fun unpair(print: String? = null) = scope.launch {
        val p = pcs.firstOrNull { print == null || it.print == print } ?: return@launch
        val c = client(p)
        halt()
        forget(p, null)
        if (paired) foreground(true)
        if (c.address != null || p.hosts.isNotEmpty()) runCatching { if (c.address == null) c.hello(p.hosts); c.bye() }
    }

    override fun touch() {
        if (!paired) return
        pending?.cancel()
        pending = scope.launch { engine.record(); delay(700); kick.trySend(Unit) }
    }

    /** The network changed, so waiting makes no sense any more. */
    fun hurry() { if (!state.value.online) { hurried = true; kick.trySend(Unit) } }
    @Volatile private var hurried = false

    fun syncNow() { if (loop?.isActive == true) kick.trySend(Unit) else foreground(true) }

    /** Runs while the app is open: finds a PC, syncs, then waits for either side to change something. */
    @Synchronized fun foreground(on: Boolean) {
        val old = loop
        loop = null
        if (!on || !paired) {
            // Lets the last edits out before stopping.
            scope.launch { if (old != null && state.value.online && engine.waiting()) { kick.trySend(Unit); delay(4000) }; old?.cancel() }
            return
        }
        old?.cancel()
        loop = scope.launch {
            old?.join()
            var pause = 2000L
            while (isActive) {
                if (pcs.isEmpty()) return@launch
                state.value = state.value.copy(busy = true)
                try {
                    val c = meet()
                    pause = 2000L
                    try { while (isActive) round(c) } catch (_: Unpaired) { removed(c.print) }
                    continue
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    ensureActive()
                    offer.value = null
                    val name = pcs.joinToString(" or ") { "“${it.name}”" }
                    state.value = state.value.copy(online = false, busy = false, problem = if (e is Forgotten) "“${e.message}” is on, but it doesn't know this phone any more. Unpair it here, then scan its code again." else if (e is NotFound) "Can't find $name. Open Sonora on it and use the same Wi-Fi." else "The connection to “${state.value.name}” was lost. Trying again.")
                    if (e !is IOException) System.err.println("Sync: $e")
                }
                if (hurried) { hurried = false; pause = 1000 }
                withTimeoutOrNull(pause) { kick.receive() }
                pause = (pause * 2).coerceAtMost(8_000)
            }
        }
    }
    private fun removed(print: String) { pcs.firstOrNull { it.print == print }?.let { forget(it, "${if (pcs.size == 1) "Your PC" else "“${it.name}”"} removed this phone. Scan its code again to sync.") } }

    /** Runs a blocking request that ends at once when the coroutine is cancelled. */
    private suspend fun <T> io(c: LinkClient, block: () -> T): T = coroutineScope {
        val work = async { runCatching(block) }
        try { work.await().getOrThrow() } catch (e: CancellationException) { c.stop(); throw e }
    }

    suspend fun player(command: JSONObject? = null): JSONObject = kotlinx.coroutines.withContext(Dispatchers.IO) { (client ?: throw NotFound()).player(command) }

    private class Forgotten(name: String) : IOException(name)

    /** Calls every known PC and stays with the first that answers. */
    private suspend fun meet(): LinkClient {
        val all = pcs
        val answers = Channel<Pair<Pc, Result<JSONObject>>>(Channel.UNLIMITED)
        // Not children of this coroutine: a call that still looks for a PC that is off must not hold up the one that is on.
        val calls = all.map { p -> scope.launch { answers.trySend(p to runCatching { client(p).hello(p.hosts) }) } }
        try {
            var stranger: Pc? = null
            repeat(all.size) {
                val (p, r) = answers.receive()
                val o = r.getOrElse { e -> if (e is Unpaired) removed(p.print) else if (e is Stranger) stranger = p; null } ?: return@repeat
                val c = client(p)
                val hub = o.getString("hub")
                client = c
                turn(p, hub, o.getLong("seq"))
                first(p.copy(o.getString("name"), (listOf(c.address!!) + p.hosts).distinct().take(5), hub = hub))
                offer.value = if (o.optLong("app") > Platform.code) o.optString("appName") to "https://${c.address}/update" else null
                state.value = state.value.copy(name = o.getString("name"), lastSync = p.last)
                return c
            }
            stranger?.let { throw Forgotten(it.name) }
            throw NotFound()
        } finally { all.forEach { p -> client(p).let { if (it !== client) it.stop() } }; calls.forEach { it.cancel() } }
    }

    private suspend fun round(c: LinkClient) {
        state.value = state.value.copy(busy = true)
        val hub = pcs.firstOrNull { it.print == c.print }?.hub
        if (io(c) { engine.sync(c, hub) }) { Downloads.bump(); Downloads.settle() }
        val now = System.currentTimeMillis()
        pcs.firstOrNull { it.print == c.print }?.let { first(it.copy(last = now)) }
        state.value = state.value.copy(online = true, busy = false, lastSync = now, problem = null)
        // Whichever comes first: a change here, or news from the PC.
        coroutineScope {
            val news = async { runCatching { c.await(engine.cursor) } }
            try { select { kick.onReceive {}; news.onAwait { it.getOrThrow() } } } finally { if (news.isActive) c.stop() }
        }
    }
}
