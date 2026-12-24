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

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.importer.DownloadRepository
import org.akanework.gramophone.extras.importer.YouTubeSearch
import org.akanework.gramophone.extras.player.SessionBridge
import org.akanework.gramophone.extras.podcast.Audiobooks
import org.akanework.gramophone.extras.podcast.Podcast
import org.akanework.gramophone.extras.podcast.PodcastPlayer
import org.akanework.gramophone.extras.podcast.PodcastStore
import org.akanework.gramophone.extras.podcast.clock
import org.akanework.gramophone.extras.podcast.lengthText
import org.akanework.gramophone.extras.ui.ProgressLine

/** One audiobook: how far along it is, its parts or chapters, and everything that can be done with it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookScreen(book: Podcast, onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { PodcastStore.get(context) }
    val repository = remember { DownloadRepository.get(context) }
    val positions by store.positions.collectAsStateWithLifecycle()
    val playedAt by store.playedAt.collectAsStateWithLifecycle()
    val downloads by store.downloads.collectAsStateWithLifecycle()
    val jobs by repository.jobs.collectAsStateWithLifecycle()
    val now by PodcastPlayer.now.collectAsStateWithLifecycle()
    val downloader = rememberDownloader()
    val scope = rememberCoroutineScope()
    var removing by remember { mutableStateOf(false) }
    val place = remember(book, positions, playedAt) { Audiobooks.place(book, positions, playedAt) }
    val playing = now?.takeIf { it.show.feedUrl == book.feedUrl }

    if (removing) RemoveDialog(book, onDismiss = { removing = false }, onRemoved = onBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) } },
                actions = { BookMenu(book, place, hasDownloads = book.episodes.any { it.guid in downloads }, onRemove = { removing = true }) },
            )
        },
        bottomBar = { EpisodeBar() },
    ) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp)) {
            item(key = "head") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    VideoCover(book.imageUrl, label = null, corner = 12.dp, modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp))
                    Text(book.title, style = MaterialTheme.typography.titleLarge)
                    val facts = listOfNotNull(
                        book.author,
                        pluralStringResource(R.plurals.books_part_count, book.episodes.size, book.episodes.size).takeIf { book.episodes.size > 1 },
                        place.totalMs.takeIf { it > 0 }?.let(::lengthText),
                        YouTubeSearch.formatViews(book.episodes.singleOrNull()?.views),
                    )
                    Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (place.started && place.totalMs > 0) {
                        ProgressLine(place.fraction, Modifier.padding(top = 6.dp))
                        Text(
                            if (place.finished) stringResource(R.string.books_finished)
                            else stringResource(R.string.books_heard, lengthText(place.heardMs), lengthText(place.leftMs)),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item(key = "actions") {
                Row(Modifier.padding(top = 14.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PlayButton(book, place, playing != null, Modifier.weight(1f))
                    val missing = book.episodes.filter { it.guid !in downloads }
                    val running = missing.filter { jobs.of(it) != null }
                    FilledTonalButton(
                        onClick = { downloader.start(book, missing - running.toSet()) },
                        enabled = missing.size > running.size,
                        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            if (missing.isEmpty()) Icons.Default.DownloadDone else Icons.Default.Download,
                            contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize),
                        )
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(
                            when {
                                missing.isEmpty() -> stringResource(R.string.podcast_downloaded)
                                running.isNotEmpty() -> stringResource(R.string.books_downloading, book.episodes.size - missing.size, book.episodes.size)
                                missing.size < book.episodes.size || book.episodes.size == 1 -> stringResource(R.string.podcast_download)
                                else -> stringResource(R.string.books_download_all)
                            },
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            val only = book.episodes.singleOrNull()
            if (only == null) {
                itemsIndexed(book.episodes, key = { _, part -> part.guid }) { i, part ->
                    val at = positions[part.guid] ?: 0L
                    val whole = part.durationSeconds * 1000L
                    val finished = part.isFinishedAt(at)
                    val job = jobs.of(part)
                    PartRow(
                        number = i + 1,
                        title = part.title,
                        detail = when {
                            whole == 0L -> ""
                            at > 0 && !finished -> stringResource(R.string.episode_left, lengthText(whole - at))
                            else -> clock(whole)
                        },
                        current = playing?.episode?.guid == part.guid,
                        finished = finished,
                        fraction = if (whole > 0) at.toFloat() / whole else 0f,
                        trailing = {
                            DownloadButton(
                                job = job,
                                downloaded = part.guid in downloads,
                                onDownload = { downloader.start(book, listOf(part)) },
                                onCancel = { job?.let { repository.cancel(it.id) } },
                                onDelete = { scope.launch { store.deleteDownloads(listOf(part)) } },
                            )
                        },
                    ) { PodcastPlayer.play(context, book, part) }
                }
            } else if (only.chapters.isNotEmpty()) {
                val at = positions[only.guid] ?: 0L
                val here = if (at > 0 || playing != null) only.chapters.indexOfLast { it.startMs <= at } else -1
                item(key = "chapters") {
                    Text(
                        pluralStringResource(R.plurals.podcast_chapter_count, only.chapters.size, only.chapters.size),
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                    )
                }
                itemsIndexed(only.chapters, key = { i, _ -> "chapter-$i" }) { i, chapter ->
                    PartRow(i + 1, chapter.title, clock(chapter.startMs), current = i == here, finished = i < here) {
                        PodcastPlayer.play(context, book, only, chapter.startMs)
                    }
                }
            }
            book.description?.takeIf { it.isNotBlank() }?.let { description ->
                item(key = "description") {
                    Column(Modifier.padding(top = 20.dp)) {
                        Text(stringResource(R.string.youtube_description), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 4.dp))
                        Folded(description, lines = 5)
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayButton(book: Podcast, place: Audiobooks.Place, loaded: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val playing by PodcastPlayer.isPlaying.collectAsStateWithLifecycle()
    val loading by PodcastPlayer.isLoading.collectAsStateWithLifecycle()
    Button(
        onClick = {
            when {
                loaded -> SessionBridge.togglePlayPause()
                place.finished -> PodcastPlayer.startOver(context, book)
                else -> book.episodes.getOrNull(place.index)?.let { PodcastPlayer.play(context, book, it) }
            }
        },
        enabled = book.episodes.isNotEmpty(),
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        modifier = modifier,
    ) {
        val icon = Modifier.size(ButtonDefaults.IconSize)
        when {
            loaded && loading -> CircularProgressIndicator(icon, strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            loaded && playing -> Icon(Icons.Default.Pause, contentDescription = null, modifier = icon)
            else -> Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = icon)
        }
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(
            stringResource(
                when {
                    loaded && playing -> R.string.player_pause
                    place.finished -> R.string.books_again
                    place.started || loaded -> R.string.books_continue
                    else -> R.string.youtube_listen
                },
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun BookMenu(book: Podcast, place: Audiobooks.Place, hasDownloads: Boolean, onRemove: () -> Unit) {
    val context = LocalContext.current
    val store = remember { PodcastStore.get(context) }
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    val source = remember(book) { Audiobooks.source(book) }

    @Composable
    fun entry(text: Int, action: () -> Unit) = DropdownMenuItem(text = { Text(stringResource(text)) }, onClick = { open = false; action() })

    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.episode_more)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            entry(R.string.episode_stats) { YouTubePageActivity.open(context, source, book = true) }
            entry(R.string.books_open_youtube) { openYouTube(context, source.url) }
            if (place.started) entry(R.string.episode_restart) { PodcastPlayer.startOver(context, book) }
            if (hasDownloads) entry(if (book.episodes.size > 1) R.string.books_delete_downloads else R.string.podcast_delete_download) {
                scope.launch { store.deleteDownloads(book.episodes) }
            }
            entry(R.string.books_move_to_podcasts) { store.moveToPodcasts(book) }
            entry(R.string.books_remove) { onRemove() }
        }
    }
}

/** Asks before a show or a book goes, and says what goes with it. */
@Composable
internal fun RemoveDialog(show: Podcast, onDismiss: () -> Unit, onRemoved: () -> Unit) {
    val context = LocalContext.current
    val store = remember { PodcastStore.get(context) }
    val scope = rememberCoroutineScope()
    // File sizes are disk reads: off the main thread.
    val bytes by produceState(0L, show.feedUrl) {
        value = withContext(Dispatchers.IO) { show.episodes.sumOf { store.downloadedFile(it.guid)?.length() ?: 0L } }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.podcast_remove_show_title, show.title)) },
        text = {
            val size = Formatter.formatShortFileSize(context, bytes)
            Text(
                when {
                    show.isBook && bytes > 0 -> stringResource(R.string.books_remove_body, size)
                    show.isBook -> stringResource(R.string.books_remove_body_none)
                    bytes > 0 -> stringResource(R.string.podcast_remove_show_body, size)
                    else -> stringResource(R.string.podcast_remove_show_body_none)
                },
            )
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch {
                    store.deleteDownloads(show.episodes)
                    store.unsubscribe(show.feedUrl)
                    onDismiss()
                    onRemoved()
                }
            }) { Text(stringResource(R.string.podcast_remove)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}
