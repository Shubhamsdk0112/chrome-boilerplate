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

package org.akanework.gramophone.extras.player.eq

import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class EqFilter(val kind: Kind, val hz: Double, val gainDb: Double, val q: Double) {
    enum class Kind { LOW_SHELF, PEAK, HIGH_SHELF }
}

/** One headphone model's correction, as published by AutoEq. */
data class HeadphoneProfile(val name: String, val preampDb: Double, val filters: List<EqFilter>) {

    /** How much [hz] is raised or lowered, without the preamp. For drawing the curve. */
    fun gainAt(hz: Double, sampleRate: Int = 48_000): Double =
        filters.filter { it.hz < sampleRate / 2 }.sumOf { Biquad.of(it, sampleRate).gainAt(hz, sampleRate) }
}

/** One second-order filter, from Robert Bristow-Johnson's cookbook, which AutoEq uses too. */
class Biquad private constructor(
    val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double,
) {
    fun gainAt(hz: Double, sampleRate: Int): Double {
        val w = 2 * PI * hz / sampleRate
        fun power(c0: Double, c1: Double, c2: Double): Double {
            val re = c0 + c1 * cos(w) + c2 * cos(2 * w)
            val im = c1 * sin(w) + c2 * sin(2 * w)
            return re * re + im * im
        }
        return 10 * log10(power(b0, b1, b2) / power(1.0, a1, a2))
    }

    companion object {
        fun of(f: EqFilter, sampleRate: Int): Biquad {
            val a = 10.0.pow(f.gainDb / 40)
            val w = 2 * PI * f.hz / sampleRate
            val alpha = sin(w) / (2 * f.q)
            val c = cos(w)
            val s = 2 * sqrt(a) * alpha
            return when (f.kind) {
                EqFilter.Kind.PEAK ->
                    normalised(1 + alpha * a, -2 * c, 1 - alpha * a, 1 + alpha / a, -2 * c, 1 - alpha / a)
                EqFilter.Kind.LOW_SHELF -> normalised(
                    a * ((a + 1) - (a - 1) * c + s), 2 * a * ((a - 1) - (a + 1) * c), a * ((a + 1) - (a - 1) * c - s),
                    (a + 1) + (a - 1) * c + s, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - s,
                )
                EqFilter.Kind.HIGH_SHELF -> normalised(
                    a * ((a + 1) + (a - 1) * c + s), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - s),
                    (a + 1) - (a - 1) * c + s, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - s,
                )
            }
        }

        private fun normalised(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) =
            Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }
}

/** Runs a profile over interleaved audio. Keeps state between calls, so one instance per stream. */
class EqEngine(profile: HeadphoneProfile, sampleRate: Int, private val channels: Int) {

    // Close to half the sample rate a filter has no meaning, and past it the maths blows up.
    private val filters = profile.filters.filter { it.hz < sampleRate * 0.49 }.map { Biquad.of(it, sampleRate) }
    private val preamp = 10.0.pow(profile.preampDb / 20)
    private val z1 = DoubleArray(filters.size * channels)
    private val z2 = DoubleArray(filters.size * channels)

    /** One sample of one channel; call for every channel of a frame in turn. */
    fun process(sample: Double, channel: Int): Double {
        var x = sample * preamp
        var state = channel
        for (f in filters) {
            val y = f.b0 * x + z1[state]
            z1[state] = f.b1 * x - f.a1 * y + z2[state]
            z2[state] = f.b2 * x - f.a2 * y
            x = y
            state += channels
        }
        return x
    }

    fun reset() {
        z1.fill(0.0)
        z2.fill(0.0)
    }
}

/** AutoEq's list of models. Lines stay text until asked for: there are six thousand. */
class HeadphoneList(text: String) {

    private class Row(val name: String, val line: String) {
        val words = words(name)
        /** Without "(ANC on)" and the like, which no device calls itself. */
        val model = words(name.substringBefore(" ("))
    }

    private val rows = text.lineSequence().filter { it.count { c -> c == '\t' } == 2 }
        .map { Row(it.substringBefore('\t'), it) }.toList()

    val size: Int get() = rows.size

    fun find(name: String): HeadphoneProfile? = rows.firstOrNull { it.name == name }?.let { parse(it.line) }

    /** Models containing every word typed, shortest names first, so the plain model beats its variants. */
    fun search(query: String, limit: Int = 60): List<String> {
        val wanted = words(query)
        if (wanted.isEmpty()) return emptyList()
        return rows.filter { row -> wanted.all { w -> row.words.any { it.startsWith(w) } } }
            .sortedWith(compareBy({ it.words.size }, { it.name.lowercase(Locale.ROOT) }))
            .take(limit).map { it.name }
    }

    /**
     * The model a connected device's name points at, or null when unsure.
     * "Nick's AirPods Pro" is AirPods Pro. "OnePlus Buds 4" is not OnePlus
     * Buds: anything left over after the model's words means another model.
     */
    fun suggest(deviceName: String): String? {
        val device = words(deviceName).filter { it !in FILLER }
        if (device.isEmpty()) return null
        return rows.filter { row ->
            // Devices often leave out the brand: "WH-1000XM5", "Galaxy Buds2 Pro".
            listOf(row.model, row.model.drop(1)).any { model ->
                val start = device.size - model.size
                model.isNotEmpty() && start >= 0 && device.subList(start, device.size) == model &&
                    (model.size >= 2 || model.single().length >= 6)
            }
        }.maxWithOrNull(compareBy<Row> { it.model.size }.thenByDescending { it.name.length })?.name
    }

    companion object {
        private val FILLER = setOf("le", "bluetooth", "headset", "headphones", "earphones", "tws", "stereo")
        private val WORD = Regex("""\p{L}+|\d+""")

        /** Lower-case words, letters and digits apart, so "Buds2" and "Buds 2" are the same. */
        internal fun words(s: String): List<String> =
            WORD.findAll(s.lowercase(Locale.ROOT)).map { it.value }.toList()

        /** `name <TAB> preamp <TAB> L105,6.5,0.7;P125,-2.7,0.55`, as written by tools/build_headphones.py. */
        fun parse(line: String): HeadphoneProfile? {
            val (name, preamp, list) = line.split('\t').takeIf { it.size == 3 } ?: return null
            val filters = list.split(';').map { part ->
                val kind = when (part.firstOrNull()) {
                    'L' -> EqFilter.Kind.LOW_SHELF
                    'P' -> EqFilter.Kind.PEAK
                    'H' -> EqFilter.Kind.HIGH_SHELF
                    else -> return null
                }
                val n = part.drop(1).split(',').map { it.toDoubleOrNull() ?: return null }
                if (n.size != 3 || n[0] <= 0 || n[2] <= 0) return null
                EqFilter(kind, n[0], n[1], n[2])
            }
            return HeadphoneProfile(name, preamp.toDoubleOrNull() ?: return null, filters)
        }
    }
}
