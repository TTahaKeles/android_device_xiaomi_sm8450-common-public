/*
 * SPDX-FileCopyrightText: 2026 Taha Keleş
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.gamepanel

import android.app.ActivityOptions
import android.app.ActivityTaskManager
import android.app.NotificationManager
import android.app.TaskStackListener
import android.app.WindowConfiguration
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.android.internal.util.ScreenshotHelper
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.lineageos.settings.gamepanel.ui.GamePanelHandle
import org.lineageos.settings.gamepanel.ui.GamePanelOverlay
import org.lineageos.settings.gamepanel.ui.WindowCaption
import org.lineageos.settings.perfmon.PerfMonHardwareMonitors
import org.lineageos.settings.perfmon.PerfMonUtils
import org.lineageos.settings.thermal.ThermalUtils
import org.lineageos.settings.utils.Logging

/** Live readings shown on the panel. */
data class GameStats(
    val fps: Int? = null,
    val fpsHistory: List<Int> = emptyList(),
    val cpuUsage: Int? = null,
    val cpuClockMhz: Int? = null,
    val gpuUsage: Int? = null,
    val gpuClockMhz: Int? = null,
    val cpuTemp: Float? = null,
    val batteryLevel: Int? = null,
    val batteryTemp: Float? = null,
    val charging: Boolean = false,
)

/** Thermal profile each of the panel's three modes selects for the game. */
enum class PlayMode(val thermal: ThermalUtils.ThermalState) {
    QUIET(ThermalUtils.ThermalState.DEFAULT),
    FIELD(ThermalUtils.ThermalState.GAMING),
    ASSAULT(ThermalUtils.ThermalState.BENCHMARK),
}

data class GameToggles(
    val doNotDisturb: Boolean = false,
    val brightnessLock: Boolean = false,
    val fpsHud: Boolean = false,
)

data class PlayTime(val pkg: String, val weekMs: Long, val lastUsed: Long)

/**
 * Shows an edge handle while a game is in front. Swiping it in opens the game panel with live
 * stats, play modes, tools and shortcut apps that open as floating windows over the game. A
 * floating window carries a small caption that shrinks it to the top-right corner and back.
 */
class GamePanelService : LifecycleService(), SavedStateRegistryOwner {

    private lateinit var windowManager: WindowManager
    private lateinit var prefs: GamePanelPrefs

    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    private val mainHandler = Handler(Looper.getMainLooper())

    private var handleView: ComposeView? = null
    private var handleParams: WindowManager.LayoutParams? = null
    private var panelView: ComposeView? = null
    private var captionView: ComposeView? = null
    private var captionParams: WindowManager.LayoutParams? = null

    val gamePackage = MutableStateFlow("")
    val stats = MutableStateFlow(GameStats())
    val toggles = MutableStateFlow(GameToggles())
    val mode = MutableStateFlow(PlayMode.FIELD)
    val playTime = MutableStateFlow<List<PlayTime>>(emptyList())
    val panelOpen = MutableStateFlow(false)
    val floatingMini = MutableStateFlow(false)

    private var statsJob: Job? = null
    private var floatJob: Job? = null
    private var floatingTaskId = -1
    private var screenOn = true

    private val taskListener = object : TaskStackListener() {
        override fun onTaskStackChanged() {
            mainHandler.post(::onTopTaskChanged)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            screenOn = intent.action == Intent.ACTION_SCREEN_ON
            if (!screenOn) closePanel()
            updateHandle()
        }
    }

    override fun onCreate() {
        super.onCreate()
        savedStateRegistryController.performRestore(null)
        windowManager = getSystemService(WindowManager::class.java)
        prefs = GamePanelPrefs.getInstance(this)
        runCatching { ActivityTaskManager.getService().registerTaskStackListener(taskListener) }
        registerReceiver(
            screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            },
            Context.RECEIVER_NOT_EXPORTED,
        )
        onTopTaskChanged()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (!prefs.isEnabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (brightnessLockedBefore != null) toggleBrightnessLock()
        runCatching { ActivityTaskManager.getService().unregisterTaskStackListener(taskListener) }
        runCatching { unregisterReceiver(screenReceiver) }
        removePanelWindow()
        removeHandle()
        removeCaption()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        handleParams?.let { params ->
            positionHandle(params)
            handleView?.let { runCatching { windowManager.updateViewLayout(it, params) } }
        }
    }

