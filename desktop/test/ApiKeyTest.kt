package app.sonora.player

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The owner's own YouTube key. Google's side is played by answers in the form its documentation describes. */
class ApiKeyTest {
    private val asked = mutableListOf<String>()

    /** Google answers like this, and YouTube itself refuses everything. */
    private fun <T> google(code: Int = 200, act: () -> T): T {
        val f = okhttp3.OkHttpClient::class.java.getDeclaredField("interceptors").apply { isAccessible = true }
        val before = f.get(Online.http)
        f.set(Online.http, listOf(Interceptor { c ->
            val u = c.request().url
            fun answer(code: Int, body: String) = Response.Builder().request(c.request()).protocol(Protocol.HTTP_2).code(code).message("").header("Content-Type", "application/json; charset=UTF-8").body(body.toResponseBody()).build()
            if (u.host != "www.googleapis.com") return@Interceptor answer(500, "{}")
            synchronized(asked) { asked += u.encodedPath.substringAfterLast('/') + " " + c.request().header("X-Goog-Api-Key") }
            assertTrue("the key must not be in the address", "test-key" !in u.toString())
            if (code != 200) return@Interceptor answer(code, """{"error":{"code":$code,"message":"API key not valid."}}""")
            answer(200, when (u.encodedPath.substringAfterLast('/')) {
                "search" -> """{"items":[{"id":{"kind":"youtube#video","videoId":"yKNxeF4KMsY"},"snippet":{"title":"Tom &amp; Jerry&#39;s song","channelTitle":"Some Channel","channelId":"UCDPM_n1atn2ijUwHd0NNRQw","thumbnails":{"default":{"url":"https://i.ytimg.com/d.jpg"},"medium":{"url":"https://i.ytimg.com/m.jpg"}}}}]}"""
                "videos" -> """{"items":[{"id":"yKNxeF4KMsY","snippet":{"channelId":"UCDPM_n1atn2ijUwHd0NNRQw"},"statistics":{"viewCount":"1234567"}}]}"""
                "channels" -> """{"items":[{"id":"UCDPM_n1atn2ijUwHd0NNRQw","snippet":{"thumbnails":{"default":{"url":"https://yt3.ggpht.com/a.jpg"}}}}]}"""
                else -> "{}"
            })
        }))
        try { return act() } finally { f.set(Online.http, before) }
    }

    @After fun clean() { Secrets.save("", "yt"); Spoil.forgetLimit() }

    @Test fun findsSongsWithViewsAndPictureWhenYouTubeRefuses() = google {
        Secrets.save("test-key", "yt")
        val hit = runBlocking { Online.search("tom and jerry", "videos") }.songs.single()
        assertEquals("yt:yKNxeF4KMsY", hit.song.key)
        assertEquals("Tom & Jerry's song", hit.song.title)
        assertEquals("Some Channel", hit.song.artist)
        assertEquals(1234567L, hit.views)
        assertEquals("https://yt3.ggpht.com/a.jpg", hit.avatar)
        assertEquals(listOf("search test-key", "videos test-key", "channels test-key"), asked)
    }

    @Test fun aGoodKeyIsAcceptedAndABadOneExplained() {
        assertNull(google { runBlocking { Online.checkKey(" test-key ") } })
        assertEquals("videos test-key", asked.single())
        assertTrue(google(400) { runBlocking { Online.checkKey("test-key") } }!!.startsWith("Google rejected this key."))
    }

    /** The real Google, with a key that cannot be right. */
    @Test fun googleItselfRejectsAWrongKey() = assertTrue(runBlocking { Online.checkKey("not-a-real-key") }.orEmpty().startsWith("Google rejected this key."))
}
