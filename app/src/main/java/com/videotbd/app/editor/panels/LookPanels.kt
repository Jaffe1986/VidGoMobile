package com.videotbd.app.editor.panels

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import com.videotbd.app.ui.Tile
import com.videotbd.app.ui.ToggleRow
import com.videotbd.app.ui.ValueSlider
import com.videotbd.app.ui.theme.Palette
import com.videotbd.app.util.Errors
import com.videotbd.app.util.safe
import com.videotbd.core.AnimFloat
import com.videotbd.core.Canvas
import com.videotbd.core.CanvasFill
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.Effect
import com.videotbd.core.Filter
import com.videotbd.core.MediaKind
import com.videotbd.core.Project
import com.videotbd.core.Speed
import com.videotbd.core.TimelineEdit
import com.videotbd.core.newId
import com.videotbd.engine.EffectCatalog
import com.videotbd.engine.Luts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

/** A frame that stands for the clip in filter previews: its own, or the main clip under an adjustment layer. */
@Composable
private fun previewFrame(vm: EditorViewModel, p: Project, c: Clip): Bitmap? {
    val target = if (c.mediaId == null || p.mediaById(c.mediaId)?.kind == MediaKind.AUDIO) p.main.clips.firstOrNull { c.startUs >= it.startUs && c.startUs < it.endUs } ?: p.main.clips.firstOrNull() else c
    val m = target?.let { p.mediaById(it.mediaId) }
    val bmp by produceState<Bitmap?>(null, m?.uri) {
        if (m == null) return@produceState
        val src = if (m.kind == MediaKind.IMAGE) 0 else Speed.sourceTimeUs(target, target.durationUs / 2)
        value = vm.thumbs.load(m, src, 96)
    }
    return bmp
}

/** Applies a 33^3 RGB8 LUT (nearest sample) to a small bitmap for the filter grid. */
private fun applyLut(src: Bitmap, lut: ByteBuffer): Bitmap {
    val w = src.width
    val h = src.height
    val px = IntArray(w * h)
    src.getPixels(px, 0, w, 0, 0, w, h)
    val n = Luts.SIZE
    for (i in px.indices) {
        val c = px[i]
        val r = ((c shr 16) and 0xFF) * (n - 1) / 255
        val g = ((c shr 8) and 0xFF) * (n - 1) / 255
        val b = (c and 0xFF) * (n - 1) / 255
        val o = ((b * n + g) * n + r) * 3
        px[i] = (0xFF shl 24) or ((lut.get(o).toInt() and 0xFF) shl 16) or ((lut.get(o + 1).toInt() and 0xFF) shl 8) or (lut.get(o + 2).toInt() and 0xFF)
    }
    return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
}

private fun cubeIds(ctx: android.content.Context): List<String> =
    File(ctx.filesDir, "luts").listFiles()?.filter { it.extension == "cube" }?.sortedBy { it.lastModified() }?.map { "cube:" + it.nameWithoutExtension } ?: emptyList()

