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

import android.content.Context
import android.net.Uri
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.akanework.gramophone.extras.library.LibraryUpgrade
import org.akanework.gramophone.extras.library.UpgradePlan
import org.akanework.gramophone.extras.podcast.Audiobooks
import org.akanework.gramophone.extras.podcast.Episode
import org.akanework.gramophone.extras.podcast.EpisodeDownloader
import org.akanework.gramophone.extras.podcast.EpisodeSource
import org.akanework.gramophone.extras.podcast.Podcast
import org.akanework.gramophone.extras.podcast.PodcastSearch
import org.akanework.gramophone.extras.podcast.PodcastStore
import org.akanework.gramophone.extras.youtube.YouTubeItem
import java.io.File
import java.util.UUID

/**
 * Output formats offered in the UI.
 *
 * The default is deliberately M4A. YouTube already serves AAC in an MP4
 * container, so asking for M4A lets yt-dlp *remux* — it rewrites the container
 * without touching the audio, which is fast and lossless. Choosing MP3 forces a
 * re-encode of already-lossy audio, which is slower and strictly worse quality;
 * it is offered only because some car stereos and older hardware need it.
 */
enum class AudioFormat(
    val id: String,
    val extension: String,
    /** Format selector biased towards a stream we can remux rather than re-encode. */
    val selector: String,
    val label: String,
    val summary: String,
    /**
     * Whether a cover image can be embedded in this container.
     *
     * Ogg/Opus stores artwork as a base64 METADATA_BLOCK_PICTURE in the comment
     * header, which ffmpeg cannot write from an image input, so those downloads
     * arrive with tags but no cover. The picker says so rather than letting
     * someone pick Opus and quietly get an artless library.
     */
    val supportsCoverArt: Boolean,
) {
    M4A(
        id = "m4a", extension = "m4a",
        selector = "bestaudio[ext=m4a]/bestaudio[acodec^=mp4a]/bestaudio/best",
        label = "M4A / AAC",
        summary = "Recommended — no re-encode, best quality, album art",
        supportsCoverArt = true,
    ),
    OPUS(
        id = "opus", extension = "opus",
        selector = "bestaudio[ext=webm][acodec=opus]/bestaudio[acodec=opus]/bestaudio/best",
        label = "Opus",
        summary = "Smallest files, no re-encode — but no embedded album art",
        supportsCoverArt = false,
    ),
    MP3(
        id = "mp3", extension = "mp3",
        selector = "bestaudio/best",
        label = "MP3",
        summary = "Re-encoded — only for players that need it",
        supportsCoverArt = true,
    );

    companion object {
        fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: M4A
    }
}

/** Where a job has got to. Ordered roughly by the pipeline it walks through. */
sealed interface JobStage {
    data object Queued : JobStage
    data object Reading : JobStage
    /** yt-dlp was too old for YouTube and is being replaced before a retry. */
    data object Updating : JobStage
    data class Downloading(val progress: Float, val etaSeconds: Long) : JobStage
    data object FindingArtwork : JobStage
    data object Tagging : JobStage
    data object Importing : JobStage
    /** [alreadyImported]: the song was in the library before this job ran. */
    data class Done(
        val uri: Uri?,
        val artworkSource: String?,
        val alreadyImported: Boolean = false,
        /** Saved under Podcasts rather than the song library. */
        val podcast: Boolean = false,
        val chapters: Int = 0,
        /** Podcast jobs: the episode's guid, for tap-to-play. */
        val episodeGuid: String? = null,
        /** Filed under Audiobooks, not Podcasts. */
        val book: Boolean = false,
    ) : JobStage
    data class Failed(val message: String, val botCheck: Boolean = false) : JobStage
    data object Cancelled : JobStage
    /** Failed in a way that tends to pass; will run again after [inSeconds]. */
    data class Retrying(val inSeconds: Int, val attempt: Int) : JobStage
    /** Waiting a randomised pause before hitting YouTube again. */
    data class Pacing(val inSeconds: Int) : JobStage

    val isTerminal: Boolean
        get() = this is Done || this is Failed || this is Cancelled
}

/** What a job downloads. Podcast episodes share the queue, service and cards. */
enum class JobKind { YOUTUBE, PODCAST }

/** The library song a download is meant to improve, and how long the new copy should be. */
data class UpgradeOf(val songId: Long, val reason: UpgradePlan.Reason, val seconds: Int)

data class DownloadJob(
    val id: String,
    val url: String,
    val format: AudioFormat,
    val stage: JobStage = JobStage.Queued,
    val title: String? = null,
    val artist: String? = null,
    val videoId: String? = null,
    /** A small poster for the card, cached on disk once metadata is known. */
    val thumbnail: File? = null,
    val kind: JobKind = JobKind.YOUTUBE,
    /** Podcast jobs: which episode of which feed. */
    val feedUrl: String? = null,
    val episodeGuid: String? = null,
    /** How many automatic retries this job has already had. */
    val attempts: Int = 0,
    /** YouTube jobs: the user asked for a podcast episode regardless of length. */
    val asPodcast: Boolean = false,
    /** Part of a playlist import (PlaylistImports id); the .m3u is rebuilt when it lands. */
    val playlistId: String? = null,
    /** The user picked this very video, so its own sound is what they want. */
    val exactVideo: Boolean = false,
    /** The album audio was downloaded in place of the video at [url]. */
    val albumVersion: Boolean = false,
    /** Set when this is a better copy of a song already in the library. */
    val upgrade: UpgradeOf? = null,
) {
    val label: String get() = title ?: url
}

