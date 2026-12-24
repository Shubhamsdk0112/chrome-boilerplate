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

package org.akanework.gramophone.extras.library.ui

import android.Manifest
import android.app.Activity
import android.app.Application
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.format.DateUtils
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.importer.AudioFormat
import org.akanework.gramophone.extras.importer.CatalogParser
import org.akanework.gramophone.extras.importer.DownloadRepository
import org.akanework.gramophone.extras.importer.DownloadService
import org.akanework.gramophone.extras.importer.JobStage
import org.akanework.gramophone.extras.importer.UpgradeOf
import org.akanework.gramophone.extras.library.AudioReport
import org.akanework.gramophone.extras.library.AudioReports
import org.akanework.gramophone.extras.library.LibraryUpgrade
import org.akanework.gramophone.extras.library.UpgradePlan
import org.akanework.gramophone.extras.player.YouTubeStream
import org.akanework.gramophone.extras.player.ui.MiniPlayer
import org.akanework.gramophone.extras.player.ui.rememberNowPlaying
import org.akanework.gramophone.extras.podcast.Cover
import org.akanework.gramophone.extras.suggest.Suggestions
import org.akanework.gramophone.extras.ui.ExtrasTheme

/** Library tools › Upgrade my library: better copies of weak songs, one tick at a time. */
class UpgradeActivity : ComponentActivity() {

    private val model: UpgradeModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { ExtrasTheme { UpgradeScreen(model) } }
    }
}

/** Keeps a look through the library, and what was ticked, across a rotation. */
class UpgradeModel(app: Application) : AndroidViewModel(app) {

    sealed interface State {
        data object Idle : State
        /** What nobody has listened to yet cannot be judged, so that comes first. Takes minutes once, for a new library. */
        data class Listening(val done: Int, val total: Int) : State
        data class Looking(val done: Int, val total: Int) : State
        /** [everything] is false when the user did not want to wait for the last songs. */
        data class Review(val found: LibraryUpgrade.Found, val everything: Boolean) : State
        data object Offline : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Nothing is ticked to begin with: a swap happens because the user picked that song. */
    private val _ticked = MutableStateFlow<Set<Long>>(emptySet())
    val ticked: StateFlow<Set<Long>> = _ticked.asStateFlow()

    private var listening: Job? = null

    fun look() {
        if (_state.value is State.Listening || _state.value is State.Looking) return
        _state.value = State.Listening(0, 0)
        _ticked.value = emptySet()
        viewModelScope.launch {
            AudioReports.finishNow()
            val waiting = launch {
                AudioReports.progress.first { _state.value = State.Listening(it.measured, it.total); it.done }
            }
            listening = waiting
            waiting.join()
            val everything = AudioReports.progress.value.done
            _state.value = State.Looking(0, 0)
            _state.value = try {
                val found = LibraryUpgrade.find(getApplication()) { done, total -> _state.value = State.Looking(done, total) }
                State.Review(found, everything)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("UpgradeModel", "could not look for better versions", e)
                State.Offline
            }
        }
    }

    /** Looks through the songs that are ready. */
    fun dontWait() { listening?.cancel() }

    fun toggle(id: Long) = _ticked.update { if (id in it) it - id else it + id }
    fun tick(ids: Collection<Long>) { _ticked.value = ids.toSet() }

