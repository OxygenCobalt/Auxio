/*
 * Copyright (c) 2026 Auxio Project
 * StatisticsStorageTest.kt is part of Auxio.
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

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StatisticsStorageTest {
    @Test
    fun actionJsonKeepsTemplateNamesAndUnknownFields() {
        val action =
            StatisticsAction(
                type = "future-action",
                timestamp = "2026-01-02T03:04:05Z",
                timestampUnix = 1767323045,
                fields =
                    mapOf(
                        "song-file" to "/music/example.flac",
                        "future_field" to mapOf("nested" to "preserved"),
                    ),
            )

        val json = JSONObject(action.toJson())

        assertEquals("future-action", json.getString("type"))
        assertEquals(1767323045L, json.getLong("timestamp_unix"))
        assertEquals("/music/example.flac", json.getString("song-file"))
        assertEquals("preserved", json.getJSONObject("future_field").getString("nested"))
    }

    @Test
    fun sessionExportMatchesTemplateShape() {
        val loaded =
            LoadedStatisticsSession(
                session =
                    StatisticsSessionEntity(
                        sessionId = "internal-session-id",
                        startDate = "2026-01-02T03:04:05Z",
                        startTimestampUnix = 1767323045,
                        active = false,
                        totalTime = 12,
                        actionCount = 1,
                        appVersion = "4.1.5",
                        endDate = "2026-01-02T03:04:17Z",
                        endTimestampUnix = 1767323057,
                        endReason = "ended",
                    ),
                actions = listOf(action("play-song", sequence = 1)),
            )

        val exported = JSONObject(StatisticsExport.toSessionLog(listOf(loaded)))
        val session = exported.getJSONArray("sessions").getJSONObject(0)
        val action = session.getJSONArray("performed_actions").getJSONObject(0)

        assertEquals(1, exported.getJSONArray("sessions").length())
        assertEquals(1767323045L, session.getLong("start_timestamp_unix"))
        assertEquals(12L, session.getLong("total_time"))
        assertEquals("2026-01-02T03:04:17Z", session.getString("end_date"))
        assertEquals("play-song", action.getString("type"))
        assertFalse(session.has("session_id"))
        assertFalse(session.has("app_version"))
    }

    @Test
    fun actionsAreStoredInSessionOrderAndCounted() = runBlocking {
        val database =
            Room.inMemoryDatabaseBuilder(
                    ApplicationProvider.getApplicationContext<Context>(),
                    StatisticsDatabase::class.java,
                )
                .allowMainThreadQueries()
                .build()

        try {
            val dao = database.statisticsDao()
            dao.insertSession(
                StatisticsSessionEntity(
                    sessionId = "session-1",
                    startDate = "2026-01-02T03:04:05Z",
                    startTimestampUnix = 1767323045,
                    active = true,
                    totalTime = 0,
                ),
            )
            dao.recordAction(action("pause-song", sequence = 1))
            dao.recordAction(action("resume-song", sequence = 2))

            val actions = dao.getActions("session-1")
            val session = dao.getSessions().single()
            val loadedSession = dao.getSessionLogs().single()

            assertEquals(listOf("pause-song", "resume-song"), actions.map { it.type })
            assertEquals(
                listOf("pause-song", "resume-song"),
                loadedSession.actions.sortedBy { it.sequence }.map { it.type },
            )
            assertEquals(2, session.actionCount)
            assertEquals("resume-song", JSONObject(actions.last().payload).getString("type"))

            dao.closeSession(
                sessionId = "session-1",
                totalTime = 12,
                endDate = "2026-01-02T03:04:17Z",
                endTimestampUnix = 1767323057,
                endReason = "ended",
            )

            assertFalse(dao.getSessions().single().active)
        } finally {
            database.close()
        }
    }

    private fun action(type: String, sequence: Int) =
        StatisticsActionEntity(
            sessionId = "session-1",
            sequence = sequence,
            type = type,
            timestamp = "2026-01-02T03:04:0${sequence}Z",
            timestampUnix = 1767323040L + sequence,
            payload =
                StatisticsAction(
                    type,
                    "2026-01-02T03:04:0${sequence}Z",
                    1767323040L + sequence,
                )
                    .toJson(),
        )
}
