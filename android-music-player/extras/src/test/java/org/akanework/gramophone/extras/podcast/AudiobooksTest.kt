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

import org.akanework.gramophone.extras.youtube.ItemPage
import org.akanework.gramophone.extras.youtube.PlaylistPage
import org.akanework.gramophone.extras.youtube.YouTubeItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudiobooksTest {

    private fun video(id: String, seconds: Int = 600, views: Long? = null) =
        YouTubeItem(id, "Chapter $id", channel = "Magpie Audio", durationSec = seconds, views = views, imageUrl = "https://i/$id.jpg")

    private fun list(vararg parts: YouTubeItem) = PlaylistPage("PL1", "The Hobbit", "Magpie Audio", "All of it.", 5_000, parts.size, ItemPage(parts.toList(), null))

    private val hobbit = Audiobooks.book(list(video("a"), video("b"), video("c")), listOf(video("a"), video("b"), video("c")), now = 7)

    @Test fun `a title gets the word audiobook unless it is there already`() {
        assertEquals("dune audiobook", Audiobooks.query(" dune "))
        assertEquals("Dune audio book", Audiobooks.query("Dune audio book"))
        assertEquals("sherlock holmes stories", Audiobooks.query("sherlock holmes stories"))
        assertEquals("hindi kahani", Audiobooks.query("hindi kahani"))
    }

    @Test fun `only what calls itself an audiobook is taken for one`() {
        assertTrue(Audiobooks.looksLikeOne("Dune | Full Audiobook"))
        assertTrue(Audiobooks.looksLikeOne("The Blue Castle (audio book)"))
        assertTrue(Audiobooks.looksLikeOne("Bedtime Storybook for grown-ups"))
        assertFalse(Audiobooks.looksLikeOne("How I read 100 books in a year"))
        assertFalse(Audiobooks.looksLikeOne("Daft Punk - Get Lucky (Official Audio)"))
    }

    @Test fun `a playlist becomes a book with its parts in order`() {
        assertTrue(hobbit.isBook)
        assertEquals("yt:book:PL1", hobbit.feedUrl)
        assertEquals("Magpie Audio", hobbit.author)
        assertEquals("https://i/a.jpg", hobbit.imageUrl)
        assertEquals(listOf("yt:a", "yt:b", "yt:c"), hobbit.episodes.map { it.guid })
        assertEquals(0L, hobbit.episodes[0].publishedAt) // old books are not new episodes
        assertEquals("a", hobbit.episodes[0].videoId)
        assertEquals("https://www.youtube.com/watch?v=a", hobbit.episodes[0].audioUrl)
    }

    @Test fun `the page a book is from can be opened again`() {
        val list = Audiobooks.source(hobbit)
        assertTrue(list.isPlaylist)
        assertEquals("https://www.youtube.com/playlist?list=PL1", list.url)
        assertEquals(3, list.parts)

        val single = Audiobooks.source(Audiobooks.book(video("long", 30_000, 58_000), page = null))
        assertFalse(single.isPlaylist)
        assertEquals("https://www.youtube.com/watch?v=long", single.url)
        assertEquals(30_000, single.durationSec)
        assertEquals(58_000L, single.views)
    }

    @Test fun `nobody has listened yet`() {
        val place = Audiobooks.place(hobbit, emptyMap(), emptyMap())
        assertEquals(0, place.index)
        assertFalse(place.started)
        assertFalse(place.finished)
        assertEquals(1_800_000L, place.leftMs)
    }

    @Test fun `a book goes on in the part listened to last`() {
        val place = Audiobooks.place(hobbit, mapOf("yt:a" to 598_000L, "yt:b" to 100_000L), mapOf("yt:a" to 1L, "yt:b" to 2L))
        assertEquals(1, place.index)
        assertEquals(100_000L, place.startMs)
        assertEquals(700_000L, place.heardMs) // the finished part counts in full
        assertEquals(700f / 1800f, place.fraction, 0.001f)
    }

    @Test fun `somebody who goes back to an earlier part stays there`() {
        val place = Audiobooks.place(hobbit, mapOf("yt:a" to 50_000L, "yt:b" to 100_000L), mapOf("yt:a" to 9L, "yt:b" to 2L))
        assertEquals(0, place.index)
        assertEquals(50_000L, place.startMs)
    }

    @Test fun `after a finished part comes the next and after the last the book is finished`() {
        val next = Audiobooks.place(hobbit, mapOf("yt:a" to 595_000L), mapOf("yt:a" to 1L))
        assertEquals(1, next.index)
        assertEquals(0L, next.startMs)
        assertFalse(next.finished)

        val end = Audiobooks.place(hobbit, mapOf("yt:a" to 595_000L, "yt:c" to 600_000L), mapOf("yt:a" to 1L, "yt:c" to 5L))
        assertTrue(end.finished)
        assertEquals(0L, end.startMs)
    }

    @Test fun `how many stay is read from the views of the parts`() {
        fun views(vararg n: Long?) = n.mapIndexed { i, v -> video("$i", views = v) }
        assertEquals(45, Audiobooks.staying(views(1_000, 900, 800, 700, 600, 500, 480, 470, 460, 450)))
        assertNull(Audiobooks.staying(views(1_000, 900, 800))) // too few parts to say
        assertNull(Audiobooks.staying(views(1_000, 900, null, 700, 600)))
        assertNull(Audiobooks.staying(views(1_000, 900, 800, 700, 5_000))) // each part is watched for itself
        assertNull(Audiobooks.staying(views(50, 40, 30, 20, 10))) // hardly anybody
    }

    @Test fun `audiobooks filed under Podcasts are found and can be moved`() {
        fun episode(id: String, title: String, source: String = EpisodeSource.YOUTUBE) =
            Episode("yt:$id", "yt:channel:x", title, "https://www.youtube.com/watch?v=$id", 99, 600, null, "Notes", source = source)
        val shows = listOf(
            Podcast(
                "yt:channel:x", "Magpie Audio", null, "https://i/x.jpg", null,
                listOf(
                    episode("1", "Dune | Full Audiobook"), episode("2", "Emma | Full Audiobook"),
                    episode("3", "Ulysses | Full Audiobook"), episode("4", "A talk about tea"),
                ),
                0,
            ),
            hobbit,
        )
        val found = Audiobooks.inPodcasts(shows, downloads = setOf("yt:1", "yt:4"), positions = mapOf("yt:2" to 5_000L))
        assertEquals(listOf("yt:1", "yt:2"), found.map { it.second.guid }) // nobody touched the third

        val book = Audiobooks.book(found[0].first, found[0].second, now = 7)
        assertEquals("yt:book:1", book.feedUrl)
        assertEquals("Dune | Full Audiobook", book.title)
        assertEquals("Magpie Audio", book.author)
        assertEquals("yt:1", book.episodes.single().guid) // the same guid keeps the place and the download
        assertEquals(0L, book.episodes.single().publishedAt)
    }

    @Test fun `continue listening shows a book once and an episode only when it is half heard`() {
        val show = Podcast(
            "https://feed", "The Show", null, null, null,
            listOf("half", "done", "look", "never").map { Episode(it, "https://feed", it, "https://a/$it.mp3", 1, 1_000, null, null) }, 0,
        )
        val positions = mapOf("half" to 400_000L, "done" to 995_000L, "look" to 3_000L, "yt:a" to 598_000L, "yt:b" to 60_000L)
        val playedAt = mapOf("half" to 10L, "done" to 30L, "look" to 40L, "yt:a" to 19L, "yt:b" to 20L)
        val list = Continue.list(listOf(show, hobbit), positions, playedAt, limit = 10)
        assertEquals(listOf("yt:b", "half"), list.map { it.episode.guid })
        assertEquals(1_140_000L, list[0].leftMs) // of the whole book
        assertEquals(600_000L, list[1].leftMs)
        assertEquals(1, Continue.list(listOf(show, hobbit), positions, playedAt, limit = 1).size)
    }
}
