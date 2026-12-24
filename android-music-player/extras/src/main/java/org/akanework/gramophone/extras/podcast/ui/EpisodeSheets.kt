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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.podcast.PodcastPlayer
import org.akanework.gramophone.extras.podcast.PodcastStore
import org.akanework.gramophone.extras.podcast.TypedTime
import org.akanework.gramophone.extras.podcast.clock
import org.akanework.gramophone.extras.podcast.lengthText
import org.akanework.gramophone.extras.podcast.speedText
import org.akanework.gramophone.extras.ui.ChipRow
import org.akanework.gramophone.extras.ui.ProgressLine
import kotlin.math.roundToInt

/** A chapter of an episode or a part of a book, in the player's list and on the pages of both. */
@Composable
internal fun PartRow(
    number: Int,
    title: String,
    detail: String,
    current: Boolean,
    modifier: Modifier = Modifier,
    finished: Boolean = false,
    /** How much of it is heard, for one that is begun. */
    fraction: Float = 0f,
    trailing: @Composable () -> Unit = {},
    onClick: () -> Unit,
) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(36.dp), contentAlignment = Alignment.CenterStart) {
            when {
                current -> Icon(Icons.Default.GraphicEq, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                finished -> Icon(Icons.Default.Check, contentDescription = stringResource(R.string.books_part_finished), tint = quiet, modifier = Modifier.size(20.dp))
                else -> Text("$number", style = MaterialTheme.typography.labelLarge, color = quiet)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title, style = MaterialTheme.typography.bodyLarge,
                color = if (current) MaterialTheme.colorScheme.primary else if (finished) quiet else MaterialTheme.colorScheme.onSurface,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (fraction > 0f && !finished) ProgressLine(fraction, Modifier.padding(top = 2.dp), height = 3.dp)
        }
        trailing()
    }
}

