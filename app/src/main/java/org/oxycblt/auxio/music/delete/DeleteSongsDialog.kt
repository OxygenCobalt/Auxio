/*
 * Copyright (c) 2026 Auxio Project
 * DeleteSongsDialog.kt is part of Auxio.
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

import android.content.DialogInterface
import android.os.Bundle
import android.text.format.Formatter
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.activityViewModels
import dagger.hilt.android.AndroidEntryPoint
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogDeletePlaylistBinding
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.ui.ViewBindingMaterialDialogFragment
import org.oxycblt.auxio.util.getPlural
import org.oxycblt.musikr.Song

/**
 * Asks the user to confirm permanently deleting [Song] files from their device. Reads its songs
 * from [DeleteViewModel.confirming] so it survives configuration changes.
 *
 * @author Bharath (Bharathsencha)
 */
@AndroidEntryPoint
class DeleteSongsDialog : ViewBindingMaterialDialogFragment<DialogDeletePlaylistBinding>() {
    private val deleteModel: DeleteViewModel by activityViewModels()

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        builder
            .setTitle(R.string.lbl_confirm_delete_songs)
            .setPositiveButton(R.string.lbl_delete) { _, _ -> deleteModel.confirm() }
            .setNegativeButton(R.string.lbl_cancel) { _, _ -> deleteModel.cancelConfirm() }
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogDeletePlaylistBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: DialogDeletePlaylistBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)
        val songs = deleteModel.confirming.value
        if (songs.isNullOrEmpty()) {
            dismissAllowingStateLoss()
            return
        }
        val context = requireContext()
        val size = Formatter.formatFileSize(context, songs.sumOf { it.size })
        binding.deletionInfo.text =
            if (songs.size == 1) {
                getString(R.string.fmt_delete_song_info, songs[0].name.resolve(context), size)
            } else {
                getString(
                    R.string.fmt_delete_songs_info,
                    context.getPlural(R.plurals.fmt_song_count, songs.size),
                    size,
                )
            }
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)
        deleteModel.cancelConfirm()
    }

    companion object {
        const val TAG = "DeleteSongsDialog"
    }
}
