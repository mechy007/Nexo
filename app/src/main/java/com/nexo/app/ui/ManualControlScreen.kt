package com.nexo.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowDropUp
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.nexo.app.network.BotState
import com.nexo.app.ui.NexoColors.Accent
import com.nexo.app.ui.NexoColors.Background
import com.nexo.app.ui.NexoColors.Border
import com.nexo.app.ui.NexoColors.Danger
import com.nexo.app.ui.NexoColors.SurfaceVariant
import com.nexo.app.ui.NexoColors.TextPrimary
import com.nexo.app.ui.NexoColors.TextSecondary
import com.nexo.app.ui.NexoColors.Warning
import kotlin.math.min

/** Manual control screen: bot selector, 360° joystick, camera look, action toggles, STOP / EMERGENCY STOP. */
@Composable
fun ManualControlScreen(
    controller: NexoController,
    modifier: Modifier = Modifier,
) {
    val sessions by controller.sessionsState.collectAsState()
    val selectedBotId by controller.selectedBotIdState.collectAsState()
    val connectedSessions = sessions.filter { it.state == BotState.Connected }
    val isAnyConnected = connectedSessions.isNotEmpty()

    var selectedBotForInput by remember { mutableStateOf<String?>(selectedBotId) }
    LaunchedEffect(sessions, selectedBotId) {
        if (selectedBotForInput == null || sessions.none { controller.botIdForSession(it.id) == selectedBotForInput || it.id == selectedBotForInput }) {
            selectedBotForInput = selectedBotId ?: connectedSessions.firstOrNull()?.let { controller.botIdForSession(it.id) }
        }
    }

    var jumpActive by remember { mutableStateOf(false) }
    var sprintActive by remember { mutableStateOf(false) }
    var sneakActive by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text(
            text = "MANUAL CONTROL",
            style = MaterialTheme.typography.titleLarge,
            color = Accent,
            modifier = Modifier.padding(bottom = 8.dp),
        )

        // Bot selector chips.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            sessions.forEach { session ->
                val botId = controller.botIdForSession(session.id)
                val selected = selectedBotForInput == botId
                Button(
                    onClick = {
                        selectedBotForInput = botId
                        controller.selectedBotIdState.value = botId
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (selected) Accent else SurfaceVariant,
                        contentColor = if (selected) Background else TextPrimary,
                    ),
                ) {
                    Text(session.target)
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Status indicator.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(color = if (isAnyConnected) Accent else Warning, shape = CircleShape),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (isAnyConnected) "Bot connected — manual input overrides AI" else "No connected bot — controls disabled",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 360° Analog Joystick.
        val activeBotId = selectedBotForInput.orEmpty()
        ManualJoystick(
            botId = activeBotId,
            enabled = isAnyConnected && activeBotId.isNotBlank(),
            jump = jumpActive,
            sprint = sprintActive,
            sneak = sneakActive,
            controller = controller,
            modifier = Modifier
                .size(180.dp)
                .align(Alignment.CenterHorizontally),
        )

        Spacer(modifier = Modifier.height(16.dp))

        // Camera look controls.
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "CAMERA",
                style = MaterialTheme.typography.labelLarge,
                color = Accent,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LookButton(
                    label = "LOOK LEFT",
                    icon = Icons.Filled.ArrowBack,
                    enabled = isAnyConnected && activeBotId.isNotBlank(),
                    modifier = Modifier.weight(1f),
                    onLook = { controller.sendManualInput(botId = activeBotId, strafe = 0f, forward = 0f, yawDelta = -15f) },
                )
                LookButton(
                    label = "LOOK RIGHT",
                    icon = Icons.Filled.ArrowForward,
                    enabled = isAnyConnected && activeBotId.isNotBlank(),
                    modifier = Modifier.weight(1f),
                    onLook = { controller.sendManualInput(botId = activeBotId, strafe = 0f, forward = 0f, yawDelta = 15f) },
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LookButton(
                    label = "LOOK UP",
                    icon = Icons.Filled.ArrowDropUp,
                    enabled = isAnyConnected && activeBotId.isNotBlank(),
                    modifier = Modifier.weight(1f),
                    onLook = { controller.sendManualInput(botId = activeBotId, strafe = 0f, forward = 0f, pitchDelta = -10f) },
                )
                LookButton(
                    label = "LOOK DOWN",
                    icon = Icons.Filled.ArrowDropDown,
                    enabled = isAnyConnected && activeBotId.isNotBlank(),
                    modifier = Modifier.weight(1f),
                    onLook = { controller.sendManualInput(botId = activeBotId, strafe = 0f, forward = 0f, pitchDelta = 10f) },
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Action toggles.
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "ACTIONS",
                style = MaterialTheme.typography.labelLarge,
                color = Accent,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ActionToggleButton(
                    label = "JUMP",
                    pressed = jumpActive,
                    enabled = isAnyConnected && activeBotId.isNotBlank(),
                    modifier = Modifier.weight(1f),
                    onToggle = {
                        jumpActive = !jumpActive
                        controller.sendManualInput(
                            botId = activeBotId,
                            strafe = 0f,
                            forward = 0f,
                            jump = jumpActive,
                            sprint = sprintActive,
                            sneak = sneakActive,
                        )
                    },
                )
                ActionToggleButton(
                    label = "SPRINT",
                    pressed = sprintActive,
                    enabled = isAnyConnected && activeBotId.isNotBlank(),
                    modifier = Modifier.weight(1f),
                    onToggle = {
                        sprintActive = !sprintActive
                        controller.sendManualInput(
                            botId = activeBotId,
                            strafe = 0f,
                            forward = 0f,
                            jump = jumpActive,
                            sprint = sprintActive,
                            sneak = sneakActive,
                        )
                    },
                )
                ActionToggleButton(
                    label = "SNEAK",
                    pressed = sneakActive,
                    enabled = isAnyConnected && activeBotId.isNotBlank(),
                    modifier = Modifier.weight(1f),
                    onToggle = {
                        sneakActive = !sneakActive
                        controller.sendManualInput(
                            botId = activeBotId,
                            strafe = 0f,
                            forward = 0f,
                            jump = jumpActive,
                            sprint = sprintActive,
                            sneak = sneakActive,
                        )
                    },
                )
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        // STOP + EMERGENCY STOP.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    jumpActive = false
                    sprintActive = false
                    sneakActive = false
                    if (activeBotId.isNotBlank()) controller.releaseManualControl(activeBotId)
                },
                enabled = activeBotId.isNotBlank() && isAnyConnected,
                colors = ButtonDefaults.buttonColors(containerColor = Warning, contentColor = Background),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Filled.Stop, contentDescription = null)
                Spacer(modifier = Modifier.width(4.dp))
                Text("STOP")
            }
            Button(
                onClick = {
                    jumpActive = false
                    sprintActive = false
                    sneakActive = false
                    controller.emergencyStopAll()
                },
                enabled = isAnyConnected,
                colors = ButtonDefaults.buttonColors(containerColor = Danger, contentColor = Background),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Filled.Close, contentDescription = null)
                Spacer(modifier = Modifier.width(4.dp))
                Text("EMERGENCY")
            }
        }
    }
}

