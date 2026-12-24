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

package org.akanework.gramophone.extras.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import coil3.compose.AsyncImage
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.player.SessionBridge

/** What the app's player is doing right now. */
data class NowPlaying(
    val item: MediaItem? = null,
    val playing: Boolean = false,
    /** Meant to play, but the sound is not there yet. */
    val loading: Boolean = false,
    val hasNext: Boolean = false,
) {
    companion object {
        fun of(player: Player?): NowPlaying = if (player == null) NowPlaying() else NowPlaying(
            item = player.currentMediaItem,
            playing = player.isPlaying,
            loading = player.playWhenReady && player.playbackState == Player.STATE_BUFFERING,
            hasNext = player.hasNextMediaItem(),
        )
    }
}

@Composable
fun rememberNowPlaying(): NowPlaying {
    val context = LocalContext.current
    var now by remember { mutableStateOf(NowPlaying.of(SessionBridge.current())) }
    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) { now = NowPlaying.of(player) }
        }
        SessionBridge.addListener(listener)
        onDispose { SessionBridge.removeListener(listener) }
    }
    LaunchedEffect(Unit) {
        runCatching { SessionBridge.controller(context) }.getOrNull()?.let { now = NowPlaying.of(it) }
    }
    return now
}

/** A player strip for screens that open on top of the library and so have no player sheet of their own. */
@Composable
fun MiniPlayer(now: NowPlaying, extra: @Composable () -> Unit = {}) {
    val item = now.item ?: return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            // Edge to edge: the colour runs under the navigation bar, the buttons do not.
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            ) {
                Icon(Icons.Default.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                item.mediaMetadata.artworkUri?.let {
                    AsyncImage(model = it.toString(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
            Column(Modifier.weight(1f)) {
                Text(item.mediaMetadata.title?.toString().orEmpty(), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (now.loading) stringResource(R.string.suggest_starting) else item.mediaMetadata.artist?.toString().orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                extra()
                IconButton(onClick = {
                    SessionBridge.current()?.run {
                        if (playWhenReady && playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED) pause()
                        else {
                            if (playbackState == Player.STATE_IDLE) prepare()
                            if (playbackState == Player.STATE_ENDED) seekToDefaultPosition() // from the start again
                            play()
                        }
                    }
                }) {
                    when {
                        now.loading -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        now.playing -> Icon(Icons.Default.Pause, contentDescription = stringResource(R.string.player_pause))
                        else -> Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.player_play))
                    }
                }
                IconButton(onClick = { SessionBridge.current()?.seekToNextMediaItem() }, enabled = now.hasNext) {
                    Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.player_next))
                }
            }
        }
    }
}
