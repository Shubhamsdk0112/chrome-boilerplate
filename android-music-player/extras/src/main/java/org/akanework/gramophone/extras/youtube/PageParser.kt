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

import org.akanework.gramophone.extras.importer.CatalogParser
import org.akanework.gramophone.extras.importer.first
import org.akanework.gramophone.extras.importer.objects
import org.akanework.gramophone.extras.importer.walk
import org.akanework.gramophone.extras.podcast.Chapter
import org.akanework.gramophone.extras.podcast.Chapters
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** A video or a playlist as YouTube lists it: in a search, in a playlist, on a channel. */
data class YouTubeItem(
    val id: String,
    val title: String,
    val isPlaylist: Boolean = false,
    val channel: String? = null,
    val verified: Boolean = false,
    /** Videos in a playlist. */
    val parts: Int = 0,
    val durationSec: Int = 0,
    /** Null when the list does not say, which is so for playlists in a search. */
    val views: Long? = null,
    /** "2 years ago". */
    val age: String? = null,
    val imageUrl: String? = null,
) {
    val url: String get() = if (isPlaylist) "https://www.youtube.com/playlist?list=$id" else videoUrl(id)

    companion object {
        fun videoUrl(id: String) = "https://www.youtube.com/watch?v=$id"
    }
}

/** A page of a longer list; [more] asks for the next one. */
data class ItemPage(val items: List<YouTubeItem>, val more: String?)

/** What the page of one video says about it. */
data class VideoPage(
    val id: String,
    val title: String,
    val channel: String?,
    val channelId: String?,
    /** "48.7K subscribers". */
    val subscribers: String?,
    val views: Long?,
    val likes: Long?,
    val comments: Long?,
    val publishedAt: Long,
    val age: String?,
    val description: String,
    val chapters: List<Chapter>,
    /** Asks for the comments, which YouTube keeps apart. */
    val commentsToken: String?,
)

data class PlaylistPage(
    val id: String,
    val title: String,
    val channel: String?,
    val description: String,
    val views: Long?,
    val count: Int,
    val parts: ItemPage,
)

data class ChannelPage(val title: String?, val avatarUrl: String?, val videos: ItemPage)

data class YouTubeComment(val text: String, val author: String, val age: String?, val likes: Long)

/**
 * Reads the replies of YouTube's own web page API.
 *
 * Text in, data out, tested against saved replies. Like [CatalogParser] it
 * looks for things by what they are, not by where they sit, because the pages
 * get rearranged now and then; both shapes YouTube uses for a list entry (the
 * "renderer" and the newer "lockup") are understood.
 */
object PageParser {

    private val PARTS = Regex("""([\d,.]+)\s*(?:videos?|episodes?|lessons?)""", RegexOption.IGNORE_CASE)
    private val COUNT = Regex("""([\d,.]+)\s*([KMB]?)""", RegexOption.IGNORE_CASE)
    private val LIKED_BY = Regex("""([\d,]+) other""")
    private val DATE = Regex("""[A-Z][a-z]{2} \d{1,2}, \d{4}""")
    private val GONE = setOf("[Private video]", "[Deleted video]")

    /** Every video and playlist in a reply, in page order, and how to get the next ones. */
    fun items(root: JSONObject): ItemPage {
        val out = ArrayList<YouTubeItem>()
        var more: String? = null
        walk(root) { key, value ->
            when (key) {
                "adSlotRenderer" -> true
                "videoRenderer", "playlistVideoRenderer" -> { renderer(value)?.let(out::add); true }
                "lockupViewModel" -> { lockup(value)?.let(out::add); true }
                "continuationItemRenderer", "continuationItemViewModel" -> { more = token(value) ?: more; true }
                else -> false
            }
        }
        return ItemPage(out.distinctBy { it.id }, more)
    }

    /** Null when the video is private or gone. */
    fun video(id: String, root: JSONObject): VideoPage? {
        val main = first(root, "videoPrimaryInfoRenderer") ?: return null
        val side = first(root, "videoSecondaryInfoRenderer")
        val owner = side?.let { first(it, "videoOwnerRenderer") }
        val description = side?.optJSONObject("attributedDescription")?.optString("content").orEmpty()
        return VideoPage(
            id = id,
            title = text(main.optJSONObject("title")).ifBlank { return null },
            channel = text(owner?.optJSONObject("title")).ifBlank { null },
            channelId = owner?.let { first(it, "browseEndpoint") }?.optString("browseId")?.takeIf { it.startsWith("UC") },
            subscribers = text(owner?.optJSONObject("subscriberCountText")).ifBlank { null },
            views = first(main, "videoViewCountRenderer")?.optJSONObject("viewCount")?.let { CatalogParser.playCount(text(it)) },
            likes = likes(main),
            comments = commentCount(root),
            publishedAt = date(text(main.optJSONObject("dateText"))),
            age = text(main.optJSONObject("relativeDateText")).ifBlank { null },
            description = description,
            chapters = chapters(root).ifEmpty { Chapters.fromDescription(description) },
            commentsToken = commentsToken(root),
        )
    }