@Composable
fun FiltersPanel(vm: EditorViewModel, p: Project, c: Clip, close: () -> Unit) {
    val ctx = LocalContext.current
    val pickers = LocalPickers.current
    var cubesVersion by remember { mutableIntStateOf(0) }
    val cubes = remember(cubesVersion) { cubeIds(ctx) }
    val frame = previewFrame(vm, p, c)
    val previews by produceState<Map<String, ImageBitmap>>(emptyMap(), frame, cubes) {
        val f = frame ?: return@produceState
        val small = withContext(Dispatchers.Default) { Bitmap.createScaledBitmap(f, (f.width * 72 / f.height.coerceAtLeast(1)).coerceAtLeast(1), 72, true) }
        val out = HashMap<String, ImageBitmap>()
        out["none"] = small.asImageBitmap()
        value = out.toMap()
        for (id in Luts.looks.map { it.id } + cubes) {
            val img = withContext(Dispatchers.Default) { safe("Filter preview", null) { Luts.load(ctx, id)?.let { applyLut(small, it).asImageBitmap() } } }
            if (img != null) { out[id] = img; value = out.toMap() }
        }
    }
    val f = c.filter
    // Intensity changes the clips that have a filter: in a batch it follows the first of those, not only the first clip.
    val withFilter = (LocalBatchTargets.current?.clips ?: listOf(c)).firstNotNullOfOrNull { it.filter }
    PanelScaffold("Filters", close) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Tile("Import .cube", false, {
                pickers.openDocument(arrayOf("*/*")) { uri ->
                    val id = safe("Import LUT", null) { Luts.importCube(ctx, uri) }
                    if (id != null) {
                        cubesVersion++
                        vm.editTargets(c) { it.copy(filter = Filter(id, it.filter?.intensity ?: 1f)) }
                    }
                }
            }) { Icon(Icons.Default.Add, null, tint = Palette.Text) }
            Tile("None", f == null, { vm.editTargets(c) { it.copy(filter = null) } }) {
                previews["none"]?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) } ?: Icon(Icons.Default.Close, null, tint = Palette.Muted)
            }
            for (look in Luts.looks.map { it.id to it.name } + cubes.mapIndexed { i, id -> id to "LUT ${i + 1}" }) {
                val (id, name) = look
                Tile(name, f?.lutId == id, { vm.editTargets(c) { it.copy(filter = Filter(id, it.filter?.intensity ?: 1f)) } }) {
                    previews[id]?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                }
            }
        }
        ValueSlider("Intensity", (withFilter?.intensity ?: 1f) * 100, 0f..100f,
            { v -> vm.editTargets(c, "filter-${c.id}") { it.copy(filter = it.filter?.copy(intensity = v / 100)) } }, { vm.seal() }, { "%.0f".format(it) }, enabled = withFilter != null)
        Spacer(Modifier.height(8.dp))
    }
}

private fun adjustOf(c: Clip): Effect? = c.effects.firstOrNull { it.type == "adjust" }