    /** Queues the ticked songs. Each is checked again after its download, and left alone when the new copy is not better. */
    fun start(offers: List<LibraryUpgrade.Offer>) {
        val repository = DownloadRepository.get(getApplication())
        offers.forEach { o ->
            repository.enqueue(
                url = o.track.url,
                // The sound goes into the song's own file, so it has to be of the same kind.
                format = if (o.song.path.endsWith(".mp3", ignoreCase = true)) AudioFormat.MP3 else AudioFormat.M4A,
                title = o.song.title, artist = o.song.artist, exactVideo = true,
                upgrade = UpgradeOf(o.song.id, o.reason, o.track.durationSec),
            )
        }
        DownloadService.ensureRunning(getApplication(), changing = offers.map { it.song.uri })
        _ticked.value = emptySet()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UpgradeScreen(model: UpgradeModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbars = remember { SnackbarHostState() }
    val state by model.state.collectAsStateWithLifecycle()
    val ticked by model.ticked.collectAsStateWithLifecycle()
    val measuring by AudioReports.progress.collectAsStateWithLifecycle()
    val jobs by remember { DownloadRepository.get(context) }.jobs.collectAsStateWithLifecycle()
    val stages = remember(jobs) { jobs.mapNotNull { j -> j.upgrade?.let { it.songId to j.stage } }.toMap() }
    val finished = stages.values.count { it.isTerminal }
    val now = rememberNowPlaying()

    val overview by produceState<LibraryUpgrade.Overview?>(null, measuring, finished) { value = LibraryUpgrade.overview(context) }
    var undone by remember { mutableStateOf(0) }
    val past by produceState<List<LibraryUpgrade.Past>>(emptyList(), finished, undone) { value = LibraryUpgrade.past(context) }

    // Android asks once, in its own dialog, before an app may change songs.
    var afterwards by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun answered(allowed: Boolean) {
        if (allowed) afterwards?.invoke()
        else scope.launch { snackbars.showSnackbar(context.getString(R.string.upgrade_denied)) }
        afterwards = null
    }
    val writeRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        answered(it.resultCode == Activity.RESULT_OK)
    }
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { answered(it) }
    fun withAccess(songs: List<Uri>, then: () -> Unit) {
        afterwards = then
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val request = MediaStore.createWriteRequest(context.contentResolver, songs)
            writeRequest.launch(IntentSenderRequest.Builder(request.intentSender).build())
        } else {
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }
    fun putBack(song: LibraryUpgrade.Past) = withAccess(listOf(song.uri)) {
        scope.launch {
            val done = LibraryUpgrade.undo(context, song)
            undone++ // the list first: the message stays for some seconds
            snackbars.showSnackbar(context.getString(if (done) R.string.upgrade_restored else R.string.upgrade_restore_failed, song.title))
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbars) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.upgrade_title)) },
                navigationIcon = {
                    IconButton(onClick = { (context as? Activity)?.finish() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
            )
        },
        bottomBar = { if (now.item?.mediaId?.let(YouTubeStream::videoId) != null) MiniPlayer(now) },
    ) { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(insets),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "intro") { Muted(stringResource(R.string.upgrade_intro)) }
            overview?.let { item(key = "overview") { Quality(it, measuring) } }

