/*
 *     Copyright (C) 2026 Gramophone extras contributors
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

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Everything the podcast and audiobook features remember, in two JSON files.
 *
 *  - The shows and books, each with its episodes (a show's newest 300), and
 *    where each downloaded one lives on disk. Written when one of them changes.
 *  - How far into each episode the user got. Written every few seconds while
 *    one plays, which is why it is a small file of its own.
 *
 * Episode files live under the app's external files dir, which MediaStore
 * never indexes, so they stay out of the music library. All writing is on IO.
 */
class PodcastStore private constructor(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    // Lazy: filesDir touches the disk, and the store is first created on the
    // main thread by a Compose screen. Every user of it runs on IO.
    private val file by lazy { File(context.filesDir, FILE) }
    private val positionsFile by lazy { File(context.filesDir, POSITIONS_FILE) }

    private val _podcasts = MutableStateFlow<List<Podcast>>(emptyList())
    val podcasts: StateFlow<List<Podcast>> = _podcasts.asStateFlow()

    /** guid → absolute path of the downloaded file. */
    private val _downloads = MutableStateFlow<Map<String, String>>(emptyMap())
    val downloads: StateFlow<Map<String, String>> = _downloads.asStateFlow()

    /** guid → last playback position, ms. */
    private val _positions = MutableStateFlow<Map<String, Long>>(emptyMap())
    val positions: StateFlow<Map<String, Long>> = _positions.asStateFlow()

    /** When each episode was last listened to; orders "Continue listening". */
    private val _playedAt = MutableStateFlow<Map<String, Long>>(emptyMap())
    val playedAt: StateFlow<Map<String, Long>> = _playedAt.asStateFlow()

    /** Whether the user wants audiobooks to stay in Podcasts. Null until the store has been read. */
    private val _booksLeft = MutableStateFlow<Boolean?>(null)
    val booksLeftInPodcasts: StateFlow<Boolean?> = _booksLeft.asStateFlow()

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    init {
        scope.launch { lock.withLock { load() }; _loaded.value = true }
    }

    // ------------------------------------------------------------------

    /** Adds a show or a book, or puts it in place of the one with the same address. */
    fun subscribe(podcast: Podcast) {
        val most = if (podcast.isBook) Audiobooks.MAX_PARTS else MAX_EPISODES
        val show = podcast.copy(episodes = podcast.episodes.take(most))
        _podcasts.update { list ->
            if (list.none { it.feedUrl == show.feedUrl }) list + show
            else list.map { if (it.feedUrl == show.feedUrl) show else it }
        }
        persist()
    }

    /**
     * What a feed lists now. A show that was removed while it was being asked
     * for does not come back, and what the feed no longer lists stays as long
     * as it is on the phone or half heard.
     */
    fun refreshed(show: Podcast) {
        val listed = show.episodes.mapTo(HashSet()) { it.guid }
        _podcasts.update { list ->
            list.map { old ->
                if (old.feedUrl != show.feedUrl) return@map old
                val kept = old.episodes.filter { e ->
                    e.guid !in listed && (e.guid in _downloads.value || (position(e.guid) > 0 && !isFinished(e)))
                }
                show.copy(episodes = (show.episodes.take(MAX_EPISODES) + kept).sortedByDescending { it.publishedAt })
            }
        }
        persist()
    }

    fun unsubscribe(feedUrl: String) {
        _podcasts.update { list -> list.filterNot { it.feedUrl == feedUrl } }
        persist()
    }

    fun podcast(feedUrl: String): Podcast? = _podcasts.value.firstOrNull { it.feedUrl == feedUrl }

    /** The book that has this episode as a part. */
    fun bookWith(guid: String): Podcast? = _podcasts.value.firstOrNull { p -> p.isBook && p.episodes.any { it.guid == guid } }

    /** Changes an episode wherever it is listed, for what is only found out later. */
    fun updateEpisode(guid: String, change: (Episode) -> Episode) {
        if (_podcasts.value.none { p -> p.episodes.any { it.guid == guid } }) return
        _podcasts.update { list ->
            list.map { p ->
                if (p.episodes.none { it.guid == guid }) p
                else p.copy(episodes = p.episodes.map { if (it.guid == guid) change(it) else it })
            }
        }
        persist()
    }

    fun leaveBooksInPodcasts() {
        _booksLeft.value = true
        persist()
    }

    /** Files an episode as a book of its own. */
    fun moveToBooks(show: Podcast, episode: Episode) {
        subscribe(Audiobooks.book(show, episode))
        removeEpisode(show.feedUrl, episode.guid)
    }

    /** The other way round: its parts become episodes of the channel they are from. */
    fun moveToPodcasts(book: Podcast) {
        val channel = book.author ?: book.title
        val feedUrl = YOUTUBE_FEED_PREFIX + channel
        book.episodes.forEach { part ->
            upsertEpisode(Podcast(feedUrl, channel, null, book.imageUrl, null, emptyList(), 0), part.copy(feedUrl = feedUrl))
        }
        unsubscribe(book.feedUrl)
    }

    /**
     * Adds one episode to a show, creating the show when it is new. Used for
     * YouTube videos, where "the show" is the channel.
     */
    fun upsertEpisode(show: Podcast, episode: Episode) {
        _podcasts.update { list ->
            val existing = list.firstOrNull { it.feedUrl == show.feedUrl }
            val merged = if (existing == null) {
                show.copy(episodes = listOf(episode))
            } else {
                existing.copy(
                    imageUrl = existing.imageUrl ?: show.imageUrl,
                    episodes = (listOf(episode) + existing.episodes.filterNot { it.guid == episode.guid })
                        .sortedByDescending { it.publishedAt }
                        .take(MAX_EPISODES),
                )
            }
            list.filterNot { it.feedUrl == show.feedUrl } + merged
        }
        persist()
    }

    fun removeEpisode(feedUrl: String, guid: String) {
        _podcasts.update { list ->
            list.map { p ->
                if (p.feedUrl != feedUrl) p else p.copy(episodes = p.episodes.filterNot { it.guid == guid })
            }.filterNot { it.episodes.isEmpty() && (it.isBook || it.feedUrl.startsWith(YOUTUBE_FEED_PREFIX)) }
        }
        persist()
    }

    fun episode(guid: String): Episode? =
        _podcasts.value.asSequence().flatMap { it.episodes.asSequence() }.firstOrNull { it.guid == guid }

    fun downloadedFile(guid: String): File? =
        _downloads.value[guid]?.let(::File)?.takeIf { it.isFile }

    fun recordDownload(guid: String, file: File) {
        _downloads.update { it + (guid to file.absolutePath) }
        persist()
    }

    fun forgetDownload(guid: String) {
        _downloads.update { it - guid }
        persist()
    }

    /** Deletes the files of these episodes. They stay listed. */
    suspend fun deleteDownloads(episodes: List<Episode>) {
        val guids = episodes.mapTo(HashSet()) { it.guid }
        withContext(Dispatchers.IO) { guids.forEach { downloadedFile(it)?.delete() } }
        _downloads.update { it - guids }
        persist()
    }

    fun position(guid: String): Long = _positions.value[guid] ?: 0L

    fun savePosition(guid: String, positionMs: Long) {
        val rounded = (positionMs / 1000) * 1000
        if (_positions.value[guid] == rounded) return
        _positions.update { it + (guid to rounded) }
        _playedAt.update { it + (guid to System.currentTimeMillis()) }
        persistPositions()
    }

    /** Forgets where somebody was in these episodes. */
    fun forgetPlaces(episodes: List<Episode>) {
        val guids = episodes.mapTo(HashSet()) { it.guid }
        _positions.update { it - guids }
        _playedAt.update { it - guids }
        persistPositions()
    }

    data class StorageStats(val bytes: Long, val count: Int, val finishedBytes: Long, val finishedCount: Int)

    /** What downloaded episodes take on disk, and how much of it is already listened to. */
    suspend fun storageStats(): StorageStats = kotlinx.coroutines.withContext(Dispatchers.IO) {
        var bytes = 0L; var count = 0; var finishedBytes = 0L; var finishedCount = 0
        for ((guid, path) in _downloads.value) {
            val size = File(path).takeIf { it.isFile }?.length() ?: continue
            bytes += size; count++
            val episode = episode(guid)
            if (episode != null && isFinished(episode)) { finishedBytes += size; finishedCount++ }
        }
        StorageStats(bytes, count, finishedBytes, finishedCount)
    }

    /**
     * Deletes the files of episodes that were listened to the end. RSS
     * episodes stay listed (they can stream); YouTube ones stay listed with
     * a Download button. Returns the bytes freed.
     */
    suspend fun deleteFinishedDownloads(): Long = kotlinx.coroutines.withContext(Dispatchers.IO) {
        var freed = 0L
        for ((guid, path) in _downloads.value) {
            val episode = episode(guid) ?: continue
            if (!isFinished(episode)) continue
            val file = File(path)
            val size = file.length()
            if (!file.exists() || file.delete()) {
                freed += size
                forgetDownload(guid)
            }
        }
        freed
    }

    fun isFinished(episode: Episode): Boolean = episode.isFinishedAt(position(episode.guid))

    /**
     * Long audio already on the phone — audiobooks, mixes, recorded talks —
     * as a virtual show, read fresh from MediaStore. These play straight from
     * their content URI and are never persisted here.
     */
    suspend fun localLongAudio(minMinutes: Int = LONG_AUDIO_MINUTES): Podcast? =
        withContext(Dispatchers.IO) {
            val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                @Suppress("DEPRECATION")
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            }
            val projection = arrayOf(
                MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.DATE_ADDED,
            )
            val episodes = mutableListOf<Episode>()
            runCatching {
                context.contentResolver.query(
                    uri, projection, "${MediaStore.Audio.Media.DURATION} >= ?",
                    arrayOf((minMinutes * 60_000L).toString()), "${MediaStore.Audio.Media.DATE_ADDED} DESC",
                )?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                    val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                    val durCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                    val addedCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                    while (c.moveToNext()) {
                        val id = c.getLong(idCol)
                        val item = ContentUris.withAppendedId(uri, id)
                        episodes += Episode(
                            guid = "local:$id",
                            feedUrl = LOCAL_FEED,
                            title = c.getString(titleCol) ?: "Untitled",
                            audioUrl = item.toString(),
                            publishedAt = c.getLong(addedCol) * 1000,
                            durationSeconds = (c.getLong(durCol) / 1000).toInt(),
                            imageUrl = null,
                            description = c.getString(artistCol)?.takeIf { it.isNotBlank() && it != "<unknown>" },
                            source = EpisodeSource.LOCAL,
                        )
                    }
                }
            }.onFailure { Log.w(TAG, "could not list long audio", it) }
            if (episodes.isEmpty()) null
            else Podcast(LOCAL_FEED, "On this phone", null, null, null, episodes, System.currentTimeMillis())
        }

    /** Where an episode's file goes. Show and title become safe path segments. */
    fun targetFile(podcast: Podcast, episode: Episode): File {
        val root = context.getExternalFilesDir("Podcasts") ?: File(context.filesDir, "Podcasts")
        val show = File(root, safe(podcast.title))
        // Parts of a book can all be called the same.
        val number = if (podcast.isBook && podcast.episodes.size > 1) "%03d ".format(podcast.episodes.indexOfFirst { it.guid == episode.guid } + 1) else ""
        return File(show, "$number${safe(episode.title)}.${episode.extension}")
    }

    // ------------------------------------------------------------------

    private fun persist() = write({ file }) {
        JSONObject()
            .put("podcasts", JSONArray().also { arr -> _podcasts.value.forEach { arr.put(podcastJson(it)) } })
            .put("downloads", JSONObject(_downloads.value))
            .put("booksLeft", _booksLeft.value == true)
    }

    private fun persistPositions() = write({ positionsFile }, ::positionsJson)

    private fun positionsJson() =
        JSONObject().put("positions", JSONObject(_positions.value)).put("playedAt", JSONObject(_playedAt.value))

    private fun write(file: () -> File, content: () -> JSONObject) {
        scope.launch {
            loaded.first { it } // what is on disk has to be read before it is written over
            lock.withLock { writeNow(file(), content()) }
        }
    }

    private fun writeNow(file: File, content: JSONObject) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        runCatching {
            tmp.writeText(content.toString())
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }.onFailure { Log.w(TAG, "could not write ${file.name}", it) }
    }

    /** What is in a file; one that cannot be read is put aside, not written over. */
    private fun read(file: File): JSONObject? {
        if (!file.isFile) return null
        return runCatching { JSONObject(file.readText()) }.onFailure {
            Log.w(TAG, "could not read ${file.name}, starting empty", it)
            file.renameTo(File(file.parentFile, file.name + ".unreadable"))
        }.getOrNull()
    }

    private fun load() {
        val root = read(file)
        _booksLeft.compareAndSet(null, root?.optBoolean("booksLeft") == true)
        // Up to 0.4.0 the positions were in the same file as the shows, which
        // the next change to a show writes without them. A backup from then
        // has them there as well.
        val separate = read(positionsFile)
        fun numbers(name: String): Map<String, Long> = listOfNotNull(root, separate).fold(emptyMap()) { all, places ->
            all + places.optJSONObject(name)?.let { o -> o.keys().asSequence().associateWith { o.optLong(it) } }.orEmpty()
        }
        // Joined, not replaced: something may have been added in the meantime.
        _positions.update { numbers("positions") + it }
        _playedAt.update { numbers("playedAt") + it }
        if (root?.has("positions") == true) writeNow(positionsFile, positionsJson())
        if (root == null) return
        runCatching {
            val podcasts = root.optJSONArray("podcasts")?.let { arr ->
                (0 until arr.length()).mapNotNull { i -> podcastFrom(arr.getJSONObject(i)) }
            }.orEmpty()
            val downloads = root.optJSONObject("downloads")?.let { o ->
                o.keys().asSequence().associateWith { o.getString(it) }
            }.orEmpty()
            _podcasts.update { added -> podcasts.filterNot { old -> added.any { it.feedUrl == old.feedUrl } } + added }
            _downloads.update { downloads + it }
        }.onFailure { Log.w(TAG, "could not read ${file.name}, starting empty", it) }
    }

    private fun podcastJson(p: Podcast) = JSONObject().apply {
        put("feedUrl", p.feedUrl)
        put("title", p.title)
        put("author", p.author)
        put("imageUrl", p.imageUrl)
        put("description", p.description)
        put("refreshedAt", p.refreshedAt)
        put("episodes", JSONArray().also { arr ->
            p.episodes.forEach { e ->
                arr.put(JSONObject().apply {
                    put("guid", e.guid)
                    put("title", e.title)
                    put("audioUrl", e.audioUrl)
                    put("publishedAt", e.publishedAt)
                    put("durationSeconds", e.durationSeconds)
                    put("imageUrl", e.imageUrl)
                    put("description", e.description)
                    put("source", e.source)
                    put("views", e.views)
                    if (e.chapters.isNotEmpty()) {
                        put("chapters", JSONArray().also { ch ->
                            e.chapters.forEach { c ->
                                ch.put(JSONObject().apply { put("title", c.title); put("startMs", c.startMs); put("endMs", c.endMs) })
                            }
                        })
                    }
                })
            }
        })
    }

    private fun podcastFrom(o: JSONObject): Podcast? {
        val feedUrl = o.optString("feedUrl").ifBlank { return null }
        val episodes = o.optJSONArray("episodes")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val e = arr.getJSONObject(i)
                val guid = e.optString("guid").ifBlank { return@mapNotNull null }
                Episode(
                    guid = guid,
                    feedUrl = feedUrl,
                    title = e.optString("title"),
                    audioUrl = e.optString("audioUrl"),
                    publishedAt = e.optLong("publishedAt"),
                    durationSeconds = e.optInt("durationSeconds"),
                    imageUrl = e.optString("imageUrl").takeIf { it.isNotBlank() },
                    description = e.optString("description").takeIf { it.isNotBlank() },
                    source = e.optString("source").ifBlank { EpisodeSource.RSS },
                    views = e.optLong("views").takeIf { it > 0 },
                    chapters = e.optJSONArray("chapters")?.let { ch ->
                        (0 until ch.length()).map { j ->
                            val c = ch.getJSONObject(j)
                            Chapter(c.optString("title"), c.optLong("startMs"), c.optLong("endMs"))
                        }
                    }.orEmpty(),
                )
            }
        }.orEmpty().distinctBy { it.guid } // saved before the parser saw to it
        return Podcast(
            feedUrl = feedUrl,
            title = o.optString("title").ifBlank { feedUrl },
            author = o.optString("author").takeIf { it.isNotBlank() },
            imageUrl = o.optString("imageUrl").takeIf { it.isNotBlank() },
            description = o.optString("description").takeIf { it.isNotBlank() },
            episodes = episodes,
            refreshedAt = o.optLong("refreshedAt"),
        )
    }

    companion object {
        private const val TAG = "PodcastStore"
        const val FILE = "extras_podcasts.json"
        const val POSITIONS_FILE = "extras_podcast_positions.json"
        private const val MAX_EPISODES = 300
        /** Anything this long is not a song; see the filter's long-audio rule. */
        const val LONG_AUDIO_MINUTES = 10
        const val LOCAL_FEED = "local:long-audio"
        const val YOUTUBE_FEED_PREFIX = "yt:channel:"

        @Volatile
        private var instance: PodcastStore? = null

        fun get(context: Context): PodcastStore =
            instance ?: synchronized(this) {
                instance ?: PodcastStore(context.applicationContext).also { instance = it }
            }

        /** FAT-safe, bounded, never empty. */
        internal fun safe(name: String): String {
            val cleaned = name.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .trimEnd('.')
            return cleaned.take(80).ifBlank { "untitled" }
        }
    }
}
