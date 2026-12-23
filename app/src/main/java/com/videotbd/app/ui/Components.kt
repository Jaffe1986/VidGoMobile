package com.videotbd.app.ui

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.videotbd.app.ui.theme.Palette

/** Haptic ticks for snapping and long-press. */
class Haptics(private val view: View) {
    fun tick() {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    fun long() {
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    fun confirm() {
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }
}

@Composable
fun rememberHaptics(): Haptics {
    val v = LocalView.current
    return remember(v) { Haptics(v) }
}

/** A bottom toolbar item: icon over a short label, 64 dp wide. */
@Composable
fun ToolButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    selected: Boolean = false,
    badge: String? = null,
) {
    Column(
        Modifier
            .width(68.dp)
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp)
            .alpha(if (enabled) 1f else 0.38f),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            Icon(icon, null, tint = if (selected) Palette.Accent else Palette.Text, modifier = Modifier.size(24.dp))
            if (badge != null) {
                Text(
                    badge, fontSize = 8.sp, color = Palette.OnAccent, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopEnd).padding(start = 18.dp).background(Palette.Accent, RoundedCornerShape(4.dp)).padding(horizontal = 3.dp),
                )
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(label, fontSize = 11.sp, color = if (selected) Palette.Accent else Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

/** The bottom panel frame: a title row with close (X) and done (check). */
@Composable
fun PanelScaffold(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth().background(Palette.Bg1)) {
        Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.width(12.dp))
            Text(title, style = androidx.compose.material3.MaterialTheme.typography.titleMedium, color = Palette.Text, modifier = Modifier.weight(1f))
            actions()
            IconButton(onClick = onClose) { Icon(Icons.Default.Check, "Done", tint = Palette.Accent) }
        }
        content()
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp, color = Palette.Muted,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp))
}

/**
 * A labelled slider with its value. [onDone] ends the drag (seals the undo step). [display] formats the value.
 */
@Composable
fun ValueSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    onDone: () -> Unit = {},
    display: (Float) -> String = { "%.2f".format(it) },
    enabled: Boolean = true,
    steps: Int = 0,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(44.dp).alpha(if (enabled) 1f else 0.4f), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, color = Palette.Text, modifier = Modifier.width(92.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            onValueChangeFinished = onDone,
            valueRange = range,
            steps = steps,
            enabled = enabled,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = Palette.Text,
                // A range around zero (-1..1) has no "amount" to fill: the thumb alone shows the value.
                activeTrackColor = if (range.start < 0f && range.endInclusive > 0f) Palette.Surface2 else Palette.Accent,
                inactiveTrackColor = Palette.Surface2,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
        )
        Text(display(value), fontSize = 12.sp, color = Palette.Muted, textAlign = TextAlign.End, modifier = Modifier.widthIn(min = 52.dp).padding(start = 8.dp), maxLines = 1)
        trailing?.invoke()
    }
}

@Composable
fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, sub: String? = null, enabled: Boolean = true) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(enabled = enabled) { onChange(!checked) }.padding(horizontal = 16.dp).alpha(if (enabled) 1f else 0.4f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 14.sp, color = Palette.Text)
            if (sub != null) Text(sub, fontSize = 12.sp, color = Palette.Muted)
        }
        Switch(
            checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = Palette.Accent, checkedThumbColor = Palette.Text, uncheckedTrackColor = Palette.Surface2, uncheckedBorderColor = Palette.Border, uncheckedThumbColor = Palette.Muted),
        )
    }
}

/** A pill choice. */
@Composable
fun Pill(label: String, selected: Boolean, onClick: () -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier) {
    Box(
        modifier
            .height(36.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) Palette.Accent.copy(alpha = 0.18f) else Palette.Surface1)
            .border(BorderStroke(1.dp, if (selected) Palette.Accent else Palette.Border), RoundedCornerShape(18.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp)
            .alpha(if (enabled) 1f else 0.4f),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 13.sp, color = if (selected) Palette.Accent else Palette.Text, maxLines = 1)
    }
}

@Composable
fun PillRow(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

val swatchColors = listOf(
    0xFFFFFFFF, 0xFF000000, 0xFF8B939C, 0xFFE5534B, 0xFFFF8A3D, 0xFFFFD400, 0xFFB6E35A, 0xFF2FB5A3,
    0xFF00B140, 0xFF4FC3F7, 0xFF2F6FE5, 0xFF8E7CF0, 0xFFE07BB5, 0xFFFF4FA0, 0xFF7A4A2A, 0xFFF4E3C1,
).map { it.toInt() }

/** A row of colour swatches; [allowNone] adds a "none" swatch at the start. */
@Composable
fun ColorSwatches(selected: Int?, onPick: (Int) -> Unit, modifier: Modifier = Modifier, colors: List<Int> = swatchColors) {
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        for (c in colors) {
            val sel = selected != null && (selected or 0xFF000000.toInt()) == c
            Box(
                Modifier.size(34.dp).clip(CircleShape).background(Color(c))
                    .border(if (sel) 3.dp else 1.dp, if (sel) Palette.Accent else Palette.Border, CircleShape)
                    .clickable { onPick(c) },
            )
        }
    }
}

/** Keeps a colour's alpha while changing its RGB. */
fun withRgb(base: Int, rgb: Int): Int = (base and 0xFF000000.toInt()) or (rgb and 0x00FFFFFF)

@Composable
fun AccentButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null, height: Dp = 48.dp) {
    Row(
        modifier.height(height).clip(RoundedCornerShape(height / 2)).background(if (enabled) Palette.Accent else Palette.Surface2)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = if (enabled) Palette.OnAccent else Palette.Muted, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = if (enabled) Palette.OnAccent else Palette.Muted, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

@Composable
fun GhostButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null) {
    Row(
        modifier.height(44.dp).clip(RoundedCornerShape(22.dp)).background(Palette.Surface1).border(1.dp, Palette.Border, RoundedCornerShape(22.dp))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp).alpha(if (enabled) 1f else 0.4f),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = Palette.Text, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, color = Palette.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

/** A grid tile: a square preview with a caption under it. */
@Composable
fun Tile(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, size: Dp = 64.dp, preview: @Composable () -> Unit) {
    Column(modifier.width(size + 8.dp).alpha(if (enabled) 1f else 0.4f), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(size).clip(RoundedCornerShape(10.dp)).background(Palette.Surface1)
                .border(if (selected) 2.dp else 1.dp, if (selected) Palette.Accent else Palette.Border, RoundedCornerShape(10.dp))
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { preview() }
        Text(label, fontSize = 11.sp, color = if (selected) Palette.Accent else Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp), textAlign = TextAlign.Center)
    }
}

val PanelContentPadding = PaddingValues(bottom = 12.dp)

@Composable
fun CloseIcon(onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(Icons.Default.Close, "Close", tint = Palette.Text) }
}
