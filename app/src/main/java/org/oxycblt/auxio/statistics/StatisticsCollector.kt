/*
 * Copyright (c) 2026 Auxio Project
 * StatisticsCollector.kt is part of Auxio.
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
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.oxycblt.auxio.BuildConfig
import org.oxycblt.auxio.playback.state.PlaybackCommand
import org.oxycblt.auxio.playback.state.PlaybackStateManager
import org.oxycblt.auxio.playback.state.Progression
import org.oxycblt.auxio.playback.state.QueueChange
import org.oxycblt.auxio.playback.state.RepeatMode
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name
import timber.log.Timber as L

@Singleton
class StatisticsCollector
@Inject
constructor(
    private val repository: StatisticsRepository,
    private val playbackManager: PlaybackStateManager,
) : PlaybackStateManager.Listener {
    private val errorHandler =
        CoroutineExceptionHandler { _, error ->
            L.e("Unable to persist playback statistics")
            L.e(error.stackTraceToString())
        }
    private val scope =
        CoroutineScope(
            SupervisorJob() + Dispatchers.IO.limitedParallelism(1) + errorHandler,
        )
    private val initialized = CompletableDeferred<Unit>()

    init {
        val now = System.currentTimeMillis()
        val recovery =
            scope.launch {
                repository.recoverActiveSessions(
                    endDate = Instant.ofEpochMilli(now).toString(),
                    endTimestampUnix = now / MILLIS_PER_SECOND,
                )
            }
        recovery.invokeOnCompletion { error ->
            if (error == null) {
                initialized.complete(Unit)
            } else {
                initialized.completeExceptionally(error)
            }
        }
    }

    private var sessionId: String? = null
    private var sessionStartTimestampUnix: Long = 0
    private var eventSequence = 0
    private var sessionEndReason = DEFAULT_END_REASON
    private var pendingPlaybackCommand: PlaybackCommand? = null
    private var currentSong: Song? = null
    private var currentQueue: List<Song> = emptyList()

    override fun onNewPlayback(
        parent: MusicParent?,
        queue: List<Song>,
        index: Int,
        isShuffled: Boolean,
    ) {
        currentQueue = queue
        currentSong = queue.getOrNull(index)

        val command = pendingPlaybackCommand ?: return
        pendingPlaybackCommand = null
        val song = currentSong ?: command.song ?: command.queue.firstOrNull()
        if (parent is Playlist) {
            val row = queue.indexOf(song).coerceAtLeast(0)
            record(
                StatisticsActionType.PLAY_PLAYLIST,
                mapOf(
                    "playlist" to parent.name.raw,
                    "row" to row,
                    "row_1based" to row + 1,
                    "track_count" to queue.size,
                ),
            )
        }
        recordSong(StatisticsActionType.PLAY_SONG, song, positionMs = 0)
    }

    override fun onQueueChanged(
        queue: List<Song>,
        index: Int,
        change: QueueChange,
    ) {
        currentQueue = queue
        currentSong = queue.getOrNull(index)
    }

    override fun onQueueReordered(queue: List<Song>, index: Int, isShuffled: Boolean) {
        currentQueue = queue
        currentSong = queue.getOrNull(index)
    }

    override fun onIndexMoved(index: Int) {
        currentSong = currentQueue.getOrNull(index)
    }

    override fun onProgressionChanged(progression: Progression) {
        if (progression.isPlaying && sessionId == null) {
            startSession()
            recordSong(
                StatisticsActionType.PLAY_SONG,
                currentSong,
                progression.calculateElapsedPositionMs(),
            )
        }
    }

    override fun onPlaybackRequested(command: PlaybackCommand) {
        pendingPlaybackCommand = command
        startSession()
    }

    override fun onPlayStateRequested(isPlaying: Boolean, wasPlaying: Boolean) {
        if (isPlaying) {
            startSession()
            recordSong(StatisticsActionType.RESUME_SONG, currentSong, currentPositionMs())
        } else if (wasPlaying) {
            recordSong(StatisticsActionType.PAUSE_SONG, currentSong, currentPositionMs())
        }
    }

    override fun onNavigationRequested(isNext: Boolean) {
        record(
            if (isNext) StatisticsActionType.NEXT_SONG else StatisticsActionType.PREV_SONG,
            mapOf(
                "song-file" to songFile(currentSong),
                "position" to currentPositionMs() / MILLIS_PER_SECOND,
                "playing" to playbackManager.progression.isPlaying,
            ),
        )
    }

    override fun onSeekRequested(fromMs: Long, toMs: Long) {
        record(
            StatisticsActionType.SEEK_SONG,
            mapOf(
                "song-file" to songFile(currentSong),
                "from" to fromMs / MILLIS_PER_SECOND,
                "to" to toMs / MILLIS_PER_SECOND,
                "offset" to (toMs - fromMs) / MILLIS_PER_SECOND,
                "player" to playerContext(),
            ),
        )
    }

    override fun onSongFinished() {
        val durationMs = currentSong?.durationMs
        recordSong(
            StatisticsActionType.FINISH_SONG,
            currentSong,
            durationMs ?: currentPositionMs(),
            mapOf("duration" to durationMs?.div(MILLIS_PER_SECOND)),
        )
    }

    override fun onSessionEnded() {
        val id = sessionId ?: return
        val now = System.currentTimeMillis()
        val endTimestampUnix = now / MILLIS_PER_SECOND
        recordSong(StatisticsActionType.STOP_SONG, currentSong, currentPositionMs())
        val totalTime = (endTimestampUnix - sessionStartTimestampUnix).coerceAtLeast(0)
        val endDate = Instant.ofEpochMilli(now).toString()
        val reason = sessionEndReason
        persist {
            repository.endSession(
                sessionId = id,
                totalTime = totalTime,
                endDate = endDate,
                endTimestampUnix = endTimestampUnix,
                endReason = reason,
            )
        }
        sessionId = null
        eventSequence = 0
        sessionEndReason = DEFAULT_END_REASON
    }

    fun onQuitRequested() {
        record(StatisticsActionType.QUIT, currentSongFields())
        sessionEndReason = StatisticsActionType.QUIT
    }

    private fun startSession() {
        if (sessionId != null) return

        val now = System.currentTimeMillis()
        val startTimestampUnix = now / MILLIS_PER_SECOND
        val id = UUID.randomUUID().toString()
        sessionId = id
        sessionStartTimestampUnix = startTimestampUnix
        eventSequence = 0
        sessionEndReason = DEFAULT_END_REASON
        persist {
            repository.startSession(
                StatisticsSessionEntity(
                    sessionId = id,
                    startDate = Instant.ofEpochMilli(now).toString(),
                    startTimestampUnix = startTimestampUnix,
                    active = true,
                    totalTime = 0,
                    appVersion = BuildConfig.VERSION_NAME,
                ),
            )
        }
    }

    private fun recordSong(
        type: String,
        song: Song?,
        positionMs: Long,
        extraFields: Map<String, Any?> = emptyMap(),
    ) {
        record(
            type,
            mapOf(
                "song-file" to songFile(song),
                "song" to song?.let(::songMetadata),
                "player" to playerContext(positionMs),
                "position" to positionMs / MILLIS_PER_SECOND,
            ) + extraFields,
        )
    }

    private fun record(type: String, fields: Map<String, Any?>) {
        val id = sessionId ?: return
        val action = StatisticsAction.now(type, fields)
        val sequence = eventSequence++
        persist { repository.recordAction(id, sequence, action) }
    }

    private fun persist(block: suspend () -> Unit) {
        scope.launch {
            initialized.await()
            block()
        }
    }

    private fun currentSongFields() =
        mapOf(
            "song-file" to songFile(currentSong),
            "position" to currentPositionMs() / MILLIS_PER_SECOND,
            "playing" to playbackManager.progression.isPlaying,
        )

    private fun currentPositionMs() =
        playbackManager.progression.calculateElapsedPositionMs().coerceAtLeast(0)

    private fun songFile(song: Song?): String? {
        if (song == null) return null
        val volumePath = song.path.volume.components?.unixString?.takeIf { it.isNotBlank() }
            ?: return song.uri.toString()
        val filePath = song.path.components.unixString
        return "/${volumePath.trim('/')}/${filePath.trim('/')}"
    }

    private fun playerContext(positionMs: Long = currentPositionMs()) =
        playbackManager.repeatMode.let { repeatMode ->
            JSONObject()
                .put(
                    "status",
                    if (playbackManager.progression.isPlaying) "playing" else "paused",
                )
                .put("position", positionMs / MILLIS_PER_SECOND)
                .put("repeat", repeatMode != RepeatMode.NONE)
                .put("repeat_current", repeatMode == RepeatMode.TRACK)
                .put("shuffle", if (playbackManager.isShuffled) "on" else "off")
        }

    private fun songMetadata(song: Song) =
        JSONObject()
            .put("file", songFile(song))
            .put("duration", song.durationMs / MILLIS_PER_SECOND)
            .put("duration_ms", song.durationMs)
            .put("bitrate", song.bitrateKbps * 1000)
            .put("bitrate_kbps", song.bitrateKbps)
            .put("codec", song.format.mimeType)
            .put("mtime", song.modifiedMs)
            .put("mtime_iso", Instant.ofEpochMilli(song.modifiedMs).toString())
            .put("tracknumber", song.track)
            .put("discnumber", song.disc?.number)
            .put("date", song.date?.year)
            .put(
                "replaygain",
                JSONObject()
                    .put("track_gain", song.replayGainAdjustment.track)
                    .put("album_gain", song.replayGainAdjustment.album)
                    .takeIf { it.length() > 0 },
            )
            .put(
                "artist",
                song.artists.mapNotNull { it.name.rawOrNull() }.joinToString(", ").takeIf {
                    it.isNotBlank()
                },
            )
            .put(
                "albumartist",
                song.album.artists.mapNotNull { it.name.rawOrNull() }.joinToString(", ").takeIf {
                    it.isNotBlank()
                },
            )
            .put("album", song.album.name.rawOrNull())
            .put(
                "genre",
                song.genres.mapNotNull { it.name.rawOrNull() }.joinToString(", ").takeIf {
                    it.isNotBlank()
                },
            )
            .put("title", song.name.raw)

    private fun Name.rawOrNull() = (this as? Name.Known)?.raw

    private companion object {
        const val MILLIS_PER_SECOND = 1000L
        const val DEFAULT_END_REASON = "ended"
    }
}
