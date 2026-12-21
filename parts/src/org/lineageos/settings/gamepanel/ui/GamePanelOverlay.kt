/*
 * SPDX-FileCopyrightText: 2026 Taha Keleş
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.gamepanel.ui

import android.graphics.drawable.Drawable
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import org.lineageos.settings.R
import org.lineageos.settings.gamepanel.GamePanelService
import org.lineageos.settings.gamepanel.GameStats
import org.lineageos.settings.gamepanel.PlayMode

private val Numeric = TextStyle(fontFeatureSettings = "tnum")

/** The panel's own Material theme: the chosen palette over the system font. */
@Composable
private fun PanelMaterial(theme: PanelTheme, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme = remember(theme) { theme.colorScheme(context) }
    MaterialTheme(colorScheme = scheme, content = content)
}

// ---- Edge handle -------------------------------------------------------------------------------

/** Thin pill on the screen edge: swipe inward or tap to open, drag along the edge to move. */
@Composable
fun GamePanelHandle(
    onRight: Boolean,
    onOpen: () -> Unit,
    onMoveBy: (Float) -> Unit,
    onMoveEnd: () -> Unit,
) {
    val openDistance = with(LocalDensity.current) { 24.dp.toPx() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(onRight) {
                var inward = 0f
                var opened = false
                detectDragGestures(
                    onDragStart = { inward = 0f; opened = false },
                    onDragEnd = onMoveEnd,
                    onDragCancel = onMoveEnd,
                ) { change, drag ->
                    change.consume()
                    inward += if (onRight) -drag.x else drag.x
                    if (!opened && inward > openDistance) {
                        opened = true
                        onOpen()
                    } else if (abs(drag.y) > abs(drag.x)) {
                        onMoveBy(drag.y)
                    }
                }
            }
            .pointerInput(Unit) { detectTapGestures(onTap = { onOpen() }) },
        contentAlignment = if (onRight) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .width(5.dp)
                .height(60.dp)
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(listOf(Color(0x33FFFFFF), Color(0xB3FFFFFF), Color(0x33FFFFFF))),
                ),
        )
    }
}

// ---- Panel -------------------------------------------------------------------------------------

private enum class Tab(@StringRes val label: Int, val icon: ImageVector) {
    STATUS(R.string.game_panel_tab_status, PanelIcons.Chart),
    TOOLS(R.string.game_panel_tab_tools, PanelIcons.Tiles),
    WINDOWS(R.string.game_panel_tab_windows, PanelIcons.Window),
}

@Composable
fun GamePanelOverlay(
    service: GamePanelService,
    fromRight: Boolean,
    favorites: List<String>,
    onDismissed: () -> Unit,
) {
    val open by service.panelOpen.collectAsState()
    val visible = remember { MutableTransitionState(false) }
    visible.targetState = open

    // Remove the window once the exit animation has finished.
    LaunchedEffect(visible) {
        snapshotFlow { visible.isIdle && !visible.currentState && !visible.targetState }
            .first { it }
        onDismissed()
    }

    val scrim by animateFloatAsState(if (open) 0.32f else 0f, tween(220), label = "scrim")

    PanelMaterial(service.theme) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = scrim))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = service::closePanel,
                ),
            contentAlignment = if (fromRight) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            val landscape = maxWidth > maxHeight
            val width = (maxWidth - 24.dp).coerceAtMost(476.dp)
            AnimatedVisibility(
                visibleState = visible,
                enter = slideInHorizontally(spring(dampingRatio = 0.86f, stiffness = 420f)) {
                    if (fromRight) it else -it
                } + fadeIn(tween(160)),
                exit = slideOutHorizontally(tween(200)) { if (fromRight) it else -it } + fadeOut(tween(160)),
            ) {
                PanelSurface(service, favorites, width, landscape)
            }
        }
    }
}

