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

package org.akanework.gramophone.extras.history.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.text.format.DateUtils
import android.util.Log
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.history.DayPart
import org.akanework.gramophone.extras.history.HistoryEntry
import org.akanework.gramophone.extras.history.ListeningHistory
import org.akanework.gramophone.extras.history.Period
import org.akanework.gramophone.extras.history.PlayLog
import org.akanework.gramophone.extras.history.Stats
import org.akanework.gramophone.extras.history.Wrapped
import org.akanework.gramophone.extras.ui.ExtrasTheme
import java.io.File
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** A week, month or year of listening as a story: tap on, tap back, hold to stop. */
class WrappedActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(dark, dark)
        super.onCreate(savedInstanceState)
        val period = Period.entries.getOrElse(intent.getIntExtra(PERIOD, 0)) { Period.WEEK }
        val offset = intent.getIntExtra(OFFSET, 0)
        setContent { ExtrasTheme { WrappedScreen(period, offset, onClose = ::finish) } }
    }

    companion object {
        private const val PERIOD = "period"
        private const val OFFSET = "offset"

        fun open(context: Context, period: Period, offset: Int) {
            context.startActivity(
                Intent(context, WrappedActivity::class.java).putExtra(PERIOD, period.ordinal).putExtra(OFFSET, offset),
            )
        }
    }
}

internal suspend fun loadWrapped(context: Context, period: Period, offset: Int): Wrapped {
    ListeningHistory.loaded.first { it }
    val plays = PlayLog.plays(context)
    val listened = PlayLog.listenedByDay(context)
    return withContext(Dispatchers.Default) {
        Wrapped.of(plays, listened, ListeningHistory.entries.value, period, offset, System.currentTimeMillis())
    }
}

/** "This week", "Last week", "Your December", "Your 2026", "All time". */
@Composable
internal fun periodTitle(period: Period, offset: Int, from: Long): String = when (period) {
    Period.WEEK -> stringResource(
        when (offset) { 0 -> R.string.wrap_this_week; -1 -> R.string.wrap_last_week; else -> R.string.wrap_week },
    )
    Period.MONTH -> stringResource(R.string.wrap_your, SimpleDateFormat("LLLL", Locale.getDefault()).format(Date(from)))
    Period.YEAR -> stringResource(R.string.wrap_your, SimpleDateFormat("yyyy", Locale.getDefault()).format(Date(from)))
    Period.ALL -> stringResource(R.string.stats_all_time)
}

/** "Dec 21 – 27", or null for all time. */
@Composable
internal fun periodDates(period: Period, from: Long, to: Long): String? {
    if (period == Period.ALL) return null
    val flags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or
        if (period == Period.YEAR) DateUtils.FORMAT_SHOW_YEAR else 0
    return DateUtils.formatDateRange(LocalContext.current, from, to - 1, flags)
}

@Composable
private fun WrappedScreen(period: Period, offset: Int, onClose: () -> Unit) {
    val context = LocalContext.current
    val data by produceState<Wrapped?>(null) { value = loadWrapped(context, period, offset) }
    val history by ListeningHistory.entries.collectAsStateWithLifecycle()
    val w = data
    Box(Modifier.fillMaxSize().background(GROUNDS.first().second)) {
        when {
            w == null -> Unit
            w.summary.plays == 0 -> Column(
                Modifier.fillMaxSize().padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(stringResource(R.string.wrap_empty), style = MaterialTheme.typography.titleMedium, color = Color.White, textAlign = TextAlign.Center)
                Button(onClick = onClose, colors = whiteButton()) { Text(stringResource(R.string.wrap_close)) }
            }
            else -> Story(Look(w, periodTitle(period, offset, w.from), periodDates(period, w.from, w.to), history), onClose)
        }
    }
}

/** Everything a card may want to show. */
private class Look(val w: Wrapped, val title: String, val dates: String?, val history: Map<String, HistoryEntry>) {
    fun art(song: Stats.Ranked?): String? = song?.mediaId?.let { history[it]?.artworkUri }
    fun entry(song: Stats.Ranked?): HistoryEntry? = song?.mediaId?.let { history[it] }
}

