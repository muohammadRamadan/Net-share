package com.example.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.screens.BroadcastScreen
import com.example.ui.screens.DevicesScreen
import com.example.ui.screens.SettingsScreen
import kotlinx.coroutines.launch

private enum class AppTab(
    val route: String,
    val labelRes: Int,
    val activeIcon: ImageVector,
    val inactiveIcon: ImageVector,
) {
    BROADCAST("broadcast", R.string.nav_broadcast, Icons.Rounded.WifiTethering, Icons.Outlined.WifiTethering),
    DEVICES("devices", R.string.nav_devices, Icons.Rounded.Devices, Icons.Outlined.Devices),
    SETTINGS("settings", R.string.nav_settings, Icons.Rounded.Settings, Icons.Outlined.Settings),
}

@Composable
fun VpnBridgeApp(
    viewModel: BridgeViewModel,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val config by viewModel.config.collectAsStateWithLifecycle()
    val runtime by viewModel.runtimeState.collectAsStateWithLifecycle()
    val selfTestResult by viewModel.selfTestResult.collectAsStateWithLifecycle()
    val shizukuStatus by viewModel.shizukuStatus.collectAsStateWithLifecycle()

    var currentTab by remember { mutableStateOf(AppTab.BROADCAST) }

    val requiredWifiPermission = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
    }

    var hasWifiPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, requiredWifiPermission) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasWifiPermission = results[requiredWifiPermission] == true ||
            ContextCompat.checkSelfPermission(context, requiredWifiPermission) == PackageManager.PERMISSION_GRANTED
    }

    val requestNeededPermissions: () -> Unit = {
        val toRequest = buildList {
            add(requiredWifiPermission)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
        permissionLauncher.launch(toRequest)
    }

    // Back handler on secondary tabs returns cleanly to Broadcast cockpit
    BackHandler(enabled = currentTab != AppTab.BROADCAST) {
        currentTab = AppTab.BROADCAST
    }

    val showCopied: (String, String) -> Unit = { label, value ->
        viewModel.copyToClipboard(label, value)
        scope.launch {
            snackbarHostState.showSnackbar(context.getString(R.string.copied_snackbar, label))
        }
    }

    val colorScheme = MaterialTheme.colorScheme

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            containerColor = colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = colorScheme.surface,
                        tonalElevation = 0.dp,
                    ) {
                        AppTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.activeIcon else tab.inactiveIcon,
                                        contentDescription = stringResource(tab.labelRes),
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = colorScheme.primary,
                                    selectedTextColor = colorScheme.primary,
                                    indicatorColor = colorScheme.primaryContainer,
                                    unselectedIconColor = colorScheme.onSurfaceVariant,
                                    unselectedTextColor = colorScheme.onSurfaceVariant,
                                ),
                                modifier = Modifier.testTag("nav_${tab.route}"),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useRail) {
                    NavigationRail(containerColor = colorScheme.surface) {
                        AppTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.activeIcon else tab.inactiveIcon,
                                        contentDescription = stringResource(tab.labelRes),
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag("rail_${tab.route}"),
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    when (currentTab) {
                        AppTab.BROADCAST -> BroadcastScreen(
                            runtime = runtime,
                            config = config,
                            shizukuStatus = shizukuStatus,
                            hasWifiPermission = hasWifiPermission,
                            onRequestPermissions = requestNeededPermissions,
                            onRequestShizukuPermission = { viewModel.requestShizukuPermission() },
                            onOpenShizuku = { viewModel.openShizukuApp() },
                            onOpenHotspotSettings = { viewModel.openHotspotSettings() },
                            onToggleBroadcast = { viewModel.toggleBroadcast() },
                            onSelectMode = { viewModel.selectMode(it) },
                            onSaveCustomWifi = { enabled, name, password ->
                                viewModel.saveConfig(
                                    config.copy(
                                        customWifiEnabled = enabled,
                                        customWifiName = name,
                                        customWifiPassword = password,
                                    )
                                )
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        context.getString(R.string.settings_saved_snackbar)
                                    )
                                }
                            },
                            onCopy = showCopied,
                            onRefresh = { viewModel.refreshNetworkInfo() },
                            onOpenVpnSettings = { viewModel.openVpnSettings() },
                            onOpenGuide = { currentTab = AppTab.SETTINGS },
                            onDismissError = { viewModel.dismissError() },
                        )

                        AppTab.DEVICES -> DevicesScreen(
                            runtime = runtime,
                            onClearLogs = { viewModel.clearLogs() },
                        )

                        AppTab.SETTINGS -> SettingsScreen(
                            config = config,
                            runtime = runtime,
                            selfTestResult = selfTestResult,
                            onSaveConfig = { updated ->
                                viewModel.saveConfig(updated)
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        context.getString(R.string.settings_saved_snackbar)
                                    )
                                }
                            },
                            onToggleDarkTheme = { viewModel.toggleDarkTheme(it) },
                            onRunSelfTest = { viewModel.runSelfTest() },
                            onOpenWifiSettings = { viewModel.openWifiSettings() },
                            onCopy = showCopied,
                        )
                    }
                }
            }
        }
    }
}
