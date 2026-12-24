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
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.importer.YouTubeLinks
import org.akanework.gramophone.extras.importer.YouTubeSearch
import org.akanework.gramophone.extras.player.SessionBridge
import org.akanework.gramophone.extras.podcast.Audiobooks
import org.akanework.gramophone.extras.podcast.Podcast
import org.akanework.gramophone.extras.podcast.PodcastPlayer
import org.akanework.gramophone.extras.podcast.PodcastStore
import org.akanework.gramophone.extras.podcast.lengthText
import org.akanework.gramophone.extras.ui.ChipRow
import org.akanework.gramophone.extras.ui.ExtrasTheme
import org.akanework.gramophone.extras.ui.whyNot
import org.akanework.gramophone.extras.youtube.ItemPage
import org.akanework.gramophone.extras.youtube.PlaylistPage
import org.akanework.gramophone.extras.youtube.YouTubeItem
import org.akanework.gramophone.extras.youtube.YouTubePages

/**
 * Audiobooks and storybooks from YouTube: search with the numbers that tell a
 * good one from a bad one, a shelf of those that were kept, and a page for
 * each with its parts and how far along it is.
 */
class AudiobooksActivity : ComponentActivity() {

    private val model: AudiobooksModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { ExtrasTheme { AudiobooksRoot(model) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(AudiobooksModel.BOOK)?.let(model::open)
    }

    companion object {
        /** The shelf, or right away the book at [feedUrl]. */
        fun open(context: Context, feedUrl: String? = null) = context.startActivity(
            Intent(context, AudiobooksActivity::class.java).putExtra(AudiobooksModel.BOOK, feedUrl)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
    }
}

/** The search, and which book is open. */
class AudiobooksModel(private val saved: SavedStateHandle) : ViewModel() {

    data class Search(
        val query: String,
        val find: YouTubePages.Find,
        val items: List<YouTubeItem> = emptyList(),
        val more: String? = null,
        val loading: Boolean = true,
        val problem: Throwable? = null,
    )

    /** The address of the book that is open. The first value is the intent's extra of the same name. */
    val openBook: StateFlow<String?> = saved.getStateFlow(BOOK, null)

    fun open(feedUrl: String) { saved[BOOK] = feedUrl }

    fun close() { saved[BOOK] = null }

    private val _search = MutableStateFlow<Search?>(null)
    /** Null: the shelf is shown. */
    val search: StateFlow<Search?> = _search.asStateFlow()

    /** The pages of playlists that were on screen. A search does not say how often a playlist was watched. */
    private val _playlists = MutableStateFlow<Map<String, PlaylistPage>>(emptyMap())
    val playlists: StateFlow<Map<String, PlaylistPage>> = _playlists.asStateFlow()

    private var job: Job? = null
    /** Rows ask one after the other, and none of them after YouTube has once refused. */
    private val gate = Semaphore(1)
    private var refused = false

    fun search(query: String, find: YouTubePages.Find) {
        job?.cancel()
        refused = false
        _search.value = Search(query, find)
        job = viewModelScope.launch { fill { YouTubePages.search(query, find) } }
    }

    fun more() {
        val now = _search.value ?: return
        val token = now.more ?: return
        if (now.loading) return
        _search.value = now.copy(loading = true, problem = null)
        job = viewModelScope.launch { fill { YouTubePages.searchMore(token) } }
    }

    fun retry() = _search.value?.let { if (it.items.isEmpty()) search(it.query, it.find) else more() }

    fun endSearch() {
        job?.cancel()
        _search.value = null
    }

    private suspend fun fill(ask: suspend () -> ItemPage) {
        try {
            val page = ask()
            _search.update { it?.copy(items = (it.items + page.items).distinctBy(YouTubeItem::id), more = page.more, loading = false) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Audiobooks", "search failed", e)
            _search.update { it?.copy(loading = false, problem = e) }
        }
    }

    suspend fun look(playlistId: String) {
        if (playlistId in _playlists.value) return
        gate.withPermit {
            if (refused || playlistId in _playlists.value) return
            try {
                YouTubePages.playlist(playlistId)?.let { page -> _playlists.update { it + (playlistId to page) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d("Audiobooks", "no page for $playlistId: ${e.message}")
                refused = true
            }
        }
    }

    companion object {
        const val BOOK = "book"
    }
}

@Composable
private fun AudiobooksRoot(model: AudiobooksModel) {
    val context = LocalContext.current
    val podcasts by remember { PodcastStore.get(context) }.podcasts.collectAsStateWithLifecycle()
    val open by model.openBook.collectAsStateWithLifecycle()
    val book = open?.let { url -> podcasts.firstOrNull { it.feedUrl == url && it.isBook } }
    // The shelf is where it was, search and all, when a book is closed again.
    val screens = rememberSaveableStateHolder()
    if (book != null) {
        BackHandler { model.close() }
        BookScreen(book, onBack = model::close)
    } else {
        screens.SaveableStateProvider("shelf") { ShelfScreen(model, podcasts) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShelfScreen(model: AudiobooksModel, podcasts: List<Podcast>) {
    val context = LocalContext.current
    val store = remember { PodcastStore.get(context) }
    val search by model.search.collectAsStateWithLifecycle()
    val playlists by model.playlists.collectAsStateWithLifecycle()
    val loaded by store.loaded.collectAsStateWithLifecycle()
    val positions by store.positions.collectAsStateWithLifecycle()
    val playedAt by store.playedAt.collectAsStateWithLifecycle()
    val downloads by store.downloads.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val links = rememberLinkOpener(book = true)
    var typed by rememberSaveable { mutableStateOf("") }

    fun submit() {
        val q = typed.trim()
        when {
            q.isEmpty() -> Unit
            YouTubeLinks.isSearch(q) -> model.search(Audiobooks.query(q), search?.find ?: YouTubePages.Find.LONG)
            links.open(q) -> typed = ""
            else -> Toast.makeText(context, R.string.youtube_not_a_video, Toast.LENGTH_LONG).show()
        }
    }

    BackHandler(enabled = search != null) { model.endSearch(); typed = "" }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.books_title)) },
                    navigationIcon = {
                        IconButton(onClick = { (context as? Activity)?.finish() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) }
                    },
                )
                SearchBox(
                    text = typed, onText = { typed = it },
                    hint = stringResource(R.string.books_search_hint),
                    clearable = typed.isNotEmpty() || search != null, onClear = { typed = ""; model.endSearch() },
                    onSearch = ::submit,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        },
        bottomBar = { EpisodeBar() },
    ) { insets ->
        val books = remember(podcasts, positions, playedAt) {
            podcasts.filter { it.isBook }.map { it to Audiobooks.place(it, positions, playedAt) }
                .sortedByDescending { (book, _) -> maxOf(book.refreshedAt, book.episodes.maxOfOrNull { playedAt[it.guid] ?: 0L } ?: 0L) }
        }
        LazyColumn(Modifier.fillMaxSize().padding(insets), contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)) {
            val finds = search
            if (finds != null) {
                results(finds, playlists, model, onOpen = { YouTubePageActivity.open(context, it, book = true) })
            } else if (loaded) {
                shelf(books, downloads.keys, onOpen = { model.open(it.feedUrl) })
                item(key = "found") { FoundInPodcasts(podcasts) }
                item(key = "topics") {
                    Topics(empty = books.isEmpty()) { (label, query) ->
                        typed = label
                        focus.clearFocus()
                        model.search(query, YouTubePages.Find.LONG)
                    }
                }
            }
        }
    }
}

private fun LazyListScope.results(
    search: AudiobooksModel.Search,
    playlists: Map<String, PlaylistPage>,
    model: AudiobooksModel,
    onOpen: (YouTubeItem) -> Unit,
) {
    item(key = "find") {
        ChipRow {
            listOf(
                YouTubePages.Find.LONG to R.string.books_find_best,
                YouTubePages.Find.MOST_WATCHED to R.string.books_find_most_watched,
                YouTubePages.Find.PLAYLISTS to R.string.books_find_playlists,
            ).forEach { (find, label) ->
                FilterChip(selected = search.find == find, onClick = { model.search(search.query, find) }, label = { Text(stringResource(label)) })
            }
        }
    }
    items(search.items, key = { it.id }) { item ->
        if (!item.isPlaylist) return@items YouTubeRow(item) { onOpen(item) }
        // Only for rows somebody stops at, so that scrolling through does not ask for every one of them.
        LaunchedEffect(item.id) { delay(400); model.look(item.id) }
        val page = playlists[item.id]
        val whole = page?.takeIf { it.parts.more == null }?.parts?.items?.sumOf { it.durationSec * 1000L }
        YouTubeRow(
            item = item.copy(views = page?.views),
            facts = page?.let { listOfNotNull(YouTubeSearch.formatViews(it.views), whole?.let(::lengthText)).joinToString(" · ") },
        ) { onOpen(item) }
    }
    when {
        search.loading -> item(key = "loading") {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp) }
        }
        search.problem != null -> item(key = "failed") {
            Box(Modifier.padding(horizontal = 16.dp)) { Notice(stringResource(whyNot(search.problem)), onRetry = { model.retry() }) }
        }
        search.items.isEmpty() -> item(key = "nothing") {
            Box(Modifier.padding(horizontal = 16.dp)) { Notice(stringResource(R.string.books_nothing_found)) }
        }
        search.more != null -> item(key = "more") {
            TextButton(onClick = model::more, modifier = Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.books_show_more)) }
        }
    }
}

