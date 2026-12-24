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

package org.akanework.gramophone.extras.player

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.runBlocking
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.importer.CatalogParser
import org.akanework.gramophone.extras.importer.CatalogTrack
import org.akanework.gramophone.extras.importer.Cookies
import org.akanework.gramophone.extras.importer.DownloadError
import org.akanework.gramophone.extras.importer.YtDlp
import org.akanework.gramophone.extras.podcast.EpisodeQueue
import org.akanework.gramophone.extras.podcast.PodcastStore
import org.akanework.gramophone.extras.ui.CoverProvider
import org.json.JSONObject
import java.io.FileNotFoundException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Plays a YouTube song, podcast or audiobook without downloading it.
 *
 * Queue items carry `ytmusic://track/<video id>`, which never goes stale, so
 * they survive in a saved queue. Only when the player opens one is yt-dlp
 * asked for the real address. That takes some seconds, which the player shows
 * as buffering; the next song in a queue is opened ahead of time.
 */
@OptIn(UnstableApi::class)
object YouTubeStream {

    const val SCHEME = "ytmusic"
    private const val ID_PREFIX = "yt:"

    /** What to assume when an address does not say how long it lasts. */
    private const val DEFAULT_LIFE_MS = 3600_000L
    private const val SAFETY_MS = 5 * 60_000L

    /** After YouTube asks for a sign-in it is left alone for this long. */
    private const val REST_MS = 10 * 60_000L

    private const val MAX_SKIPS = 3

    private const val COVER_PX = 544
    private const val SEP = "\u001f"
    private const val PLAYABLE = "bestaudio[ext=m4a]/bestaudio"

    /** An address yt-dlp found, with the headers it says to send. */
    private class Address(val url: String, val headers: Map<String, String>, val goodUntil: Long)

    private val known = ConcurrentHashMap<String, Address>()

    @Volatile private var restUntil = 0L
    @Volatile private var restReason = ""

    /** Why the last song did not play; null once one does. */
    @Volatile private var lastProblem: Unavailable? = null

    /** The kind of address: songs are brought to the same volume as the others, talk is left as it is. */
    private const val SONG = "track"
    private const val TALK = "talk"

    fun isStream(item: MediaItem?): Boolean = item?.mediaId?.startsWith(ID_PREFIX) == true

    fun isSong(uri: Uri): Boolean = uri.scheme == SCHEME && uri.authority == SONG

    /**
     * Whether the player leaves [item] closed until somebody presses play.
     * Gramophone opens what it played last as soon as the app starts. For a
     * file that costs nothing; from the net it means yt-dlp, mobile data, and
     * "no connection" for somebody who only came for the songs on the phone.
     */
    fun waitsForPlay(item: MediaItem?): Boolean =
        item?.localConfiguration?.uri?.scheme in setOf(SCHEME, "http", "https")

    /** The address of a podcast episode or a part of a book. */
    fun talk(videoId: String): Uri = address(TALK, videoId)

    private fun address(kind: String, videoId: String): Uri =
        Uri.Builder().scheme(SCHEME).authority(kind).appendPath(videoId).build()

    /**
     * Says why when a song does not play. If it is only that song, the queue
     * goes on with the next. Called from Application.onCreate.
     */
    fun watch(context: Context) {
        val app = context.applicationContext
        SessionBridge.addListener(object : Player.Listener {
            private var skipped = 0

            override fun onPlayerError(error: PlaybackException) {
                val player = SessionBridge.current() ?: return
                val problem = lastProblem
                val song = isStream(player.currentMediaItem)
                val offline = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                if (problem == null && !song && !offline) return
                val item = player.currentMediaItem
                val downloaded = EpisodeQueue.guidOf(item) in PodcastStore.get(app).downloads.value
                if (downloaded && !EpisodeQueue.isFromFile(item)) return // it goes on from the file, see PodcastPlayer
                val message = problem?.message ?: app.getString(R.string.player_offline)
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
                // A radio goes on without one song. A book does not go on without one part.
                if (song && problem?.onlyThisSong == true && player.hasNextMediaItem() && skipped++ < MAX_SKIPS) {
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) skipped = 0
            }
        })
    }

    /** The video behind a queue item's id, or null when it is not a YouTube song. */
    fun videoId(mediaId: String): String? = mediaId.takeIf { it.startsWith(ID_PREFIX) }?.removePrefix(ID_PREFIX)