    // ---- Game detection ------------------------------------------------------------------------

    private fun onTopTaskChanged() {
        val task = runCatching { ActivityTaskManager.getService().focusedRootTaskInfo }.getOrNull()
        val pkg = task?.topActivity?.packageName.orEmpty()
        val floating = task?.configuration?.windowConfiguration?.windowingMode ==
            WindowConfiguration.WINDOWING_MODE_FREEFORM
        when {
            prefs.isGame(pkg) -> {
                prefs.rememberGame(pkg)
                if (gamePackage.value != pkg) mode.value = modeFor(pkg)
                gamePackage.value = pkg
            }
            // An app opened from the panel floats over the game: the game is still on screen.
            floating && gamePackage.value.isNotEmpty() -> Unit
            pkg.isNotEmpty() && pkg != packageName -> {
                gamePackage.value = ""
                closePanel()
                if (brightnessLockedBefore != null) toggleBrightnessLock()
            }
        }
        updateHandle()
    }

    private fun modeFor(pkg: String): PlayMode {
        val state = ThermalUtils.getInstance(this).getStateForPackage(pkg)
        return PlayMode.entries.firstOrNull { it.thermal == state } ?: PlayMode.FIELD
    }

    // ---- Edge handle ---------------------------------------------------------------------------

    private fun updateHandle() {
        val show = screenOn && gamePackage.value.isNotEmpty() && !panelOpen.value
        if (show && handleView == null) addHandle() else if (!show && handleView != null) removeHandle()
    }

    private fun addHandle() {
        val params = overlayParams(dp(HANDLE_TOUCH_WIDTH_DP), dp(HANDLE_HEIGHT_DP), "GamePanelHandle")
        positionHandle(params)
        handleParams = params
        handleView = composeView {
            GamePanelHandle(
                onRight = prefs.handleOnRight,
                onOpen = ::openPanel,
                onMoveBy = ::moveHandleBy,
                onMoveEnd = ::saveHandlePosition,
            )
        }
        runCatching { windowManager.addView(handleView, params) }
            .onFailure { Logging.e(TAG, "addView handle failed", it); handleView = null }
    }

    private fun positionHandle(params: WindowManager.LayoutParams) {
        val bounds = windowManager.currentWindowMetrics.bounds
        params.gravity = Gravity.TOP or if (prefs.handleOnRight) Gravity.END else Gravity.START
        params.x = 0
        params.y = ((bounds.height() - params.height) * prefs.handleY).toInt()
    }

    private fun moveHandleBy(dy: Float) {
        val params = handleParams ?: return
        val maxY = windowManager.currentWindowMetrics.bounds.height() - params.height
        params.y = (params.y + dy).toInt().coerceIn(0, maxY.coerceAtLeast(0))
        handleView?.let { runCatching { windowManager.updateViewLayout(it, params) } }
    }

    private fun saveHandlePosition() {
        val params = handleParams ?: return
        val range = windowManager.currentWindowMetrics.bounds.height() - params.height
        if (range > 0) prefs.handleY = params.y.toFloat() / range
    }

    private fun removeHandle() {
        handleView?.let {
            it.disposeComposition()
            runCatching { windowManager.removeViewImmediate(it) }
        }
        handleView = null
        handleParams = null
    }

    // ---- Panel ---------------------------------------------------------------------------------