/**
 * The import queue.
 *
 * Jobs run strictly one at a time. yt-dlp spawns a full CPython process and
 * ffmpeg on top of it; running several at once on a phone mostly buys memory
 * pressure and thermal throttling rather than throughput.
 */
class DownloadRepository(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<String>(Channel.UNLIMITED)

    private val _jobs = MutableStateFlow<List<DownloadJob>>(emptyList())
    val jobs: StateFlow<List<DownloadJob>> = _jobs.asStateFlow()

    /** True once the persisted list has been read; the UI shows nothing before. */
    private val _restored = MutableStateFlow(false)
    val restored: StateFlow<Boolean> = _restored.asStateFlow()

    private var pendingSave: Job? = null

    init {
        scope.launch {
            // Whatever the last process left behind. Jobs that were mid-flight
            // come back queued and go straight into the channel; yt-dlp resumes
            // the .part in the work directory, which is not cleared on a kill.
            val saved = JobStore.load(context)
            // A link shared from another app starts this one, so it can be here before the list is.
            _jobs.update { added -> joined(saved, added) }
            _restored.value = true
            val resumed = saved.filter { old -> !old.stage.isTerminal && _jobs.value.any { it.id == old.id } }
            if (resumed.isNotEmpty()) {
                Log.i(TAG, "resuming ${resumed.size} interrupted job(s)")
                resumed.forEach { queue.trySend(it.id) }
                DownloadService.ensureRunning(context)
            }
            var lastYouTubeFinishedAt = 0L
            for (jobId in queue) {
                val job = _jobs.value.firstOrNull { it.id == jobId }
                if (job != null && job.kind == JobKind.YOUTUBE && job.stage !is JobStage.Cancelled) {
                    pace(jobId, lastYouTubeFinishedAt)
                }
                runCatching { process(jobId) }
                    .onFailure { Log.e(TAG, "job $jobId blew up", it) }
                if (job?.kind == JobKind.YOUTUBE) lastYouTubeFinishedAt = System.currentTimeMillis()
            }
        }
    }

    /**
     * Writes the list shortly after the last change. Progress updates arrive
     * many times a second; one write per burst is plenty, and a kill in the
     * debounce window costs nothing worse than a re-run of the current job.
     */
    private fun scheduleSave() {
        pendingSave?.cancel()
        pendingSave = scope.launch {
            delay(400)
            restored.first { it } // what is on disk has to be read before it is written over
            JobStore.save(context, _jobs.value)
        }
    }

    fun enqueue(
        url: String,
        format: AudioFormat,
        asPodcast: Boolean = false,
        playlistId: String? = null,
        title: String? = null,
        artist: String? = null,
        exactVideo: Boolean = false,
        upgrade: UpgradeOf? = null,
    ): String {
        val trimmed = url.trim()
        // A link that is already in flight (a double tap on Share, or the
        // YouTube app resending it) must not queue the song twice. A finished
        // or failed job is different: sharing it again is how you retry.
        _jobs.value.firstOrNull { it.url == trimmed && !it.stage.isTerminal }
            ?.let { return it.id }
        val id = UUID.randomUUID().toString()
        val job = DownloadJob(
            id = id, url = trimmed, format = format, asPodcast = asPodcast,
            playlistId = playlistId, title = title, artist = artist, exactVideo = exactVideo,
            upgrade = upgrade,
        )
        _jobs.update { it + job }
        scheduleSave()
        queue.trySend(id)
        return id
    }

    /**
     * Imports a YouTube playlist: one song job per entry, in order, all
     * pointing at a new playlist file that fills up as they finish. Songs
     * already in the library are picked up by the normal duplicate check
     * and join the playlist without downloading again.
     */
    suspend fun enqueuePlaylist(
        name: String,
        sourceUrl: String,
        entries: List<YouTubeSearch.Entry>,
        format: AudioFormat,
    ): PlaylistImports.Import {
        val import = PlaylistImports.create(context, name, sourceUrl, entries)
        entries.forEach { entry ->
            enqueue(entry.url, format, playlistId = import.id, title = entry.title, artist = entry.channel)
        }
        return import
    }

    /** Several links at once (a pasted list); returns how many were queued. */
    fun enqueueAll(urls: List<String>, format: AudioFormat): Int {
        urls.forEach { enqueue(it, format) }
        return urls.size
    }

    /** Queues one podcast episode. Returns the existing job when it is already queued. */
    fun enqueueEpisode(podcast: Podcast, episode: Episode): String {
        _jobs.value.firstOrNull { it.episodeGuid == episode.guid && !it.stage.isTerminal }
            ?.let { return it.id }
        val id = UUID.randomUUID().toString()
        val job = DownloadJob(
            id = id,
            url = episode.audioUrl,
            format = AudioFormat.M4A,
            title = episode.title,
            artist = podcast.title,
            kind = JobKind.PODCAST,
            feedUrl = podcast.feedUrl,
            episodeGuid = episode.guid,
        )
        _jobs.update { it + job }
        scheduleSave()
        queue.trySend(id)
        DownloadService.ensureRunning(context)
        return id
    }

    /** Coroutines of podcast downloads in flight, so cancel() can stop them. */
    private val running = java.util.concurrent.ConcurrentHashMap<String, Job>()

    fun cancel(jobId: String) {
        YtDlp.cancel(jobId)
        running[jobId]?.cancel()
        update(jobId) { it.copy(stage = JobStage.Cancelled) }
    }

    fun clearFinished() {
        _jobs.update { jobs -> jobs.filterNot { it.stage.isTerminal } }
        scheduleSave()
    }

    /** Artwork, tags, into Music/Gramophone, remembered. Shared by downloads and "Move to songs". */
    private suspend fun importAsSong(
        jobId: String,
        meta: TrackMetadata,
        audio: File,
        workDir: File,
        format: AudioFormat,
    ) {
        // --- artwork --------------------------------------------------
        update(jobId) { it.copy(stage = JobStage.FindingArtwork) }
        val artwork = ArtworkFinder.find(meta)
        val coverFile = artwork?.let {
            File(workDir, "cover.jpg").apply { writeBytes(it.jpeg) }
        }

        // --- tagging --------------------------------------------------
        update(jobId) { it.copy(stage = JobStage.Tagging) }
        val tagged = Ffmpeg.applyCoverAndTags(
            context = context,
            audio = audio,
            cover = coverFile,
            meta = meta,
            artwork = artwork,
        )

        // --- publish --------------------------------------------------
        update(jobId) { it.copy(stage = JobStage.Importing) }
        val renamed = renameForLibrary(tagged, meta, format)
        val uri = MusicImporter.publish(context, renamed, meta, artwork?.album)
            ?: throw YtDlpFailure("Could not add the file to your music library")

        ImportIndex.record(context, meta.videoId, uri)
        albumOf.remove(jobId)?.let { ImportIndex.record(context, it, uri) }
        update(jobId) { it.copy(stage = JobStage.Done(uri, artwork?.source)) }
        keepVisibleIfLong(uri, meta)
    }

    /**
     * The library filter hides audio over ten minutes (it is usually talk).
     * A long song the user chose to add is not: mark it Keep so the filter
     * leaves it in the library.
     */
    private fun keepVisibleIfLong(uri: Uri, meta: TrackMetadata) {
        if (meta.durationSeconds < (PodcastStore.LONG_AUDIO_MINUTES - 1) * 60) return
        runCatching {
            @Suppress("DEPRECATION")
            val path = context.contentResolver.query(uri, arrayOf(android.provider.MediaStore.MediaColumns.DATA), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: return
            org.akanework.gramophone.extras.filter.FilterStore(context)
                .setManualOverride(path, org.akanework.gramophone.extras.filter.Judgement.MUSIC)
        }.onFailure { Log.w(TAG, "could not mark long song as Keep", it) }
    }

    /**
     * A YouTube episode that is really a song (the OST that went to Podcasts):
     * tag it, put it in the library, and take it out of Podcasts. Runs as a
     * job so the downloader shows it. A YouTube show left with nothing
     * downloaded is removed too — its other listed uploads were never chosen.
     */
    fun moveEpisodeToSongs(podcast: Podcast, episode: Episode): String {
        val store = PodcastStore.get(context)
        val videoId = episode.guid.removePrefix("yt:")
        val id = UUID.randomUUID().toString()
        val job = DownloadJob(
            id = id, url = episode.audioUrl, format = AudioFormat.M4A,
            stage = JobStage.Tagging, title = episode.title, artist = podcast.title, videoId = videoId,
        )
        _jobs.update { it + job }
        scheduleSave()
        scope.launch {
            val workDir = File(context.cacheDir, "ytdlp-work/$id").apply { mkdirs() }
            try {
                // The file check is disk work: here, on IO, not on the tap.
                val file = store.downloadedFile(episode.guid)
                    ?: throw YtDlpFailure("The downloaded file is gone. Download it again first.")
                val audio = File(workDir, "$videoId.${file.extension.ifBlank { "m4a" }}")
                file.copyTo(audio, overwrite = true)
                val meta = MetadataProbe.cleanUp(
                    videoId = videoId, track = null, artist = null, album = null, year = null,
                    duration = episode.durationSeconds, thumbnail = episode.imageUrl,
                    rawTitle = episode.title, uploader = podcast.title,
                )
                val format = AudioFormat.entries.firstOrNull { it.extension == audio.extension } ?: AudioFormat.M4A
                importAsSong(id, meta, audio, workDir, format)
                if (currentStage(id) is JobStage.Done) {
                    file.delete()
                    store.forgetDownload(episode.guid)
                    store.removeEpisode(podcast.feedUrl, episode.guid)
                    val left = store.podcast(podcast.feedUrl)
                    if (left != null && left.feedUrl.startsWith(PodcastStore.YOUTUBE_FEED_PREFIX) &&
                        left.episodes.none { store.downloadedFile(it.guid) != null }
                    ) store.unsubscribe(left.feedUrl)
                }
            } catch (e: Exception) {
                Log.e(TAG, "move to songs failed for ${episode.title}", e)
                update(id) { it.copy(stage = JobStage.Failed(e.message ?: "Could not move it to your songs")) }
            } finally {
                workDir.deleteRecursively()
            }
        }
        return id
    }

    /** Takes a job card off the list for good (a failed or finished one). */
    fun dismiss(jobId: String) {
        val job = _jobs.value.firstOrNull { it.id == jobId } ?: return
        if (!job.stage.isTerminal) return
        _jobs.update { jobs -> jobs.filterNot { it.id == jobId } }
        scheduleSave()
    }

    /** Everything that failed, back into the queue. */
    fun retryAllFailed() {
        _jobs.value.filter { it.stage is JobStage.Failed }.forEach { retry(it.id) }
    }

    /** Only the jobs YouTube's bot check stopped — what new cookies fix. */
    fun retryBotChecked(): Int {
        val blocked = _jobs.value.filter { (it.stage as? JobStage.Failed)?.botCheck == true }
        blocked.forEach { retry(it.id) }
        return blocked.size
    }

    /**
     * The failure card for a yt-dlp error. The bot check gets a message that
     * depends on whether cookies are already in use: without them the fix is
     * to add some; with them, the export has probably expired.
     */
    private fun failedStage(raw: String?, fallback: String? = null): JobStage.Failed {
        if (DownloadError.isBotCheck(raw)) {
            val message = if (Cookies.isSet(context)) {
                "YouTube's bot check stopped this even with your saved cookies. " +
                    "They may have expired: export fresh ones from a signed-in browser " +
                    "and save them from the menu, or wait a few hours."
            } else {
                DownloadError.humanize(raw)
            }
            return JobStage.Failed(message, botCheck = true)
        }
        return JobStage.Failed(fallback ?: DownloadError.humanize(raw))
    }

    /**
     * The pause between consecutive YouTube jobs, from the pacing setting.
     * Counted from when the previous one finished, so a job that was queued
     * while the pause was already running does not wait twice.
     */
    private suspend fun pace(jobId: String, lastFinishedAt: Long) {
        if (lastFinishedAt == 0L) return
        val gap = org.akanework.gramophone.extras.importer.Pacing.read(context).gapSeconds()
        val remaining = gap - (System.currentTimeMillis() - lastFinishedAt) / 1000
        if (remaining <= 0) return
        Log.i(TAG, "pacing: waiting ${remaining}s before the next YouTube job")
        var left = remaining.toInt()
        while (left > 0) {
            if (currentStage(jobId) is JobStage.Cancelled) return
            update(jobId) { it.copy(stage = JobStage.Pacing(left)) }
            delay(1_000)
            left--
        }
        update(jobId) { if (it.stage is JobStage.Pacing) it.copy(stage = JobStage.Queued) else it }
    }

    /**
     * Whether a failure is worth an automatic retry, and if so, schedules it.
     * Three tries with growing pauses; a kill during the pause leaves the job
     * queued on disk, so it runs again on the next start anyway.
     */
    private fun scheduleRetryIfTransient(jobId: String, rawError: String?): Boolean {
        val job = _jobs.value.firstOrNull { it.id == jobId } ?: return false
        if (job.attempts >= MAX_AUTO_RETRIES || !DownloadError.isTransient(rawError)) return false
        val wait = RETRY_BACKOFF_SECONDS[job.attempts.coerceIn(0, RETRY_BACKOFF_SECONDS.lastIndex)]
        Log.i(TAG, "transient failure for ${job.url}, retry ${job.attempts + 1} in ${wait}s")
        update(jobId) { it.copy(stage = JobStage.Retrying(wait, it.attempts + 1)) }
        scope.launch {
            delay(wait * 1_000L)
            val still = _jobs.value.firstOrNull { it.id == jobId } ?: return@launch
            if (still.stage !is JobStage.Retrying) return@launch
            update(jobId) { it.copy(stage = JobStage.Queued, attempts = it.attempts + 1) }
            queue.trySend(jobId)
        }
        return true
    }

    /** Queues a failed or cancelled job again, in place of the old card. */
    fun retry(jobId: String) {
        val old = _jobs.value.firstOrNull { it.id == jobId } ?: return
        if (!old.stage.isTerminal) return
        _jobs.update { jobs -> jobs.filterNot { it.id == jobId } }
        if (old.kind == JobKind.PODCAST) {
            val store = PodcastStore.get(context)
            val podcast = old.feedUrl?.let { store.podcast(it) }
            val episode = old.episodeGuid?.let { store.episode(it) }
            if (podcast != null && episode != null) enqueueEpisode(podcast, episode) else enqueue(old.url, old.format)
        } else {
            enqueue(old.url, old.format, old.asPodcast, old.playlistId, old.title, old.artist, old.exactVideo, old.upgrade)
        }
    }

    // ------------------------------------------------------------------

    private suspend fun process(jobId: String) {
        val job = _jobs.value.firstOrNull { it.id == jobId } ?: return
        if (job.stage is JobStage.Cancelled) return
        if (job.kind == JobKind.PODCAST) {
            processEpisode(job)
            return
        }

        val workDir = File(context.cacheDir, "ytdlp-work/$jobId").apply { mkdirs() }
        try {
            update(jobId) { it.copy(stage = JobStage.Reading) }
            YtDlp.ensureInitialized(context)

            // The bundled yt-dlp is as old as the APK, and YouTube changes
            // underneath it every few months. When the failure is that kind of
            // failure, update once and go again before showing anyone an error;
            // most of the time that is the whole fix.
            val (meta, audio) = try {
                fetch(job, workDir) ?: return
            } catch (e: Exception) {
                val stderr = when (e) {
                    is YoutubeDLException -> e.message
                    is YtDlpFailure -> e.stderr
                    else -> null
                }
                if (!DownloadError.needsUpdate(stderr)) throw e
                // A whole batch failing on the bot check would otherwise ask
                // GitHub for an update once per song; once an hour is plenty.
                if (DownloadError.isBotCheck(stderr) && !YtDlp.updateIsDue(context)) throw e
                Log.i(TAG, "yt-dlp looks stale, updating before retrying ${job.url}")
                update(jobId) { it.copy(stage = JobStage.Updating) }
                val status = runCatching { YtDlp.update(context) }
                    .onFailure { Log.w(TAG, "yt-dlp update failed", it) }
                    .getOrNull()
                if (status != YoutubeDL.UpdateStatus.DONE) throw e
                if (currentStage(jobId) is JobStage.Cancelled) return
                workDir.listFiles()?.forEach { it.delete() }
                update(jobId) { it.copy(stage = JobStage.Reading) }
                fetch(job, workDir) ?: return
            }
            if (currentStage(jobId) is JobStage.Cancelled) return

            if (job.upgrade != null) {
                update(jobId) { it.copy(stage = JobStage.Importing) }
                val uri = LibraryUpgrade.replace(
                    context, job.upgrade.songId, audio, meta.videoId, job.upgrade.reason, job.upgrade.seconds, workDir,
                )
                update(jobId) { it.copy(stage = JobStage.Done(uri, null)) }
                return
            }

            // A long video is not a song. It goes to the Podcasts section:
            // its own storage (never the music library), its chapters kept,
            // resumable playback. Also whenever the user asked for that.
            val longVideo = meta.durationSeconds >= PodcastStore.LONG_AUDIO_MINUTES * 60
            // ...unless it is long *music*: a soundtrack, a mix, a full album.
            val longTalk = longVideo && (Audiobooks.looksLikeOne(meta.rawTitle) || !MetadataProbe.looksLikeMusic(meta))
            if (job.asPodcast || (longTalk && Pacing.longVideosToPodcasts(context))) {
                importAsEpisode(job, meta, audio, workDir)
                return
            }

            importAsSong(jobId, meta, audio, workDir, job.format)
        } catch (e: YoutubeDL.CanceledException) {
            update(jobId) { it.copy(stage = JobStage.Cancelled) }
        } catch (e: YoutubeDLException) {
            // youtubedl-android throws on a non-zero exit rather than returning
            // it, with yt-dlp's whole stderr as the message. Seen on a device:
            // without this branch the card shows a Python traceback.
            Log.e(TAG, "import failed for ${job.url}", e)
            if (!scheduleRetryIfTransient(jobId, e.message)) {
                update(jobId) { it.copy(stage = failedStage(e.message)) }
            }
        } catch (e: Exception) {
            Log.e(TAG, "import failed for ${job.url}", e)
            val raw = (e as? YtDlpFailure)?.stderr ?: e.message
            if (!scheduleRetryIfTransient(jobId, raw)) {
                update(jobId) {
                    it.copy(stage = failedStage(raw, fallback = e.message ?: e::class.java.simpleName))
                }
            }
        } finally {
            // Keep the .part when a retry is pending; yt-dlp resumes from it.
            if (currentStage(jobId) !is JobStage.Retrying) workDir.deleteRecursively()
            // A playlist import gains a song (new or already in the library).
            val done = currentStage(jobId) as? JobStage.Done
            val playlistId = job.playlistId
            if (playlistId != null && done != null && !done.podcast) {
                scope.launch { runCatching { PlaylistImports.rebuild(context, playlistId) } }
            }
        }
    }

    /**
     * A YouTube download that is a podcast episode rather than a song: the
     * channel becomes the show, the video its episode, chapters and all. A
     * part of a saved audiobook goes to its place in the book, and an upload
     * that calls itself an audiobook becomes one. The file lives under the
     * app's Podcasts directory and the song library never sees it.
     */
    private suspend fun importAsEpisode(job: DownloadJob, meta: TrackMetadata, audio: File, workDir: File) {
        val jobId = job.id
        val store = PodcastStore.get(context)
        store.loaded.first { it }
        val guid = "yt:${meta.videoId}"
        val channel = meta.channel ?: meta.artist ?: "YouTube"
        val book = store.bookWith(guid)
        val asBook = book != null || (store.episode(guid) == null && Audiobooks.looksLikeOne(meta.rawTitle))
        val feedUrl = when {
            book != null -> book.feedUrl
            asBook -> Audiobooks.FEED_PREFIX + meta.videoId
            else -> PodcastStore.YOUTUBE_FEED_PREFIX + (meta.channelId ?: channel)
        }
        val show = store.podcast(feedUrl) ?: Podcast(
            feedUrl = feedUrl,
            title = if (asBook) meta.rawTitle else channel,
            author = channel.takeIf { asBook },
            imageUrl = meta.thumbnailUrl,
            description = null,
            episodes = emptyList(),
            refreshedAt = System.currentTimeMillis(),
        )
        update(jobId) { it.copy(stage = JobStage.FindingArtwork) }
        val artwork = ArtworkFinder.thumbnailOnly(meta)
        val coverFile = artwork?.let { File(workDir, "cover.jpg").apply { writeBytes(it.jpeg) } }

        update(jobId) { it.copy(stage = JobStage.Tagging) }
        val tagged = Ffmpeg.applyCoverAndTags(
            context = context,
            audio = audio,
            cover = coverFile,
            meta = meta.copy(title = meta.rawTitle, artist = channel, album = show.title),
            artwork = artwork,
        )

        update(jobId) { it.copy(stage = JobStage.Importing) }
        // What was known about it before stays: its views, chapters from its description.
        val listed = show.episodes.firstOrNull { it.guid == guid }
        val episode = Episode(
            guid = guid,
            feedUrl = feedUrl,
            title = listed?.title ?: meta.rawTitle,
            audioUrl = YouTubeItem.videoUrl(meta.videoId),
            // The parts of a book are in the order of the story, and none of them is news.
            publishedAt = if (asBook) 0 else meta.uploadedAt.takeIf { it > 0 } ?: System.currentTimeMillis(),
            durationSeconds = meta.durationSeconds.takeIf { it > 0 } ?: listed?.durationSeconds ?: 0,
            imageUrl = meta.thumbnailUrl ?: listed?.imageUrl,
            description = listed?.description,
            chapters = meta.chapters.ifEmpty { listed?.chapters.orEmpty() },
            source = EpisodeSource.YOUTUBE,
            views = listed?.views,
        )
        val target = store.targetFile(show, episode).let { wanted ->
            // Keep the extension yt-dlp produced (m4a/opus/mp3), not the URL's.
            File(wanted.parentFile, wanted.nameWithoutExtension + "." + tagged.extension.ifBlank { job.format.extension })
        }
        withContext(Dispatchers.IO) {
            target.parentFile?.mkdirs()
            if (target.exists()) target.delete()
            if (!tagged.renameTo(target)) {
                tagged.copyTo(target, overwrite = true)
                tagged.delete()
            }
        }
        when {
            listed != null -> store.updateEpisode(guid) { episode.copy(feedUrl = it.feedUrl, publishedAt = it.publishedAt) }
            asBook -> store.subscribe(show.copy(episodes = listOf(episode)))
            else -> store.upsertEpisode(show, episode)
        }
        store.recordDownload(episode.guid, target)
        ImportIndex.record(context, meta.videoId, Uri.fromFile(target))
        // A channel seen for the first time gets its avatar and its latest
        // uploads (listed, not downloaded) in the background.
        store.podcast(feedUrl)?.takeIf {
            !asBook && org.akanework.gramophone.extras.podcast.YouTubeChannels.needsAvatar(it.imageUrl)
        }?.let { fresh ->
            scope.launch { runCatching { org.akanework.gramophone.extras.podcast.YouTubeChannels.refresh(context, fresh) } }
        }
        update(jobId) {
            it.copy(
                title = episode.title,
                artist = channel,
                stage = JobStage.Done(
                    Uri.fromFile(target), null,
                    podcast = true, chapters = episode.chapters.size, episodeGuid = episode.guid, book = asBook,
                ),
            )
        }
    }

    /**
     * A podcast episode: plain HTTP into the app's own Podcasts directory
     * (never MediaStore, so it stays out of the music library), resumable
     * through EpisodeDownloader's .part file.
     */
    private suspend fun processEpisode(job: DownloadJob) {
        val jobId = job.id
        val store = PodcastStore.get(context)
        // On a resume after process death this runs before the store has read
        // its file; looking the episode up then would wrongly fail the job.
        store.loaded.first { it }
        val podcast = job.feedUrl?.let { store.podcast(it) }
        val episode = job.episodeGuid?.let { store.episode(it) }
        if (podcast == null || episode == null) {
            update(jobId) { it.copy(stage = JobStage.Failed("This episode is no longer in your subscriptions.")) }
            return
        }
        // Poster: the episode's own image if it has one, else the show's.
        val imageUrl = episode.imageUrl ?: podcast.imageUrl
        if (imageUrl != null) {
            val thumb = File(context.cacheDir, "ytdlp-thumbs/podcast-${imageUrl.hashCode()}.jpg")
            if (!thumb.isFile) {
                PodcastSearch.Http.bytes(imageUrl)?.let { bytes ->
                    runCatching { thumb.parentFile?.mkdirs(); thumb.writeBytes(bytes) }
                }
            }
            if (thumb.isFile) update(jobId) { it.copy(thumbnail = thumb) }
        }

        val target = store.targetFile(podcast, episode)
        if (target.isFile && target.length() > 0) {
            store.recordDownload(episode.guid, target)
            update(jobId) { it.copy(stage = JobStage.Done(Uri.fromFile(target), null, alreadyImported = true)) }
            return
        }

        update(jobId) { it.copy(stage = JobStage.Downloading(0f, 0)) }
        val started = System.currentTimeMillis()
        var lastPercent = -1
        val worker = scope.launch {
            try {
                EpisodeDownloader.download(episode.audioUrl, target) { p ->
                    val percent = p.percent.toInt()
                    if (percent != lastPercent) {
                        lastPercent = percent
                        val elapsed = (System.currentTimeMillis() - started) / 1000.0
                        val rate = if (elapsed > 0) p.bytes / elapsed else 0.0
                        val eta = if (rate > 0 && p.total > 0) ((p.total - p.bytes) / rate).toLong() else 0L
                        update(jobId) { current ->
                            if (current.stage is JobStage.Cancelled) current
                            else current.copy(stage = JobStage.Downloading(p.percent, eta))
                        }
                    }
                }
                store.recordDownload(episode.guid, target)
                update(jobId) { it.copy(stage = JobStage.Done(Uri.fromFile(target), null)) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                update(jobId) { it.copy(stage = JobStage.Cancelled) }
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "episode download failed for ${episode.audioUrl}", e)
                if (!scheduleRetryIfTransient(jobId, e.message)) {
                    update(jobId) {
                        it.copy(stage = JobStage.Failed(e.message?.let { m -> "Download failed: $m" } ?: "Download failed."))
                    }
                }
            }
        }
        running[jobId] = worker
        try {
            worker.join()
        } finally {
            running.remove(jobId)
        }
    }

    /**
     * The yt-dlp half of a job: read the tags, then download the audio into
     * [workDir]. Everything after this (artwork, tagging, publishing) is ours
     * and does not depend on YouTube cooperating.
     */
    private suspend fun fetch(job: DownloadJob, workDir: File): Pair<TrackMetadata, File>? {
        val jobId = job.id
        if (job.upgrade != null) LibraryUpgrade.requireAccess(context, job.upgrade.songId)
        val asked = MetadataProbe.probe(job.url, Cookies.path(context))
        val album = if (wantsAlbumVersion(job, asked)) AlbumVersion.find(asked) else null
        val meta = if (album != null) AlbumVersion.describe(asked, album) else asked
        update(jobId) {
            // An upgrade keeps the name the song has in the library.
            if (job.upgrade != null) it.copy(videoId = meta.videoId)
            else it.copy(title = meta.title, artist = meta.artist, videoId = meta.videoId, albumVersion = album != null)
        }

        // The card's poster. Small, cached per video, and not worth failing
        // the job over.
        val thumb = File(context.cacheDir, "ytdlp-thumbs/${meta.videoId}.jpg")
        if (!thumb.isFile && meta.videoId.isNotBlank()) {
            ArtworkFinder.fetchThumbnail(meta)?.let { bytes ->
                runCatching {
                    thumb.parentFile?.mkdirs()
                    thumb.writeBytes(bytes)
                }
            }
        }
        if (thumb.isFile) update(jobId) { it.copy(thumbnail = thumb) }

        // Sharing the same video twice used to produce "Song (1).m4a". If a
        // previous import of it is still in the library, say so and stop.
        val have = if (job.upgrade != null) null
        else ImportIndex.find(context, meta.videoId) ?: ImportIndex.find(context, asked.videoId)
        have?.let { existing ->
            // Playlists look songs up by the video they list.
            ImportIndex.record(context, asked.videoId, existing)
            update(jobId) {
                it.copy(stage = JobStage.Done(existing, null, alreadyImported = true))
            }
            return null
        }

        if (album == null) return meta to download(job, job.url, workDir)
        return try {
            (meta to download(job, album.url, workDir)).also { albumOf[jobId] = asked.videoId }
        } catch (e: YoutubeDLException) {
            // Not released in this country, taken down since: the video still
            // works. Anything that would fail the video too is passed on.
            if (DownloadError.isBotCheck(e.message) || DownloadError.isTransient(e.message)) throw e
            Log.w(TAG, "album version ${album.videoId} failed, using the video", e)
            workDir.listFiles()?.forEach { it.delete() }
            update(jobId) {
                it.copy(title = asked.title, artist = asked.artist, videoId = asked.videoId, albumVersion = false)
            }
            asked to download(job, job.url, workDir)
        }
    }

    /** Which video each album download stands in for, so sharing that video again is recognised. */
    private val albumOf = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun wantsAlbumVersion(job: DownloadJob, meta: TrackMetadata): Boolean =
        !job.exactVideo && !job.asPodcast && job.upgrade == null && Pacing.preferAlbumVersion(context) &&
            meta.durationSeconds < PodcastStore.LONG_AUDIO_MINUTES * 60

    /** Runs yt-dlp on [url] and returns the audio file it leaves in [workDir]. */
    private fun download(job: DownloadJob, url: String, workDir: File): File {
        val jobId = job.id
        update(jobId) { it.copy(stage = JobStage.Downloading(0f, 0)) }
        val pacing = org.akanework.gramophone.extras.importer.Pacing.read(context)
        val request = YoutubeDLRequest(url)
            .addOption("--no-playlist")
            .addOption("--ignore-config")
            .addOption("--no-mtime")
            .addOption("--newline")
            .addOption("--retries", "3")
            .addOption("--fragment-retries", "3")
            .apply {
                // The user's YouTube login, when they have saved one. See Cookies.
                Cookies.path(context)?.let { addOption("--cookies", it) }
            }
            .apply {
                // yt-dlp's own randomised pause before the media download and
                // between its metadata requests: the same trick as the gap
                // between jobs, one level down.
                if (pacing.requestSleep > 0) {
                    addOption("--sleep-requests", pacing.requestSleep.toString())
                    addOption("--sleep-interval", (pacing.requestSleep * 2).toString())
                    addOption("--max-sleep-interval", (pacing.requestSleep * 6).toString())
                }
            }
            .addOption("-f", job.format.selector)
            .addOption("-x")
            .addOption("--audio-format", job.format.id)
            .addOption("--audio-quality", "0")
            // yt-dlp writes its own tags with its own ffmpeg here. If our
            // artwork pass later fails, the file still arrives tagged.
            .addOption("--embed-metadata")
            .addOption("-o", File(workDir, "%(id)s.%(ext)s").absolutePath)

        var lastPublishedPercent = -1
        val response = YoutubeDL.getInstance().execute(request, jobId) { progress, eta, _ ->
            val clamped = progress.coerceIn(0f, 100f)
            // yt-dlp reports far more often than anything downstream can
            // use, and every emission re-renders the list and the
            // notification. Whole percent steps are plenty.
            if (clamped.toInt() != lastPublishedPercent) {
                lastPublishedPercent = clamped.toInt()
                update(jobId) { current ->
                    if (current.stage is JobStage.Cancelled) current
                    else current.copy(stage = JobStage.Downloading(clamped, eta))
                }
            }
        }
        if (response.exitCode != 0) {
            throw YtDlpFailure(DownloadError.humanize(response.err))
        }

        return pickOutput(workDir.listFiles()?.toList().orEmpty(), job.format.extension)
            ?: throw YtDlpFailure("yt-dlp reported success but produced no file")
    }

    /** `Artist - Title.m4a`, sanitised for FAT-style filesystems. */
    private suspend fun renameForLibrary(
        file: File,
        meta: TrackMetadata,
        format: AudioFormat,
    ): File = withContext(Dispatchers.IO) {
        val safe = meta.displayName
            .replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_")
            .trim()
            .take(120)
            .ifBlank { meta.videoId.ifBlank { "track" } }
        val target = File(file.parentFile, "$safe.${file.extension.ifBlank { format.extension }}")
        if (file.renameTo(target)) target else file
    }

    private fun currentStage(jobId: String) = _jobs.value.firstOrNull { it.id == jobId }?.stage

    /**
     * Atomically rewrites one job.
     *
     * yt-dlp delivers progress on its own reader thread while the queue worker
     * is also mutating the list, so a plain `value = value.map { }` would be a
     * read-modify-write race that silently loses updates. [update] retries on
     * conflict.
     */
    private fun update(jobId: String, transform: (DownloadJob) -> DownloadJob) {
        _jobs.update { jobs -> jobs.map { if (it.id == jobId) transform(it) else it } }
        scheduleSave()
    }

    companion object {
        private const val TAG = "DownloadRepository"
        private const val MAX_AUTO_RETRIES = 3
        private val RETRY_BACKOFF_SECONDS = intArrayOf(15, 45, 120)

        /**
         * Picks the audio file yt-dlp produced.
         *
         * Taking simply the largest file was wrong: when the format selector falls
         * back to `best`, yt-dlp downloads a full video and extracts the audio from
         * it, and for a moment the video is both present and much larger. Matching
         * the extension we asked for avoids importing a video file. Partial
         * downloads are excluded outright — a `.part` left behind means the
         * transfer did not finish, and importing it would produce a truncated song.
         */
        internal fun pickOutput(files: List<File>, expectedExtension: String): File? {
            val usable = files.filter {
                it.isFile && it.length() > 0 &&
                    !it.name.endsWith(".part") && !it.name.endsWith(".ytdl")
            }
            return usable.firstOrNull { it.extension.equals(expectedExtension, ignoreCase = true) }
                ?: usable.maxByOrNull { it.length() }
        }

        /** What was saved last time plus what was [added] since, which wins over the same link still waiting in [saved]. */
        internal fun joined(saved: List<DownloadJob>, added: List<DownloadJob>): List<DownloadJob> =
            saved.filterNot { old -> !old.stage.isTerminal && added.any { it.url == old.url } } + added

        @Volatile
        private var instance: DownloadRepository? = null

        fun get(context: Context): DownloadRepository =
            instance ?: synchronized(this) {
                instance ?: DownloadRepository(context.applicationContext).also { instance = it }
            }

        /**
         * Called from Application.onCreate. Cheap when nothing was
         * interrupted: one small file read on the IO dispatcher. When
         * something was, the repository comes up and carries on.
         */
        fun resumeOnStartup(context: Context) {
            val app = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                if (JobStore.load(app).any { !it.stage.isTerminal }) get(app)
            }
        }
    }
}
