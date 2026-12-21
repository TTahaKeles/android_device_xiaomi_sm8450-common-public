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
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.PointF
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.graphics.asAndroidBitmap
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
import com.android.settingslib.display.BrightnessUtils
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.lineageos.settings.gamepanel.ui.AppShelf
import org.lineageos.settings.gamepanel.ui.EdgeHandle
import org.lineageos.settings.gamepanel.ui.GamePanelOverlay
import org.lineageos.settings.gamepanel.ui.PanelMotion
import org.lineageos.settings.gamepanel.ui.PanelTheme
import org.lineageos.settings.perfmon.PerfMonHardwareMonitors
import org.lineageos.settings.perfmon.PerfMonUtils
import org.lineageos.settings.thermal.ThermalUtils
import org.lineageos.settings.utils.Logging
import org.lineageos.settings.utils.dlog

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
 * Shows an edge handle while a game is in front. Pulling it in brings the game panel with the
 * finger: live stats, play modes, tools and apps that open as [FloatingApp] windows over the game.
 *
 * The panel is built once, shortly after the game comes to the front, and then only shown and
 * hidden. Opening it costs no layout work while the game is running.
 */
class GamePanelService : LifecycleService(), SavedStateRegistryOwner {

    private lateinit var windowManager: WindowManager
    private lateinit var prefs: GamePanelPrefs

    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    private val mainHandler = Handler(Looper.getMainLooper())

    private var handleView: EdgeHandle? = null
    private var handleParams: WindowManager.LayoutParams? = null
    private var panelView: ComposeView? = null
    private val floats = mutableListOf<FloatingApp>()

    val gamePackage = MutableStateFlow("")
    val stats = MutableStateFlow(GameStats())
    val toggles = MutableStateFlow(GameToggles())
    val mode = MutableStateFlow(PlayMode.FIELD)
    val playTime = MutableStateFlow<List<PlayTime>>(emptyList())
    val panelOpen = MutableStateFlow(false)
    lateinit var favorites: MutableStateFlow<List<String>>
        private set
    lateinit var theme: MutableStateFlow<PanelTheme>
        private set
    lateinit var shelf: AppShelf
        private set

    val motion = PanelMotion()

    private var statsJob: Job? = null
    private var screenOn = true

    private val taskListener = object : TaskStackListener() {
        override fun onTaskStackChanged() {
            mainHandler.post(::onTasksChanged)
        }

        // A crashed app's task goes away some time after the last stack change.
        override fun onTaskRemoved(taskId: Int) {
            mainHandler.post(::onTasksChanged)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            screenOn = intent.action == Intent.ACTION_SCREEN_ON
            floats.forEach { it.setScreenOn(screenOn) }
            if (!screenOn) hidePanel()
            updateHandle()
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        favorites.value = prefs.favorites
        if (theme.value != prefs.theme) theme.value = prefs.theme
        if (handleView?.onRight?.let { it != prefs.handleOnRight } == true) {
            removeHandle()
            removePanel()
            updateHandle()
        }
    }

    override fun onCreate() {
        super.onCreate()
        savedStateRegistryController.performRestore(null)
        windowManager = getSystemService(WindowManager::class.java)
        prefs = GamePanelPrefs.getInstance(this)
        favorites = MutableStateFlow(prefs.favorites)
        theme = MutableStateFlow(prefs.theme)
        shelf = AppShelf(this, lifecycleScope)
        prefs.observe(prefsListener)
        runCatching { ActivityTaskManager.getService().registerTaskStackListener(taskListener) }
            .onFailure { Logging.e(TAG, "no task listener", it) }
        registerReceiver(
            screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            },
            Context.RECEIVER_NOT_EXPORTED,
        )
        onTasksChanged()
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
        prefs.stopObserving(prefsListener)
        runCatching { ActivityTaskManager.getService().unregisterTaskStackListener(taskListener) }
        runCatching { unregisterReceiver(screenReceiver) }
        mainHandler.removeCallbacksAndMessages(null)
        floats.toList().forEach { it.destroy() }
        removePanel()
        removeHandle()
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

    private fun onTasksChanged() {
        floats.toList().forEach { it.onTasksChanged() }
        val pkg = topPackage()
        dlog(TAG, "in front: $pkg")
        if (pkg == null) return
        if (prefs.isGame(pkg)) {
            prefs.rememberGame(pkg)
            if (gamePackage.value != pkg) {
                Logging.d(TAG, "game in front: $pkg")
                mode.value = modeFor(pkg)
            }
            gamePackage.value = pkg
            mainHandler.removeCallbacks(preparePanel)
            mainHandler.postDelayed(preparePanel, PREPARE_DELAY_MS)
        } else if (pkg != packageName) {
            gamePackage.value = ""
            hidePanel()
            mainHandler.removeCallbacks(preparePanel)
            removePanel()
            if (brightnessLockedBefore != null) toggleBrightnessLock()
        }
        updateHandle()
    }

    /** The app in front on the phone's own screen; floating apps live on displays of their own. */
    private fun topPackage(): String? = runCatching {
        ActivityTaskManager.getService().getAllRootTaskInfosOnDisplay(Display.DEFAULT_DISPLAY)
            .firstOrNull {
                it.visible && it.topActivity != null &&
                    it.configuration.windowConfiguration.windowingMode != WindowConfiguration.WINDOWING_MODE_PINNED
            }?.topActivity?.packageName
    }.onFailure { Logging.e(TAG, "reading the tasks failed", it) }.getOrNull()

    fun setFavorite(pkg: String, on: Boolean) {
        val list = if (on) favorites.value + pkg else favorites.value - pkg
        favorites.value = list.distinct()
        prefs.favorites = favorites.value
    }

    /** Launcher apps that can float over the game, games excluded. */
    fun launchableApps(): List<String> =
        packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0,
        )
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { it != packageName && !prefs.isGame(it) }
            .sortedBy { shelf.label(it).lowercase() }

