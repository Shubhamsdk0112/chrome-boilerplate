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

package org.akanework.gramophone.extras.podcast

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.core.content.edit
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.player.YouTubeStream
import java.io.File

/**
 * Where a podcast or audiobook in the queue has to be treated differently from
 * a song. Gramophone's player, service and strip ask here, see integrate.py.
 *
 * Main thread only, like the player, except for [restored].
 */
@OptIn(UnstableApi::class)
object EpisodeQueue {

    /** What the mediaId of every episode and part of a book starts with. */
    const val ID_PREFIX = "podcast:"
    /** In an item's extras: it plays a file on the phone. */
    private const val FROM_FILE = "extras_from_file"

    private const val AHEAD_MS = 30_000L
    private const val BACK_MS = 10_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val music = MusicModes()
    private var prefs: SharedPreferences? = null

    fun isEpisode(item: MediaItem?): Boolean = item?.mediaId?.startsWith(ID_PREFIX) == true

    fun guidOf(item: MediaItem?): String? = item?.takeIf(::isEpisode)?.mediaId?.removePrefix(ID_PREFIX)

    fun isFromFile(item: MediaItem?): Boolean = item?.mediaMetadata?.extras?.getBoolean(FROM_FILE) == true

    /** [item] playing its downloaded [file], or [episode] from the net when there is none. */
    fun source(item: MediaItem, episode: Episode, file: File?): MediaItem {
        val uri = file?.let(Uri::fromFile)
            ?: episode.videoId?.let(YouTubeStream::talk)
            ?: Uri.parse(PodcastSearch.Http.secure(episode.audioUrl))
        val metadata = item.mediaMetadata.buildUpon().setExtras(bundleOf(FROM_FILE to (file != null))).build()
        return item.buildUpon().setUri(uri).setMediaMetadata(metadata).build()
    }

    /**
     * The queue Gramophone kept while the app was closed, brought up to date.
     * It writes the place down when something is paused; [PodcastStore] also
     * knows of a jump after that. And what the queue would stream may have
     * been downloaded since, or the file it would play deleted.
     *
     * A queue that had [ended] starts over with the next "play". The player
     * can only do that with what it has opened, and it leaves a stream closed,
     * see [YouTubeStream.waitsForPlay]: that one stands at its start instead.
     */
    suspend fun restored(context: Context, kept: MediaItemsWithStartPosition, ended: Boolean): Restored {
        val queue = refreshed(context, kept)
        val item = queue.mediaItems.getOrNull(queue.startIndex)
        if (!YouTubeStream.waitsForPlay(item)) return Restored(queue, ended)
        val end = item?.mediaMetadata?.durationMs ?: Long.MAX_VALUE
        val over = ended || queue.startPositionMs >= end - 1000
        return Restored(if (over) MediaItemsWithStartPosition(queue.mediaItems, queue.startIndex, 0) else queue, ended = false)
    }

    class Restored(val queue: MediaItemsWithStartPosition, val ended: Boolean)

    private suspend fun refreshed(context: Context, queue: MediaItemsWithStartPosition): MediaItemsWithStartPosition {
        val current = guidOf(queue.mediaItems.getOrNull(queue.startIndex)) ?: return queue
        val store = PodcastStore.get(context)
        store.loaded.first { it }
        val items = withContext(Dispatchers.IO) {
            queue.mediaItems.map { item ->
                val episode = guidOf(item)?.let(store::episode) ?: return@map item
                source(item, episode, store.downloadedFile(episode.guid))
            }
        }
        return MediaItemsWithStartPosition(items, queue.startIndex, store.positions.value[current] ?: queue.startPositionMs)
    }

    /** Called once when the app starts: music may still have to get its shuffle and repeat back. */
    fun start(context: Context) {
        val app = context.applicationContext
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                prefs = app.getSharedPreferences("extras_podcasts", Context.MODE_PRIVATE)
                prefs?.getString("music_modes", null)
            }?.split(" ")
            if (saved != null && music.away == null) music.away = MusicModes.Modes(saved[0].toBoolean(), saved[1].toInt())
        }
    }

    // ------------------------------------------------------------------
    // "Next" and "previous" on headphones, in the notification, on the lock screen, in the car
    // ------------------------------------------------------------------

    /**
     * Goes 30 seconds ahead or 10 back if [command] is one of the buttons
     * around "play" and an episode is loaded; returns whether it did. "Next"
     * would leave the chapter, or wrap around to the first second of an
     * episode that is alone in its queue, and take the place in it along.
     */
    fun handle(player: Player, command: Int): Boolean {
        if (!isEpisode(player.currentMediaItem)) return false
        val step = when (command) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_FORWARD -> AHEAD_MS
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_BACK -> -BACK_MS
            else -> return false
        }
        // Before the player has opened the file, only the queue knows how long it is.
        val end = player.duration.takeIf { it > 0 } ?: player.mediaMetadata.durationMs ?: Long.MAX_VALUE
        player.seekTo((player.currentPosition + step).coerceIn(0, end))
        return true
    }

    /** The buttons around "play" outside the app while an episode is loaded, or null for music. */
    fun buttons(context: Context, item: MediaItem?): List<CommandButton>? {
        if (!isEpisode(item)) return null
        fun button(icon: Int, command: Int, text: Int) =
            CommandButton.Builder(icon).setPlayerCommand(command).setDisplayName(context.getString(text)).build()
        return listOf(
            button(CommandButton.ICON_SKIP_BACK_10, Player.COMMAND_SEEK_TO_PREVIOUS, R.string.episode_back),
            button(CommandButton.ICON_SKIP_FORWARD_30, Player.COMMAND_SEEK_TO_NEXT, R.string.episode_forward),
        )
    }

    /** The "next" button of Gramophone's strip says what it does. [icon] and [text] are what it has for music. */
    fun label(next: MaterialButton, item: MediaItem?, @DrawableRes icon: Int, @StringRes text: Int) {
        val ahead = isEpisode(item)
        next.setIconResource(if (ahead) CommandButton.getIconResIdForIconConstant(CommandButton.ICON_SKIP_FORWARD_30) else icon)
        next.contentDescription = next.context.getString(if (ahead) R.string.episode_forward else text)
        ViewCompat.setTooltipText(next, next.contentDescription)
    }

    // ------------------------------------------------------------------

    /** Shuffle and repeat for a new queue, see [MusicModes]; null to leave them alone. */
    fun modes(player: Player, items: List<MediaItem>, shuffle: Boolean?, repeat: Int?): MusicModes.Modes? {
        val before = music.away
        val now = MusicModes.Modes(player.shuffleModeEnabled, player.repeatMode)
        val modes = music.forQueue(isEpisode(items.firstOrNull()), now, shuffle, repeat)
        if (music.away != before) prefs?.edit { putString("music_modes", music.away?.let { "${it.shuffle} ${it.repeat}" }) }
        return modes
    }
}
