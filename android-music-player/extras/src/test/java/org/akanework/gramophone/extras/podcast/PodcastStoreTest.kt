/*
 *     Copyright (C) 2026 Gramophone extras contributors
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package org.akanework.gramophone.extras.podcast

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PodcastStoreTest {

    @get:Rule val folder = TemporaryFolder()

    private val file get() = File(folder.root, PodcastStore.FILE)
    private val positionsFile get() = File(folder.root, PodcastStore.POSITIONS_FILE)

    /** The app has one store; a test needs one per folder. */
    private fun store(): PodcastStore {
        val phone = object : ContextWrapper(null) {
            override fun getFilesDir(): File = folder.root
            override fun getExternalFilesDir(type: String?): File = File(folder.root, "external/$type")
            override fun getApplicationContext(): Context = this
        }
        val store = PodcastStore::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(phone)
        runBlocking { withTimeout(10_000) { store.loaded.first { it } } }
        return store
    }

    private fun waitFor(what: String, check: () -> Boolean) = runBlocking {
        withTimeout(10_000) { while (!runCatching(check).getOrDefault(false)) delay(20) }
        assertTrue(what, check())
    }

    private fun json(f: File) = JSONObject(f.readText())

    private fun episode(guid: String, feedUrl: String = "https://feed", publishedAt: Long = 1, source: String = EpisodeSource.RSS) =
        Episode(guid, feedUrl, "Title $guid", "https://a/$guid.mp3", publishedAt, 600, null, null, source = source)

    private fun show(vararg episodes: Episode, refreshedAt: Long = 5) =
        Podcast("https://feed", "The Show", "Somebody", null, null, episodes.toList(), refreshedAt)

    private val old = """
        {"podcasts": [{"feedUrl": "https://feed", "title": "The Show", "refreshedAt": 5, "episodes": [
           {"guid": "1", "title": "One", "audioUrl": "https://a/1.mp3", "publishedAt": 3, "durationSeconds": 600}]}],
         "downloads": {"1": "/somewhere/1.mp3"}, "positions": {"1": 240000}, "playedAt": {"1": 77}}
    """.trimIndent()

    @Test fun `places from before 0_5 are carried over into their own file`() {
        file.writeText(old)
        val store = store()
        assertEquals("One", store.podcasts.value.single().episodes.single().title)
        assertEquals("/somewhere/1.mp3", store.downloads.value["1"])
        assertEquals(240_000L, store.position("1"))
        assertEquals(77L, store.playedAt.value["1"])
        assertEquals(240_000L, json(positionsFile).getJSONObject("positions").getLong("1"))

        // The next change writes the shows without the places, which must be safe by then.
        store.subscribe(show(episode("2")).copy(feedUrl = "https://other"))
        waitFor("written without places") { !json(file).has("positions") }
        assertEquals(240_000L, store().position("1"))
    }

    @Test fun `a file that cannot be read is put aside and not written over`() {
        file.writeText("{ this is not")
        assertTrue(store().podcasts.value.isEmpty())
        assertTrue(File(folder.root, PodcastStore.FILE + ".unreadable").isFile)
    }

    @Test fun `what was saved is there again`() {
        val store = store()
        val chapters = listOf(Chapter("One", 0, 10_000), Chapter("Two", 10_000, 600_000))
        store.subscribe(show(episode("1").copy(chapters = chapters, views = 58_000)))
        store.savePosition("1", 123_456)
        waitFor("both files") { json(file).getJSONArray("podcasts").length() == 1 && json(positionsFile).getJSONObject("positions").has("1") }
        val again = store()
        assertEquals(chapters, again.podcasts.value.single().episodes.single().chapters)
        assertEquals(58_000L, again.podcasts.value.single().episodes.single().views)
        assertEquals(123_000L, again.position("1"))
    }

    @Test fun `a refresh keeps what the feed no longer lists but somebody still needs`() {
        val store = store()
        store.subscribe(show(episode("downloaded", publishedAt = 1), episode("half", publishedAt = 2), episode("done", publishedAt = 3), episode("never", publishedAt = 4)))
        store.recordDownload("downloaded", File("/somewhere/d.mp3"))
        store.savePosition("half", 100_000)
        store.savePosition("done", 599_000)
        store.refreshed(show(episode("new", publishedAt = 9), refreshedAt = 50))
        assertEquals(listOf("new", "half", "downloaded"), store.podcasts.value.single().episodes.map { it.guid })
        assertEquals(50L, store.podcasts.value.single().refreshedAt)
    }

    @Test fun `a show removed during a refresh does not come back`() {
        val store = store()
        store.subscribe(show(episode("1")))
        store.unsubscribe("https://feed")
        store.refreshed(show(episode("1"), episode("2")))
        assertTrue(store.podcasts.value.isEmpty())
    }

    @Test fun `an episode moves to Audiobooks and back with its place`() {
        val store = store()
        val channel = "yt:channel:UC1"
        val book = episode("yt:x", channel, source = EpisodeSource.YOUTUBE)
        val shelf = Podcast(channel, "Magpie Audio", null, null, null, emptyList(), 0)
        store.upsertEpisode(shelf, book)
        store.savePosition("yt:x", 60_000)
        store.moveToBooks(store.podcasts.value.single(), book)
        val moved = store.podcasts.value.single() // the channel had nothing else and is gone
        assertTrue(moved.isBook)
        assertEquals(moved, store.bookWith("yt:x"))
        assertEquals(60_000L, store.position("yt:x"))

        store.moveToPodcasts(moved)
        val back = store.podcasts.value.single()
        assertFalse(back.isBook)
        assertEquals("Magpie Audio", back.title)
        assertNull(store.bookWith("yt:x"))
        assertEquals(60_000L, store.position("yt:x"))
    }

    @Test fun `places can be forgotten`() {
        val store = store()
        store.subscribe(show(episode("1"), episode("2")))
        store.savePosition("1", 60_000)
        store.savePosition("2", 70_000)
        store.forgetPlaces(listOf(episode("1")))
        assertEquals(0L, store.position("1"))
        assertEquals(70_000L, store.position("2"))
        assertFalse("1" in store.playedAt.value)
    }

    @Test fun `the answer about audiobooks in Podcasts is remembered`() {
        val store = store()
        assertEquals(false, store.booksLeftInPodcasts.value)
        store.leaveBooksInPodcasts()
        waitFor("written") { json(file).getBoolean("booksLeft") }
        assertEquals(true, store().booksLeftInPodcasts.value)
    }

    @Test fun `parts of a book get numbered files`() {
        val store = store()
        val parts = (1..12).map { episode("yt:$it").copy(title = "The Hobbit") }
        val book = Podcast("yt:book:PL1", "The Hobbit: read aloud?", null, null, null, parts, 0)
        val files = parts.map { store.targetFile(book, it) }
        assertEquals("001 The Hobbit.mp3", files[0].name)
        assertEquals("The Hobbit read aloud", files[0].parentFile?.name)
        assertEquals(12, files.toSet().size)
    }
}
