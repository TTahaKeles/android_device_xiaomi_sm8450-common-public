/*
 * SPDX-FileCopyrightText: 2026 Taha Keleş
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.gamepanel.ui

import android.content.Context
import android.graphics.PointF
import androidx.annotation.StringRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lineageos.settings.R
import org.lineageos.settings.gamepanel.GamePanelService
import org.lineageos.settings.gamepanel.GameStats
import org.lineageos.settings.gamepanel.PlayMode

private val Margin = 12.dp
private val CardShape = RoundedCornerShape(28.dp)
private val BlockShape = RoundedCornerShape(20.dp)
private val Digits = TextStyle(fontFeatureSettings = "tnum")
private const val SCRIM = 0.34f

/**
 * How far the panel is out: 0 behind the screen's edge, 1 open. It follows the finger while the
 * handle is pulled and a spring once it is let go. Only the drawing reads it, so moving the panel
 * neither composes nor lays out anything.
 */
class PanelMotion {
    var progress by mutableFloatStateOf(0f)
        private set

    /** Distance between closed and open, in pixels; the panel's layout sets it. */
    var travel = 1000f

    private var job: Job? = null

    fun follow(to: Float) {
        job?.cancel()
        progress = to.coerceIn(0f, 1f)
    }

    /** [velocity] is the speed towards open, in pixels per second. */
    fun settle(scope: CoroutineScope, open: Boolean, velocity: Float, onEnd: () -> Unit = {}) {
        job?.cancel()
        job = scope.launch(AndroidUiDispatcher.Main) {
            animate(
                initialValue = progress,
                targetValue = if (open) 1f else 0f,
                initialVelocity = velocity / travel,
                animationSpec = spring(
                    dampingRatio = if (open) 0.86f else 1f,
                    stiffness = if (open) 460f else 700f,
                    visibilityThreshold = 0.001f,
                ),
            ) { value, _ -> progress = value }
            onEnd()
        }
    }
}

/** Names and icons of apps, loaded once in the background and kept for the panel. */
class AppShelf(private val context: Context, private val scope: CoroutineScope) {
    private val icons = ConcurrentHashMap<String, MutableStateFlow<ImageBitmap?>>()
    private val labels = ConcurrentHashMap<String, String>()
    private val iconPx = (48 * context.resources.displayMetrics.density).toInt()

    fun icon(pkg: String): StateFlow<ImageBitmap?> = icons.getOrPut(pkg) {
        MutableStateFlow<ImageBitmap?>(null).also { slot ->
            scope.launch(Dispatchers.Default) {
                slot.value = runCatching {
                    context.packageManager.getApplicationIcon(pkg).toBitmap(iconPx, iconPx)
                        .asImageBitmap().also { it.prepareToDraw() }
                }.getOrNull()
            }
        }
    }

    fun label(pkg: String): String = labels.getOrPut(pkg) {
        runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }
}

/** The panel's own Material theme: the chosen palette over the system font. */
@Composable
private fun PanelMaterial(theme: PanelTheme, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme = remember(theme) { theme.colorScheme(context) }
    MaterialTheme(colorScheme = scheme) {
        // The default body style spaces letters out, which small labels have no room for.
        ProvideTextStyle(TextStyle(letterSpacing = 0.sp), content)
    }
}

// ---- Panel -------------------------------------------------------------------------------------

@Composable
fun GamePanelOverlay(service: GamePanelService, fromRight: Boolean) {
    val theme by service.theme.collectAsState()
    val motion = service.motion
    PanelMaterial(theme) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind { drawRect(Color.Black, alpha = SCRIM * motion.progress.coerceIn(0f, 1f)) }
                .pointerInput(Unit) { detectTapGestures { service.closePanel() } },
            contentAlignment = if (fromRight) AbsoluteAlignment.CenterRight else AbsoluteAlignment.CenterLeft,
        ) {
            PanelCard(service, motion, fromRight)
        }
    }
}

