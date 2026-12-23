package com.videotbd.app.editor.panels

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FormatAlignCenter
import androidx.compose.material.icons.filled.FormatAlignLeft
import androidx.compose.material.icons.filled.FormatAlignRight
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle as UiStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.videotbd.app.editor.EditorViewModel
import com.videotbd.app.editor.LocalPickers
import com.videotbd.app.ui.ColorSwatches
import com.videotbd.app.ui.GhostButton
import com.videotbd.app.ui.PanelScaffold
import com.videotbd.app.ui.Pill
import com.videotbd.app.ui.PillRow
import com.videotbd.app.ui.SectionLabel
import com.videotbd.app.ui.ToggleRow
import com.videotbd.app.ui.ValueSlider
import com.videotbd.app.ui.theme.Palette
import com.videotbd.app.ui.withRgb
import com.videotbd.app.util.Errors
import com.videotbd.core.Clip
import com.videotbd.core.Project
import com.videotbd.core.TextAlign
import com.videotbd.core.TextStyle
import com.videotbd.engine.TextAnimations
import java.io.File

private val tabs = listOf("Edit", "Font", "Style", "Presets", "Animation")

@Composable
fun TextPanel(vm: EditorViewModel, p: Project, c: Clip, initialTab: Int, close: () -> Unit) {
    var tab by remember(c.id, initialTab) { mutableIntStateOf(initialTab) }
    val s = c.text ?: TextStyle()
    val key = "text-${c.id}"
    fun set(merge: String = key, f: (TextStyle) -> TextStyle) = vm.editClip(merge) { it.copy(text = f(it.text ?: TextStyle())) }
    PanelScaffold("Text", close) {
        PillRow { tabs.forEachIndexed { i, t -> Pill(t, tab == i, { tab = i; vm.seal() }) } }
        when (tab) {
            0 -> EditTab(s.text) { set("$key-type") { st -> st.copy(text = it) } }
            1 -> FontTab(s) { f -> set { f(it) }; vm.seal() }
            2 -> StyleTab(s, set = { f -> set { f(it) } }, seal = { vm.seal() })
            3 -> PresetsTab(s) { preset -> set { cur -> preset.copy(text = cur.text, animIn = cur.animIn, animOut = cur.animOut, animLoop = cur.animLoop, animInUs = cur.animInUs, animOutUs = cur.animOutUs) }; vm.seal() }
            else -> AnimationTab(s, c, set = { f -> set("$key-anim") { f(it) } }, seal = { vm.seal() })
        }
    }
}

@Composable
private fun EditTab(text: String, onChange: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    OutlinedTextField(
        value = text,
        onValueChange = onChange,
        placeholder = { Text("Enter text", color = Palette.Muted) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).focusRequester(focus),
        minLines = 2, maxLines = 5,
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Palette.Accent, unfocusedBorderColor = Palette.Border, cursorColor = Palette.Accent),
    )
    LaunchedEffect(Unit) { focus.requestFocus() }
}

val systemFonts = listOf(
    "" to "Default", "sans-serif-medium" to "Medium", "sans-serif-black" to "Black", "sans-serif-light" to "Light",
    "sans-serif-condensed" to "Condensed", "serif" to "Serif", "monospace" to "Mono", "serif-monospace" to "Typewriter",
    "casual" to "Casual", "cursive" to "Script", "sans-serif-smallcaps" to "Small caps",
)

fun fontDir(ctx: Context) = File(ctx.filesDir, "fonts").apply { mkdirs() }

/** Copies a picked TTF/OTF into files/fonts and returns its file:// URI. */
fun importFont(ctx: Context, uri: Uri): String? = try {
    val name = (uri.lastPathSegment?.substringAfterLast('/') ?: "font").let { n ->
        ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: n
    }.replace(Regex("[^A-Za-z0-9._ -]"), "_")
    val ext = name.substringAfterLast('.', "").lowercase()
    require(ext == "ttf" || ext == "otf") { "Pick a .ttf or .otf font" }
    val out = File(fontDir(ctx), name)
    ctx.contentResolver.openInputStream(uri)!!.use { i -> out.outputStream().use { i.copyTo(it) } }
    android.graphics.Typeface.createFromFile(out) // validate
    Uri.fromFile(out).toString()
} catch (e: Exception) {
    Errors.toast(e.message ?: "Couldn't import that font")
    null
}