    private fun modeFor(pkg: String): PlayMode {
        val state = ThermalUtils.getInstance(this).getStateForPackage(pkg)
        return PlayMode.entries.firstOrNull { it.thermal == state } ?: PlayMode.FIELD
    }

    // ---- Edge handle ---------------------------------------------------------------------------

    private val handleListener = object : EdgeHandle.Listener {
        override fun onPullStart() = showPanel()

        override fun onPull(distance: Float) = motion.follow(distance / motion.travel)

        override fun onPullEnd(velocity: Float) {
            val quick = dp(QUICK_PULL_DP)
            if (velocity > quick || velocity > -quick && motion.progress > PULL_OPENS) openPanel(velocity)
            else closePanel(velocity)
        }

        override fun onTap() {
            showPanel()
            openPanel()
        }

        override fun onMoveBy(dy: Float) = moveHandleBy(dy)
        override fun onMoveEnd() = saveHandlePosition()
    }

    private fun updateHandle() {
        val show = screenOn && gamePackage.value.isNotEmpty()
        if (show && handleView == null) addHandle() else if (!show && handleView != null) removeHandle()
    }

    private fun addHandle() {
        val params = overlayParams(
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            dp(EdgeHandle.WIDTH_DP), dp(EdgeHandle.HEIGHT_DP), "GamePanelHandle",
        )
        positionHandle(params)
        val view = EdgeHandle(this, prefs.handleOnRight, handleListener)
        runCatching { windowManager.addView(view, params) }
            .onSuccess {
                handleView = view
                handleParams = params
            }
            .onFailure { Logging.e(TAG, "addView handle failed", it) }
    }

    private fun positionHandle(params: WindowManager.LayoutParams) {
        val bounds = windowManager.currentWindowMetrics.bounds
        params.gravity = Gravity.TOP or if (prefs.handleOnRight) Gravity.RIGHT else Gravity.LEFT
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
        handleView?.let { runCatching { windowManager.removeViewImmediate(it) } }
        handleView = null
        handleParams = null
    }

    // ---- Panel ---------------------------------------------------------------------------------

    /** Builds the panel out of sight, once the game has had its first moments to itself. */
    private val preparePanel = Runnable { if (gamePackage.value.isNotEmpty()) buildPanel() }

