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

package org.akanework.gramophone.extras.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.akanework.gramophone.extras.podcast.ImageCache
import java.io.File

/** The colour a picture is remembered by. */
object CoverColor {

    private const val HUES = 18
    private const val SMALL = 64

    /**
     * Pure: of the hues in [pixels] (ARGB) the most present one, vivid pixels
     * counting for more. An average over all of them would make every picture
     * brown. Null for a picture without colour.
     */
    fun of(pixels: IntArray): Int? {
        val sums = Array(HUES) { FloatArray(4) }
        for (p in pixels) {
            val r = p shr 16 and 0xff
            val g = p shr 8 and 0xff
            val b = p and 0xff
            val max = maxOf(r, g, b)
            val chroma = max - minOf(r, g, b)
            if (max < 40 || chroma < 24) continue
            val sixth = when (max) {
                r -> ((g - b).toFloat() / chroma + 6) % 6
                g -> (b - r).toFloat() / chroma + 2
                else -> (r - g).toFloat() / chroma + 4
            }
            val sum = sums[(sixth / 6 * HUES).toInt().coerceIn(0, HUES - 1)]
            sum[0] += chroma.toFloat(); sum[1] += r * chroma.toFloat(); sum[2] += g * chroma.toFloat(); sum[3] += b * chroma.toFloat()
        }
        val best = sums.maxBy { it[0] }.takeIf { it[0] > 0 } ?: return null
        fun channel(i: Int) = (best[i] / best[0]).toInt().coerceIn(0, 255)
        return (0xff shl 24) or (channel(1) shl 16) or (channel(2) shl 8) or channel(3)
    }

    private fun of(file: File): Int? = runCatching {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(file.path, it) }
        val sample = (maxOf(size.outWidth, size.outHeight) / SMALL).coerceAtLeast(1)
        val small = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val pixels = IntArray(small.width * small.height)
        small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        small.recycle()
        of(pixels)
    }.getOrNull()

    /** A background for a screen about the picture at [url]: its colour, quiet enough to read text on. */
    @Composable
    fun background(url: String?): State<Color> {
        val context = LocalContext.current
        val base = MaterialTheme.colorScheme.background
        val color by produceState<Int?>(null, url) {
            value = url?.let { ImageCache.file(context, it) }?.let { withContext(Dispatchers.IO) { of(it) } }
        }
        val strength = if (base.luminance() < 0.5f) 0.42f else 0.28f
        return animateColorAsState(color?.let { lerp(base, Color(it), strength) } ?: base, tween(600), label = "cover colour")
    }
}