@Composable
private fun PanelCard(service: GamePanelService, motion: PanelMotion, fromRight: Boolean) {
    val c = MaterialTheme.colorScheme
    val config = LocalConfiguration.current
    val landscape = config.screenWidthDp > config.screenHeightDp
    val side = if (fromRight) 1f else -1f
    val margin = with(LocalDensity.current) { Margin.toPx() }
    val open by service.panelOpen.collectAsState()
    var picking by remember { mutableStateOf(false) }
    LaunchedEffect(open) { if (!open) picking = false }

    val card = Modifier
        .padding(Margin)
        .onSizeChanged { motion.travel = it.width + margin }
        .graphicsLayer {
            translationX = side * (1f - motion.progress) * (size.width + margin)
            shadowElevation = 10.dp.toPx()
            shape = CardShape
            clip = true
        }
        // The panel can be pushed back out from anywhere on it.
        .draggable(
            state = rememberDraggableState { motion.follow(motion.progress - side * it / motion.travel) },
            orientation = Orientation.Horizontal,
            onDragStopped = { velocity ->
                val out = side * velocity
                if (out > 900f || motion.progress < 0.7f && out > -300f) service.closePanel(-out)
                else motion.settle(this, true, -out)
            },
        )
        .pointerInput(Unit) { detectTapGestures {} }
        .background(c.surface)

    if (landscape) {
        Row(card.fillMaxHeight().width((config.screenWidthDp.dp - Margin * 2).coerceAtMost(468.dp))) {
            if (!fromRight) AppRail(service, vertical = true) { picking = true }
            PanelPage(service, picking, landscape = true, Modifier.weight(1f)) { picking = false }
            if (fromRight) AppRail(service, vertical = true) { picking = true }
        }
    } else {
        Column(card.width(config.screenWidthDp.dp - Margin * 2)) {
            PanelPage(service, picking, landscape = false, Modifier.fillMaxWidth()) { picking = false }
            AppRail(service, vertical = false) { picking = true }
        }
    }
}

