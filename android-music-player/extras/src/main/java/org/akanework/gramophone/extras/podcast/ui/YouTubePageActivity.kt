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
package org.akanework.gramophone.extras.podcast.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.importer.DownloadRepository
import org.akanework.gramophone.extras.importer.JobStage
import org.akanework.gramophone.extras.importer.YouTubeSearch
import org.akanework.gramophone.extras.player.SessionBridge
import org.akanework.gramophone.extras.podcast.Audiobooks
import org.akanework.gramophone.extras.podcast.Episode
import org.akanework.gramophone.extras.podcast.Podcast
import org.akanework.gramophone.extras.podcast.PodcastPlayer
import org.akanework.gramophone.extras.podcast.PodcastStore
import org.akanework.gramophone.extras.podcast.YouTubeChannels
import org.akanework.gramophone.extras.podcast.clock
import org.akanework.gramophone.extras.podcast.shortLengthText
import org.akanework.gramophone.extras.ui.ExtrasTheme
import org.akanework.gramophone.extras.ui.whyNot
import org.akanework.gramophone.extras.youtube.PlaylistPage
import org.akanework.gramophone.extras.youtube.VideoPage
import org.akanework.gramophone.extras.youtube.Voice
import org.akanework.gramophone.extras.youtube.YouTubeComment
import org.akanework.gramophone.extras.youtube.YouTubeItem
import org.akanework.gramophone.extras.youtube.YouTubePages

/**
 * A video or a playlist before it is saved: how often it was watched, how well
 * it is liked, who reads and what listeners say about the voice. It can be
 * heard right here, opened on YouTube, added or downloaded.
 */
class YouTubePageActivity : ComponentActivity() {

    private val model: YouTubePageModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        model.start(
            YouTubeItem(
                id = intent.getStringExtra(ID).orEmpty(),
                title = intent.getStringExtra(TITLE).orEmpty(),
                isPlaylist = intent.getBooleanExtra(PLAYLIST, false),
                channel = intent.getStringExtra(CHANNEL),
                parts = intent.getIntExtra(PARTS, 0),
                durationSec = intent.getIntExtra(SECONDS, 0),
                views = intent.getLongExtra(VIEWS, 0).takeIf { it > 0 },
                imageUrl = intent.getStringExtra(IMAGE),
            ),
        )
        val forBooks = intent.getBooleanExtra(BOOK, false)
        setContent { ExtrasTheme { YouTubePageScreen(model, forBooks) } }
    }

    companion object {
        private const val ID = "id"
        private const val TITLE = "title"
        private const val PLAYLIST = "playlist"
        private const val CHANNEL = "channel"
        private const val PARTS = "parts"
        private const val SECONDS = "seconds"
        private const val VIEWS = "views"
        private const val IMAGE = "image"
        private const val BOOK = "book"

        /** What is known already is shown at once. [book]: whether adding it means Audiobooks or Podcasts. */
        fun open(context: Context, item: YouTubeItem, book: Boolean) = context.startActivity(
            Intent(context, YouTubePageActivity::class.java)
                .putExtra(ID, item.id).putExtra(TITLE, item.title).putExtra(PLAYLIST, item.isPlaylist)
                .putExtra(CHANNEL, item.channel).putExtra(PARTS, item.parts).putExtra(SECONDS, item.durationSec)
                .putExtra(VIEWS, item.views ?: 0L).putExtra(IMAGE, item.imageUrl).putExtra(BOOK, book),
        )

        fun open(context: Context, episode: Episode, book: Boolean) {
            val id = episode.videoId ?: return
            open(context, YouTubeItem(id, episode.title, durationSec = episode.durationSeconds, views = episode.views, imageUrl = episode.imageUrl), book)
        }
    }
}

/** Asks for the page and, once that is there, for what takes longer. */
class YouTubePageModel : ViewModel() {

