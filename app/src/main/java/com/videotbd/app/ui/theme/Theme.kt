package com.videotbd.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The desktop palette. */
object Palette {
    val Bg0 = Color(0xFF16171A)
    val Bg1 = Color(0xFF1F2226)
    val Surface1 = Color(0xFF2A2E33)
    val Surface2 = Color(0xFF33373D)
    val Border = Color(0xFF3A3F46)
    val Text = Color(0xFFE6E9EC)
    // Secondary text. Lightened from the desktop's 8B939C so body text keeps 4.5:1 on every surface
    // (5.3:1 on Surface1, 4.6:1 on Surface2).
    val Muted = Color(0xFF9AA2AB)
    val Accent = Color(0xFF2FB5A3)
    val AccentPressed = Color(0xFF1E8C80)
    val OnAccent = Color(0xFF0B1F1C)
    // Destructive text and icons: 4.7:1 on Surface1 (dialogs), 5.5:1 on Bg1.
    val Danger = Color(0xFFF07068)
    // Destructive fills under white (the record button): the deeper desktop red.
    val DangerFill = Color(0xFFE5534B)

    // Timeline clip colours (from the app icon).
    val ClipText = Color(0xFF8E7CF0)
    val ClipAudio = Color(0xFFF2A541)
    val ClipAudioBg = Color(0xFF3D2F1A)
    val ClipOverlay = Color(0xFF2FB5A3)
    val ClipAdjust = Color(0xFF5B8DEF)
    val ClipSticker = Color(0xFFE07BB5)
    val Caption = Color(0xFF4FC3F7)
    val Keyframe = Color(0xFFFFD54F)
}

private val scheme = darkColorScheme(
    primary = Palette.Accent,
    onPrimary = Palette.OnAccent,
    primaryContainer = Palette.AccentPressed,
    onPrimaryContainer = Palette.Text,
    secondary = Palette.Accent,
    onSecondary = Palette.OnAccent,
    secondaryContainer = Palette.Surface2,
    onSecondaryContainer = Palette.Text,
    tertiary = Palette.ClipText,
    background = Palette.Bg0,
    onBackground = Palette.Text,
    surface = Palette.Bg1,
    onSurface = Palette.Text,
    surfaceVariant = Palette.Surface1,
    onSurfaceVariant = Palette.Muted,
    surfaceContainerLowest = Palette.Bg0,
    surfaceContainerLow = Palette.Bg1,
    surfaceContainer = Palette.Surface1,
    surfaceContainerHigh = Palette.Surface1,
    surfaceContainerHighest = Palette.Surface2,
    inverseSurface = Palette.Text,
    inverseOnSurface = Palette.Bg0,
    outline = Palette.Border,
    outlineVariant = Palette.Border,
    error = Palette.Danger,
    scrim = Color(0xCC000000),
)

private val typography = Typography().let { t ->
    t.copy(
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
        labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.1.sp),
    )
}

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun VideoTbdTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, shapes = shapes, content = content)
}