    private fun buildPanel() {
        if (panelView != null) return
        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@GamePanelService)
            setViewTreeSavedStateRegistryOwner(this@GamePanelService)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            visibility = View.GONE
            setContent { GamePanelOverlay(this@GamePanelService, fromRight = prefs.handleOnRight) }
        }
        // One layer above the floating apps, so the panel always comes out on top of them.
        val params = overlayParams(
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            "GamePanel",
        )
        runCatching { windowManager.addView(view, params) }
            .onSuccess { panelView = view }
            .onFailure { Logging.e(TAG, "addView panel failed", it) }
        favorites.value.forEach(shelf::icon)
    }

    /** Puts the panel on screen at its current position, which is just outside the edge. */
    private fun showPanel() {
        if (gamePackage.value.isEmpty()) return
        buildPanel()
        refreshToggles()
        mode.value = modeFor(gamePackage.value)
        motion.follow(motion.progress)
        panelView?.visibility = View.VISIBLE
        handleView?.animate()?.alpha(0f)?.setDuration(100)?.start()
        panelOpen.value = true
        startStats()
        loadPlayTime()
    }

    private fun openPanel(velocity: Float = 0f) {
        if (panelView == null) return
        handleView?.visibility = View.GONE
        motion.settle(lifecycleScope, true, velocity)
    }

    /** Lets the panel slide out; [velocity] is the speed towards open, in pixels per second. */
    fun closePanel(velocity: Float = 0f) {
        if (panelView?.visibility != View.VISIBLE) return
        motion.settle(lifecycleScope, false, velocity, ::hidePanel)
    }

    private fun hidePanel() {
        statsJob?.cancel()
        statsJob = null
        motion.follow(0f)
        panelView?.visibility = View.GONE
        handleView?.wake()
        panelOpen.value = false
    }

    private fun removePanel() {
        panelView?.let {
            it.disposeComposition()
            runCatching { windowManager.removeViewImmediate(it) }
        }
        panelView = null
    }

    fun openSettings() {
        closePanel()
        runCatching {
            startActivityAsUser(
                Intent(this, GamePanelActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                // Without this it opens on the focused display, which may be a floating app's.
                ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle(),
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

    /** Brightness slider position 0..1, on the same curve as the system's own slider. */
    fun brightness(): Float {
        val info = display()?.brightnessInfo ?: return 0.5f
        val gamma = BrightnessUtils.convertLinearToGammaFloat(
            info.brightness, info.brightnessMinimum, info.brightnessMaximum,
        )
        return gamma.toFloat() / BrightnessUtils.GAMMA_SPACE_MAX
    }

    /** While the slider moves only the backlight follows; [save] stores the final value. */
    fun setBrightness(value: Float, save: Boolean) {
        val info = display()?.brightnessInfo ?: return
        val linear = BrightnessUtils.convertGammaToLinearFloat(
            (value * BrightnessUtils.GAMMA_SPACE_MAX).toInt(), info.brightnessMinimum, info.brightnessMaximum,
        )
        val dm = getSystemService(DisplayManager::class.java)
        runCatching {
            if (save) dm.setBrightness(Display.DEFAULT_DISPLAY, linear)
            else dm.setTemporaryBrightness(Display.DEFAULT_DISPLAY, linear)
        }.onFailure { Logging.e(TAG, "brightness failed", it) }
    }

    private fun display(): Display? =
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)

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

    /** Opens [pkg] over the game, growing out of [from]; [small] puts it in the top-right corner. */
    fun launchFloating(pkg: String, from: PointF?, small: Boolean = prefs.floatingStartsSmall) {
        closePanel()
        floats.firstOrNull { it.pkg == pkg }?.let { return it.reopen() }
        while (floats.size >= MAX_FLOATS) floats.removeAt(0).close()
        val app = FloatingApp(
            this, pkg, shelf.icon(pkg).value?.asAndroidBitmap(), prefs, small, from,
            miniSlot = { app, right ->
                floats.takeWhile { it !== app }.count { it.isMini && it.isMiniOnRight == right }
            },
            onClosed = { floats.remove(it) },
        )
        if (app.open()) floats += app
    }

    // ---- Helpers -------------------------------------------------------------------------------

    private fun overlayParams(type: Int, width: Int, height: Int, name: String) = WindowManager.LayoutParams(
        width,
        height,
        type,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            // One finger can stay on the game while another uses the panel.
            WindowManager.LayoutParams.FLAG_SPLIT_TOUCH,
        PixelFormat.TRANSLUCENT,
    ).apply {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
        setTrustedOverlay()
        title = name
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "GamePanelService"
        private const val FAST_INTERVAL = 500L
        private const val SLOW_EVERY = 4
        private const val FPS_HISTORY = 40
        private const val SCREENSHOT_DELAY_MS = 450L
        private const val PREPARE_DELAY_MS = 1500L

        /** More windows than this and the oldest one closes. */
        private const val MAX_FLOATS = 2

        /** Part of the way after which letting go opens the panel. */
        private const val PULL_OPENS = 0.3f
        private const val QUICK_PULL_DP = 220
    }
}