/** Pure joystick normalization helper (unit-testable). */
object JoystickMath {
    /**
     * Clamp a touch offset to a circle and normalize to [-1, 1] (strafe, forward).
     * Returns (0f, 0f) when the touch is inside the deadzone.
     */
    fun normalize(strafeRaw: Float, forwardRaw: Float, radius: Float, deadzone: Float = 0.12f): Pair<Float, Float> {
        val distance = kotlin.math.hypot(strafeRaw.toDouble(), forwardRaw.toDouble()).toFloat()
        val limit = radius * 0.78f
        var sx = strafeRaw
        var sy = forwardRaw
        if (distance > limit && distance > 0f) {
            val scale = limit / distance
            sx *= scale
            sy *= scale
        }
        val safeLimit = limit.coerceAtLeast(0.001f)
        val rawStrafe = sx / safeLimit
        val rawForward = -sy / safeLimit
        // Collapse signed zero: `-0.0f` compares unequal to `0.0f` under Float.equals,
        // which would fail exact-equality assertions on an axis that was not moved.
        val strafe = if (rawStrafe == 0f) 0f else rawStrafe
        val forward = if (rawForward == 0f) 0f else rawForward
        val normalized = kotlin.math.hypot(strafe.toDouble(), forward.toDouble()).toFloat()
        return if (normalized < deadzone) {
            0f to 0f
        } else if (normalized > 1f) {
            strafe / normalized to forward / normalized
        } else {
            strafe to forward
        }
    }
}