@Composable
fun AdjustPanel(vm: EditorViewModel, c: Clip, close: () -> Unit) {
    val bt = LocalBatchTargets.current
    val anyAdjusted = (bt?.clips ?: listOf(c)).any { adjustOf(it) != null }
    fun setParam(id: String, v: Float) = vm.editTargets(c, "adj-${c.id}-$id") { cl ->
        val cur = adjustOf(cl) ?: Effect(type = "adjust")
        val prev = cur.params[id] ?: AnimFloat(EffectCatalog.adjust.params.first { it.id == id }.default)
        // A keyframed setting on a batch clip the playhead isn't over keeps its keys (see panelAnim).
        val nv = vm.panelAnim(bt != null, prev, cl, v) ?: return@editTargets cl
        val next = cur.copy(params = cur.params + (id to nv))
        cl.copy(effects = if (cl.effects.any { it.type == "adjust" }) cl.effects.map { if (it.type == "adjust") next else it } else listOf(next) + cl.effects)
    }
    PanelScaffold("Adjust", close, actions = {
        IconButton(onClick = { vm.editTargets(c) { cl -> cl.copy(effects = cl.effects.filter { it.type != "adjust" }) } }, enabled = anyAdjusted) {
            Icon(Icons.Default.RestartAlt, "Reset", tint = if (anyAdjusted) Palette.Text else Palette.Border)
        }
    }) {
        Scroll {
            for (pi in EffectCatalog.adjust.params) {
                // In a batch each slider shows the first clip a change of its setting reaches.
                val reach = bt?.reach { adjustOf(it)?.params?.get(pi.id) }
                val shown = reach?.shown ?: c
                val v = adjustOf(shown)?.params?.get(pi.id)?.at(vm.localTime(shown)) ?: pi.default
                ValueSlider(pi.label, v, pi.min..pi.max, { nv -> setParam(pi.id, if (kotlin.math.abs(nv - pi.default) < (pi.max - pi.min) * 0.015f) pi.default else nv) }, { vm.seal() },
                    { "%.0f".format(it * 100 / maxOf(kotlin.math.abs(pi.max), kotlin.math.abs(pi.min))) }, enabled = reach == null || reach.shown != null)
            }
            bt?.reach { cl -> adjustOf(cl)?.params?.values?.firstOrNull { it.animated } }?.note("A setting")?.let {
                Text(it, color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }
        }
    }
}

/**
 * Where the effect of [type] at [rank] (the clip's 1st, 2nd... effect of that type) is on [cl]: the index of the
 * clip's effect of that type at the same rank, else of its last one of that type; -1 when it has none.
 *
 * A batch edit matches effects this way, not by id: an effect added to clips one at a time has its own id on each,
 * so matching the first clip's id would change that clip alone.
 */
private fun effectIndex(cl: Clip, type: String, rank: Int): Int {
    val same = cl.effects.indices.filter { cl.effects[it].type == type }
    return same.getOrNull(rank) ?: same.lastOrNull() ?: -1
}

@Composable
fun EffectsPanel(vm: EditorViewModel, c: Clip, close: () -> Unit) {
    val bt = LocalBatchTargets.current
    val batch = bt != null
    val applied = c.effects.filter { it.type != "adjust" }
    var activeId by remember(c.id) { mutableStateOf(applied.lastOrNull()?.id) }
    val active = applied.firstOrNull { it.id == activeId }
    val categories = remember { listOf("All") + EffectCatalog.effects.map { it.category }.distinct() }
    var cat by remember { mutableStateOf("All") }
    val t = vm.localTime(c)
    PanelScaffold("Effects", close) {
        Scroll {
            if (applied.isNotEmpty()) {
                // In a batch the first clip's effects stand for the same effects on every clip (see effectIndex).
                SectionLabel(if (batch) "On the first clip" else "On this clip")
                PillRow {
                    for (e in applied) Pill((EffectCatalog.get(e.type)?.name ?: e.type) + if (!e.enabled) " (off)" else "", e.id == activeId, { activeId = e.id })
                }
            }
            if (active != null) {
                val info = EffectCatalog.get(active.type)
                val name = info?.name ?: active.type
                val type = active.type
                val rank = applied.filter { it.type == type }.indexOfFirst { it.id == active.id }
                // Changes the matching effect on every clip that has one (the shown one is the first clip's own).
                fun editMatching(mergeKey: String? = null, f: (Clip, Int) -> Clip) = vm.editTargets(c, mergeKey) { cl ->
                    val i = effectIndex(cl, type, rank)
                    if (i < 0) cl else f(cl, i)
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                    androidx.compose.material3.IconToggleButton(checked = active.enabled, onCheckedChange = { on ->
                        editMatching { cl, i -> cl.copy(effects = cl.effects.mapIndexed { j, e -> if (j == i) e.copy(enabled = on) else e }) }
                    }) {
                        Icon(if (active.enabled) Icons.Default.Visibility else Icons.Default.VisibilityOff, "Show $name", tint = Palette.Text)
                    }
                    IconButton(onClick = { editMatching { cl, i -> cl.copy(effects = cl.effects.filterIndexed { j, _ -> j != i }) }; activeId = null }) {
                        Icon(Icons.Default.Delete, "Remove $name", tint = Palette.Text)
                    }
                }
                val missing = bt?.clips?.count { effectIndex(it, type, rank) < 0 } ?: 0
                if (bt != null && missing > 0) Text(
                    if (missing == 1) "1 of the ${bt.clips.size} clips doesn't have $name yet: changing a setting adds it."
                    else "$missing of the ${bt.clips.size} clips don't have $name yet: changing a setting adds it to them.",
                    color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                val params = info?.params.orEmpty()
                for (pi in params) {
                    // In a batch the slider shows the first clip a change reaches (see panelAnim); a clip without the
                    // effect gets it, so it counts as reached and shows the first clip's value until then.
                    val reach = bt?.reach { cl -> effectIndex(cl, type, rank).takeIf { it >= 0 }?.let { cl.effects[it].params[pi.id] } }
                    val shown = reach?.shown ?: c
                    val si = effectIndex(shown, type, rank)
                    val v = if (si < 0) active.params[pi.id]?.at(t) ?: pi.default else shown.effects[si].params[pi.id]?.at(vm.localTime(shown)) ?: pi.default
                    ValueSlider(pi.label, v, pi.min..pi.max, { nv ->
                        vm.editTargets(c, "fx-${active.id}-${pi.id}") { cl ->
                            val i = effectIndex(cl, type, rank)
                            if (i < 0) {
                                // A batch clip without the effect gets it as the first clip shows it, with this change.
                                if (!batch) return@editTargets cl
                                val e = Effect(type = type, enabled = active.enabled,
                                    params = params.associate { it.id to AnimFloat(it.default) } + active.params.mapValues { AnimFloat(it.value.at(t)) } + (pi.id to AnimFloat(nv)))
                                cl.copy(effects = cl.effects + e)
                            } else {
                                val e = cl.effects[i]
                                val next = vm.panelAnim(batch, e.params[pi.id] ?: AnimFloat(pi.default), cl, nv) ?: return@editTargets cl
                                cl.copy(effects = cl.effects.mapIndexed { j, x -> if (j == i) x.copy(params = x.params + (pi.id to next)) else x })
                            }
                        }
                    }, { vm.seal() }, { "%.2f".format(it) }, enabled = reach == null || reach.shown != null)
                }
                bt?.reach { cl -> effectIndex(cl, type, rank).takeIf { it >= 0 }?.let { i -> cl.effects[i].params.values.firstOrNull { it.animated } } }
                    ?.note("A setting")?.let { Text(it, color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
            }
            PillRow { for (k in categories) Pill(k, k == cat, { cat = k }) }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                for (info in EffectCatalog.effects.filter { cat == "All" || it.category == cat }) {
                    val on = applied.any { it.type == info.id }
                    Tile(info.name, on, {
                        val e = Effect(type = info.id, params = info.params.associate { it.id to AnimFloat(it.default) })
                        // Every clip of a batch gets the effect, each its own copy (the shown clip keeps e's id).
                        vm.editTargets(c) { cl -> cl.copy(effects = cl.effects + if (cl.id == c.id) e else e.copy(id = newId())) }
                        activeId = e.id
                    }) { EffectGlyph(info.code) }
                }
            }
        }
    }
}

@Composable
private fun EffectGlyph(code: Int) {
    val hue = (code * 37) % 360
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
        val a = androidx.compose.ui.graphics.Color.hsv(hue.toFloat(), 0.55f, 0.85f)
        val b = androidx.compose.ui.graphics.Color.hsv(((hue + 140) % 360).toFloat(), 0.5f, 0.45f)
        drawRect(androidx.compose.ui.graphics.Brush.linearGradient(listOf(a, b)))
        drawCircle(androidx.compose.ui.graphics.Color.White.copy(alpha = 0.25f), size.minDimension * 0.22f, center = androidx.compose.ui.geometry.Offset(size.width * 0.65f, size.height * 0.4f))
    }
}

@Composable
fun CanvasPanel(vm: EditorViewModel, p: Project, close: () -> Unit) {
    val cv = p.canvas
    val pickers = LocalPickers.current
    PanelScaffold("Canvas", close) {
        Scroll {
            SectionLabel("Aspect ratio")
            PillRow {
                for ((label, wh) in Canvas.presets) {
                    Pill(label, cv.width == wh.first && cv.height == wh.second, { vm.edit { pr -> pr.copy(canvas = pr.canvas.copy(width = wh.first, height = wh.second)) } })
                }
            }
            SectionLabel("Background")
            PillRow {
                Pill("Black", cv.fill == CanvasFill.BLACK, { vm.edit { pr -> pr.copy(canvas = pr.canvas.copy(fill = CanvasFill.BLACK)) } })
                Pill("Colour", cv.fill == CanvasFill.COLOR, { vm.edit { pr -> pr.copy(canvas = pr.canvas.copy(fill = CanvasFill.COLOR)) } })
                Pill("Blur", cv.fill == CanvasFill.BLUR, { vm.edit { pr -> pr.copy(canvas = pr.canvas.copy(fill = CanvasFill.BLUR)) } })
                Pill("Image", cv.fill == CanvasFill.IMAGE, {
                    pickers.pickVisual(true) { uri ->
                        try {
                            vm.getApplication<android.app.Application>().contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        } catch (_: Exception) {
                        }
                        vm.edit { pr -> pr.copy(canvas = pr.canvas.copy(fill = CanvasFill.IMAGE, fillImageUri = uri.toString())) }
                    }
                })
            }
            if (cv.fill == CanvasFill.COLOR) ColorSwatches(cv.fillColor, { c -> vm.edit { pr -> pr.copy(canvas = pr.canvas.copy(fillColor = c)) } })
            if (cv.fill == CanvasFill.BLUR) Text("The clip itself, blurred, fills the empty space.", color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
            SectionLabel("Frame rate")
            PillRow {
                for (f in listOf(24, 25, 30, 50, 60)) Pill("$f fps", cv.frameRate == f, { vm.edit { pr -> pr.copy(canvas = pr.canvas.copy(frameRate = f)) } })
            }
            ToggleRow("Show captions", p.captionsVisible, { on -> vm.edit { it.copy(captionsVisible = on) } })
        }
    }
}
