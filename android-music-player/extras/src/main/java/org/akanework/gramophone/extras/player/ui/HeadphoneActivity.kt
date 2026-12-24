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

import android.app.Activity
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.player.eq.HeadphoneList
import org.akanework.gramophone.extras.player.eq.HeadphoneProfile
import org.akanework.gramophone.extras.player.eq.HeadphoneSound
import org.akanework.gramophone.extras.ui.ExtrasTheme
import java.text.NumberFormat
import kotlin.math.ln
import kotlin.math.pow

/** Settings › Audio › Headphone sound. */
class HeadphoneActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { ExtrasTheme { HeadphoneScreen() } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HeadphoneScreen() {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val state by HeadphoneSound.state.collectAsStateWithLifecycle()
    val models by produceState<HeadphoneList?>(null) { value = HeadphoneSound.models(context) }
    val device = state.device
    val choice = state.current

    var query by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(query, models) {
        found = withContext(Dispatchers.Default) { models?.search(query).orEmpty() }
    }
    val suggestion by produceState<String?>(null, device, models) {
        value = withContext(Dispatchers.Default) { device?.name?.let { models?.suggest(it) } }
    }
    var changing by remember(device?.key, choice?.model) { mutableStateOf(false) }

    fun pick(model: String) {
        val line = models?.line(model) ?: return
        HeadphoneSound.choose(context, device ?: return, line)
        query = ""
        focus.clearFocus()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.eq_title)) },
                navigationIcon = {
                    IconButton(onClick = { (context as? Activity)?.finish() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
            )
        },
    ) { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(insets),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "intro") { Muted(stringResource(R.string.eq_intro)) }

            if (device == null) {
                item(key = "none") {
                    Panel {
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Headphones, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Column {
                                Text(stringResource(R.string.eq_connect_title), style = MaterialTheme.typography.titleMedium)
                                Muted(stringResource(R.string.eq_connect_body))
                            }
                        }
                    }
                }
            } else {
                item(key = "device") {
                    Panel {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    device.name ?: stringResource(R.string.eq_wired),
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Muted(choice?.model ?: stringResource(R.string.eq_no_model))
                            }
                            if (choice != null) {
                                Switch(checked = choice.on, onCheckedChange = { HeadphoneSound.setOn(context, device, it) })
                            }
                        }
                        if (choice != null) {
                            choice.profile?.let { Curve(it, faded = !choice.on) }
                            Muted(stringResource(R.string.eq_quieter))
                            Row {
                                TextButton(onClick = { changing = !changing }) { Text(stringResource(R.string.eq_change)) }
                                TextButton(onClick = { HeadphoneSound.forget(context, device) }) { Text(stringResource(R.string.eq_remove)) }
                            }
                        } else {
                            suggestion?.let { model ->
                                Button(onClick = { pick(model) }) { Text(stringResource(R.string.eq_use, model)) }
                            }
                        }
                    }
                }
                if (choice == null || changing) {
                    item(key = "search") {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text(stringResource(R.string.eq_search)) },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            trailingIcon = if (query.isEmpty()) null else {
                                { IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, contentDescription = null) } }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (query.isNotBlank() && models != null && found.isEmpty()) {
                        item(key = "nothing") { Muted(stringResource(R.string.eq_not_found)) }
                    }
                    items(found, key = { "model-$it" }) { model ->
                        Text(
                            model,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.fillMaxWidth().clickable { pick(model) }.padding(vertical = 8.dp, horizontal = 4.dp),
                        )
                    }
                }
            }

            val others = state.choices.filter { it.device.key != device?.key }
            if (others.isNotEmpty()) {
                item(key = "others") {
                    Text(
                        stringResource(R.string.eq_others),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                items(others, key = { "device-${it.device.key}" }) { other ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                other.device.name ?: stringResource(R.string.eq_wired),
                                style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Muted(other.model)
                        }
                        Switch(checked = other.on, onCheckedChange = { HeadphoneSound.setOn(context, other.device, it) })
                    }
                }
            }
            item(key = "credit") {
                val count = models?.size?.let { NumberFormat.getIntegerInstance().format(it) } ?: "6,000"
                Muted(stringResource(R.string.eq_credit, count), Modifier.padding(top = 12.dp))
            }
        }
    }
}

@Composable
private fun Panel(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() } }
}

@Composable
private fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

/** What the correction does, bass on the left, treble on the right. */
@Composable
private fun Curve(profile: HeadphoneProfile, faded: Boolean) {
    val line = if (faded) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val points = remember(profile) {
        (0..STEPS).map { i -> profile.gainAt(LOW_HZ * (HIGH_HZ / LOW_HZ).pow(i.toDouble() / STEPS)).toFloat() }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.fillMaxWidth().height(96.dp)) {
            fun y(db: Float) = size.height * (0.5f - db.coerceIn(-RANGE_DB, RANGE_DB) / (2 * RANGE_DB))
            drawLine(grid, Offset(0f, y(0f)), Offset(size.width, y(0f)), 1.dp.toPx())
            for (hz in listOf(100.0, 1_000.0, 10_000.0)) {
                val x = size.width * (ln(hz / LOW_HZ) / ln(HIGH_HZ / LOW_HZ)).toFloat()
                drawLine(grid.copy(alpha = 0.5f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
            }
            val path = Path()
            points.forEachIndexed { i, db ->
                val x = size.width * i / STEPS
                if (i == 0) path.moveTo(x, y(db)) else path.lineTo(x, y(db))
            }
            drawPath(path, line, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
        }
        Row {
            Muted(stringResource(R.string.eq_bass), Modifier.weight(1f))
            Muted(stringResource(R.string.eq_treble))
        }
    }
}

private const val STEPS = 120
private const val LOW_HZ = 20.0
private const val HIGH_HZ = 20_000.0
private const val RANGE_DB = 12f