private fun LazyListScope.shelf(books: List<Pair<Podcast, Audiobooks.Place>>, downloads: Set<String>, onOpen: (Podcast) -> Unit) {
    val current = books.firstOrNull { (_, place) -> place.started && !place.finished }
    if (current != null) {
        item(key = "current-title") { ShelfTitle(stringResource(R.string.home_continue)) }
        item(key = "current") { CurrentBook(current.first, current.second, onOpen = { onOpen(current.first) }) }
    }
    val others = books.filter { it != current }
    if (others.isNotEmpty()) {
        item(key = "books-title") { ShelfTitle(stringResource(if (current == null) R.string.books_mine else R.string.books_more_of_mine)) }
        items(others, key = { it.first.feedUrl }) { (book, place) -> BookRow(book, place, downloads, onClick = { onOpen(book) }) }
    }
}

@Composable
private fun ShelfTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp))
}

/** "Part 3 of 24 · 7 h 20 min left", or what there is to say before the first word. */
@Composable
internal fun placeText(book: Podcast, place: Audiobooks.Place): String {
    val parts = book.episodes.size
    val length = place.totalMs.takeIf { it > 0 }
    return when {
        place.finished -> stringResource(R.string.books_finished)
        !place.started -> listOfNotNull(
            pluralStringResource(R.plurals.books_part_count, parts, parts).takeIf { parts > 1 },
            length?.let(::lengthText),
        ).joinToString(" · ")
        else -> listOfNotNull(
            stringResource(R.string.books_part_of, place.index + 1, parts).takeIf { parts > 1 },
            length?.let { stringResource(R.string.episode_left, lengthText(place.leftMs)) },
        ).joinToString(" · ")
    }
}

