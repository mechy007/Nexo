package com.nexo.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.nexo.app.bot.BotWorldState
import com.nexo.app.network.BotSession
import com.nexo.app.network.BotState
import com.nexo.app.ui.NexoColors.Accent
import com.nexo.app.ui.NexoColors.Background
import com.nexo.app.ui.NexoColors.Border
import com.nexo.app.ui.NexoColors.Danger
import com.nexo.app.ui.NexoColors.SurfaceVariant
import com.nexo.app.ui.NexoColors.TextPrimary
import com.nexo.app.ui.NexoColors.TextSecondary
import com.nexo.app.ui.NexoColors.Warning
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** 2×2 health tile grid + vitals bars + pending-confirmation card. */
@Composable
fun LiveSystemHealthCard(
    session: BotSession?,
    worldState: BotWorldState?,
    controller: NexoController,
    botId: String = worldState?.botId?.takeIf { it.isNotBlank() } ?: session?.id.orEmpty(),
    modifier: Modifier = Modifier,
) {
    val isConnected = session != null && session.state == BotState.Connected
    val state = worldState ?: BotWorldState()

    Column(modifier = modifier) {
        // 2×2 tile grid.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HealthTile(
                title = "CONNECTION",
                value = if (isConnected) "Connected" else "Offline",
                statusColor = if (isConnected) Accent else TextSecondary,
                modifier = Modifier.weight(1f),
            )
            HealthTile(
                title = "WORLD",
                value = if (state.worldReady) "Spawned" else "Not spawned",
                statusColor = if (state.worldReady) Accent else TextSecondary,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HealthTile(
                title = "MOVEMENT",
                value = if (isConnected && !state.emergencyStopped) "Ready" else "Blocked",
                statusColor = if (isConnected && !state.emergencyStopped) Accent else Warning,
                modifier = Modifier.weight(1f),
            )
            HealthTile(
                title = "AI AGENT",
                value = if (isConnected && !state.emergencyStopped) "Active" else "Idle",
                statusColor = if (isConnected && !state.emergencyStopped) Accent else TextSecondary,
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Health & Hunger progress bars (0..20).
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VitalBar(
                label = "Health",
                current = state.health,
                max = 20f,
                modifier = Modifier.weight(1f),
            )
            VitalBar(
                label = "Hunger",
                current = state.hunger,
                max = 20f,
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Safety blockers summary.
        val blockers = state.safetyBlockers
        if (blockers.isNotEmpty()) {
            Text(
                text = "Safety: ${blockers.joinToString(", ")}",
                style = MaterialTheme.typography.bodySmall,
                color = Warning,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }

        // Pending confirmation approve/reject card.
        state.pendingConfirmationAction?.let { pending ->
            NexoCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "Pending confirmation",
                        style = MaterialTheme.typography.titleSmall,
                        color = Warning,
                    )
                    Text(
                        text = pending,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { if (botId.isNotBlank()) controller.confirmPendingAction(botId) },
                            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Background),
                        ) {
                            Text("Approve")
                        }
                        Button(
                            onClick = { if (botId.isNotBlank()) controller.rejectPendingAction(botId) },
                            colors = ButtonDefaults.buttonColors(containerColor = SurfaceVariant, contentColor = TextPrimary),
                        ) {
                            Text("Reject")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HealthTile(
    title: String,
    value: String,
    statusColor: Color,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = SurfaceVariant),
        border = BorderStroke(1.dp, Border),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .background(color = statusColor, shape = CircleShape),
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = TextPrimary,
            )
        }
    }
}

@Composable
private fun VitalBar(label: String, current: Float, max: Float, modifier: Modifier = Modifier) {
    val ratio = (current.coerceIn(0f, max) / max.coerceAtLeast(0.001f))
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "${current.toInt()}/${max.toInt()}",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth(),
            progress = { ratio },
            color = if (ratio < 0.3f) Warning else Accent,
            trackColor = SurfaceVariant,
        )
    }
}

/** Tactical 2D radar: bot at center, range rings, heading line, nearby entities. */
@Composable
fun TacticalEntityRadar(
    worldState: BotWorldState?,
    modifier: Modifier = Modifier,
) {
    val state = worldState ?: BotWorldState()
    Canvas(modifier = modifier) {
        val center = size.center
        val radius = min(size.width, size.height) * 0.44f
        val blockRange = 24f
        val pxPerBlock = radius / blockRange

        // Background surface.
        drawRoundRect(
            color = SurfaceVariant,
            topLeft = Offset.Zero,
            size = size,
            cornerRadius = CornerRadius(12.dp.toPx(), 12.dp.toPx()),
        )

        // Concentric range rings at 8 / 16 / 24 blocks.
        drawCircle(
            color = Border.copy(alpha = 0.45f),
            center = center,
            radius = 8f * pxPerBlock,
            style = Stroke(width = 0.75.dp.toPx(), cap = StrokeCap.Round),
        )
        drawCircle(
            color = Border.copy(alpha = 0.45f),
            center = center,
            radius = 16f * pxPerBlock,
            style = Stroke(width = 0.75.dp.toPx(), cap = StrokeCap.Round),
        )
        drawCircle(
            color = Border,
            center = center,
            radius = radius,
            style = Stroke(width = 1.dp.toPx(), cap = StrokeCap.Round),
        )

        // Cardinal crosshair.
        drawLine(
            color = Border.copy(alpha = 0.25f),
            start = Offset(center.x - radius, center.y),
            end = Offset(center.x + radius, center.y),
            strokeWidth = 0.75.dp.toPx(),
            cap = StrokeCap.Round,
        )
        drawLine(
            color = Border.copy(alpha = 0.25f),
            start = Offset(center.x, center.y - radius),
            end = Offset(center.x, center.y + radius),
            strokeWidth = 0.75.dp.toPx(),
            cap = StrokeCap.Round,
        )

        // Facing heading line (from yaw).
        val yawRad = Math.toRadians(state.yaw.toDouble())
        val headingLen = radius * 0.6f
        val hx = center.x + (headingLen * (-sin(yawRad))).toFloat()
        val hy = center.y + (headingLen * cos(yawRad)).toFloat()
        drawLine(
            color = Accent,
            start = center,
            end = Offset(hx, hy),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round,
        )

        // Bot at center.
        drawCircle(
            color = Accent,
            center = center,
            radius = 4.5.dp.toPx(),
        )

        // Nearby entities / players within 24 blocks (true relative dx/dz).
        state.nearbyEntities.values.forEach { entity ->
            val dx = entity.position.x - state.position.x
            val dz = entity.position.z - state.position.z
            val dist = kotlin.math.hypot(dx.toDouble(), dz.toDouble()).toFloat()
            if (dist > blockRange) return@forEach
            val ex = center.x + dx * pxPerBlock
            val ey = center.y + dz * pxPerBlock
            val entityColor = when {
                entity.type == "player" -> Accent
                state.emergencyStopped -> Danger
                else -> Warning
            }
            drawCircle(
                color = entityColor,
                center = Offset(ex, ey),
                radius = 3.5.dp.toPx(),
            )
        }
    }
}
