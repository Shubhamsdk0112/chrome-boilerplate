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

package org.akanework.gramophone.extras.youtube

import org.akanework.gramophone.extras.importer.YouTubeApi
import org.json.JSONObject
import java.io.IOException
import java.util.Collections

/**
 * What youtube.com shows about videos and playlists: how often watched, how
 * well liked, what people say. Asked the way the page itself asks, see
 * [YouTubeApi]. Every call throws [IOException] when YouTube cannot be reached
 * or answers with an error.
 */
object YouTubePages {

    private val api = YouTubeApi("www.youtube.com", "WEB", "2")

    /** The page's own search filters. */
    enum class Find(internal val filter: String) {
        /** Videos over 20 minutes, best match first. */
        LONG("EgQQARgC"),
        /** The same, most watched first. */
        MOST_WATCHED("CAMSBBABGAI%3D"),
        PLAYLISTS("EgIQAw%3D%3D"),
    }

    /** A channel's "Videos" tab. */
    private const val VIDEOS_TAB = "EgZ2aWRlb3PyBgQKAjoA"

    /** Going back and forth between a list and its entries should not ask again. */
    private const val KEEP_MS = 10 * 60_000L
    private const val KEEP_PAGES = 60
    private class Kept(val page: Any?, val at: Long)
    private val kept: MutableMap<String, Kept> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Kept>(KEEP_PAGES, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Kept>?) = size > KEEP_PAGES
        },
    )

    @Suppress("UNCHECKED_CAST")
    private inline fun <T> once(key: String, ask: () -> T): T {
        kept[key]?.takeIf { System.currentTimeMillis() - it.at < KEEP_MS }?.let { return it.page as T }
        return ask().also { kept[key] = Kept(it, System.currentTimeMillis()) }
    }

    suspend fun search(query: String, find: Find): ItemPage = once("search:${find.name}:${query.trim().lowercase()}") {
        PageParser.items(api.ask("search", JSONObject().put("query", query.trim()).put("params", find.filter)))
    }

    /** The next results; [token] is [ItemPage.more] of the ones before. */
    suspend fun searchMore(token: String): ItemPage = PageParser.items(api.ask("search", JSONObject().put("continuation", token)))

    /**
     * One video in the shape a list has it, with its length, which its own
     * page does not tell. Null when the search does not turn it up.
     */
    suspend fun find(videoId: String): YouTubeItem? = once("find:$videoId") {
        PageParser.items(api.ask("search", JSONObject().put("query", videoId))).items.firstOrNull { it.id == videoId }
    }

    /** Null when the video is private or gone. */
    suspend fun video(id: String): VideoPage? = once("video:$id") {
        PageParser.video(id, api.ask("next", JSONObject().put("videoId", id)))
    }

    /** The top comments, about twenty. */
    suspend fun comments(page: VideoPage): List<YouTubeComment> {
        val token = page.commentsToken ?: return emptyList()
        return once("comments:${page.id}") { PageParser.comments(api.ask("next", JSONObject().put("continuation", token))) }
    }

    /** With its first hundred parts. Null when it is private or gone. */
    suspend fun playlist(id: String): PlaylistPage? = once("playlist:$id") {
        PageParser.playlist(id, api.ask("browse", JSONObject().put("browseId", "VL$id")))
    }

    suspend fun playlistMore(token: String): ItemPage = PageParser.items(api.ask("browse", JSONObject().put("continuation", token)))

    /** The parts of [page] and all that follow, up to [limit]. */
    suspend fun allParts(page: PlaylistPage, limit: Int): List<YouTubeItem> = once("parts:$limit:${page.id}") {
        val parts = page.parts.items.toMutableList()
        var more = page.parts.more
        while (more != null && parts.size < limit) {
            val next = playlistMore(more)
            if (next.items.isEmpty()) break
            parts += next.items
            more = next.more
        }
        parts.distinctBy { it.id }.take(limit)
    }

    /** A channel's picture and its latest thirty videos. */
    suspend fun channel(id: String): ChannelPage =
        PageParser.channel(api.ask("browse", JSONObject().put("browseId", id).put("params", VIDEOS_TAB)))
}
