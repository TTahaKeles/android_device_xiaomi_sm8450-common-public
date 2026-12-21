/*
 * SPDX-FileCopyrightText: 2026 Taha Keleş
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.resolution.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import org.lineageos.settings.R
import org.lineageos.settings.resolution.ResolutionTileService
import org.lineageos.settings.resolution.ResolutionUtils
import org.lineageos.settings.resolution.ResolutionUtils.Mode
import org.lineageos.settings.ui.ExpressiveFooter
import org.lineageos.settings.ui.ExpressiveGroup
import org.lineageos.settings.ui.ExpressiveIcon
import org.lineageos.settings.ui.ExpressiveRow
import org.lineageos.settings.ui.ExpressiveScaffold
import org.lineageos.settings.ui.ExpressiveScreen
import org.lineageos.settings.utils.TileUtils

@Composable
fun ResolutionScreen(onBackPressed: () -> Unit) {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(ResolutionUtils.getMode(context)) }

    val options = listOf(
        Triple(Mode.WQHD, R.string.resolution_wqhd, R.string.resolution_wqhd_summary),
        Triple(Mode.FHD, R.string.resolution_fhd, R.string.resolution_fhd_summary),
        Triple(Mode.AUTO, R.string.resolution_auto, R.string.resolution_auto_summary),
    )

    ExpressiveScaffold(
        title = stringResource(R.string.resolution_title),
        onBack = onBackPressed,
    ) { padding ->
        ExpressiveScreen(modifier = Modifier.padding(padding)) {
            ExpressiveGroup(title = "") {
                options.forEach { (option, title, summary) ->
                    item {
                        ExpressiveRow(
                            title = stringResource(title),
                            summary = stringResource(summary),
                            onClick = {
                                mode = option
                                ResolutionUtils.setMode(context, option)
                            },
                            trailing = { RadioButton(selected = mode == option, onClick = null) },
                        )
                    }
                }
            }
            ExpressiveGroup(title = "") {
                item {
                    ExpressiveRow(
                        title = stringResource(R.string.tile_add),
                        leading = { ExpressiveIcon(R.drawable.ic_resolution_tile) },
                        onClick = {
                            TileUtils.requestAddTileService(
                                context,
                                ResolutionTileService::class.java,
                                R.string.resolution_title,
                                R.drawable.ic_resolution_tile,
                            )
                        },
                    )
                }
            }
            ExpressiveFooter(stringResource(R.string.resolution_footer))
        }
    }
}