    /** Null when there is no such playlist, or it is private. */
    fun playlist(id: String, root: JSONObject): PlaylistPage? {
        val about = first(root, "playlistMetadataRenderer")
        val header = first(root, "pageHeaderRenderer", "playlistHeaderRenderer")
        val title = about?.optString("title").orEmpty().ifBlank { header?.optString("pageTitle").orEmpty() }.ifBlank { return null }
        val lines = header?.let(::texts).orEmpty()
        val parts = items(root)
        return PlaylistPage(
            id = id,
            title = title,
            channel = lines.firstOrNull { it.startsWith("by ") }?.removePrefix("by ")?.trim()
                ?: parts.items.firstNotNullOfOrNull { it.channel },
            description = about?.optString("description").orEmpty(),
            views = lines.firstNotNullOfOrNull(CatalogParser::playCount),
            count = lines.firstNotNullOfOrNull(::partCount) ?: parts.items.size,
            parts = parts,
        )
    }

    fun channel(root: JSONObject): ChannelPage {
        val about = first(root, "channelMetadataRenderer")
        return ChannelPage(
            title = about?.optString("title")?.ifBlank { null },
            avatarUrl = about?.optJSONObject("avatar")?.optJSONArray("thumbnails").objects().lastOrNull()?.optString("url")?.ifBlank { null },
            videos = items(root),
        )
    }

    /** Top-level comments, in YouTube's order. */
    fun comments(root: JSONObject): List<YouTubeComment> {
        val out = ArrayList<YouTubeComment>()
        walk(root) { key, value ->
            if (key != "commentEntityPayload") return@walk false
            val body = value.optJSONObject("properties")
            val text = body?.optJSONObject("content")?.optString("content").orEmpty().trim()
            if (text.isNotEmpty() && body?.optInt("replyLevel") == 0) {
                out += YouTubeComment(
                    text = text,
                    author = value.optJSONObject("author")?.optString("displayName").orEmpty(),
                    age = body.optString("publishedTime").ifBlank { null },
                    likes = count(value.optJSONObject("toolbar")?.optString("likeCountNotliked").orEmpty()) ?: 0,
                )
            }
            true
        }
        return out
    }

    /** "44K" → 44 000, "1,234" → 1234, anything else → null. */
    fun count(s: String): Long? =
        s.trim().takeIf(COUNT::matches)?.let { CatalogParser.playCount("$it views") }

    // ------------------------------------------------------------------

    private fun renderer(o: JSONObject): YouTubeItem? {
        val id = o.optString("videoId").ifBlank { return null }
        val title = text(o.optJSONObject("title")).ifBlank { return null }
        // No length: a live stream, or a video that is not there any more.
        val seconds = CatalogParser.seconds(text(o.optJSONObject("lengthText"))).takeIf { it > 0 } ?: return null
        val info = o.optJSONObject("videoInfo")?.optJSONArray("runs").objects().map { it.optString("text").trim() }
        return YouTubeItem(
            id = id,
            title = title,
            channel = text(o.optJSONObject("ownerText") ?: o.optJSONObject("shortBylineText")).ifBlank { null },
            verified = o.optJSONArray("ownerBadges").objects()
                .any { it.optJSONObject("metadataBadgeRenderer")?.optString("style").orEmpty().contains("VERIFIED") },
            durationSec = seconds,
            views = CatalogParser.playCount(text(o.optJSONObject("viewCountText"))) ?: info.firstNotNullOfOrNull(CatalogParser::playCount),
            age = text(o.optJSONObject("publishedTimeText")).ifBlank { null } ?: info.firstOrNull { it.endsWith(" ago") },
            imageUrl = largest(o.optJSONObject("thumbnail")?.optJSONArray("thumbnails").objects()),
        )
    }

