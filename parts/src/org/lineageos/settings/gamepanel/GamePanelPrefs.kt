/*
 * SPDX-FileCopyrightText: 2026 Taha Keleş
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.gamepanel

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.UserHandle
import android.provider.Settings
import org.lineageos.settings.gamepanel.ui.PanelTheme
import org.lineageos.settings.thermal.ThermalUtils

/** Game panel settings and game detection. */
class GamePanelPrefs private constructor(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("game_panel", Context.MODE_PRIVATE)

    var isEnabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
            if (value) startService() else stopService()
        }

    /** Apps shown in the panel's app row, opened as floating windows. */
    var favorites: List<String>
        get() = prefs.getString(KEY_FAVORITES, null)?.split(',')?.filter { it.isNotEmpty() }
            ?: DEFAULT_FAVORITES.filter(::isInstalled)
        set(value) = prefs.edit().putString(KEY_FAVORITES, value.joinToString(",")).apply()

    /** Left edge by default; true puts the handle on the right edge. */
    var handleOnRight: Boolean
        get() = prefs.getBoolean(KEY_HANDLE_RIGHT, false)
        set(value) = prefs.edit().putBoolean(KEY_HANDLE_RIGHT, value).apply()

    var theme: PanelTheme
        get() = runCatching { PanelTheme.valueOf(prefs.getString(KEY_THEME, null)!!) }
            .getOrDefault(PanelTheme.WALLPAPER)
        set(value) = prefs.edit().putString(KEY_THEME, value.name).apply()

    /** Open floating apps as the small top-right window instead of the large one. */
    var floatingStartsSmall: Boolean
        get() = prefs.getBoolean(KEY_FLOAT_SMALL, false)
        set(value) = prefs.edit().putBoolean(KEY_FLOAT_SMALL, value).apply()

    /** Vertical position of the handle, as a fraction of the screen height. */
    var handleY: Float
        get() = prefs.getFloat(KEY_HANDLE_Y, 0.3f)
        set(value) = prefs.edit().putFloat(KEY_HANDLE_Y, value.coerceIn(0.05f, 0.85f)).apply()

    /**
     * Games use the Gaming or Benchmark thermal profile. The panel's quiet mode moves a game to
     * the default profile, so games seen once are remembered and stay games.
     */
    fun isGame(packageName: String): Boolean {
        if (packageName.isEmpty() || packageName == context.packageName) return false
        if (packageName in knownGames) return true
        val state = ThermalUtils.getInstance(context).getStateForPackage(packageName)
        return state == ThermalUtils.ThermalState.GAMING || state == ThermalUtils.ThermalState.BENCHMARK
    }

    private val knownGames: Set<String>
        get() = prefs.getStringSet(KEY_KNOWN_GAMES, emptySet()) ?: emptySet()

    fun rememberGame(packageName: String) {
        if (packageName in knownGames) return
        prefs.edit().putStringSet(KEY_KNOWN_GAMES, knownGames + packageName).apply()
    }

    fun isInstalled(packageName: String): Boolean =
        context.packageManager.getLaunchIntentForPackage(packageName) != null

    /** Where a window was last left: x and y as fractions of the free room, then its scale. */
    fun floatPlace(landscape: Boolean): FloatArray? =
        prefs.getString(floatPlaceKey(landscape), null)?.split(',')?.mapNotNull { it.toFloatOrNull() }
            ?.takeIf { it.size == 3 }?.toFloatArray()

    fun saveFloatPlace(landscape: Boolean, place: FloatArray) =
        prefs.edit().putString(floatPlaceKey(landscape), place.joinToString(",")).apply()

    private fun floatPlaceKey(landscape: Boolean) = KEY_FLOAT_PLACE + if (landscape) "land" else "port"

    fun observe(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(listener)

    fun stopObserving(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    /**
     * Earlier versions switched on freeform windows for the whole system. Floating apps have their
     * own display now, so the two settings go back to their defaults once.
     */
    private fun undoFreeformSettings() {
        if (prefs.getBoolean(KEY_FREEFORM_UNDONE, false)) return
        runCatching {
            Settings.Global.putInt(context.contentResolver, "enable_freeform_support", 0)
            Settings.Global.putInt(context.contentResolver, "force_resizable_activities", 0)
            prefs.edit().putBoolean(KEY_FREEFORM_UNDONE, true).apply()
        }
    }

    fun startServiceIfEnabled() {
        if (isEnabled) startService()
    }

    private fun startService() {
        undoFreeformSettings()
        context.startServiceAsUser(Intent(context, GamePanelService::class.java), UserHandle.CURRENT)
    }

    private fun stopService() {
        context.stopServiceAsUser(Intent(context, GamePanelService::class.java), UserHandle.CURRENT)
    }

    companion object {
        private const val KEY_ENABLED = "game_panel_enabled"
        private const val KEY_FAVORITES = "game_panel_favorites"
        private const val KEY_HANDLE_RIGHT = "game_panel_handle_right"
        private const val KEY_HANDLE_Y = "game_panel_handle_y"
        private const val KEY_KNOWN_GAMES = "game_panel_known_games"
        private const val KEY_THEME = "game_panel_theme"
        private const val KEY_FLOAT_SMALL = "game_panel_float_small"
        private const val KEY_FLOAT_PLACE = "game_panel_float_place_"
        private const val KEY_FREEFORM_UNDONE = "game_panel_freeform_undone"

        private val DEFAULT_FAVORITES = listOf(
            "com.zhiliaoapp.musically", // TikTok
            "com.ss.android.ugc.trill", // TikTok (Asia)
            "com.google.android.youtube",
            "com.whatsapp",
            "org.telegram.messenger",
            "com.instagram.android",
            "com.carriez.flutter_hbb", // RustDesk
        )

        @Volatile
        private var instance: GamePanelPrefs? = null

        fun getInstance(context: Context): GamePanelPrefs =
            instance ?: synchronized(this) {
                instance ?: GamePanelPrefs(context.applicationContext).also { instance = it }
            }
    }
}
