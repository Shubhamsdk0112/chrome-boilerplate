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

import org.json.JSONObject
import java.io.IOException

/**
 * YouTube Music's catalogue: official songs, albums with play counts, an
 * artist's biggest songs, and a radio of similar songs for any song.
 *
 * Asks the way the music.youtube.com page does, see [YouTubeApi]. Every call
 * throws [IOException] when YouTube cannot be reached or answers with an error.
 */
object MusicCatalog {

    private val api = YouTubeApi("music.youtube.com", "WEB_REMIX", "1")

    /** The page's "Songs" filter: no videos, albums or playlists in the results. */
    private const val SONGS_ONLY = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"

    suspend fun searchSongs(query: String): List<CatalogTrack> =
        CatalogParser.tracks(api.ask("search", JSONObject().put("query", query).put("params", SONGS_ONLY)))

    /** Songs that go with [videoId], the way the app's own radio picks them. The song itself is left out. */
    suspend fun radio(videoId: String): List<CatalogTrack> = CatalogParser.tracks(
        api.ask(
            "next",
            JSONObject()
                .put("videoId", videoId)
                .put("playlistId", "RDAMVM$videoId")
                .put("isAudioOnly", true)
                .put("enablePersistentPlaylistPanel", true)
                .put("tunerSettingValue", "AUTOMIX_SETTING_NORMAL"),
        ),
    ).filter { it.videoId != videoId }

    /** An album with play counts, every song pointing at the album's own audio. */
    suspend fun album(id: String): CatalogAlbum? {
        val album = CatalogParser.album(browse(id)) ?: return null
        val listId = album.audioPlaylistId
        if (listId == null || album.tracks.all { it.isAlbumAudio }) return album
        val audio = runCatching { playlist("VL$listId") }.getOrDefault(emptyList())
        return CatalogParser.withAudio(album, audio)
    }

    suspend fun artist(id: String): CatalogArtist? = CatalogParser.artist(browse(id))

    /** Songs of a playlist page; [id] starts with VL. An artist's full "Top songs" is one (up to 100). */
    suspend fun playlist(id: String): List<CatalogTrack> = CatalogParser.tracks(browse(id))

    /** What YouTube Music knows about one video, including whether it is album audio or a music video. */
    suspend fun describe(videoId: String): CatalogTrack? =
        CatalogParser.tracks(api.ask("next", JSONObject().put("videoId", videoId))).firstOrNull { it.videoId == videoId }

    private suspend fun browse(id: String) = api.ask("browse", JSONObject().put("browseId", id))
}
