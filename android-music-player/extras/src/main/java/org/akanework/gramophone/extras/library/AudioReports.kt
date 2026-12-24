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

package org.akanework.gramophone.extras.library

import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.os.PowerManager
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.akanework.gramophone.extras.filter.FilterStore
import org.akanework.gramophone.extras.importer.Ffmpeg
import org.akanework.gramophone.extras.importer.YtDlp
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors

/**
 * Listens to every song in the library once, in the background, and remembers
 * how loud it is and how good it is. "Same volume" and "Upgrade my library"
 * both work from this.
 *
 * Song files are only ever read. One song takes a few seconds on one slow,
 * low-priority thread; new songs are picked up as they arrive, the ones about
 * to play go first, and nothing runs while the phone saves power, unless
 * somebody waits for it.
 *
 * Lookups touch the disk the first time: never call them on the main thread.
 */
object AudioReports {

    private const val TAG = "AudioReports"
    private const val FILE = "extras_audio_reports.json"
    private const val CUT_SECONDS = 12
    private const val LONGEST_MS = 90 * 60_000L

    private const val START_DELAY_MS = 8_000L
    private const val SETTLE_MS = 3_000L
    private const val PAUSE_MS = 200L
    private const val SAVE_EVERY = 10

    /** 0 of 0 until the first look at the library, some seconds after the app started. */
    data class Progress(val measured: Int, val total: Int) {
        val done: Boolean get() = total > 0 && measured >= total
    }

    /** [stamp] changes when the file does; [report] is null when the file could not be read. */
    internal class Entry(val stamp: String, val report: AudioReport?)

    private class Song(val id: Long, val path: String, val durationSec: Double, val stamp: String)

    private val _progress = MutableStateFlow(Progress(0, 0))
    val progress: StateFlow<Progress> = _progress.asStateFlow()

    private val lock = Any()
    private var loaded = false
    private var started = false
    private val entries = HashMap<Long, Entry>()

