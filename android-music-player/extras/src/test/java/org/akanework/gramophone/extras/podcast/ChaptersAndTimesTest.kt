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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChaptersAndTimesTest {

    @Test fun `a list of times in the description becomes chapters`() {
        val chapters = Chapters.fromDescription(
            """
            All the stories, read by Greg Wagland.
            [0:00:00] The Speckled Band
            [0:31:28] The Red-Headed League
            1:01:00 – The Blue Carbuncle
            """.trimIndent(),
            durationMs = 5_400_000,
        )
        assertEquals(listOf("The Speckled Band", "The Red-Headed League", "The Blue Carbuncle"), chapters.map { it.title })
        assertEquals(listOf(0L, 1_888_000L, 3_660_000L), chapters.map { it.startMs })
        assertEquals(listOf(1_888_000L, 3_660_000L, 5_400_000L), chapters.map { it.endMs })
    }

    @Test fun `other times in the text do not hide the list`() {
        val chapters = Chapters.fromDescription(
            """
            Every evening at 20:30 a new story.
            00:10 The Speckled Band
            31:28 The Red-Headed League
            1:01:00 The Blue Carbuncle
            We read letters until 18:00.
            """.trimIndent(),
        )
        assertEquals(listOf("The Speckled Band", "The Red-Headed League", "The Blue Carbuncle"), chapters.map { it.title })
        assertEquals(0L, chapters[0].startMs)
    }

    @Test fun `two times are no list and times past the end do not count`() {
        assertTrue(Chapters.fromDescription("Doors 19:30\nShow 20:15").isEmpty())
        assertTrue(Chapters.fromDescription("0:00 A\n5:00 B\n90:00 C", durationMs = 600_000).isEmpty())
        assertTrue(Chapters.fromDescription("").isEmpty())
    }

    @Test fun `a long part before the first mark gets a name of its own`() {
        val chapters = Chapters.fromDescription("5:00 One\n10:00 Two\n15:00\n", durationMs = 1_200_000)
        assertEquals(listOf("Beginning", "One", "Two", "Chapter 3"), chapters.map { it.title })
        assertEquals(300_000L, chapters[0].endMs)
        assertEquals(1_200_000L, chapters[3].endMs)
    }

    @Test fun `an episode's own chapters win over its notes`() {
        val notes = "(00:00) Hello\n(02:30) Sleep\n(1:00:00) Letters"
        val episode = Episode("1", "https://feed", "One", "https://a/1.mp3", 1, 4_000, null, notes)
        assertEquals(listOf("Hello", "Sleep", "Letters"), Chapters.of(episode).map { it.title })
        assertEquals(4_000_000L, Chapters.of(episode).last().endMs)
        val own = listOf(Chapter("Own", 0, 4_000_000))
        assertEquals(own, Chapters.of(episode.copy(chapters = own)))
        assertTrue(Chapters.of(episode.copy(description = null)).isEmpty())
    }

    @Test fun `times are written the way players show them`() {
        assertEquals("0:00", clock(0))
        assertEquals("0:59", clock(59_999))
        assertEquals("1:02:03", clock(3_723_000))
        assertEquals("65:14:28", clock(234_868_000))
        assertEquals("less than a minute", lengthText(59_000))
        assertEquals("45 min", lengthText(45 * 60_000L))
        assertEquals("2 h", lengthText(120 * 60_000L))
        assertEquals("14 h 3 min", lengthText((14 * 60 + 3) * 60_000L))
        assertEquals("88 h", shortLengthText((88 * 60 + 13) * 60_000L))
        assertEquals("10 h", shortLengthText(600 * 60_000L))
        assertEquals("9 h 59 m", shortLengthText(599 * 60_000L))
        assertEquals("1 h", shortLengthText(60 * 60_000L))
        assertEquals("45 min", shortLengthText(45 * 60_000L))
        assertEquals(listOf("1×", "1.25×", "0.8×", "2×"), listOf(1f, 1.25f, 0.8f, 2f).map(::speedText))
    }

    @Test fun `a time is typed like on a kitchen timer`() {
        assertEquals(listOf("", "0:02", "0:21", "2:15", "21:54", "2:15:40"), listOf("", "2", "21", "215", "2154", "21540").map(TypedTime::shown))
        assertEquals("21540", TypedTime.digits("2:15:40"))
        assertEquals("95", TypedTime.digits("0:095")) // a 5 typed after 0:09
        assertEquals("", TypedTime.digits("0:00"))
        assertEquals("1234567", TypedTime.digits("12345678"))
        assertEquals(((2 * 60 + 15) * 60 + 40) * 1000L, TypedTime.millis("21540"))
        assertEquals(90_000L, TypedTime.millis("90"))
        assertEquals(102 * 3_600_000L, TypedTime.millis("1020000"))
        assertEquals(0L, TypedTime.millis(""))
    }
}
