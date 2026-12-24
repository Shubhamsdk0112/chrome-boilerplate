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

import org.json.JSONArray
import org.json.JSONObject

/** An artist or album as the catalogue links it; [id] is null when it has no page. */
data class CatalogLink(val name: String, val id: String?)

/** One song in YouTube Music's catalogue. */
data class CatalogTrack(
    val videoId: String,
    val title: String,
    val artists: List<CatalogLink>,
    val album: CatalogLink?,
    val durationSec: Int,
    /** Times played on YouTube Music, when the page says so. */
    val plays: Long?,
    val coverUrl: String?,
    val kind: Kind,
    val year: String? = null,
) {
    enum class Kind {
        /** The label's own audio, the same file the streaming apps play. */
        ALBUM_AUDIO,
        /** A video put up by the artist or the label. */
        MUSIC_VIDEO,
        /** Somebody's upload, or something YouTube Music does not say. */
        OTHER,
    }

    val isAlbumAudio: Boolean get() = kind == Kind.ALBUM_AUDIO
    val isMusicVideo: Boolean get() = kind == Kind.MUSIC_VIDEO
    val artistText: String get() = artists.joinToString(", ") { it.name }
    val url: String get() = url(videoId)

    companion object {
        fun url(videoId: String): String = "https://www.youtube.com/watch?v=$videoId"
    }
}

data class CatalogAlbum(
    val title: String,
    val artists: List<CatalogLink>,
    val year: String?,
    val coverUrl: String?,
    val tracks: List<CatalogTrack>,
    /** Playlist holding the album's own audio; the page itself lists music videos for some songs. */
    val audioPlaylistId: String?,
)

/** An artist's page: their five biggest songs, and where the full list is. */
data class CatalogArtist(
    val name: String,
    val topSongs: List<CatalogTrack>,
    val topSongsPlaylistId: String?,
    val similar: List<CatalogLink>,
)

/**
 * Reads the replies of YouTube Music's own web page API.
 *
 * Pure text in, data out, so it is tested against saved replies. The replies
 * are deeply nested page descriptions that get rearranged now and then, so
 * nothing here depends on where a song sits: rows are found by their type
 * wherever they are, and the parts of a row are told apart by what they link
 * to and what they look like, not by position.
 */
object CatalogParser {

    private const val ROW = "musicResponsiveListItemRenderer"
    private const val QUEUE_ROW = "playlistPanelVideoRenderer"
    private const val QUEUE_PAIR = "playlistPanelVideoWrapperRenderer"

    private val DURATION = Regex("""\d{1,2}(:\d{2}){1,2}""")
    private val YEAR = Regex("""(19|20)\d{2}""")
    private val COUNT = Regex("""([\d.,]+)\s*([KMB]?)\s*(?:plays?|views?)""", RegexOption.IGNORE_CASE)
    private val COVER_SIZE = Regex("""=w\d+-h\d+""")
    private val SEPARATORS = setOf("•", "&", ",", "·", "and")
    private val KINDS = setOf("song", "video", "episode", "single", "ep", "album")

    /** Every playable song in a reply, in page order. */
    fun tracks(root: JSONObject): List<CatalogTrack> {
        val out = ArrayList<CatalogTrack>()
        walk(root) { key, value ->
            when (key) {
                ROW -> { row(value)?.let(out::add); true }
                QUEUE_ROW -> { queueRow(value)?.let(out::add); true }
                // A song offered both as video and as audio: take the audio.
                QUEUE_PAIR -> {
                    val pair = ArrayList<CatalogTrack>()
                    walk(value) { k, v -> if (k == QUEUE_ROW) { queueRow(v)?.let(pair::add); true } else false }
                    (pair.firstOrNull { it.isAlbumAudio } ?: pair.firstOrNull())?.let(out::add)
                    true
                }
                else -> false
            }
        }
        return out.distinctBy { it.videoId }
    }

    fun album(root: JSONObject): CatalogAlbum? {
        val header = first(root, "musicResponsiveHeaderRenderer", "musicDetailHeaderRenderer") ?: return null
        val title = text(header.optJSONObject("title")).ifBlank { return null }
        val by = Details().apply { read(header.optJSONObject("straplineTextOne")?.optJSONArray("runs")) }
        val year = header.optJSONObject("subtitle")?.optJSONArray("runs").objects()
            .firstNotNullOfOrNull { it.optString("text").trim().takeIf(YEAR::matches) }
        val cover = cover(header)
        val tracks = tracks(root).map {
            it.copy(
                artists = it.artists.ifEmpty { by.artists },
                album = it.album ?: CatalogLink(title, null),
                coverUrl = it.coverUrl ?: cover,
                year = it.year ?: year,
            )
        }
        return CatalogAlbum(title, by.artists, year, cover, tracks, audioPlaylist(root))
    }

