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
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.akanework.gramophone.extras.filter.FilterStore
import org.akanework.gramophone.extras.importer.BestSource
import org.akanework.gramophone.extras.importer.CatalogTrack
import org.akanework.gramophone.extras.importer.Ffmpeg
import org.akanework.gramophone.extras.importer.ImportIndex
import org.akanework.gramophone.extras.importer.MusicCatalog
import org.akanework.gramophone.extras.player.SessionBridge
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * "Upgrade my library": finds weak songs and music videos, and puts the
 * album's sound in their place once the user has said yes to each.
 *
 * The file itself stays: same name, tags, cover and library entry, so
 * playlists, favourites and play counts do not notice. The old sound is kept
 * in the app's own storage for two weeks and can be put back.
 */
object LibraryUpgrade {

    private const val TAG = "LibraryUpgrade"
    private const val FILE = "extras_upgrades.json"
    private const val KEEP_BACKUP_MS = 14 * 24 * 3600_000L
    private const val BETWEEN_LOOKUPS_MS = 300L
    private const val GONE = "This song is no longer in your library."
    private const val NOT_ALLOWED = "Android did not allow changing this song. Start it again from Library tools, Upgrade my library."

    data class Song(val id: Long, val path: String, val title: String, val artist: String?, val durationSec: Int) {
        val uri: Uri get() = uriOf(id)
        val mediaId: String get() = "MediaStore:$id"
    }

    data class Offer(val song: Song, val track: CatalogTrack, val reason: UpgradePlan.Reason, val old: AudioReport)

    /** What a look through the library found. */
    data class Found(val offers: List<Offer>, val noMatch: Int, val otherFormat: Int)

    /** How the library is doing, from songs already measured. */
    data class Overview(val grades: Map<AudioReport.Grade, Int>, val measured: Int, val total: Int)

    /** A song whose old sound can still be put back. */
    data class Past(
        val songId: Long, val path: String, val title: String, val artist: String?, val backup: File, val at: Long,
        /** The app was killed while the file was being written; it needs its old sound back. */
        val interrupted: Boolean,
    ) {
        val uri: Uri get() = uriOf(songId)
    }

    /** The song was left as it was; the message says why. */
    class Refused(message: String) : IOException(message)

