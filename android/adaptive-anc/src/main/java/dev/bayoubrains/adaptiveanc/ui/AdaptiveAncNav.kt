/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 */
package dev.bayoubrains.adaptiveanc.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.bayoubrains.adaptiveanc.R
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.launch

private data class Destination(val route: String, val label: String)

private val destinations = listOf(
    Destination("dashboard", "Dashboard"),
    Destination("progressive", "Progressive ANC"),
    Destination("history", "Noise history"),
    Destination("calibration", "Calibration"),
    Destination("diagnostics", "Bluetooth diagnostics"),
    Destination("settings", "Settings"),
    Destination("profiles", "Profiles"),
    Destination("simulation", "Simulation"),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdaptiveAncNav() {
    val nav = rememberNavController()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route ?: "dashboard"
    val title = destinations.firstOrNull { it.route == route }?.label ?: "Adaptive ANC"

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet {
                Text(
                    stringResource(R.string.product_title),
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 16.dp),
                )
                Text(
                    stringResource(R.string.product_model),
                    modifier = Modifier.padding(horizontal = 28.dp),
                )
                destinations.forEach { destination ->
                    NavigationDrawerItem(
                        label = { Text(destination.label) },
                        selected = route == destination.route,
                        onClick = {
                            nav.navigate(destination.route) {
                                launchSingleTop = true
                                popUpTo("dashboard")
                            }
                            scope.launch { drawer.close() }
                        },
                    )
                }
            }
        },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(title) },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawer.open() } }) {
                            Text("Menu")
                        }
                    },
                )
            },
        ) { padding ->
            NavHost(
                navController = nav,
                startDestination = "dashboard",
                modifier = Modifier.padding(padding),
            ) {
                composable("dashboard") { DashboardScreen() }
                composable("progressive") { ProgressiveScreen() }
                composable("history") { HistoryScreen() }
                composable("calibration") { CalibrationScreen() }
                composable("diagnostics") { DiagnosticsScreen() }
                composable("settings") { SettingsScreen() }
                composable("profiles") { ProfilesScreen() }
                composable("simulation") { SimulationScreen() }
            }
        }
    }
}
