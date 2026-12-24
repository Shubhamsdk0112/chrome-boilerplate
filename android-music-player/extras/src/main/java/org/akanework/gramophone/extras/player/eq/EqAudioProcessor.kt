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

package org.akanework.gramophone.extras.player.eq

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/**
 * Headphone correction inside the player, after Gramophone's own volume
 * levelling. Always in the chain, so it can be switched while a song plays;
 * without a correction it hands the sound on unchanged.
 */
@OptIn(UnstableApi::class)
class EqAudioProcessor : BaseAudioProcessor() {

    private var stream: EqStream? = null
    private var streamFormat = AudioProcessor.AudioFormat.NOT_SET

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (pcm(inputAudioFormat.encoding) != null) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        // Songs that run into each other keep the same filters going.
        if (stream != null && streamFormat == inputAudioFormat) return
        streamFormat = inputAudioFormat
        stream = pcm(inputAudioFormat.encoding)?.let {
            EqStream(inputAudioFormat.sampleRate, inputAudioFormat.channelCount, it)
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        // The player also calls with nothing, and then input and output can be the very same empty buffer.
        if (!inputBuffer.hasRemaining()) return
        val output = replaceOutputBuffer(inputBuffer.remaining())
        stream?.process(inputBuffer, output, HeadphoneSound.profile) ?: output.put(inputBuffer)
        output.flip()
    }

    override fun onReset() {
        stream = null
        streamFormat = AudioProcessor.AudioFormat.NOT_SET
    }

    private fun pcm(encoding: Int): Pcm? = when (encoding) {
        C.ENCODING_PCM_16BIT -> Pcm.INT16
        C.ENCODING_PCM_24BIT -> Pcm.INT24
        C.ENCODING_PCM_32BIT -> Pcm.INT32
        C.ENCODING_PCM_FLOAT -> Pcm.FLOAT
        else -> null
    }
}
