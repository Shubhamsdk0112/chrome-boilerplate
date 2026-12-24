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
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.importer.DownloadRepository
import org.akanework.gramophone.extras.importer.JobStage
import org.akanework.gramophone.extras.player.SessionBridge
import org.akanework.gramophone.extras.podcast.Cover
import org.akanework.gramophone.extras.podcast.EpisodeSource
import org.akanework.gramophone.extras.podcast.PodcastPlayer
import org.akanework.gramophone.extras.podcast.PodcastStore
import org.akanework.gramophone.extras.podcast.clock
import org.akanework.gramophone.extras.podcast.lengthText
import org.akanework.gramophone.extras.podcast.speedText
import org.akanework.gramophone.extras.ui.CoverColor
import org.akanework.gramophone.extras.ui.ExtrasTheme

/** The full-screen player for podcasts and audiobooks. */
class EpisodePlayerActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, R.anim.extras_player_open, R.anim.extras_stay)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, R.anim.extras_stay, R.anim.extras_player_close)
        }
        setContent {
            ExtrasTheme {
                val now by PodcastPlayer.now.collectAsStateWithLifecycle()
                Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
                    now?.let { EpisodePlayer(it, onClose = ::finish) }
                }
                // A song took over, or nothing came back after the app was restarted.
                LaunchedEffect(now == null) {
                    if (now == null) { delay(2_000); finish() }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun finish() {
        super.finish()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) overridePendingTransition(R.anim.extras_stay, R.anim.extras_player_close)
    }

    companion object {
        @Suppress("DEPRECATION")
        fun open(context: Context) {
            context.startActivity(Intent(context, EpisodePlayerActivity::class.java))
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                (context as? Activity)?.overridePendingTransition(R.anim.extras_player_open, R.anim.extras_stay)
            }
        }

        /**
         * For the tap on Gramophone's own player strip: an episode has this
         * screen instead of the song player. False when a song is loaded.
         */
        @JvmStatic
        fun openInstead(context: Context): Boolean {
            if (PodcastPlayer.now.value == null) return false
            open(context)
            return true
        }
    }
}

private enum class Sheet { LIST, SPEED, GO_TO }

/** From this length on, a bar across the screen is too coarse: it covers one chapter, not the whole. */
private const val CHAPTER_BAR_FROM_MS = 3 * 3600_000L
private const val STEP_MS = 5 * 60_000L

@Composable
private fun EpisodePlayer(now: PodcastPlayer.Now, onClose: () -> Unit) {
    var sheet by rememberSaveable { mutableStateOf<Sheet?>(null) }
    val time by rememberPlayerTime(now)
    val tint by CoverColor.background(now.episode.imageUrl ?: now.show.imageUrl)
    val base = MaterialTheme.colorScheme.background

    BoxWithConstraints(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to tint, 0.75f to base)).systemBarsPadding()) {
        if (maxWidth > maxHeight) {
            Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(Modifier.weight(0.8f).fillMaxHeight()) {
                    TopBar(now, onClose)
                    Box(Modifier.weight(1f).fillMaxWidth().padding(bottom = 16.dp), contentAlignment = Alignment.Center) { BigCover(now, Modifier) }
                }
                // A phone on its side has just enough height for this. With large letters it has not, so it scrolls.
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) {
                    Controls(now, time, low = true, onSheet = { sheet = it })
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                TopBar(now, onClose)
                Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 28.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
                    BigCover(now, Modifier)
                }
                Column(Modifier.padding(horizontal = 24.dp)) { Controls(now, time, low = false, onSheet = { sheet = it }) }
            }
        }
    }

    when (sheet) {
        Sheet.LIST -> ListSheet(now, time.positionMs, onDismiss = { sheet = null })
        Sheet.SPEED -> SpeedSheet(onDismiss = { sheet = null })
        Sheet.GO_TO -> GoToDialog(time, onDismiss = { sheet = null })
        null -> Unit
    }
}