/** Compose Canvas 360° analog joystick. */
@Composable
fun ManualJoystick(
    botId: String,
    enabled: Boolean,
    jump: Boolean = false,
    sprint: Boolean = false,
    sneak: Boolean = false,
    controller: NexoController,
    modifier: Modifier = Modifier,
) {
    var knobOffset by remember { mutableStateOf(Offset.Zero) }
    var tracking by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .pointerInput(botId, enabled, jump, sprint, sneak) {
                if (!enabled) return@pointerInput
                detectDragGestures(
                    onDragStart = { startOffset ->
                        tracking = true
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val radius = min(size.width, size.height) * 0.42f
                        val rawX = startOffset.x - center.x
                        val rawY = startOffset.y - center.y
                        val (strafe, forward) = JoystickMath.normalize(rawX, rawY, radius)
                        val knobLength = radius * 0.78f
                        knobOffset = Offset(center.x + strafe * knobLength, center.y - forward * knobLength)
                        controller.sendManualInput(
                            botId = botId,
                            strafe = strafe,
                            forward = forward,
                            jump = jump,
                            sprint = sprint,
                            sneak = sneak,
                        )
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val radius = min(size.width, size.height) * 0.42f
                        val rawX = change.position.x - center.x
                        val rawY = change.position.y - center.y
                        val (strafe, forward) = JoystickMath.normalize(rawX, rawY, radius)
                        val knobLength = radius * 0.78f
                        knobOffset = Offset(center.x + strafe * knobLength, center.y - forward * knobLength)
                        controller.sendManualInput(
                            botId = botId,
                            strafe = strafe,
                            forward = forward,
                            jump = jump,
                            sprint = sprint,
                            sneak = sneak,
                        )
                    },
                    onDragEnd = {
                        tracking = false
                        knobOffset = Offset.Zero
                        controller.releaseManualControl(botId)
                    },
                    onDragCancel = {
                        tracking = false
                        knobOffset = Offset.Zero
                        controller.releaseManualControl(botId)
                    },
                )
            }
            .drawBehind {
                val center = Offset(size.width / 2f, size.height / 2f)
                val radius = min(size.width, size.height) * 0.42f
                val knobRadius = radius * 0.29f
                val baseColor = if (enabled) SurfaceVariant else SurfaceVariant.copy(alpha = 0.5f)
                val accent = if (enabled) Accent else Accent.copy(alpha = 0.5f)

                drawCircle(color = baseColor, center = center, radius = radius)
                drawCircle(
                    color = accent,
                    center = center,
                    radius = radius,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                )
                drawLine(
                    color = Border.copy(alpha = 0.4f),
                    start = Offset(center.x - radius * 0.72f, center.y),
                    end = Offset(center.x + radius * 0.72f, center.y),
                    strokeWidth = 1.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = Border.copy(alpha = 0.4f),
                    start = Offset(center.x, center.y - radius * 0.72f),
                    end = Offset(center.x, center.y + radius * 0.72f),
                    strokeWidth = 1.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                val knobCenter = if (tracking) knobOffset else center
                drawCircle(color = accent, center = knobCenter, radius = knobRadius)
            },
    )
}

@Composable
private fun LookButton(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onLook: () -> Unit,
) {
    Button(
        onClick = onLook,
        enabled = enabled,
        modifier = modifier,
        colors = ButtonDefaults.buttonColors(containerColor = SurfaceVariant, contentColor = TextPrimary),
    ) {
        Icon(imageVector = icon, contentDescription = null)
        Spacer(modifier = Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ActionToggleButton(
    label: String,
    pressed: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit,
) {
    Button(
        onClick = onToggle,
        enabled = enabled,
        modifier = modifier,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (pressed) Accent else SurfaceVariant,
            contentColor = if (pressed) Background else TextPrimary,
        ),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}