    data class State(
        val item: YouTubeItem,
        /** The video's own page; for a playlist that of its first part. */
        val video: VideoPage? = null,
        val playlist: PlaylistPage? = null,
        val parts: List<YouTubeItem> = emptyList(),
        /** Null while they are not read yet. */
        val comments: List<YouTubeComment>? = null,
        /** Everything is known that saving it needs. */
        val complete: Boolean = false,
        val loading: Boolean = true,
        val problem: Throwable? = null,
        val gone: Boolean = false,
    ) {
        /**
         * Whether it can be added and downloaded. For a book the search has
         * said enough of a video, should its page not answer; a podcast is
         * filed under its channel, and that only the page knows.
         */
        fun canKeep(book: Boolean): Boolean =
            complete || (book && problem != null && !item.isPlaylist && item.durationSec > 0)

        /** The page as something to play and to keep. */
        fun show(book: Boolean): Podcast? = when {
            item.isPlaylist -> playlist?.let { Audiobooks.book(it, parts) }
            book -> Audiobooks.book(item, video)
            else -> YouTubeChannels.show(item, video)
        }
    }

    private val _state = MutableStateFlow(State(YouTubeItem("", "")))
    val state: StateFlow<State> = _state.asStateFlow()
    private var job: Job? = null

    fun start(item: YouTubeItem) {
        if (_state.value.item.id == item.id) return
        _state.value = State(item)
        load()
    }

    fun load() {
        job?.cancel()
        _state.update { it.copy(loading = true, problem = null) }
        job = viewModelScope.launch {
            try {
                if (_state.value.item.isPlaylist) playlist() else video()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("YouTubePage", "could not read ${_state.value.item.url}", e)
                _state.update { it.copy(problem = e) }
            }
            _state.update { it.copy(loading = false) }
        }
    }

