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
import android.text.format.Formatter
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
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
import org.akanework.gramophone.extras.importer.DownloadJob
import org.akanework.gramophone.extras.importer.DownloadRepository
import org.akanework.gramophone.extras.importer.JobKind
import org.akanework.gramophone.extras.importer.JobStage
import org.akanework.gramophone.extras.importer.YouTubeLinks
import org.akanework.gramophone.extras.podcast.Continue
import org.akanework.gramophone.extras.podcast.Cover
import org.akanework.gramophone.extras.podcast.Podcast
import org.akanework.gramophone.extras.podcast.PodcastPlayer
import org.akanework.gramophone.extras.podcast.PodcastRefresher
import org.akanework.gramophone.extras.podcast.PodcastSearch
import org.akanework.gramophone.extras.podcast.PodcastStore
import org.akanework.gramophone.extras.podcast.SearchResult
import org.akanework.gramophone.extras.podcast.lengthText
import org.akanework.gramophone.extras.ui.ExtrasTheme
import org.akanework.gramophone.extras.ui.ProgressLine
import org.akanework.gramophone.extras.ui.whyNot
import org.akanework.gramophone.extras.youtube.YouTubeItem
import org.akanework.gramophone.extras.youtube.YouTubePages

/**
 * Podcasts: find a show or a long video, look at it, follow it, stream or
 * download its episodes, and go on where it was left. Audiobooks have a
 * screen of their own, [AudiobooksActivity].
 */
class PodcastsActivity : ComponentActivity() {

