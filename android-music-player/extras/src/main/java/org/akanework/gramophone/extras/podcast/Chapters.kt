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

/** Chapters worked out from what an uploader wrote. */
object Chapters {

    private val TIME = Regex("""(?<![\d:.])(\d{1,3}):(\d{2})(?::(\d{2}))?(?![\d:])""")
    private val EDGES = " \t-–—|:•·.,;()[]{}<>►▶→=~*_#".toCharArray()

    /** Fewer lines with a time in them are something else: a date, a schedule. */
    private const val MIN = 3

    /**
     * The list of times many descriptions carry: "31:28 The Conundrum",
     * "Story 2 - 31:28 - The Conundrum", "[0:31:28] The Conundrum". YouTube
     * itself makes chapters of such a list only when it starts at 0:00, which
     * plenty of audiobooks miss by some seconds.
     */
    fun fromDescription(text: String, durationMs: Long = 0): List<Chapter> {
        // Times that keep rising belong together; the longest such list is the one meant.
        val lists = ArrayList<ArrayList<Pair<Long, String>>>()
        for (line in text.lineSequence()) {
            val at = TIME.find(line)?.let(::millis) ?: continue
            if (durationMs in 1..at) continue
            if (lists.isEmpty() || at <= lists.last().last().first) lists += ArrayList<Pair<Long, String>>()
            val title = TIME.split(line).map { it.trim(*EDGES) }.filter { it.isNotEmpty() }.joinToString(" · ")
            lists.last() += at to title.ifEmpty { "Chapter ${lists.last().size + 1}" }
        }
        val marks = lists.maxByOrNull { it.size }.orEmpty()
        return if (marks.size < MIN) emptyList() else of(marks, durationMs)
    }

    /** The chapters an episode came with, or else those its notes list. */
    fun of(episode: Episode): List<Chapter> =
        episode.chapters.ifEmpty { fromDescription(episode.description.orEmpty(), episode.durationSeconds * 1000L) }

    /** Chapters from where each begins, in order. What comes before the first belongs to it, unless that is long. */
    fun of(marks: List<Pair<Long, String>>, durationMs: Long = 0): List<Chapter> {
        val first = marks.firstOrNull() ?: return emptyList()
        val all = when {
            first.first == 0L -> marks
            first.first <= 60_000 -> listOf(0L to first.second) + marks.drop(1)
            else -> listOf(0L to "Beginning") + marks
        }
        return all.mapIndexed { i, (start, title) ->
            Chapter(title, start, all.getOrNull(i + 1)?.first ?: maxOf(durationMs, start))
        }
    }

    private fun millis(m: MatchResult): Long {
        val (a, b, c) = m.destructured
        return (if (c.isEmpty()) a.toLong() * 60 + b.toLong() else (a.toLong() * 60 + b.toLong()) * 60 + c.toLong()) * 1000
    }
}
