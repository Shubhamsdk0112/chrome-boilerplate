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

import org.akanework.gramophone.extras.history.Stats
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10

/**
 * Picks the official album audio for a YouTube video.
 *
 * A music video has talking, sound effects and a long intro on top of the
 * song, and a random upload is somebody's re-encode of it. The label's own
 * audio of the same song is nearly always on YouTube too, so a download can
 * use that instead.
 *
 * The one unforgivable mistake is swapping in a different song, so a
 * candidate has to agree on everything that can be checked: the title, one
 * of the artists, the kind of recording (live, remix, slowed, cover, another
 * language...) and the length. When any of that is off, the answer is null
 * and the original video is used.
 */
object BestSource {

    /** What is known about the video somebody wants. */
    data class Video(
        val title: String,
        val artist: String?,
        /** The uploader's own title, with everything in it. */
        val rawTitle: String,
        val channel: String?,
        val durationSec: Int,
        /** YouTube Music files it as an official music video, whatever the title says. */
        val isMusicVideo: Boolean = false,
    )

    /** Same length, give or take a fade or a second of silence. */
    private const val SAME_LENGTH = 12

    /** A cut-down version has to match closely, or it is a different cut. */
    private const val SAME_CUT = 6

    /** How much a music video may differ from the song: intros, outros, trimmed verses. */
    private const val VIDEO_SLACK = 150

    private val MARKS = Regex("""\p{Mn}+""")
    private val APOSTROPHES = Regex("""['’‘`´]""")
    private val NOT_WORD = Regex("""[^\p{L}\p{N}]+""")
    private val AND = Regex("""\b(and|und|y)\b""")
    private val SPLIT = Regex("""\s[-–—~]\s|[|:•·()\[\]{}"“”«»/]|\bfeat\b|\bft\b|\bfeaturing\b""", RegexOption.IGNORE_CASE)
    private val BRACKETS = Regex("""\s*[(\[{][^)\]}]*[)\]}]""")
    private val FEATURING = Regex("""\s(feat|ft|featuring)\b.*$""", RegexOption.IGNORE_CASE)
    private val AFTER_DASH = Regex("""\s[-–—]\s.*$""")

    /** Words around a song's name that are not part of it. */
    private val NOISE = Regex(
        """\b(official|music|lyrics?|lyrical|video|audio|song|songs|full|hd|hq|4k|8k|uhd|1080p|720p|visuali[sz]er|""" +
            """remaster(?:ed)?|new|latest|version|original|soundtrack|ost|mv|m v|explicit|clean|title track|track)\b""",
    )

