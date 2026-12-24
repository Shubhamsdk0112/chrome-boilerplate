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

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.akanework.gramophone.extras.player.SessionBridge
import org.akanework.gramophone.extras.player.YouTubeStream
import org.akanework.gramophone.extras.podcast.EpisodeQueue.guidOf
import org.akanework.gramophone.extras.youtube.YouTubePages
import java.io.File
import kotlin.math.abs

/**
 * Plays episodes and audiobooks through Gramophone's own playback service.
 *
 * A [MediaController] to the app's session, so an episode gets the real
 * player: notification, lock screen, headset buttons. Items carry a URI,
 * which the service's onAddMediaItems passes straight through: the downloaded
 * file, the feed's address, or for YouTube one [YouTubeStream] looks up.
 *
 * The place in an episode is written to [PodcastStore] every few seconds
 * while it plays, and once more when it stops or something else begins.
 */
object PodcastPlayer {

    private const val TAG = "PodcastPlayer"

    /** Shorter jumps are steps, not something to be taken back. */
    private const val LONG_JUMP_MS = 60_000L
    private const val UNDO_FOR_MS = 25_000L

    /** What is loaded, and the show or book it was started from. */
    data class Now(val show: Podcast, val episode: Episode) {
        val index: Int get() = show.episodes.indexOfFirst { it.guid == episode.guid }
        val nextPart: Episode? get() = if (show.isBook) show.episodes.getOrNull(index + 1) else null
        val previousPart: Episode? get() = if (show.isBook) show.episodes.getOrNull(index - 1) else null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var app: Context? = null
    private var tracking: Job? = null
    private var undoTimer: Job? = null
    /** What [play] was called with: a book that is only being tried is in no store. */
    private var startedFrom: Podcast? = null
    /** Videos whose own page has been asked for since the app started. */
    private val lookedUp = HashSet<String>()

    private val controller: MediaController? get() = SessionBridge.current()

    /** guid of the episode the player currently holds, or null. */
    private val _current = MutableStateFlow<String?>(null)
    val current: StateFlow<String?> = _current.asStateFlow()

    private val _now = MutableStateFlow<Now?>(null)
    val now: StateFlow<Now?> = _now.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    /** Meant to play, but the sound is not there yet. */
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    /** Counts jumps of any kind, so that a screen showing the time need not wait for its next look at the clock. */
    private val _moves = MutableStateFlow(0)
    val moves: StateFlow<Int> = _moves.asStateFlow()

    /** Where a long jump started from, for as long as it can be taken back. */
    private val _jumpedFrom = MutableStateFlow<Long?>(null)
    val jumpedFrom: StateFlow<Long?> = _jumpedFrom.asStateFlow()

    /** Remembered for episodes; music stays at its own speed. */
    private val _speed = MutableStateFlow(1f)
    val speed: StateFlow<Float> = _speed.asStateFlow()
    private var speedLoaded = false
    /** We changed the player's speed for an episode and owe music a reset to 1×. */
    private var speedIsOurs = false

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            _isPlaying.value = player.isPlaying
            _isLoading.value = player.playWhenReady && player.playbackState == Player.STATE_BUFFERING
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) { track(); scope.launch { lookUp() } } else { tracking?.cancel(); savePositionNow() }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = follow(mediaItem)

