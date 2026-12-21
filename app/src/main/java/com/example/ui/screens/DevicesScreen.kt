package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.BridgeRuntimeState
import com.example.model.ConnectedClient
import com.example.model.LogCategory
import com.example.model.ProxyLogEntry
import com.example.network.ByteFormat
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.LtrText
import com.example.ui.theme.MonoValueMedium
import com.example.ui.theme.MonoValueSmall

@Composable
fun DevicesScreen(
    runtime: BridgeRuntimeState,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    var selectedTab by remember { mutableIntStateOf(0) }
    var selectedFilter by remember { mutableStateOf<LogCategory?>(null) }

    val clients = runtime.telemetry.clients
    val filteredLogs = remember(runtime.telemetry.logs, selectedFilter) {
        if (selectedFilter == null) runtime.telemetry.logs
        else runtime.telemetry.logs.filter { it.category == selectedFilter }
    }

    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = if (selectedTab == 0) {
                        stringResource(R.string.devices_tab_clients)
                    } else {
                        stringResource(R.string.devices_tab_logs)
                    },
                    style = MaterialTheme.typography.headlineMedium,
                    color = colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                if (selectedTab == 1 && runtime.telemetry.logs.isNotEmpty()) {
                    IconButton(
                        onClick = onClearLogs,
                        modifier = Modifier.testTag("clear_logs_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = stringResource(R.string.logs_clear),
                            tint = colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    modifier = Modifier.testTag("tab_connected_clients"),
                ) {
                    Text("${stringResource(R.string.devices_tab_clients)} (${clients.size})")
                }
                SegmentedButton(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    modifier = Modifier.testTag("tab_proxy_logs"),
                ) {
                    Text("${stringResource(R.string.devices_tab_logs)} (${runtime.telemetry.logs.size})")
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (selectedTab == 0) {
                if (clients.isEmpty()) {
                    EmptyStateCard(
                        icon = Icons.Rounded.Devices,
                        title = stringResource(R.string.devices_empty_title),
                        description = stringResource(R.string.devices_empty_desc),
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 20.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(clients, key = { it.ipAddress }) { client ->
                            ClientCard(client = client)
                        }
                    }
                }
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                ) {
                    FilterChip(
                        selected = selectedFilter == null,
                        onClick = { selectedFilter = null },
                        label = { Text(stringResource(R.string.filter_all)) },
                    )
                    FilterChip(
                        selected = selectedFilter == LogCategory.HTTPS,
                        onClick = { selectedFilter = LogCategory.HTTPS },
                        label = { Text(stringResource(R.string.filter_https)) },
                    )
                    FilterChip(
                        selected = selectedFilter == LogCategory.HTTP,
                        onClick = { selectedFilter = LogCategory.HTTP },
                        label = { Text(stringResource(R.string.filter_http)) },
                    )
                    FilterChip(
                        selected = selectedFilter == LogCategory.SOCKS5,
                        onClick = { selectedFilter = LogCategory.SOCKS5 },
                        label = { Text(stringResource(R.string.filter_socks)) },
                    )
                    FilterChip(
                        selected = selectedFilter == LogCategory.ERROR,
                        onClick = { selectedFilter = LogCategory.ERROR },
                        label = { Text(stringResource(R.string.filter_errors)) },
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (filteredLogs.isEmpty()) {
                    EmptyStateCard(
                        icon = Icons.Rounded.ReceiptLong,
                        title = stringResource(R.string.logs_empty_title),
                        description = stringResource(R.string.logs_empty_desc),
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 20.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(filteredLogs, key = { it.id }) { entry ->
                            LogEntryRow(entry = entry)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ClientCard(client: ConnectedClient) {
    val colorScheme = MaterialTheme.colorScheme
    val isActive = client.activeConnections > 0
    val statusColor = if (isActive) colorScheme.primary else colorScheme.onSurfaceVariant

    Surface(
        color = colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(
            1.dp,
            if (isActive) colorScheme.primary.copy(alpha = 0.35f) else colorScheme.outlineVariant,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(colorScheme.surfaceContainerHigh),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Smartphone,
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(21.dp),
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(statusColor),
                        )
                        LtrText(
                            text = client.ipAddress,
                            style = MonoValueMedium.copy(fontWeight = FontWeight.Bold),
                        )
                    }
                    if (!client.lastHost.isNullOrBlank()) {
                        LtrText(
                            text = client.lastHost,
                            style = MonoValueSmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = if (isActive) "${client.activeConnections} نشط" else "خامل",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = statusColor,
                    )
                    LtrText(
                        text = ByteFormat.formatTime(client.lastSeenMs),
                        style = MonoValueSmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(colorScheme.surfaceContainer)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ArrowDownward,
                        contentDescription = null,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    LtrText(
                        text = ByteFormat.formatBytes(client.bytesDownloaded),
                        style = MonoValueSmall,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ArrowUpward,
                        contentDescription = null,
                        tint = colorScheme.secondary,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    LtrText(
                        text = ByteFormat.formatBytes(client.bytesUploaded),
                        style = MonoValueSmall,
                    )
                }
                Text(
                    text = "${client.requestCount} طلب",
                    style = MaterialTheme.typography.labelSmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun LogEntryRow(entry: ProxyLogEntry) {
    val colorScheme = MaterialTheme.colorScheme
    val (tagText, tagColor) = when (entry.category) {
        LogCategory.HTTPS -> "HTTPS" to colorScheme.primary
        LogCategory.HTTP -> "HTTP" to colorScheme.secondary
        LogCategory.SOCKS5 -> "SOCKS5" to colorScheme.tertiary
        LogCategory.ERROR -> "خطأ" to colorScheme.error
        LogCategory.SYSTEM -> "نظام" to colorScheme.onSurfaceVariant
    }

    Surface(
        color = colorScheme.surface,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    color = tagColor.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = tagText,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = tagColor,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                if (!entry.clientIp.isNullOrBlank()) {
                    LtrText(
                        text = entry.clientIp,
                        style = MonoValueSmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                LtrText(
                    text = ByteFormat.formatTime(entry.timestampMs),
                    style = MonoValueSmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = entry.message,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