@Composable
private fun PanelSurface(service: GamePanelService, favorites: List<String>, width: Dp, landscape: Boolean) {
    val c = MaterialTheme.colorScheme
    var tab by remember { mutableStateOf(Tab.STATUS) }
    val shape = RoundedCornerShape(28.dp)
    Row(
        modifier = Modifier
            .padding(12.dp)
            .width(width)
            .then(if (landscape) Modifier.fillMaxHeight() else Modifier.height(560.dp))
            .shadow(16.dp, shape)
            .clip(shape)
            .background(c.surface)
            // Taps inside the panel must not reach the scrim.
            .clickable(remember { MutableInteractionSource() }, indication = null) {},
    ) {
        NavRail(tab, onSelect = { tab = it }, onSettings = service::openSettings)
        Crossfade(tab, animationSpec = tween(180), label = "tab") { current ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 4.dp, top = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (current) {
                    Tab.STATUS -> StatusTab(service)
                    Tab.TOOLS -> ToolsTab(service)
                    Tab.WINDOWS -> WindowsTab(service, favorites)
                }
            }
        }
    }
}

@Composable
private fun NavRail(selected: Tab, onSelect: (Tab) -> Unit, onSettings: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.width(84.dp).fillMaxHeight().padding(top = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .padding(bottom = 6.dp)
                .size(56.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(c.primaryContainer)
                .clickable(role = Role.Button, onClick = onSettings),
            contentAlignment = Alignment.Center,
        ) {
            Icon(PanelIcons.Gear, stringResource(R.string.game_panel_settings), tint = c.onPrimaryContainer)
        }
        Tab.entries.forEach { tab ->
            val on = tab == selected
            val indicator by animateColorAsState(
                if (on) c.secondaryContainer else c.secondaryContainer.copy(alpha = 0f), label = "rail",
            )
            Column(
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Tab,
                ) { onSelect(tab) },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier.size(56.dp, 32.dp).clip(CircleShape).background(indicator),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(tab.icon, null, tint = if (on) c.onSecondaryContainer else c.onSurfaceVariant)
                }
                Text(
                    stringResource(tab.label),
                    fontSize = 12.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (on) c.onSurface else c.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

// ---- Status tab --------------------------------------------------------------------------------

@Composable
private fun StatusTab(service: GamePanelService) {
    val c = MaterialTheme.colorScheme
    val stats by service.stats.collectAsState()
    val game by service.gamePackage.collectAsState()
    val mode by service.mode.collectAsState()
    val playTime by service.playTime.collectAsState()
    val label = remember(game) { service.appLabel(game) }
    val week = playTime.firstOrNull { it.pkg == game }

    Row(verticalAlignment = Alignment.Bottom) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            color = c.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (week != null) {
            Text(
                stringResource(R.string.game_panel_week, duration(week.weekMs)),
                fontSize = 13.sp,
                color = c.onSurfaceVariant,
            )
        }
    }
    FpsHero(stats)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatCell(R.string.game_panel_cpu, stats.cpuUsage?.toString(), "%",
            stats.cpuClockMhz?.let { "%.1f GHz".format(it / 1000f) })
        StatCell(R.string.game_panel_gpu, stats.gpuUsage?.toString(), "%",
            stats.gpuClockMhz?.let { "$it MHz" })
        StatCell(R.string.game_panel_temp, stats.cpuTemp?.let { "%.0f".format(it) }, "°",
            stringResource(R.string.game_panel_temp_cpu))
    }
    BatteryRow(stats)
    ModeGroup(mode, service::setMode)
}

@Composable
private fun FpsHero(stats: GameStats) {
    val c = MaterialTheme.colorScheme
    val history = stats.fpsHistory.filter { it > 0 }
    val low = history.minOrNull()
    val avg = if (history.isEmpty()) 0 else history.average().toInt()
    val smooth = low == null || low >= avg * 0.85f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(c.primaryContainer)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier.size(92.dp).clip(CookieShape).background(c.primary),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stats.fps?.toString() ?: "–", style = Numeric, fontSize = 30.sp,
                    fontWeight = FontWeight.Bold, color = c.onPrimary, lineHeight = 30.sp)
                Text("FPS", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = c.onPrimary)
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(if (smooth) R.string.game_panel_smooth else R.string.game_panel_stutter),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = c.onPrimaryContainer,
            )
            if (low != null) {
                Text(
                    stringResource(R.string.game_panel_fps_window, low),
                    fontSize = 12.sp,
                    color = c.onPrimaryContainer.copy(alpha = 0.8f),
                )
            }
            Sparkline(history, c.onPrimaryContainer, Modifier.fillMaxWidth().height(34.dp))
        }
    }
}