    private suspend fun video() {
        val id = _state.value.item.id
        val page = YouTubePages.video(id) ?: return _state.update { it.copy(gone = true) }
        _state.update {
            val item = it.item.copy(title = page.title, channel = page.channel ?: it.item.channel, views = page.views ?: it.item.views)
            it.copy(item = item, video = page)
        }
        if (_state.value.item.durationSec == 0) {
            // A pasted link says nothing about the length, and the video's page does not either.
            val found = quietly { YouTubePages.find(id) }
            if (found != null) _state.update {
                it.copy(item = it.item.copy(durationSec = found.durationSec, imageUrl = it.item.imageUrl ?: found.imageUrl))
            }
        }
        _state.update { it.copy(item = it.item.copy(imageUrl = it.item.imageUrl ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"), complete = true, loading = false) }
        comments(page)
    }

    private suspend fun playlist() {
        val page = YouTubePages.playlist(_state.value.item.id) ?: return _state.update { it.copy(gone = true) }
        val first = page.parts.items.firstOrNull() ?: return _state.update { it.copy(gone = true) }
        _state.update {
            val item = it.item.copy(title = page.title, channel = page.channel ?: it.item.channel, parts = page.count, imageUrl = it.item.imageUrl ?: first.imageUrl)
            it.copy(item = item, playlist = page, parts = page.parts.items, loading = page.parts.more != null)
        }
        // Who reads it says the first part, if anybody does. Not worth an error when it cannot be read.
        val voice = viewModelScope.launch {
            quietly { YouTubePages.video(first.id) }?.let { video ->
                _state.update { it.copy(video = video) }
                comments(video)
            } ?: _state.update { it.copy(comments = emptyList()) }
        }
        val all = YouTubePages.allParts(page, Audiobooks.MAX_PARTS)
        _state.update { it.copy(parts = all, complete = true, loading = false) }
        voice.join()
    }

    private suspend fun comments(page: VideoPage) {
        val comments = quietly { YouTubePages.comments(page) }.orEmpty()
        _state.update { it.copy(comments = comments) }
    }

    private suspend fun <T> quietly(ask: suspend () -> T): T? = try {
        ask()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.d("YouTubePage", "not told: ${e.message}")
        null
    }
}

/** Longer lists start folded. */
private const val SHORT_LIST = 6

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun YouTubePageScreen(model: YouTubePageModel, forBooks: Boolean) {
    val context = LocalContext.current
    val state by model.state.collectAsStateWithLifecycle()
    val store = remember { PodcastStore.get(context) }
    val podcasts by store.podcasts.collectAsStateWithLifecycle()
    val now by PodcastPlayer.now.collectAsStateWithLifecycle()
    var allOfList by rememberSaveable { mutableStateOf(false) }
    val item = state.item
    val asBook = forBooks || item.isPlaylist
    val saved = remember(podcasts, item) {
        if (item.isPlaylist) podcasts.firstOrNull { it.feedUrl == Audiobooks.FEED_PREFIX + item.id }
        else podcasts.firstOrNull { p -> p.episodes.any { it.videoId == item.id } }
    }
    val show = saved ?: remember(state, asBook) { state.show(asBook) }
    val episodes = remember(show, item) { show?.episodes.orEmpty().filter { item.isPlaylist || it.videoId == item.id } }

    fun add(book: Boolean) {
        val new = state.show(book) ?: return
        if (new.isBook) store.subscribe(new) else store.upsertEpisode(new.copy(episodes = emptyList()), new.episodes.first())
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.youtube_page_title)) },
                navigationIcon = {
                    IconButton(onClick = { (context as? Activity)?.finish() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) }
                },
                actions = { if (state.complete && !item.isPlaylist) OtherShelf(saved, asBook, item, ::add) },
            )
        },
        bottomBar = { EpisodeBar() },
    ) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp)) {
            item(key = "head") { Head(state) }
            if (state.gone) {
                item(key = "gone") { Notice(stringResource(if (item.isPlaylist) R.string.youtube_playlist_gone else R.string.youtube_video_gone)) }
                return@LazyColumn
            }
            item(key = "actions") {
                Actions(state, show, saved, episodes, asBook, onAdd = { add(asBook) })
            }
            state.problem?.let { item(key = "problem") { Notice(stringResource(whyNot(it)), onRetry = model::load) } }
            item(key = "facts") { Facts(state) }
            item(key = "voice") { VoiceNotes(state) }

            val comments = state.comments.orEmpty()
            val about = Voice.remarks(comments).take(5)
            val shownComments = about.ifEmpty { comments.take(3) }
            if (shownComments.isNotEmpty()) {
                item(key = "comments-title") { Heading(stringResource(if (about.isEmpty()) R.string.youtube_comments else R.string.youtube_comments_voice)) }
                itemsIndexed(shownComments, key = { i, _ -> "comment-$i" }) { _, comment -> Comment(comment) }
            }

            val chapters = if (item.isPlaylist) emptyList() else episodes.firstOrNull()?.chapters.orEmpty()
            if (chapters.isNotEmpty() && show != null) {
                item(key = "chapters-title") { Heading(pluralStringResource(R.plurals.podcast_chapter_count, chapters.size, chapters.size)) }
                val shown = if (allOfList) chapters else chapters.take(SHORT_LIST)
                itemsIndexed(shown, key = { i, _ -> "chapter-$i" }) { i, chapter ->
                    PartRow(i + 1, chapter.title, clock(chapter.startMs), current = false) {
                        PodcastPlayer.play(context, show, episodes.first(), chapter.startMs)
                    }
                }
                if (shown.size < chapters.size) item(key = "more") { More(chapters.size) { allOfList = true } }
            }
            if (item.isPlaylist && show != null) {
                item(key = "parts-title") { Heading(pluralStringResource(R.plurals.books_part_count, episodes.size, episodes.size)) }
                val shown = if (allOfList) episodes else episodes.take(SHORT_LIST)
                itemsIndexed(shown, key = { _, part -> part.guid }) { i, part ->
                    PartRow(
                        number = i + 1, title = part.title,
                        detail = listOfNotNull(clock(part.durationSeconds * 1000L), YouTubeSearch.formatViews(part.views)).joinToString(" · "),
                        current = now?.episode?.guid == part.guid,
                    ) { PodcastPlayer.play(context, show, part) }
                }
                if (shown.size < episodes.size) item(key = "more") { More(episodes.size) { allOfList = true } }
            }

            val description = (if (item.isPlaylist) state.playlist?.description else state.video?.description).orEmpty().trim()
            if (description.isNotEmpty()) item(key = "description") {
                Heading(stringResource(R.string.youtube_description))
                Folded(description, lines = 5)
            }
        }
    }
}

