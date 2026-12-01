/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.bayoubrains.adaptiveanc.ui.AdaptiveAncNav
import dev.bayoubrains.adaptiveanc.ui.theme.AdaptiveAncTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AdaptiveAncTheme {
                AdaptiveAncNav()
            }
        }
    }
}