@Composable
private fun RowScope.StatCell(@StringRes title: Int, value: String?, unit: String, sub: String?) {
    val c = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(16.dp))
            .background(c.surfaceContainer)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(stringResource(title), fontSize = 12.sp, color = c.onSurfaceVariant, maxLines = 1)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value ?: "–", style = Numeric, fontSize = 22.sp, fontWeight = FontWeight.SemiBold,
                color = c.onSurface)
            if (value != null) {
                Text(unit, fontSize = 14.sp, color = c.onSurface, modifier = Modifier.padding(bottom = 2.dp))
            }
        }
        Text(sub ?: "", fontSize = 11.sp, color = c.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun BatteryRow(stats: GameStats) {
    val c = MaterialTheme.colorScheme
    val level = stats.batteryLevel ?: return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(c.surfaceContainer)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.game_panel_battery_level, level), fontSize = 12.sp,
            color = c.onSurfaceVariant, style = Numeric)
        WavyProgress(level / 100f, c.primary, c.surfaceContainerHighest, Modifier.weight(1f).height(12.dp))
        Text(
            if (stats.charging) stringResource(R.string.game_panel_charging)
            else stats.batteryTemp?.let { "%.1f °C".format(it) } ?: "",
            fontSize = 12.sp,
            color = c.onSurfaceVariant,
        )
    }
}

