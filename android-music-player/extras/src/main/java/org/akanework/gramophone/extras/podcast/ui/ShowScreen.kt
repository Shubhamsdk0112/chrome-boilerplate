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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.importer.DownloadRepository
import org.akanework.gramophone.extras.importer.YouTubeSearch
import org.akanework.gramophone.extras.podcast.Audiobooks
import org.akanework.gramophone.extras.podcast.Chapters
import org.akanework.gramophone.extras.podcast.Cover
import org.akanework.gramophone.extras.podcast.Episode
import org.akanework.gramophone.extras.podcast.EpisodeSource
import org.akanework.gramophone.extras.podcast.Podcast
import org.akanework.gramophone.extras.podcast.PodcastPlayer
import org.akanework.gramophone.extras.podcast.PodcastRefresher
import org.akanework.gramophone.extras.podcast.PodcastStore
import org.akanework.gramophone.extras.podcast.clock
import org.akanework.gramophone.extras.podcast.lengthText
import org.akanework.gramophone.extras.ui.ChipRow
import org.akanework.gramophone.extras.ui.ProgressLine

/** From this many episodes on, a show can be searched and sorted. */
private const val MANY = 12

/** One show and its episodes, [followed] or only being looked at. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShowScreen(show: Podcast, followed: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { PodcastStore.get(context) }
    val repository = remember { DownloadRepository.get(context) }
    val downloads by store.downloads.collectAsStateWithLifecycle()
    val positions by store.positions.collectAsStateWithLifecycle()
    val jobs by repository.jobs.collectAsStateWithLifecycle()
    val current by PodcastPlayer.current.collectAsStateWithLifecycle()
    val downloader = rememberDownloader()
    val scope = rememberCoroutineScope()
    val snackbars = remember { SnackbarHostState() }
    var refreshing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var wanted by rememberSaveable { mutableStateOf("") }
    var oldestFirst by rememberSaveable { mutableStateOf(false) }
    var onlyOpen by rememberSaveable { mutableStateOf(false) }
    var onlyDownloaded by rememberSaveable { mutableStateOf(false) }
    val local = show.feedUrl == PodcastStore.LOCAL_FEED

    if (removing) RemoveDialog(show, onDismiss = { removing = false }, onRemoved = onBack)

    val shown = remember(show, wanted, oldestFirst, onlyOpen, onlyDownloaded, if (onlyOpen) positions else null, if (onlyDownloaded) downloads else null) {
        show.episodes
            .filter { e ->
                (wanted.isBlank() || e.title.contains(wanted.trim(), ignoreCase = true) || e.description?.contains(wanted.trim(), ignoreCase = true) == true) &&
                    (!onlyOpen || !e.isFinishedAt(positions[e.guid] ?: 0L)) && (!onlyDownloaded || e.guid in downloads)
            }
            .let { if (oldestFirst) it.asReversed() else it }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbars) },
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) } },
                actions = {
                    if (followed && PodcastRefresher.canRefresh(show)) IconButton(
                        onClick = {
                            refreshing = true
                            scope.launch {
                                val done = PodcastRefresher.refresh(context, show)
                                refreshing = false
                                if (!done) snackbars.showSnackbar(context.getString(R.string.podcast_feed_failed))
                            }
                        },
                        enabled = !refreshing,
                    ) {
                        if (refreshing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.podcast_refresh))
                    }
                    if (followed) Menu { entry -> entry(R.string.podcast_remove_show) { removing = true } }
                },
            )
        },
        bottomBar = { EpisodeBar() },
    ) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets), contentPadding = PaddingValues(bottom = 32.dp)) {
            item(key = "head") {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Cover(show.imageUrl, 104.dp, Modifier.size(104.dp), corner = 12.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(show.title, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            val quiet = MaterialTheme.colorScheme.onSurfaceVariant
                            show.author?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            Text(
                                pluralStringResource(R.plurals.podcast_episode_count, show.episodes.size, show.episodes.size),
                                style = MaterialTheme.typography.bodySmall, color = quiet,
                            )
                        }
                    }
                    if (!followed && !local) Button(onClick = { store.subscribe(show) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.podcast_follow))
                    }
                    show.description?.takeIf { it.isNotBlank() }?.let { Folded(it, lines = 3) }
                }
            }
            if (show.episodes.size >= MANY) item(key = "tools") {
                Column(Modifier.padding(top = 12.dp)) {
                    SearchBox(
                        text = wanted, onText = { wanted = it }, hint = stringResource(R.string.podcast_search_episodes),
                        clearable = wanted.isNotEmpty(), onClear = { wanted = "" }, onSearch = {},
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    ChipRow {
                        FilterChip(oldestFirst, { oldestFirst = !oldestFirst }, { Text(stringResource(R.string.podcast_oldest_first)) })
                        FilterChip(onlyOpen, { onlyOpen = !onlyOpen }, { Text(stringResource(R.string.podcast_only_open)) })
                        if (!local) FilterChip(onlyDownloaded, { onlyDownloaded = !onlyDownloaded }, { Text(stringResource(R.string.podcast_downloaded)) })
                    }
                }
            }
            if (shown.isEmpty()) item(key = "none") {
                Box(Modifier.padding(horizontal = 16.dp)) { Notice(stringResource(R.string.podcast_no_episodes)) }
            }
            items(shown, key = { it.guid }) { episode ->
                val job = jobs.of(episode)
                val downloaded = episode.guid in downloads
                val position = positions[episode.guid] ?: 0L
                EpisodeRow(
                    episode = episode,
                    positionMs = position,
                    current = current == episode.guid,
                    onPlay = { startMs -> PodcastPlayer.play(context, show, episode, startMs) },
                    download = {
                        if (!local) DownloadButton(
                            job, downloaded,
                            onDownload = { downloader.start(show, listOf(episode)) },
                            onCancel = { job?.let { repository.cancel(it.id) } },
                            onDelete = { scope.launch { store.deleteDownloads(listOf(episode)) } },
                        )
                    },
                    menu = {
                        val video = episode.source == EpisodeSource.YOUTUBE
                        if (video || position > 0 || (followed && !local)) Menu { entry ->
                            if (video) {
                                entry(R.string.episode_stats) { YouTubePageActivity.open(context, episode, book = false) }
                                entry(R.string.books_open_youtube) { openYouTube(context, episode.audioUrl) }
                            }
                            if (position > 0) entry(R.string.episode_restart) { PodcastPlayer.play(context, show, episode, 0) }
                            if (video && followed) entry(R.string.podcast_move_to_books) {
                                store.moveToBooks(show, episode)
                                scope.launch {
                                    val answer = snackbars.showSnackbar(context.getString(R.string.podcast_moved_to_books, episode.title), context.getString(R.string.podcast_moved_open))
                                    if (answer == SnackbarResult.ActionPerformed) AudiobooksActivity.open(context, Audiobooks.FEED_PREFIX + episode.videoId)
                                }
                            }
                            if (video && followed && downloaded) entry(R.string.podcast_move_to_songs) {
                                repository.moveEpisodeToSongs(show, episode)
                                scope.launch { snackbars.showSnackbar(context.getString(R.string.podcast_move_to_songs_started, episode.title)) }
                            }
                            if (followed && !local) entry(R.string.podcast_remove_episode) {
                                scope.launch {
                                    store.deleteDownloads(listOf(episode))
                                    store.removeEpisode(show.feedUrl, episode.guid)
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

/** Three dots and what is behind them. */
@Composable
private fun Menu(entries: @Composable (entry: @Composable (text: Int, action: () -> Unit) -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.episode_more)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            entries { text, action -> DropdownMenuItem(text = { Text(stringResource(text)) }, onClick = { open = false; action() }) }
        }
    }
}

