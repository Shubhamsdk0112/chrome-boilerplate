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
package org.akanework.gramophone.extras.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceTest {

    private fun reader(text: String) = Voice.reader(text, "")

    @Test fun `the reader is named in the title or the description`() {
        assertEquals("Benedict Cumberbatch", reader("Sherlock Holmes Stories | Read by Benedict Cumberbatch"))
        assertEquals("Stephen Fry", reader("Harry Potter 1 - narrated by Stephen Fry - full audiobook"))
        assertEquals("J. K. Simmons", reader("Told in the dark. Narrated by: J. K. Simmons"))
        assertEquals("Greg Wagland", Voice.reader("Sherlock Holmes", "All stories.\nNarrator: Greg Wagland\nMusic: somebody"))
        assertEquals("Neil Gaiman", Voice.reader("Coraline", "Performed by Neil Gaiman"))
        assertEquals("the author", reader("My life, read by the author"))
        assertEquals("Simon Vance", Voice.reader("Dune", "Read by Simon Vance\nPart one of three")) // stops at the line's end
    }

    @Test fun `read by is not always about the reader`() {
        assertNull(reader("Books read by millions around the world"))
        assertNull(reader("Everything I read by the sea"))
        assertNull(Voice.reader("Dune", "About the narration\nThis is an old recording."))
    }

    @Test fun `a computer voice is found in the uploader's own words`() {
        assertEquals(
            "This audiobook is narrated using AI text-to-speech.",
            Voice.computerMade("A classic.\n\nThis audiobook is narrated using AI text-to-speech. \"Olivia Lane\" is the name of the synthetic voice."),
        )
        assertNotNull(Voice.computerMade("The narration was created with a synthetic voice"))
        assertNotNull(Voice.computerMade("Voice: AI generated"))
    }

    @Test fun `AI in other sentences says nothing about the voice`() {
        assertNull(Voice.computerMade("Cover art made with AI. Read by Simon Vance."))
        assertNull(Voice.computerMade("Real human narration, no AI voice was used."))
        assertNull(Voice.computerMade("This is not an AI voice."))
        assertNull(Voice.computerMade("She said she was afraid of the voice."))
        assertNull(Voice.computerMade(""))
    }

    @Test fun `comments about the voice come first and the most liked of them leads`() {
        fun comment(text: String, likes: Long) = YouTubeComment(text, "@x", null, likes)
        val picked = Voice.remarks(
            listOf(
                comment("Great story, heard it twice on the train.", 1_200),
                comment("Is this an AI voice?", 3),
                comment("The narrator gives everybody a voice of their own.", 245),
                comment("आवाज बहुत अच्छी है", 80),
                comment("Paid for the book and it is worth it", 900),
            ),
        )
        assertEquals(listOf(245L, 80L, 3L), picked.map { it.likes })
    }
}