@Composable
private fun FontTab(s: TextStyle, apply: ((TextStyle) -> TextStyle) -> Unit) {
    val ctx = LocalContext.current
    val pickers = LocalPickers.current
    var version by remember { mutableIntStateOf(0) }
    val imported = remember(version) { fontDir(ctx).listFiles()?.filter { it.extension.lowercase() in setOf("ttf", "otf") }?.sortedBy { it.name } ?: emptyList() }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        IconToggleButton(checked = s.bold, onCheckedChange = { on -> apply { it.copy(bold = on) } }) { Icon(Icons.Default.FormatBold, "Bold", tint = if (s.bold) Palette.Accent else Palette.Text) }
        IconToggleButton(checked = s.italic, onCheckedChange = { on -> apply { it.copy(italic = on) } }) { Icon(Icons.Default.FormatItalic, "Italic", tint = if (s.italic) Palette.Accent else Palette.Text) }
        Spacer(Modifier.weight(1f))
        GhostButton("Import font", icon = Icons.Default.Add, onClick = {
            // Font files are often typed application/octet-stream by downloads: accept any file, check the extension.
            pickers.openDocument(arrayOf("*/*")) { uri ->
                val u = importFont(ctx, uri)
                if (u != null) {
                    version++
                    apply { it.copy(fontUri = u, fontFamily = "") }
                }
            }
        })
    }
    LazyColumn(Modifier.fillMaxWidth().height(220.dp)) {
        items(systemFonts) { (fam, label) ->
            FontRow(label, FontFamily(android.graphics.Typeface.create(fam.ifEmpty { "sans-serif" }, android.graphics.Typeface.NORMAL)), s.fontUri.isEmpty() && s.fontFamily == fam) {
                apply { it.copy(fontFamily = fam, fontUri = "") }
            }
        }
        items(imported) { f ->
            val fam = remember(f) { try { FontFamily(Font(f)) } catch (_: Exception) { FontFamily.Default } }
            val uri = Uri.fromFile(f).toString()
            FontRow(f.nameWithoutExtension, fam, s.fontUri == uri) { apply { it.copy(fontUri = uri, fontFamily = "") } }
        }
    }
}

@Composable
private fun FontRow(label: String, family: FontFamily, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton, onClick = onClick).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontFamily = family, fontSize = 18.sp, color = if (selected) Palette.Accent else Palette.Text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (selected) Icon(Icons.Default.Check, null, tint = Palette.Accent)
    }
}

