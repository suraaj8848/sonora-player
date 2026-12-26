package app.sonora.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

class SignedOut : IOException("Signed out")

/** Google sign-in and live playlist sync through the owner's Supabase project. Switched off: see App.onCreate. */
object Cloud : Remote {
    data class State(val email: String? = null, val status: String = "")

    val configured get() = BuildConfig.CLOUD_URL.isNotEmpty()
    val state = MutableStateFlow(State())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var app: Context
    private val engine by lazy { SyncEngine(Db.get(), deviceId) }
    private fun prefs() = app.getSharedPreferences("cloud", Context.MODE_PRIVATE)
    private var pending: Job? = null
    private var live: Job? = null
    @Volatile private var token: String? = null
    @Volatile private var expires = 0L

    fun init(c: Context) {
        app = c.applicationContext
        if (configured) state.value = State(prefs().getString("email", null))
    }

    private fun random(bytes: Int) = Base64.encodeToString(ByteArray(bytes).also { SecureRandom().nextBytes(it) }, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    /** Google's own page opens in the browser, so this app never sees the password. */
    fun signInPage(): Uri {
        val verifier = random(48)
        prefs().edit { putString("verifier", verifier) }
        val challenge = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return "${BuildConfig.CLOUD_URL}/auth/v1/authorize".toUri().buildUpon().appendQueryParameter("provider", "google")
            .appendQueryParameter("redirect_to", "${BuildConfig.APPLICATION_ID}://auth").appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "s256").build()
    }

    /** Handles the browser coming back. Returns false when the address is not a sign-in answer. */
    fun finish(i: Intent?): Boolean {
        val uri = i?.data ?: return false
        if (!configured || i.action != Intent.ACTION_VIEW || uri.scheme != BuildConfig.APPLICATION_ID || uri.host != "auth") return false
        val code = uri.getQueryParameter("code")
        // Without a sign-in started here there is no verifier, so a link from elsewhere cannot sign anyone in.
        val verifier = prefs().getString("verifier", null) ?: return true
        prefs().edit { remove("verifier") }
        if (code == null) { Messages.show("Sign-in was cancelled."); return true }
        scope.launch {
            try {
                val user = tokens("pkce", JSONObject().put("auth_code", code).put("code_verifier", verifier))
                engine.account(user)
                state.value = State(prefs().getString("email", null))
                foreground(true)
            } catch (e: Exception) { Messages.show("Sign-in failed. " + Online.explain(e)) }
        }
        return true
    }

    private val json = "application/json".toMediaType()

    private fun tokens(grant: String, body: JSONObject): String {
        val r = Request.Builder().url("${BuildConfig.CLOUD_URL}/auth/v1/token?grant_type=$grant").header("apikey", BuildConfig.CLOUD_KEY).post(body.toString().toRequestBody(json)).build()
        Online.http.newCall(r).execute().use {
            if (it.code in listOf(400, 401, 403)) throw SignedOut()
            val o = JSONObject(it.good())
            Secrets.save(o.getString("refresh_token"), "cloud")
            token = o.getString("access_token")
            expires = System.currentTimeMillis() + o.getLong("expires_in") * 1000
            val user = o.getJSONObject("user")
            prefs().edit { putString("email", user.optString("email", "Signed in")); putString("user", user.getString("id")) }
            return user.getString("id")
        }
    }

    private fun Response.good(): String = if (isSuccessful) body.string() else throw IOException("Server answered $code")

    /** Refresh tokens work once, so only one refresh may run at a time. */
    @Synchronized private fun access(): String {
        token?.let { if (System.currentTimeMillis() < expires - 60_000) return it }
        tokens("refresh_token", JSONObject().put("refresh_token", Secrets.load("cloud") ?: throw SignedOut()))
        return token!!
    }

    private fun call(path: String, body: String? = null, again: Boolean = true): String {
        val b = Request.Builder().url("${BuildConfig.CLOUD_URL}/rest/v1/$path".toHttpUrl()).header("apikey", BuildConfig.CLOUD_KEY).header("Authorization", "Bearer ${access()}")
        if (body != null) b.post(body.toRequestBody(json))
        Online.http.newCall(b.build()).execute().use {
            if (it.code == 401 && again) { expires = 0; return@use }
            return it.good()
        }
        return call(path, body, false)
    }