/** A card stays for its seven seconds also on a phone with animations turned off, where an animation would be over at once. */
private object ClockTime : MotionDurationScale {
    override val scaleFactor: Float get() = 1f
}

@Composable
private fun Story(look: Look, onClose: () -> Unit) {
    val context = LocalContext.current
    val cards = look.w.cards
    val pager = rememberPagerState { cards.size }
    val scope = rememberCoroutineScope()
    var held by remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }
    val page = pager.settledPage
    // With a screen reader on, cards wait until they are swiped.
    val waits = remember {
        (context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager)?.isTouchExplorationEnabled == true
    }

    LaunchedEffect(page) { progress.snapTo(0f) }
    LaunchedEffect(page, held) {
        if (held || waits || page == cards.lastIndex) return@LaunchedEffect
        withContext(ClockTime) {
            progress.animateTo(1f, tween(((1f - progress.value) * CARD_MS).roundToInt(), easing = LinearEasing))
        }
        pager.animateScrollToPage(page + 1)
    }

    HorizontalPager(
        state = pager,
        modifier = Modifier.fillMaxSize().pointerInput(cards.size) {
            detectTapGestures(
                onPress = { held = true; tryAwaitRelease(); held = false },
                onLongPress = {}, // a hold only pauses, letting go must not turn the page
                onTap = { at ->
                    val target = pager.currentPage + if (at.x < size.width / 3f) -1 else 1
                    if (target in cards.indices) scope.launch { pager.animateScrollToPage(target) }
                },
            )
        },
    ) { index ->
        val ground = GROUNDS[index % GROUNDS.size]
        Box(
            Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(ground.first, ground.second))),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                    .padding(start = 28.dp, end = 28.dp, top = 64.dp, bottom = 24.dp).widthIn(max = 520.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                CardContent(cards[index], look, active = page == index)
            }
        }
    }

    Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            cards.indices.forEach { i ->
                val filled = when { i < page -> 1f; i > page -> 0f; page == cards.lastIndex -> 1f; else -> progress.value }
                Box(Modifier.weight(1f).height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.3f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(filled).background(Color.White))
                }
            }
        }
        IconButton(onClick = onClose, modifier = Modifier.align(Alignment.End)) {
            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.wrap_close), tint = Color.White)
        }
    }
}