/** For a video that belongs on the other shelf: Podcasts instead of Audiobooks, or the other way round. */
@Composable
private fun OtherShelf(saved: Podcast?, asBook: Boolean, item: YouTubeItem, add: (book: Boolean) -> Unit) {
    val store = PodcastStore.get(LocalContext.current)
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.episode_more)) }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            when {
                saved == null -> DropdownMenuItem(
                    text = { Text(stringResource(if (asBook) R.string.podcast_add else R.string.books_add)) },
                    onClick = { menu = false; add(!asBook) },
                )
                saved.isBook -> DropdownMenuItem(
                    text = { Text(stringResource(R.string.books_move_to_podcasts)) },
                    onClick = { menu = false; store.moveToPodcasts(saved) },
                )
                else -> DropdownMenuItem(
                    text = { Text(stringResource(R.string.podcast_move_to_books)) },
                    onClick = { menu = false; saved.episodes.firstOrNull { it.videoId == item.id }?.let { store.moveToBooks(saved, it) } },
                )
            }
        }
    }
}

@Composable
private fun Head(state: YouTubePageModel.State) {
    val item = state.item
    Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val video = if (item.isPlaylist) state.parts.firstOrNull()?.id else item.id
        VideoCover(
            url = item.imageUrl ?: video?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" },
            label = when {
                item.isPlaylist -> item.parts.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.books_part_count, it, it) }
                item.durationSec > 0 -> clock(item.durationSec * 1000L)
                else -> null
            },
            isPlaylist = item.isPlaylist, corner = 12.dp,
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        )
        if (item.title.isNotEmpty()) Text(item.title, style = MaterialTheme.typography.titleLarge)
        item.channel?.let { ChannelLine(it, item.verified, MaterialTheme.colorScheme.onSurfaceVariant, more = state.video?.subscribers) }
    }
}

