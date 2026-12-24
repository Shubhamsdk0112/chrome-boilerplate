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

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * How far something is, from 0 to 1. Null: something is going on, nobody knows
 * for how long. What is still to come is grey. Material would draw it in
 * [androidx.compose.material3.ColorScheme.secondaryContainer], which is our
 * green, and a line that is green from end to end looks finished.
 */
@Composable
fun ProgressLine(fraction: Float?, modifier: Modifier = Modifier, height: Dp = 4.dp) {
    val line = modifier.fillMaxWidth().height(height)
    val rest = MaterialTheme.colorScheme.outlineVariant
    if (fraction == null) {
        LinearProgressIndicator(line, trackColor = rest)
    } else {
        LinearProgressIndicator(progress = { fraction.coerceIn(0f, 1f) }, modifier = line, trackColor = rest, gapSize = 0.dp, drawStopIndicator = {})
    }
}

/** The same as a ring, for something small with a button in it. */
@Composable
fun ProgressRing(fraction: Float?, size: Dp) {
    if (fraction == null) {
        CircularProgressIndicator(Modifier.size(size), strokeWidth = 2.dp)
    } else {
        CircularProgressIndicator(
            progress = { fraction.coerceIn(0f, 1f) }, modifier = Modifier.size(size),
            strokeWidth = 2.dp, trackColor = MaterialTheme.colorScheme.outlineVariant, gapSize = 0.dp,
        )
    }
}
