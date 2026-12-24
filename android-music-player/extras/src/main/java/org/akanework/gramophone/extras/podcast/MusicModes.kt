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

/**
 * Shuffle and repeat are settings for music. A podcast or audiobook goes from
 * front to end: shuffled, the parts of a book would come in any order, and on
 * "repeat one" the first of them would never stop.
 *
 * So both are put away while an episode is loaded, and given back with the
 * next song.
 */
class MusicModes {

    /** [repeat] is one of Player.REPEAT_MODE_*, 0 is off. */
    data class Modes(val shuffle: Boolean, val repeat: Int)

    /** What music gets back, or null while nothing is put away. */
    var away: Modes? = null

    /**
     * What to set for a new queue, or null to leave both as they are, [now].
     * [shuffle] and [repeat] are what the queue itself asks for, if anything:
     * "Shuffle all" does, and the queue that comes back after a restart.
     */
    fun forQueue(isEpisode: Boolean, now: Modes, shuffle: Boolean?, repeat: Int?): Modes? {
        if (isEpisode) {
            // After a restart both are off because the episode had them off. That says nothing about music.
            val restored = now == OFF && shuffle != null && repeat != null
            if (away == null && !restored) away = now
            return OFF
        }
        val before = away ?: return null
        away = null
        // Turned on while the episode was loaded: whoever did it meant the music that comes now.
        return Modes(shuffle ?: (now.shuffle || before.shuffle), repeat ?: now.repeat.takeIf { it != 0 } ?: before.repeat)
    }

    companion object {
        val OFF = Modes(shuffle = false, repeat = 0)
    }
}