    fun item(context: Context, track: CatalogTrack): MediaItem = MediaItem.Builder()
        .setMediaId(ID_PREFIX + track.videoId)
        .setUri(address(SONG, track.videoId))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artistText)
                .setAlbumTitle(track.album?.name)
                .setDurationMs(track.durationSec.takeIf { it > 0 }?.times(1000L))
                .setArtworkUri(CatalogParser.coverAt(track.coverUrl, COVER_PX)?.let { CoverProvider.uri(context, it) })
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .build(),
        )
        .build()

    fun sources(context: Context, inner: DataSource.Factory): DataSource.Factory =
        DataSource.Factory { Source(context.applicationContext, inner.createDataSource()) }

    /** The song cannot be played. A FileNotFoundException, because the player does not retry those. */
    class Unavailable(
        message: String,
        cause: Throwable? = null,
        /** False when the next song would fail the same way: no connection, or YouTube refusing everything. */
        val onlyThisSong: Boolean = false,
    ) : FileNotFoundException(message) {
        init { if (cause != null) initCause(cause) }
    }

    /** Where [videoId] is; blocks for as long as yt-dlp takes. */
    private fun find(context: Context, videoId: String): Address {
        val now = System.currentTimeMillis()
        known[videoId]?.let { if (now < it.goodUntil) return it }
        if (now < restUntil) throw Unavailable(restReason)
        return try {
            ask(context, videoId)
        } catch (e: YoutubeDLException) {
            // Songs stop playing when yt-dlp falls behind YouTube. The cure is
            // the same as for downloads: update it, then once more.
            if (!DownloadError.needsUpdate(e.message) || DownloadError.isBotCheck(e.message)) throw refusal(e)
            val updated = YtDlp.updateIsDue(context) &&
                runCatching { runBlocking { YtDlp.update(context) } }.getOrNull() == YoutubeDL.UpdateStatus.DONE
            if (!updated) throw refusal(e)
            try { ask(context, videoId) } catch (again: YoutubeDLException) { throw refusal(again) }
        }
    }

    private fun refusal(e: YoutubeDLException): Unavailable {
        val message = DownloadError.humanize(e.message, "YouTube did not play this.")
        if (DownloadError.isBotCheck(e.message)) {
            restReason = message
            restUntil = System.currentTimeMillis() + REST_MS
        }
        val general = DownloadError.isBotCheck(e.message) || DownloadError.isTransient(e.message) ||
            DownloadError.needsUpdate(e.message)
        return Unavailable(message, e, onlyThisSong = !general)
    }

    private fun ask(context: Context, videoId: String): Address {
        val now = System.currentTimeMillis()
        try {
            runBlocking { YtDlp.ensureInitialized(context) }
            val request = YoutubeDLRequest("https://www.youtube.com/watch?v=$videoId")
                .addOption("--no-playlist")
                .addOption("--no-warnings")
                .addOption("--ignore-config")
                .addOption("-f", PLAYABLE)
                .addOption("--print", "%(url)s$SEP%(http_headers)j")
                .apply { Cookies.path(context)?.let { addOption("--cookies", it) } }
            val line = YoutubeDL.getInstance().execute(request).out.lineSequence().firstOrNull { SEP in it }
                ?: throw Unavailable("YouTube gave no audio for this.", onlyThisSong = true)
            val url = line.substringBefore(SEP).trim()
            val headers = runCatching {
                JSONObject(line.substringAfter(SEP)).let { o -> o.keys().asSequence().associateWith { o.getString(it) } }
            }.getOrDefault(emptyMap())
            val expires = Uri.parse(url).getQueryParameter("expire")?.toLongOrNull()?.times(1000)
            return Address(url, headers, (expires ?: (now + DEFAULT_LIFE_MS)) - SAFETY_MS).also { known[videoId] = it }
        } catch (e: InterruptedException) {
            // The user moved on to another song.
            Thread.currentThread().interrupt()
            throw InterruptedIOException().apply { initCause(e) }
        }
    }

    private class Source(private val context: Context, private val inner: DataSource) : DataSource by inner {

        // A Java default method, which `by` does not forward.
        override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders

        override fun open(dataSpec: DataSpec): Long {
            if (dataSpec.uri.scheme != SCHEME) return inner.open(dataSpec)
            return try {
                play(dataSpec).also { lastProblem = null }
            } catch (e: Unavailable) {
                lastProblem = e
                throw e
            }
        }

        private fun play(dataSpec: DataSpec): Long {
            val id = dataSpec.uri.lastPathSegment ?: throw Unavailable("Not a song: ${dataSpec.uri}")
            return try {
                inner.open(at(find(context, id), dataSpec))
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                inner.close()
                // Addresses run out. One new one, and if that is refused too, that is the answer.
                known.remove(id)
                try {
                    inner.open(at(find(context, id), dataSpec))
                } catch (again: HttpDataSource.InvalidResponseCodeException) {
                    known.remove(id)
                    throw Unavailable("YouTube did not play this (${again.responseCode}).", again)
                }
            }
        }

        private fun at(address: Address, spec: DataSpec): DataSpec {
            val headers = HashMap(address.headers)
            // Always ask for a range, as yt-dlp does. The player adds its own when seeking.
            if (spec.position == 0L && spec.length < 0) headers["Range"] = "bytes=0-"
            return spec.buildUpon().setUri(address.url).setHttpRequestHeaders(headers).build()
        }
    }
}
