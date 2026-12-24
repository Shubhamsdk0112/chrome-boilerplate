/*
 *     Copyright (C) 2026 Gramophone yt-dlp importer contributors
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

package org.akanework.gramophone.extras.suggest

import org.akanework.gramophone.extras.importer.CatalogLink
import org.akanework.gramophone.extras.importer.CatalogTrack
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggestPicksTest {

    private data class Mine(val title: String, val artist: String?)

    private fun track(
        title: String, artist: String = "Artist", plays: Long? = null, id: String = "$title/$artist",
        kind: CatalogTrack.Kind = CatalogTrack.Kind.ALBUM_AUDIO,
    ) = CatalogTrack(id, title, listOf(CatalogLink(artist, "UC$artist")), CatalogLink("Album", "MPRE1"), 200, plays, "https://c/x=w60", kind, "2020")

    private fun owned(vararg songs: Mine) = Owned(songs.toList(), { it.title }, { it.artist })

    @Test fun `a song in the library is recognised under its usual names`() {
        val library = owned(
            Mine("Kesariya (From \"Brahmastra\")", "Pritam, Arijit Singh"), Mine("Get Lucky", "Daft Punk"), Mine("Numb", null),
        )
        assertEquals("Get Lucky", library.find(track("Get Lucky (feat. Pharrell Williams)", "Daft Punk"))?.title)
        assertTrue(library.find(track("Kesariya", "Arijit Singh")) != null)
        assertTrue("no artist in the library: the name decides", library.find(track("Numb", "Linkin Park")) != null)
    }

    @Test fun `another artist's song of the same name is not in the library`() {
        val library = owned(Mine("Stay", "Rihanna"))
        assertNull(library.find(track("Stay", "The Kid LAROI")))
        assertNull("a live take is its own song", library.find(track("Stay (Live)", "Rihanna")))
    }

    @Test fun `the same song listed twice is suggested once`() {
        val list = listOf(track("One", id = "a"), track("Two", id = "b"), track("One (Remastered 2011)", id = "c"), track("One", "Other", id = "d"))
        assertEquals(listOf("a", "b", "d"), SuggestPicks.distinct(list).map { it.videoId })
        val renamed = listOf(track("One", id = "a"), track("Uno", id = "a"))
        assertEquals("one video under two names", 1, SuggestPicks.distinct(renamed).size)
    }

    @Test fun `most heard first, unknown counts last in their old order`() {
        val list = listOf(track("A"), track("B", plays = 10), track("C"), track("D", plays = 2_000_000))
        assertEquals(listOf("D", "B", "A", "C"), SuggestPicks.byPlays(list).map { it.title })
    }

    @Test fun `a mix takes turns, skips what is owned and stops at the limit`() {
        val a = listOf(track("A1"), track("A2"), track("A3"))
        val b = listOf(track("B1"), track("B2"))
        val mix = SuggestPicks.mix(listOf(a, b, emptyList()), limit = 4) { it.title == "A2" }
        assertEquals(listOf("A1", "B1", "B2", "A3"), mix.map { it.title })
        assertEquals(emptyList<CatalogTrack>(), SuggestPicks.mix(emptyList(), 5) { false })
    }

    @Test fun `seeds are different artists and move on every day`() {
        val songs = (1..9).map { Mine("Song $it", "Artist ${(it + 1) / 2}") }
        val today = SuggestPicks.seeds(songs, day = 100, count = 3) { it.artist }
        val tomorrow = SuggestPicks.seeds(songs, day = 101, count = 3) { it.artist }
        assertEquals(3, today.map { it.artist }.toSet().size)
        assertTrue(today != tomorrow)
        assertEquals(today, SuggestPicks.seeds(songs, day = 100, count = 3) { it.artist })
        assertEquals(listOf(songs[0]), SuggestPicks.seeds(songs.take(2), day = 7, count = 3) { it.artist })
    }

    @Test fun `suggestions survive being saved`() {
        val list = listOf(
            track("A", plays = 5), track("B", kind = CatalogTrack.Kind.MUSIC_VIDEO),
            CatalogTrack("x", "C", listOf(CatalogLink("Who", null)), null, 0, null, null, CatalogTrack.Kind.OTHER),
        )
        assertEquals(list, SuggestPicks.fromJson(JSONArray(SuggestPicks.toJson(list).toString())))
    }
}