    private val model: PodcastsModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { ExtrasTheme { PodcastsRoot(model) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(PodcastsModel.SHOW)?.let(model::open)
    }

    companion object {
        /** The list of shows, or right away the one at [feedUrl]. */
        fun open(context: Context, feedUrl: String? = null) = context.startActivity(
            Intent(context, PodcastsActivity::class.java).putExtra(PodcastsModel.SHOW, feedUrl)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
    }
}

/** The search, and which show is open. */
class PodcastsModel(private val saved: SavedStateHandle) : ViewModel() {

    /** Both places are asked at once; each is null until it has answered. */
    data class Search(
        val query: String,
        val shows: Result<List<SearchResult>>? = null,
        val videos: Result<List<YouTubeItem>>? = null,
    )

    /** The address of the show that is open. The first value is the intent's extra of the same name. */
    val openShow: StateFlow<String?> = saved.getStateFlow(SHOW, null)

    /** A show somebody looks around in without following it. The phone's own long recordings are one as well. */
    private val _visiting = MutableStateFlow<Podcast?>(null)
    val visiting: StateFlow<Podcast?> = _visiting.asStateFlow()

    private val _search = MutableStateFlow<Search?>(null)
    val search: StateFlow<Search?> = _search.asStateFlow()
    private var job: Job? = null

    fun open(feedUrl: String) { saved[SHOW] = feedUrl }

    fun close() { saved[SHOW] = null }

    fun visit(show: Podcast) {
        _visiting.value = show
        open(show.feedUrl)
    }

    fun search(query: String) {
        job?.cancel()
        _search.value = Search(query)
        job = viewModelScope.launch {
            launch { answer { PodcastSearch.search(query) }.let { shows -> _search.update { it?.copy(shows = shows) } } }
            launch { answer { YouTubePages.search(query, YouTubePages.Find.LONG).items }.let { videos -> _search.update { it?.copy(videos = videos) } } }
        }
    }

    fun endSearch() {
        job?.cancel()
        _search.value = null
    }

    private suspend fun <T> answer(ask: suspend () -> T): Result<T> = try {
        Result.success(ask())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Podcasts", "search failed", e)
        Result.failure(e)
    }

    companion object {
        const val SHOW = "show"
    }
}

@Composable
private fun PodcastsRoot(model: PodcastsModel) {
    val context = LocalContext.current
    val podcasts by remember { PodcastStore.get(context) }.podcasts.collectAsStateWithLifecycle()
    val open by model.openShow.collectAsStateWithLifecycle()
    val visiting by model.visiting.collectAsStateWithLifecycle()
    val followed = open?.let { url -> podcasts.firstOrNull { it.feedUrl == url && !it.isBook } }
    val show = followed ?: visiting?.takeIf { it.feedUrl == open }
    // The list is where it was, search and all, when a show is closed again.
    val screens = rememberSaveableStateHolder()
    if (show != null) {
        BackHandler { model.close() }
        ShowScreen(show, followed = followed != null, onBack = model::close)
    } else {
        screens.SaveableStateProvider("shows") { ShowsScreen(model, podcasts.filterNot { it.isBook }, podcasts.filter { it.isBook }) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShowsScreen(model: PodcastsModel, shows: List<Podcast>, books: List<Podcast>) {
    val context = LocalContext.current
    val store = remember { PodcastStore.get(context) }
    val repository = remember { DownloadRepository.get(context) }
    val loaded by store.loaded.collectAsStateWithLifecycle()
    val positions by store.positions.collectAsStateWithLifecycle()
    val playedAt by store.playedAt.collectAsStateWithLifecycle()
    val downloads by store.downloads.collectAsStateWithLifecycle()
    val jobs by repository.jobs.collectAsStateWithLifecycle()
    val search by model.search.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbars = remember { SnackbarHostState() }
    val links = rememberLinkOpener(book = false)
    var typed by rememberSaveable { mutableStateOf("") }
    /** Every show that was found, instead of the first few. */
    var allFound by rememberSaveable(search?.query) { mutableStateOf(false) }
    /** The feed that is being fetched, to be opened or followed. */
    var fetching by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }

    fun fetch(feedUrl: String, then: suspend (Podcast) -> Unit) {
        if (fetching != null) return
        fetching = feedUrl
        scope.launch {
            val show = try {
                PodcastSearch.fetchFeed(feedUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Podcasts", "could not read $feedUrl", e)
                null
            }
            fetching = null
            if (show != null) then(show) else snackbars.showSnackbar(context.getString(R.string.podcast_feed_failed))
        }
    }

    fun submit() {
        val q = typed.trim()
        when {
            q.isEmpty() -> Unit
            YouTubeLinks.isSearch(q) -> model.search(q)
            links.open(q) -> typed = ""
            else -> fetch(YouTubeLinks.extractUrls(q).first()) { typed = ""; model.visit(it) }
        }
    }

    // Quietly brings old lists of episodes (and channel avatars) up to date.
    LaunchedEffect(Unit) { PodcastRefresher.refreshIfStale(context) }
    BackHandler(enabled = search != null) { model.endSearch(); typed = "" }

    // Read again whenever the screen comes back, for files the library filter has hidden since.
    val local by produceState<Podcast?>(null) { value = store.localLongAudio() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbars) },
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.podcast_title)) },
                    navigationIcon = {
                        IconButton(onClick = { (context as? Activity)?.finish() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) }
                    },
                    actions = {
                        IconButton(onClick = { AudiobooksActivity.open(context) }) {
                            Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = stringResource(R.string.books_title))
                        }
                        if (shows.isNotEmpty()) IconButton(
                            onClick = {
                                refreshing = true
                                scope.launch {
                                    val failed = PodcastRefresher.refresh(context)
                                    refreshing = false
                                    if (failed > 0) snackbars.showSnackbar(context.getString(R.string.podcast_refresh_failed, failed))
                                }
                            },
                            enabled = !refreshing,
                        ) {
                            if (refreshing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.podcast_refresh))
                        }
                    },
                )
                SearchBox(
                    text = typed, onText = { typed = it },
                    hint = stringResource(R.string.podcast_search_hint),
                    clearable = typed.isNotEmpty() || search != null, onClear = { typed = ""; model.endSearch() },
                    onSearch = ::submit,
                    busy = fetching != null && search == null,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        },
        bottomBar = { EpisodeBar() },
    ) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets), contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)) {
            val finds = search
            if (finds != null) {
                results(
                    finds, followed = shows.mapTo(HashSet()) { it.feedUrl }, fetching = fetching,
                    allShows = allFound, onAllShows = { allFound = true },
                    onRetry = { model.search(finds.query) },
                    onOpen = { r -> if (shows.any { it.feedUrl == r.feedUrl }) model.open(r.feedUrl) else fetch(r.feedUrl) { model.visit(it) } },
                    onFollow = { r ->
                        fetch(r.feedUrl) {
                            store.subscribe(it)
                            snackbars.showSnackbar(context.getString(R.string.podcast_followed, it.title))
                        }
                    },
                    onVideo = { YouTubePageActivity.open(context, it, book = false) },
                )
                return@LazyColumn
            }
            if (!loaded) return@LazyColumn

            item(key = "books") { FoundInPodcasts(shows) }
            val goOn = Continue.list(shows, positions, playedAt, limit = 3)
            if (goOn.isNotEmpty()) {
                item(key = "continue") { SectionTitle(stringResource(R.string.home_continue)) }
                items(goOn, key = { "continue:" + it.episode.guid }) { c ->
                    ContinueRow(c, onOpen = { model.open(c.show.feedUrl) }) { PodcastPlayer.play(context, c.show, c.episode) }
                }
            }
            // A book's parts load on the page of the book.
            val parts = books.flatMapTo(HashSet()) { b -> b.episodes.map { it.audioUrl } }
            val running = jobs.filter { !it.stage.isTerminal && (it.kind == JobKind.PODCAST || it.asPodcast) && it.url !in parts }
            if (running.isNotEmpty()) {
                item(key = "running") { SectionTitle(stringResource(R.string.podcast_downloading), running.size) }
                items(running, key = { "job:" + it.id }) { job -> RunningRow(job, onCancel = { repository.cancel(job.id) }) }
            }
            if (shows.isEmpty()) item(key = "empty") {
                Text(
                    stringResource(R.string.podcast_empty), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp),
                )
            } else {
                item(key = "following") { SectionTitle(stringResource(R.string.podcast_following), shows.size) }
                // What was listened to or has something new comes first.
                val sorted = shows.sortedByDescending { show -> show.episodes.maxOfOrNull { maxOf(it.publishedAt, playedAt[it.guid] ?: 0L) } ?: 0L }
                items(sorted, key = { it.feedUrl }) { ShowRow(it, onClick = { model.open(it.feedUrl) }) }
            }
            local?.let { onPhone ->
                item(key = "local") { SectionTitle(stringResource(R.string.podcast_local), onPhone.episodes.size) }
                item(key = "local-row") { ShowRow(onPhone, onClick = { model.visit(onPhone) }) }
            }
            item(key = "storage") { Storage(downloads, positions, snackbars) }
        }
    }
}