@Composable
private fun EpisodeRow(
    episode: Episode,
    positionMs: Long,
    current: Boolean,
    onPlay: (startMs: Long?) -> Unit,
    download: @Composable () -> Unit,
    menu: @Composable () -> Unit,
) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val lengthMs = episode.durationSeconds * 1000L
    val finished = episode.isFinishedAt(positionMs)
    val heard = if (lengthMs > 0 && positionMs > 0 && !finished) positionMs.toFloat() / lengthMs else 0f
    val video = episode.source == EpisodeSource.YOUTUBE && episode.imageUrl != null
    val chapters = remember(episode) { Chapters.of(episode) }
    var chaptersOpen by rememberSaveable(episode.guid) { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().clickable { onPlay(null) }.padding(start = 16.dp, end = 4.dp, top = 12.dp)) {
        Row(Modifier.padding(end = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (video) VideoCover(episode.imageUrl, label = lengthMs.takeIf { it > 0 }?.let(::clock), heard = heard, modifier = Modifier.width(128.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    episode.title, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis,
                    color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    listOfNotNull(
                        episode.publishedAt.takeIf { it > 0 }?.let(::age),
                        when {
                            finished -> stringResource(R.string.books_finished)
                            heard > 0f -> stringResource(R.string.episode_left, lengthText(lengthMs - positionMs))
                            lengthMs > 0 && !video -> lengthText(lengthMs)
                            else -> null
                        },
                        YouTubeSearch.formatViews(episode.views),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = quiet, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (heard > 0f && !video) ProgressLine(heard, Modifier.padding(vertical = 3.dp), height = 3.dp)
                // Some hosts put the title in the notes as well; that adds nothing.
                if (!video) episode.description?.takeIf { it.isNotBlank() && it.trim() != episode.title.trim() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = quiet, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = { onPlay(null) }, contentPadding = PaddingValues(start = 12.dp, end = 16.dp), modifier = Modifier.height(36.dp)) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(if (heard > 0f) R.string.podcast_resume else R.string.podcast_play))
            }
            if (chapters.isNotEmpty()) TextButton(onClick = { chaptersOpen = !chaptersOpen }, modifier = Modifier.padding(start = 4.dp)) {
                Text(pluralStringResource(R.plurals.podcast_chapter_count, chapters.size, chapters.size))
            }
            Spacer(Modifier.weight(1f))
            download()
            menu()
        }
        if (chaptersOpen) Column(Modifier.padding(end = 12.dp, bottom = 8.dp)) {
            val at = chapters.lastOrNull { it.startMs <= positionMs }?.takeIf { positionMs > 0 }
            chapters.forEachIndexed { i, chapter ->
                PartRow(i + 1, chapter.title, clock(chapter.startMs), current = chapter == at) { onPlay(chapter.startMs) }
            }
        }
        HorizontalDivider(Modifier.padding(end = 12.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    }
}