@Composable
private fun Actions(
    state: YouTubePageModel.State,
    show: Podcast?,
    saved: Podcast?,
    episodes: List<Episode>,
    asBook: Boolean,
    onAdd: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { PodcastStore.get(context) }
    val downloads by store.downloads.collectAsStateWithLifecycle()
    val positions by store.positions.collectAsStateWithLifecycle()
    val playedAt by store.playedAt.collectAsStateWithLifecycle()
    val jobs by remember { DownloadRepository.get(context) }.jobs.collectAsStateWithLifecycle()
    val now by PodcastPlayer.now.collectAsStateWithLifecycle()
    val playing by PodcastPlayer.isPlaying.collectAsStateWithLifecycle()
    val loading by PodcastPlayer.isLoading.collectAsStateWithLifecycle()
    val downloader = rememberDownloader()
    val loaded = now?.episode?.guid.let { guid -> guid != null && episodes.any { it.guid == guid } }
    val begun = episodes.any { (positions[it.guid] ?: 0L) > 5_000L }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    if (loaded) return@Button SessionBridge.togglePlayPause()
                    val from = show ?: return@Button
                    // A video goes on where it was left; a book with the part it was left in.
                    val part = if (from.isBook) from.episodes[Audiobooks.place(from, positions, playedAt).index] else episodes.first()
                    PodcastPlayer.play(context, from, part)
                },
                enabled = episodes.isNotEmpty(),
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                modifier = Modifier.weight(1f),
            ) {
                val icon = Modifier.size(ButtonDefaults.IconSize)
                when {
                    loaded && loading -> CircularProgressIndicator(icon, strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    loaded && playing -> Icon(Icons.Default.Pause, contentDescription = null, modifier = icon)
                    else -> Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = icon)
                }
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(
                    stringResource(if (loaded && playing) R.string.player_pause else if (begun) R.string.books_continue else R.string.youtube_listen),
                    maxLines = 1,
                )
            }
            FilledTonalButton(
                onClick = {
                    val at = if (loaded && !state.item.isPlaylist) PodcastPlayer.currentPositionMs() ?: 0L else 0L
                    openYouTube(context, state.item.url, at)
                },
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Default.SmartDisplay, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.episode_youtube), maxLines = 1)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    when {
                        saved == null -> onAdd()
                        saved.isBook -> AudiobooksActivity.open(context, saved.feedUrl)
                        else -> PodcastsActivity.open(context, saved.feedUrl)
                    }
                },
                enabled = saved != null || state.canKeep(asBook),
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(if (saved == null) Icons.Default.Add else Icons.Default.Check, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(
                    stringResource(
                        when {
                            saved == null -> if (asBook) R.string.books_add_short else R.string.podcast_add_short
                            saved.isBook -> R.string.books_added
                            else -> R.string.podcast_added
                        },
                    ),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            val missing = episodes.filter { it.guid !in downloads }
            val running = missing.mapNotNull { jobs.of(it) }
            val percent = running.singleOrNull()?.let { (it.stage as? JobStage.Downloading)?.progress?.toInt() }
            OutlinedButton(
                onClick = { show?.let { downloader.start(it, missing) } },
                enabled = missing.isNotEmpty() && running.isEmpty() && (saved != null || state.canKeep(asBook)),
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier.weight(1f),
            ) {
                val done = episodes.isNotEmpty() && missing.isEmpty()
                Icon(if (done) Icons.Default.DownloadDone else Icons.Default.Download, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(
                    when {
                        done -> stringResource(R.string.podcast_downloaded)
                        percent != null -> "$percent%"
                        running.isNotEmpty() -> stringResource(R.string.podcast_downloading)
                        else -> stringResource(R.string.podcast_download)
                    },
                    maxLines = 1,
                )
            }
        }
    }
}