    private fun uriOf(id: Long) = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)

    suspend fun overview(context: Context): Overview = withContext(Dispatchers.IO) {
        val songs = songs(context)
        val reports = songs.mapNotNull { AudioReports.of(context, it.id) }
        Overview(reports.groupingBy { it.grade }.eachCount(), reports.size, songs.size)
    }

    /** Goes through every measured song; [onProgress] gets (done, total). Throws when offline. */
    suspend fun find(context: Context, onProgress: (Int, Int) -> Unit): Found = withContext(Dispatchers.IO) {
        val measured = songs(context).mapNotNull { s -> AudioReports.of(context, s.id)?.let { s to it } }
        val offers = ArrayList<Offer>()
        var noMatch = 0
        var otherFormat = 0
        measured.forEachIndexed { i, (song, report) ->
            onProgress(i, measured.size)
            if (report.grade != AudioReport.Grade.WEAK && report.videoId == null) return@forEachIndexed
            val source = report.videoId?.let { MusicCatalog.describe(it) }
            val reason = UpgradePlan.reason(report, source) ?: return@forEachIndexed
            if (!UpgradePlan.canSwap(song.path)) { otherFormat++; return@forEachIndexed }
            val wanted = UpgradePlan.wanted(song.title, song.artist, song.durationSec, source)
            val track = BestSource.queries(wanted).firstNotNullOfOrNull { BestSource.pick(wanted, MusicCatalog.searchSongs(it)) }
            when {
                track == null -> noMatch++
                track.videoId != report.videoId -> offers += Offer(song, track, reason, report)
            }
            delay(BETWEEN_LOOKUPS_MS)
        }
        onProgress(measured.size, measured.size)
        Found(
            offers.sortedWith(compareBy({ it.reason }, { it.old.cutoffHz ?: Int.MAX_VALUE }, { it.old.bitrateKbps })),
            noMatch, otherFormat,
        )
    }

    /** Throws [Refused] when song [id] may not be changed, so nothing is downloaded for it in vain. Opening it alters nothing. */
    fun requireAccess(context: Context, id: Long) {
        try {
            context.contentResolver.openFileDescriptor(uriOf(id), "rw")?.close()
        } catch (e: SecurityException) {
            throw Refused(NOT_ALLOWED)
        } catch (e: IOException) {
            throw Refused(GONE)
        }
    }

    /**
     * Gives song [id] the sound in [audio]. The user has already allowed
     * changing the file. Anything doubtful ends in [Refused] with the song untouched.
     */
    suspend fun replace(
        context: Context, id: Long, audio: File, videoId: String, reason: UpgradePlan.Reason, seconds: Int, workDir: File,
    ): Uri {
        val app = context.applicationContext
        if (withContext(Dispatchers.Main) { SessionBridge.current()?.currentMediaItem?.mediaId } == "MediaStore:$id") {
            throw Refused("This song is playing right now. Try again when it is not.")
        }
        return withContext(Dispatchers.IO) {
            val song = songs(app).firstOrNull { it.id == id } ?: throw Refused(GONE)
            val extension = song.path.substringAfterLast('.')
            val old = File(workDir, "old.$extension")
            val new = File(workDir, "new.$extension")
            copy(app, song.uri, old)
            val before = measure(app, old, workDir) ?: throw Refused("The song could not be read, so it was left alone.")
            val after = measure(app, audio, workDir)
            if (after == null || !UpgradePlan.isBetter(before, after, reason, seconds)) {
                throw Refused("The new copy was not better, so your song was left as it was.")
            }
            if (!Ffmpeg.replaceSound(app, old, audio, videoId, new) || measure(app, new, workDir)?.loudness == null) {
                throw Refused("The new copy did not come out right, so your song was left as it was.")
            }

            // From here on a crash must not cost the song: the copy is on
            // disk and written down before the first byte is changed. A song
            // upgraded twice keeps the sound it had at first.
            val earlier = read(app).firstOrNull { it.songId == id && it.backup.isFile }
            val backup = earlier?.backup ?: keep(old, File(app.filesDir, "upgrade-backups/$id.$extension"))
            val entry = Past(id, song.path, song.title, song.artist, backup, System.currentTimeMillis(), interrupted = true)
            fun asItWas() {
                if (earlier != null) return remember(app, earlier)
                forget(app, id)
                backup.delete()
            }
            remember(app, entry)
            try {
                write(app, song.uri, new)
            } catch (e: SecurityException) {
                asItWas()
                throw Refused(NOT_ALLOWED)
            } catch (e: IOException) {
                // Usually a full phone, with the file cut short. The old sound fitted before, so it fits again;
                // if even that fails, the entry stays marked and the upgrade screen offers to put it back.
                Log.w(TAG, "could not write ${song.path}", e)
                write(app, song.uri, old)
                asItWas()
                throw Refused("The phone could not save the new copy, so the old one was put back. Is the storage full?")
            }
            remember(app, entry.copy(interrupted = false))
            MediaScannerConnection.scanFile(app, arrayOf(song.path), null, null)
            ImportIndex.record(app, videoId, song.uri)
            song.uri
        }
    }

    /** Puts the old sound back. The caller has asked Android for write access. */
    suspend fun undo(context: Context, past: Past): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (!past.backup.isFile) return@withContext false
        try {
            write(app, past.uri, past.backup)
            MediaScannerConnection.scanFile(app, arrayOf(past.path), null, null)
            forget(app, past.songId)
            past.backup.delete()
            true
        } catch (e: Exception) {
            Log.w(TAG, "could not restore ${past.path}", e)
            false
        }
    }

    /** Songs that can be put back, newest first. Backups past their two weeks are dropped here. */
    suspend fun past(context: Context): List<Past> = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val (keep, old) = read(app).partition { it.interrupted || now - it.at < KEEP_BACKUP_MS }
        old.forEach { it.backup.delete() }
        if (old.isNotEmpty()) save(app, keep)
        keep.filter { it.backup.isFile }.sortedByDescending { it.at }
    }

    // ------------------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun songs(context: Context): List<Song> {
        val hidden = runCatching { FilterStore(context).hiddenPaths }.getOrDefault(emptySet())
        val out = ArrayList<Song>()
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(
                MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DURATION,
            ),
            null, null, MediaStore.Audio.Media.TITLE,
        )?.use { c ->
            while (c.moveToNext()) {
                val path = c.getString(1) ?: continue
                val duration = c.getLong(4)
                if (path in hidden || duration <= 0) continue
                out += Song(
                    c.getLong(0), path, c.getString(2) ?: path.substringAfterLast('/').substringBeforeLast('.'),
                    c.getString(3)?.takeIf { it != MediaStore.UNKNOWN_STRING && it.isNotBlank() }, (duration / 1000).toInt(),
                )
            }
        }
        return out
    }

    private fun measure(app: Context, file: File, workDir: File): AudioReport? {
        val cut = File(workDir, "cut.pcm")
        return try {
            AudioReports.measureFile(app, file.absolutePath, cut)
        } finally {
            cut.delete()
        }
    }

    /** Under its own name only once it is complete, so half a copy is never taken for the old sound. */
    private fun keep(old: File, backup: File): File {
        backup.parentFile?.mkdirs()
        val part = File("${backup.path}.part")
        try {
            old.copyTo(part, overwrite = true)
        } catch (e: IOException) {
            part.delete()
            throw Refused("There is no room to keep the old sound, so your song was left as it was.")
        }
        if (!part.renameTo(backup)) throw Refused("The old sound could not be kept, so your song was left as it was.")
        return backup
    }

    private fun copy(app: Context, from: Uri, to: File) {
        (app.contentResolver.openInputStream(from) ?: throw IOException("could not open $from"))
            .use { src -> to.outputStream().use { src.copyTo(it) } }
    }

    private fun write(app: Context, to: Uri, from: File) {
        (app.contentResolver.openOutputStream(to, "wt") ?: throw IOException("could not write $to"))
            .use { dst -> from.inputStream().use { it.copyTo(dst) } }
    }

    private val lock = Any()

    private fun remember(app: Context, past: Past) = synchronized(lock) {
        save(app, read(app).filterNot { it.songId == past.songId } + past)
    }

    private fun forget(app: Context, id: Long) = synchronized(lock) { save(app, read(app).filterNot { it.songId == id }) }

    private fun read(app: Context): List<Past> {
        val file = File(app.filesDir, FILE)
        if (!file.isFile) return emptyList()
        return runCatching {
            val list = JSONArray(file.readText())
            (0 until list.length()).map { list.getJSONObject(it) }.map { o ->
                Past(
                    o.getLong("id"), o.getString("path"), o.getString("title"), o.optString("artist").takeIf { it.isNotEmpty() },
                    File(o.getString("backup")), o.getLong("at"), o.optBoolean("interrupted"),
                )
            }
        }.onFailure { Log.w(TAG, "could not read $FILE", it) }.getOrDefault(emptyList())
    }

    private fun save(app: Context, all: List<Past>) {
        val list = JSONArray()
        all.forEach { p ->
            list.put(JSONObject().apply {
                put("id", p.songId); put("path", p.path); put("title", p.title); put("artist", p.artist.orEmpty())
                put("backup", p.backup.absolutePath); put("at", p.at); put("interrupted", p.interrupted)
            })
        }
        val tmp = File(app.filesDir, "$FILE.tmp")
        tmp.writeText(list.toString())
        val file = File(app.filesDir, FILE)
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}
