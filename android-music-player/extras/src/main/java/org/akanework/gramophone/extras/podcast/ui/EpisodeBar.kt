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

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.player.SessionBridge
import org.akanework.gramophone.extras.podcast.Cover
import org.akanework.gramophone.extras.podcast.PodcastPlayer
import org.akanework.gramophone.extras.podcast.lengthText
import org.akanework.gramophone.extras.ui.ProgressLine

/** The strip at the bottom of the podcast and audiobook screens. A tap opens [EpisodePlayerActivity]. */
@Composable
fun EpisodeBar() {
    val context = LocalContext.current
    val now by PodcastPlayer.now.collectAsStateWithLifecycle()
    // Still drawn while it slides away.
    var shown by remember { mutableStateOf(now) }
    now?.let { shown = it }
    AnimatedVisibility(visible = now != null) {
        shown?.let { Strip(it, onOpen = { EpisodePlayerActivity.open(context) }) }
    }
}

@Composable
private fun Strip(now: PodcastPlayer.Now, onOpen: () -> Unit) {
    val playing by PodcastPlayer.isPlaying.collectAsStateWithLifecycle()
    val loading by PodcastPlayer.isLoading.collectAsStateWithLifecycle()
    val time by rememberPlayerTime(now)
    val tap = rememberTap()
    val chapter = now.episode.chapterAt(time.positionMs)
    Surface(onClick = onOpen, color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp) {
        // Edge to edge: the colour runs under the navigation bar, the buttons do not.
        Column(Modifier.navigationBarsPadding()) {
            ProgressLine(time.fraction, height = 2.dp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            ) {
                Cover(now.episode.imageUrl ?: now.show.imageUrl, 48.dp, Modifier.size(48.dp), corner = 6.dp, fallback = now.show.imageUrl)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(now.episode.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (loading) stringResource(if (time.positionMs == 0L) R.string.suggest_starting else R.string.episode_loading)
                        else listOfNotNull(
                            chapter?.title,
                            time.leftMs.takeIf { it > 0 }?.let { stringResource(R.string.episode_left, lengthText(it)) },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { tap(); PodcastPlayer.seekBy(-10_000) }) {
                    Icon(Icons.Default.Replay10, contentDescription = stringResource(R.string.episode_back))
                }
                IconButton(onClick = SessionBridge::togglePlayPause) {
                    when {
                        loading -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        playing -> Icon(Icons.Default.Pause, contentDescription = stringResource(R.string.player_pause))
                        else -> Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.player_play))
                    }
                }
                IconButton(onClick = { tap(); PodcastPlayer.seekBy(30_000) }) {
                    Icon(Icons.Default.Forward30, contentDescription = stringResource(R.string.episode_forward))
                }
            }
        }
    }
}

/** Where the player is, to the second. */
internal data class PlayerTime(val positionMs: Long = 0, val durationMs: Long = 0) {
    val leftMs: Long get() = (durationMs - positionMs).coerceAtLeast(0)
    val fraction: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

/** Looks at the clock only while the screen is seen and something plays, and at once after a jump. */
@Composable
internal fun rememberPlayerTime(now: PodcastPlayer.Now?): State<PlayerTime> {
    val playing by PodcastPlayer.isPlaying.collectAsStateWithLifecycle()
    val moves by PodcastPlayer.moves.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState(PlayerTime(), now?.episode, playing, moves) {
        val episode = now?.episode ?: return@produceState
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            do {
                value = PlayerTime(
                    positionMs = (PodcastPlayer.currentPositionMs() ?: 0L) / 1000 * 1000,
                    durationMs = PodcastPlayer.currentDurationMs() ?: (episode.durationSeconds * 1000L),
                )
                delay(500)
            } while (playing)
        }
    }
}

/** The small knock under the finger that says a button did something. */
@Composable
internal fun rememberTap(): () -> Unit {
    val view = LocalView.current
    return remember(view) { { view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK) } }
}

/** Opens a video in the YouTube app or the browser, from [atMs] on. Two voices at once help nobody, so ours stops. */
internal fun openYouTube(context: Context, url: String, atMs: Long = 0) {
    if (SessionBridge.current()?.isPlaying == true) SessionBridge.current()?.pause()
    val target = if (atMs >= 1000) "$url&t=${atMs / 1000}s" else url
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.episode_no_browser, Toast.LENGTH_LONG).show()
    }
}