/** Material 3 Expressive connected button group: the selected button widens into a pill. */
@Composable
private fun ModeGroup(selected: PlayMode, onSelect: (PlayMode) -> Unit) {
    val c = MaterialTheme.colorScheme
    val modes = listOf(
        Triple(PlayMode.QUIET, R.string.game_panel_mode_quiet, PanelIcons.Leaf),
        Triple(PlayMode.FIELD, R.string.game_panel_mode_balanced, PanelIcons.Scale),
        Triple(PlayMode.ASSAULT, R.string.game_panel_mode_performance, PanelIcons.Flame),
    )
    Row(modifier = Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        modes.forEachIndexed { i, (mode, label, icon) ->
            val on = mode == selected
            val weight by animateFloatAsState(if (on) 1.25f else 1f, label = "w")
            val outer = 20.dp
            val inner by animateDpAsState(if (on) 20.dp else 8.dp, label = "r")
            val shape = RoundedCornerShape(
                topStart = if (i == 0) outer else inner,
                bottomStart = if (i == 0) outer else inner,
                topEnd = if (i == modes.lastIndex) outer else inner,
                bottomEnd = if (i == modes.lastIndex) outer else inner,
            )
            val bg by animateColorAsState(if (on) c.primary else c.surfaceContainerHigh, label = "bg")
            val fg = if (on) c.onPrimary else c.onSurface
            Row(
                modifier = Modifier
                    .weight(weight)
                    .height(40.dp)
                    .clip(shape)
                    .background(bg)
                    .clickable(role = Role.RadioButton) { onSelect(mode) },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, null, tint = fg, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(label), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = fg,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

// ---- Tools tab ---------------------------------------------------------------------------------

@Composable
private fun ToolsTab(service: GamePanelService) {
    val c = MaterialTheme.colorScheme
    val toggles by service.toggles.collectAsState()
    Text(stringResource(R.string.game_panel_tab_tools), fontSize = 22.sp, fontWeight = FontWeight.SemiBold,
        color = c.onSurface)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ToolTile(PanelIcons.Moon, R.string.game_panel_dnd, toggles.doNotDisturb, service::toggleDoNotDisturb)
        ToolTile(PanelIcons.Fps, R.string.game_panel_hud, toggles.fpsHud, service::toggleFpsHud)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ToolTile(PanelIcons.Lock, R.string.game_panel_brightness, toggles.brightnessLock,
            service::toggleBrightnessLock)
        ToolTile(PanelIcons.Shot, R.string.game_panel_screenshot, null, service::takeScreenshot)
    }
    BrightnessSlider(service)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(c.surfaceContainer)
            .clickable(onClick = service::openSettings)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(PanelIcons.Gear, null, tint = c.onSurfaceVariant)
        Text(stringResource(R.string.game_panel_more), fontSize = 14.sp, color = c.onSurface,
            modifier = Modifier.weight(1f))
        Icon(PanelIcons.Chevron, null, tint = c.onSurfaceVariant)
    }
}

/** Quick-settings style tile; an active tile rounds into a pill. [on] null: a one-shot action. */
@Composable
private fun RowScope.ToolTile(icon: ImageVector, @StringRes label: Int, on: Boolean?, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val active = on == true
    val radius by animateDpAsState(if (active) 32.dp else 18.dp, label = "tile")
    val bg by animateColorAsState(if (active) c.primary else c.surfaceContainerHigh, label = "tilebg")
    val fg = if (active) c.onPrimary else c.onSurface
    Row(
        modifier = Modifier
            .weight(1f)
            .height(64.dp)
            .clip(RoundedCornerShape(radius))
            .background(bg)
            .clickable(role = if (on == null) Role.Button else Role.Switch, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(if (active) c.onPrimary.copy(alpha = 0.14f) else c.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(19.dp))
        }
        Column {
            Text(stringResource(label), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = fg,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                stringResource(
                    when (on) {
                        null -> R.string.game_panel_tap
                        true -> R.string.game_panel_on
                        false -> R.string.game_panel_off
                    },
                ),
                fontSize = 12.sp,
                color = fg.copy(alpha = 0.75f),
            )
        }
    }
}

/** Expressive slider: a thick split track with a bar handle; drag or tap to set. */
@Composable
private fun BrightnessSlider(service: GamePanelService) {
    val c = MaterialTheme.colorScheme
    var value by remember { mutableFloatStateOf(service.brightness()) }
    var widthPx by remember { mutableIntStateOf(1) }
    val set = { x: Float ->
        value = (x / widthPx).coerceIn(0.02f, 1f)
        service.setBrightness(value)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(c.surfaceContainer)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row {
            Text(stringResource(R.string.game_panel_brightness_level), fontSize = 13.sp,
                color = c.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text("%${(value * 100).toInt()}", fontSize = 13.sp, color = c.onSurfaceVariant, style = Numeric)
        }
        Spacer(Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .pointerInput(Unit) { detectTapGestures { set(it.x) } }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        set(change.position.x)
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                widthPx = size.width.toInt().coerceAtLeast(1)
                val trackH = 40.dp.toPx()
                val top = (size.height - trackH) / 2
                val gap = 6.dp.toPx()
                val handleX = size.width * value
                val r = CornerRadius(12.dp.toPx())
                drawRoundRect(c.primary, Offset(0f, top), Size((handleX - gap).coerceAtLeast(24.dp.toPx()), trackH), r)
                if (handleX + gap < size.width) {
                    drawRoundRect(c.secondaryContainer, Offset(handleX + gap, top),
                        Size(size.width - handleX - gap, trackH), r)
                }
                drawRoundRect(c.primary, Offset(handleX - 2.dp.toPx(), 0f), Size(4.dp.toPx(), size.height),
                    CornerRadius(2.dp.toPx()))
            }
            Icon(PanelIcons.Sun, null, tint = c.onPrimary, modifier = Modifier.padding(start = 10.dp).size(18.dp))
        }
    }
}

// ---- Windows tab -------------------------------------------------------------------------------

@Composable
private fun WindowsTab(service: GamePanelService, favorites: List<String>) {
    val c = MaterialTheme.colorScheme
    var small by remember { mutableStateOf(service.floatingStartsSmall) }
    Text(stringResource(R.string.game_panel_windows_title), fontSize = 22.sp, fontWeight = FontWeight.SemiBold,
        color = c.onSurface)
    Text(stringResource(R.string.game_panel_windows_hint), fontSize = 13.sp, color = c.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SizeChip(R.string.game_panel_window_large, !small) {
            small = false
            service.floatingStartsSmall = false
        }
        SizeChip(R.string.game_panel_window_corner, small) {
            small = true
            service.floatingStartsSmall = true
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(c.surfaceContainer)
            .padding(horizontal = 6.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val cells: List<String?> = favorites + listOf(null)
        cells.chunked(4).forEach { row ->
            Row {
                row.forEach { pkg ->
                    Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                        if (pkg == null) AddCell(service::openSettings) else AppCell(service, pkg)
                    }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun AppCell(service: GamePanelService, pkg: String) {
    val c = MaterialTheme.colorScheme
    val icon = remember(pkg) { service.appIcon(pkg) }
    val label = remember(pkg) { service.appLabel(pkg) }
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button) { service.launchFloating(pkg) }
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AppIcon(icon, 56.dp)
        Text(label, fontSize = 12.sp, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center, modifier = Modifier.width(72.dp))
    }
}

@Composable
private fun AddCell(onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)).background(c.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(PanelIcons.Add, null, tint = c.onPrimaryContainer)
        }
        Text(stringResource(R.string.game_panel_add), fontSize = 12.sp, color = c.onSurfaceVariant)
    }
}

/** Material filter chip: tonal with a check when selected, outlined otherwise. */
@Composable
private fun SizeChip(@StringRes label: Int, selected: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(shape)
            .then(if (selected) Modifier.background(c.secondaryContainer) else Modifier.border(1.dp, c.outline, shape))
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (selected) Icon(PanelIcons.Check, null, tint = c.onSecondaryContainer, modifier = Modifier.size(16.dp))
        Text(stringResource(label), fontSize = 13.sp, fontWeight = FontWeight.Medium,
            color = if (selected) c.onSecondaryContainer else c.onSurfaceVariant)
    }
}

@Composable
private fun AppIcon(drawable: Drawable?, size: Dp) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    val bitmap = remember(drawable, px) { drawable?.toBitmap(px, px)?.asImageBitmap() }
    if (bitmap != null) {
        Image(bitmap, contentDescription = null, modifier = Modifier.size(size).clip(CircleShape))
    } else {
        Box(Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest))
    }
}