    private val wanted = ConcurrentLinkedQueue<Long>()
    private val awaited = MutableStateFlow(false)
    private val pokes = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(
        SupervisorJob() + Executors.newSingleThreadExecutor { work ->
            Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); work.run() }, "audio-reports")
        }.asCoroutineDispatcher(),
    )

    /** What is known about the song with this MediaStore id, or null when it has not been measured. */
    fun of(context: Context, id: Long): AudioReport? = synchronized(lock) {
        load(context.applicationContext)
        entries[id]?.report
    }

    /** The library's middle loudness, for songs that have not been measured. */
    fun typicalLoudness(context: Context): Double = synchronized(lock) {
        load(context.applicationContext)
        Loudness.typical(entries.values.mapNotNull { it.report?.loudness })
    }

    /** Measures this song before the rest. */
    fun measureNext(id: Long) {
        if (id !in wanted) wanted.add(id)
    }

    /** Somebody looks at the screen and waits: from now until the library is done, power saving does not hold it up. */
    fun finishNow() { awaited.value = !_progress.value.done }

    /** Called from Application.onCreate; returns at once. */
    fun start(context: Context) {
        val app = context.applicationContext
        synchronized(lock) { if (started) return else started = true }
        scope.launch {
            delay(START_DELAY_MS) // the app's own start comes first
            app.contentResolver.registerContentObserver(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true,
                object : ContentObserver(null) {
                    override fun onChange(selfChange: Boolean) { pokes.trySend(Unit) }
                },
            )
            pokes.trySend(Unit)
            for (poke in pokes) {
                delay(SETTLE_MS) // a download changes MediaStore several times in a row
                try {
                    measureMissing(app)
                } catch (e: Exception) {
                    Log.w(TAG, "could not go through the library", e) // no permission yet, most likely
                }
            }
        }
    }

    private suspend fun measureMissing(app: Context) {
        val songs = songs(app)
        val todo = synchronized(lock) {
            load(app)
            songs.filter { entries[it.id]?.stamp != it.stamp }.associateByTo(LinkedHashMap()) { it.id }
        }
        _progress.value = Progress(songs.size - todo.size, songs.size)
        if (todo.isEmpty()) { awaited.value = false; return }
        YtDlp.ensureInitialized(app) // unpacks ffmpeg on first use
        val power = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        var unsaved = 0
        while (todo.isNotEmpty()) {
            while (power.isPowerSaveMode && !awaited.value) withTimeoutOrNull(60_000) { awaited.first { it } }
            val first = generateSequence { wanted.poll() }.firstOrNull { it in todo } ?: todo.keys.first()
            val song = todo.remove(first) ?: continue
            val report = measure(app, song)
            synchronized(lock) { entries[song.id] = Entry(song.stamp, report) }
            _progress.value = Progress(songs.size - todo.size, songs.size)
            if (++unsaved >= SAVE_EVERY || todo.isEmpty()) {
                save(app)
                unsaved = 0
            }
            delay(PAUSE_MS)
        }
        awaited.value = false
    }

    @Suppress("DEPRECATION")
    private fun songs(app: Context): List<Song> {
        val hidden = runCatching { FilterStore(app).hiddenPaths }.getOrDefault(emptySet())
        val out = ArrayList<Song>()
        app.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(
                MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DATE_MODIFIED,
            ),
            null, null, "${MediaStore.Audio.Media.DATE_ADDED} DESC",
        )?.use { c ->
            while (c.moveToNext()) {
                val path = c.getString(1) ?: continue
                val duration = c.getLong(2)
                if (path in hidden || duration <= 0 || duration > LONGEST_MS) continue
                out += Song(c.getLong(0), path, duration / 1000.0, "${c.getLong(3)}:${c.getLong(4)}")
            }
        }
        return out
    }

    private fun measure(app: Context, song: Song): AudioReport? {
        val cut = File(app.cacheDir, "audio-report.pcm")
        val copy = File(app.cacheDir, "audio-report-input")
        return try {
            measureFile(app, song.path, cut, song.durationSec) ?: run {
                // Some phones do not let ffmpeg open shared storage; the app itself always can.
                val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, song.id)
                app.contentResolver.openInputStream(uri)?.use { src -> copy.outputStream().use { src.copyTo(it) } }
                measureFile(app, copy.absolutePath, cut, song.durationSec)
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not measure ${song.path}", e)
            null
        } finally {
            cut.delete()
            copy.delete()
        }
    }

    /**
     * Measures any audio file; [cut] is scratch space. The quality is judged
     * from the middle of the song, or from half a minute in when [seconds],
     * its length, is not known.
     */
    internal fun measureFile(app: Context, path: String, cut: File, seconds: Double = 60.0 + CUT_SECONDS): AudioReport? {
        val from = (seconds / 2 - CUT_SECONDS / 2).coerceAtLeast(0.0)
        val log = Ffmpeg.measure(app, path, from, CUT_SECONDS, cut) ?: return null
        return FfmpegLog.parse(log)?.copy(cutoffHz = Spectrum.cutoffHz(samples(cut)))
    }

    private fun samples(file: File): ShortArray {
        if (!file.isFile) return ShortArray(0)
        val buffer = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(buffer.remaining()).also { buffer.get(it) }
    }

    // ------------------------------------------------------------------

    private fun load(app: Context) {
        if (loaded) return
        loaded = true
        val file = File(app.filesDir, FILE)
        if (!file.isFile) return
        runCatching { entries.putAll(fromJson(file.readText())) }
            .onFailure { Log.w(TAG, "could not read $FILE, measuring again", it) }
    }

    private fun save(app: Context) {
        val text = synchronized(lock) { toJson(entries) }
        runCatching {
            val tmp = File(app.filesDir, "$FILE.tmp")
            tmp.writeText(text)
            val file = File(app.filesDir, FILE)
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }.onFailure { Log.w(TAG, "could not write $FILE", it) }
    }

    internal fun toJson(entries: Map<Long, Entry>): String = JSONObject().apply {
        entries.forEach { (id, e) ->
            put(id.toString(), JSONObject().apply {
                put("stamp", e.stamp)
                e.report?.let { r ->
                    r.loudness?.let { put("lufs", it) }
                    r.peakDb?.let { put("peak", it) }
                    put("codec", r.codec)
                    put("kbps", r.bitrateKbps)
                    put("rate", r.sampleRate)
                    put("sec", r.durationSec)
                    r.cutoffHz?.let { put("cutoff", it) }
                    r.videoId?.let { put("video", it) }
                }
            })
        }
    }.toString()

    internal fun fromJson(text: String): Map<Long, Entry> {
        val root = JSONObject(text)
        val out = HashMap<Long, Entry>()
        root.keys().forEach { key ->
            val o = root.optJSONObject(key) ?: return@forEach
            fun number(name: String) = o.optDouble(name).takeUnless { it.isNaN() }
            out[key.toLongOrNull() ?: return@forEach] = Entry(
                o.optString("stamp"),
                o.optString("codec").takeIf { it.isNotEmpty() }?.let { codec ->
                    AudioReport(
                        number("lufs"), number("peak"), codec, o.optInt("kbps"), o.optInt("rate"),
                        number("sec") ?: 0.0, number("cutoff")?.toInt(),
                        o.optString("video").takeIf { it.isNotEmpty() },
                    )
                },
            )
        }
        return out
    }
}
