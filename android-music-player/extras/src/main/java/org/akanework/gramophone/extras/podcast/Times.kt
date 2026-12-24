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

import java.util.Locale

/** 3 723 000 → "1:02:03". */
internal fun clock(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val (h, m, s) = Triple(total / 3600, total % 3600 / 60, total % 60)
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
}

/** How long something is, in words: "14 h 3 min", "45 min", "less than a minute". */
internal fun lengthText(ms: Long): String {
    val minutes = (ms / 60_000).coerceAtLeast(0)
    return when {
        minutes == 0L -> "less than a minute"
        minutes < 60 -> "$minutes min"
        minutes % 60 == 0L -> "${minutes / 60} h"
        else -> "${minutes / 60} h ${minutes % 60} min"
    }
}

/** The same for a narrow field: "88 h", "9 h 59 m", "45 min". From ten hours on nobody counts minutes. */
internal fun shortLengthText(ms: Long): String {
    val minutes = (ms / 60_000).coerceAtLeast(0)
    return when {
        minutes >= 600 -> "${(minutes + 30) / 60} h"
        minutes > 60 && minutes % 60 > 0 -> "${minutes / 60} h ${minutes % 60} m"
        else -> lengthText(ms)
    }
}

/** 1.25 → "1.25×", 2.0 → "2×". */
internal fun speedText(speed: Float): String =
    String.format(Locale.US, "%.2f", speed).trimEnd('0').trimEnd('.') + "×"

/** A time typed as digits only, the way kitchen timers are set: "21540" is 2:15:40. */
internal object TypedTime {

    private const val MAX = 7

    /** The digits of what is in the field, whatever else is in there. */
    fun digits(text: String): String = text.filter(Char::isDigit).trimStart('0').take(MAX)

    /** "9" → "0:09", "21540" → "2:15:40". */
    fun shown(digits: String): String {
        if (digits.isEmpty()) return ""
        val d = digits.padStart(3, '0')
        val head = d.dropLast(4)
        return (if (head.isEmpty()) "" else "$head:") + d.dropLast(2).takeLast(2) + ":" + d.takeLast(2)
    }

    fun millis(digits: String): Long {
        val d = digits.padStart(MAX, '0')
        return ((d.dropLast(4).toLong() * 60 + d.dropLast(2).takeLast(2).toLong()) * 60 + d.takeLast(2).toLong()) * 1000
    }
}
