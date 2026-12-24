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

import java.util.Locale
import kotlin.math.pow

/** What one pass of ffmpeg says about a song: how loud it is and what is inside the file. */
data class AudioReport(
    /** Integrated loudness in LUFS, or null for silence. */
    val loudness: Double?,
    /** Highest sample in dBFS. */
    val peakDb: Double?,
    val codec: String,
    val bitrateKbps: Int,
    val sampleRate: Int,
    val durationSec: Double,
    /** Where the treble stops dead, or null when there is no such edge. See [Spectrum]. */
    val cutoffHz: Int? = null,
    /** The YouTube video this file was made from, which every import notes in its comment tag. */
    val videoId: String? = null,
) {
    /** Compared with what a YouTube download gives: AAC at about 129 kbps, treble up to 16 kHz. */
    enum class Grade { LOSSLESS, BETTER, AS_GOOD, WEAK }

    val grade: Grade
        get() {
            val lossless = codec in LOSSLESS || codec.startsWith("pcm_")
            val better = lossless || bitrateKbps >= when (codec) {
                "aac" -> 192
                "opus", "vorbis" -> 190
                else -> 224
            }
            val asGood = better || bitrateKbps >= when (codec) {
                "aac" -> 110
                "opus", "vorbis" -> 100
                else -> 160
            }
            // The edge gives away a small file that was saved again as a big one.
            return when {
                lossless && reaches(19_500) -> Grade.LOSSLESS
                better && reaches(18_400) -> Grade.BETTER
                asGood && reaches(15_300) -> Grade.AS_GOOD
                else -> Grade.WEAK
            }
        }

    private fun reaches(hz: Int) = cutoffHz == null || cutoffHz >= hz

    private companion object {
        val LOSSLESS = setOf("flac", "alac", "ape", "wavpack", "tta")
    }
}

/** Reads the text ffmpeg prints while running its ebur128 filter. */
object FfmpegLog {

    private val AUDIO = Regex("""Stream #\d+:\d+.*?: Audio: (\w+)(.*)""")
    private val HERTZ = Regex("""(\d+) Hz""")
    private val KBPS = Regex("""(\d+) kb/s""")
    private val DURATION = Regex("""Duration: (\d+):(\d{2}):(\d{2}(?:\.\d+)?)""")
    private val OVERALL = Regex("""Duration: .*bitrate: (\d+) kb/s""")
    private val INTEGRATED = Regex("""\bI:\s+(\S+) LUFS""")
    private val VIDEO = Regex("""(?m)^\s*comment\s*:\s*https?://(?:youtu\.be/|www\.youtube\.com/watch\?v=)([\w-]{11})""")
    private val PEAK = Regex("""\bPeak:\s+(\S+) dBFS""")

    /** Below this ffmpeg found nothing but silence. */
    private const val SILENCE = -60.0

    fun parse(log: String): AudioReport? {
        // The first audio line is the file; later ones describe the output.
        val stream = AUDIO.find(log) ?: return null
        val details = stream.groupValues[2]
        val length = DURATION.find(log)?.groupValues
        return AudioReport(
            loudness = INTEGRATED.findAll(log).lastOrNull()?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it > SILENCE },
            peakDb = PEAK.findAll(log).lastOrNull()?.groupValues?.get(1)?.toDoubleOrNull(),
            codec = stream.groupValues[1],
            // Opus and FLAC streams do not state a bitrate, the file as a whole does.
            bitrateKbps = (KBPS.find(details) ?: OVERALL.find(log))?.groupValues?.get(1)?.toIntOrNull() ?: 0,
            sampleRate = HERTZ.find(details)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
            durationSec = length?.let { it[1].toInt() * 3600 + it[2].toInt() * 60 + it[3].toDouble() } ?: 0.0,
            videoId = VIDEO.find(log)?.groupValues?.get(1),
        )
    }
}

/** Turns measured loudness into the ReplayGain values the player already understands. */
object Loudness {

    /** ReplayGain 2 levels every song to this many LUFS; the player adds its own preamp on top. */
    const val REFERENCE = -18.0

    /** What current pop is mastered at, for guessing before anything has been measured. */
    const val TYPICAL = -9.0

    fun gainDb(loudness: Double): Double = (REFERENCE - loudness).coerceIn(-24.0, 24.0)

    fun gainTag(loudness: Double): String = String.format(Locale.US, "%.2f dB", gainDb(loudness))

    fun peakTag(peakDb: Double): String = String.format(Locale.US, "%.6f", 10.0.pow(peakDb / 20))

    /** The middle of [measured]: the best guess for a song that has not been measured yet. */
    fun typical(measured: Collection<Double>): Double {
        if (measured.isEmpty()) return TYPICAL
        val sorted = measured.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }
}