/** The chapters of what plays and, for a book of several, its parts. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ListSheet(now: PodcastPlayer.Now, positionMs: Long, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val store = remember { PodcastStore.get(context) }
    val positions by store.positions.collectAsStateWithLifecycle()
    val downloads by store.downloads.collectAsStateWithLifecycle()
    val sheet = rememberModalBottomSheetState()
    val scope = rememberCoroutineScope()
    val chapters = now.episode.chapters
    val parts = if (now.show.isBook && now.show.episodes.size > 1) now.show.episodes else emptyList()
    var wantsParts by rememberSaveable { mutableStateOf(false) }
    val showParts = parts.isNotEmpty() && (wantsParts || chapters.isEmpty())
    val chapter = chapters.indexOfLast { it.startMs <= positionMs }.coerceAtLeast(0)

    fun pick(action: () -> Unit) {
        action()
        scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss() }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        if (chapters.isNotEmpty() && parts.isNotEmpty()) {
            ChipRow(inset = 20.dp) {
                FilterChip(selected = !showParts, onClick = { wantsParts = false }, label = { Text(stringResource(R.string.podcast_show_chapters)) })
                FilterChip(selected = showParts, onClick = { wantsParts = true }, label = { Text(stringResource(R.string.books_parts)) })
            }
        } else {
            Text(
                stringResource(if (showParts) R.string.books_parts else R.string.podcast_show_chapters),
                style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
        val playing = if (showParts) now.index else chapter
        // Opens where the listener is, with a little of what came before.
        val list = rememberLazyListState(initialFirstVisibleItemIndex = (playing - 2).coerceAtLeast(0))
        LaunchedEffect(showParts) { list.scrollToItem((playing - 2).coerceAtLeast(0)) }
        LazyColumn(state = list, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp)) {
            if (showParts) {
                itemsIndexed(parts, key = { _, part -> part.guid }) { i, part ->
                    val at = positions[part.guid] ?: 0L
                    val whole = part.durationSeconds * 1000L
                    val finished = part.isFinishedAt(at)
                    PartRow(
                        number = i + 1,
                        title = part.title,
                        detail = when {
                            whole == 0L -> ""
                            at > 0 && !finished -> stringResource(R.string.episode_left, lengthText(whole - at))
                            else -> clock(whole)
                        },
                        current = i == playing,
                        finished = finished,
                        fraction = if (whole > 0) at.toFloat() / whole else 0f,
                        trailing = {
                            if (part.guid in downloads) Icon(
                                Icons.Default.DownloadDone, contentDescription = stringResource(R.string.podcast_downloaded),
                                tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 12.dp).size(18.dp),
                            )
                        },
                    ) { pick { PodcastPlayer.play(context, now.show, part) } }
                }
            } else {
                itemsIndexed(chapters) { i, c ->
                    PartRow(
                        number = i + 1,
                        title = c.title,
                        detail = clock(c.startMs),
                        current = i == playing,
                        finished = i < playing,
                    ) { pick { PodcastPlayer.seekTo(c.startMs) } }
                }
            }
        }
    }
}

private val SPEEDS = listOf(0.8f, 1f, 1.25f, 1.5f, 1.75f, 2f)
private const val SLOWEST = 0.5f
private const val FASTEST = 3f

/** To the nearest twentieth; anything finer nobody hears. */
private fun step(speed: Float): Float = ((speed * 20).roundToInt() / 20f).coerceIn(SLOWEST, FASTEST)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SpeedSheet(onDismiss: () -> Unit) {
    val speed by PodcastPlayer.speed.collectAsStateWithLifecycle()
    // The player gets the new speed when the finger is off; changing it on the way stutters.
    var dragged by remember { mutableStateOf<Float?>(null) }
    val shown = dragged ?: speed
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.podcast_speed), style = MaterialTheme.typography.titleLarge)
            Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(onClick = { PodcastPlayer.setSpeed(step(speed - 0.05f)) }, enabled = speed > SLOWEST) {
                    Icon(Icons.Default.Remove, contentDescription = stringResource(R.string.episode_slower))
                }
                Text(speedText(shown), style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center, modifier = Modifier.width(150.dp))
                FilledTonalIconButton(onClick = { PodcastPlayer.setSpeed(step(speed + 0.05f)) }, enabled = speed < FASTEST) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.episode_faster))
                }
            }
            Slider(
                value = shown,
                onValueChange = { dragged = step(it) },
                onValueChangeFinished = { dragged?.let(PodcastPlayer::setSpeed); dragged = null },
                valueRange = SLOWEST..FASTEST,
                colors = SliderDefaults.colors(inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant),
            )
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                SPEEDS.forEach { s ->
                    val chosen = s == shown
                    TextButton(
                        onClick = { PodcastPlayer.setSpeed(s) },
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        modifier = Modifier.widthIn(min = 44.dp),
                    ) {
                        Text(speedText(s), color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** Type a time and be there. For somebody who comes back to a ten-hour recording and knows where they were. */
@Composable
internal fun GoToDialog(time: PlayerTime, onDismiss: () -> Unit) {
    var digits by rememberSaveable { mutableStateOf("") }
    val target = TypedTime.millis(digits)
    val tooFar = time.durationMs in 1..target
    val focus = remember { FocusRequester() }
    fun go() {
        if (digits.isEmpty() || tooFar) return
        PodcastPlayer.seekTo(target)
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.episode_go_to)) },
        text = {
            val text = TypedTime.shown(digits)
            OutlinedTextField(
                // The cursor stays at the end: digits push the others to the left, as on a kitchen timer.
                value = TextFieldValue(text, TextRange(text.length)),
                onValueChange = { digits = TypedTime.digits(it.text) },
                placeholder = { Text("0:00:00", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) },
                textStyle = MaterialTheme.typography.headlineMedium.copy(textAlign = TextAlign.Center),
                singleLine = true,
                isError = tooFar,
                supportingText = {
                    Text(
                        if (time.durationMs > 0) stringResource(R.string.episode_go_to_help_length, clock(time.durationMs))
                        else stringResource(R.string.episode_go_to_help),
                    )
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { go() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        confirmButton = { TextButton(onClick = ::go, enabled = digits.isNotEmpty() && !tooFar) { Text(stringResource(R.string.episode_go)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}
