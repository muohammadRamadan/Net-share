package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.BridgeStatus

@Composable
fun BroadcastOrb(
    status: BridgeStatus,
    isVpnActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val isActive = status == BridgeStatus.ACTIVE
    val isBusy = status == BridgeStatus.STARTING || status == BridgeStatus.STOPPING

    val targetAccent = when {
        isActive && isVpnActive -> colorScheme.primary
        isActive && !isVpnActive -> colorScheme.tertiary
        isBusy -> colorScheme.secondary
        else -> colorScheme.outline
    }

    val accentColor by animateColorAsState(
        targetValue = targetAccent,
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "orb_accent",
    )

    val buttonScale by animateFloatAsState(
        targetValue = if (isActive) 1.03f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 400f),
        label = "orb_scale",
    )

    val infiniteTransition = rememberInfiniteTransition(label = "orb_radar")
    val pulseA by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse_a",
    )
    val pulseB by infiniteTransition.animateFloat(
        initialValue = 0.5f,
        targetValue = 1.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse_b",
    )

    val statusLabel = when {
        status == BridgeStatus.STARTING -> stringResource(R.string.broadcast_starting)
        status == BridgeStatus.STOPPING -> stringResource(R.string.broadcast_stopping)
        isActive && isVpnActive -> stringResource(R.string.broadcast_active)
        isActive -> stringResource(R.string.broadcast_active_no_vpn)
        else -> stringResource(R.string.broadcast_idle)
    }

    val actionHint = if (isActive || isBusy) {
        stringResource(R.string.action_stop_broadcast)
    } else {
        stringResource(R.string.action_start_broadcast)
    }

    val cdText = stringResource(R.string.cd_broadcast_button)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(220.dp),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxRadius = size.minDimension / 2f
            val baseRadius = maxRadius * 0.56f

            // Subtle ambient radial halo
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accentColor.copy(alpha = if (isActive) 0.24f else 0.08f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = maxRadius,
                ),
                radius = maxRadius,
                center = center,
            )

            // Static precision outer ring
            drawCircle(
                color = accentColor.copy(alpha = if (isActive) 0.35f else 0.20f),
                radius = baseRadius + 18.dp.toPx(),
                center = center,
                style = Stroke(width = 1.2.dp.toPx()),
            )

            if (isActive || isBusy) {
                listOf(pulseA, pulseB % 1f).forEach { progress ->
                    val r = baseRadius + (maxRadius - baseRadius) * progress
                    val alpha = (1f - progress).coerceIn(0f, 1f) * 0.55f
                    drawCircle(
                        color = accentColor.copy(alpha = alpha),
                        radius = r,
                        center = center,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
        }

        // Main circular interactive orb button
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(134.dp)
                .scale(buttonScale)
                .clip(CircleShape)
                .background(
                    brush = Brush.verticalGradient(
                        colors = if (isActive) {
                            listOf(
                                accentColor.copy(alpha = 0.26f),
                                accentColor.copy(alpha = 0.12f),
                            )
                        } else {
                            listOf(
                                colorScheme.surfaceContainerHigh,
                                colorScheme.surface,
                            )
                        }
                    )
                )
                .border(
                    width = 2.dp,
                    color = accentColor.copy(alpha = if (isActive) 0.9f else 0.55f),
                    shape = CircleShape,
                )
                .semantics { contentDescription = cdText }
                .testTag("broadcast_power_button")
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(bounded = true, color = accentColor),
                    onClick = onClick,
                ),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        color = accentColor,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(34.dp),
                    )
                } else {
                    Icon(
                        imageVector = if (isActive) Icons.Rounded.WifiTethering else Icons.Rounded.PowerSettingsNew,
                        contentDescription = null,
                        tint = if (isActive) accentColor else colorScheme.onSurface,
                        modifier = Modifier.size(38.dp),
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = actionHint,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = if (isActive) accentColor else colorScheme.onSurface,
                )
            }
        }

        Text(
            text = statusLabel,
            style = MaterialTheme.typography.labelMedium,
            color = if (isActive) accentColor else colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}
