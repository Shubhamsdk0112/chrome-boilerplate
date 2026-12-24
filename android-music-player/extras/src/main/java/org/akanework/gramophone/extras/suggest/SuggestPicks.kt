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

package org.akanework.gramophone.extras.suggest

import org.akanework.gramophone.extras.importer.BestSource
import org.akanework.gramophone.extras.importer.CatalogLink
import org.akanework.gramophone.extras.importer.CatalogTrack
import org.json.JSONArray
import org.json.JSONObject

/** Tells whether a song from YouTube Music is already in the library. [T] is whatever stands for a library song. */
class Owned<T : Any>(songs: List<T>, title: (T) -> String, artist: (T) -> String?) {

    private val byTitle: Map<String, List<Pair<Set<String>, T>>> =
        songs.groupBy({ BestSource.titleKey(title(it)) }, { BestSource.artistKeys(artist(it)) to it })

    /** Same song, same people. A library song without an artist counts by its name alone. */
    fun find(track: CatalogTrack): T? {
        val theirs = BestSource.artistKeys(track.artistText)
        return byTitle[BestSource.titleKey(track.title)]
            ?.firstOrNull { (artists, _) -> artists.isEmpty() || artists.any { it in theirs } }?.second
    }
}

/** The choosing behind suggestions. No Android here, so all of it is tested. */
object SuggestPicks {

    /** Every version of a song once, the one YouTube Music lists first. */
    fun distinct(tracks: List<CatalogTrack>): List<CatalogTrack> =
        tracks.distinctBy { BestSource.titleKey(it.title) to BestSource.artistKeys(it.artistText).firstOrNull() }
            .distinctBy { it.videoId }

    /** Most heard first. Songs without a count keep their order at the end. */
    fun byPlays(tracks: List<CatalogTrack>): List<CatalogTrack> = tracks.sortedByDescending { it.plays ?: -1 }

    /** One from each list in turn, so no single song decides the whole mix. */
    fun mix(lists: List<List<CatalogTrack>>, limit: Int, skip: (CatalogTrack) -> Boolean): List<CatalogTrack> {
        val rows = (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }
        return distinct(rows.filterNot(skip)).take(limit)
    }

    /**
     * Up to [count] songs to start from, by different artists. [favourites]
     * is most played first; [day] moves the choice along so it is not the
     * same three every day.
     */
    fun <T> seeds(favourites: List<T>, day: Long, count: Int, artist: (T) -> String?): List<T> {
        val pool = favourites.take(POOL).distinctBy { BestSource.artistKeys(artist(it)).firstOrNull() ?: it }
        if (pool.size <= count) return pool
        val start = Math.floorMod(day * count, pool.size.toLong()).toInt()
        return List(count) { pool[(start + it) % pool.size] }
    }

    private const val POOL = 15

    fun toJson(tracks: List<CatalogTrack>): JSONArray = JSONArray().apply {
        tracks.forEach { t ->
            put(JSONObject().apply {
                put("id", t.videoId); put("title", t.title); put("sec", t.durationSec); put("kind", t.kind.name)
                put("artists", JSONArray().apply { t.artists.forEach { put(link(it)) } })
                t.album?.let { put("album", link(it)) }
                t.plays?.let { put("plays", it) }
                t.coverUrl?.let { put("cover", it) }
                t.year?.let { put("year", it) }
            })
        }
    }

    fun fromJson(list: JSONArray): List<CatalogTrack> = (0 until list.length()).mapNotNull { list.optJSONObject(it) }.map { o ->
        val artists = o.optJSONArray("artists") ?: JSONArray()
        CatalogTrack(
            videoId = o.getString("id"), title = o.getString("title"),
            artists = (0 until artists.length()).map { link(artists.getJSONObject(it)) },
            album = o.optJSONObject("album")?.let(::link),
            durationSec = o.optInt("sec"),
            plays = if (o.has("plays")) o.getLong("plays") else null,
            coverUrl = o.optString("cover").takeIf { it.isNotEmpty() },
            kind = CatalogTrack.Kind.entries.firstOrNull { it.name == o.optString("kind") } ?: CatalogTrack.Kind.OTHER,
            year = o.optString("year").takeIf { it.isNotEmpty() },
        )
    }

    private fun link(l: CatalogLink) = JSONObject().put("name", l.name).apply { l.id?.let { put("id", it) } }
    private fun link(o: JSONObject) = CatalogLink(o.optString("name"), o.optString("id").takeIf { it.isNotEmpty() })
}
