/*
 * Copyright (c) 2026 Auxio Project
 * StatisticsModels.kt is part of Auxio.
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

package org.oxycblt.auxio.statistics

import java.time.Instant
import org.json.JSONObject

object StatisticsActionType {
    const val PLAY_SONG = "play-song"
    const val RESUME_SONG = "resume-song"
    const val PAUSE_SONG = "pause-song"
    const val STOP_SONG = "stop-song"
    const val FINISH_SONG = "finish-song"
    const val SEEK_SONG = "seek-song"
    const val NEXT_SONG = "next-song"
    const val PREV_SONG = "prev-song"
    const val NEXT_ALBUM = "next-album"
    const val PREV_ALBUM = "prev-album"
    const val PLAY_PLAYLIST = "play-playlist"
    const val VOLUME = "volume"
    const val QUIT = "quit"
}

/** One event in a statistics session, retaining the template's JSON field names. */
data class StatisticsAction(
    val type: String,
    val timestamp: String,
    val timestampUnix: Long,
    val fields: Map<String, Any?> = emptyMap(),
) {
    fun toJson(): String =
        JSONObject()
            .put("type", type)
            .put("timestamp", timestamp)
            .put("timestamp_unix", timestampUnix)
            .apply {
                fields.forEach { (key, value) ->
                    if (value != null) {
                        put(key, JSONObject.wrap(value))
                    }
                }
            }
            .toString()

    companion object {
        fun now(type: String, fields: Map<String, Any?> = emptyMap()): StatisticsAction {
            val timestampMillis = System.currentTimeMillis()
            return StatisticsAction(
                type = type,
                timestamp = Instant.ofEpochMilli(timestampMillis).toString(),
                timestampUnix = timestampMillis / MILLIS_PER_SECOND,
                fields = fields,
            )
        }

        private const val MILLIS_PER_SECOND = 1000L
    }
}
