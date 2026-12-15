package com.nexo.app.ui

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * MinePilot-inspired dark tactical slate/mint palette, adopted as Nexo's default theme.
 *
 * Colors mirror MinePilotTheme.java:
 *   Background #0D121B, Surface #171F2E, SurfaceVariant #1E293B, Border #303D52,
 *   Accent #65E4AD (primary), TextPrimary #EEF4FF, TextSecondary #ADB9CD,
 *   Warning #FFC07A, Danger #FF7777.
 */
object NexoColors {
    val Background = Color(0xFF0D121B)
    val Surface = Color(0xFF171F2E)
    val SurfaceVariant = Color(0xFF1E293B)
    val Border = Color(0xFF303D52)
    val Accent = Color(0xFF65E4AD)
    val TextPrimary = Color(0xFFEEF4FF)
    val TextSecondary = Color(0xFFADB9CD)
    val Warning = Color(0xFFFFC07A)
    val Danger = Color(0xFFFF7777)
}

private val DarkColorScheme = darkColorScheme(
    primary = NexoColors.Accent,
    onPrimary = NexoColors.Background,
    secondary = NexoColors.SurfaceVariant,
    onSecondary = NexoColors.TextPrimary,
    background = NexoColors.Background,
    onBackground = NexoColors.TextPrimary,
    surface = NexoColors.Surface,
    onSurface = NexoColors.TextPrimary,
    surfaceVariant = NexoColors.SurfaceVariant,
    onSurfaceVariant = NexoColors.TextSecondary,
    error = NexoColors.Danger,
    onError = NexoColors.Background,
)

/** Light counterpart of the tactical palette (light surfaces, dark text, mint-green accent). */
private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF0E7A57),
    onPrimary = Color(0xFFFFFFFF),
    secondary = Color(0xFFDDE7F0),
    onSecondary = Color(0xFF101827),
    background = Color(0xFFF4F7FB),
    onBackground = Color(0xFF101827),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF101827),
    surfaceVariant = Color(0xFFE3EAF3),
    onSurfaceVariant = Color(0xFF445064),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
)

@Composable
fun NexoTheme(darkTheme: Boolean = true, content: @Composable () -> Unit) {
    val resolvedDarkTheme = if (!darkTheme) {
        (LocalContext.current.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    } else {
        true
    }
    val colorScheme = if (resolvedDarkTheme) DarkColorScheme else LightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        content = content,
    )
}

@Composable
fun NexoSurface(content: @Composable () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize(),
    ) {
        content()
    }
}

@Composable
fun NexoText(
    text: String,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    modifier: Modifier = Modifier,
) {
    Text(text = text, style = style, modifier = modifier)
}

/**
 * Filled card with a subtle border stroke matching the tactical palette.
 */
@Composable
fun NexoCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(12.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier,
        shape = shape,
        colors = CardDefaults.cardColors(
            containerColor = NexoColors.Surface,
            contentColor = NexoColors.TextPrimary,
        ),
        border = BorderStroke(1.dp, NexoColors.Border),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        content = content,
    )
}

/**
 * Small status tile: colored dot + label + value.
 */
@Composable
fun NexoStatusTile(
    label: String,
    value: String,
    statusColor: Color = NexoColors.TextSecondary,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.Start,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(color = statusColor, shape = CircleShape),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = NexoColors.TextSecondary,
                modifier = Modifier.weight(1f),
            )
        }
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = NexoColors.TextPrimary,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * Rounded badge pill for presence / status labels (Playing, Online, Away, Offline, etc).
 */
@Composable
fun NexoPillBadge(
    text: String,
    color: Color = NexoColors.SurfaceVariant,
    textColor: Color = NexoColors.Background,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = color,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = textColor,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}
