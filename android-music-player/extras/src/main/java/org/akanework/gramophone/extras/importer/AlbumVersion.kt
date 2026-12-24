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

package org.akanework.gramophone.extras.importer

import android.util.Log
import java.io.IOException

/**
 * Finds the official album audio for a video about to be downloaded.
 *
 * Only ever an improvement on what was asked for: when the catalogue cannot be
 * reached, or nothing in it is certainly the same song, the answer is null and
 * the video itself is used.
 */
object AlbumVersion {

    private const val TAG = "AlbumVersion"

    suspend fun find(meta: TrackMetadata): CatalogTrack? {
        if (meta.videoId.isBlank() || meta.durationSeconds <= 0) return null
        if (meta.channel?.endsWith(" - Topic") == true) return null // it already is the album audio
        return try {
            val known = MusicCatalog.describe(meta.videoId)
            if (known?.isAlbumAudio == true) return null
            val video = BestSource.video(meta, known)
            BestSource.queries(video).firstNotNullOfOrNull { BestSource.pick(video, MusicCatalog.searchSongs(it)) }
        } catch (e: IOException) {
            Log.w(TAG, "no catalogue lookup for ${meta.videoId}", e)
            null
        }
    }

    /** [meta] rewritten to describe [track]: the label's own names, album and square cover. */
    fun describe(meta: TrackMetadata, track: CatalogTrack): TrackMetadata = meta.copy(
        videoId = track.videoId,
        title = track.title,
        artist = track.artistText.ifBlank { meta.artist },
        album = track.album?.name ?: meta.album,
        year = track.year ?: meta.year,
        durationSeconds = track.durationSec,
        thumbnailUrl = track.coverUrl ?: meta.thumbnailUrl,
        rawTitle = track.title,
        chapters = emptyList(),
        fromMusicCatalog = true,
    )
}
