/*
 * Copyright (c) 2022 Auxio Project
 * ReplayGainAudioProcessor.kt is part of Auxio.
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

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Timeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import javax.inject.Inject
import kotlin.math.pow
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.playback.service.AuxioTag
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.tag.ReplayGainAdjustment
import timber.log.Timber as L

/**
 * An [AudioProcessor] that handles ReplayGain values and their amplification of the audio stream.
 * Instead of leveraging the volume attribute like other implementations, this system manipulates
 * the bitstream itself to modify the volume, which allows the use of positive ReplayGain values.
 *
 * Note: This audioprocessor requires [org.oxycblt.auxio.playback.service.ExoPlaybackStateHolder]'s
 * automatic [AuxioTag] application to function properly.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@OptIn(markerClass = [UnstableApi::class])
class ReplayGainAudioProcessor
@Inject
constructor(
    private val playbackSettings: PlaybackSettings,
) : BaseAudioProcessor(), PlaybackSettings.Listener {
    private var currentConfig: GainConfig? = null
    @Volatile private var currentVolume: Float = 1f
    private val gainLock = Any()
    private val period = Timeline.Period()
    private val window = Timeline.Window()

    fun attach() {
        playbackSettings.registerListener(this)
    }

    /** Remove this instance from the components required for it to function correctly. */
    fun release() {
        playbackSettings.unregisterListener(this)
    }

    // --- OVERRIDES ---

    override fun onReplayGainSettingsChanged() {
        synchronized(gainLock) {
            recomputeVolume()
        }
    }

    // --- REPLAYGAIN PARSING ---

    /**
     * Updates the volume adjustment based on the given [Format].
     *
     * @param song The [Format] of the currently playing track, or null if nothing is playing.
     */
    private fun recomputeVolume() {
        val config = currentConfig
        if (config?.gain == null) {
            L.d("No gain, disabling adjustment")
            currentVolume = 1f
            return
        }

        L.d("Applying ReplayGain adjustment ${config.gain}")

        val preAmp = playbackSettings.replayGainPreAmp

        // ReplayGain is configurable, so determine what to do based off of the mode.
        val resolvedAdjustment: Float? =
            when (playbackSettings.replayGainMode) {
                // User wants no adjustment.
                ReplayGainMode.OFF -> {
                    L.d("ReplayGain is off")
                    null
                }
                // User wants track gain to be preferred. Default to album gain only if
                // there is no track gain.
                ReplayGainMode.TRACK -> {
                    L.d("Using track strategy")
                    config.gain.track ?: config.gain.album
                }
                // User wants album gain to be preferred. Default to track gain only if
                // here is no album gain.
                ReplayGainMode.ALBUM -> {
                    L.d("Using album strategy")
                    config.gain.album ?: config.gain.track
                }
                // User wants album gain to be used when in an album, track gain otherwise.
                ReplayGainMode.DYNAMIC -> {
                    L.d("Using dynamic strategy")
                    config.gain.album?.takeIf {
                        config.dynamicQualified
                    } ?: config.gain.track
                }
            }

        val amplifiedAdjustment =
            if (resolvedAdjustment != null) {
                // Successfully resolved an adjustment, apply the corresponding pre-amp
                L.d("Applying with pre-amp")
                resolvedAdjustment + preAmp.with
            } else {
                // No adjustment found, use the corresponding user-defined pre-amp
                L.d("Applying without pre-amp")
                preAmp.without
            }

        L.d("Applying ReplayGain adjustment ${amplifiedAdjustment}db")

        // Final adjustment along the volume curve.
        currentVolume = 10f.pow(amplifiedAdjustment / 20f)
    }

    // --- AUDIO PROCESSOR IMPLEMENTATION ---

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        synchronized(gainLock) {
            val periodUid = streamMetadata.periodUid
            if (streamMetadata.timeline.isEmpty || periodUid == null) {
                currentConfig = null
                recomputeVolume()
                return // e.g. AudioProcessingPipeline.reset() passes StreamMetadata.DEFAULT
            }
            streamMetadata.timeline.getPeriodByUid(periodUid, period)
            streamMetadata.timeline.getWindow(period.windowIndex, window)
            val tag = window.mediaItem.localConfiguration?.tag as? AuxioTag
            if (tag == null) {
                currentConfig = null
                recomputeVolume()
                return
            }
            currentConfig =
                GainConfig(
                    gain = tag.song.replayGainAdjustment,
                    dynamicQualified = tag.parent is Album && tag.parent == tag.song.album,
                )
            recomputeVolume()
        }
    }

    override fun onConfigure(
        inputAudioFormat: AudioProcessor.AudioFormat,
    ): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) {
            // AudioProcessor is only provided 16-bit PCM audio data, so that's the only
            // encoding we need to check for.
            // TODO: Convert to a low-level audio processor capable of handling any kind of
            //  PCM data, once ExoPlayer can support it.
            return inputAudioFormat
        }

        throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val volume = currentVolume
        val pos = inputBuffer.position()
        val limit = inputBuffer.limit()
        val buffer = replaceOutputBuffer(limit - pos)

        if (volume == 1f) {
            // Nothing to adjust, just copy the audio data.
            // isActive is technically a much better way of doing a no-op like this, but since
            // the adjustment can change during playback I'm largely forced to do this.
            buffer.put(inputBuffer.slice())
        } else {
            for (i in pos until limit step 2) {
                // 16-bit PCM audio, deserialize a little-endian short.
                var sample = inputBuffer.getLeShort(i)
                // Ensure we clamp the values to the minimum and maximum values possible
                // for the encoding. This prevents issues where samples amplified beyond
                // 1 << 16 will end up becoming truncated during the conversion to a short,
                // resulting in popping.
                sample =
                    (sample * volume)
                        .toInt()
                        .coerceAtLeast(Short.MIN_VALUE.toInt())
                        .coerceAtMost(Short.MAX_VALUE.toInt())
                        .toShort()
                buffer.putLeShort(sample)
            }
        }

        inputBuffer.position(limit)
        buffer.flip()
    }

    override fun onReset() {
        super.onReset()
        synchronized(gainLock) {
            currentConfig = null
            recomputeVolume()
        }
    }

    /**
     * Always read a little-endian [Short] from the [ByteBuffer] at the given index.
     *
     * @param at The index to read the [Short] from.
     */
    private fun ByteBuffer.getLeShort(at: Int) =
        get(at + 1).toInt().shl(8).or(get(at).toInt().and(0xFF)).toShort()

    /**
     * Always write a little-endian [Short] at the end of the [ByteBuffer].
     *
     * @param short The [Short] to write.
     */
    private fun ByteBuffer.putLeShort(short: Short) {
        put(short.toByte())
        put(short.toInt().shr(8).toByte())
    }

    private data class GainConfig(
        val gain: ReplayGainAdjustment?,
        val dynamicQualified: Boolean,
    )
}