        override fun onPlayerError(error: PlaybackException) {
            val context = app ?: return
            val now = _now.value ?: return
            val c = controller?.takeIf { it.playWhenReady } ?: return
            val fromFile = EpisodeQueue.isFromFile(c.currentMediaItem)
            scope.launch {
                // Since the queue was put together the file was deleted, or only then downloaded: on with what there is.
                val file = withContext(Dispatchers.IO) { PodcastStore.get(context).downloadedFile(now.episode.guid) }
                if (fromFile != (file != null)) play(context, now.show, now.episode)
            }
        }

        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            _moves.value++
            val left = guidOf(old.mediaItem) ?: return
            when {
                // Something else plays now. The place in the episode before it is only known here.
                left != guidOf(new.mediaItem) -> save(left, old.positionMs)
                // Paused, nobody looks at the clock every few seconds, and the app may be closed next.
                reason == Player.DISCONTINUITY_REASON_SEEK -> save(left, new.positionMs)
            }
        }
    }

    /**
     * Called once from Application.onCreate. An episode can go on without
     * [play]: from the notification, or from the queue Gramophone restores.
     */
    fun start(context: Context) {
        app = context.applicationContext
        EpisodeQueue.start(context)
        SessionBridge.addListener(listener)
        scope.launch {
            connect()
            PodcastStore.get(context).downloads.collect { useDownload() }
        }
    }

    private suspend fun connect(): MediaController? {
        val context = app ?: return null
        PodcastStore.get(context).loaded.first { it }
        val c = runCatching { SessionBridge.controller(context) }
            .onFailure { Log.w(TAG, "could not connect to the player", it) }.getOrNull() ?: return null
        if (guidOf(c.currentMediaItem) != _current.value) follow(c.currentMediaItem)
        _isPlaying.value = c.isPlaying
        if (c.isPlaying) track()
        return c
    }

    private fun follow(item: MediaItem?) {
        val guid = guidOf(item)
        _current.value = guid
        _now.value = guid?.let { nowFor(it, item?.mediaMetadata) }
        _jumpedFrom.value = null
        scope.launch {
            applySpeed(isEpisode = guid != null)
            useDownload()
            if (_isPlaying.value) lookUp() // the next part began by itself
        }
    }

    private fun nowFor(guid: String, metadata: MediaMetadata?): Now? {
        val saved = PodcastStore.get(app ?: return null).podcasts.value
        val shows = listOfNotNull(startedFrom?.let { s -> saved.firstOrNull { it.feedUrl == s.feedUrl } ?: s }) + saved
        // A video's chapters are on its page, see lookUp; everything else has them in the notes, if at all.
        for (show in shows) show.episodes.firstOrNull { it.guid == guid }?.let {
            return Now(show, if (it.videoId == null) it.copy(chapters = Chapters.of(it)) else it)
        }
        // Not followed, and started before the app was last closed: what the player still knows.
        val title = metadata?.title?.toString() ?: return null
        val show = metadata.artist?.toString() ?: title
        val source = if (guid.startsWith("yt:")) EpisodeSource.YOUTUBE else EpisodeSource.RSS
        val episode = Episode(guid, "", title, "", 0, ((metadata.durationMs ?: 0L) / 1000).toInt(), null, null, source = source)
        return Now(Podcast("", show, null, null, null, listOf(episode), 0), episode)
    }

    /**
     * The chapters and views of a YouTube episode, from the video's own page.
     * One small question the first time it is played, if nobody has asked yet.
     */
    private suspend fun lookUp() {
        val context = app ?: return
        val episode = _now.value?.episode ?: return
        val id = episode.videoId ?: return
        if (episode.chapters.isNotEmpty() || !lookedUp.add(id)) return
        val page = runCatching { YouTubePages.video(id) }.onFailure { lookedUp.remove(id) }.getOrNull() ?: return
        fun Episode.withPage() = copy(chapters = page.chapters, views = page.views ?: views)
        PodcastStore.get(context).updateEpisode(episode.guid) { it.withPage() }
        _now.value?.takeIf { it.episode.guid == episode.guid }?.let { _now.value = it.copy(episode = it.episode.withPage()) }
    }

    /** The queue is as old as the start of the book. A part downloaded since then need not be streamed. */
    private suspend fun useDownload() {
        val context = app ?: return
        val part = _now.value?.nextPart ?: return
        fun queued(): Pair<Int, MediaItem>? = controller?.let { c ->
            val index = c.currentMediaItemIndex + 1
            if (index >= c.mediaItemCount) return null
            index to c.getMediaItemAt(index)
        }?.takeIf { (_, item) -> guidOf(item) == part.guid && !EpisodeQueue.isFromFile(item) }
        if (queued() == null) return
        val file = withContext(Dispatchers.IO) { PodcastStore.get(context).downloadedFile(part.guid) } ?: return
        val (index, item) = queued() ?: return
        controller?.replaceMediaItem(index, EpisodeQueue.source(item, part, file))
    }

    // ------------------------------------------------------------------

    /**
     * Plays [episode] from where it was left, or from [startMs]. A book goes
     * on with its next part by itself; an episode stands alone.
     */
    fun play(context: Context, show: Podcast, episode: Episode, startMs: Long? = null) {
        app = context.applicationContext
        scope.launch {
            val c = connect() ?: return@launch
            val app = app ?: return@launch
            val loaded = _now.value?.takeIf { it.episode.guid == guidOf(c.currentMediaItem) }
            if (loaded?.episode?.guid == episode.guid && loaded.show.feedUrl == show.feedUrl &&
                c.playbackState in listOf(Player.STATE_READY, Player.STATE_BUFFERING)
            ) {
                if (startMs != null) seekTo(startMs)
                c.play()
                return@launch
            }
            val store = PodcastStore.get(app)
            val queue = if (show.isBook) show.episodes else listOf(episode)
            // Files are looked up off the main thread, and the cover comes as
            // one: the player's image loader is offline on purpose.
            val items = withContext(Dispatchers.IO) {
                val cover = (if (show.isBook) show.imageUrl else episode.imageUrl ?: show.imageUrl)?.let { ImageCache.file(app, it) }
                queue.map { item(show, it, store.downloadedFile(it.guid), cover) }
            }
            startedFrom = show
            val index = queue.indexOfFirst { it.guid == episode.guid }.coerceAtLeast(0)
            c.setMediaItems(items, index, startMs ?: store.position(episode.guid).takeUnless(episode::isFinishedAt) ?: 0L)
            c.prepare()
            applySpeed(isEpisode = true)
            c.play()
        }
    }

    private fun item(show: Podcast, episode: Episode, file: File?, cover: File?): MediaItem = MediaItem.Builder()
        .setMediaId(EpisodeQueue.ID_PREFIX + episode.guid)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(episode.title)
                .setArtist(show.title)
                .setAlbumTitle(show.title)
                .setAlbumArtist(show.author)
                .setArtworkUri(cover?.let(Uri::fromFile))
                .setDurationMs(episode.durationSeconds.takeIf { it > 0 }?.times(1000L))
                .setMediaType(if (show.isBook) MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER else MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .build(),
        )
        .build()
        .let { EpisodeQueue.source(it, episode, file) }

    /** Finds an episode by guid in the shows and books and plays it. */
    fun playGuid(context: Context, guid: String) {
        val app = context.applicationContext
        scope.launch {
            val store = PodcastStore.get(app)
            store.loaded.first { it }
            val show = store.podcasts.value.firstOrNull { p -> p.episodes.any { it.guid == guid } } ?: return@launch
            play(app, show, show.episodes.first { it.guid == guid })
        }
    }

    /** Plays a book from its first word, as if nobody had listened to it yet. */
    fun startOver(context: Context, book: Podcast) {
        val first = book.episodes.firstOrNull() ?: return
        app = context.applicationContext
        scope.launch {
            val c = connect() ?: return@launch
            // Stopped first, because the player writes the place down when it leaves an episode.
            if (_now.value?.show?.feedUrl == book.feedUrl) { c.pause(); c.clearMediaItems() }
            PodcastStore.get(context).forgetPlaces(book.episodes)
            play(context, book, first, 0)
        }
    }

    /** Goes to a place the user picked. A long way can be taken back with [undoJump]. */
    fun seekTo(positionMs: Long) {
        val c = controller ?: return
        val from = c.currentPosition
        if (abs(positionMs - from) >= LONG_JUMP_MS) {
            // Somebody searching jumps several times; what they want back is where they were before.
            if (_jumpedFrom.value == null) _jumpedFrom.value = from
            undoTimer?.cancel()
            undoTimer = scope.launch { delay(UNDO_FOR_MS); _jumpedFrom.value = null }
        }
        c.seekTo(positionMs.coerceAtLeast(0))
    }

    fun undoJump() {
        val back = _jumpedFrom.value ?: return
        _jumpedFrom.value = null
        controller?.seekTo(back)
    }

    fun seekBy(deltaMs: Long) {
        val c = controller ?: return
        c.seekTo((c.currentPosition + deltaMs).coerceIn(0, c.duration.takeIf { it > 0 } ?: Long.MAX_VALUE))
    }

    /** The next chapter, or the next part of a book when there is none; backwards the other way round. */
    fun skip(forward: Boolean) {
        val c = controller ?: return
        val context = app ?: return
        val now = _now.value ?: return
        val pos = c.currentPosition
        val chapters = now.episode.chapters
        if (forward) {
            chapters.firstOrNull { it.startMs > pos + 500 }?.let { return seekTo(it.startMs) }
            now.nextPart?.let { play(context, now.show, it) }
        } else {
            // To the start of this chapter or part, and from there to the one before.
            val start = now.episode.chapterAt(pos)?.startMs ?: 0L
            if (pos - start > 3_000) return seekTo(start)
            chapters.lastOrNull { it.startMs < start }?.let { return seekTo(it.startMs) }
            now.previousPart?.let { play(context, now.show, it) } ?: seekTo(0)
        }
    }

    /** Position of the current episode, ms, or null when nothing of ours is loaded. */
    fun currentPositionMs(): Long? = controller?.takeIf { guidOf(it.currentMediaItem) != null }?.currentPosition

    fun currentDurationMs(): Long? = controller?.duration?.takeIf { it > 0 }

    // ------------------------------------------------------------------
    // Speed
    // ------------------------------------------------------------------

    private fun prefs(context: Context) = context.getSharedPreferences("extras_podcasts", Context.MODE_PRIVATE)

    fun setSpeed(speed: Float) {
        val context = app ?: return
        _speed.value = speed
        speedLoaded = true
        scope.launch(Dispatchers.IO) { prefs(context).edit().putFloat("speed", speed).apply() }
        if (_current.value != null) scope.launch { applySpeed(isEpisode = true) }
    }

    /** The podcast speed for episodes. A song after one goes back to normal, unless somebody else set its speed. */
    private suspend fun applySpeed(isEpisode: Boolean) {
        if (isEpisode && !speedLoaded) app?.let { context ->
            _speed.value = withContext(Dispatchers.IO) { prefs(context).getFloat("speed", 1f) }
            speedLoaded = true
        }
        val c = controller ?: return
        if (isEpisode && (_speed.value != 1f || speedIsOurs)) {
            c.setPlaybackSpeed(_speed.value)
            speedIsOurs = _speed.value != 1f
        } else if (!isEpisode && speedIsOurs) {
            c.setPlaybackSpeed(1f)
            speedIsOurs = false
        }
    }

    // ------------------------------------------------------------------
    // Remembering the place
    // ------------------------------------------------------------------

    private fun track() {
        tracking?.cancel()
        tracking = scope.launch {
            while (isActive) {
                delay(3_000)
                savePositionNow()
            }
        }
    }

    private fun savePositionNow() {
        val c = controller ?: return
        val guid = guidOf(c.currentMediaItem) ?: return
        save(guid, c.currentPosition)
        // Not every feed says how long its episodes are. Without it there is no "min left" and no end.
        val now = _now.value?.takeIf { it.episode.guid == guid && it.episode.durationSeconds == 0 } ?: return
        val seconds = (c.duration.takeIf { it > 0 } ?: return) / 1000
        app?.let { PodcastStore.get(it).updateEpisode(guid) { e -> e.copy(durationSeconds = seconds.toInt()) } }
        _now.value = now.copy(episode = now.episode.copy(durationSeconds = seconds.toInt()))
    }

    private fun save(guid: String, positionMs: Long) {
        app?.let { PodcastStore.get(it).savePosition(guid, positionMs) }
    }
}
