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

import androidx.annotation.StringRes
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.importer.YouTubeRefusal

/** What to tell somebody whose question to YouTube came to nothing. The connection is not always to blame. */
@StringRes
fun whyNot(problem: Throwable): Int =
    if (problem is YouTubeRefusal) R.string.youtube_refused else R.string.suggest_no_connection
