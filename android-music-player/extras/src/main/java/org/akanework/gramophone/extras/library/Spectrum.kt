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

package org.akanework.gramophone.extras.library

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

/**
 * Finds where a song's treble stops dead.
 *
 * Every lossy encoder throws away everything above some frequency, lower for
 * smaller files: about 16 kHz for YouTube's AAC and 128 kbps MP3, 19 kHz for
 * 192 kbps, 20 kHz for 320. Saving such a file again in a bigger format does
 * not bring the treble back, so the edge shows what the song really is.
 *
 * Music that merely fades out towards the top has no edge, and gets null.
 */
object Spectrum {

    const val SAMPLE_RATE = 44_100
    private const val SIZE = 4096
    private const val HZ_PER_BIN = SAMPLE_RATE.toDouble() / SIZE

    /** How far the level has to fall across the edge, in dB. */
    private const val EDGE_DB = 18.0

    /** [samples] is mono 16-bit audio at [SAMPLE_RATE]; ten seconds is plenty. */
    fun cutoffHz(samples: ShortArray): Int? {
        val level = levels(samples) ?: return null
        val drops = (10_000 until 20_650 step 100).map { hz ->
            hz to mean(level, hz - 700, hz - 150) - mean(level, hz + 150, hz + 700)
        }
        val highest = drops.lastOrNull { it.second >= EDGE_DB }?.first ?: return null
        return drops.filter { it.first in (highest - 1200)..highest && it.second >= EDGE_DB }.maxBy { it.second }.first
    }

    private fun mean(level: DoubleArray, fromHz: Int, toHz: Int): Double {
        val from = (fromHz / HZ_PER_BIN).toInt()
        val to = (toHz / HZ_PER_BIN).toInt()
        var sum = 0.0
        for (i in from until to) sum += level[i]
        return sum / (to - from)
    }

    /** Average power per frequency in dB, or null when there is less than one block of audio. */
    private fun levels(samples: ShortArray): DoubleArray? {
        val blocks = samples.size / SIZE
        if (blocks == 0) return null
        val window = DoubleArray(SIZE) { 0.5 - 0.5 * cos(2 * PI * it / (SIZE - 1)) }
        val power = DoubleArray(SIZE / 2 + 1)
        val re = DoubleArray(SIZE)
        val im = DoubleArray(SIZE)
        for (block in 0 until blocks) {
            for (i in 0 until SIZE) {
                re[i] = samples[block * SIZE + i] / 32768.0 * window[i]
                im[i] = 0.0
            }
            fft(re, im)
            for (i in power.indices) power[i] += re[i] * re[i] + im[i] * im[i]
        }
        val scale = blocks * window.sumOf { it * it }
        return DoubleArray(power.size) { 10 * log10(power[it] / scale + 1e-16) }
    }

    /** In-place radix-2 FFT; the length is a power of two. */
    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val r = re[i]; re[i] = re[j]; re[j] = r
                val m = im[i]; im[i] = im[j]; im[j] = m
            }
        }
        var length = 2
        while (length <= n) {
            val half = length / 2
            for (k in 0 until half) {
                val angle = -2 * PI * k / length
                val c = cos(angle)
                val s = sin(angle)
                var start = k
                while (start < n) {
                    val other = start + half
                    val r = re[other] * c - im[other] * s
                    val m = re[other] * s + im[other] * c
                    re[other] = re[start] - r; im[other] = im[start] - m
                    re[start] += r; im[start] += m
                    start += length
                }
            }
            length *= 2
        }
    }
}