@Composable
private fun StyleTab(s: TextStyle, set: ((TextStyle) -> TextStyle) -> Unit, seal: () -> Unit) {
    var section by remember { mutableIntStateOf(0) }
    val sections = listOf("Fill", "Stroke", "Shadow", "Glow", "Box", "Size", "Layout")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        sections.forEachIndexed { i, n ->
            Text(n, color = if (i == section) Palette.Text else Palette.Muted, fontWeight = if (i == section) FontWeight.SemiBold else FontWeight.Normal, fontSize = 14.sp,
                modifier = Modifier.selectable(i == section, role = Role.Tab) { section = i; seal() }.minimumInteractiveComponentSize().padding(vertical = 6.dp))
        }
    }
    Scroll {
        when (section) {
            0 -> {
                ColorSwatches(s.fill, { c -> set { it.copy(fill = withRgb(it.fill or 0xFF000000.toInt(), c)) }; seal() })
                ValueSlider("Opacity", ((s.fill ushr 24) and 0xFF) / 2.55f, 0f..100f, { v -> set { it.copy(fill = ((v * 2.55f).toInt().coerceIn(0, 255) shl 24) or (it.fill and 0xFFFFFF)) } }, seal, { "%.0f%%".format(it) })
            }
            1 -> {
                ToggleRow("Outline", s.stroke, { on -> set { it.copy(stroke = on) }; seal() })
                ColorSwatches(s.strokeColor, { c -> set { it.copy(stroke = true, strokeColor = c) }; seal() })
                ValueSlider("Width", s.strokeWidth * 100, 1f..30f, { v -> set { it.copy(stroke = true, strokeWidth = v / 100) } }, seal, { "%.0f".format(it) })
            }
            2 -> {
                ToggleRow("Shadow", s.shadow, { on -> set { it.copy(shadow = on) }; seal() })
                ColorSwatches(s.shadowColor, { c -> set { it.copy(shadow = true, shadowColor = withRgb(it.shadowColor, c)) }; seal() })
                ValueSlider("Distance", s.shadowDistance * 100, 0f..40f, { v -> set { it.copy(shadow = true, shadowDistance = v / 100) } }, seal, { "%.0f".format(it) })
                ValueSlider("Softness", s.shadowSoftness * 100, 0f..40f, { v -> set { it.copy(shadow = true, shadowSoftness = v / 100) } }, seal, { "%.0f".format(it) })
                ValueSlider("Angle", s.shadowAngle, 0f..360f, { v -> set { it.copy(shadow = true, shadowAngle = v) } }, seal, { "%.0f°".format(it) })
            }
            3 -> {
                ToggleRow("Glow", s.glow, { on -> set { it.copy(glow = on) }; seal() })
                ColorSwatches(s.glowColor, { c -> set { it.copy(glow = true, glowColor = c) }; seal() })
            }
            4 -> {
                ToggleRow("Background box", s.background, { on -> set { it.copy(background = on) }; seal() })
                ColorSwatches(s.backgroundColor, { c -> set { it.copy(background = true, backgroundColor = withRgb(it.backgroundColor, c)) }; seal() })
                ValueSlider("Opacity", ((s.backgroundColor ushr 24) and 0xFF) / 2.55f, 0f..100f, { v -> set { it.copy(background = true, backgroundColor = ((v * 2.55f).toInt().coerceIn(0, 255) shl 24) or (it.backgroundColor and 0xFFFFFF)) } }, seal, { "%.0f%%".format(it) })
                ValueSlider("Padding", s.backgroundPadding * 100, 0f..100f, { v -> set { it.copy(background = true, backgroundPadding = v / 100) } }, seal, { "%.0f".format(it) })
            }
            5 -> {
                ValueSlider("Size", s.size * 100, 2f..30f, { v -> set { it.copy(size = v / 100) } }, seal, { "%.1f".format(it) })
                ValueSlider("Letters", s.letterSpacing * 100, -10f..50f, { v -> set { it.copy(letterSpacing = v / 100) } }, seal, { "%.0f".format(it) })
                ValueSlider("Lines", s.lineSpacing, 0.6f..2.5f, { v -> set { it.copy(lineSpacing = v) } }, seal, { "%.2f".format(it) })
            }
            else -> {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((a, icon) in listOf(TextAlign.LEFT to Icons.Default.FormatAlignLeft, TextAlign.CENTER to Icons.Default.FormatAlignCenter, TextAlign.RIGHT to Icons.Default.FormatAlignRight)) {
                        val name = when (a) { TextAlign.LEFT -> "Align left"; TextAlign.CENTER -> "Align centre"; TextAlign.RIGHT -> "Align right" }
                        Box(Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(if (s.align == a) Palette.Accent.copy(alpha = 0.2f) else Palette.Surface1)
                            .selectable(s.align == a, role = Role.RadioButton) { set { it.copy(align = a) }; seal() }, contentAlignment = Alignment.Center) {
                            Icon(icon, name, tint = if (s.align == a) Palette.Accent else Palette.Text)
                        }
                    }
                }
                ValueSlider("Curve", s.curve * 100, -100f..100f, { v -> set { it.copy(curve = if (kotlin.math.abs(v) < 3) 0f else v / 100) } }, seal, { "%.0f".format(it) })
            }
        }
    }
}

/** Twelve authored looks. */
val textPresets: List<Pair<String, TextStyle>> = listOf(
    "Classic" to TextStyle(),
    "Outline" to TextStyle(stroke = true, strokeColor = 0xFF000000.toInt(), strokeWidth = 0.1f, shadow = false),
    "Pop" to TextStyle(fill = 0xFFFFD400.toInt(), stroke = true, strokeColor = 0xFF000000.toInt(), strokeWidth = 0.12f, fontFamily = "sans-serif-black"),
    "Neon" to TextStyle(fill = 0xFFE9FFFD.toInt(), glow = true, glowColor = 0xFF2FB5A3.toInt(), shadow = false, fontFamily = "sans-serif-light", bold = false),
    "Highlight" to TextStyle(fill = 0xFF111111.toInt(), background = true, backgroundColor = 0xFFFFD400.toInt(), shadow = false, backgroundPadding = 0.3f),
    "Subtitle" to TextStyle(size = 0.05f, background = true, backgroundColor = 0xA0000000.toInt(), shadow = false, bold = false),
    "Comic" to TextStyle(fill = 0xFFFFFFFF.toInt(), stroke = true, strokeColor = 0xFF1A1A1A.toInt(), strokeWidth = 0.16f, italic = true, fontFamily = "casual", shadow = true, shadowDistance = 0.12f, shadowSoftness = 0f, shadowColor = 0xFFE5534B.toInt()),
    "Elegant" to TextStyle(fill = 0xFFF4E3C1.toInt(), fontFamily = "serif", bold = false, italic = true, letterSpacing = 0.08f, shadow = true, shadowSoftness = 0.2f),
    "Fire" to TextStyle(fill = 0xFFFFB347.toInt(), glow = true, glowColor = 0xFFFF4A1C.toInt(), stroke = true, strokeColor = 0xFF7A1A00.toInt(), strokeWidth = 0.05f, fontFamily = "sans-serif-black"),
    "Ice" to TextStyle(fill = 0xFFDFF6FF.toInt(), stroke = true, strokeColor = 0xFF2F6FE5.toInt(), strokeWidth = 0.07f, glow = true, glowColor = 0xFF4FC3F7.toInt(), shadow = false),
    "Typewriter" to TextStyle(fill = 0xFF111111.toInt(), fontFamily = "monospace", bold = false, background = true, backgroundColor = 0xF0FFFFFF.toInt(), shadow = false, backgroundPadding = 0.2f),
    "Minimal" to TextStyle(fontFamily = "sans-serif-light", bold = false, letterSpacing = 0.25f, shadow = false, size = 0.06f),
)

