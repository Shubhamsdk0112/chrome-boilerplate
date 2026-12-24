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

import android.content.Context
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.history.HistoryEntry
import org.akanework.gramophone.extras.history.ListeningHistory
import org.akanework.gramophone.extras.history.PlayLog
import org.akanework.gramophone.extras.history.SmartPicks
import org.akanework.gramophone.extras.home.RecentlyAdded
import org.akanework.gramophone.extras.importer.AudioFormat
import org.akanework.gramophone.extras.importer.BestSource
import org.akanework.gramophone.extras.importer.CatalogTrack
import org.akanework.gramophone.extras.importer.DownloadRepository
import org.akanework.gramophone.extras.importer.DownloadService
import org.akanework.gramophone.extras.importer.MusicCatalog
import org.akanework.gramophone.extras.library.AudioReports
import org.akanework.gramophone.extras.library.SongFiles
import org.akanework.gramophone.extras.library.UpgradePlan
import org.akanework.gramophone.extras.player.SessionBridge
import org.akanework.gramophone.extras.player.YouTubeStream
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Songs to hear next, from YouTube Music: the rest of the album, the artist's
 * biggest songs, and what other people play alongside.
 *
 * A song already in the library plays from the phone; anything else plays
 * straight from YouTube, or is downloaded like any other import.
 */
object Suggestions {

    private const val TAG = "Suggestions"
    private const val FILE = "extras_suggestions.json"
    private const val DAY_MS = 24 * 3600_000L
    private const val TRY_AGAIN_MS = 30 * 60_000L
    private const val SEEDS = 3
    private const val DAILY = 24

    /** The parts that could be found; at least one of the lists has something in it. */
    data class Found(
        val song: CatalogTrack,
        val album: List<CatalogTrack>,
        val popular: List<CatalogTrack>,
        /** Where the artist's hundred biggest songs are, for "Show all". */
        val popularListId: String?,
        val similar: List<CatalogTrack>,
        /** Something is missing because YouTube did not answer, not because there is nothing. */
        val incomplete: Boolean,
    )

    /** YouTube Music has nothing that is clearly this song. */
    class Unknown : IOException("YouTube Music does not know this song.")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _daily = MutableStateFlow<List<CatalogTrack>>(emptyList())

    /** "Suggested for you" on Home: a new mix every day, none of it in the library. */
    val daily: StateFlow<List<CatalogTrack>> = _daily.asStateFlow()

    /** Everything around [seed]. Throws [IOException] when offline and [Unknown] when there is nothing to go on. */
    suspend fun around(context: Context, seed: HistoryEntry): Found = withContext(Dispatchers.IO) {
        val song = locate(context, seed) ?: throw Unknown()
        coroutineScope {
            val album = async { runCatching { song.album?.id?.let { MusicCatalog.album(it) } } }
            val artist = async { runCatching { song.artists.firstNotNullOfOrNull { it.id }?.let { MusicCatalog.artist(it) } } }
            val similar = async { runCatching { MusicCatalog.radio(song.videoId) } }
            val failures = listOf(album.await(), artist.await(), similar.await()).mapNotNull { it.exceptionOrNull() }
            failures.forEach { Log.w(TAG, "a part of the similar songs is missing: ${it.message}") }
            val own = BestSource.titleKey(song.title)
            fun others(tracks: List<CatalogTrack>?) =
                SuggestPicks.distinct(tracks.orEmpty()).filter { BestSource.titleKey(it.title) != own }
            val found = Found(
                song = song,
                album = SuggestPicks.byPlays(others(album.await().getOrNull()?.tracks)),
                popular = SuggestPicks.byPlays(others(artist.await().getOrNull()?.topSongs)),
                popularListId = artist.await().getOrNull()?.topSongsPlaylistId,
                similar = others(similar.await().getOrNull()),
                incomplete = failures.isNotEmpty(),
            )
            if (found.album.isEmpty() && found.popular.isEmpty() && found.similar.isEmpty()) {
                throw failures.firstOrNull() ?: Unknown()
            }
            found
        }
    }

    suspend fun allPopular(listId: String): List<CatalogTrack> = SuggestPicks.distinct(MusicCatalog.playlist(listId))

