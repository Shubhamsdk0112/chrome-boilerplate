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

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.importer.YouTubeSearch
import org.akanework.gramophone.extras.podcast.Cover
import org.akanework.gramophone.extras.podcast.clock
import org.akanework.gramophone.extras.ui.ProgressLine
import org.akanework.gramophone.extras.youtube.YouTubeItem

/** A video's wide picture, with its length or its number of parts in the corner. */
@Composable
internal fun VideoCover(
    url: String?,
    label: String?,
    modifier: Modifier = Modifier,
    corner: Dp = 8.dp,
    isPlaylist: Boolean = false,
    /** How far somebody is in it; drawn along the lower edge. */
    heard: Float = 0f,
) {
    Box(modifier.aspectRatio(16f / 9f).clip(RoundedCornerShape(corner))) {
        Cover(url, 160.dp, Modifier.fillMaxSize(), corner = 0.dp)
        if (!label.isNullOrEmpty()) Row(
            Modifier.align(Alignment.BottomEnd).padding(6.dp).background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(4.dp))
                .padding(horizontal = 5.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (isPlaylist) Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1)
        }
        if (heard > 0f) ProgressLine(heard, Modifier.align(Alignment.BottomCenter))
    }
}

/** A video or a playlist in a list of finds, with what there is to judge it by. */
@Composable
internal fun YouTubeRow(
    item: YouTubeItem,
    modifier: Modifier = Modifier,
    /** In place of views and age, for a playlist whose own page has been read. */
    facts: String? = null,
    onClick: () -> Unit,
) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        VideoCover(
            url = item.imageUrl,
            label = when {
                item.isPlaylist -> item.parts.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.books_part_count, it, it) }
                item.durationSec > 0 -> clock(item.durationSec * 1000L)
                else -> null
            },
            isPlaylist = item.isPlaylist,
            modifier = Modifier.width(144.dp),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val stats = facts ?: listOfNotNull(YouTubeSearch.formatViews(item.views), item.age).joinToString(" · ")
            if (stats.isNotEmpty()) Text(stats, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            item.channel?.let { ChannelLine(it, item.verified, quiet) }
        }
    }
}

@Composable
internal fun ChannelLine(channel: String, verified: Boolean, color: Color, more: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            channel, style = MaterialTheme.typography.bodySmall, color = color,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
        )
        if (verified) Icon(Icons.Default.CheckCircle, contentDescription = stringResource(R.string.youtube_verified), tint = color, modifier = Modifier.size(13.dp))
        if (more != null) Text("· $more", style = MaterialTheme.typography.bodySmall, color = color, maxLines = 1)
    }
}
