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

package org.akanework.gramophone.extras.library

import org.akanework.gramophone.extras.importer.BestSource
import org.akanework.gramophone.extras.importer.CatalogLink
import org.akanework.gramophone.extras.importer.CatalogTrack
import org.akanework.gramophone.extras.library.UpgradePlan.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpgradePlanTest {

    private fun report(codec: String, kbps: Int, cutoff: Int?, seconds: Double = 269.0, lufs: Double? = -9.0) =
        AudioReport(lufs, -0.5, codec, kbps, 44_100, seconds, cutoff)

    private val youtube = report("aac", 129, 16_000)
    private val weak = report("mp3", 96, 15_100)

    private fun track(title: String, kind: CatalogTrack.Kind, seconds: Int = 269) =
        CatalogTrack("id-$title", title, listOf(CatalogLink("Arijit Singh", "UC1")), null, seconds, 1_000, null, kind)

    @Test fun `only weak songs and music videos are looked up`() {
        val video = track("Kesariya", CatalogTrack.Kind.MUSIC_VIDEO)
        val album = track("Kesariya", CatalogTrack.Kind.ALBUM_AUDIO)
        assertEquals(Reason.WEAK, UpgradePlan.reason(weak, null))
        assertEquals(Reason.MUSIC_VIDEO, UpgradePlan.reason(youtube, video))
        assertNull("already the album's sound", UpgradePlan.reason(youtube, album))
        assertNull("not from YouTube, and fine", UpgradePlan.reason(youtube, null))
        assertNull("better than anything YouTube has", UpgradePlan.reason(report("flac", 900, null), video))
        assertNull(UpgradePlan.reason(report("mp3", 320, 20_400), video))
    }

    @Test fun `library names find the album song`() {
        val album = track("Kesariya (From \"Brahmastra\")", CatalogTrack.Kind.ALBUM_AUDIO)
        val fromTags = UpgradePlan.wanted("Kesariya", "Arijit Singh", 268, null)
        assertEquals(album, BestSource.pick(fromTags, listOf(album)))
        // Messy tags, but YouTube Music knows the video, which runs a minute longer.
        val source = track("Kesariya", CatalogTrack.Kind.MUSIC_VIDEO, 330)
        val fromVideo = UpgradePlan.wanted("Brahmāstra | Ranbir Kapoor | Alia Bhatt", "Kesariya", 330, source)
        assertEquals(album, BestSource.pick(fromVideo, listOf(album)))
        assertNull(BestSource.pick(UpgradePlan.wanted("Kesariya (Live)", "Arijit Singh", 268, null), listOf(album)))
    }

    @Test fun `a new copy has to earn its place`() {
        assertTrue(UpgradePlan.isBetter(weak, youtube, Reason.WEAK, 269))
        assertTrue(UpgradePlan.isBetter(youtube, youtube, Reason.MUSIC_VIDEO, 269))
        assertFalse("cut short", UpgradePlan.isBetter(weak, report("aac", 129, 16_000, 120.0), Reason.WEAK, 269))
        assertFalse("silent", UpgradePlan.isBetter(weak, report("aac", 129, 16_000, lufs = null), Reason.WEAK, 269))
        assertFalse("no better", UpgradePlan.isBetter(weak, weak, Reason.WEAK, 269))
        assertFalse("worse than what is there", UpgradePlan.isBetter(report("mp3", 320, 20_400), youtube, Reason.MUSIC_VIDEO, 269))
    }

    @Test fun `only formats that keep their tags and cover`() {
        assertTrue(UpgradePlan.canSwap("/storage/emulated/0/Music/Gramophone/a.b.m4a"))
        assertTrue(UpgradePlan.canSwap("/x/SONG.MP3"))
        assertFalse(UpgradePlan.canSwap("/x/song.opus"))
        assertFalse(UpgradePlan.canSwap("/x/song"))
    }
}