/** The book somebody is in the middle of: one tap on the button and it goes on. */
@Composable
private fun CurrentBook(book: Podcast, place: Audiobooks.Place, onOpen: () -> Unit) {
    val context = LocalContext.current
    val now by PodcastPlayer.now.collectAsStateWithLifecycle()
    val playing by PodcastPlayer.isPlaying.collectAsStateWithLifecycle()
    val loaded = now?.show?.feedUrl == book.feedUrl
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        VideoCover(book.imageUrl, label = null, corner = 0.dp, heard = place.fraction, modifier = Modifier.fillMaxWidth())
        Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(placeText(book, place), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            FilledIconButton(
                onClick = { if (loaded) SessionBridge.togglePlayPause() else PodcastPlayer.play(context, book, book.episodes[place.index]) },
                modifier = Modifier.padding(start = 12.dp).size(48.dp),
            ) {
                if (loaded && playing) Icon(Icons.Default.Pause, contentDescription = stringResource(R.string.player_pause))
                else Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.books_continue))
            }
        }
    }
}

@Composable
private fun BookRow(book: Podcast, place: Audiobooks.Place, downloads: Set<String>, onClick: () -> Unit) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        VideoCover(book.imageUrl, label = null, heard = if (place.finished) 0f else place.fraction, modifier = Modifier.width(128.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(book.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            book.author?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (book.episodes.isNotEmpty() && book.episodes.all { it.guid in downloads }) {
                    Icon(Icons.Default.DownloadDone, contentDescription = stringResource(R.string.podcast_downloaded), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                }
                Text(placeText(book, place), style = MaterialTheme.typography.bodySmall, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Audiobooks that were saved to Podcasts while there was no better place for them. Asks until it is answered. */
@Composable
internal fun FoundInPodcasts(podcasts: List<Podcast>) {
    val context = LocalContext.current
    val store = remember { PodcastStore.get(context) }
    val downloads by store.downloads.collectAsStateWithLifecycle()
    val positions by store.positions.collectAsStateWithLifecycle()
    val left by store.booksLeftInPodcasts.collectAsStateWithLifecycle()
    val found = remember(podcasts, downloads, positions) { Audiobooks.inPodcasts(podcasts, downloads.keys, positions) }
    if (found.isEmpty() || left != false) return
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp)) {
            Text(pluralStringResource(R.plurals.books_in_podcasts, found.size, found.size), style = MaterialTheme.typography.titleSmall)
            Text(
                found.joinToString("\n") { (_, episode) -> episode.title },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp),
            )
            Row(Modifier.align(Alignment.End)) {
                TextButton(onClick = store::leaveBooksInPodcasts) { Text(stringResource(R.string.books_in_podcasts_leave)) }
                TextButton(onClick = { found.forEach { (show, episode) -> store.moveToBooks(show, episode) } }) { Text(stringResource(R.string.books_in_podcasts_move)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Topics(empty: Boolean, onPick: (Pair<String, String>) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        if (empty) Text(
            stringResource(R.string.books_empty), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp),
        )
        Text(stringResource(R.string.books_find_new), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 24.dp, bottom = 4.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Audiobooks.TOPICS.forEach { topic -> SuggestionChip(onClick = { onPick(topic) }, label = { Text(topic.first) }) }
        }
    }
}