    /**
     * An album page shows the music video's id for songs that have one. The
     * album's audio playlist lists the same songs in the same order with the
     * audio ids; this puts those ids on the page's rows, which are the ones
     * with play counts.
     */
    fun withAudio(album: CatalogAlbum, audio: List<CatalogTrack>): CatalogAlbum {
        if (audio.isEmpty()) return album
        val inOrder = audio.size == album.tracks.size
        val byTitle = audio.associateBy { it.title.lowercase() }
        return album.copy(tracks = album.tracks.mapIndexed { i, t ->
            val match = (if (inOrder) audio[i].takeIf { it.durationSec == t.durationSec || sameStart(it.title, t.title) } else null)
                ?: byTitle[t.title.lowercase()]
                ?: return@mapIndexed t
            t.copy(videoId = match.videoId, kind = match.kind, durationSec = match.durationSec.takeIf { it > 0 } ?: t.durationSec)
        })
    }

    fun artist(root: JSONObject): CatalogArtist? {
        val header = first(root, "musicImmersiveHeaderRenderer", "musicVisualHeaderRenderer", "musicHeaderRenderer")
            ?: return null
        val name = text(header.optJSONObject("title")).ifBlank { return null }
        val shelf = first(root, "musicShelfRenderer")
        val listId = shelf?.optJSONObject("title")?.optJSONArray("runs").objects()
            .firstNotNullOfOrNull { browseId(it)?.takeIf { id -> id.startsWith("VL") } }
        val similar = ArrayList<CatalogLink>()
        walk(root) { key, value ->
            if (key == "musicTwoRowItemRenderer") {
                val id = browseId(value)
                if (id != null && pageType(value) == "MUSIC_PAGE_TYPE_ARTIST") {
                    text(value.optJSONObject("title")).takeIf { it.isNotBlank() }?.let { similar += CatalogLink(it, id) }
                }
                true
            } else false
        }
        return CatalogArtist(
            name = name,
            topSongs = shelf?.let(::tracks).orEmpty(),
            topSongsPlaylistId = listId,
            similar = similar.distinct(),
        )
    }

    /** "1.9B plays" → 1 900 000 000; null when [s] is not a play count. */
    fun playCount(s: String): Long? {
        val m = COUNT.matchEntire(s.trim()) ?: return null
        val scale = when (m.groupValues[2].uppercase()) { "K" -> 1e3; "M" -> 1e6; "B" -> 1e9; else -> 1.0 }
        val number = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        return (number * scale).toLong()
    }

    /** "4:29" → 269, "1:02:03" → 3723, anything else → 0. */
    fun seconds(s: String): Int {
        val t = s.trim()
        if (!DURATION.matches(t)) return 0
        return t.split(':').fold(0) { sum, part -> sum * 60 + part.toInt() }
    }

    /** The same picture at [px] pixels a side; YouTube resizes these on request. */
    fun coverAt(url: String?, px: Int): String? = url?.replace(COVER_SIZE, "=w$px-h$px")

    // ------------------------------------------------------------------
    // Rows
    // ------------------------------------------------------------------

    private fun row(o: JSONObject): CatalogTrack? {
        val columns = o.optJSONArray("flexColumns").objects().map { columnRuns(it, "musicResponsiveListItemFlexColumnRenderer") }
        val head = columns.firstOrNull() ?: return null
        val title = text(head).ifBlank { return null }
        val watch = head.objects().firstNotNullOfOrNull(::watchEndpoint)
        val id = o.optJSONObject("playlistItemData")?.optString("videoId").orEmpty()
            .ifBlank { watch?.optString("videoId").orEmpty() }
            .ifBlank { return null } // greyed out: not available here
        val details = Details()
        columns.drop(1).forEach(details::read)
        o.optJSONArray("fixedColumns").objects()
            .forEach { details.read(columnRuns(it, "musicResponsiveListItemFixedColumnRenderer")) }
        return details.track(id, title, cover(o), watch)
    }

    private fun queueRow(o: JSONObject): CatalogTrack? {
        val title = text(o.optJSONObject("title")).ifBlank { return null }
        val id = o.optString("videoId").ifBlank { return null }
        val details = Details()
        details.read((o.optJSONObject("longBylineText") ?: o.optJSONObject("shortBylineText"))?.optJSONArray("runs"))
        details.seconds = seconds(text(o.optJSONObject("lengthText"))).takeIf { it > 0 } ?: details.seconds
        return details.track(id, title, cover(o), watchEndpoint(o))
    }

