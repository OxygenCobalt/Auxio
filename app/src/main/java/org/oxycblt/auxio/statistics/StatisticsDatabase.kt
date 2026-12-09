/*
 * Copyright (c) 2026 Auxio Project
 * StatisticsDatabase.kt is part of Auxio.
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

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.RoomDatabase
import androidx.room.Transaction

@Entity(tableName = "statistics_sessions")
data class StatisticsSessionEntity(
    @PrimaryKey
    @ColumnInfo(name = "session_id")
    val sessionId: String,
    @ColumnInfo(name = "start_date") val startDate: String,
    @ColumnInfo(name = "start_timestamp_unix") val startTimestampUnix: Long,
    val active: Boolean,
    @ColumnInfo(name = "total_time") val totalTime: Long,
    @ColumnInfo(name = "total_time_human") val totalTimeHuman: String? = null,
    @ColumnInfo(name = "action_count") val actionCount: Int = 0,
    @ColumnInfo(name = "app_version") val appVersion: String? = null,
    @ColumnInfo(name = "end_date") val endDate: String? = null,
    @ColumnInfo(name = "end_timestamp_unix") val endTimestampUnix: Long? = null,
    @ColumnInfo(name = "end_reason") val endReason: String? = null,
)

@Entity(
    tableName = "statistics_actions",
    foreignKeys = [
        ForeignKey(
            entity = StatisticsSessionEntity::class,
            parentColumns = ["session_id"],
            childColumns = ["session_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["session_id", "sequence"], unique = true),
        Index(value = ["timestamp_unix"]),
    ],
)
data class StatisticsActionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "session_id") val sessionId: String,
    val sequence: Int,
    val type: String,
    val timestamp: String,
    @ColumnInfo(name = "timestamp_unix") val timestampUnix: Long,
    val payload: String,
)

data class StatisticsSessionWithActions(
    @Embedded val session: StatisticsSessionEntity,
    @Relation(
        parentColumn = "session_id",
        entityColumn = "session_id",
    )
    val actions: List<StatisticsActionEntity>,
)

@Database(
    entities = [StatisticsSessionEntity::class, StatisticsActionEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class StatisticsDatabase : RoomDatabase() {
    abstract fun statisticsDao(): StatisticsDao
}

@Dao
interface StatisticsDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSession(session: StatisticsSessionEntity)

    @Transaction
    suspend fun insertSessionAfterRecovery(
        session: StatisticsSessionEntity,
        endDate: String,
        endTimestampUnix: Long,
    ) {
        closeAbandonedSessions(endDate, endTimestampUnix)
        insertSession(session)
    }

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAction(action: StatisticsActionEntity)

    @Query(
        "UPDATE statistics_sessions SET action_count = action_count + 1 WHERE session_id = :sessionId",
    )
    suspend fun incrementActionCount(sessionId: String)

    @Transaction
    suspend fun recordAction(action: StatisticsActionEntity) {
        insertAction(action)
        incrementActionCount(action.sessionId)
    }

    @Query(
        """
        UPDATE statistics_sessions
        SET active = 0,
                total_time = :totalTime,
                end_date = :endDate,
                end_timestamp_unix = :endTimestampUnix,
                end_reason = :endReason
        WHERE session_id = :sessionId AND active = 1
        """,
    )
    suspend fun closeSession(
        sessionId: String,
        totalTime: Long,
        endDate: String,
        endTimestampUnix: Long,
        endReason: String,
    )

    @Query(
        """
        UPDATE statistics_sessions
        SET active = 0,
                total_time = max(0, :endTimestampUnix - start_timestamp_unix),
                end_date = :endDate,
                end_timestamp_unix = :endTimestampUnix,
                end_reason = 'process-restart'
        WHERE active = 1
        """,
    )
    suspend fun closeAbandonedSessions(endDate: String, endTimestampUnix: Long)

    @Query("SELECT * FROM statistics_sessions WHERE session_id = :sessionId")
    suspend fun getSession(sessionId: String): StatisticsSessionEntity?

    @Query("SELECT * FROM statistics_sessions ORDER BY start_timestamp_unix DESC")
    suspend fun getSessions(): List<StatisticsSessionEntity>

    @Transaction
    @Query("SELECT * FROM statistics_sessions ORDER BY start_timestamp_unix DESC")
    suspend fun getSessionLogs(): List<StatisticsSessionWithActions>

    @Query(
        "SELECT * FROM statistics_actions WHERE session_id = :sessionId ORDER BY sequence ASC",
    )
    suspend fun getActions(sessionId: String): List<StatisticsActionEntity>
}
