/*
 * SPDX-FileCopyrightText: 2026 Taha Keleş
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.resolution

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import org.lineageos.settings.R

/** Cycles WQHD+ → FHD+ → Auto. */
class ResolutionTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        update()
    }

    override fun onClick() {
        super.onClick()
        val modes = ResolutionUtils.Mode.entries
        val next = modes[(ResolutionUtils.getMode(this).ordinal + 1) % modes.size]
        ResolutionUtils.setMode(this, next)
        update()
    }

    private fun update() {
        val tile = qsTile ?: return
        val mode = ResolutionUtils.getMode(this)
        tile.state = if (mode == ResolutionUtils.Mode.WQHD) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        tile.subtitle = getString(
            when (mode) {
                ResolutionUtils.Mode.WQHD -> R.string.resolution_wqhd_short
                ResolutionUtils.Mode.FHD -> R.string.resolution_fhd_short
                ResolutionUtils.Mode.AUTO -> R.string.resolution_auto
            }
        )
        tile.updateTile()
    }
}
