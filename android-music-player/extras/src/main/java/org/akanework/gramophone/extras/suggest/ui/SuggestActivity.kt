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

package org.akanework.gramophone.extras.suggest.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.history.HistoryEntry
import org.akanework.gramophone.extras.importer.CatalogParser
import org.akanework.gramophone.extras.importer.CatalogTrack
import org.akanework.gramophone.extras.importer.DownloadRepository
import org.akanework.gramophone.extras.importer.JobStage
import org.akanework.gramophone.extras.importer.YouTubeSearch
import org.akanework.gramophone.extras.player.YouTubeStream
import org.akanework.gramophone.extras.player.ui.MiniPlayer
import org.akanework.gramophone.extras.player.ui.NowPlaying
import org.akanework.gramophone.extras.player.ui.rememberNowPlaying
import org.akanework.gramophone.extras.podcast.Cover
import org.akanework.gramophone.extras.suggest.Owned
import org.akanework.gramophone.extras.suggest.Suggestions
import org.akanework.gramophone.extras.ui.ExtrasTheme

/** Song menu › Similar songs: the album, the artist's biggest songs, and a radio. */
class SuggestActivity : ComponentActivity() {

    private val model: SuggestModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val seed = HistoryEntry(
            mediaId = intent.getStringExtra(ID).orEmpty(),
            uri = "",
            title = intent.getStringExtra(TITLE).orEmpty(),
            artist = intent.getStringExtra(ARTIST),
            album = null, artworkUri = null,
            durationMs = intent.getLongExtra(DURATION, 0L),
            playCount = 0, lastPlayedAt = 0L,
        )
        model.start(seed)
        setContent { ExtrasTheme { SuggestScreen(seed.title, model) } }
    }

    companion object {
        private const val ID = "id"
        private const val TITLE = "title"
        private const val ARTIST = "artist"
        private const val DURATION = "duration"

        /** Called from the song menu, so plain types only. */
        @JvmStatic
        fun open(context: Context, mediaId: String, title: CharSequence?, artist: CharSequence?, durationMs: Long?) {
            context.startActivity(
                Intent(context, SuggestActivity::class.java)
                    .putExtra(ID, mediaId)
                    .putExtra(TITLE, title?.toString().orEmpty())
                    .putExtra(ARTIST, artist?.toString())
                    .putExtra(DURATION, durationMs ?: 0L),
            )
        }
    }
}

/** Keeps what was found across a rotation. */
class SuggestModel(app: Application) : AndroidViewModel(app) {

    sealed interface State {
        data object Looking : State
        data object Unknown : State
        data object Offline : State
        data class Ready(
            val found: Suggestions.Found,
            /** The artist's full list once asked for. */
            val allPopular: List<CatalogTrack>? = null,
            val loadingPopular: Boolean = false,
        ) : State
    }

    private val _state = MutableStateFlow<State>(State.Looking)
    val state: StateFlow<State> = _state.asStateFlow()

    private var seed: HistoryEntry? = null
    private var job: Job? = null

    fun start(seed: HistoryEntry) {
        if (this.seed == null) { this.seed = seed; look() }
    }

    fun look() {
        val song = seed ?: return
        job?.cancel()
        _state.value = State.Looking
        job = viewModelScope.launch {
            _state.value = try {
                State.Ready(Suggestions.around(getApplication(), song))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Suggestions.Unknown) {
                State.Unknown
            } catch (e: Exception) {
                Log.w("SuggestModel", "no suggestions", e)
                State.Offline
            }
        }
    }