@Composable
private fun PanelPage(
    service: GamePanelService,
    picking: Boolean,
    landscape: Boolean,
    modifier: Modifier,
    onPicked: () -> Unit,
) {
    Crossfade(picking, modifier, tween(160), label = "page") { pick ->
        val page = Modifier
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .then(if (landscape) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
        if (pick) AppPicker(service, if (landscape) page else page.height(420.dp), onPicked)
        else Dashboard(service, landscape, page)
    }
}

@Composable
private fun Dashboard(service: GamePanelService, landscape: Boolean, modifier: Modifier) {
    val stats by service.stats.collectAsState()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Header(service, stats.batteryLevel, stats.batteryTemp, stats.charging)
        Row(
            modifier = if (landscape) Modifier.weight(1f) else Modifier.height(116.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FpsBlock(stats.fps, stats.fpsHistory, Modifier.weight(1f).fillMaxHeight())
            GaugeBlock(stats, Modifier.weight(1.25f).fillMaxHeight())
        }
        ModeGroup(service)
        Tools(service)
        BrightnessBar(service)
    }
}

// ---- Dashboard ---------------------------------------------------------------------------------

@Composable
private fun Header(service: GamePanelService, battery: Int?, batteryTemp: Float?, charging: Boolean) {
    val c = MaterialTheme.colorScheme
    val game by service.gamePackage.collectAsState()
    val played by service.playTime.collectAsState()
    val week = played.firstOrNull { it.pkg == game }?.weekMs
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                remember(game) { service.shelf.label(game) },
                fontSize = 17.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.SemiBold,
                color = c.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (week != null) {
                Text(
                    stringResource(R.string.game_panel_week, duration(week)),
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    color = c.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        if (battery != null) {
            BatteryGlyph(battery, charging, c.onSurfaceVariant, c.primary)
            Text(
                stringResource(R.string.game_panel_percent, battery) +
                    (batteryTemp?.let { "  %.0f°".format(it) } ?: ""),
                modifier = Modifier.padding(start = 6.dp, end = 10.dp),
                style = Digits,
                fontSize = 13.sp,
                color = c.onSurfaceVariant,
            )
        }
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(c.surfaceContainerHigh)
                .clickable(role = Role.Button, onClick = service::openSettings),
            contentAlignment = Alignment.Center,
        ) {
            Icon(PanelIcons.Sliders, stringResource(R.string.game_panel_settings), Modifier.size(19.dp), c.onSurface)
        }
    }
}

@Composable
private fun BatteryGlyph(level: Int, charging: Boolean, outline: Color, fill: Color) {
    Canvas(Modifier.size(22.dp, 12.dp)) {
        val line = 1.4.dp.toPx()
        val body = Size(size.width - 3.dp.toPx(), size.height - line)
        val r = androidx.compose.ui.geometry.CornerRadius(3.2.dp.toPx())
        drawRoundRect(outline, Offset(line / 2, line / 2), body, r, Stroke(line))
        drawLine(
            outline, Offset(size.width - line / 2, size.height * 0.34f),
            Offset(size.width - line / 2, size.height * 0.66f), line, StrokeCap.Round,
        )
        val inset = line * 1.9f
        drawRoundRect(
            if (charging) fill else outline,
            Offset(inset, inset),
            Size((body.width + line - inset * 2) * level / 100f, size.height - inset * 2),
            androidx.compose.ui.geometry.CornerRadius(1.6.dp.toPx()),
        )
    }
}

/** The frame rate over its own recent history. */
@Composable
private fun FpsBlock(fps: Int?, history: List<Int>, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val seen = history.filter { it > 0 }
    Box(
        modifier
            .clip(BlockShape)
            .background(c.primaryContainer)
            .drawBehind {
                if (seen.size < 2) return@drawBehind
                val lo = seen.min() - 6f
                val hi = seen.max() + 4f
                val top = size.height * 0.5f
                val room = size.height - top - 8.dp.toPx()
                val step = size.width / (seen.size - 1)
                val line = Path()
                seen.forEachIndexed { i, v ->
                    val y = top + room * (1 - (v - lo) / (hi - lo))
                    if (i == 0) line.moveTo(0f, y) else line.lineTo(i * step, y)
                }
                val area = Path().apply {
                    addPath(line)
                    lineTo(size.width, size.height)
                    lineTo(0f, size.height)
                    close()
                }
                drawPath(area, Brush.verticalGradient(listOf(c.primary.copy(alpha = 0.42f), Color.Transparent), top))
                drawPath(line, c.primary, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            },
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.Bottom) {
            Text(
                fps?.toString() ?: "–",
                modifier = Modifier.alignByBaseline(),
                style = Digits,
                fontSize = 36.sp,
                lineHeight = 40.sp,
                fontWeight = FontWeight.Bold,
                color = c.onPrimaryContainer,
            )
            Text(
                "FPS",
                modifier = Modifier.alignByBaseline().padding(start = 5.dp),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = c.onPrimaryContainer.copy(alpha = 0.8f),
            )
        }
    }
}

@Composable
private fun GaugeBlock(stats: GameStats, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    Row(
        modifier.clip(BlockShape).background(c.surfaceContainer).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Gauge(R.string.game_panel_cpu, stats.cpuUsage?.div(100f), stats.cpuUsage?.toString(), c.primary)
        Gauge(R.string.game_panel_gpu, stats.gpuUsage?.div(100f), stats.gpuUsage?.toString(), c.tertiary)
        val temp = stats.cpuTemp
        Gauge(
            R.string.game_panel_temp,
            temp?.let { ((it - 25) / 70).coerceIn(0f, 1f) },
            temp?.let { "%.0f°".format(it) },
            if (temp != null && temp >= 85) c.error else c.secondary,
        )
    }
}

/** Open ring with its value inside; the ring moves without composing anything. */
@Composable
private fun RowScope.Gauge(@StringRes label: Int, fraction: Float?, value: String?, color: Color) {
    val c = MaterialTheme.colorScheme
    val sweep = animateFloatAsState(fraction ?: 0f, tween(420), label = "gauge")
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val w = 5.dp.toPx()
                val box = Size(size.width - w, size.height - w)
                val at = Offset(w / 2, w / 2)
                val stroke = Stroke(w, cap = StrokeCap.Round)
                drawArc(c.surfaceContainerHighest, 135f, 270f, false, at, box, style = stroke)
                if (sweep.value > 0.005f) drawArc(color, 135f, 270f * sweep.value, false, at, box, style = stroke)
            }
            Text(value ?: "–", style = Digits, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface)
        }
        Text(
            stringResource(label), fontSize = 11.sp, lineHeight = 14.sp, color = c.onSurfaceVariant, maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ModeGroup(service: GamePanelService) {
    val c = MaterialTheme.colorScheme
    val selected by service.mode.collectAsState()
    val modes = remember {
        listOf(
            Triple(PlayMode.QUIET, R.string.game_panel_mode_quiet, PanelIcons.Leaf),
            Triple(PlayMode.FIELD, R.string.game_panel_mode_balanced, PanelIcons.Scale),
            Triple(PlayMode.ASSAULT, R.string.game_panel_mode_performance, PanelIcons.Flame),
        )
    }
    Row(
        Modifier.fillMaxWidth().height(42.dp).clip(CircleShape).background(c.surfaceContainer).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        modes.forEach { (mode, label, icon) ->
            val on = mode == selected
            val bg by animateColorAsState(if (on) c.primary else c.primary.copy(alpha = 0f), tween(180), label = "bg")
            val fg = if (on) c.onPrimary else c.onSurfaceVariant
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(bg)
                    .clickable(role = Role.RadioButton) { service.setMode(mode) },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, null, Modifier.size(16.dp), fg)
                Text(
                    stringResource(label), Modifier.padding(start = 6.dp), fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun Tools(service: GamePanelService) {
    val on by service.toggles.collectAsState()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Tool(PanelIcons.Moon, R.string.game_panel_dnd, on.doNotDisturb, service::toggleDoNotDisturb)
        Tool(PanelIcons.Fps, R.string.game_panel_hud, on.fpsHud, service::toggleFpsHud)
        Tool(PanelIcons.Lock, R.string.game_panel_brightness_level, on.brightnessLock, service::toggleBrightnessLock)
        Tool(PanelIcons.Shot, R.string.game_panel_screenshot, null, service::takeScreenshot)
    }
}

/** [on] null: does one thing when tapped instead of switching. */
@Composable
private fun RowScope.Tool(icon: ImageVector, @StringRes label: Int, on: Boolean?, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val active = on == true
    val bg by animateColorAsState(if (active) c.primary else c.surfaceContainer, tween(180), label = "tool")
    val radius by animateDpAsState(if (active) 28.dp else 18.dp, label = "toolShape")
    val fg = if (active) c.onPrimary else c.onSurface
    Column(
        modifier = Modifier
            .weight(1f)
            .height(60.dp)
            .clip(RoundedCornerShape(radius))
            .background(bg)
            .clickable(role = if (on == null) Role.Button else Role.Switch, onClick = onClick)
            .padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, Modifier.size(20.dp), fg)
        Text(
            stringResource(label), Modifier.padding(top = 4.dp), fontSize = 11.sp, lineHeight = 13.sp,
            color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun BrightnessBar(service: GamePanelService) {
    val c = MaterialTheme.colorScheme
    val open by service.panelOpen.collectAsState()
    var value by remember { mutableFloatStateOf(0.5f) }
    val covered by remember { derivedStateOf { value > 0.09f } }
    LaunchedEffect(open) { if (open) value = service.brightness() }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(CircleShape)
            .background(c.surfaceContainer)
            .drawBehind { drawRect(c.primary, size = Size(size.width * value, size.height)) }
            .pointerInput(Unit) {
                detectTapGestures {
                    value = (it.x / size.width).coerceIn(0f, 1f)
                    service.setBrightness(value, save = true)
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragEnd = { service.setBrightness(value, save = true) },
                    onDragCancel = { service.setBrightness(value, save = true) },
                ) { change, amount ->
                    change.consume()
                    value = (value + amount / size.width).coerceIn(0f, 1f)
                    service.setBrightness(value, save = false)
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Icon(
            PanelIcons.Sun, stringResource(R.string.game_panel_brightness_level),
            Modifier.padding(start = 12.dp).size(18.dp), if (covered) c.onPrimary else c.onSurfaceVariant,
        )
    }
}

// ---- Apps --------------------------------------------------------------------------------------

/** Apps that open over the game, always one tap away: down the edge, or along the bottom. */
@Composable
private fun AppRail(service: GamePanelService, vertical: Boolean, onAdd: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val apps by service.favorites.collectAsState()
    val scroll = rememberScrollState()
    if (vertical) {
        Column(
            Modifier.width(68.dp).fillMaxHeight().background(c.surfaceContainer).verticalScroll(scroll)
                .padding(vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            apps.forEach { RailApp(service, it) }
            AddApp(onAdd)
        }
    } else {
        Row(
            Modifier.fillMaxWidth().background(c.surfaceContainer).horizontalScroll(scroll)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            apps.forEach { RailApp(service, it) }
            AddApp(onAdd)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RailApp(service: GamePanelService, pkg: String) {
    val haptics = LocalHapticFeedback.current
    val name = remember(pkg) { service.shelf.label(pkg) }
    val at = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val centre = {
        at[0]?.takeIf { it.isAttached }?.let {
            val p = it.positionInWindow()
            PointF(p.x + it.size.width / 2f, p.y + it.size.height / 2f)
        }
    }
    AppIcon(
        service.shelf, pkg,
        Modifier
            .onPlaced { at[0] = it }
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                role = Role.Button,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    service.launchFloating(pkg, centre(), small = true)
                },
                onClick = { service.launchFloating(pkg, centre()) },
            )
            .semantics { contentDescription = name },
    )
}

@Composable
private fun AddApp(onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Box(
        Modifier.size(48.dp).padding(3.dp).clip(CircleShape).border(1.5.dp, c.outlineVariant, CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(PanelIcons.Add, stringResource(R.string.game_panel_add), Modifier.size(20.dp), c.onSurfaceVariant)
    }
}

@Composable
private fun AppIcon(shelf: AppShelf, pkg: String, modifier: Modifier = Modifier, size: Dp = 48.dp) {
    val icon by remember(pkg) { shelf.icon(pkg) }.collectAsState()
    val bitmap = icon
    if (bitmap != null) Image(bitmap, null, modifier.size(size))
    else Box(modifier.size(size).padding(3.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape))
}

/** Picks the panel's apps without leaving the game: tap to add or remove. */
@Composable
private fun AppPicker(service: GamePanelService, modifier: Modifier, onDone: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val chosen by service.favorites.collectAsState()
    val apps by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) { service.launchableApps() }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.game_panel_pick_title), fontSize = 17.sp, lineHeight = 21.sp,
                    fontWeight = FontWeight.SemiBold, color = c.onSurface)
                Text(stringResource(R.string.game_panel_pick_hint), fontSize = 12.sp, lineHeight = 15.sp,
                    color = c.onSurfaceVariant)
            }
            Box(
                Modifier.padding(start = 10.dp).height(38.dp).clip(CircleShape).background(c.primary)
                    .clickable(role = Role.Button, onClick = onDone).padding(horizontal = 18.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.game_panel_pick_done), fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold, color = c.onPrimary)
            }
        }
        LazyVerticalGrid(
            GridCells.Adaptive(66.dp),
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(apps, key = { it }) { pkg ->
                PickApp(service, pkg, pkg in chosen) { service.setFavorite(pkg, it) }
            }
        }
    }
}

@Composable
private fun PickApp(service: GamePanelService, pkg: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(
        Modifier.clip(RoundedCornerShape(16.dp)).clickable(role = Role.Checkbox) { onChange(!on) }.padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            AppIcon(service.shelf, pkg)
            if (on) {
                Box(
                    Modifier.align(Alignment.TopEnd).size(19.dp).clip(CircleShape).background(c.surface).padding(1.5.dp)
                        .clip(CircleShape).background(c.primary),
                    contentAlignment = Alignment.Center,
                ) { Icon(PanelIcons.Check, null, Modifier.size(11.dp), c.onPrimary) }
            }
        }
        Text(
            remember(pkg) { service.shelf.label(pkg) }, Modifier.fillMaxWidth().padding(top = 4.dp), fontSize = 11.sp,
            lineHeight = 13.sp, color = if (on) c.onSurface else c.onSurfaceVariant, maxLines = 1,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun duration(ms: Long): String {
    val minutes = (ms / 60_000).toInt()
    return if (minutes >= 60) stringResource(R.string.game_panel_hours_minutes, minutes / 60, minutes % 60)
    else stringResource(R.string.game_panel_minutes, minutes)
}

// ---- Icons -------------------------------------------------------------------------------------

private object PanelIcons {
    val Sliders = icon("M4 7h9M17 7h3M4 17h3M11 17h9M13 7a2 2 0 1 0 4 0 2 2 0 0 0-4 0zM7 17a2 2 0 1 0 4 0 2 2 0 0 0-4 0z")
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
    val Check = icon("M5 12l5 5 9-10", 3.2f)

    private fun icon(path: String, width: Float = 1.8f): ImageVector =
        ImageVector.Builder(
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            addPath(
                addPathNodes(path),
                stroke = SolidColor(Color.White),
                strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
}
