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

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.importer.AudioFormat
import org.akanework.gramophone.extras.importer.DownloadJob
import org.akanework.gramophone.extras.importer.DownloadRepository
import org.akanework.gramophone.extras.importer.DownloadService
import org.akanework.gramophone.extras.importer.JobKind
import org.akanework.gramophone.extras.importer.JobStage
import org.akanework.gramophone.extras.podcast.Episode
import org.akanework.gramophone.extras.podcast.EpisodeSource
import org.akanework.gramophone.extras.podcast.Podcast
import org.akanework.gramophone.extras.podcast.PodcastStore
import org.akanework.gramophone.extras.ui.ProgressRing

/** The download of this episode that is waiting or running, if there is one. */
internal fun List<DownloadJob>.of(episode: Episode): DownloadJob? = firstOrNull {
    !it.stage.isTerminal &&
        ((it.kind == JobKind.PODCAST && it.episodeGuid == episode.guid) || (it.asPodcast && it.url == episode.audioUrl))
}

/** Queues episodes or parts. What is only being looked at is saved first, or there would be nowhere to put them. */
private fun download(context: Context, show: Podcast, episodes: List<Episode>) {
    val repository = DownloadRepository.get(context)
    val store = PodcastStore.get(context)
    val isNew = store.podcast(show.feedUrl) == null
    if (isNew && (show.isBook || episodes.any { it.source == EpisodeSource.RSS })) store.subscribe(show)
    for (episode in episodes) {
        if (episode.source == EpisodeSource.YOUTUBE) {
            repository.enqueue(episode.audioUrl, AudioFormat.M4A, asPodcast = true, title = episode.title, artist = show.title)
        } else {
            repository.enqueueEpisode(show, episode)
        }
    }
    DownloadService.ensureRunning(context)
}

/** Starts downloads. Big ones say how big first: a long book is quickly a gigabyte, and phones are full. */
internal class Downloader(private val context: Context) {

    var asking by mutableStateOf<Request?>(null)
        private set

    class Request(val show: Podcast, val episodes: List<Episode>) {
        val bytes: Long get() = episodes.sumOf { it.durationSeconds * BYTES_PER_SECOND }
    }

    fun start(show: Podcast, episodes: List<Episode>) {
        if (episodes.isEmpty()) return
        val request = Request(show, episodes)
        if (request.bytes < ASK_FROM_BYTES) download(context, show, episodes) else asking = request
    }

    fun answer(yes: Boolean) {
        val request = asking ?: return
        asking = null
        if (yes) download(context, request.show, request.episodes)
    }

    private companion object {
        /** YouTube's sound is 129 kbit/s, and most feeds send 128. */
        const val BYTES_PER_SECOND = 16_200L
        const val ASK_FROM_BYTES = 150_000_000L
    }
}

@Composable
internal fun rememberDownloader(): Downloader {
    val context = LocalContext.current
    val downloader = remember(context) { Downloader(context) }
    downloader.asking?.let { request ->
        val free by produceState<Long?>(null) {
            value = withContext(Dispatchers.IO) { (context.getExternalFilesDir(null) ?: context.filesDir).usableSpace }
        }
        val fits = free?.let { it > request.bytes } ?: true
        AlertDialog(
            onDismissRequest = { downloader.answer(false) },
            title = { Text(stringResource(R.string.episode_download_title)) },
            text = {
                val size = Formatter.formatShortFileSize(context, request.bytes)
                val room = free?.let { Formatter.formatShortFileSize(context, it) }
                Text(
                    pluralStringResource(R.plurals.episode_download_size, request.episodes.size, request.episodes.size, size) +
                        when {
                            room == null -> ""
                            fits -> " " + stringResource(R.string.episode_download_room, room)
                            else -> " " + stringResource(R.string.episode_download_no_room, room)
                        },
                )
            },
            confirmButton = { TextButton(onClick = { downloader.answer(true) }, enabled = fits) { Text(stringResource(R.string.podcast_download)) } },
            dismissButton = { TextButton(onClick = { downloader.answer(false) }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
    return downloader
}

/** Download, stop downloading, delete: whatever can come next for an episode. */
@Composable
internal fun DownloadButton(job: DownloadJob?, downloaded: Boolean, onDownload: () -> Unit, onCancel: () -> Unit, onDelete: () -> Unit) {
    when {
        job != null -> IconButton(onClick = onCancel) {
            val percent = (job.stage as? JobStage.Downloading)?.progress?.takeIf { it > 0f }
            Box(contentAlignment = Alignment.Center) {
                ProgressRing(percent?.div(100f), 28.dp)
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.ytdlp_cancel), modifier = Modifier.size(14.dp))
            }
        }
        downloaded -> Box {
            // One tap more than the others: this one cannot be taken back.
            var menu by remember { mutableStateOf(false) }
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Default.DownloadDone, contentDescription = stringResource(R.string.podcast_downloaded), tint = MaterialTheme.colorScheme.primary)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.podcast_delete_download)) }, onClick = { menu = false; onDelete() })
            }
        }
        else -> IconButton(onClick = onDownload) {
            Icon(Icons.Default.Download, contentDescription = stringResource(R.string.podcast_download))
        }
    }
}
