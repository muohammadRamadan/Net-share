package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.BridgeMode
import com.example.model.BridgeRuntimeState
import com.example.model.BridgeStatus
import com.example.model.ProxyConfig
import com.example.model.ShizukuStatus
import com.example.model.WifiCredentialHelper
import com.example.network.ByteFormat
import com.example.ui.components.BroadcastOrb
import com.example.ui.components.CopyableCredentialRow
import com.example.ui.components.LtrText
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusPill
import com.example.ui.components.ThroughputChart
import com.example.ui.theme.MonoValueLarge
import com.example.ui.theme.MonoValueSmall

@Composable
fun BroadcastScreen(
    runtime: BridgeRuntimeState,
    config: ProxyConfig,
    shizukuStatus: ShizukuStatus,
    hasWifiPermission: Boolean,
    onRequestPermissions: () -> Unit,
    onRequestShizukuPermission: () -> Unit,
    onOpenShizuku: () -> Unit,
    onOpenHotspotSettings: () -> Unit,
    onToggleBroadcast: () -> Unit,
    onSelectMode: (BridgeMode) -> Unit,
    onSaveCustomWifi: (enabled: Boolean, name: String, password: String) -> Unit,
    onCopy: (label: String, value: String) -> Unit,
    onRefresh: () -> Unit,
    onOpenVpnSettings: () -> Unit,
    onOpenGuide: () -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val isActive = runtime.status == BridgeStatus.ACTIVE
    val vpnActive = runtime.vpnInfo.isVpnActive
    var passwordVisible by remember { mutableStateOf(false) }
    var showEditWifiDialog by remember { mutableStateOf(false) }

    if (showEditWifiDialog) {
        EditWifiCredentialsDialog(
            initialEnabled = config.customWifiEnabled,
            initialName = config.customWifiName,
            initialPassword = config.customWifiPassword,
            isBroadcastActive = isActive,
            onDismiss = { showEditWifiDialog = false },
            onSave = { enabled, name, password ->
                onSaveCustomWifi(enabled, name, password)
                showEditWifiDialog = false
            },
        )
    }

    val displayHostIp = runtime.credentials.hostIp
        ?.takeIf { it.isNotBlank() && it != "0.0.0.0" }
        ?: runtime.vpnInfo.localShareIp
        ?: "192.168.49.1"
    val httpPort = if (isActive) runtime.activeHttpPort else config.httpPort
    val socksPort = if (isActive) runtime.activeSocksPort else config.socksPort
    val pacUrl = "http://$displayHostIp:$httpPort/proxy.pac"

    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = modifier.fillMaxSize(),
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Header Row
            item {
                val devName = stringResource(R.string.dev_name)
                val devPhone = stringResource(R.string.dev_phone)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.headlineMedium,
                            color = colorScheme.onBackground,
                        )
                        Text(
                            text = stringResource(R.string.app_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { onCopy("رقم المطور", devPhone) }
                                .padding(vertical = 1.dp)
                                .testTag("header_dev_credit"),
                        ) {
                            LtrText(
                                text = devName,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colorScheme.primary.copy(alpha = 0.9f),
                            )
                            LtrText(
                                text = devPhone,
                                style = MonoValueSmall.copy(fontSize = MaterialTheme.typography.labelSmall.fontSize),
                                color = colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.testTag("refresh_status_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.cd_refresh),
                            tint = colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // Live VPN Status Banner
            item {
                VpnStatusBanner(
                    vpnActive = vpnActive,
                    interfaceName = runtime.vpnInfo.vpnInterfaceName,
                    upstreamTransport = runtime.vpnInfo.upstreamTransport,
                    killSwitchActive = config.killSwitchEnabled,
                    onOpenVpnSettings = onOpenVpnSettings,
                )
            }

            // Runtime Error Banner
            item {
                AnimatedVisibility(
                    visible = !runtime.errorMessage.isNullOrBlank(),
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    Surface(
                        color = colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, colorScheme.error.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = colorScheme.error,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = runtime.errorMessage ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = onDismissError) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "إغلاق",
                                    tint = colorScheme.error,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Show live Shizuku diagnostics right under the warning banner while broadcasting
            item {
                AnimatedVisibility(
                    visible = config.mode == BridgeMode.SHIZUKU_HOTSPOT && runtime.shizukuTunnelRunning,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    ShizukuSetupCard(
                        status = shizukuStatus,
                        isActive = runtime.shizukuTunnelRunning,
                        ifaceName = runtime.shizukuInterfaceName,
                        statusNote = runtime.credentials.note,
                        hasUpstreamWarning = !runtime.errorMessage.isNullOrBlank(),
                        onCopyDiagnostics = { text -> onCopy("تشخيص Shizuku", text) },
                        onGrantPermission = onRequestShizukuPermission,
                        onOpenShizuku = onOpenShizuku,
                        onOpenHotspotSettings = onOpenHotspotSettings,
                    )
                }
            }

            // Permission Banner (only shown if missing and mode needs Wi-Fi Direct / Local Hotspot)
            item {
                AnimatedVisibility(
                    visible = !hasWifiPermission &&
                        (config.mode == BridgeMode.WIFI_DIRECT || config.mode == BridgeMode.LOCAL_HOTSPOT),
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    Surface(
                        color = colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, colorScheme.secondary.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.Security,
                                    contentDescription = null,
                                    tint = colorScheme.secondary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.permission_required_title),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = colorScheme.onSecondaryContainer,
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = stringResource(R.string.permission_required_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Button(
                                onClick = onRequestPermissions,
                                modifier = Modifier.testTag("grant_permissions_button"),
                            ) {
                                Text(stringResource(R.string.permission_grant))
                            }
                        }
                    }
                }
            }

            // Hero Broadcast Orb Card
            item {
                Surface(
                    color = colorScheme.surface,
                    shape = MaterialTheme.shapes.extraLarge,
                    border = BorderStroke(
                        1.dp,
                        if (isActive) {
                            (if (vpnActive) colorScheme.primary else colorScheme.tertiary).copy(alpha = 0.38f)
                        } else {
                            colorScheme.outlineVariant
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                brush = Brush.verticalGradient(
                                    colors = listOf(
                                        if (isActive && vpnActive) colorScheme.primaryContainer.copy(alpha = 0.35f)
                                        else if (isActive) colorScheme.tertiaryContainer.copy(alpha = 0.32f)
                                        else colorScheme.surfaceContainerLow,
                                        colorScheme.surface,
                                    )
                                )
                            )
                            .padding(vertical = 18.dp, horizontal = 16.dp),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (isActive) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    StatusPill(
                                        label = ByteFormat.formatUptime(runtime.telemetry.startedAtMs),
                                        dotColor = if (vpnActive) colorScheme.primary else colorScheme.tertiary,
                                        containerColor = colorScheme.surfaceContainer,
                                        contentColor = colorScheme.onSurface,
                                    )
                                    if (runtime.httpServerRunning) {
                                        StatusPill(
                                            label = "HTTP :$httpPort",
                                            dotColor = colorScheme.primary,
                                            containerColor = colorScheme.surfaceContainer,
                                            contentColor = colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (runtime.socksServerRunning) {
                                        StatusPill(
                                            label = "SOCKS5 :$socksPort",
                                            dotColor = colorScheme.secondary,
                                            containerColor = colorScheme.surfaceContainer,
                                            contentColor = colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                            }

                            BroadcastOrb(
                                status = runtime.status,
                                isVpnActive = vpnActive,
                                onClick = {
                                    when {
                                        isActive -> onToggleBroadcast()
                                        config.mode == BridgeMode.SHIZUKU_HOTSPOT && !shizukuStatus.isReady -> {
                                            if (shizukuStatus.isRunning && !shizukuStatus.hasPermission) {
                                                onRequestShizukuPermission()
                                            } else {
                                                onOpenShizuku()
                                            }
                                        }
                                        !hasWifiPermission && (config.mode == BridgeMode.WIFI_DIRECT || config.mode == BridgeMode.LOCAL_HOTSPOT) -> {
                                            onRequestPermissions()
                                        }
                                        else -> onToggleBroadcast()
                                    }
                                },
                            )

                            if (runtime.shizukuTunnelRunning) {
                                Spacer(modifier = Modifier.height(8.dp))
                                val hasWarning = !runtime.errorMessage.isNullOrBlank()
                                StatusPill(
                                    label = if (hasWarning) {
                                        "لم يُؤكَّد تحويل نقطة الاتصال — راجع التشخيص"
                                    } else {
                                        stringResource(R.string.shizuku_no_proxy_badge)
                                    },
                                    dotColor = if (hasWarning) colorScheme.tertiary else colorScheme.primary,
                                    containerColor = if (hasWarning) colorScheme.tertiaryContainer else colorScheme.primaryContainer,
                                    contentColor = if (hasWarning) colorScheme.tertiary else colorScheme.primary,
                                    icon = if (hasWarning) Icons.Rounded.WarningAmber else Icons.Rounded.VerifiedUser,
                                )
                            }

                            if (runtime.killSwitchTriggered) {
                                Spacer(modifier = Modifier.height(8.dp))
                                StatusPill(
                                    label = "مفتاح الإيقاف نشط: تم حجب الاتصال",
                                    dotColor = colorScheme.error,
                                    containerColor = colorScheme.errorContainer,
                                    contentColor = colorScheme.error,
                                    icon = Icons.Rounded.WarningAmber,
                                )
                            }
                        }
                    }
                }
            }

            // Sharing Mode Selector (2x2 clean grid)
            item {
                SectionHeader(
                    title = stringResource(R.string.mode_section_title),
                    icon = Icons.Rounded.Router,
                )
                Spacer(modifier = Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        ModeOptionCard(
                            title = stringResource(R.string.mode_shizuku),
                            subtitle = stringResource(R.string.mode_shizuku_sub),
                            icon = Icons.Rounded.VerifiedUser,
                            selected = config.mode == BridgeMode.SHIZUKU_HOTSPOT,
                            enabled = !isActive,
                            onClick = { onSelectMode(BridgeMode.SHIZUKU_HOTSPOT) },
                            testTag = "mode_shizuku_hotspot",
                            modifier = Modifier.weight(1f),
                        )
                        ModeOptionCard(
                            title = stringResource(R.string.mode_wifi_direct),
                            subtitle = "مستقلة",
                            icon = Icons.Rounded.WifiTethering,
                            selected = config.mode == BridgeMode.WIFI_DIRECT,
                            enabled = !isActive,
                            onClick = { onSelectMode(BridgeMode.WIFI_DIRECT) },
                            testTag = "mode_wifi_direct",
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        ModeOptionCard(
                            title = stringResource(R.string.mode_local_hotspot),
                            subtitle = "محلية",
                            icon = Icons.Rounded.Wifi,
                            selected = config.mode == BridgeMode.LOCAL_HOTSPOT,
                            enabled = !isActive,
                            onClick = { onSelectMode(BridgeMode.LOCAL_HOTSPOT) },
                            testTag = "mode_local_hotspot",
                            modifier = Modifier.weight(1f),
                        )
                        ModeOptionCard(
                            title = stringResource(R.string.mode_existing_wifi),
                            subtitle = "راوتر/هوتسبوت",
                            icon = Icons.Rounded.Lan,
                            selected = config.mode == BridgeMode.EXISTING_WIFI,
                            enabled = !isActive,
                            onClick = { onSelectMode(BridgeMode.EXISTING_WIFI) },
                            testTag = "mode_existing_wifi",
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // Shizuku Live Setup Card (visible below mode selector before broadcast starts)
            item {
                AnimatedVisibility(
                    visible = config.mode == BridgeMode.SHIZUKU_HOTSPOT && !runtime.shizukuTunnelRunning,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    ShizukuSetupCard(
                        status = shizukuStatus,
                        isActive = runtime.shizukuTunnelRunning,
                        ifaceName = runtime.shizukuInterfaceName,
                        statusNote = runtime.credentials.note,
                        hasUpstreamWarning = false,
                        onCopyDiagnostics = { text -> onCopy("تشخيص Shizuku", text) },
                        onGrantPermission = onRequestShizukuPermission,
                        onOpenShizuku = onOpenShizuku,
                        onOpenHotspotSettings = onOpenHotspotSettings,
                    )
                }
            }

            // Credentials Card
            item {
                Surface(
                    color = colorScheme.surface,
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(16.dp),
                    ) {
                        SectionHeader(
                            title = stringResource(R.string.credentials_title),
                            icon = Icons.Rounded.Key,
                            trailing = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(
                                        onClick = { showEditWifiDialog = true },
                                        modifier = Modifier.testTag("edit_wifi_credentials_button"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Edit,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(stringResource(R.string.edit_wifi_button))
                                    }
                                    TextButton(
                                        onClick = {
                                            val full = buildString {
                                                if (!runtime.credentials.ssid.isNullOrBlank()) {
                                                    append("SSID: ${runtime.credentials.ssid}\n")
                                                }
                                                if (!runtime.credentials.password.isNullOrBlank()) {
                                                    append("Password: ${runtime.credentials.password}\n")
                                                }
                                                append("Proxy Host: $displayHostIp\n")
                                                append("HTTP Port: $httpPort\n")
                                                if (config.socksEnabled) append("SOCKS5 Port: $socksPort\n")
                                                append("PAC URL: $pacUrl")
                                            }
                                            onCopy("بيانات البث", full)
                                        },
                                        modifier = Modifier.testTag("copy_all_credentials_button"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.ContentCopy,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(stringResource(R.string.credentials_copy_all))
                                    }
                                }
                            },
                        )

                        if (config.customWifiEnabled && config.customWifiName.isNotBlank() && runtime.credentials.ssid.isNullOrBlank()) {
                            val previewSsid = WifiCredentialHelper.normalizeDirectSsid(config.customWifiName)
                            Surface(
                                color = colorScheme.primaryContainer.copy(alpha = 0.35f),
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                ) {
                                    Text(
                                        text = "اسم الشبكة المخصص:",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colorScheme.onSurfaceVariant,
                                    )
                                    LtrText(
                                        text = previewSsid,
                                        style = MonoValueSmall.copy(fontWeight = FontWeight.Bold),
                                        color = colorScheme.primary,
                                    )
                                }
                            }
                        }

                        if (!runtime.credentials.note.isNullOrBlank() && !runtime.shizukuTunnelRunning) {
                            Text(
                                text = runtime.credentials.note,
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSurfaceVariant,
                            )
                        }

                        if (!runtime.credentials.ssid.isNullOrBlank()) {
                            CopyableCredentialRow(
                                label = stringResource(R.string.credentials_ssid),
                                value = runtime.credentials.ssid,
                                onCopy = { onCopy("SSID", runtime.credentials.ssid) },
                                testTag = "copy_ssid_button",
                            )
                        }

                        if (!runtime.credentials.password.isNullOrBlank()) {
                            CopyableCredentialRow(
                                label = stringResource(R.string.credentials_password),
                                value = runtime.credentials.password,
                                isSecret = true,
                                secretVisible = passwordVisible,
                                onToggleSecret = { passwordVisible = !passwordVisible },
                                onCopy = { onCopy("كلمة المرور", runtime.credentials.password) },
                                testTag = "copy_password_button",
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CopyableCredentialRow(
                                label = stringResource(R.string.credentials_host_ip),
                                value = displayHostIp,
                                onCopy = { onCopy("IP", displayHostIp) },
                                testTag = "copy_ip_button",
                                modifier = Modifier.weight(1.45f),
                            )
                            CopyableCredentialRow(
                                label = stringResource(R.string.credentials_http_port),
                                value = httpPort.toString(),
                                onCopy = { onCopy("المنفذ", httpPort.toString()) },
                                testTag = "copy_http_port_button",
                                modifier = Modifier.weight(1f),
                            )
                        }

                        if (config.socksEnabled) {
                            CopyableCredentialRow(
                                label = stringResource(R.string.credentials_socks_port),
                                value = "$displayHostIp:$socksPort",
                                onCopy = { onCopy("SOCKS5", "$displayHostIp:$socksPort") },
                                testTag = "copy_socks_button",
                            )
                        }

                        CopyableCredentialRow(
                            label = stringResource(R.string.credentials_pac_url),
                            value = pacUrl,
                            onCopy = { onCopy("PAC URL", pacUrl) },
                            testTag = "copy_pac_url_button",
                        )

                        OutlinedButton(
                            onClick = onOpenGuide,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("open_setup_guide_button"),
                        ) {
                            Text("شرح خطوات ربط الهاتف الثاني")
                        }
                    }
                }
            }

            // Live Throughput Sparkline Card
            item {
                val telemetry = runtime.telemetry
                Surface(
                    color = colorScheme.surface,
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        SectionHeader(
                            title = stringResource(R.string.stats_live_speed),
                            icon = Icons.Rounded.Speed,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        ThroughputChart(samples = telemetry.speedHistory)
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            MetricMiniCard(
                                label = stringResource(R.string.stats_download),
                                value = ByteFormat.formatSpeed(telemetry.downloadSpeedBps),
                                subValue = ByteFormat.formatBytes(telemetry.totalDownloadBytes),
                                accent = colorScheme.primary,
                                icon = Icons.Rounded.ArrowDownward,
                                modifier = Modifier.weight(1f),
                            )
                            MetricMiniCard(
                                label = stringResource(R.string.stats_upload),
                                value = ByteFormat.formatSpeed(telemetry.uploadSpeedBps),
                                subValue = ByteFormat.formatBytes(telemetry.totalUploadBytes),
                                accent = colorScheme.secondary,
                                icon = Icons.Rounded.ArrowUpward,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            MetricMiniCard(
                                label = stringResource(R.string.stats_connections),
                                value = telemetry.activeConnections.toString(),
                                subValue = "${telemetry.totalRequests} طلب",
                                accent = colorScheme.onSurface,
                                icon = Icons.Rounded.Devices,
                                modifier = Modifier.weight(1f),
                            )
                            MetricMiniCard(
                                label = stringResource(R.string.stats_total),
                                value = ByteFormat.formatBytes(
                                    telemetry.totalDownloadBytes + telemetry.totalUploadBytes
                                ),
                                subValue = runtime.vpnInfo.upstreamTransport,
                                accent = if (vpnActive) colorScheme.primary else colorScheme.tertiary,
                                icon = Icons.Rounded.Lan,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun VpnStatusBanner(
    vpnActive: Boolean,
    interfaceName: String?,
    upstreamTransport: String,
    killSwitchActive: Boolean,
    onOpenVpnSettings: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val accent = if (vpnActive) colorScheme.primary else colorScheme.tertiary
    val container = if (vpnActive) colorScheme.primaryContainer.copy(alpha = 0.45f)
    else colorScheme.tertiaryContainer.copy(alpha = 0.5f)

    Surface(
        color = container,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.16f)),
            ) {
                Icon(
                    imageVector = if (vpnActive) Icons.Rounded.VerifiedUser else Icons.Rounded.Shield,
                    contentDescription = stringResource(R.string.cd_vpn_icon),
                    tint = accent,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (vpnActive) R.string.vpn_status_connected else R.string.vpn_status_disconnected
                        ),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = accent,
                    )
                    if (!interfaceName.isNullOrBlank()) {
                        LtrText(
                            text = interfaceName,
                            style = MonoValueSmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                    }
                    if (killSwitchActive) {
                        Text(
                            text = "حماية التسريب",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = if (vpnActive) {
                        "المصدر: $upstreamTransport — تمرير مشفّر جاهز"
                    } else {
                        stringResource(R.string.vpn_status_hint_inactive)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!vpnActive) {
                Button(
                    onClick = onOpenVpnSettings,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accent,
                        contentColor = colorScheme.onTertiary,
                    ),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("open_vpn_settings_button"),
                ) {
                    Text("تفعيل", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun ModeOptionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val borderColor = if (selected) colorScheme.primary else colorScheme.outlineVariant
    val bgColor = if (selected) colorScheme.primaryContainer.copy(alpha = 0.5f) else colorScheme.surface
    val contentTint = if (selected) colorScheme.primary else colorScheme.onSurfaceVariant

    Surface(
        color = bgColor,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor),
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(testTag),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) contentTint else contentTint.copy(alpha = 0.5f),
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                ),
                color = if (selected) colorScheme.onSurface else colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MetricMiniCard(
    label: String,
    value: String,
    subValue: String,
    accent: Color,
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier,
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            LtrText(
                text = value,
                style = MonoValueLarge.copy(fontWeight = FontWeight.Bold),
                color = colorScheme.onSurface,
            )
            Text(
                text = subValue,
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun EditWifiCredentialsDialog(
    initialEnabled: Boolean,
    initialName: String,
    initialPassword: String,
    isBroadcastActive: Boolean,
    onDismiss: () -> Unit,
    onSave: (enabled: Boolean, name: String, password: String) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    var enabled by remember { mutableStateOf(initialEnabled) }
    var name by remember { mutableStateOf(initialName) }
    var password by remember { mutableStateOf(initialPassword) }
    var passVisible by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_wifi_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.settings_custom_wifi_enabled),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = enabled,
                        onCheckedChange = {
                            enabled = it
                            errorText = null
                        },
                    )
                }

                if (enabled) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = {
                            name = it
                            errorText = null
                        },
                        label = { Text(stringResource(R.string.settings_custom_wifi_name)) },
                        placeholder = { Text("MyVPN") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val preview = WifiCredentialHelper.normalizeDirectSsid(name)
                    if (preview.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "الاسم الظاهر:",
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.onSurfaceVariant,
                            )
                            LtrText(
                                text = preview,
                                style = MonoValueSmall.copy(fontWeight = FontWeight.Bold),
                                color = colorScheme.primary,
                            )
                        }
                    }
                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            errorText = null
                        },
                        label = { Text(stringResource(R.string.settings_custom_wifi_password)) },
                        visualTransformation = if (passVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { passVisible = !passVisible }) {
                                Icon(
                                    imageVector = if (passVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = stringResource(
                                        if (passVisible) R.string.hide_password else R.string.reveal_password
                                    ),
                                )
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text(
                        text = "سيتم استخدام اسم وكلمة سر تلقائية من النظام.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                }

                if (!errorText.isNullOrBlank()) {
                    Text(
                        text = errorText ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.error,
                    )
                }
                if (isBroadcastActive) {
                    Text(
                        text = "أوقف البث وأعد تشغيله لتطبيق التغييرات.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.tertiary,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (enabled) {
                        val err = WifiCredentialHelper.validate(name, password)
                        if (err != null) {
                            errorText = err
                            return@Button
                        }
                    }
                    onSave(enabled, name.trim(), password)
                },
            ) {
                Text("حفظ")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("إلغاء")
            }
        },
    )
}

@Composable
private fun ShizukuSetupCard(
    status: ShizukuStatus,
    isActive: Boolean,
    ifaceName: String?,
    statusNote: String?,
    hasUpstreamWarning: Boolean,
    onCopyDiagnostics: (String) -> Unit,
    onGrantPermission: () -> Unit,
    onOpenShizuku: () -> Unit,
    onOpenHotspotSettings: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val (statusText, statusColor) = when {
        !status.isSupportedAndroid -> stringResource(R.string.shizuku_status_old_android) to colorScheme.error
        !status.isInstalled -> stringResource(R.string.shizuku_status_missing) to colorScheme.error
        !status.isRunning -> stringResource(R.string.shizuku_status_stopped) to colorScheme.tertiary
        !status.hasPermission -> stringResource(R.string.shizuku_status_no_perm) to colorScheme.tertiary
        hasUpstreamWarning -> "المنبع يحتاج مراجعة" to colorScheme.tertiary
        else -> stringResource(R.string.shizuku_status_ready) to colorScheme.primary
    }

    Surface(
        color = colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.shizuku_card_title),
                icon = Icons.Rounded.VerifiedUser,
                trailing = {
                    StatusPill(
                        label = when {
                            isActive && hasUpstreamWarning -> "تحذير"
                            isActive -> "نشط"
                            status.isReady -> "جاهز"
                            else -> "غير جاهز"
                        },
                        dotColor = if (isActive && !hasUpstreamWarning) colorScheme.primary else statusColor,
                        containerColor = colorScheme.surfaceContainer,
                        contentColor = if (isActive && !hasUpstreamWarning) colorScheme.primary else statusColor,
                    )
                },
            )

            if (isActive && !statusNote.isNullOrBlank()) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .background(colorScheme.surfaceContainer)
                        .padding(12.dp),
                ) {
                    LtrText(
                        text = statusNote,
                        style = MonoValueSmall.copy(lineHeight = MonoValueSmall.fontSize * 1.35f),
                        color = colorScheme.onSurface,
                        maxLines = Int.MAX_VALUE,
                    )
                    TextButton(
                        onClick = { onCopyDiagnostics(statusNote) },
                        modifier = Modifier
                            .align(Alignment.End)
                            .testTag("copy_shizuku_diag_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("نسخ التشخيص")
                    }
                }
            } else {
                Text(
                    text = if (isActive && !ifaceName.isNullOrBlank()) {
                        "النفق الشفاف نشط عبر ($ifaceName)."
                    } else {
                        statusText
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isActive) colorScheme.onSurface else colorScheme.onSurfaceVariant,
                )
            }

            if (!isActive) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .background(colorScheme.surfaceContainer)
                        .padding(12.dp),
                ) {
                    Text("1. شغّل VPN وافتح Shizuku عبر تصحيح الأخطاء اللاسلكي.", style = MaterialTheme.typography.bodySmall, color = colorScheme.onSurface)
                    Text("2. اضغط تشغيل البث أولاً (لينشئ النفق ويحوّل مسار النظام).", style = MaterialTheme.typography.bodySmall, color = colorScheme.onSurface)
                    Text("3. أعد تشغيل نقطة الاتصال إن لم تُعَد تلقائياً، ثم اتصل من الهاتف الثاني بدون بروكسي.", style = MaterialTheme.typography.bodySmall, color = colorScheme.primary)
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                when {
                    status.isSupportedAndroid && status.isRunning && !status.hasPermission -> {
                        Button(
                            onClick = onGrantPermission,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("shizuku_grant_button"),
                        ) {
                            Text(stringResource(R.string.shizuku_action_grant))
                        }
                    }
                    !status.isRunning || !status.isInstalled -> {
                        Button(
                            onClick = onOpenShizuku,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("shizuku_open_button"),
                        ) {
                            Text(stringResource(R.string.shizuku_action_open))
                        }
                    }
                }
                OutlinedButton(
                    onClick = onOpenHotspotSettings,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("open_hotspot_settings_button"),
                ) {
                    Text(stringResource(R.string.shizuku_action_hotspot))
                }
            }
        }
    }
}
