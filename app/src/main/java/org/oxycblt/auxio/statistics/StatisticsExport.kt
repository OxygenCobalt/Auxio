/*
 * Copyright (c) 2026 Auxio Project
 * StatisticsExport.kt is part of Auxio.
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

import org.json.JSONArray
import org.json.JSONObject

object StatisticsExport {
    fun toSessionLog(sessions: List<LoadedStatisticsSession>): String =
        JSONObject()
            .put(
                "sessions",
                JSONArray().apply {
                    sessions.forEach { loaded ->
                        put(
                            JSONObject()
                                .put("start_date", loaded.session.startDate)
                                .put("start_timestamp_unix", loaded.session.startTimestampUnix)
                                .put("active", loaded.session.active)
                                .put("total_time", loaded.session.totalTime)
                                .put("action_count", loaded.session.actionCount)
                                .put("end_date", loaded.session.endDate)
                                .put("end_timestamp_unix", loaded.session.endTimestampUnix)
                                .put("end_reason", loaded.session.endReason)
                                .put(
                                    "performed_actions",
                                    JSONArray().apply {
                                        loaded.actions.forEach { put(JSONObject(it.payload)) }
                                    },
                                ),
                        )
                    }
                },
            )
            .toString(2)
}
