/*
 * SPDX-FileCopyrightText: 2026 Taha Keleş
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.gamepanel.ui

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lineageos.settings.R
import org.lineageos.settings.gamepanel.GamePanelPrefs
import org.lineageos.settings.ui.ExpressiveFooter
import org.lineageos.settings.ui.ExpressiveGroup
import org.lineageos.settings.ui.ExpressiveScaffold
import org.lineageos.settings.ui.ExpressiveScreen
import org.lineageos.settings.ui.ExpressiveSwitchRow

private class LaunchableApp(val pkg: String, val label: String, val icon: androidx.compose.ui.graphics.ImageBitmap)

@Composable
fun GamePanelScreen(onBackPressed: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { GamePanelPrefs.getInstance(context) }

    var enabled by remember { mutableStateOf(prefs.isEnabled) }
    var onRight by remember { mutableStateOf(prefs.handleOnRight) }
    var favorites by remember { mutableStateOf(prefs.favorites) }
    var theme by remember { mutableStateOf(prefs.theme) }
    var startSmall by remember { mutableStateOf(prefs.floatingStartsSmall) }

    val apps by produceState(emptyList<LaunchableApp>()) {
        value = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val iconPx = (40 * context.resources.displayMetrics.density).toInt()
            pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0,
            )
                .map { it.activityInfo.applicationInfo }
                .distinctBy { it.packageName }
                .filter { it.packageName != context.packageName && !prefs.isGame(it.packageName) }
                .map {
                    LaunchableApp(
                        it.packageName,
                        pm.getApplicationLabel(it).toString(),
                        pm.getApplicationIcon(it).toBitmap(iconPx, iconPx).asImageBitmap(),
                    )
                }
                .sortedBy { it.label.lowercase() }
        }
    }

    ExpressiveScaffold(
        title = stringResource(R.string.game_panel_title),
        onBack = onBackPressed,
    ) { padding ->
        ExpressiveScreen(modifier = Modifier.padding(padding)) {
            ExpressiveGroup(title = "") {
                item {
                    ExpressiveSwitchRow(
                        titleText = stringResource(R.string.game_panel_enable),
                        summaryText = stringResource(R.string.game_panel_summary),
                        isChecked = enabled,
                        onChange = {
                            enabled = it
                            prefs.isEnabled = it
                        },
                    )
                }
                item {
                    ExpressiveSwitchRow(
                        titleText = stringResource(R.string.game_panel_right_edge),
                        summaryText = stringResource(
                            if (onRight) R.string.game_panel_right_edge_on else R.string.game_panel_right_edge_off,
                        ),
                        isChecked = onRight,
                        isEnabled = enabled,
                        onChange = {
                            onRight = it
                            prefs.handleOnRight = it
                        },
                    )
                }
            }

            ExpressiveGroup(title = stringResource(R.string.game_panel_theme)) {
                item {
                    ThemePicker(theme) {
                        theme = it
                        prefs.theme = it
                    }
                }
            }

            if (apps.isNotEmpty()) {
                ExpressiveGroup(title = stringResource(R.string.game_panel_apps)) {
                    item {
                        ExpressiveSwitchRow(
                            titleText = stringResource(R.string.game_panel_start_small),
                            summaryText = stringResource(R.string.game_panel_start_small_summary),
                            isChecked = startSmall,
                            isEnabled = enabled,
                            onChange = {
                                startSmall = it
                                prefs.floatingStartsSmall = it
                            },
                        )
                    }
                    apps.forEach { app ->
                        item {
                            ExpressiveSwitchRow(
                                titleText = app.label,
                                summaryText = null,
                                isChecked = app.pkg in favorites,
                                isEnabled = enabled,
                                leading = {
                                    Image(
                                        app.icon,
                                        contentDescription = null,
                                        modifier = Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)),
                                    )
                                },
                                onChange = { checked ->
                                    favorites = if (checked) favorites + app.pkg else favorites - app.pkg
                                    prefs.favorites = favorites
                                },
                            )
                        }
                    }
                }
            }

            ExpressiveFooter(stringResource(R.string.game_panel_gestures))
            ExpressiveFooter(stringResource(R.string.game_panel_footer))
        }
    }
}

/** One swatch per panel theme; the wallpaper theme shows the system's own accent colours. */
@Composable
private fun ThemePicker(selected: PanelTheme, onSelect: (PanelTheme) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.surfaceBright)
            .padding(vertical = 16.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        PanelTheme.entries.forEach { theme ->
            val on = theme == selected
            val fill = theme.swatch?.let { Brush.linearGradient(listOf(it, it)) }
                ?: Brush.sweepGradient(listOf(scheme.primary, scheme.tertiary, scheme.secondary, scheme.primary))
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(role = Role.RadioButton) { onSelect(theme) }
                    .padding(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .border(if (on) 3.dp else 0.dp, if (on) scheme.primary else Color.Transparent, CircleShape)
                        .padding(5.dp)
                        .clip(CircleShape)
                        .background(fill),
                )
                Text(
                    stringResource(theme.label),
                    fontSize = 12.sp,
                    color = if (on) scheme.onSurface else scheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}