    private val MUSIC_VIDEO = Regex(
        """\b(official (?:music |hd |4k )?video|music video|video song|full video|lyric(?:s|al)? video|lyrical|full song|m/?v|visuali[sz]er|video)\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Words that make it another recording. Whatever of these the video says,
     * the candidate has to say too, and the other way round.
     */
    private val VARIANTS = listOf(
        "live", "remix", "mix", "cover", "acoustic", "acustico", "slowed", "reverb", "sped up", "speed up", "nightcore", "8d",
        "instrumental", "karaoke", "mashup", "mash up", "unplugged", "session", "sessions", "concert", "demo", "reprise",
        "lofi", "lo fi", "bass boosted", "piano", "extended", "loop", "1 hour", "one hour", "10 hours", "medley", "jukebox",
        "coke studio", "tiny desk", "a cappella", "acapella", "female", "male version", "sad version", "film version",
        "movie version", "tribute", "orchestral", "orchestra", "taylors version", "drumless", "8 bit", "game version",
        "vip", "bootleg", "flip", "edit audio", "ringtone", "status", "teaser", "trailer", "reaction",
    )

    /** A song sung again in another language is another recording too. */
    private val LANGUAGES = listOf(
        "hindi", "tamil", "telugu", "malayalam", "kannada", "punjabi", "bengali", "marathi", "gujarati", "bhojpuri",
        "spanish", "english", "korean", "japanese", "french", "german", "italian", "portuguese", "arabic", "turkish",
    )

    /** "Latest Punjabi Songs 2024" is shelf talk, not a language version. */
    private val SHELF_TALK = Regex("""\b(${LANGUAGES.joinToString("|")}) (songs?|music|movies?|films?|albums?|hits?|gaan[ae]|gana)\b""")

    /** Shorter or longer cuts of the same recording: fine when the length says it is the same cut. */
    private val CUTS = Regex("""\b(radio edit|radio mix|edit|single version|short version|album version|long version)\b""")

    /** What a plain release is sometimes called; says nothing. */
    private val PLAIN = Regex("""\boriginal mix\b""")

    /**
     * [known] is YouTube Music's own entry for the video, when it has one: for
     * an official video that carries the clean title and artist, which beats
     * guessing them from "Kesariya - Brahmastra | Ranbir | Alia | Pritam".
     */
    fun video(meta: TrackMetadata, known: CatalogTrack? = null): Video {
        // For somebody's upload the entry is only the video title and the
        // channel again, so the guesses stand.
        val official = known?.takeIf { it.isMusicVideo }
        return Video(
            title = official?.title ?: meta.title,
            artist = official?.artistText?.ifBlank { null } ?: meta.artist,
            rawTitle = meta.rawTitle,
            channel = meta.channel,
            durationSec = meta.durationSeconds.takeIf { it > 0 } ?: known?.durationSec ?: 0,
            isMusicVideo = official != null,
        )
    }

    /** What to search the catalogue for, best guess first. */
    fun queries(video: Video): List<String> {
        val tidy = norm(NOISE.replace(video.rawTitle.lowercase(Locale.ROOT), " ")).take(90).trim()
        return listOf(
            listOfNotNull(video.artist, video.title).joinToString(" ").take(120),
            tidy,
        ).filter { it.isNotBlank() }.distinctBy { norm(it) }
    }

    /** The candidate that is certainly the same song, or null. */
    fun pick(video: Video, candidates: List<CatalogTrack>): CatalogTrack? {
        if (video.durationSec <= 0) return null
        return candidates.filter { it.isAlbumAudio }
            .mapNotNull { c -> score(video, c)?.let { c to it } }
            .minByOrNull { it.second }?.first
    }

    /** Lower is better, null is "not the same song". */
    internal fun score(video: Video, candidate: CatalogTrack): Double? {
        if (candidate.durationSec <= 0) return null
        val raw = norm("${video.rawTitle} ${video.title}")
        val wanted = norm(coreTitle(candidate.title))
        if (wanted.isEmpty()) return null

        if (!artistFits(video, candidate, wanted)) return null

        // The artist's own name is not a hint: DJ Snake, Live, The Piano Guys.
        val names = candidate.artists.map { norm(it.name) }
        val said = without("$raw ${norm(video.channel.orEmpty())} ${norm(video.artist.orEmpty())}", names)
        val candidateTitle = norm(candidate.title)
        val candidateSays = without("$candidateTitle ${norm(candidate.album?.name.orEmpty())}", names)
        if (VARIANTS.any { hasPhrase(said, it) != hasPhrase(candidateSays, it) }) return null
        val saidPlain = raw.replace(SHELF_TALK, " ")
        if (LANGUAGES.any { hasPhrase(saidPlain, it) != hasPhrase(candidateTitle, it) }) return null

        val exact = segments(video).any { it == wanted }
        // "Love" is in "Love Story"; a single short word proves nothing.
        if (!exact && !(hasPhrase(raw, wanted) && (wanted.contains(' ') || wanted.length >= 6))) return null

        val off = abs(candidate.durationSec - video.durationSec)
        val allowed = when {
            CUTS.containsMatchIn(candidateTitle) && !CUTS.containsMatchIn(raw) -> SAME_CUT
            exact && (video.isMusicVideo || MUSIC_VIDEO.containsMatchIn(video.rawTitle)) -> VIDEO_SLACK
            else -> SAME_LENGTH
        }
        if (off > allowed) return null

        return off + (if (exact) 0.0 else 8.0) - log10((candidate.plays ?: 0L) + 1.0) * 0.5
    }

    /** A song's name for lookups: core title plus the kind of recording, so a live take stays its own song. */
    fun titleKey(title: String): String {
        val words = without(norm(title), emptyList())
        return norm(coreTitle(title)) + VARIANTS.filter { hasPhrase(words, it) }.joinToString("") { "|$it" }
    }

    /** The people behind "A, B & C feat. D", ready for comparing. */
    fun artistKeys(artist: String?): Set<String> =
        Stats.splitArtists(artist).map(::norm).filter { it.isNotEmpty() }.toSet()

    // ------------------------------------------------------------------

    private fun artistFits(video: Video, candidate: CatalogTrack, title: String): Boolean {
        // The song's own name is cut out once: cover bands call themselves
        // after the song ("Get Lucky" by Get Lucky) to turn up in searches.
        val said = " ${norm("${video.rawTitle} ${video.channel.orEmpty()} ${video.artist.orEmpty()}")} "
            .replaceFirst(" $title ", " ").trim()
        val squashed = said.replace(" ", "") // "ArijitSinghVEVO"
        return candidate.artists.any { artist ->
            val name = norm(artist.name)
            name.isNotEmpty() && (hasPhrase(said, name) || (name.length >= 6 && squashed.contains(name.replace(" ", ""))))
        }
    }

    /** The pieces of the uploader's title, each a possible song name on its own. */
    private fun segments(video: Video): Set<String> =
        (video.rawTitle.split(SPLIT) + video.title + coreTitle(video.title))
            .flatMap { piece -> norm(piece).let { listOf(it, norm(NOISE.replace(it, " "))) } }
            .filter { it.isNotEmpty() }
            .toSet()

    /** `Kesariya (From "Brahmastra")` → `Kesariya`; `Song feat. X` → `Song`; `Song - 2011 Remaster` → `Song`. */
    internal fun coreTitle(title: String): String {
        val bare = title.replace(BRACKETS, "").replace(FEATURING, "")
        return bare.replace(AFTER_DASH, "").trim().ifEmpty { bare.trim() }.ifEmpty { title }
    }

    /** Lower case, no accents or punctuation, single spaces; "and" and "&" both vanish. */
    internal fun norm(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFKD)
            .replace(MARKS, "")
            .replace(APOSTROPHES, "")
            .lowercase(Locale.ROOT)
            .replace(NOT_WORD, " ")
            .replace(AND, " ")
            .replace(Regex(""" {2,}"""), " ")
            .trim()

    /** [text] with every one of [phrases] cut out. */
    private fun without(text: String, phrases: List<String>): String {
        var rest = " ${text.replace(PLAIN, " ").replace(CUTS, " ")} "
        phrases.filter { it.isNotEmpty() }.forEach { rest = rest.replace(" $it ", " ") }
        return rest.trim()
    }

    private fun hasPhrase(text: String, phrase: String): Boolean = " $text ".contains(" $phrase ")
}