@Composable
private fun BigCover(now: PodcastPlayer.Now, modifier: Modifier) {
    val video = now.episode.videoId
    val listed = now.episode.imageUrl ?: now.show.imageUrl
    Cover(
        url = if (video != null) "https://i.ytimg.com/vi/$video/hq720.jpg" else listed,
        size = 320.dp,
        // Videos have wide pictures, podcasts square ones; cropping either loses the title on it.
        modifier = modifier.aspectRatio(if (video != null) 16f / 9f else 1f).shadow(16.dp, RoundedCornerShape(14.dp)),
        corner = 14.dp,
        fallback = listed,
    )
}

@Composable
private fun TopBar(now: PodcastPlayer.Now, onClose: () -> Unit) {
    val context = LocalContext.current
    val store = remember { PodcastStore.get(context) }
    val downloads by store.downloads.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    val saved = store.podcast(now.show.feedUrl) != null
    fun openShow() {
        if (!saved) return
        if (now.show.isBook) AudiobooksActivity.open(context, now.show.feedUrl) else PodcastsActivity.open(context, now.show.feedUrl)
        onClose()
    }
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClose) { Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.episode_close)) }
        Column(
            Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable(enabled = saved, onClick = ::openShow).padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(if (now.show.isBook) R.string.books_title else R.string.podcast_title),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(now.show.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.episode_more)) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.episode_restart)) },
                    onClick = { menu = false; PodcastPlayer.play(context, now.show, now.episode, 0) },
                )
                if (saved) DropdownMenuItem(
                    text = { Text(stringResource(if (now.show.isBook) R.string.episode_open_book else R.string.episode_open_show)) },
                    onClick = { menu = false; openShow() },
                )
                if (now.episode.videoId != null) DropdownMenuItem(
                    text = { Text(stringResource(R.string.episode_stats)) },
                    onClick = { menu = false; YouTubePageActivity.open(context, now.episode, book = now.show.isBook) },
                )
                if (now.episode.guid in downloads) DropdownMenuItem(
                    text = { Text(stringResource(R.string.podcast_delete_download)) },
                    onClick = { menu = false; scope.launch { store.deleteDownloads(listOf(now.episode)) } },
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.Controls(now: PodcastPlayer.Now, time: PlayerTime, low: Boolean, onSheet: (Sheet) -> Unit) {
    Text(now.episode.title, style = MaterialTheme.typography.titleLarge, maxLines = if (low) 1 else 2, overflow = TextOverflow.Ellipsis)
    val part = if (now.show.isBook && now.show.episodes.size > 1) stringResource(R.string.books_part_of, now.index + 1, now.show.episodes.size) else null
    Text(
        listOfNotNull(part, now.show.author ?: now.show.title.takeIf { !now.show.isBook }).joinToString(" · "),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    if (!low) Spacer(Modifier.height(10.dp))
    SeekBar(now, time, low, onList = { onSheet(Sheet.LIST) })
    // Always there, so that nothing moves when the chip comes.
    Box(Modifier.fillMaxWidth().height(40.dp), contentAlignment = Alignment.Center) { UndoChip() }
    Buttons(now)
    if (!low) Spacer(Modifier.height(10.dp))
    Tools(now, time, onSheet)
    if (!low) Spacer(Modifier.height(12.dp))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(now: PodcastPlayer.Now, time: PlayerTime, low: Boolean, onList: () -> Unit) {
    val chapters = now.episode.chapters
    val speed by PodcastPlayer.speed.collectAsStateWithLifecycle()
    var dragged by remember(now.episode.guid) { mutableStateOf<Float?>(null) }
    val whole = time.durationMs.coerceAtLeast(1)
    val byChapter = chapters.size > 1 && whole >= CHAPTER_BAR_FROM_MS
    val playing = chapters.indexOfLast { it.startMs <= time.positionMs }.coerceAtLeast(0)
    val from = if (byChapter) chapters[playing].startMs else 0L
    val to = (if (byChapter) chapters.getOrNull(playing + 1)?.startMs ?: whole else whole).coerceAtLeast(from + 1)
    val at = dragged?.toLong() ?: time.positionMs.coerceIn(from, to)

    if (chapters.isNotEmpty()) {
        val here = chapters.indexOfLast { it.startMs <= at }.coerceAtLeast(0)
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onList).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                chapters[here].title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Text("${here + 1}/${chapters.size}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 12.dp))
        }
    }

    val done = MaterialTheme.colorScheme.onSurface
    val rest = done.copy(alpha = 0.24f)
    val gap = MaterialTheme.colorScheme.background
    // Closer together than this they would make a dotted line, not marks.
    val marks = if (byChapter || chapters.size !in 2..40) emptyList() else chapters.drop(1).map { it.startMs.toFloat() / whole }
    val label = stringResource(R.string.episode_position)
    Slider(
        value = at.toFloat(),
        onValueChange = { dragged = it },
        onValueChangeFinished = { dragged?.let { PodcastPlayer.seekTo(it.toLong()) }; dragged = null },
        valueRange = from.toFloat()..to.toFloat(),
        thumb = { Box(Modifier.size(16.dp).background(done, CircleShape)) },
        track = { state ->
            val fraction = ((state.value - from) / (to - from)).coerceIn(0f, 1f)
            Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                val round = CornerRadius(size.height / 2)
                drawRoundRect(rest, cornerRadius = round)
                drawRoundRect(done, size = Size(size.width * fraction, size.height), cornerRadius = round)
                marks.forEach { drawRect(gap, topLeft = Offset(size.width * it - 1.dp.toPx(), 0f), size = Size(2.dp.toPx(), size.height)) }
            }
        },
        modifier = Modifier.fillMaxWidth().height(36.dp).semantics { contentDescription = label },
    )
    val left = stringResource(R.string.episode_left, lengthText(whole - at))
    val faster = if (speed != 1f) stringResource(R.string.episode_left_at_speed, lengthText(((whole - at) / speed).toLong()), speedText(speed)) else null
    val more = when {
        !byChapter -> faster.orEmpty()
        low -> stringResource(R.string.episode_whole, clock(at), clock(whole))
        else -> stringResource(R.string.episode_whole, clock(at), clock(whole)) + " · " + (faster ?: left)
    }
    val small = MaterialTheme.typography.labelMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.fillMaxWidth()) {
        Text(clock(at - from), style = small)
        Text(if (low) more else "", style = small, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
        Text("-" + clock(to - at), style = small)
    }
    // There without a word in it too, so that nothing moves when the speed is changed.
    if (!low) Text(
        more, style = small, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
    )
}

@Composable
private fun UndoChip() {
    val from by PodcastPlayer.jumpedFrom.collectAsStateWithLifecycle()
    var shown by remember { mutableStateOf(0L) }
    from?.let { shown = it }
    AnimatedVisibility(visible = from != null, enter = fadeIn(), exit = fadeOut()) {
        AssistChip(
            onClick = PodcastPlayer::undoJump,
            label = { Text(stringResource(R.string.episode_undo, clock(shown))) },
            leadingIcon = { Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
        )
    }
}

@Composable
private fun Buttons(now: PodcastPlayer.Now) {
    val playing by PodcastPlayer.isPlaying.collectAsStateWithLifecycle()
    val loading by PodcastPlayer.isLoading.collectAsStateWithLifecycle()
    val tap = rememberTap()
    val hasSteps = now.episode.chapters.size > 1 || (now.show.isBook && now.show.episodes.size > 1)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        if (hasSteps) RoundButton(Icons.Default.SkipPrevious, R.string.episode_previous) { tap(); PodcastPlayer.skip(forward = false) }
        else MinutesButton(R.string.episode_back_minutes) { tap(); PodcastPlayer.seekBy(-STEP_MS) }
        RoundButton(Icons.Default.Replay10, R.string.episode_back) { tap(); PodcastPlayer.seekBy(-10_000) }
        Box(Modifier.size(80.dp), contentAlignment = Alignment.Center) {
            FilledIconButton(
                onClick = { tap(); SessionBridge.togglePlayPause() },
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.onBackground, contentColor = MaterialTheme.colorScheme.background,
                ),
                modifier = Modifier.size(72.dp),
            ) {
                // What it says is what it does: while the sound is on its way it can still be stopped.
                if (playing || loading) Icon(Icons.Default.Pause, contentDescription = stringResource(R.string.player_pause), modifier = Modifier.size(38.dp))
                else Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.player_play), modifier = Modifier.size(38.dp))
            }
            if (loading) CircularProgressIndicator(Modifier.fillMaxSize(), strokeWidth = 3.dp)
        }
        RoundButton(Icons.Default.Forward30, R.string.episode_forward) { tap(); PodcastPlayer.seekBy(30_000) }
        if (hasSteps) RoundButton(Icons.Default.SkipNext, R.string.episode_next) { tap(); PodcastPlayer.skip(forward = true) }
        else MinutesButton(R.string.episode_forward_minutes) { tap(); PodcastPlayer.seekBy(STEP_MS) }
    }
}

