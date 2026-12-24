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

package org.akanework.gramophone.extras.podcast

import org.akanework.gramophone.extras.podcast.MusicModes.Companion.OFF
import org.akanework.gramophone.extras.podcast.MusicModes.Modes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicModesTest {

    private val shuffled = Modes(shuffle = true, repeat = 2)
    private val modes = MusicModes()

    @Test
    fun `a book goes from front to end, and music gets its modes back`() {
        assertEquals(OFF, modes.forQueue(isEpisode = true, now = shuffled, shuffle = null, repeat = null))
        // From one book to the next: what is on now is the book's, not music's.
        assertEquals(OFF, modes.forQueue(isEpisode = true, now = OFF, shuffle = null, repeat = null))
        assertEquals(shuffled, modes.forQueue(isEpisode = false, now = OFF, shuffle = null, repeat = null))
        // Given back once. From here on they are the user's again.
        assertNull(modes.forQueue(isEpisode = false, now = OFF, shuffle = null, repeat = null))
    }

    @Test
    fun `music on its own is left alone`() {
        assertNull(modes.forQueue(isEpisode = false, now = shuffled, shuffle = null, repeat = null))
        assertNull(modes.forQueue(isEpisode = false, now = shuffled, shuffle = false, repeat = null))
    }

    @Test
    fun `what the next songs ask for wins`() {
        modes.forQueue(isEpisode = true, now = shuffled, shuffle = null, repeat = null)
        // The "Play" button of a playlist: in order, and nothing said about repeat.
        assertEquals(Modes(false, 2), modes.forQueue(isEpisode = false, now = OFF, shuffle = false, repeat = null))
    }

    @Test
    fun `turned on while the episode was loaded`() {
        modes.forQueue(isEpisode = true, now = OFF, shuffle = null, repeat = null)
        // The launcher's "Shuffle" switches the player over first and then brings the songs.
        assertEquals(Modes(true, 0), modes.forQueue(isEpisode = false, now = Modes(true, 0), shuffle = null, repeat = null))
    }

    @Test
    fun `a restart in the middle of a book`() {
        modes.forQueue(isEpisode = true, now = shuffled, shuffle = null, repeat = null)
        val saved = modes.away
        val after = MusicModes()
        // The queue may come back before what was put away has been read.
        assertEquals(OFF, after.forQueue(isEpisode = true, now = OFF, shuffle = false, repeat = 0))
        assertNull(after.away)
        after.away = saved
        assertEquals(shuffled, after.forQueue(isEpisode = false, now = OFF, shuffle = null, repeat = null))
    }

    @Test
    fun `an episode left by a version that still shuffled it`() {
        assertEquals(OFF, modes.forQueue(isEpisode = true, now = shuffled, shuffle = true, repeat = 2))
        assertEquals(shuffled, modes.forQueue(isEpisode = false, now = OFF, shuffle = null, repeat = null))
    }
}