/** The numbers, side by side. */
@Composable
private fun Facts(state: YouTubePageModel.State) {
    val context = LocalContext.current
    val item = state.item
    val facts = buildList {
        if (item.isPlaylist) {
            state.playlist?.views?.let { add(YouTubeSearch.shortCount(it) to R.string.youtube_fact_playlist_views) }
            state.parts.firstOrNull()?.views?.let { add(YouTubeSearch.shortCount(it) to R.string.youtube_fact_first_part) }
            if (state.complete) add(shortLengthText(state.parts.sumOf { it.durationSec * 1000L }) to R.string.youtube_fact_length)
        } else {
            item.views?.let { add(YouTubeSearch.shortCount(it) to R.string.youtube_fact_views) }
            state.video?.likes?.let { add(YouTubeSearch.shortCount(it) to R.string.youtube_fact_likes) }
            state.video?.comments?.let { add(YouTubeSearch.shortCount(it) to R.string.youtube_fact_comments) }
        }
        state.video?.publishedAt?.takeIf { it > 0 }?.let {
            val flags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_NO_MONTH_DAY or DateUtils.FORMAT_ABBREV_MONTH
            add(DateUtils.formatDateTime(context, it, flags) to R.string.youtube_fact_published)
        }
    }
    if (facts.isEmpty()) {
        // Keeps the place, so that the page does not jump when the numbers come.
        Box(Modifier.fillMaxWidth().padding(top = 16.dp).height(64.dp), contentAlignment = Alignment.Center) {
            if (state.loading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        facts.forEach { (value, label) ->
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).height(64.dp).padding(horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Text(value, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    stringResource(label), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** What the numbers and the texts say, in words. */
@Composable
private fun VoiceNotes(state: YouTubePageModel.State) {
    val item = state.item
    val video = state.video
    Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (item.isPlaylist && state.complete) Audiobooks.staying(state.parts)?.let { percent ->
            Line(Icons.AutoMirrored.Filled.TrendingDown, stringResource(R.string.youtube_staying, percent))
            ViewsPerPart(state.parts.map { it.views ?: 0L })
        }
        if (video != null) {
            val likes = video.likes ?: 0L
            val views = video.views ?: 0L
            if (likes > 0 && views > likes) Line(
                Icons.Default.ThumbUp,
                stringResource(if (item.isPlaylist) R.string.youtube_liked_first_part else R.string.youtube_liked, (views + likes / 2) / likes),
            )
            val computer = Voice.computerMade(video.description)
            val reader = Voice.reader(item.title, video.description)
            when {
                computer != null -> Line(Icons.Default.SmartToy, stringResource(R.string.youtube_computer_voice, computer), warning = true)
                reader != null -> Line(Icons.Default.RecordVoiceOver, stringResource(R.string.youtube_read_by, reader))
                else -> Line(Icons.Default.RecordVoiceOver, stringResource(R.string.youtube_reader_unknown))
            }
        }
    }
}

@Composable
private fun Line(icon: ImageVector, text: String, warning: Boolean = false) {
    val color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, contentDescription = null, tint = if (warning) color else MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

/** How often each part was watched, from first to last. Where it falls, listeners gave up. */
@Composable
private fun ViewsPerPart(views: List<Long>) {
    val most = views.max().coerceAtLeast(1)
    val color = MaterialTheme.colorScheme.primary
    // More bars than this are hairlines; neighbours share one then.
    val bars = views.chunked((views.size + MOST_BARS - 1) / MOST_BARS) { it.average() / most }
    val label = stringResource(R.string.youtube_views_per_part)
    Column(Modifier.padding(start = 32.dp)) {
        Canvas(Modifier.fillMaxWidth().height(44.dp)) {
            val step = size.width / bars.size
            val width = (step - 2.dp.toPx()).coerceIn(1f, 24.dp.toPx())
            bars.forEachIndexed { i, share ->
                val height = (size.height * share.toFloat()).coerceAtLeast(2.dp.toPx())
                drawRoundRect(
                    color, topLeft = Offset(i * step, size.height - height), size = Size(width, height),
                    cornerRadius = CornerRadius(minOf(width / 2, 2.dp.toPx())),
                )
            }
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    }
}

private const val MOST_BARS = 60

@Composable
private fun Comment(comment: YouTubeComment) {
    Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Folded(comment.text, lines = 4)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val quiet = MaterialTheme.colorScheme.onSurfaceVariant
            Text(
                listOfNotNull(comment.author.ifBlank { null }, comment.age).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (comment.likes > 0) {
                Icon(Icons.Default.ThumbUp, contentDescription = null, tint = quiet, modifier = Modifier.padding(start = 6.dp).size(12.dp))
                Text(YouTubeSearch.shortCount(comment.likes), style = MaterialTheme.typography.labelSmall, color = quiet)
            }
        }
    }
}

/** A long text, opened and closed with a tap. */
@Composable
internal fun Folded(text: String, lines: Int) {
    var open by rememberSaveable(text) { mutableStateOf(false) }
    Text(
        text, style = MaterialTheme.typography.bodyMedium, maxLines = if (open) Int.MAX_VALUE else lines, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().clickable { open = !open }.animateContentSize(),
    )
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 24.dp, bottom = 4.dp))
}

@Composable
private fun More(count: Int, onClick: () -> Unit) {
    TextButton(onClick = onClick) { Text(stringResource(R.string.youtube_show_all, count)) }
}

@Composable
internal fun Notice(text: String, onRetry: (() -> Unit)? = null) {
    Column(Modifier.padding(top = 16.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onRetry != null) TextButton(onClick = onRetry, contentPadding = PaddingValues(0.dp)) { Text(stringResource(R.string.suggest_retry)) }
    }
}
