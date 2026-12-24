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

import org.akanework.gramophone.extras.importer.BestSource
import org.akanework.gramophone.extras.importer.CatalogTrack
import kotlin.math.abs

/** Decides which songs a better copy exists for. No Android here, so all of it is tested. */
object UpgradePlan {

    enum class Reason {
        /** Smaller or duller than what YouTube gives. */
        WEAK,
        /** The sound of a music video rather than of the album. */
        MUSIC_VIDEO,
    }

    /** Formats whose tags and cover can be carried over to a new sound. */
    private val SWAPPABLE = setOf("m4a", "mp3")

    fun canSwap(path: String): Boolean = path.substringAfterLast('.', "").lowercase() in SWAPPABLE

    /**
     * Whether a song is worth looking up at all. [source] is what YouTube
     * Music says about the video the file was made from, or null when it did
     * not come from YouTube or that is not known.
     */
    fun reason(report: AudioReport, source: CatalogTrack?): Reason? = when {
        report.grade == AudioReport.Grade.LOSSLESS || report.grade == AudioReport.Grade.BETTER -> null
        report.grade == AudioReport.Grade.WEAK -> Reason.WEAK
        source != null && !source.isAlbumAudio -> Reason.MUSIC_VIDEO
        else -> null
    }

    /** What to look for: the tags in the library, helped by YouTube Music's names when it has them. */
    fun wanted(title: String, artist: String?, durationSec: Int, source: CatalogTrack?): BestSource.Video {
        val official = source?.takeIf { it.isMusicVideo }
        return BestSource.Video(
            title = official?.title ?: title,
            artist = official?.artistText?.ifBlank { null } ?: artist,
            rawTitle = title,
            channel = source?.artistText,
            durationSec = durationSec,
            isMusicVideo = official != null,
        )
    }

    /** Whether a downloaded copy may take the old one's place. When in doubt, no. */
    fun isBetter(old: AudioReport, new: AudioReport, reason: Reason, expectedSec: Int): Boolean {
        if (new.loudness == null || abs(new.durationSec - expectedSec) > 3) return false
        if (new.grade == AudioReport.Grade.WEAK) return false
        // The enum runs from best to worst.
        return if (reason == Reason.WEAK) new.grade < old.grade else new.grade <= old.grade
    }
}
