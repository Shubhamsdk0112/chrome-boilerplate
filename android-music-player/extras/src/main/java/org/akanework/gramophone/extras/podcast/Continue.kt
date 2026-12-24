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

/** Something begun and not finished. For a book, [episode] is the part to go on with. */
data class Continue(val show: Podcast, val episode: Episode, val positionMs: Long, val playedAt: Long, val heardMs: Long, val totalMs: Long) {
    val leftMs: Long get() = (totalMs - heardMs).coerceAtLeast(0)
    val fraction: Float get() = if (totalMs > 0) (heardMs.toFloat() / totalMs).coerceIn(0f, 1f) else 0f

    companion object {
        /** Shorter than this was a look, not a start. */
        private const val MIN_MS = 5_000L

        /** What to go on with, the latest first: each book once, and every episode that is half heard. */
        fun list(shows: List<Podcast>, positions: Map<String, Long>, playedAt: Map<String, Long>, limit: Int): List<Continue> =
            shows.flatMap { show ->
                if (show.isBook) return@flatMap listOfNotNull(book(show, positions, playedAt))
                show.episodes.mapNotNull { e ->
                    val at = positions[e.guid] ?: return@mapNotNull null
                    if (at <= MIN_MS || e.isFinishedAt(at)) return@mapNotNull null
                    Continue(show, e, at, playedAt[e.guid] ?: 0L, at, e.durationSeconds * 1000L)
                }
            }.sortedByDescending { it.playedAt }
                .distinctBy { it.episode.guid } // one show can be followed under two addresses
                .take(limit)

        private fun book(book: Podcast, positions: Map<String, Long>, playedAt: Map<String, Long>): Continue? {
            val place = Audiobooks.place(book, positions, playedAt)
            if (place.heardMs <= MIN_MS || place.finished) return null
            val last = book.episodes.maxOf { playedAt[it.guid] ?: 0L }
            return Continue(book, book.episodes[place.index], place.startMs, last, place.heardMs, place.totalMs)
        }
    }
}
