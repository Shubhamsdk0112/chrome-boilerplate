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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BestSourceTest {

    private fun tracks(name: String): List<CatalogTrack> = CatalogParser.tracks(
        JSONObject(
            requireNotNull(javaClass.classLoader?.getResourceAsStream("ytm/$name.json"))
                .use { it.readBytes() }.toString(Charsets.UTF_8),
        ),
    )

    private fun track(
        title: String, artist: String, seconds: Int, album: String? = null, plays: Long? = 1_000_000,
        kind: CatalogTrack.Kind = CatalogTrack.Kind.ALBUM_AUDIO, id: String = title,
    ) = CatalogTrack(
        videoId = id, title = title, artists = artist.split(", ").map { CatalogLink(it, "UC$it") },
        album = album?.let { CatalogLink(it, "MPRE$it") }, durationSec = seconds, plays = plays, coverUrl = null, kind = kind,
    )

    private fun video(raw: String, seconds: Int, channel: String? = null, official: Boolean = false): BestSource.Video {
        val meta = MetadataProbe.cleanUp("id", null, null, null, null, seconds, null, raw, channel)
        return BestSource.video(meta.copy(channel = channel)).copy(isMusicVideo = official)
    }

    // ---- against real search results ----

    @Test fun `music video becomes the album song, not a cover by somebody else`() {
        val wanted = video("Daft Punk - Get Lucky (Official Video) feat. Pharrell Williams and Nile Rodgers", 248, "Daft Punk")
        assertEquals("4D7u5KF7SP8", BestSource.pick(wanted, tracks("search_get_lucky"))?.videoId)
    }

    @Test fun `the cut with the video's own length wins over the longer album cut`() {
        val wanted = video("Daft Punk - Get Lucky (Official Video) feat. Pharrell Williams and Nile Rodgers", 248, "Daft Punk")
        val both = tracks("search_get_lucky") + tracks("artist_top")
        assertEquals("Rgrt_8mXrK8", BestSource.pick(wanted, both)?.videoId)
    }

    @Test fun `label upload named after the film finds the song`() {
        val raw = "Kesariya - Brahmāstra | Ranbir Kapoor | Alia Bhatt | Pritam | Arijit Singh | Amitabh Bhattacharya"
        val list = tracks("search_kesariya")
        assertEquals("NJAv_7lHUIU", BestSource.pick(video(raw, 265, "Sony Music India"), list)?.videoId)
        // Trimmed video, a minute and a half shorter: only when YouTube says it is the official video.
        assertNull(BestSource.pick(video(raw, 172, "Sony Music India"), list))
        assertEquals("NJAv_7lHUIU", BestSource.pick(video(raw, 172, "Sony Music India", official = true), list)?.videoId)
    }

    // ---- never another recording ----

    @Test fun `live, remix, slowed and cover videos keep their own sound`() {
        val studio = listOf(track("Shape of You", "Ed Sheeran", 234))
        for (raw in listOf(
            "Ed Sheeran - Shape of You (Live at the BRIT Awards)",
            "Ed Sheeran - Shape of You (Galantis Remix)",
            "Ed Sheeran - Shape of You (slowed + reverb)",
            "Shape of You - Ed Sheeran (Cover by Alex)",
            "Ed Sheeran - Shape of You | 8D AUDIO",
            "Ed Sheeran - Shape of You (Sped Up)",
        )) assertNull(raw, BestSource.pick(video(raw, 234), studio))
        assertEquals("Shape of You", BestSource.pick(video("Ed Sheeran - Shape of You (Official Music Video)", 263), studio)?.title)
        assertEquals("Shape of You", BestSource.pick(video("Shape of You Lyrics - Ed Sheeran", 236), studio)?.title)
    }

    @Test fun `a studio video never becomes a live or remixed album track`() {
        val wanted = video("Coldplay - Yellow (Official Video)", 272)
        assertNull(BestSource.pick(wanted, listOf(track("Yellow (Live in Buenos Aires)", "Coldplay", 272))))
        assertNull(BestSource.pick(wanted, listOf(track("Yellow", "Coldplay", 272, album = "Live 2003"))))
        assertEquals("Yellow", BestSource.pick(wanted, listOf(track("Yellow", "Coldplay", 267, album = "Parachutes")))?.title)
    }

    @Test fun `matching versions do match`() {
        val wanted = video("Coldplay - Yellow (Live in Buenos Aires)", 300)
        assertEquals(
            "Yellow (Live in Buenos Aires)",
            BestSource.pick(wanted, listOf(track("Yellow", "Coldplay", 267), track("Yellow (Live in Buenos Aires)", "Coldplay", 305)))?.title,
        )
    }

    @Test fun `a cover band named after the song is not the artist`() {
        val wanted = video("Daft Punk - Get Lucky (Official Video)", 259)
        assertNull(BestSource.pick(wanted, listOf(track("Get Lucky (We're up All Night)", "Get Lucky", 259))))
        val own = video("Black Sabbath - Black Sabbath", 380)
        assertEquals("Black Sabbath", BestSource.pick(own, listOf(track("Black Sabbath", "Black Sabbath", 380)))?.title)
    }

    @Test fun `artist names are not versions`() {
        assertEquals(
            "Let Me Love You",
            BestSource.pick(
                video("DJ Snake - Let Me Love You ft. Justin Bieber [Official Video]", 206),
                listOf(track("Let Me Love You (feat. Justin Bieber)", "DJ Snake, Justin Bieber", 206, id = "Let Me Love You")),
            )?.videoId,
        )
        assertEquals("ok", BestSource.pick(video("Live - Lightning Crashes", 326), listOf(track("Lightning Crashes", "Live", 326, id = "ok")))?.videoId)
    }

    @Test fun `another language is another song, shelf talk is not`() {
        val telugu = listOf(track("Srivalli (Telugu)", "Sid Sriram", 224), track("Srivalli", "Javed Ali", 224, id = "hindi"))
        assertEquals("hindi", BestSource.pick(video("Srivalli | Pushpa | Javed Ali | Latest Hindi Songs 2021", 226), telugu)?.videoId)
        assertNull(BestSource.pick(video("Srivalli (Tamil) | Pushpa | Sid Sriram", 226), telugu))
    }

    @Test fun `a short word inside a longer title is not a match`() {
        val wanted = video("Taylor Swift - Love Story", 236)
        assertNull(BestSource.pick(wanted, listOf(track("Love", "Taylor Swift", 236))))
        assertEquals("Love Story", BestSource.pick(wanted, listOf(track("Love", "Taylor Swift", 236), track("Love Story", "Taylor Swift", 236)))?.title)
        assertNull("Taylor's Version is a new recording",
            BestSource.pick(wanted, listOf(track("Love Story (Taylor's Version)", "Taylor Swift", 236))))
    }

    @Test fun `the wrong artist or length is never accepted`() {
        val wanted = video("Adele - Hello", 295)
        assertNull(BestSource.pick(wanted, listOf(track("Hello", "Lionel Richie", 295))))
        assertNull(BestSource.pick(wanted, listOf(track("Hello", "Adele", 330))))
        assertNull(BestSource.pick(wanted, listOf(track("Hello", "Adele", 295, kind = CatalogTrack.Kind.MUSIC_VIDEO))))
        assertNull("length unknown", BestSource.pick(wanted.copy(durationSec = 0), listOf(track("Hello", "Adele", 295))))
        assertEquals("Hello", BestSource.pick(wanted, listOf(track("Hello", "Adele", 296)))?.title)
    }

    @Test fun `channel names written together still name the artist`() {
        val wanted = video("Tum Hi Ho (Official Video)", 262, "ArijitSinghVEVO")
        assertEquals("Tum Hi Ho", BestSource.pick(wanted, listOf(track("Tum Hi Ho", "Arijit Singh", 262)))?.title)
    }

    // ---- names ----

    @Test fun `core title drops credits, films and remaster notes`() {
        assertEquals("Kesariya", BestSource.coreTitle("Kesariya (From \"Brahmastra\")"))
        assertEquals("Get Lucky", BestSource.coreTitle("Get Lucky (feat. Pharrell Williams and Nile Rodgers)"))
        assertEquals("Song", BestSource.coreTitle("Song feat. Somebody"))
        assertEquals("Heroes", BestSource.coreTitle("Heroes - 2017 Remaster"))
        assertEquals("(Intro)", BestSource.coreTitle("(Intro)"))
    }

    @Test fun `library keys join editions and keep versions apart`() {
        assertEquals(BestSource.titleKey("Kesariya"), BestSource.titleKey("Kesariya (From \"Brahmastra\")"))
        assertEquals(BestSource.titleKey("One More Time"), BestSource.titleKey("One More Time (Radio Edit)"))
        assertNotEquals(BestSource.titleKey("Yellow"), BestSource.titleKey("Yellow (Live)"))
        assertTrue("arijit singh" in BestSource.artistKeys("Pritam & Arijit Singh"))
    }

    @Test fun `search falls back to the uploader's title without the noise`() {
        val raw = "Kesariya - Brahmāstra | Ranbir Kapoor | Official Video 4K"
        assertEquals(
            listOf("Arijit Singh Kesariya", "kesariya brahmastra ranbir kapoor"),
            BestSource.queries(BestSource.Video("Kesariya", "Arijit Singh", raw, "Sony Music India", 170)),
        )
        // When both would ask for the same words, once is enough.
        assertEquals(1, BestSource.queries(video(raw, 170, "Sony Music India")).size)
    }
}
