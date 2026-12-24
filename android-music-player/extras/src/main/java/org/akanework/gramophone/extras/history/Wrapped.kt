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

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

/** The stretch of time a look back covers. */
enum class Period {
    WEEK, MONTH, YEAR, ALL;

    /** Start (inclusive) and end (exclusive), [offset] periods from the one [now] is in. */
    fun range(now: Long, offset: Int): Pair<Long, Long> = when (this) {
        WEEK -> Stats.weekRange(now, offset)
        MONTH -> Stats.monthRange(now, offset)
        YEAR -> Stats.yearRange(now, offset)
        ALL -> 0L to Long.MAX_VALUE
    }
}

enum class DayPart(val fromHour: Int, val toHour: Int) {
    MORNING(5, 12), AFTERNOON(12, 17), EVENING(17, 22), NIGHT(22, 5);

    fun has(hour: Int): Boolean = if (fromHour < toHour) hour in fromHour until toHour else hour >= fromHour || hour < toHour
}

/**
 * A look back at a week, a month, a year or everything: what the story
 * screen shows, and in which order. No Android here, so all of it is tested.
 */
data class Wrapped(
    val period: Period,
    val from: Long,
    val to: Long,
    /** The period is still going on. */
    val soFar: Boolean,
    val summary: Stats.Summary,
    /** Minutes in the period before; up to the same day when this one is still going on. Null when that would say nothing. */
    val minutesBefore: Long?,
    /** Songs heard for the first time, most played first. */
    val discoveries: List<Stats.Ranked>,
) {
    enum class Card { INTRO, MINUTES, TOP_SONG, SONGS, ARTISTS, CLOCK, NEW, SUMMARY }

    /** Only cards that have something to say. */
    val cards: List<Card> = buildList {
        add(Card.INTRO)
        if (summary.minutes > 0) add(Card.MINUTES)
        if (summary.topSongs.isNotEmpty()) add(Card.TOP_SONG)
        if (summary.topSongs.size >= 3) add(Card.SONGS)
        if (summary.topArtists.isNotEmpty()) add(Card.ARTISTS)
        if (summary.byHour.sum() >= 5) add(Card.CLOCK)
        if (discoveries.isNotEmpty()) add(Card.NEW)
        add(Card.SUMMARY)
    }

    /** The part of the day with the most plays, and its share in percent. */
    val dayPart: Pair<DayPart, Int>?
        get() {
            val total = summary.byHour.sum()
            if (total == 0) return null
            val counts = DayPart.entries.associateWith { part -> summary.byHour.indices.sumOf { h -> if (part.has(h)) summary.byHour[h] else 0 } }
            val (part, n) = counts.maxBy { it.value }
            return part to (n * 100.0 / total).roundToInt()
        }

    /** How the minutes compare with the period before, in percent: 25 is a quarter more. */
    val changePercent: Int?
        get() = minutesBefore?.let { ((summary.minutes - it) * 100.0 / it).roundToInt() }

    companion object {
        /** Less than this is noise, not a period to compare with. */
        private const val WORTH_COMPARING_MINUTES = 10L

        fun of(
            plays: List<Play>,
            listenedByDay: Map<String, Long>,
            history: Map<String, HistoryEntry>,
            period: Period,
            offset: Int,
            now: Long,
        ): Wrapped {
            val (from, to) = period.range(now, offset)
            var summary = Stats.compute(plays, listenedByDay, from, to)
            if (period == Period.ALL) summary = Stats.withHistory(summary, history.values.toList())
            return Wrapped(
                period = period, from = from, to = to, soFar = period != Period.ALL && now in from until to,
                summary = summary,
                minutesBefore = minutesBefore(listenedByDay, period, offset, from, to, now),
                discoveries = if (period == Period.ALL) emptyList() else discoveries(plays, history, from, to),
            )
        }

        private fun minutesBefore(
            listenedByDay: Map<String, Long>, period: Period, offset: Int, from: Long, to: Long, now: Long,
        ): Long? {
            if (period == Period.ALL) return null
            val (start, end) = period.range(now, offset - 1)
            // Minutes are only counted since v0.3.2: a period that began before the counting did is not a fair match.
            val counting = listenedByDay.keys.minOrNull()?.let(::dayStart) ?: return null
            if (counting > addDays(start, 1)) return null
            val until = if (now < to) minOf(end, addDays(start, daysInto(from, now))) else end
            return Stats.compute(emptyList(), listenedByDay, start, until).minutes.takeIf { it >= WORTH_COMPARING_MINUTES }
        }

        private fun discoveries(plays: List<Play>, history: Map<String, HistoryEntry>, from: Long, to: Long): List<Stats.Ranked> =
            plays.groupBy { it.mediaId }.mapNotNull { (id, all) ->
                val inside = all.filter { it.at in from until to }
                if (inside.isEmpty() || all.any { it.at < from }) return@mapNotNull null
                // Heard before the log existed: the play count, kept since v0.1, knows about more plays than the log.
                if ((history[id]?.playCount ?: 0) > all.size) return@mapNotNull null
                Stats.Ranked(inside.last().title, inside.last().artist, inside.size, id)
            }.sortedWith(compareByDescending<Stats.Ranked> { it.count }.thenBy { it.title.lowercase() })

        private fun dayStart(key: String): Long? =
            runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(key)!!.time }.getOrNull()

        private fun addDays(at: Long, days: Int): Long =
            Calendar.getInstance().apply { timeInMillis = at; add(Calendar.DAY_OF_MONTH, days) }.timeInMillis

        /** Which day of the period [now] is in, counted from one. */
        private fun daysInto(from: Long, now: Long): Int {
            var days = 1
            while (addDays(from, days) <= now) days++
            return days
        }
    }
}