/** How many of the shows a search finds are listed at first. */
private const val FIRST_SHOWS = 5

private fun LazyListScope.results(
    search: PodcastsModel.Search,
    followed: Set<String>,
    fetching: String?,
    allShows: Boolean,
    onAllShows: () -> Unit,
    onRetry: () -> Unit,
    onOpen: (SearchResult) -> Unit,
    onFollow: (SearchResult) -> Unit,
    onVideo: (YouTubeItem) -> Unit,
) {
    fun <T> section(name: String, title: Int, why: (Throwable) -> Int, answer: Result<List<T>>?, rows: LazyListScope.(List<T>) -> Unit) {
        item(key = name) { SectionTitle(stringResource(title), answer?.getOrNull()?.size) }
        val found = answer?.getOrNull()
        val problem = answer?.exceptionOrNull()
        when {
            answer == null -> item(key = "$name-loading") {
                Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) }
            }
            problem != null -> item(key = "$name-failed") {
                Box(Modifier.padding(horizontal = 16.dp)) { Notice(stringResource(why(problem)), onRetry) }
            }
            found.isNullOrEmpty() -> item(key = "$name-none") {
                Box(Modifier.padding(horizontal = 16.dp)) { Notice(stringResource(R.string.podcast_no_results)) }
            }
            else -> rows(found)
        }
    }
    section("shows", R.string.podcast_results, { R.string.podcast_no_connection }, search.shows) { shows ->
        // The best fits come first. All of them at once would push what YouTube found out of sight.
        val shown = if (allShows || shows.size <= FIRST_SHOWS + 1) shows else shows.take(FIRST_SHOWS)
        items(shown, key = { it.feedUrl }) { r ->
            ResultRow(r, followed = r.feedUrl in followed, busy = r.feedUrl == fetching, onOpen = { onOpen(r) }, onFollow = { onFollow(r) })
        }
        if (shown.size < shows.size) item(key = "shows-more") {
            TextButton(onClick = onAllShows, modifier = Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.youtube_show_all, shows.size)) }
        }
    }
    section("videos", R.string.podcast_results_youtube, ::whyNot, search.videos) { videos ->
        items(videos, key = { "video:" + it.id }) { v -> YouTubeRow(v) { onVideo(v) } }
    }
}