@Composable
private fun ColumnScope.CardContent(card: Wrapped.Card, look: Look, active: Boolean) {
    val context = LocalContext.current
    val w = look.w
    val s = w.summary
    val nf = remember { NumberFormat.getIntegerInstance() }
    when (card) {
        Wrapped.Card.INTRO -> {
            Collage(s.topSongs.mapNotNull(look::art).distinct().take(3), active)
            Reveal(active, 1) { Text(look.title, style = Huge) }
            look.dates?.let { Reveal(active, 2) { Text(it, style = Sub) } }
            if (w.soFar) Reveal(active, 3) { Text(stringResource(R.string.wrap_so_far), style = Sub) }
        }

        Wrapped.Card.MINUTES -> {
            Reveal(active, 0) { Text(stringResource(R.string.wrap_listened), style = Lead) }
            CountUp(s.minutes, active) { Text(nf.format(it), style = Giant, maxLines = 1) }
            Reveal(active, 1) { Text(stringResource(R.string.wrap_minutes), style = Lead) }
            if (s.minutes >= 120) {
                Reveal(active, 3) {
                    val hours = (s.minutes / 60.0).roundToInt()
                    Text(pluralStringResource(R.plurals.wrap_hours, hours, nf.format(hours)), style = Sub, modifier = Modifier.padding(top = 16.dp))
                }
            }
            w.changePercent?.let { change ->
                Reveal(active, 4) {
                    Text(
                        when {
                            abs(change) < 3 -> stringResource(R.string.wrap_same_as_before)
                            change >= 100 -> stringResource(
                                R.string.wrap_times_before, String.format(Locale.getDefault(), "%.1f", 1 + change / 100.0),
                            )
                            change > 0 -> stringResource(R.string.wrap_more_than_before, change)
                            else -> stringResource(R.string.wrap_less_than_before, -change)
                        },
                        style = Sub,
                    )
                }
            }
        }

        Wrapped.Card.TOP_SONG -> {
            val song = s.topSongs.first()
            Reveal(active, 0) { Text(stringResource(R.string.wrap_top_song), style = Lead) }
            Reveal(active, 1) { Art(look.art(song), 240.dp, 18.dp, Modifier.padding(vertical = 24.dp)) }
            Reveal(active, 2) { Text(song.title, style = Big, maxLines = 3, overflow = TextOverflow.Ellipsis) }
            song.subtitle?.let { Reveal(active, 3) { Text(it, style = Sub, maxLines = 1, overflow = TextOverflow.Ellipsis) } }
            Reveal(active, 4) {
                Text(pluralStringResource(R.plurals.wrap_played, song.count, nf.format(song.count)), style = Sub, modifier = Modifier.padding(top = 12.dp))
            }
            look.entry(song)?.let { entry ->
                Reveal(active, 5) {
                    Button(
                        onClick = { ListeningHistory.play(context, listOf(entry), 0) },
                        colors = whiteButton(),
                        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                        modifier = Modifier.padding(top = 20.dp),
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Text(stringResource(R.string.player_play), Modifier.padding(start = ButtonDefaults.IconSpacing))
                    }
                }
            }
        }

        Wrapped.Card.SONGS -> {
            Reveal(active, 0) { Text(stringResource(R.string.wrap_top_songs), style = Big, modifier = Modifier.padding(bottom = 20.dp)) }
            s.topSongs.forEachIndexed { i, song ->
                Reveal(active, i + 1) {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text("${i + 1}", style = Rank, modifier = Modifier.width(26.dp))
                        Art(look.art(song), 60.dp, 8.dp)
                        Column(Modifier.weight(1f)) {
                            Text(song.title, style = RowTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(song.subtitle.orEmpty(), style = RowSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text("${song.count}×", style = RowSub)
                    }
                }
            }
        }

        Wrapped.Card.ARTISTS -> {
            val top = s.topArtists.first()
            Reveal(active, 0) { Text(stringResource(R.string.wrap_top_artist), style = Lead) }
            Reveal(active, 1) { Text(top.title, style = Huge, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(vertical = 8.dp)) }
            Reveal(active, 2) {
                Text(pluralStringResource(R.plurals.wrap_plays, top.count, nf.format(top.count)), style = Sub, modifier = Modifier.padding(bottom = 24.dp))
            }
            s.topArtists.drop(1).forEachIndexed { i, artist ->
                Reveal(active, i + 3) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row {
                            Text(artist.title, style = RowTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 12.dp))
                            Text(nf.format(artist.count), style = RowSub)
                        }
                        Box(Modifier.fillMaxWidth(artist.count.toFloat() / top.count).height(6.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.85f)))
                    }
                }
            }
        }

        Wrapped.Card.CLOCK -> {
            val (part, percent) = w.dayPart ?: return
            Reveal(active, 0) { Text(stringResource(R.string.wrap_you_are), style = Lead) }
            Reveal(active, 1) {
                Text(
                    stringResource(
                        when (part) {
                            DayPart.MORNING -> R.string.wrap_morning
                            DayPart.AFTERNOON -> R.string.wrap_afternoon
                            DayPart.EVENING -> R.string.wrap_evening
                            DayPart.NIGHT -> R.string.wrap_night
                        },
                    ),
                    style = Huge, modifier = Modifier.padding(vertical = 8.dp),
                )
            }
            Reveal(active, 2) {
                Text(
                    stringResource(R.string.wrap_day_part, percent, hourName(context, part.fromHour), hourName(context, part.toHour)),
                    style = Sub, modifier = Modifier.padding(bottom = 32.dp),
                )
            }
            Reveal(active, 3) { Hours(s.byHour, part) }
        }

        Wrapped.Card.NEW -> {
            val n = w.discoveries.size
            Reveal(active, 0) { Text(stringResource(R.string.wrap_found), style = Lead) }
            CountUp(n.toLong(), active) { Text(nf.format(it), style = Giant) }
            Reveal(active, 1) { Text(pluralStringResource(R.plurals.wrap_new_songs, n), style = Lead, modifier = Modifier.padding(bottom = 28.dp)) }
            w.discoveries.take(3).forEachIndexed { i, song ->
                Reveal(active, i + 2) {
                    Row(Modifier.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Art(look.art(song), 56.dp, 8.dp)
                        Column {
                            Text(song.title, style = RowTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(song.subtitle.orEmpty(), style = RowSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        Wrapped.Card.SUMMARY -> Summary(look)
    }
}

/** The last card is the one to share: everything at a glance, saved as a picture. */
@Composable
private fun ColumnScope.Summary(look: Look) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val layer = rememberGraphicsLayer()
    var busy by remember { mutableStateOf(false) }
    Box(
        Modifier.align(Alignment.CenterHorizontally).weight(1f, fill = false)
            .drawWithContent {
                layer.record { this@drawWithContent.drawContent() }
                drawLayer(layer)
            },
    ) { ShareCard(look) }
    Button(
        onClick = {
            busy = true
            scope.launch {
                runCatching { share(context, layer.toImageBitmap().asAndroidBitmap(), look.title) }
                    .onFailure {
                        Log.w("Wrapped", "could not share", it)
                        Toast.makeText(context, R.string.wrap_share_failed, Toast.LENGTH_LONG).show()
                    }
                busy = false
            }
        },
        enabled = !busy,
        colors = whiteButton(),
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 20.dp),
    ) {
        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        Text(stringResource(R.string.wrap_share), Modifier.padding(start = ButtonDefaults.IconSpacing))
    }
}

@Composable
private fun ShareCard(look: Look) {
    val s = look.w.summary
    val nf = remember { NumberFormat.getIntegerInstance() }
    Column(
        Modifier.width(320.dp)
            .background(Brush.linearGradient(listOf(Color(0xFF6D3BFF), Color(0xFFC2185B), Color(0xFFD9480F))))
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column {
            Text(look.title, style = Big)
            look.dates?.let { Text(it, style = RowSub) }
        }
        Art(look.art(s.topSongs.firstOrNull()), 276.dp, 14.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Names(stringResource(R.string.stats_top_artists), s.topArtists, Modifier.weight(1f))
            Names(stringResource(R.string.stats_top_songs), s.topSongs, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            if (s.minutes > 0) Figure(nf.format(s.minutes), stringResource(R.string.wrap_minutes))
            Figure(nf.format(s.plays), stringResource(R.string.stats_plays))
            Figure(nf.format(s.distinctSongs), stringResource(R.string.stats_songs))
        }
    }
}

@Composable
private fun Names(title: String, list: List<Stats.Ranked>, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, style = RowSub)
        list.forEachIndexed { i, r -> Text("${i + 1}  ${r.title}", style = Small, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun Figure(value: String, label: String) {
    Column {
        Text(value, style = Rank)
        Text(label, style = RowSub)
    }
}

private suspend fun share(context: Context, picture: Bitmap, title: String) {
    val uri = withContext(Dispatchers.IO) {
        // One file, written over every time; the folder is opened to other apps in file_paths.xml.
        val file = File(File(context.cacheDir, "extras_share").apply { mkdirs() }, "gramophone-wrapped.png")
        // The picture may live in graphics memory, which not every encoder can read.
        val plain = picture.copy(Bitmap.Config.ARGB_8888, false) ?: picture
        file.outputStream().use { plain.compress(Bitmap.CompressFormat.PNG, 100, it) }
        FileProvider.getUriForFile(context, "${context.packageName}.fileProvider", file)
    }
    val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // Not newUri(): that one looks the type up on disk.
    send.clipData = ClipData(title, arrayOf("image/png"), ClipData.Item(uri))
    context.startActivity(Intent.createChooser(send, title))
}

// ----------------------------------------------------------------------

@Composable
private fun Collage(covers: List<String>, active: Boolean) {
    if (covers.isEmpty()) return
    val places = when (covers.size) {
        1 -> listOf(Triple(0.dp, 0.dp, 0f))
        2 -> listOf(Triple(0.dp, 0.dp, -7f), Triple(110.dp, 34.dp, 6f))
        else -> listOf(Triple(0.dp, 16.dp, -9f), Triple(142.dp, 0.dp, 8f), Triple(72.dp, 72.dp, -2f))
    }
    Box(Modifier.padding(bottom = 36.dp).height(if (covers.size < 3) 200.dp else 236.dp).fillMaxWidth()) {
        covers.zip(places).forEachIndexed { i, (cover, place) ->
            Reveal(active, i, Modifier.offset(place.first, place.second)) {
                Art(cover, 156.dp, 12.dp, Modifier.rotate(place.third))
            }
        }
    }
}

@Composable
private fun Art(uri: String?, size: Dp, corner: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size).clip(RoundedCornerShape(corner)).background(Color.White.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Default.MusicNote, contentDescription = null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(size / 3))
        if (uri != null) AsyncImage(model = uri, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun Hours(byHour: IntArray, part: DayPart) {
    val max = byHour.max().coerceAtLeast(1)
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().height(140.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
            byHour.forEachIndexed { h, n ->
                Box(
                    Modifier.weight(1f).fillMaxHeight((n.toFloat() / max).coerceAtLeast(0.03f)).clip(RoundedCornerShape(3.dp))
                        .background(Color.White.copy(alpha = if (part.has(h)) 1f else 0.35f)),
                )
            }
        }
        Row(Modifier.fillMaxWidth()) {
            listOf(0, 6, 12, 18).forEach { Text(hourName(context, it), style = RowSub, modifier = Modifier.weight(1f)) }
        }
    }
}

/** 22 → "10 PM" or "22:00", whichever the phone uses. */
private fun hourName(context: Context, hour: Int): String {
    val pattern = if (android.text.format.DateFormat.is24HourFormat(context)) "H:mm" else "h a"
    val at = java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, hour); set(java.util.Calendar.MINUTE, 0) }
    return SimpleDateFormat(pattern, Locale.getDefault()).format(at.time)
}

/** Slides in, one [step] after the other, each time its card comes up. */
@Composable
private fun Reveal(active: Boolean, step: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(active) {
        if (active) shown.animateTo(1f, tween(420, delayMillis = 90 * step, easing = FastOutSlowInEasing)) else shown.snapTo(0f)
    }
    Box(modifier.graphicsLayer { alpha = shown.value; translationY = (1f - shown.value) * 28.dp.toPx() }) { content() }
}

@Composable
private fun CountUp(target: Long, active: Boolean, content: @Composable (Long) -> Unit) {
    val at = remember(target) { Animatable(0f) }
    LaunchedEffect(active, target) {
        if (active) at.animateTo(1f, tween(1_100, easing = FastOutSlowInEasing)) else at.snapTo(0f)
    }
    content((target * at.value.toDouble()).roundToInt().toLong())
}

@Composable
private fun whiteButton() = ButtonDefaults.buttonColors(
    containerColor = Color.White, contentColor = Color(0xFF17102B),
    disabledContainerColor = Color.White.copy(alpha = 0.5f), disabledContentColor = Color(0xFF17102B),
)

private const val CARD_MS = 7_000

/** Top and bottom colour of each card, in turn. White text is readable on all of them. */
private val GROUNDS = listOf(
    Color(0xFF5B2BE0) to Color(0xFF12052E),
    Color(0xFF0B7A4B) to Color(0xFF03170F),
    Color(0xFFC2410C) to Color(0xFF2A0D02),
    Color(0xFF1463D8) to Color(0xFF051431),
    Color(0xFFC2185B) to Color(0xFF2B0514),
    Color(0xFF0B7285) to Color(0xFF021B20),
)

private val Giant = TextStyle(color = Color.White, fontSize = 92.sp, lineHeight = 96.sp, fontWeight = FontWeight.Black, letterSpacing = (-3).sp)
private val Huge = TextStyle(color = Color.White, fontSize = 48.sp, lineHeight = 52.sp, fontWeight = FontWeight.Black, letterSpacing = (-1).sp)
private val Big = TextStyle(color = Color.White, fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp)
private val Lead = TextStyle(color = Color.White, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
private val Sub = TextStyle(color = Color.White.copy(alpha = 0.85f), fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium)
private val Rank = TextStyle(color = Color.White, fontSize = 24.sp, lineHeight = 28.sp, fontWeight = FontWeight.Black)
private val RowTitle = TextStyle(color = Color.White, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold)
private val RowSub = TextStyle(color = Color.White.copy(alpha = 0.8f), fontSize = 14.sp, lineHeight = 18.sp)
private val Small = TextStyle(color = Color.White, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
