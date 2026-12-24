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

package org.akanework.gramophone.extras.podcast

import org.akanework.gramophone.extras.youtube.PlaylistPage
import org.akanework.gramophone.extras.youtube.VideoPage
import org.akanework.gramophone.extras.youtube.YouTubeItem

/**
 * Audiobooks and storybooks from YouTube.
 *
 * A book is a [Podcast] with its parts as episodes, so the player, the place
 * in each part, downloads and the backup work for it as they are. What is
 * different: the parts stay in the order of the story and play one after the
 * other, there are never new ones, and Podcasts does not list it.
 */
object Audiobooks {

    const val FEED_PREFIX = "yt:book:"

    /** Even long series have fewer parts; what has more is somebody's collection. */
    const val MAX_PARTS = 500

    private const val MAX_ABOUT = 3_000
    private val BOOK = Regex("""audio\s?-?books?|story\s?books?|ऑडियो\s?बुक""", RegexOption.IGNORE_CASE)
    private val STORY = Regex("""\b(?:books?|stor(?:y|ies)|novels?|tales?|kaha?ani(?:ya|yan)?)\b|कहानी""", RegexOption.IGNORE_CASE)

    /** For somebody who does not know yet what to listen to: what the chip says, and what it searches for. */
    val TOPICS = listOf(
        "Fantasy" to "fantasy audiobook full",
        "Thriller" to "thriller audiobook full",
        "Sherlock Holmes" to "sherlock holmes audiobook",
        "Science fiction" to "science fiction audiobook full",
        "Horror" to "horror stories audiobook",
        "Hindi stories" to "hindi audiobook kahani",
        "Light novels" to "light novel audiobook",
        "Bedtime stories" to "bedtime stories for adults",
        "Self-help" to "self help audiobook full",
        "Biographies" to "biography audiobook full",
        "History" to "history audiobook full",
        "Classics" to "classic novel audiobook full",
    )

    /** Whether an upload calls itself one, which is reason enough to file it here. */
    fun looksLikeOne(title: String): Boolean = BOOK.containsMatchIn(title)

    /** What to search for when somebody types a title or an author. */
    fun query(typed: String): String =
        typed.trim().let { if (BOOK.containsMatchIn(it) || STORY.containsMatchIn(it)) it else "$it audiobook" }

    /** One long video. */
    fun book(video: YouTubeItem, page: VideoPage?, now: Long = System.currentTimeMillis()): Podcast {
        val feedUrl = FEED_PREFIX + video.id
        return Podcast(
            feedUrl = feedUrl,
            title = video.title,
            author = page?.channel ?: video.channel,
            imageUrl = video.imageUrl,
            description = page?.description?.take(MAX_ABOUT)?.ifBlank { null },
            episodes = listOf(part(feedUrl, video, page)),
            refreshedAt = now,
        )
    }

    /** A playlist, one part per video. */
    fun book(list: PlaylistPage, parts: List<YouTubeItem>, now: Long = System.currentTimeMillis()): Podcast {
        val feedUrl = FEED_PREFIX + list.id
        return Podcast(
            feedUrl = feedUrl,
            title = list.title,
            author = list.channel,
            imageUrl = parts.firstOrNull()?.imageUrl,
            description = list.description.take(MAX_ABOUT).ifBlank { null },
            episodes = parts.map { part(feedUrl, it, null) },
            refreshedAt = now,
        )
    }

    /** An episode filed under Podcasts as a book of its own; its place and its download come along by themselves. */
    fun book(show: Podcast, episode: Episode, now: Long = System.currentTimeMillis()): Podcast {
        val feedUrl = FEED_PREFIX + episode.guid.removePrefix("yt:")
        return Podcast(
            feedUrl, episode.title, show.title, episode.imageUrl ?: show.imageUrl, episode.description,
            listOf(episode.copy(feedUrl = feedUrl, publishedAt = 0)), now,
        )
    }

    fun part(feedUrl: String, video: YouTubeItem, page: VideoPage?) = Episode(
        guid = "yt:${video.id}",
        feedUrl = feedUrl,
        title = video.title,
        audioUrl = video.url,
        publishedAt = 0, // not news
        durationSeconds = video.durationSec,
        imageUrl = video.imageUrl,
        description = null,
        chapters = page?.chapters.orEmpty(),
        source = EpisodeSource.YOUTUBE,
        views = page?.views ?: video.views,
    )

    /** The video or playlist a book is from, to look at it again. */
    fun source(book: Podcast): YouTubeItem {
        val id = book.feedUrl.removePrefix(FEED_PREFIX)
        val video = book.episodes.singleOrNull()?.takeIf { it.videoId == id }
        return YouTubeItem(
            id, book.title, isPlaylist = video == null, channel = book.author,
            parts = if (video == null) book.episodes.size else 0,
            durationSec = video?.durationSeconds ?: 0, views = video?.views, imageUrl = book.imageUrl,
        )
    }

    /** Episodes in Podcasts that call themselves audiobooks and that somebody downloaded or began. */
    fun inPodcasts(shows: List<Podcast>, downloads: Set<String>, positions: Map<String, Long>): List<Pair<Podcast, Episode>> =
        shows.filterNot { it.isBook }.flatMap { show ->
            show.episodes
                .filter { it.source == EpisodeSource.YOUTUBE && looksLikeOne(it.title) && (it.guid in downloads || (positions[it.guid] ?: 0L) > 0) }
                .map { show to it }
        }

    /** Where a listener is in a book: go on with part [index] at [startMs]. */
    data class Place(val index: Int, val startMs: Long, val heardMs: Long, val totalMs: Long, val finished: Boolean) {
        val started: Boolean get() = heardMs > 0
        val leftMs: Long get() = (totalMs - heardMs).coerceAtLeast(0)
        val fraction: Float get() = if (totalMs > 0) (heardMs.toFloat() / totalMs).coerceIn(0f, 1f) else 0f
    }

    /** The part listened to last, or the one after it when that one is through. */
    fun place(book: Podcast, positions: Map<String, Long>, playedAt: Map<String, Long>): Place {
        val parts = book.episodes
        fun at(i: Int) = positions[parts[i].guid] ?: 0L
        fun done(i: Int) = parts[i].isFinishedAt(at(i))
        val last = parts.indices.filter { at(it) > 0 }.maxByOrNull { playedAt[parts[it].guid] ?: 0L }
        val index = when {
            last == null -> 0
            done(last) && last < parts.lastIndex -> last + 1
            else -> last
        }
        return Place(
            index = index,
            startMs = if (parts.isEmpty() || done(index)) 0 else at(index),
            heardMs = parts.indices.sumOf { i -> if (done(i)) parts[i].durationSeconds * 1000L else at(i) },
            totalMs = parts.sumOf { it.durationSeconds * 1000L },
            finished = last != null && last == parts.lastIndex && done(last),
        )
    }

    /**
     * How many of those who began a playlist are still there at its end, in
     * percent: views of the last parts against the first. Null when it cannot
     * be told, or when the parts are watched for themselves.
     */
    fun staying(parts: List<YouTubeItem>): Int? {
        val views = parts.map { it.views ?: return null }
        if (views.size < 5 || views.first() < 100) return null
        val end = views.takeLast((views.size / 10).coerceAtLeast(1)).sorted().let { it[it.size / 2] }
        return (100 * end / views.first()).toInt().takeIf { it in 1..100 }
    }
}
