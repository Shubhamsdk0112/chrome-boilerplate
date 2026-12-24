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

package org.akanework.gramophone.extras.history

import org.akanework.gramophone.extras.history.Wrapped.Card
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class WrappedTest {

    /** Thursday 24 December 2026, 15:00. */
    private val now = at(2026, 12, 24, 15)

    private fun at(year: Int, month: Int, day: Int, hour: Int = 12): Long = Calendar.getInstance().apply {
        clear(); set(year, month - 1, day, hour, 0, 0)
    }.timeInMillis

    private fun play(id: String, at: Long, artist: String = "Artist $id") = Play(at, id, "Song $id", artist, "Album")

    private fun entry(id: String, count: Int) =
        HistoryEntry(id, "content://$id", "Song $id", "Artist $id", "Album", null, 200_000, count, now)

    private fun minutes(vararg days: Pair<String, Int>) = days.associate { it.first to it.second * 60_000L }

    @Test fun `this week runs from Monday and is not over`() {
        val w = Wrapped.of(
            listOf(play("a", at(2026, 12, 21, 0)), play("b", at(2026, 12, 20, 23))), emptyMap(), emptyMap(), Period.WEEK, 0, now,
        )
        assertEquals(at(2026, 12, 21, 0), w.from)
        assertEquals(at(2026, 12, 28, 0), w.to)
        assertTrue(w.soFar)
        assertEquals(1, w.summary.plays)
        assertFalse(Wrapped.of(emptyList(), emptyMap(), emptyMap(), Period.WEEK, -1, now).soFar)
        assertFalse(Wrapped.of(emptyList(), emptyMap(), emptyMap(), Period.ALL, 0, now).soFar)
    }

    @Test fun `a week that is still going is compared up to the same day`() {
        val listened = minutes(
            "2026-12-01" to 5,
            // last week: Monday to Thursday 100 minutes, then a long weekend
            "2026-12-14" to 60, "2026-12-17" to 40, "2026-12-19" to 500,
            // this week so far
            "2026-12-21" to 100, "2026-12-24" to 25,
        )
        val w = Wrapped.of(emptyList(), listened, emptyMap(), Period.WEEK, 0, now)
        assertEquals(100L, w.minutesBefore)
        assertEquals(25, w.changePercent)
        // Last week is over, so it is compared with the whole week before it.
        assertNull("nothing was heard the week before", Wrapped.of(emptyList(), listened, emptyMap(), Period.WEEK, -1, now).minutesBefore)
    }

    @Test fun `no comparison with a week that was only partly counted`() {
        val listened = minutes("2026-12-18" to 90, "2026-12-21" to 100)
        assertNull(Wrapped.of(emptyList(), listened, emptyMap(), Period.WEEK, 0, now).changePercent)
        assertNull(Wrapped.of(emptyList(), emptyMap(), emptyMap(), Period.WEEK, 0, now).changePercent)
    }

    @Test fun `new songs are new to the listener, not only to the log`() {
        val monday = at(2026, 12, 21)
        val plays = listOf(
            play("new", monday), play("new", monday + 1), play("known", monday), play("returning", at(2026, 12, 2)), play("returning", monday),
        )
        val history = listOf(entry("new", 2), entry("known", 9), entry("returning", 2)).associateBy { it.mediaId }
        val w = Wrapped.of(plays, emptyMap(), history, Period.WEEK, 0, now)
        assertEquals(listOf("new"), w.discoveries.map { it.mediaId })
        assertEquals(2, w.discoveries.single().count)
        assertEquals("everything was new once", emptyList<Stats.Ranked>(), Wrapped.of(plays, emptyMap(), history, Period.ALL, 0, now).discoveries)
    }

    @Test fun `cards without anything to say are left out`() {
        val none = Wrapped.of(emptyList(), emptyMap(), emptyMap(), Period.WEEK, 0, now)
        assertEquals(listOf(Card.INTRO, Card.SUMMARY), none.cards)

        val monday = at(2026, 12, 21)
        val plays = (1..6).map { play("${it % 3}", monday + it) }
        val full = Wrapped.of(plays, minutes("2026-12-21" to 20), plays.map { entry(it.mediaId, 50) }.associateBy { it.mediaId }, Period.WEEK, 0, now)
        assertEquals(listOf(Card.INTRO, Card.MINUTES, Card.TOP_SONG, Card.SONGS, Card.ARTISTS, Card.CLOCK, Card.SUMMARY), full.cards)
    }

    @Test fun `night runs past midnight`() {
        val plays = listOf(23, 0, 2, 4, 9, 14).map { play("$it", at(2026, 12, 22, it)) }
        val (part, percent) = Wrapped.of(plays, emptyMap(), emptyMap(), Period.WEEK, 0, now).dayPart!!
        assertEquals(DayPart.NIGHT, part)
        assertEquals(67, percent)
        assertTrue((0..23).all { hour -> DayPart.entries.count { it.has(hour) } == 1 })
    }
}