// ---- Floating window caption -------------------------------------------------------------------

/** Small pill on a floating window: shrink it to the corner and back, or close it. */
@Composable
fun WindowCaption(mini: StateFlow<Boolean>, theme: PanelTheme, onToggle: () -> Unit, onClose: () -> Unit) {
    val small by mini.collectAsState()
    PanelMaterial(theme) {
        val c = MaterialTheme.colorScheme
        Row(
            modifier = Modifier.fillMaxSize().clip(CircleShape).background(c.surfaceContainerHighest),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.weight(1f).fillMaxHeight().clickable(role = Role.Button, onClick = onToggle),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (small) PanelIcons.Grow else PanelIcons.Shrink,
                    stringResource(if (small) R.string.game_panel_caption_grow else R.string.game_panel_caption_shrink),
                    tint = c.onSurface,
                    modifier = Modifier.size(16.dp),
                )
            }
            Box(Modifier.width(1.dp).height(14.dp).background(c.outlineVariant))
            Box(
                modifier = Modifier.weight(1f).fillMaxHeight().clickable(role = Role.Button, onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Icon(PanelIcons.Close, stringResource(R.string.game_panel_caption_close), tint = c.onSurface,
                    modifier = Modifier.size(16.dp))
            }
        }
    }
}

// ---- Drawing helpers ---------------------------------------------------------------------------