@Composable
private fun MinutesButton(label: Int, onClick: () -> Unit) {
    TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 4.dp)) { Text(stringResource(label), maxLines = 1) }
}

@Composable
private fun RoundButton(icon: ImageVector, label: Int, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(56.dp)) {
        Icon(icon, contentDescription = stringResource(label), modifier = Modifier.size(34.dp))
    }
}

@Composable
private fun Tools(now: PodcastPlayer.Now, time: PlayerTime, onSheet: (Sheet) -> Unit) {
    val context = LocalContext.current
    val store = remember { PodcastStore.get(context) }
    val downloads by store.downloads.collectAsStateWithLifecycle()
    val jobs by remember { DownloadRepository.get(context) }.jobs.collectAsStateWithLifecycle()
    val speed by PodcastPlayer.speed.collectAsStateWithLifecycle()
    val episode = now.episode
    val parts = now.show.isBook && now.show.episodes.size > 1
    val downloader = rememberDownloader()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Tool(Icons.Default.Speed, speedText(speed), active = speed != 1f) { onSheet(Sheet.SPEED) }
        if (episode.chapters.isNotEmpty() || parts) {
            Tool(Icons.AutoMirrored.Filled.FormatListBulleted, stringResource(if (episode.chapters.isEmpty()) R.string.books_parts else R.string.podcast_show_chapters)) { onSheet(Sheet.LIST) }
        }
        Tool(Icons.Default.MyLocation, stringResource(R.string.episode_go_to)) { onSheet(Sheet.GO_TO) }
        if (episode.source != EpisodeSource.LOCAL && episode.audioUrl.isNotEmpty()) {
            val job = jobs.of(episode)
            val percent = (job?.stage as? JobStage.Downloading)?.progress?.toInt()
            when {
                episode.guid in downloads -> Tool(Icons.Default.DownloadDone, stringResource(R.string.podcast_downloaded), active = true, enabled = false) {}
                job != null -> Tool(Icons.Default.Download, percent?.let { "$it%" } ?: stringResource(R.string.podcast_preparing), enabled = false) {}
                else -> Tool(Icons.Default.Download, stringResource(R.string.podcast_download)) { downloader.start(now.show, listOf(episode)) }
            }
        }
        if (episode.videoId != null) {
            Tool(Icons.Default.SmartDisplay, stringResource(R.string.episode_youtube)) { openYouTube(context, episode.audioUrl, time.positionMs) }
        }
    }
}

@Composable
private fun RowScope.Tool(icon: ImageVector, label: String, active: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        // Its share of the row: five of them have to fit on a narrow phone.
        Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, onClick = onClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
