package app.sonora.player

import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.runner.RunWith

/** The `live` tests need the internet. */
@RunWith(AndroidJUnit4::class)
class OnlineTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun upgradeKeepsPlaylistsLikesAndPlays() {
        c.deleteDatabase("old.db")
        SQLiteDatabase.openOrCreateDatabase(c.getDatabasePath("old.db").apply { parentFile!!.mkdirs() }, null).use { d ->
            d.execSQL("CREATE TABLE playlist(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL)")
            d.execSQL("CREATE TABLE item(playlist_id INTEGER NOT NULL REFERENCES playlist(id) ON DELETE CASCADE, song_id INTEGER NOT NULL, pos INTEGER NOT NULL, PRIMARY KEY(playlist_id, song_id))")
            d.execSQL("CREATE TABLE liked(song_id INTEGER PRIMARY KEY, at INTEGER NOT NULL)")
            d.execSQL("CREATE TABLE plays(song_id INTEGER PRIMARY KEY, count INTEGER NOT NULL, last INTEGER NOT NULL)")
            d.execSQL("INSERT INTO playlist VALUES(4,'Gym')")
            d.execSQL("INSERT INTO item VALUES(4,31,1),(4,32,0)")
            d.execSQL("INSERT INTO liked VALUES(31,5)")
            d.execSQL("INSERT INTO plays VALUES(32,9,5)")
            d.version = 1
        }
        Db(openSql(c, "old.db")).let { db ->
            assertEquals(listOf(Playlist(4, "Gym", listOf("32", "31"))), db.playlists().map { it.copy(uid = "") })
            assertEquals(listOf("31"), db.liked())
            assertEquals(listOf("32"), db.mostPlayed())
            db.addItem(4, "yt:dQw4w9WgXcQ")
            db.addItem(4, "31")
            assertEquals(listOf("32", "31", "yt:dQw4w9WgXcQ"), db.playlists()[0].keys)
            db.deletePlaylist(4)
            assertTrue(db.playlists().isEmpty())
        }
        c.deleteDatabase("old.db")
    }

    @Test fun onlyWellFormedKeysCanPlay() {
        for (bad in listOf("", "yt:", "yt:short", "yt:dQw4w9WgXcQ/../x", "file:///data/x", "https://x.example", "1.5")) assertNull(bad, Platform.playUri(bad))
        assertEquals(Uri.parse("sonora://yt/dQw4w9WgXcQ?video=1"), Platform.playUri("yt:dQw4w9WgXcQ", true))
    }

    @Test fun importFiles() {
        val csv = "\uFEFFTrack URI,Track Name,Artist Name(s),Duration (ms)\r\nx,\"Say \"\"Hi\"\", now\",\"A, B\",1000\r\n\r\ny,Two,C,bad\r\nz,,D,1\n"
        assertEquals(listOf(Wanted("Say \"Hi\", now", "A, B", 1000), Wanted("Two", "C", 0)), Imports.parse(csv))
        assertEquals(listOf(Wanted("Hello", "Adele", 0), Wanted("Just a title", "", 0)), Imports.parse("Adele - Hello\n\nJust a title"))
        assertTrue(Imports.parse("").isEmpty())
        val big = "title,artist\n" + (1..3000).joinToString("\n") { "Song $it,Artist $it" }
        c.deleteDatabase("imp.db")
        Db(openSql(c, "imp.db")).let { db ->
            val id = db.createPlaylist("Big")
            db.addWanted(id, Imports.parse(big), false)
            assertEquals(3000, db.waiting())
            val (a, b) = db.nextWanted(2)
            db.settle(b, Song("yt:dQw4w9WgXcQ", "2", "", "", 0, null))
            db.settle(a, null)
            assertEquals(2998, db.waiting())
            assertEquals(listOf("Artist 1 - Song 1"), db.missing(id))
            assertEquals(listOf("yt:dQw4w9WgXcQ"), db.playlists()[0].keys)
            db.deletePlaylist(id)
            assertEquals(0, db.waiting())
        }
        c.deleteDatabase("imp.db")
    }

    @Test fun updateFeedIsStrict() {
        val sha = "a".repeat(64)
        fun feed(url: String, s: String = sha) = """{"versionCode":9,"versionName":"9","apks":{"arm64-v8a":{"url":"$url","sha256":"$s"}}}"""
        val abi = listOf("arm64-v8a")
        assertEquals(Release(9, "9", "https://x.example/a.apk", sha), Updates.parse(feed("https://x.example/a.apk"), abi, "https://x.example/feed".toHttpUrl(), true))
        for (bad in listOf(feed("http://x.example/a.apk"), feed("https://x.example/a", "123"), "{}", "", "[]")) assertTrue(bad, runCatching { Updates.parse(bad, abi, "https://x.example/feed".toHttpUrl(), true) }.isFailure)
        assertTrue(runCatching { Updates.parse(feed("https://x.example/a"), listOf("mips"), "https://x.example/feed".toHttpUrl(), true) }.isFailure)
        assertEquals(sha, Backup.checksum("$sha  yt-dlp\n${"b".repeat(64)}  yt-dlp.exe", "yt-dlp"))
        assertNull(Backup.checksum("zz  yt-dlp", "yt-dlp"))
    }

    @Test fun liveBackupEngineWorksAndUpdatesItself() {
        fun plays(p: Picked) = Online.streaming.newCall(okhttp3.Request.Builder().url(p.url).header("User-Agent", Online.AGENT).header("Range", "bytes=0-99999").build()).execute().use { it.code == 206 }
        val note = StringBuilder()
        fun step(name: String, f: () -> Boolean) { val t = System.currentTimeMillis(); val r = runCatching(f); note.append("\n$name: ${r.getOrElse { e -> "ERROR " + e.toString().take(400) }} ${System.currentTimeMillis() - t}ms") }
        step("built-in plays") { plays(Backup.pick("dQw4w9WgXcQ", "ba[ext=m4a]")) }
        step("update") { Backup.update() }
        step("second update is a no-op") { !Backup.update() }
        Backup.forget("dQw4w9WgXcQ")
        step("updated plays") { plays(Backup.pick("dQw4w9WgXcQ", "ba[ext=m4a]")) }
        step("search") { Backup.search("abba dancing queen").size > 5 }
        note.append("\nversion ${Backup.version()}\n")
        InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply { putString("stream", note.toString()) })
        assertTrue(note.toString(), "updated plays: true" in note && "search: true" in note && "no-op: true" in note)
    }

    @Test fun lyricsParsing() {
        val l = Online.parseLyrics("[ti:x]\n[00:12.50]Hello\n[01:02.345][00:05]Twice\nno stamp\n[99:99.99]\n[aa:bb]bad")
        assertEquals(listOf(LyricLine(5000, "Twice"), LyricLine(12500, "Hello"), LyricLine(62345, "Twice"), LyricLine(6039990, "")), l)
        assertTrue(Online.parseLyrics("").isEmpty())
    }

    @Test fun spotifyPageParsing() {
        val html = """<script id="__NEXT_DATA__" type="application/json">{"a":{"b":{"name":"Mix","trackList":[{"title":"T","subtitle":"A,${'\u00a0'}B","duration":1000}]}}}</script>"""
        assertEquals("Mix" to listOf(Wanted("T", "A, B", 1000)), Online.parseSpotify(html))
        for (bad in listOf("", "<html>", "<script id=\"__NEXT_DATA__\">{}</script>")) assertTrue(runCatching { Online.parseSpotify(bad) }.isFailure)
    }

    @Test fun apiKeyIsStoredEncrypted() {
        Secrets.save("AIza-test-key", "test")
        assertEquals("AIza-test-key", Secrets.load("test"))
        val raw = c.getSharedPreferences("secrets", 0).getString("test", "")!!
        assertTrue("AIza" !in raw && "AIza" !in String(android.util.Base64.decode(raw, 0), Charsets.ISO_8859_1))
        c.getSharedPreferences("secrets", 0).edit().putString("test", "damaged").commit()
        assertNull(Secrets.load("test"))
        Secrets.save("", "test")
        assertNull(Secrets.load("test"))
    }

    @Test fun liveSearchStreamVideoAndLyrics() = runBlocking {
        val songs = Online.search("blinding lights the weeknd", "music_songs").songs
        assertTrue(songs.isNotEmpty())
        val videos = Online.search("blinding lights", "videos").songs
        assertTrue(videos.first().views > 1_000_000 && videos.first().avatar != null)
        val id = songs.first().song.key.removePrefix("yt:")
        assertTrue(Online.audio(id).url.startsWith("https://"))
        assertEquals("audio/mp4", Online.audio(id, forFile = true).type)
        assertNotNull(Online.video("4NRXx6U8ABQ"))
        assertTrue(Online.lyrics("Blinding Lights (Official Video)", "The Weeknd", 200_000).any { it.at != null })
        assertNotNull(Online.checkKey("not-a-real-key"))
    }

    @Test fun livePlaylistAndSpotifyMatch() = runBlocking {
        assertTrue(Online.search("workout", "playlists").lists.isNotEmpty())
        val (name, wanted) = Online.spotify("playlist", "37i9dQZF1DXcBWIGoYBM5M")
        assertTrue(name.isNotBlank() && wanted.size > 10)
        assertTrue(wanted.take(4).count { Online.matchOne(it) != null } >= 3)
        assertTrue(runCatching { Online.playlist("https://www.youtube.com/playlist?list=PLdoesnotexist") }.isFailure)
    }
}
