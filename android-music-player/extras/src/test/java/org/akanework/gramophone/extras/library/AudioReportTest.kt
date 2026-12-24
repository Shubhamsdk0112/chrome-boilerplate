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

import org.akanework.gramophone.extras.library.AudioReport.Grade
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class AudioReportTest {

    private fun log(stream: String, overall: Int = 131, i: String = "-11.9", peak: String = "-9.3") = """
        Input #0, mov,mp4,m4a,3gp,3g2,mj2, from 't.m4a':
          Duration: 00:04:29.32, start: 0.000000, bitrate: $overall kb/s
          Stream #0:0[0x1](und): Audio: $stream
          Stream #0:1[0x0]: Video: mjpeg (Baseline), yuvj420p(pc), 544x544, 90k tbr (attached pic)
        Output #0, null, to 'pipe:':
          Stream #0:0(und): Audio: pcm_s16le, 44100 Hz, stereo, s16, 1411 kb/s
        [Parsed_ebur128_0 @ 0x1] Summary:

          Integrated loudness:
            I:         $i LUFS
            Threshold: -21.9 LUFS

          Loudness range:
            LRA:         0.0 LU

          Sample peak:
            Peak:       $peak dBFS
    """.trimIndent()

    @Test fun `reads the file's own stream, not the output's`() {
        val r = requireNotNull(FfmpegLog.parse(log("aac (LC) (mp4a / 0x6134706D), 44100 Hz, stereo, fltp, 128 kb/s (default)")))
        assertEquals("aac", r.codec)
        assertEquals(128, r.bitrateKbps)
        assertEquals(44_100, r.sampleRate)
        assertEquals(269.32, r.durationSec, 0.001)
        assertEquals(-11.9, r.loudness!!, 0.001)
        assertEquals(-9.3, r.peakDb!!, 0.001)
        assertNull(r.videoId)
    }

    @Test fun `falls back to the whole file's bitrate`() {
        assertEquals(133, FfmpegLog.parse(log("opus, 48000 Hz, stereo, fltp", overall = 133))?.bitrateKbps)
    }

    @Test fun `knows which video a song was made from`() {
        fun video(comment: String) = FfmpegLog.parse(
            "  Metadata:\n    title           : A song\n    comment         : $comment\n" +
                log("aac (LC), 44100 Hz, stereo, fltp, 129 kb/s"),
        )?.videoId
        assertEquals("NJAv_7lHUIU", video("https://youtu.be/NJAv_7lHUIU"))
        assertEquals("NJAv_7lHUIU", video("https://www.youtube.com/watch?v=NJAv_7lHUIU"))
        assertNull(video("ripped by me"))
    }

    @Test fun `reports survive being saved`() {
        val full = AudioReport(-9.1, -0.3, "aac", 129, 44_100, 269.32, 16_000, "NJAv_7lHUIU")
        val silent = AudioReport(null, null, "opus", 40, 48_000, 31.0)
        val saved = AudioReports.toJson(
            mapOf(7L to AudioReports.Entry("4338550:1766", full), 8L to AudioReports.Entry("1:2", silent), 9L to AudioReports.Entry("3:4", null)),
        )
        val back = AudioReports.fromJson(saved)
        assertEquals(full, back[7L]?.report)
        assertEquals("4338550:1766", back[7L]?.stamp)
        assertEquals(silent, back[8L]?.report)
        assertEquals("unreadable stays known, so it is not tried again", "3:4", back[9L]?.stamp)
        assertNull(back[9L]?.report)
    }

    @Test fun `silence and unreadable files have no loudness`() {
        assertNull(FfmpegLog.parse(log("opus, 48000 Hz, stereo, fltp", i = "-70.0", peak = "-inf"))?.loudness)
        assertNull(FfmpegLog.parse(log("opus, 48000 Hz, stereo, fltp", peak = "-inf"))?.peakDb)
        assertNull(FfmpegLog.parse("t.m4a: Invalid data found when processing input"))
    }

    @Test fun `grades by format, size and where the treble stops`() {
        fun grade(codec: String, kbps: Int, cutoff: Int?) =
            AudioReport(-9.0, -0.1, codec, kbps, 44_100, 200.0, cutoff).grade
        assertEquals(Grade.AS_GOOD, grade("aac", 129, 16_000))
        assertEquals(Grade.AS_GOOD, grade("opus", 133, 20_200))
        assertEquals(Grade.WEAK, grade("mp3", 128, 16_600))
        assertEquals(Grade.WEAK, grade("aac", 129, 11_400))
        assertEquals(Grade.BETTER, grade("mp3", 320, 20_400))
        assertEquals("saved again from a small file", Grade.AS_GOOD, grade("mp3", 320, 16_600))
        assertEquals(Grade.LOSSLESS, grade("flac", 900, null))
        assertEquals("lossless only in name", Grade.AS_GOOD, grade("flac", 900, 16_500))
        assertEquals("soft treble proves nothing", Grade.BETTER, grade("mp3", 320, null))
    }

    @Test fun `gain brings every song to the same level`() {
        assertEquals("-6.10 dB", Loudness.gainTag(-11.9))
        assertEquals("4.00 dB", Loudness.gainTag(-22.0))
        assertEquals(24.0, Loudness.gainDb(-55.0), 0.0)
        assertEquals("1.000000", Loudness.peakTag(0.0))
        assertEquals("0.501187", Loudness.peakTag(-6.0))
        assertEquals(Loudness.TYPICAL, Loudness.typical(emptyList()), 0.0)
        assertEquals(-9.0, Loudness.typical(listOf(-14.0, -9.0, -7.0)), 0.0)
        assertEquals(-10.0, Loudness.typical(listOf(-12.0, -8.0)), 0.0)
    }

    // ---- where the treble stops ----

    private fun noise(seconds: Int = 3): DoubleArray {
        val random = Random(7)
        return DoubleArray(seconds * Spectrum.SAMPLE_RATE) { random.nextGaussian() * 0.1 }
    }

    private fun pcm(x: DoubleArray) =
        ShortArray(x.size) { (x[it] * 32767).toInt().coerceIn(-32768, 32767).toShort() }

    /** A steep low-pass, like an encoder's. */
    private fun lowPass(x: DoubleArray, hz: Int, taps: Int = 401): DoubleArray {
        val fc = hz.toDouble() / Spectrum.SAMPLE_RATE
        val h = DoubleArray(taps) {
            val n = it - taps / 2
            val sinc = if (n == 0) 2 * fc else sin(2 * PI * fc * n) / (PI * n)
            sinc * (0.42 - 0.5 * cos(2 * PI * it / (taps - 1)) + 0.08 * cos(4 * PI * it / (taps - 1)))
        }
        return DoubleArray(x.size - taps) { i -> var sum = 0.0; for (t in 0 until taps) sum += x[i + t] * h[t]; sum }
    }

    @Test fun `finds an encoder's edge`() {
        for (hz in listOf(11_400, 16_000, 19_000)) {
            val found = Spectrum.cutoffHz(pcm(lowPass(noise(), hz)))
            assertTrue("$hz came out as $found", found != null && abs(found - hz) <= 400)
        }
    }

    @Test fun `full, soft, silent and empty audio have no edge`() {
        assertNull(Spectrum.cutoffHz(pcm(noise())))
        var last = 0.0
        assertNull(Spectrum.cutoffHz(pcm(noise().map { last += 0.2 * (it - last); last }.toDoubleArray())))
        assertNull(Spectrum.cutoffHz(ShortArray(Spectrum.SAMPLE_RATE)))
        assertNull(Spectrum.cutoffHz(ShortArray(100)))
    }
}