    /** The library, for telling which suggestions are in it. */
    suspend fun library(context: Context): Owned<HistoryEntry> = withContext(Dispatchers.IO) {
        Owned(RecentlyAdded.load(context, limit = Int.MAX_VALUE), { it.title }, { it.artist })
    }

    /** Plays [tracks] from [start] on, each from the phone when it is there and from YouTube when not. */
    fun play(context: Context, tracks: List<CatalogTrack>, start: Int, library: Owned<HistoryEntry>?) {
        val app = context.applicationContext
        scope.launch {
            val items = withContext(Dispatchers.IO) {
                val own = tracks.map { library?.find(it) }
                val files = SongFiles.paths(app, own.mapNotNull { it?.mediaId })
                tracks.zip(own) { track, song -> song?.toMediaItem(files[song.mediaId]) ?: YouTubeStream.item(app, track) }
            }
            val player = runCatching { SessionBridge.controller(app) }.getOrNull() ?: return@launch
            player.setMediaItems(items, start, 0)
            player.prepare()
            player.play()
        }
    }

    fun download(context: Context, videoId: String, title: String, artist: String?) {
        val app = context.applicationContext
        DownloadRepository.get(app).enqueue(CatalogTrack.url(videoId), AudioFormat.M4A, title = title, artist = artist)
        DownloadService.ensureRunning(app)
        Toast.makeText(app, app.getString(R.string.suggest_downloading, title), Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------------
    // "Suggested for you"

    private val dailyLock = Mutex()
    private var triedAt = 0L

    /** Called whenever Home comes to the front. Goes online once a day. */
    fun refreshDailyIfDue(context: Context) {
        val app = context.applicationContext
        scope.launch {
            if (!dailyLock.tryLock()) return@launch
            try {
                withContext(Dispatchers.IO) { refreshDaily(app) }
            } catch (e: Exception) {
                Log.i(TAG, "no new suggestions: ${e.message}")
            } finally {
                dailyLock.unlock()
            }
        }
    }

    private suspend fun refreshDaily(app: Context) {
        val now = System.currentTimeMillis()
        val day = now / DAY_MS
        val file = File(app.filesDir, FILE)
        val saved = file.takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        val library = library(app)
        // Yesterday's mix is better than nothing, minus what was downloaded since.
        val known = saved?.optJSONArray("tracks")?.let { runCatching { SuggestPicks.fromJson(it) }.getOrNull() }.orEmpty()
        _daily.value = known.filter { library.find(it) == null }
        if (saved?.optLong("day") == day || now - triedAt < TRY_AGAIN_MS) return
        triedAt = now

        ListeningHistory.loaded.first { it }
        val history = ListeningHistory.entries.value
        val month = SmartPicks.mostPlayed(PlayLog.plays(app), now).mapNotNull { history[it] }
        val favourites = (month + ListeningHistory.mostPlayed).distinctBy { it.mediaId }
        val seeds = SuggestPicks.seeds(favourites, day, SEEDS) { it.artist }
        if (seeds.isEmpty()) return
        val radios = seeds.mapNotNull { seed -> locate(app, seed)?.let { MusicCatalog.radio(it.videoId) } }
        val tracks = SuggestPicks.mix(radios, DAILY) { library.find(it) != null }
        if (tracks.isEmpty()) return
        _daily.value = tracks
        val tmp = File(app.filesDir, "$FILE.tmp")
        tmp.writeText(JSONObject().put("day", day).put("tracks", SuggestPicks.toJson(tracks)).toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    // ------------------------------------------------------------------

    /** The song in YouTube Music's catalogue: by the video it was made from when that is known, else by its name. */
    private suspend fun locate(context: Context, seed: HistoryEntry): CatalogTrack? {
        val videoId = YouTubeStream.videoId(seed.mediaId)
            ?: seed.mediaId.removePrefix("MediaStore:").toLongOrNull()?.let { AudioReports.of(context, it)?.videoId }
        val source = videoId?.let { MusicCatalog.describe(it) }
        if (source?.isAlbumAudio == true) return source
        val wanted = UpgradePlan.wanted(seed.title, seed.artist, (seed.durationMs / 1000).toInt(), source)
        return BestSource.queries(wanted).firstNotNullOfOrNull { BestSource.pick(wanted, MusicCatalog.searchSongs(it)) } ?: source
    }
}