    /** The parts of a row besides its title, collected column by column. */
    private class Details {
        val artists = ArrayList<CatalogLink>()
        var album: CatalogLink? = null
        var seconds = 0
        var plays: Long? = null
        var year: String? = null

        /**
         * Runs read like [Arijit Singh][ & ][Pritam][ • ][Brahmastra][ • ][4:29].
         * A link says what it is. Plain text is judged by its shape, and before
         * the first bullet it is an artist without a page.
         */
        fun read(runs: JSONArray?) {
            var beforeBullet = true
            for (run in runs.objects()) {
                val text = run.optString("text").trim()
                if (text == "•") { beforeBullet = false; continue }
                if (text.isEmpty() || text.lowercase() in SEPARATORS) continue
                val id = browseId(run)
                val type = pageType(run)
                when {
                    id != null && (type == "MUSIC_PAGE_TYPE_ARTIST" || id.startsWith("UC")) -> artists += CatalogLink(text, id)
                    id != null && (type == "MUSIC_PAGE_TYPE_ALBUM" || id.startsWith("MPRE")) -> album = CatalogLink(text, id)
                    DURATION.matches(text) -> seconds = seconds(text)
                    COUNT.matches(text) -> plays = playCount(text)
                    YEAR.matches(text) -> year = text
                    beforeBullet && artists.isEmpty() && text.lowercase() !in KINDS -> artists += CatalogLink(text, null)
                }
            }
        }

        fun track(id: String, title: String, cover: String?, watch: JSONObject?) = CatalogTrack(
            videoId = id,
            title = title,
            artists = artists.distinct(),
            album = album,
            durationSec = seconds,
            plays = plays,
            coverUrl = cover,
            kind = when (
                watch?.optJSONObject("watchEndpointMusicSupportedConfigs")
                    ?.optJSONObject("watchEndpointMusicConfig")?.optString("musicVideoType")
            ) {
                "MUSIC_VIDEO_TYPE_ATV" -> CatalogTrack.Kind.ALBUM_AUDIO
                "MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_OFFICIAL_SOURCE_MUSIC" -> CatalogTrack.Kind.MUSIC_VIDEO
                else -> CatalogTrack.Kind.OTHER
            },
            year = year,
        )
    }

    // ------------------------------------------------------------------
    // JSON helpers
    // ------------------------------------------------------------------

    /** Visits every object under [node] with its key; a visitor returning true is done with it. */
    private fun walk(node: Any?, visit: (String, JSONObject) -> Boolean) {
        when (node) {
            is JSONObject -> node.keys().forEach { key ->
                val child = node.opt(key)
                if (child !is JSONObject || !visit(key, child)) walk(child, visit)
            }
            is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i), visit)
        }
    }

    private fun first(root: JSONObject, vararg keys: String): JSONObject? {
        var found: JSONObject? = null
        walk(root) { key, value ->
            if (found == null && key in keys) found = value
            found != null
        }
        return found
    }

    private fun audioPlaylist(node: Any?): String? = when (node) {
        is JSONObject -> node.keys().asSequence().firstNotNullOfOrNull { key ->
            val child = node.opt(key)
            if (key == "playlistId" && child is String && child.startsWith("OLAK5uy_")) child else audioPlaylist(child)
        }
        is JSONArray -> (0 until node.length()).firstNotNullOfOrNull { audioPlaylist(node.opt(it)) }
        else -> null
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private fun columnRuns(column: JSONObject, renderer: String): JSONArray? =
        column.optJSONObject(renderer)?.optJSONObject("text")?.optJSONArray("runs")

    private fun text(runs: JSONArray?): String = runs.objects().joinToString("") { it.optString("text") }.trim()

    private fun text(o: JSONObject?): String = text(o?.optJSONArray("runs"))

    private fun browse(o: JSONObject): JSONObject? =
        o.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")

    private fun browseId(o: JSONObject): String? = browse(o)?.optString("browseId")?.takeIf { it.isNotBlank() }

    private fun pageType(o: JSONObject): String? = browse(o)
        ?.optJSONObject("browseEndpointContextSupportedConfigs")
        ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType")

    private fun watchEndpoint(o: JSONObject): JSONObject? =
        o.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")

    /** The largest picture listed for this row, asked for at a size worth showing. */
    private fun cover(o: JSONObject): String? {
        val holder = o.optJSONObject("thumbnail") ?: return null
        val list = holder.optJSONArray("thumbnails")
            ?: holder.optJSONObject("musicThumbnailRenderer")?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        return coverAt(list.objects().lastOrNull()?.optString("url")?.takeIf { it.isNotBlank() }, 544)
    }

    private fun sameStart(a: String, b: String): Boolean {
        val x = a.lowercase(); val y = b.lowercase()
        return x.startsWith(y) || y.startsWith(x)
    }
}
