/*
 * Copyright (c) 2026 Auxio Project
 * StatisticsRepository.kt is part of Auxio.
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
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

interface StatisticsRepository {
    suspend fun recoverActiveSessions(endDate: String, endTimestampUnix: Long)

    suspend fun startSession(session: StatisticsSessionEntity)

    suspend fun recordAction(sessionId: String, sequence: Int, action: StatisticsAction)

    suspend fun endSession(
        sessionId: String,
        totalTime: Long,
        endDate: String,
        endTimestampUnix: Long,
        endReason: String,
    )

    suspend fun getSessionLog(sessionId: String): LoadedStatisticsSession?

    suspend fun getSessionLogs(): List<LoadedStatisticsSession>

    suspend fun getSessions(): List<StatisticsSessionEntity>

    suspend fun getActions(sessionId: String): List<StatisticsActionEntity>
}

data class LoadedStatisticsSession(
    val session: StatisticsSessionEntity,
    val actions: List<StatisticsActionEntity>,
)

class StatisticsRepositoryImpl
@Inject
constructor(private val dao: StatisticsDao) : StatisticsRepository {
    override suspend fun recoverActiveSessions(endDate: String, endTimestampUnix: Long) {
        dao.closeAbandonedSessions(endDate, endTimestampUnix)
    }

    override suspend fun startSession(session: StatisticsSessionEntity) {
        val now = System.currentTimeMillis()
        dao.insertSessionAfterRecovery(
            session = session,
            endDate = Instant.ofEpochMilli(now).toString(),
            endTimestampUnix = now / MILLIS_PER_SECOND,
        )
    }

    override suspend fun recordAction(
        sessionId: String,
        sequence: Int,
        action: StatisticsAction,
    ) {
        dao.recordAction(
            StatisticsActionEntity(
                sessionId = sessionId,
                sequence = sequence,
                type = action.type,
                timestamp = action.timestamp,
                timestampUnix = action.timestampUnix,
                payload = action.toJson(),
            ),
        )
    }

    override suspend fun endSession(
        sessionId: String,
        totalTime: Long,
        endDate: String,
        endTimestampUnix: Long,
        endReason: String,
    ) {
        dao.closeSession(sessionId, totalTime, endDate, endTimestampUnix, endReason)
    }

    override suspend fun getSessionLog(sessionId: String): LoadedStatisticsSession? {
        val session = dao.getSession(sessionId) ?: return null
        return LoadedStatisticsSession(session, dao.getActions(sessionId))
    }

    override suspend fun getSessionLogs(): List<LoadedStatisticsSession> {
        return dao.getSessionLogs().map { loaded ->
            LoadedStatisticsSession(
                session = loaded.session,
                actions = loaded.actions.sortedBy { it.sequence },
            )
        }
    }

    override suspend fun getSessions() = dao.getSessions()

    override suspend fun getActions(sessionId: String) = dao.getActions(sessionId)

    private companion object {
        const val MILLIS_PER_SECOND = 1000L
    }
}

@Module
@InstallIn(SingletonComponent::class)
interface StatisticsModule {
    @Binds fun repository(repository: StatisticsRepositoryImpl): StatisticsRepository
}

@Module
@InstallIn(SingletonComponent::class)
class StatisticsRoomModule {
    @Singleton
    @Provides
    fun database(@ApplicationContext context: Context): StatisticsDatabase =
        Room.databaseBuilder(
                context.applicationContext,
                StatisticsDatabase::class.java,
                "statistics.db",
            )
            .build()

    @Provides fun dao(database: StatisticsDatabase) = database.statisticsDao()
}
