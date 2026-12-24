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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.importer.YouTubeLink
import org.akanework.gramophone.extras.importer.YouTubeLinks
import org.akanework.gramophone.extras.youtube.YouTubeItem

/** The field on top of Podcasts and Audiobooks. */
@Composable
internal fun SearchBox(
    text: String,
    onText: (String) -> Unit,
    hint: String,
    /** Something is found or typed that the cross takes away. */
    clearable: Boolean,
    onClear: () -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = text,
        onValueChange = onText,
        placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Icon(Icons.Default.Search, contentDescription = null)
        },
        trailingIcon = {
            if (clearable) IconButton(onClick = onClear) { Icon(Icons.Default.Close, contentDescription = stringResource(R.string.books_search_clear)) }
        },
        singleLine = true,
        shape = RoundedCornerShape(28.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); onSearch() }),
        modifier = modifier.fillMaxWidth(),
    )
}

/** Opens the page of a pasted YouTube link. */
internal class LinkOpener(private val context: Context, private val book: Boolean) {

    /** A link to a video inside a playlist. It can mean either, so that is asked. */
    var unclear by mutableStateOf<YouTubeLink.VideoInPlaylist?>(null)
        private set

    /** False when [typed] is no link to a video or a playlist. */
    fun open(typed: String): Boolean {
        when (val link = YouTubeLinks.classify(YouTubeLinks.extractUrls(typed).firstOrNull() ?: return false)) {
            is YouTubeLink.Video -> page(YouTubeItem(link.videoId, ""))
            is YouTubeLink.Playlist -> page(YouTubeItem(link.listId, "", isPlaylist = true))
            is YouTubeLink.VideoInPlaylist -> unclear = link
            is YouTubeLink.Other -> return false
        }
        return true
    }

    fun answer(wholePlaylist: Boolean?) {
        val link = unclear ?: return
        unclear = null
        when (wholePlaylist) {
            true -> page(YouTubeItem(link.listId, "", isPlaylist = true))
            false -> page(YouTubeItem(link.videoId, ""))
            null -> Unit
        }
    }

    private fun page(item: YouTubeItem) = YouTubePageActivity.open(context, item, book)
}

@Composable
internal fun rememberLinkOpener(book: Boolean): LinkOpener {
    val context = LocalContext.current
    val opener = remember(context, book) { LinkOpener(context, book) }
    if (opener.unclear != null) AlertDialog(
        onDismissRequest = { opener.answer(null) },
        title = { Text(stringResource(R.string.youtube_link_title)) },
        text = {
            Column {
                listOf(true to R.string.youtube_link_playlist, false to R.string.youtube_link_video).forEach { (whole, label) ->
                    Text(
                        stringResource(label), style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { opener.answer(whole) }.padding(vertical = 14.dp, horizontal = 8.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { opener.answer(null) }) { Text(stringResource(android.R.string.cancel)) } },
    )
    return opener
}
