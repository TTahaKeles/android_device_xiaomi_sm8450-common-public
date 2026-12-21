/*
 * SPDX-FileCopyrightText: 2026 Taha Keleş
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.gamepanel.ui

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import org.lineageos.settings.R

/** Colour themes of the game panel. [WALLPAPER] follows the system's dynamic colours. */
enum class PanelTheme(@StringRes val label: Int, val swatch: Color?) {
    WALLPAPER(R.string.game_panel_theme_wallpaper, null),
    GREEN(R.string.game_panel_theme_green, Color(0xFFA5D396)),
    PURPLE(R.string.game_panel_theme_purple, Color(0xFFD0BCFF)),
    ORANGE(R.string.game_panel_theme_orange, Color(0xFFFFB68A)),
    LIGHT(R.string.game_panel_theme_light, Color(0xFF3F6837));

    fun colorScheme(context: Context): ColorScheme = when (this) {
        WALLPAPER -> dynamicDarkColorScheme(context)
        GREEN -> darkColorScheme(
            primary = Color(0xFFA5D396), onPrimary = Color(0xFF10380A),
            primaryContainer = Color(0xFF284F1F), onPrimaryContainer = Color(0xFFC1F0B0),
            secondaryContainer = Color(0xFF3C4B35), onSecondaryContainer = Color(0xFFD7E8CD),
            surface = Color(0xFF11140F), onSurface = Color(0xFFE1E4DA), onSurfaceVariant = Color(0xFFC3C8BB),
            surfaceContainer = Color(0xFF1D201B), surfaceContainerHigh = Color(0xFF272B25),
            surfaceContainerHighest = Color(0xFF32362F), outline = Color(0xFF8D9286),
            outlineVariant = Color(0xFF43483F),
        )
        PURPLE -> darkColorScheme(
            primary = Color(0xFFD0BCFF), onPrimary = Color(0xFF381E72),
            primaryContainer = Color(0xFF4F378B), onPrimaryContainer = Color(0xFFEADDFF),
            secondaryContainer = Color(0xFF4A4458), onSecondaryContainer = Color(0xFFE8DEF8),
            surface = Color(0xFF141218), onSurface = Color(0xFFE6E0E9), onSurfaceVariant = Color(0xFFCAC4D0),
            surfaceContainer = Color(0xFF211F26), surfaceContainerHigh = Color(0xFF2B2930),
            surfaceContainerHighest = Color(0xFF36343B), outline = Color(0xFF938F99),
            outlineVariant = Color(0xFF49454F),
        )
        ORANGE -> darkColorScheme(
            primary = Color(0xFFFFB68A), onPrimary = Color(0xFF522300),
            primaryContainer = Color(0xFF6F3A12), onPrimaryContainer = Color(0xFFFFDBC8),
            secondaryContainer = Color(0xFF5C4032), onSecondaryContainer = Color(0xFFFFDBC8),
            surface = Color(0xFF1A120D), onSurface = Color(0xFFF0DFD7), onSurfaceVariant = Color(0xFFD7C2B8),
            surfaceContainer = Color(0xFF271E19), surfaceContainerHigh = Color(0xFF322823),
            surfaceContainerHighest = Color(0xFF3D332D), outline = Color(0xFFA08D84),
            outlineVariant = Color(0xFF52443C),
        )
        LIGHT -> lightColorScheme(
            primary = Color(0xFF3F6837), onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFC0EFB0), onPrimaryContainer = Color(0xFF002200),
            secondaryContainer = Color(0xFFD7E8CD), onSecondaryContainer = Color(0xFF121F0E),
            surface = Color(0xFFF8FBF1), onSurface = Color(0xFF191D17), onSurfaceVariant = Color(0xFF43483F),
            surfaceContainer = Color(0xFFECEEE5), surfaceContainerHigh = Color(0xFFE6E9DF),
            surfaceContainerHighest = Color(0xFFE1E4DA), outline = Color(0xFF73796E),
            outlineVariant = Color(0xFFC3C8BB),
        )
    }
}