            // A song cut off half-way comes first: it does not play until its old sound is back.
            items(past.filter { it.interrupted }, key = { "broken-${it.songId}" }) { p ->
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.errorContainer) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.upgrade_interrupted, p.title), color = MaterialTheme.colorScheme.onErrorContainer)
                        Button(onClick = { putBack(p) }) { Text(stringResource(R.string.upgrade_put_back)) }
                    }
                }
            }

            when (val s = state) {
                // Together with the card above it, which would push it away from under a finger otherwise.
                UpgradeModel.State.Idle -> overview?.let {
                    item(key = "look") { Button(onClick = model::look, enabled = it.total > 0) { Text(stringResource(R.string.upgrade_look)) } }
                }
                is UpgradeModel.State.Listening -> item(key = "listening") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.upgrade_listening), style = MaterialTheme.typography.bodyMedium)
                        if (s.total > 0) LinearProgressIndicator(progress = { s.done.toFloat() / s.total }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (s.done > 0) TextButton(onClick = model::dontWait) { Text(stringResource(R.string.upgrade_dont_wait)) }
                    }
                }
                is UpgradeModel.State.Looking -> item(key = "looking") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.upgrade_looking, s.done, s.total), style = MaterialTheme.typography.bodyMedium)
                        if (s.total > 0) LinearProgressIndicator(progress = { s.done.toFloat() / s.total }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                UpgradeModel.State.Offline -> item(key = "offline") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.suggest_no_connection), color = MaterialTheme.colorScheme.error)
                        Button(onClick = model::look) { Text(stringResource(R.string.suggest_retry)) }
                    }
                }
                is UpgradeModel.State.Review -> {
                    val offers = s.found.offers
                    val upgraded = past.map { it.songId }.toSet()
                    // Cancelled, or put back since: as good as never started.
                    fun stageOf(o: LibraryUpgrade.Offer) = stages[o.song.id]
                        ?.takeIf { it !is JobStage.Cancelled && (it !is JobStage.Done || o.song.id in upgraded) }
                    val open = offers.filter { o -> stageOf(o).let { it == null || it is JobStage.Failed } }
                    val chosen = open.filter { it.song.id in ticked }
                    item(key = "summary") {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                if (offers.isEmpty()) stringResource(if (s.everything) R.string.upgrade_none else R.string.upgrade_none_yet)
                                else pluralStringResource(R.plurals.upgrade_found, offers.size, offers.size),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            val left = listOfNotNull(
                                s.found.noMatch.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.upgrade_no_match, it, it) },
                                s.found.otherFormat.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.upgrade_other_format, it, it) },
                            )
                            if (left.isNotEmpty()) Muted(left.joinToString(" "))
                            if (!s.everything) OutlinedButton(onClick = model::look) { Text(stringResource(R.string.upgrade_look_again)) }
                        }
                    }
                    if (open.isNotEmpty()) {
                        item(key = "buttons") {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Button(
                                    enabled = chosen.isNotEmpty(),
                                    onClick = { withAccess(chosen.map { it.song.uri }) { model.start(chosen) } },
                                ) { Text(stringResource(R.string.upgrade_start, chosen.size)) }
                                TextButton(onClick = { model.tick(if (chosen.size == open.size) emptyList() else open.map { it.song.id }) }) {
                                    Text(stringResource(if (chosen.size == open.size) R.string.upgrade_untick_all else R.string.upgrade_tick_all))
                                }
                            }
                        }
                    }
                    items(offers, key = { "offer-${it.song.id}" }) { offer ->
                        OfferRow(
                            offer = offer,
                            ticked = offer.song.id in ticked,
                            stage = stageOf(offer),
                            onToggle = { model.toggle(offer.song.id) },
                            onListen = { Suggestions.play(context, listOf(offer.track), 0, library = null) },
                        )
                    }
                }
            }

            val restorable = past.filterNot { it.interrupted }
            if (restorable.isNotEmpty()) {
                item(key = "past") {
                    Column(Modifier.padding(top = 16.dp)) {
                        Text(stringResource(R.string.upgrade_past), style = MaterialTheme.typography.titleMedium)
                        Muted(stringResource(R.string.upgrade_past_explainer))
                    }
                }
                items(restorable, key = { "past-${it.songId}" }) { p ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(p.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Muted(
                                listOfNotNull(
                                    p.artist,
                                    DateUtils.getRelativeTimeSpanString(p.at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(),
                                ).joinToString(" · "),
                            )
                        }
                        OutlinedButton(onClick = { putBack(p) }) { Text(stringResource(R.string.upgrade_put_back)) }
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) { AudioReports.start(context) }
}

/** How the whole library sounds: one bar, good to weak. Keeps its height while songs are being checked, for the button below. */
@Composable
private fun Quality(o: LibraryUpgrade.Overview, measuring: AudioReports.Progress) {
    if (o.total == 0) return
    val best = (o.grades[AudioReport.Grade.LOSSLESS] ?: 0) + (o.grades[AudioReport.Grade.BETTER] ?: 0)
    val good = o.grades[AudioReport.Grade.AS_GOOD] ?: 0
    val weak = o.grades[AudioReport.Grade.WEAK] ?: 0
    val parts = listOf(
        Triple(R.string.upgrade_best, best, Color(0xFF2E9E6B)),
        Triple(R.string.upgrade_good, good, Color(0xFF4C8DF6)),
        Triple(R.string.upgrade_weak, weak, Color(0xFFE0852B)),
    )
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                parts.filter { it.second > 0 }.forEach { (_, n, color) -> Box(Modifier.weight(n.toFloat()).fillMaxSize().background(color)) }
            }
            parts.forEach { (label, n, color) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(color))
                    Text(stringResource(label), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Text("$n", style = MaterialTheme.typography.titleSmall)
                }
            }
            // Right after the start the app has not counted yet, but knows what it measured before.
            val measured = maxOf(measuring.measured, best + good + weak)
            Muted(
                if (measuring.done || measured >= o.total) stringResource(R.string.upgrade_measured)
                else stringResource(R.string.upgrade_measuring, measured, o.total),
            )
        }
    }
}

@Composable
private fun OfferRow(offer: LibraryUpgrade.Offer, ticked: Boolean, stage: JobStage?, onToggle: () -> Unit, onListen: () -> Unit) {
    val open = stage == null || stage is JobStage.Failed
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(enabled = open, onClick = onToggle),
    ) {
        Cover(
            url = CatalogParser.coverAt(offer.track.coverUrl, 226), size = 52.dp, modifier = Modifier.size(52.dp),
            corner = 6.dp, placeholder = Icons.Default.MusicNote,
        )
        Column(Modifier.weight(1f)) {
            Text(offer.song.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Muted(
                when (offer.reason) {
                    UpgradePlan.Reason.WEAK -> stringResource(R.string.upgrade_why_weak, offer.old.bitrateKbps)
                    UpgradePlan.Reason.MUSIC_VIDEO -> stringResource(R.string.upgrade_why_video)
                },
            )
            when (stage) {
                null -> Text(
                    stringResource(R.string.upgrade_to, listOfNotNull(offer.track.title, offer.track.album?.name).joinToString(" · ")),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                is JobStage.Done -> Text(stringResource(R.string.upgrade_done), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                is JobStage.Failed -> Text(stage.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                else -> Text(stringResource(R.string.upgrade_working), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
        if (open) {
            IconButton(onClick = onListen) { Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.upgrade_listen)) }
            Checkbox(checked = ticked, onCheckedChange = null, modifier = Modifier.padding(end = 4.dp))
        } else if (stage?.isTerminal == false) {
            CircularProgressIndicator(Modifier.padding(horizontal = 12.dp).size(22.dp), strokeWidth = 2.dp)
        }
    }
}

@Composable
private fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}