    private fun entries(text: String) = JSONArray(text).let { a -> List(a.length()) { i -> a.getJSONObject(i).let { Entry(it.getString("id"), if (it.isNull("data")) null else it.getJSONObject("data").toString(), it.getLong("at"), it.optLong("seq")) } } }

    override fun push(entries: List<Entry>): List<Entry> {
        val a = JSONArray(entries.map { JSONObject().put("id", it.id).put("data", it.data?.let(::JSONObject) ?: JSONObject.NULL).put("at", it.at) })
        return entries(call("rpc/push", JSONObject().put("entries", a).toString()))
    }

    override fun pull(after: Long, limit: Int) = entries(call("entry?select=id,data,at,seq&seq=gt.$after&order=seq.asc&limit=$limit"))

    /** Called after any edit. Notes the time at once, then sends when the user pauses. */
    fun touch() {
        if (state.value.email == null) return
        pending?.cancel()
        pending = scope.launch { engine.record(); delay(700); once() }
    }

    fun once() {
        if (!configured || state.value.email == null) return
        try {
            if (engine.sync(this)) Downloads.bump()
            state.value = state.value.copy(status = "Up to date")
        } catch (e: CancellationException) {
            throw e
        } catch (_: SignedOut) {
            token = null
            state.value = State(null, "Please sign in again.")
        } catch (e: Exception) {
            state.value = state.value.copy(status = "Waiting: " + Online.explain(e))
        }
    }

    /** Listens for changes from other devices while the app is open; checks every minute as a safety net. */
    fun foreground(on: Boolean) {
        live?.cancel()
        live = null
        if (!on || !configured || state.value.email == null) return
        live = scope.launch {
            var pause = 1000L
            while (isActive) {
                once()
                if (state.value.email == null) return@launch
                val started = System.currentTimeMillis()
                try { listen() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
                pause = if (System.currentTimeMillis() - started > 60_000) 1000 else (pause * 2).coerceAtMost(60_000)
                delay(pause)
            }
        }
    }

    private suspend fun listen() {
        val closed = Job()
        val url = "${BuildConfig.CLOUD_URL}/realtime/v1/websocket".toHttpUrl().newBuilder().addQueryParameter("apikey", BuildConfig.CLOUD_KEY).addQueryParameter("vsn", "1.0.0").build()
        fun message(topic: String, event: String, payload: JSONObject, ref: Int) = JSONObject().put("topic", topic).put("event", event).put("payload", payload).put("ref", "$ref").toString()
        val socket = Online.http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                when (JSONObject(text).optString("event")) {
                    "postgres_changes" -> scope.launch { once() }
                    "phx_error", "phx_close" -> webSocket.cancel()
                }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.complete() }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { closed.complete() }
        })
        try {
            var used = access()
            val filter = JSONObject().put("event", "*").put("schema", "public").put("table", "entry").put("filter", "user_id=eq.${prefs().getString("user", "")}")
            socket.send(message("realtime:entries", "phx_join", JSONObject().put("config", JSONObject().put("postgres_changes", JSONArray(listOf(filter)))).put("access_token", used), 1))
            var ref = 2
            while (closed.isActive) {
                kotlinx.coroutines.withTimeoutOrNull(25_000) { closed.join() }
                socket.send(message("phoenix", "heartbeat", JSONObject(), ref++))
                access().let { if (it != used) { used = it; socket.send(message("realtime:entries", "access_token", JSONObject().put("access_token", it), ref++)) } }
                if (ref % 2 == 0) once()
            }
        } finally { socket.cancel() }
    }

    /** Playlists stay on this phone. */
    fun signOut() = scope.launch {
        foreground(false)
        runCatching { Online.http.newCall(Request.Builder().url("${BuildConfig.CLOUD_URL}/auth/v1/logout?scope=local").header("apikey", BuildConfig.CLOUD_KEY).header("Authorization", "Bearer ${access()}").post("".toRequestBody()).build()).execute().close() }
        token = null
        Secrets.save("", "cloud")
        prefs().edit { clear() }
        engine.forgetAccount()
        state.value = State()
    }
}
