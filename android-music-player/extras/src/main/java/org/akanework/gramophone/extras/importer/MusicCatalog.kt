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

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * YouTube Music's catalogue: official songs, albums with play counts, an
 * artist's biggest songs, and a radio of similar songs for any song.
 *
 * Talks to the same address the music.youtube.com page uses. No key, no
 * account, no cookies, and about a second per call, where starting yt-dlp
 * for the same question takes several. Every call throws [IOException] when
 * YouTube cannot be reached or answers with an error.
 */
object MusicCatalog {

    private const val API = "https://music.youtube.com/youtubei/v1/"
    private const val TIMEOUT_MS = 15_000
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:133.0) Gecko/20100101 Firefox/133.0"

    /** The page's "Songs" filter: no videos, albums or playlists in the results. */
    private const val SONGS_ONLY = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"

    suspend fun searchSongs(query: String): List<CatalogTrack> =
        CatalogParser.tracks(call("search", JSONObject().put("query", query).put("params", SONGS_ONLY)))

    /** Songs that go with [videoId], the way the app's own radio picks them. The song itself is left out. */
    suspend fun radio(videoId: String): List<CatalogTrack> = CatalogParser.tracks(
        call(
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
        CatalogParser.tracks(call("next", JSONObject().put("videoId", videoId))).firstOrNull { it.videoId == videoId }

    private suspend fun browse(id: String) = call("browse", JSONObject().put("browseId", id))

    private suspend fun call(endpoint: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        body.put("context", JSONObject().put("client", client()))
        val connection = URI("$API$endpoint?prettyPrint=false").toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("User-Agent", UA)
            connection.setRequestProperty("Origin", "https://music.youtube.com")
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = connection.responseCode
            if (code != 200) throw IOException("YouTube Music answered $code")
            JSONObject(connection.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8))
        } catch (e: org.json.JSONException) {
            throw IOException("YouTube Music sent something unreadable", e)
        } finally {
            connection.disconnect()
        }
    }

    /**
     * English on purpose: play counts are read from the page's text. The
     * country is the phone's, so songs not released there do not show up.
     * The web page's version is just a date; yesterday's is always accepted.
     */
    private fun client(): JSONObject {
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(System.currentTimeMillis() - 24 * 3600_000L))
        return JSONObject()
            .put("clientName", "WEB_REMIX")
            .put("clientVersion", "1.$day.01.00")
            .put("hl", "en")
            .put("gl", Locale.getDefault().country.takeIf { it.length == 2 } ?: "US")
    }
}