    fun openPanel() {
        if (panelView != null || gamePackage.value.isEmpty()) return
        refreshToggles()
        mode.value = modeFor(gamePackage.value)
        panelOpen.value = true
        removeHandle()
        val params = overlayParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            "GamePanel",
        )
        panelView = composeView {
            GamePanelOverlay(
                service = this,
                fromRight = prefs.handleOnRight,
                favorites = prefs.favorites,
                onDismissed = ::removePanelWindow,
            )
        }
        runCatching { windowManager.addView(panelView, params) }
            .onFailure {
                Logging.e(TAG, "addView panel failed", it)
                panelView = null
                panelOpen.value = false
            }
        startStats()
        loadPlayTime()
    }

    /** Starts the close animation; the window goes away in [removePanelWindow] when it ends. */
    fun closePanel() {
        panelOpen.value = false
    }

    private fun removePanelWindow() {
        statsJob?.cancel()
        statsJob = null
        panelView?.let {
            it.disposeComposition()
            runCatching { windowManager.removeViewImmediate(it) }
        }
        panelView = null
        updateHandle()
    }

    fun openSettings() {
        closePanel()
        runCatching {
            startActivityAsUser(
                Intent(this, GamePanelActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                UserHandle.CURRENT,
            )
        }
    }

    // ---- Stats ---------------------------------------------------------------------------------

    private fun startStats() {
        if (statsJob?.isActive == true) return
        statsJob = lifecycleScope.launch(Dispatchers.IO) {
            var tick = 0
            while (isActive) {
                var s = stats.value
                val fps = PerfMonHardwareMonitors.readFps().toIntOrNull()
                s = s.copy(
                    fps = fps,
                    fpsHistory = (s.fpsHistory + (fps ?: 0)).takeLast(FPS_HISTORY),
                    cpuUsage = PerfMonHardwareMonitors.readCpuUsage().removeSuffix("%").toIntOrNull()
                        ?: s.cpuUsage,
                    gpuUsage = PerfMonHardwareMonitors.readGpuUsage().trim().toIntOrNull(),
                    gpuClockMhz = PerfMonHardwareMonitors.readGpuClock().toIntOrNull(),
                    cpuClockMhz = PerfMonHardwareMonitors.readCpuFrequencies()
                        .mapNotNull { it.substringAfter(": ").removeSuffix("MHz").toIntOrNull() }
                        .maxOrNull(),
                )
                if (tick++ % SLOW_EVERY == 0) {
                    val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    s = s.copy(
                        cpuTemp = PerfMonHardwareMonitors.readCpuTemp().removeSuffix("°C").toFloatOrNull(),
                        batteryLevel = battery?.let {
                            100 * it.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) /
                                it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                        },
                        batteryTemp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)?.div(10f),
                        charging = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
                    )
                }
                stats.value = s
                delay(FAST_INTERVAL)
            }
        }
    }

    /** Game time over the last seven days, from usage stats. */
    private fun loadPlayTime() {
        lifecycleScope.launch(Dispatchers.IO) {
            val usm = getSystemService(UsageStatsManager::class.java) ?: return@launch
            val end = System.currentTimeMillis()
            val start = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -7) }.timeInMillis
            playTime.value = runCatching {
                usm.queryAndAggregateUsageStats(start, end).values
                    .filter { it.totalTimeInForeground > 60_000 && prefs.isGame(it.packageName) }
                    .map { PlayTime(it.packageName, it.totalTimeInForeground, it.lastTimeUsed) }
                    .sortedByDescending { it.weekMs }
            }.getOrDefault(emptyList())
        }
    }

    // ---- Modes and tools -----------------------------------------------------------------------

    fun setMode(newMode: PlayMode) {
        val pkg = gamePackage.value.ifEmpty { return }
        val thermal = ThermalUtils.getInstance(this)
        thermal.writePackage(pkg, newMode.thermal.id)
        thermal.setThermalProfile(pkg)
        mode.value = newMode
    }

    private fun refreshToggles() {
        val nm = getSystemService(NotificationManager::class.java)
        toggles.value = GameToggles(
            doNotDisturb = nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL,
            brightnessLock = brightnessLockedBefore != null,
            fpsHud = PerfMonUtils.getInstance(this).isEnabled,
        )
    }

    fun toggleDoNotDisturb() {
        val nm = getSystemService(NotificationManager::class.java)
        runCatching {
            nm.setInterruptionFilter(
                if (!toggles.value.doNotDisturb) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                else NotificationManager.INTERRUPTION_FILTER_ALL,
            )
        }.onFailure { Logging.e(TAG, "DND toggle failed", it) }
        refreshToggles()
    }

    /** Auto brightness off while gaming; the old mode comes back when the game is left. */
    private var brightnessLockedBefore: Int? = null

    fun toggleBrightnessLock() {
        val before = brightnessLockedBefore
        if (before == null) {
            brightnessLockedBefore = Settings.System.getInt(
                contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
            )
            Settings.System.putInt(
                contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
            )
        } else {
            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, before)
            brightnessLockedBefore = null
        }
        refreshToggles()
    }

    /** Screen brightness as 0..1, through the same setting the brightness slider uses. */
    fun brightness(): Float = Settings.System.getInt(
        contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128,
    ) / 255f

    fun setBrightness(value: Float) {
        Settings.System.putInt(
            contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
        )
        Settings.System.putInt(
            contentResolver, Settings.System.SCREEN_BRIGHTNESS, (value * 255).toInt().coerceIn(1, 255),
        )
    }

    val theme get() = prefs.theme

    var floatingStartsSmall: Boolean
        get() = prefs.floatingStartsSmall
        set(value) { prefs.floatingStartsSmall = value }

    fun toggleFpsHud() {
        val perfMon = PerfMonUtils.getInstance(this)
        perfMon.isEnabled = !perfMon.isEnabled
        refreshToggles()
    }

    /** Closes the panel first so the shot shows the game, not the panel. */
    fun takeScreenshot() {
        closePanel()
        mainHandler.postDelayed({
            runCatching {
                ScreenshotHelper(this).takeScreenshot(
                    WindowManager.ScreenshotSource.SCREENSHOT_OTHER, mainHandler, null,
                )
            }.onFailure { Logging.e(TAG, "screenshot failed", it) }
        }, SCREENSHOT_DELAY_MS)
    }

    // ---- Floating apps -------------------------------------------------------------------------

    /** Opens [pkg] as a floating window beside the game, sized for portrait video. */
    fun launchFloating(pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        prefs.ensureFreeformSupport()
        val options = ActivityOptions.makeBasic().apply {
            setLaunchWindowingMode(WindowConfiguration.WINDOWING_MODE_FREEFORM)
            setLaunchBounds(if (prefs.floatingStartsSmall) miniBounds() else bigBounds())
        }
        closePanel()
        floatingMini.value = prefs.floatingStartsSmall
        runCatching { startActivityAsUser(intent, options.toBundle(), UserHandle.CURRENT) }
            .onFailure { Logging.e(TAG, "floating launch failed for $pkg", it); return }
        trackFloating(pkg)
    }

    private fun bigBounds(): Rect {
        val screen = windowManager.currentWindowMetrics.bounds
        val landscape = screen.width() > screen.height()
        val height = (screen.height() * if (landscape) 0.86f else 0.55f).toInt()
        val width = if (landscape) (height * 9f / 16f).toInt() else (screen.width() * 0.8f).toInt()
        val left = (screen.width() - width) / 2 + if (landscape) screen.width() / 8 else 0
        val top = (screen.height() - height) / 2
        return Rect(left, top, left + width, top + height)
    }

    private fun miniBounds(): Rect {
        val screen = windowManager.currentWindowMetrics.bounds
        val height = (minOf(screen.width(), screen.height()) * 0.5f).toInt()
        val width = (height * 9f / 16f).toInt()
        val margin = dp(12)
        return Rect(screen.width() - width - margin, margin, screen.width() - margin, margin + height)
    }

    /** Finds the floating task, then keeps its caption on its edge until the task goes away. */
    private fun trackFloating(pkg: String) {
        floatJob?.cancel()
        floatJob = lifecycleScope.launch {
            floatingTaskId = -1
            var bounds: Rect? = null
            for (attempt in 0 until TRACK_ATTEMPTS) {
                delay(TRACK_INTERVAL)
                val found = freeformTask(pkg) ?: continue
                floatingTaskId = found.first
                break
            }
            if (floatingTaskId == -1) return@launch
            while (isActive) {
                val current = freeformTask(pkg, floatingTaskId)
                if (current == null) {
                    removeCaption()
                    floatingTaskId = -1
                    return@launch
                }
                if (current.second != bounds || captionView == null) {
                    bounds = current.second
                    placeCaption(current.second)
                }
                delay(TRACK_INTERVAL)
            }
        }
    }

    private fun freeformTask(pkg: String, taskId: Int = -1): Pair<Int, Rect>? = runCatching {
        ActivityTaskManager.getInstance().getTasks(MAX_TASKS)
            .firstOrNull {
                (taskId == -1 || it.taskId == taskId) &&
                    it.topActivity?.packageName == pkg &&
                    it.configuration.windowConfiguration.windowingMode ==
                    WindowConfiguration.WINDOWING_MODE_FREEFORM
            }
            ?.let { it.taskId to Rect(it.configuration.windowConfiguration.bounds) }
    }.getOrNull()

    fun toggleFloatingSize() {
        if (floatingTaskId == -1) return
        val mini = !floatingMini.value
        runCatching {
            ActivityTaskManager.getService().resizeTask(
                floatingTaskId,
                if (mini) miniBounds() else bigBounds(),
                ActivityTaskManager.RESIZE_MODE_USER,
            )
        }.onFailure { Logging.e(TAG, "resizeTask failed", it); return }
        floatingMini.value = mini
    }

    fun closeFloating() {
        if (floatingTaskId == -1) return
        runCatching { ActivityTaskManager.getService().removeTask(floatingTaskId) }
        floatJob?.cancel()
        floatingTaskId = -1
        removeCaption()
    }

    private fun placeCaption(window: Rect) {
        val width = dp(CAPTION_WIDTH_DP)
        val height = dp(CAPTION_HEIGHT_DP)
        val params = captionParams ?: overlayParams(width, height, "GamePanelCaption").also {
            it.gravity = Gravity.TOP or Gravity.START
            captionParams = it
        }
        params.x = window.centerX() - width / 2
        // Full size: on the window's top edge. Mini: just below it, clear of the app's own UI.
        params.y = if (floatingMini.value) window.bottom + dp(4)
        else (window.top - height / 2).coerceAtLeast(0)
        val view = captionView
        if (view == null) {
            captionView = composeView {
                WindowCaption(
                    mini = floatingMini,
                    theme = prefs.theme,
                    onToggle = ::toggleFloatingSize,
                    onClose = ::closeFloating,
                )
            }
            runCatching { windowManager.addView(captionView, params) }
                .onFailure { Logging.e(TAG, "addView caption failed", it); captionView = null }
        } else {
            runCatching { windowManager.updateViewLayout(view, params) }
        }
    }

    private fun removeCaption() {
        captionView?.let {
            it.disposeComposition()
            runCatching { windowManager.removeViewImmediate(it) }
        }
        captionView = null
        captionParams = null
    }

    // ---- Helpers -------------------------------------------------------------------------------

    fun appLabel(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    fun appIcon(pkg: String) = runCatching { packageManager.getApplicationIcon(pkg) }.getOrNull()

    private fun overlayParams(width: Int, height: Int, name: String) = WindowManager.LayoutParams(
        width,
        height,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        title = name
    }

    private fun composeView(content: @Composable () -> Unit) =
        ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@GamePanelService)
            setViewTreeSavedStateRegistryOwner(this@GamePanelService)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent(content)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "GamePanelService"
        private const val HANDLE_TOUCH_WIDTH_DP = 22
        private const val HANDLE_HEIGHT_DP = 96
        private const val CAPTION_WIDTH_DP = 112
        private const val CAPTION_HEIGHT_DP = 28
        private const val FAST_INTERVAL = 500L
        private const val SLOW_EVERY = 4
        private const val FPS_HISTORY = 40
        private const val SCREENSHOT_DELAY_MS = 350L
        private const val TRACK_INTERVAL = 400L
        private const val TRACK_ATTEMPTS = 15
        private const val MAX_TASKS = 20
    }
}
