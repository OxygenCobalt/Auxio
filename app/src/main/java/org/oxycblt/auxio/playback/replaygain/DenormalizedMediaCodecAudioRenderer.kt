/*
 * Copyright (c) 2026 Auxio Project
 * DenormalizedMediaCodecAudioRenderer.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package org.oxycblt.auxio.playback.replaygain

import android.content.Context
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * Temporary [MediaCodecAudioRenderer] that disables system-level loudness normalization until I can
 * unify it with ReplayGain. Since I imagine people that are enough of an audiophile to use native
 * normalization will also use ReplayGain, this is just a graceful degredation until I can do
 * deep-level HQ playback work.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@OptIn(UnstableApi::class)
class DenormalizedMediaCodecAudioRenderer(
    context: Context,
    mediaCodecSelector: MediaCodecSelector,
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    audioSink: AudioSink,
) :
    MediaCodecAudioRenderer(
        context,
        MediaCodecAdapter.Factory.getDefault(context),
        mediaCodecSelector,
        false,
        eventHandler,
        eventListener,
        audioSink,
        // Disable API 35+ LoudnessCodecController so platform loudness updates do not
        // override KEY_AAC_DRC_TARGET_REFERENCE_LEVEL.
        null,
    ) {

    override fun getMediaFormat(
        format: Format,
        codecMimeType: String,
        codecMaxInputSize: Int,
        codecOperatingRate: Float,
    ): MediaFormat {
        val mediaFormat =
            super.getMediaFormat(format, codecMimeType, codecMaxInputSize, codecOperatingRate)
        if (codecMimeType == MediaFormat.MIMETYPE_AUDIO_AAC) {
            // Disable loudness normalization (and MPEG-4 DRC).
            mediaFormat.setInteger(MediaFormat.KEY_AAC_DRC_TARGET_REFERENCE_LEVEL, -1)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                // Also disable MPEG-D (xHE-AAC) dynamic range compression
                mediaFormat.setInteger(MediaFormat.KEY_AAC_DRC_EFFECT_TYPE, -1)
            }
        }
        return mediaFormat
    }
}