/** Material's nine-lobed "cookie" shape. */
private val CookieShape = GenericShape { size, _ ->
    val r = size.minDimension / 2
    val cx = size.width / 2
    val cy = size.height / 2
    val amp = 0.07f
    for (i in 0..180) {
        val t = 2 * PI * i / 180
        val rr = r * (1 - amp) * (1 + amp * cos(9 * t)).toFloat()
        val x = cx + rr * cos(t).toFloat()
        val y = cy + rr * sin(t).toFloat()
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

@Composable
private fun Sparkline(values: List<Int>, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        if (values.size < 2) return@Canvas
        val lo = (values.min() - 5).toFloat()
        val hi = (values.max() + 2).toFloat()
        val step = size.width / (values.size - 1)
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = i * step
            val y = size.height - (v - lo) / (hi - lo) * size.height
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** Expressive wavy progress: a wave up to [fraction], then a flat track and an end dot. */
@Composable
private fun WavyProgress(fraction: Float, color: Color, track: Color, modifier: Modifier) {
    Canvas(modifier) {
        val sw = 4.dp.toPx()
        val mid = size.height / 2
        val end = size.width * fraction.coerceIn(0f, 1f)
        val amp = 3.dp.toPx()
        val wave = 4.5.dp.toPx()
        val step = 2.dp.toPx()
        val path = Path().apply { moveTo(sw / 2, mid) }
        var x = sw / 2
        while (x < end - sw) {
            x = (x + step).coerceAtMost(end - sw)
            path.lineTo(x, mid + amp * sin(x / wave))
        }
        drawPath(path, color, style = Stroke(sw, cap = StrokeCap.Round))
        if (end + 6.dp.toPx() < size.width - sw / 2) {
            drawLine(track, Offset(end + 6.dp.toPx(), mid), Offset(size.width - sw / 2, mid), sw, StrokeCap.Round)
        }
        drawCircle(color, sw / 2, Offset(size.width - sw / 2, mid))
    }
}

@Composable
private fun duration(ms: Long): String {
    val minutes = (ms / 60_000).toInt()
    return if (minutes >= 60) {
        stringResource(R.string.game_panel_hours_minutes, minutes / 60, minutes % 60)
    } else {
        stringResource(R.string.game_panel_minutes, minutes)
    }
}

// ---- Icons -------------------------------------------------------------------------------------

private object PanelIcons {
    val Chart = icon("M4 20h16M7 16v-5M12 16V6M17 16v-8")
    val Tiles = icon("M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z")
    val Window = icon("M4 6h16v12H4zM13 8h5v4h-5z")
    val Gear = icon(
        "M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6zM19 12l2-1-1-3-2 .4-1.5-1.5.4-2-3-1-1 2h-2l-1-2-3 1 .4 2L6 7.4 4 7 " +
            "3 10l2 1v2l-2 1 1 3 2-.4 1.5 1.5-.4 2 3 1 1-2h2l1 2 3-1-.4-2 1.5-1.5 2 .4 1-3-2-1z",
    )
    val Moon = icon("M20 14.5A8 8 0 1 1 9.5 4a6.5 6.5 0 0 0 10.5 10.5z")
    val Sun = icon(
        "M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8zM12 2v2M12 20v2M4 12H2M22 12h-2M5 5l1.5 1.5M17.5 17.5 19 19M5 19" +
            "l1.5-1.5M17.5 6.5 19 5",
    )
    val Lock = icon("M6 11h12v9H6zM9 11V8a3 3 0 0 1 6 0v3")
    val Fps = icon("M4 18V6M4 18h16M8 14l3-4 3 2 5-6")
    val Shot = icon("M4 8V5h3M17 5h3v3M20 16v3h-3M7 19H4v-3M9 12a3 3 0 1 0 6 0 3 3 0 0 0-6 0z")
    val Leaf = icon("M5 19C5 9 11 5 20 4c-1 9-5 15-15 15zM5 19l8-8")
    val Scale = icon("M12 4v16M5 8h14M5 8l-3 6h6zM19 8l-3 6h6z")
    val Flame = icon("M12 3c3 4 6 6 6 11a6 6 0 0 1-12 0c0-3 2-5 3-7 1 2 2 3 3 3 0-3-1-5 0-7z")
    val Add = icon("M12 5v14M5 12h14")
    val Check = icon("M5 12l5 5 9-10")
    val Chevron = icon("M9 6l6 6-6 6")
    val Close = icon("M6 6l12 12M18 6L6 18")
    val Shrink = icon("M14 10l6-6M14 10h5M14 10V5M10 14l-6 6M10 14H5M10 14v5")
    val Grow = icon("M20 4l-6 6M20 4h-5M20 4v5M4 20l6-6M4 20h5M4 20v-5")

    private fun icon(path: String): ImageVector =
        ImageVector.Builder(
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            addPath(
                addPathNodes(path),
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
}
