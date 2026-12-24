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

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import androidx.media3.extractor.text.SubtitleParser
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import kotlinx.coroutines.launch
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.library.AudioReports
import org.akanework.gramophone.extras.library.Loudness
import kotlin.concurrent.thread

/**
 * "Same volume for every song".
 *
 * Gramophone can already level songs that carry ReplayGain tags; hardly any
 * file does. This hands it the same tags for every song, made from what
 * [AudioReports] measured, at the moment the song is opened. The files stay as
 * they are, and switching this off gives back exactly the old sound.
 */
@OptIn(UnstableApi::class)
object SameVolume {

    private const val KEY = "extras_same_volume"

    /** Gramophone's own setting: "0" off, "1" level every song by itself. */
    private const val MODE = "rg_mode"

    /** On unless the user has chosen otherwise. Called from Application.onCreate; returns at once. */
    fun start(context: Context) {
        val app = context.applicationContext
        thread(name = "same-volume") {
            val prefs = PreferenceManager.getDefaultSharedPreferences(app)
            if (!prefs.contains(KEY)) prefs.edit {
                putBoolean(KEY, true)
                if (prefs.getString(MODE, "0") == "0") putString(MODE, "1")
            }
        }
        AudioReports.start(app)
    }

    /** The switch in Audio settings: a plain view on Gramophone's own mode, with the measuring progress. */
    fun bind(fragment: PreferenceFragmentCompat) {
        val switch = fragment.findPreference<SwitchPreferenceCompat>(KEY) ?: return
        val prefs = fragment.preferenceManager.sharedPreferences ?: return
        switch.isChecked = prefs.getString(MODE, "0") != "0"
        switch.setOnPreferenceChangeListener { _, on ->
            prefs.edit { putString(MODE, if (on == true) "1" else "0") }
            true
        }
        fragment.lifecycleScope.launch {
            AudioReports.progress.collect { p ->
                switch.summary = if (p.total == 0 || p.measured >= p.total) {
                    fragment.getString(R.string.extras_same_volume_summary)
                } else {
                    fragment.getString(R.string.extras_same_volume_measuring, p.measured, p.total)
                }
            }
        }
    }

    fun extractors(context: Context, inner: ExtractorsFactory): ExtractorsFactory =
        TaggingFactory(context.applicationContext, inner)

    /** Null leaves the song alone: podcasts, and files opened from other apps. */
    private fun tagsFor(context: Context, uri: Uri): List<Metadata.Entry>? {
        if (uri.scheme == YouTubeStream.SCHEME) return tags(AudioReports.typicalLoudness(context), null)
        if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY || "audio" !in uri.pathSegments) return null
        val id = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it >= 0 } ?: return null
        val report = AudioReports.of(context, id)
        if (report == null) AudioReports.measureNext(id)
        return tags(report?.loudness ?: AudioReports.typicalLoudness(context), report?.peakDb)
    }

    private fun tags(loudness: Double, peakDb: Double?): List<Metadata.Entry> = listOfNotNull(
        InternalFrame(DOMAIN, "REPLAYGAIN_TRACK_GAIN", Loudness.gainTag(loudness)),
        peakDb?.let { InternalFrame(DOMAIN, "REPLAYGAIN_TRACK_PEAK", Loudness.peakTag(it)) },
    )

    private const val DOMAIN = "org.hydrogenaudio.replaygain"

    /** Whether somebody measured the file properly before us; their value stands. */
    private fun hasGain(metadata: Metadata?): Boolean {
        if (metadata == null) return false
        for (i in 0 until metadata.length()) {
            val name = when (val e = metadata[i]) {
                is InternalFrame -> e.description
                is VorbisComment -> e.key
                is TextInformationFrame -> e.description
                else -> null
            }?.uppercase() ?: continue
            if (name.endsWith("_GAIN") && (name.startsWith("REPLAYGAIN_") || name.startsWith("R128_"))) return true
        }
        return false
    }

    private class TaggingFactory(
        private val context: Context,
        private val inner: ExtractorsFactory,
    ) : ExtractorsFactory {

        override fun createExtractors(): Array<out Extractor> = inner.createExtractors()

        override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<out Extractor> {
            val extractors = inner.createExtractors(uri, responseHeaders)
            val tags = tagsFor(context, uri) ?: return extractors
            return Array(extractors.size) { TaggingExtractor(extractors[it], tags) }
        }

        @Deprecated("Deprecated in Java")
        override fun experimentalSetTextTrackTranscodingEnabled(enabled: Boolean): ExtractorsFactory {
            @Suppress("DEPRECATION")
            inner.experimentalSetTextTrackTranscodingEnabled(enabled)
            return this
        }

        override fun setSubtitleParserFactory(factory: SubtitleParser.Factory): ExtractorsFactory {
            inner.setSubtitleParserFactory(factory)
            return this
        }

        override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecs: Int): ExtractorsFactory {
            inner.experimentalSetCodecsToParseWithinGopSampleDependencies(codecs)
            return this
        }

        override fun setParseHagcMetadata(parse: Boolean): ExtractorsFactory {
            inner.setParseHagcMetadata(parse)
            return this
        }
    }

    // Kotlin's `by` forwards everything except Java default methods, so those are written out.

    private class TaggingExtractor(
        private val inner: Extractor,
        private val tags: List<Metadata.Entry>,
    ) : Extractor by inner {
        override fun init(output: ExtractorOutput) = inner.init(TaggingOutput(output, tags))
        override fun getSniffFailureDetails(): List<SniffFailure> = inner.sniffFailureDetails
        override fun getUnderlyingImplementation(): Extractor = inner.underlyingImplementation
    }

    private class TaggingOutput(
        private val inner: ExtractorOutput,
        private val tags: List<Metadata.Entry>,
    ) : ExtractorOutput by inner {
        override fun track(id: Int, type: Int): TrackOutput =
            inner.track(id, type).let { if (type == C.TRACK_TYPE_AUDIO) TaggingTrack(it, tags) else it }
    }

    private class TaggingTrack(
        private val inner: TrackOutput,
        private val tags: List<Metadata.Entry>,
    ) : TrackOutput by inner {
        override fun durationUs(durationUs: Long) = inner.durationUs(durationUs)
        override fun format(format: Format) {
            val metadata = format.metadata
            inner.format(
                if (hasGain(metadata)) format
                else format.buildUpon()
                    .setMetadata(metadata?.copyWithAppendedEntries(*tags.toTypedArray()) ?: Metadata(tags))
                    .build(),
            )
        }
    }
}
