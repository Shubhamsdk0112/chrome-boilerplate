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

package org.akanework.gramophone.extras.importer

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reads real YouTube Music replies, cut down to the fields the parser looks at. */
class CatalogParserTest {

    private fun reply(name: String): JSONObject = JSONObject(
        requireNotNull(javaClass.classLoader?.getResourceAsStream("ytm/$name.json")) { "no ytm/$name.json" }
            .use { it.readBytes() }.toString(Charsets.UTF_8),
    )

    @Test fun `search results carry title artists album length and plays`() {
        val tracks = CatalogParser.tracks(reply("search_get_lucky"))
        assertEquals(12, tracks.size)
        val t = tracks[1]
        assertEquals("4D7u5KF7SP8", t.videoId)
        assertEquals("Get Lucky (feat. Pharrell Williams and Nile Rodgers)", t.title)
        assertEquals("Daft Punk, Pharrell Williams, Nile Rodgers", t.artistText)
        assertEquals("Random Access Memories", t.album?.name)
        assertTrue(t.album?.id.orEmpty().startsWith("MPRE"))
        assertEquals(370, t.durationSec)
        assertEquals(1_900_000_000L, t.plays)
        assertTrue(t.isAlbumAudio)
        assertTrue(t.coverUrl.orEmpty().contains("=w544-h544"))
    }

    @Test fun `radio rows give the year and leave plays unknown`() {
        val tracks = CatalogParser.tracks(reply("radio"))
        val t = tracks.first { it.videoId == "qPRNIHxLhmc" }
        assertEquals("I Feel It Coming (feat. Daft Punk)", t.title)
        assertEquals("The Weeknd", t.artists.first().name)
        assertEquals(270, t.durationSec)
        assertNull(t.plays)
        assertNotNull(t.year)
        assertTrue(t.isAlbumAudio)
    }

    @Test fun `album page plus its audio list gives audio ids with play counts`() {
        val album = requireNotNull(CatalogParser.album(reply("album")))
        assertEquals("Random Access Memories", album.title)
        assertEquals("2013", album.year)
        assertEquals("Daft Punk", album.artists.single().name)
        assertEquals("OLAK5uy_kNhM2yaBTOVwrcZJepB1C9P3-n5_Sfy5c", album.audioPlaylistId)
        assertEquals(13, album.tracks.size)
        // The page itself points at the music video.
        assertEquals("IluRBvnYMoY", album.tracks[0].videoId)
        assertTrue(album.tracks[0].isMusicVideo)

        val audio = CatalogParser.withAudio(album, CatalogParser.tracks(reply("album_audio")))
        assertEquals("zKSsP2084nU", audio.tracks[0].videoId)
        assertTrue(audio.tracks.all { it.isAlbumAudio })
        assertEquals(56_000_000L, audio.tracks[0].plays)
        assertEquals("Random Access Memories", audio.tracks[0].album?.name)
        assertEquals("2013", audio.tracks[0].year)
        assertNotNull(audio.tracks[0].coverUrl)
    }

    @Test fun `artist page names the full list of top songs and similar artists`() {
        val artist = requireNotNull(CatalogParser.artist(reply("artist")))
        assertEquals("Daft Punk", artist.name)
        assertEquals(5, artist.topSongs.size)
        assertEquals("Instant Crush (feat. Julian Casablancas)", artist.topSongs[0].title)
        assertEquals("VLOLAK5uy_lNVBcjNtiCwq-n95uoxJ-Gd4vsfMkyZNs", artist.topSongsPlaylistId)
        assertTrue(artist.similar.any { it.name == "Justice" })
        assertFalse(artist.similar.any { it.id.orEmpty().startsWith("MPRE") })
    }

    @Test fun `full top songs list has plays and lengths`() {
        val top = CatalogParser.tracks(reply("artist_top"))
        assertEquals(10, top.size)
        assertEquals(249, top.first { it.videoId == "Rgrt_8mXrK8" }.durationSec)
        assertEquals(1_200_000_000L, top[0].plays)
    }

    @Test fun `a single video says whether it is a music video`() {
        val video = CatalogParser.tracks(reply("video_info")).single()
        assertEquals("JGwWNGJdvx8", video.videoId)
        assertEquals("Shape of You", video.title)
        assertEquals("Ed Sheeran", video.artistText)
        assertTrue(video.isMusicVideo)
        assertFalse(video.isAlbumAudio)
    }

    @Test fun `counts and lengths`() {
        assertEquals(1_900_000_000L, CatalogParser.playCount("1.9B plays"))
        assertEquals(3_600L, CatalogParser.playCount("3.6K views"))
        assertEquals(1_234L, CatalogParser.playCount("1,234 plays"))
        assertEquals(1L, CatalogParser.playCount("1 play"))
        assertNull(CatalogParser.playCount("204K likes"))
        assertEquals(269, CatalogParser.seconds("4:29"))
        assertEquals(3723, CatalogParser.seconds("1:02:03"))
        assertEquals(0, CatalogParser.seconds("Album"))
        assertEquals("https://x/y=w1000-h1000-l90", CatalogParser.coverAt("https://x/y=w60-h60-l90", 1000))
    }

    @Test fun `an unrelated reply is empty, not a crash`() {
        assertTrue(CatalogParser.tracks(JSONObject("{}")).isEmpty())
        assertNull(CatalogParser.album(JSONObject("""{"contents":{"messageRenderer":{}}}""")))
        assertNull(CatalogParser.artist(JSONObject("""{"error":{"code":404}}""")))
    }
}