    fun showAllPopular() {
        val now = _state.value as? State.Ready ?: return
        val list = now.found.popularListId ?: return
        if (now.loadingPopular) return
        _state.value = now.copy(loadingPopular = true)
        viewModelScope.launch {
            val all = runCatching { Suggestions.allPopular(list) }.getOrNull()?.takeIf { it.isNotEmpty() }
            _state.value = now.copy(allPopular = all, loadingPopular = false)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SuggestScreen(title: String, model: SuggestModel) {
    val context = LocalContext.current
    val state by model.state.collectAsStateWithLifecycle()
    val jobs by remember { DownloadRepository.get(context) }.jobs.collectAsStateWithLifecycle()
    val stages = remember(jobs) { jobs.associate { it.url to it.stage } }
    // A song that has just been downloaded plays from the phone from then on.
    val finished = jobs.count { it.stage is JobStage.Done }
    val library by produceState<Owned<HistoryEntry>?>(null, finished) { value = Suggestions.library(context) }
    val now = rememberNowPlaying()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.suggest_title))
                        Text(
                            title, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { (context as? Activity)?.finish() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
            )
        },
        bottomBar = {
            MiniPlayer(now) {
                val item = now.item
                val videoId = item?.mediaId?.let(YouTubeStream::videoId)
                if (item != null && videoId != null) {
                    DownloadButton(stages[CatalogTrack.url(videoId)]) {
                        Suggestions.download(context, videoId, item.mediaMetadata.title?.toString().orEmpty(), item.mediaMetadata.artist?.toString())
                    }
                }
            }
        },
    ) { insets ->
        when (val s = state) {
            SuggestModel.State.Looking -> Message(insets, stringResource(R.string.suggest_looking), busy = true)
            SuggestModel.State.Unknown -> Message(insets, stringResource(R.string.suggest_unknown))
            SuggestModel.State.Offline -> Message(insets, stringResource(R.string.suggest_no_connection), onRetry = model::look)
            is SuggestModel.State.Ready -> {
                val row = RowContext(context, library, stages, now)
                var allOfAlbum by rememberSaveable { mutableStateOf(false) }
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(insets),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    if (s.found.similar.isNotEmpty()) {
                        item(key = "radio") {
                            Button(
                                onClick = { Suggestions.play(context, s.found.similar, 0, library) },
                                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                                Text(stringResource(R.string.suggest_radio), Modifier.padding(start = ButtonDefaults.IconSpacing))
                            }
                        }
                    }
                    val album = s.found.album
                    fun albumSection() = section(
                        key = "album",
                        title = { stringResource(R.string.suggest_album, s.found.song.album?.name.orEmpty()) },
                        tracks = if (allOfAlbum) album else album.take(SHORT),
                        row = row,
                        more = if (allOfAlbum || album.size <= SHORT) null else ({ allOfAlbum = true }),
                    )
                    // A single has nothing but remixes on it; those can wait.
                    val single = album.size < 4
                    if (!single) albumSection()
                    val popular = s.allPopular ?: s.found.popular
                    section(
                        key = "popular",
                        title = { stringResource(R.string.suggest_popular, s.found.song.artists.firstOrNull()?.name.orEmpty()) },
                        tracks = popular,
                        row = row,
                        more = if (s.allPopular != null || s.found.popularListId == null) null else model::showAllPopular,
                        loadingMore = s.loadingPopular,
                    )
                    if (single) albumSection()
                    section(
                        key = "similar",
                        title = { stringResource(R.string.suggest_similar) },
                        tracks = s.found.similar,
                        row = row,
                    )
                    if (s.found.incomplete) item(key = "incomplete") {
                        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp)) {
                            Text(
                                stringResource(R.string.suggest_incomplete),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = model::look, contentPadding = PaddingValues(0.dp)) {
                                Text(stringResource(R.string.suggest_retry))
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val SHORT = 5

/** What every row needs to know besides its own song. */
private class RowContext(
    val context: Context,
    val library: Owned<HistoryEntry>?,
    val stages: Map<String, JobStage>,
    val now: NowPlaying,
)

private fun LazyListScope.section(
    key: String,
    title: @Composable () -> String,
    tracks: List<CatalogTrack>,
    row: RowContext,
    more: (() -> Unit)? = null,
    loadingMore: Boolean = false,
) {
    if (tracks.isEmpty()) return
    item(key = "$key-title") {
        Text(
            title(),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp),
        )
    }
    itemsIndexed(tracks, key = { _, t -> "$key-${t.videoId}" }) { i, track ->
        val own = remember(row.library, track) { row.library?.find(track) }
        val current = row.now.item?.mediaId.let { it != null && (YouTubeStream.videoId(it) == track.videoId || it == own?.mediaId) }
        TrackRow(
            track = track,
            owned = own != null,
            stage = row.stages[track.url],
            current = current,
            loading = current && row.now.loading,
            onPlay = { Suggestions.play(row.context, tracks, i, row.library) },
            onDownload = { Suggestions.download(row.context, track.videoId, track.title, track.artistText) },
        )
    }
    if (more != null) {
        item(key = "$key-more") {
            TextButton(onClick = more, enabled = !loadingMore, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text(stringResource(if (loadingMore) R.string.suggest_loading_more else R.string.suggest_more))
            }
        }
    }
}

@Composable
private fun TrackRow(
    track: CatalogTrack,
    owned: Boolean,
    stage: JobStage?,
    current: Boolean,
    loading: Boolean,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onPlay).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Cover(
                url = CatalogParser.coverAt(track.coverUrl, 226), size = 48.dp, modifier = Modifier.size(48.dp),
                corner = 6.dp, placeholder = Icons.Default.MusicNote,
            )
            if (loading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
        }
        Column(Modifier.weight(1f)) {
            Text(
                track.title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val failed = (stage as? JobStage.Failed)?.message
            Text(
                failed ?: listOfNotNull(
                    track.artistText.ifBlank { null },
                    track.plays?.let { stringResource(R.string.suggest_plays, YouTubeSearch.shortCount(it)) },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = if (failed != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (failed != null) 2 else 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (owned) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.CheckCircle, contentDescription = stringResource(R.string.ytdlp_in_library), tint = MaterialTheme.colorScheme.primary)
            }
        } else {
            DownloadButton(stage, onDownload)
        }
    }
}

@Composable
private fun DownloadButton(stage: JobStage?, onDownload: () -> Unit) {
    when {
        stage is JobStage.Done -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.CheckCircle, contentDescription = stringResource(R.string.ytdlp_in_library), tint = MaterialTheme.colorScheme.primary)
        }
        stage != null && !stage.isTerminal -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            val progress = (stage as? JobStage.Downloading)?.progress?.takeIf { it > 0f }
            if (progress != null) {
                CircularProgressIndicator(progress = { (progress / 100f).coerceIn(0f, 1f) }, modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
            } else {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
            }
        }
        else -> IconButton(onClick = onDownload) {
            Icon(Icons.Default.Download, contentDescription = stringResource(R.string.suggest_download))
        }
    }
}

@Composable
private fun Message(insets: PaddingValues, text: String, busy: Boolean = false, onRetry: (() -> Unit)? = null) {
    Column(
        modifier = Modifier.fillMaxSize().padding(insets).padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (busy) CircularProgressIndicator()
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (onRetry != null) Button(onClick = onRetry) { Text(stringResource(R.string.suggest_retry)) }
    }
}
