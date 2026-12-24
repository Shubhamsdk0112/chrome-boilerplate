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

package org.akanework.gramophone.extras.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.audiofx.Visualizer
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.akanework.gramophone.extras.importer.AudioFormat
import org.akanework.gramophone.extras.importer.CatalogLink
import org.akanework.gramophone.extras.importer.CatalogTrack
import org.akanework.gramophone.extras.importer.DownloadRepository
import org.akanework.gramophone.extras.importer.DownloadService
import org.akanework.gramophone.extras.importer.Pacing
import org.akanework.gramophone.extras.importer.UpgradeOf
import org.akanework.gramophone.extras.library.AudioReports
import org.akanework.gramophone.extras.library.LibraryUpgrade
import org.akanework.gramophone.extras.library.UpgradePlan
import org.akanework.gramophone.extras.player.YouTubeStream
import org.akanework.gramophone.extras.player.eq.HeadphoneSound
import org.akanework.gramophone.extras.podcast.Audiobooks
import org.akanework.gramophone.extras.podcast.Episode
import org.akanework.gramophone.extras.podcast.Podcast
import org.akanework.gramophone.extras.podcast.PodcastStore
import org.akanework.gramophone.extras.suggest.Suggestions
import org.json.JSONObject
import java.io.File
import kotlin.math.log10
import kotlin.math.pow

/**
 * Only in debug builds, and only for root (test/drive.py): lets the emulator
 * test swap a song's sound for a file from the test's own web server, so that
 * it does not depend on YouTube, and hear how loud the phone plays.
 *
 *     am broadcast -n <package>/org.akanework.gramophone.extras.debug.TestReceiver --es do upgrade
 *         --el song 31 --es url http://10.0.2.2:8000/better.m4a --ei seconds 60
 */
class TestReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val song = intent.getLongExtra("song", -1)
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val answer = runCatching {
                when (val what = intent.getStringExtra("do")) {
                    "import", "upgrade" -> {
                        val url = intent.getStringExtra("url")!!
                        Pacing.write(app, Pacing.OFF) // the pauses are for YouTube's sake, and this is not YouTube
                        DownloadRepository.get(app).enqueue(
                            url, if (url.endsWith(".mp3")) AudioFormat.MP3 else AudioFormat.M4A, exactVideo = true,
                            upgrade = if (what == "import") null
                            else UpgradeOf(song, UpgradePlan.Reason.WEAK, intent.getIntExtra("seconds", 0)),
                        )
                        DownloadService.ensureRunning(app)
                        JSONObject().put("queued", url)
                    }
                    // Listening without downloading, with the addresses yt-dlp would have found.
                    "stream" -> {
                        val tracks = intent.getStringExtra("url")!!.split(",").mapIndexed { i, url ->
                            know("test$i", url)
                            CatalogTrack(
                                "test$i", "Stream ${i + 1}", listOf(CatalogLink("The Test Band", null)),
                                album = null, durationSec = 60, plays = null, coverUrl = null, kind = CatalogTrack.Kind.OTHER,
                            )
                        }
                        Suggestions.play(app, tracks, 0, library = null)
                        JSONObject().put("streams", tracks.size)
                    }
                    // An audiobook as it would be after "Add to Audiobooks", with its parts on the test's web server.
                    "book" -> {
                        val feed = Audiobooks.FEED_PREFIX + "TESTBOOK"
                        val seconds = intent.getIntExtra("seconds", 0)
                        val parts = intent.getStringExtra("url")!!.split(",").mapIndexed { i, url ->
                            Episode("test:part-${i + 1}", feed, "Chapter ${i + 1}", url, 0, seconds, null, null)
                        }
                        val store = PodcastStore.get(app)
                        store.loaded.first { it }
                        store.subscribe(
                            Podcast(
                                feed, "The Lighthouse Keeper", "The Test Band", intent.getStringExtra("cover"),
                                "A book in three parts, for the test.", parts, System.currentTimeMillis(),
                            ),
                        )
                        JSONObject().put("book", feed)
                    }
                    "undo" -> JSONObject().put("undone", LibraryUpgrade.undo(app, LibraryUpgrade.past(app).first { it.songId == song }))
                    "jobs" -> JSONObject().put(
                        "jobs", DownloadRepository.get(app).jobs.value.joinToString("\n") { "${it.url} ${it.stage}" },
                    )
                    // An emulator has nothing to plug headphones into.
                    "cable" -> {
                        HeadphoneSound::class.java.getDeclaredMethod("publish", HeadphoneSound.State::class.java)
                            .apply { isAccessible = true }
                            .invoke(HeadphoneSound, HeadphoneSound.state.value.copy(device = HeadphoneSound.Device("wired", null)))
                        JSONObject().put("device", "wired")
                    }
                    "level" -> JSONObject().put("rms", level(intent.getIntExtra("seconds", 5)))
                    "report" -> AudioReports.of(app, song).let { r ->
                        JSONObject().put("grade", r?.grade?.name).put("lufs", r?.loudness).put("peak", r?.peakDb).put("codec", r?.codec)
                            .put("kbps", r?.bitrateKbps).put("cutoff", r?.cutoffHz).put("video", r?.videoId)
                    }
                    else -> error("unknown: $what")
                }
            }.getOrElse { Log.w("TestReceiver", "failed", it); JSONObject().put("error", it.toString()) }
            // Written aside first, so the script never reads half an answer.
            val out = File(app.filesDir, "test-out.json")
            File(app.filesDir, "test-out.tmp").apply { writeText(answer.toString()) }.renameTo(out)
            pending.finish()
        }
    }

    private fun know(videoId: String, url: String) {
        val address = Class.forName(YouTubeStream::class.java.name + "\$Address").declaredConstructors
            .single { it.parameterCount == 3 }.apply { isAccessible = true }
            .newInstance(url, emptyMap<String, String>(), Long.MAX_VALUE)
        @Suppress("UNCHECKED_CAST")
        val known = YouTubeStream::class.java.getDeclaredField("known").apply { isAccessible = true }.get(null) as MutableMap<String, Any>
        known[videoId] = address
    }

    /** The average of what leaves the phone's mixer, in dBFS. */
    private suspend fun level(seconds: Int): Double {
        val ear = Visualizer(0)
        try {
            ear.setMeasurementMode(Visualizer.MEASUREMENT_MODE_PEAK_RMS)
            ear.setEnabled(true)
            val heard = Visualizer.MeasurementPeakRms()
            val powers = (1..seconds * 4).mapNotNull {
                delay(250)
                // In hundredths of a decibel; -9600 is silence.
                if (ear.getMeasurementPeakRms(heard) == Visualizer.SUCCESS) 10.0.pow(heard.mRms / 1000.0) else null
            }
            return 10 * log10(powers.average())
        } finally {
            ear.release()
        }
    }
}
