/*
 * SPDX-FileCopyrightText: 2026 Taha Keleş
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.gamepanel

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import org.lineageos.settings.gamepanel.ui.GamePanelScreen
import org.lineageos.settings.ui.ExpressiveTheme

class GamePanelActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ExpressiveTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    GamePanelScreen(onBackPressed = { finish() })
                }
            }
        }
    }
}