@Composable
internal fun SectionTitle(title: String, count: Int? = null) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (count != null) Text(count.toString(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A row with a square cover, two lines of text and something to press. */
@Composable
private fun CoverRow(
    image: String?,
    title: String,
    lines: List<String?>,
    onClick: () -> Unit,
    fallback: String? = null,
    heard: Float = 0f,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Cover(image, 64.dp, Modifier.size(64.dp), corner = 8.dp, fallback = fallback)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            lines.forEach { line ->
                if (!line.isNullOrEmpty()) Text(
                    line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (heard > 0f) ProgressLine(heard, Modifier.padding(top = 4.dp), height = 3.dp)
        }
        trailing()
    }
}

@Composable
private fun ContinueRow(item: Continue, onOpen: () -> Unit, onPlay: () -> Unit) {
    val left = item.leftMs.takeIf { item.totalMs > 0 }?.let { stringResource(R.string.episode_left, lengthText(it)) }
    CoverRow(
        image = item.episode.imageUrl ?: item.show.imageUrl, fallback = item.show.imageUrl,
        title = item.episode.title, lines = listOf(listOfNotNull(item.show.title, left).joinToString(" · ")),
        heard = item.fraction, onClick = onOpen,
    ) {
        FilledTonalIconButton(onClick = onPlay) { Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.books_continue)) }
    }
}

@Composable
private fun ResultRow(result: SearchResult, followed: Boolean, busy: Boolean, onOpen: () -> Unit, onFollow: () -> Unit) {
    val count = result.episodeCount.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.podcast_episode_count, it, it) }
    CoverRow(result.imageUrl, result.title, listOf(result.author, count), onClick = onOpen) {
        when {
            busy -> CircularProgressIndicator(Modifier.padding(horizontal = 12.dp).size(22.dp), strokeWidth = 2.dp)
            followed -> Icon(Icons.Default.Check, contentDescription = stringResource(R.string.podcast_following), tint = MaterialTheme.colorScheme.primary)
            else -> FilledTonalButton(onClick = onFollow) { Text(stringResource(R.string.podcast_follow)) }
        }
    }
}

@Composable
private fun ShowRow(show: Podcast, onClick: () -> Unit) {
    val count = pluralStringResource(R.plurals.podcast_episode_count, show.episodes.size, show.episodes.size)
    val newest = show.episodes.maxOfOrNull { it.publishedAt }?.takeIf { it > 0 }?.let { stringResource(R.string.podcast_newest, age(it)) }
    CoverRow(show.imageUrl, show.title, listOf(show.author, listOfNotNull(count, newest).joinToString(" · ")), onClick = onClick)
}

/** "3 days ago", or the date when that is long past. */
internal fun age(at: Long): String =
    DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()

@Composable
private fun RunningRow(job: DownloadJob, onCancel: () -> Unit) {
    val percent = (job.stage as? JobStage.Downloading)?.progress?.toInt()
    CoverRow(null, job.label, listOf(if (percent != null) "$percent%" else stringResource(R.string.podcast_preparing)), onClick = {}) {
        DownloadButton(job, downloaded = false, onDownload = {}, onCancel = onCancel, onDelete = {})
    }
}

/** What downloads take, and a way to get rid of those that were heard. */
@Composable
private fun Storage(downloads: Map<String, String>, positions: Map<String, Long>, snackbars: SnackbarHostState) {
    val context = LocalContext.current
    val store = remember { PodcastStore.get(context) }
    val scope = rememberCoroutineScope()
    var cleaned by remember { mutableIntStateOf(0) }
    var asking by remember { mutableStateOf(false) }
    val stats by produceState<PodcastStore.StorageStats?>(null, downloads, positions, cleaned) { value = store.storageStats() }
    val s = stats?.takeIf { it.count > 0 } ?: return
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            pluralStringResource(R.plurals.podcast_storage, s.count, size(s.bytes), s.count),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
        )
        if (s.finishedCount > 0) TextButton(onClick = { asking = true }) { Text(stringResource(R.string.podcast_cleanup, size(s.finishedBytes))) }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(stringResource(R.string.podcast_cleanup_title)) },
        text = { Text(stringResource(R.string.podcast_cleanup_body, s.finishedCount, size(s.finishedBytes))) },
        confirmButton = {
            TextButton(onClick = {
                asking = false
                scope.launch {
                    val freed = store.deleteFinishedDownloads()
                    cleaned++
                    snackbars.showSnackbar(context.getString(R.string.podcast_cleanup_done, size(freed)))
                }
            }) { Text(stringResource(R.string.podcast_delete_download)) }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(android.R.string.cancel)) } },
    )
}
