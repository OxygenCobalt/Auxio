/*
 * Copyright (c) 2026 Auxio Project
 * DeleteViewModel.kt is part of Auxio.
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
 
package org.oxycblt.auxio.music.delete

import android.Manifest
import android.app.RecoverableSecurityException
import android.content.ContentResolver
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.playback.state.PlaybackStateManager
import org.oxycblt.auxio.util.Event
import org.oxycblt.auxio.util.MutableEvent
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * Drives the deletion of [Song] files from the device.
 *
 * The flow is: [delete] -> (optional in-app confirmation via [confirming]) -> [confirm] -> files in
 * folder (SAF) locations are deleted directly, while MediaStore files go through the system
 * deletion prompt (Android 11+) or the legacy storage permission (Android 10 and below). The UI
 * services [action] requests and reports back through [onSystemRequestResult] and
 * [onPermissionResult]. When everything is done, deleted songs are dropped from the queue, the
 * library is reloaded and a [DeleteResult] is posted to [result].
 *
 * All state lives here so that it survives configuration changes while system dialogs are open.
 *
 * @author Bharath (Bharathsencha)
 */
@HiltViewModel
class DeleteViewModel
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val musicRepository: MusicRepository,
    private val playbackManager: PlaybackStateManager,
) : ViewModel() {
    private val resolver: ContentResolver = context.contentResolver

    /** Songs awaiting the in-app confirmation dialog, or null if there is none. */
    val confirming: StateFlow<List<Song>?>
        field = MutableStateFlow<List<Song>?>(null)

    /** A request the UI must service (system prompt or permission). */
    val action: Event<DeleteAction>
        field = MutableEvent<DeleteAction>()

    /** The outcome of a finished deletion, to be shown to the user. */
    val result: Event<DeleteResult>
        field = MutableEvent<DeleteResult>()

    /**
     * Fired once a deletion started from the multi-select UI actually deleted something, so the
     * selection can be cleared. On cancel the selection is left as-is.
     */
    val selectionDone: Event<Unit>
        field = MutableEvent<Unit>()

    /** Whether the songs awaiting confirmation came from the multi-select UI. */
    private var confirmingFromSelection = false

    /** Songs currently being worked on. Null when idle. */
    private var job: Job? = null

    private class Job(
        /** All songs the user asked to delete. */
        val requested: List<Song>,
        /** Whether this deletion was started from the multi-select UI. */
        val fromSelection: Boolean,
        /** MediaStore songs that still need to be handled. */
        var pendingMediaStore: List<Song>,
        val deleted: MutableSet<Music.UID> = mutableSetOf(),
        var failed: Int = 0,
        var cancelled: Boolean = false,
    )

    /**
     * Begin deleting the given songs. Shows an in-app confirmation unless the system will show its
     * own one for every file anyway.
     */
    fun delete(songs: Collection<Song>, fromSelection: Boolean = false) {
        val distinct = songs.distinctBy { it.uid }
        if (distinct.isEmpty() || job != null) {
            L.d("Ignoring delete request [empty=${distinct.isEmpty()}, busy=${job != null}]")
            return
        }
        val systemWillPrompt =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && distinct.all { it.isMediaStore() }
        if (systemWillPrompt) {
            L.d("Deleting ${distinct.size} songs, deferring confirmation to system")
            start(distinct, fromSelection)
        } else {
            L.d("Confirming deletion of ${distinct.size} songs")
            confirmingFromSelection = fromSelection
            confirming.value = distinct
        }
    }

    /** The user accepted the in-app confirmation dialog. */
    fun confirm() {
        val songs = confirming.value ?: return
        confirming.value = null
        start(songs, confirmingFromSelection)
    }

    /** The user dismissed the in-app confirmation dialog. */
    fun cancelConfirm() {
        confirming.value = null
    }

    private fun start(songs: List<Song>, fromSelection: Boolean) {
        val (mediaStore, documents) = songs.partition { it.isMediaStore() }
        val job = Job(songs, fromSelection, mediaStore)
        this.job = job
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                for (song in documents) {
                    if (deleteDocument(song)) job.deleted.add(song.uid) else job.failed++
                }
            }
            continueMediaStore()
        }
    }

    /** Process the remaining MediaStore songs of the current job, or finish it. */
    private suspend fun continueMediaStore() {
        val job = job ?: return
        if (job.pendingMediaStore.isEmpty() || job.cancelled) {
            finish()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // One system prompt covers every file.
            val request =
                try {
                    MediaStore.createDeleteRequest(resolver, job.pendingMediaStore.map { it.uri })
                } catch (e: Exception) {
                    L.e("Unable to create delete request: $e")
                    job.failed += job.pendingMediaStore.size
                    job.pendingMediaStore = listOf()
                    finish()
                    return
                }
            action.put(DeleteAction.SystemRequest(request.intentSender))
            return
        }

        // Android 10 and below: the legacy write permission lets us delete through MediaStore.
        if (!hasLegacyWritePermission()) {
            action.put(DeleteAction.RequestPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE))
            return
        }

        val needsUserAction =
            withContext(Dispatchers.IO) {
                while (job.pendingMediaStore.isNotEmpty()) {
                    val song = job.pendingMediaStore.first()
                    try {
                        if (resolver.delete(song.uri, null, null) > 0 || !song.exists()) {
                            job.deleted.add(song.uid)
                        } else {
                            job.failed++
                        }
                    } catch (e: SecurityException) {
                        if (
                            Build.VERSION.SDK_INT == Build.VERSION_CODES.Q &&
                                e is RecoverableSecurityException
                        ) {
                            // Scoped storage on Android 10: ask the user for this specific file,
                            // then retry it.
                            return@withContext e.userAction.actionIntent.intentSender
                        }
                        L.e("Unable to delete $song: $e")
                        job.failed++
                    } catch (e: Exception) {
                        L.e("Unable to delete $song: $e")
                        job.failed++
                    }
                    job.pendingMediaStore = job.pendingMediaStore.drop(1)
                }
                null
            }

        if (needsUserAction != null) {
            action.put(DeleteAction.SystemRequest(needsUserAction))
        } else {
            finish()
        }
    }

    /** The UI reports how the system prompt from [DeleteAction.SystemRequest] went. */
    fun onSystemRequestResult(approved: Boolean) {
        val job = job ?: return
        viewModelScope.launch {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // createDeleteRequest has already deleted the files if approved.
                if (approved) {
                    job.pendingMediaStore.forEach { job.deleted.add(it.uid) }
                } else {
                    job.cancelled = true
                }
                job.pendingMediaStore = listOf()
            } else if (!approved) {
                // Android 10 per-file grant was refused: stop here, keeping what was done.
                job.cancelled = true
                job.pendingMediaStore = listOf()
            }
            // If approved on Android 10, the same file is retried with the new grant.
            continueMediaStore()
        }
    }

    /** The UI reports how the permission request from [DeleteAction.RequestPermission] went. */
    fun onPermissionResult(granted: Boolean) {
        val job = job ?: return
        viewModelScope.launch {
            if (!granted) {
                L.d("Storage permission denied, aborting MediaStore deletions")
                job.failed += job.pendingMediaStore.size
                job.pendingMediaStore = listOf()
                job.cancelled = job.deleted.isEmpty()
                result.put(DeleteResult.PermissionDenied)
                finish(postResult = false)
                return@launch
            }
            continueMediaStore()
        }
    }

    private fun finish(postResult: Boolean = true) {
        val job = job ?: return
        this.job = null
        L.d("Deletion finished [deleted=${job.deleted.size}, failed=${job.failed}]")

        if (job.deleted.isNotEmpty()) {
            removeFromQueue(job.deleted)
            // Reload so that the deleted songs (and any now-empty albums, artists or genres)
            // disappear from every list, detail view and playlist.
            musicRepository.requestIndex(true)
            if (job.fromSelection) {
                selectionDone.put(Unit)
            }
        }

        if (!postResult) return
        if (job.deleted.isEmpty() && job.failed == 0) {
            // Nothing happened, i.e the user cancelled. Stay quiet.
            return
        }
        result.put(DeleteResult.Done(job.deleted.size, job.failed))
    }

    /** Drop deleted songs from the playback queue so the player never hits a missing file. */
    private fun removeFromQueue(deleted: Set<Music.UID>) {
        val queue = playbackManager.queue
        if (queue.isEmpty()) return
        if (queue.all { it.uid in deleted }) {
            L.d("Entire queue was deleted, ending session")
            playbackManager.endSession()
            return
        }
        // Remove from the back so that earlier indices stay valid.
        for (i in queue.indices.reversed()) {
            if (queue[i].uid in deleted) {
                playbackManager.removeQueueItem(i)
            }
        }
    }

    private fun Song.isMediaStore() = uri.authority == MediaStore.AUTHORITY

    private fun Song.exists() =
        try {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use {
                it.count > 0
            } ?: false
        } catch (e: Exception) {
            false
        }

    private fun deleteDocument(song: Song) =
        try {
            DocumentsContract.deleteDocument(resolver, song.uri)
        } catch (e: Exception) {
            L.e("Unable to delete document for $song: $e")
            false
        }

    private fun hasLegacyWritePermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
}

/** Something the UI must do on behalf of [DeleteViewModel]. */
sealed interface DeleteAction {
    /** Launch a system prompt and report back with [DeleteViewModel.onSystemRequestResult]. */
    data class SystemRequest(val intentSender: IntentSender) : DeleteAction

    /** Request a permission and report back with [DeleteViewModel.onPermissionResult]. */
    data class RequestPermission(val permission: String) : DeleteAction
}

/** The outcome of a deletion. */
sealed interface DeleteResult {
    data class Done(val deleted: Int, val failed: Int) : DeleteResult

    data object PermissionDenied : DeleteResult
}
