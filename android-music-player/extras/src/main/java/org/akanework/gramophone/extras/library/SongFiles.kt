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

import android.content.Context
import android.provider.MediaStore
import android.util.Log

/** Where library songs are on disk. */
object SongFiles {

    private const val TAG = "SongFiles"
    private const val PREFIX = "MediaStore:"

    /** The files behind [mediaIds] (`MediaStore:<id>`). Ids of anything else, or of deleted songs, are left out. */
    fun paths(context: Context, mediaIds: Collection<String>): Map<String, String> {
        val ids = mediaIds.mapNotNull { id -> id.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.toLongOrNull() }
        val out = HashMap<String, String>(ids.size)
        ids.chunked(400).forEach { chunk ->
            try {
                @Suppress("DEPRECATION")
                context.contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DATA),
                    "${MediaStore.Audio.Media._ID} IN (${chunk.joinToString(",")})", null, null,
                )?.use { c ->
                    while (c.moveToNext()) c.getString(1)?.let { out[PREFIX + c.getLong(0)] = it }
                }
            } catch (e: Exception) {
                Log.w(TAG, "could not look up song files", e)
            }
        }
        return out
    }
}
