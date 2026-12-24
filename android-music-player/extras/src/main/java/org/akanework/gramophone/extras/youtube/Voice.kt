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

package org.akanework.gramophone.extras.youtube

/**
 * What a page gives away about the voice, which decides whether an audiobook
 * is worth hours: who reads it, whether that is a computer, and what
 * listeners say about it.
 */
object Voice {

    private const val WORD = """(?:[A-Z]\.|[A-Z][\p{L}'’-]+)"""
    private val READER = Regex(
        """\b(?:(?i:read|narrated|performed|voiced|recorded)\s+(?i:by)\s*:?|(?i:narrator|narration|reader)\s*[:–-])\s*""" +
            """(?:($WORD(?: (?:$WORD|de|van|von|der|la)){0,4})|((?i:the author)))""",
    )

    private val COMPUTER = Regex("""\b(?:synthetic|AI|A\.I\.|artificial(?:ly)?|computer[- ]generated|text[- ]to[- ]speech|TTS)\b""", RegexOption.IGNORE_CASE)
    private val SPOKEN = Regex("""\b(?:voices?|narrat\w*|read(?:er|ing|s)?|speech|spoken|audio\w*)\b""", RegexOption.IGNORE_CASE)
    private val DENIED = Regex("""\b(?:no|not|non|never|without|isn[’']t)\b.{0,20}\b(?:AI|A\.I\.|synthetic|computer|artificial)""", RegexOption.IGNORE_CASE)
    private val SENTENCE = Regex("""(?<=[.!?])\s+|\n+""")

    private val REMARK = Regex(
        """\b(?:narrat\w*|voices?|reader|reading|reads|read (?:by|it|this|so|very|aloud|beautifully|well)|accents?|pronunc\w*|pronounc\w*|""" +
            """AI|robot\w*|monoton\w*|performance|actor|acting|sound quality|audio quality|background music|a+wa+[jz])\b|आवाज""",
        RegexOption.IGNORE_CASE,
    )

    /** "Read by Benedict Cumberbatch" → "Benedict Cumberbatch". */
    fun reader(title: String, description: String): String? = listOf(title, description).firstNotNullOfOrNull { text ->
        READER.find(text)?.let { m -> m.groupValues[1].ifEmpty { m.groupValues[2].lowercase() } }
    }

    /** The sentence in which the uploader says that a computer does the reading. */
    fun computerMade(description: String): String? = description.split(SENTENCE).map { it.trim() }
        .firstOrNull { COMPUTER.containsMatchIn(it) && SPOKEN.containsMatchIn(it) && !DENIED.containsMatchIn(it) }
        ?.let { if (it.length > 200) it.take(199).trimEnd() + "…" else it }

    /** The comments about the voice or the sound, the most liked first. */
    fun remarks(comments: List<YouTubeComment>): List<YouTubeComment> =
        comments.filter { REMARK.containsMatchIn(it.text) }.sortedByDescending { it.likes }
}