@Composable
private fun PresetsTab(s: TextStyle, apply: (TextStyle) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        for (row in textPresets.chunked(4)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((name, st) in row) {
                    val sel = s.copy(text = "", animIn = "", animOut = "", animLoop = "", animInUs = 0, animOutUs = 0) == st.copy(text = "", animIn = "", animOut = "", animLoop = "", animInUs = 0, animOutUs = 0)
                    Column(Modifier.weight(1f).padding(vertical = 4.dp).clip(RoundedCornerShape(10.dp)).selectable(sel, role = Role.RadioButton) { apply(st) }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().height(52.dp).background(Color(0xFF3A4048), RoundedCornerShape(10.dp)).border(if (sel) 2.dp else 0.dp, if (sel) Palette.Accent else Color.Transparent, RoundedCornerShape(10.dp))
                            .clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                            PresetSample(st)
                        }
                        Text(name, fontSize = 11.sp, color = if (sel) Palette.Accent else Palette.Text, modifier = Modifier.padding(top = 3.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun PresetSample(st: TextStyle) {
    val fam = FontFamily(android.graphics.Typeface.create(st.fontFamily.ifEmpty { "sans-serif" }, android.graphics.Typeface.NORMAL))
    val base = UiStyle(fontSize = 22.sp, fontFamily = fam, fontWeight = if (st.bold) FontWeight.Bold else FontWeight.Normal, fontStyle = if (st.italic) FontStyle.Italic else FontStyle.Normal, letterSpacing = (st.letterSpacing * 22).sp)
    Box(
        if (st.background) Modifier.background(Color(st.backgroundColor), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp) else Modifier,
        contentAlignment = Alignment.Center,
    ) {
        if (st.glow) Text("Aa", style = base.copy(color = Color(st.glowColor), shadow = androidx.compose.ui.graphics.Shadow(Color(st.glowColor), blurRadius = 16f)))
        if (st.shadow && !st.glow) Text("Aa", style = base.copy(color = Color.Transparent, shadow = androidx.compose.ui.graphics.Shadow(Color(st.shadowColor), androidx.compose.ui.geometry.Offset(3f, 3f), 6f)))
        if (st.stroke) Text("Aa", style = base.copy(color = Color(st.strokeColor), drawStyle = Stroke(width = 6f)))
        Text("Aa", style = base.copy(color = Color(st.fill)))
    }
}

@Composable
private fun AnimationTab(s: TextStyle, c: Clip, set: ((TextStyle) -> TextStyle) -> Unit, seal: () -> Unit) {
    var which by remember { mutableIntStateOf(0) }
    PillRow {
        Pill("In", which == 0, { which = 0 })
        Pill("Out", which == 1, { which = 1 })
        Pill("Loop", which == 2, { which = 2 })
    }
    val list = when (which) { 0 -> TextAnimations.ins; 1 -> TextAnimations.outs; else -> TextAnimations.loops }
    val current = when (which) { 0 -> s.animIn; 1 -> s.animOut; else -> s.animLoop }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("None", current.isEmpty(), { set { if (which == 0) it.copy(animIn = "") else if (which == 1) it.copy(animOut = "") else it.copy(animLoop = "") }; seal() })
        for (a in list) Pill(a.replace('_', ' ').replaceFirstChar { it.uppercase() }, current == a, {
            set { if (which == 0) it.copy(animIn = a) else if (which == 1) it.copy(animOut = a) else it.copy(animLoop = a) }; seal()
        })
    }
    val maxD = (c.durationUs / 2 / 1e6f).coerceAtLeast(0.2f)
    if (which == 0 && s.animIn.isNotEmpty()) ValueSlider("Duration", s.animInUs / 1e6f, 0.1f..maxD, { v -> set { it.copy(animInUs = (v * 1e6).toLong()) } }, seal, { "%.1fs".format(it) })
    if (which == 1 && s.animOut.isNotEmpty()) ValueSlider("Duration", s.animOutUs / 1e6f, 0.1f..maxD, { v -> set { it.copy(animOutUs = (v * 1e6).toLong()) } }, seal, { "%.1fs".format(it) })
    Spacer(Modifier.height(12.dp))
}
