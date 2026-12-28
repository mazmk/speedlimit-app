package com.mazmk.speedbreaker.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.mazmk.speedbreaker.AppViewModel
import com.mazmk.speedbreaker.R

private enum class Tab(val route: String, @StringRes val label: Int, @DrawableRes val icon: Int) {
    DASHBOARD("dashboard", R.string.dashboard, R.drawable.ic_dashboard),
    APPS("apps", R.string.apps, R.drawable.ic_apps),
    ACTIVITY("activity", R.string.activity, R.drawable.ic_activity),
    SETTINGS("settings", R.string.settings, R.drawable.ic_settings),
}

private const val APP_ROUTE = "apps/{packageName}"

@Composable
fun SpeedBreakerApp(
    viewModel: AppViewModel,
    needsConsent: () -> Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val navigation = rememberNavController()
    val entry by navigation.currentBackStackEntryAsState()
    var explaining by rememberSaveable { mutableStateOf(false) }

    fun open(tab: Tab) = navigation.navigate(tab.route) {
        popUpTo(navigation.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }

    NavigationSuiteScaffold(
        navigationSuiteItems = {
            for (tab in Tab.entries) {
                val route = entry?.destination?.route
                val selected = route == tab.route || (tab == Tab.APPS && route == APP_ROUTE)
                item(
                    selected = selected,
                    onClick = {
                        // Tapping Apps while looking at one app goes back to the list.
                        if (!selected) open(tab) else navigation.popBackStack(tab.route, false)
                    },
                    icon = { Icon(painterResource(tab.icon), contentDescription = null) },
                    label = {
                        val size = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 12.sp)
                        Text(stringResource(tab.label), maxLines = 1, autoSize = size)
                    },
                )
            }
        },
    ) {
        NavHost(
            navigation,
            startDestination = Tab.DASHBOARD.route,
            enterTransition = { fadeIn(tween(220)) + scaleIn(tween(220), initialScale = 0.97f) },
            exitTransition = { fadeOut(tween(120)) },
        ) {
            composable(Tab.DASHBOARD.route) {
                DashboardScreen(
                    viewModel,
                    onToggle = { on ->
                        if (!on) onStop() else if (needsConsent()) explaining = true else onStart()
                    },
                    onShowApps = { open(Tab.APPS) },
                )
            }
            composable(Tab.APPS.route) {
                AppsScreen(viewModel) { navigation.navigate("apps/$it") { launchSingleTop = true } }
            }
            composable(APP_ROUTE) {
                val packageName = it.arguments?.getString("packageName").orEmpty()
                AppScreen(viewModel, packageName, onBack = { navigation.popBackStack() })
            }
            composable(Tab.ACTIVITY.route) { ActivityScreen(viewModel) }
            composable(Tab.SETTINGS.route) { SettingsScreen(viewModel) }
        }
    }

    if (explaining) {
        AlertDialog(
            onDismissRequest = { explaining = false },
            title = { Text(stringResource(R.string.consent_title)) },
            text = { Text(stringResource(R.string.consent_text)) },
            confirmButton = {
                TextButton({
                    explaining = false
                    onStart()
                }) { Text(stringResource(R.string.continue_button)) }
            },
            dismissButton = {
                TextButton({ explaining = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}