    private fun lockup(o: JSONObject): YouTubeItem? {
        val id = o.optString("contentId").ifBlank { return null }
        val type = o.optString("contentType")
        val isPlaylist = type.endsWith("_PLAYLIST") || type.endsWith("_PODCAST")
        if (!isPlaylist && !type.endsWith("_VIDEO")) return null
        val about = o.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel") ?: return null
        val title = about.optJSONObject("title")?.optString("content").orEmpty().trim()
        if (title.isEmpty() || title in GONE) return null
        val badges = ArrayList<String>()
        walk(o.optJSONObject("contentImage")) { key, value ->
            if (key == "thumbnailBadgeViewModel") { badges += value.optString("text"); true } else false
        }
        val seconds = badges.firstNotNullOfOrNull { b -> CatalogParser.seconds(b).takeIf { it > 0 } } ?: 0
        if (!isPlaylist && seconds == 0) return null // live
        val rows = first(about, "contentMetadataViewModel")?.optJSONArray("metadataRows").objects()
            .map { it.optJSONArray("metadataParts").objects() }
        val lines = rows.flatten().map(::partText)
        // The channel is the first thing said, unless the page is the channel's own and leaves it out.
        val by = rows.firstOrNull()?.firstOrNull()
            ?.takeIf { p -> partText(p).let { CatalogParser.playCount(it) == null && !it.endsWith(" ago") && it != "Playlist" } }
        return YouTubeItem(
            id = id,
            title = title,
            isPlaylist = isPlaylist,
            channel = by?.let(::partText)?.ifBlank { null },
            verified = by?.optJSONObject("icon")?.optString("accessibilityLabel") == "Verified",
            parts = badges.firstNotNullOfOrNull(::partCount) ?: 0,
            durationSec = seconds,
            views = lines.firstNotNullOfOrNull(CatalogParser::playCount),
            age = lines.firstOrNull { it.endsWith(" ago") },
            imageUrl = largest(o.optJSONObject("contentImage")?.let { first(it, "image") }?.optJSONArray("sources").objects()),
        )
    }

    private fun partText(part: JSONObject): String = part.optJSONObject("text")?.optString("content").orEmpty().trim()

    private fun partCount(s: String): Int? =
        PARTS.matchEntire(s.trim())?.groupValues?.get(1)?.filter(Char::isDigit)?.toIntOrNull()

    /** Said in full only to screen readers: "along with 44,498 other people". The button itself says "44K". */
    private fun likes(main: JSONObject): Long? {
        var likes: Long? = null
        walk(first(main, "likeButtonViewModel")) { key, value ->
            if (key == "buttonViewModel" && value.optString("iconName") == "LIKE") {
                likes = likes ?: LIKED_BY.find(value.optString("accessibilityText"))?.groupValues?.get(1)?.let(::count)
                    ?: count(value.optString("title"))
                true
            } else false
        }
        return likes
    }

    private fun commentCount(root: JSONObject): Long? {
        var count: Long? = null
        walk(root) { key, value ->
            if (key != "engagementPanelTitleHeaderRenderer") return@walk false
            if (text(value.optJSONObject("title")) == "Comments") count = count ?: count(text(value.optJSONObject("contextualInfo")))
            true
        }
        return count
    }

    private fun commentsToken(root: JSONObject): String? {
        var token: String? = null
        walk(root) { key, value ->
            if (key != "itemSectionRenderer" || value.optString("sectionIdentifier") != "comment-item-section") return@walk false
            token = token ?: token(value)
            true
        }
        return token
    }

    /** Chapters as YouTube marks them on the video itself. */
    private fun chapters(root: JSONObject): List<Chapter> {
        val marks = ArrayList<Pair<Long, String>>()
        walk(root) { key, value ->
            if (key != "macroMarkersListItemRenderer") return@walk false
            val at = text(value.optJSONObject("timeDescription"))
            val title = text(value.optJSONObject("title"))
            if (title.isNotEmpty() && at.isNotEmpty()) marks += CatalogParser.seconds(at) * 1000L to title
            true
        }
        return Chapters.of(marks.distinctBy { it.first }.sortedBy { it.first })
    }

    private fun token(o: JSONObject): String? {
        var token: String? = null
        walk(o) { key, value ->
            val found = if (key == "continuationCommand") value.optString("token") else ""
            if (found.isNotEmpty()) token = token ?: found
            found.isNotEmpty()
        }
        return token
    }

    private fun largest(pictures: List<JSONObject>): String? =
        pictures.maxByOrNull { it.optInt("width") }?.optString("url")?.takeIf { it.startsWith("http") }

    private fun date(s: String): Long = DATE.find(s)?.value?.let {
        runCatching {
            SimpleDateFormat("MMM d, yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(it)?.time
        }.getOrNull()
    } ?: 0L

    private fun text(o: JSONObject?): String = when {
        o == null -> ""
        o.has("simpleText") -> o.optString("simpleText").trim()
        else -> o.optJSONArray("runs").objects().joinToString("") { it.optString("text") }.trim()
    }

    /** Every piece of text in a page's header. */
    private fun texts(header: JSONObject): List<String> {
        val out = ArrayList<String>()
        walk(header) { _, value ->
            ((value.opt("content") as? String) ?: text(value)).trim().takeIf { it.isNotEmpty() }?.let(out::add)
            false
        }
        return out
    }
}
