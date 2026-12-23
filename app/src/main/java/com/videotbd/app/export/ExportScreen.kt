package com.videotbd.app.export

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.videotbd.app.editor.EditorViewModel
import com.videotbd.app.ui.AccentButton
import com.videotbd.app.ui.GhostButton
import com.videotbd.app.ui.Pill
import com.videotbd.app.ui.PillRow
import com.videotbd.app.ui.SectionLabel
import com.videotbd.app.ui.ToggleRow
import com.videotbd.app.ui.theme.Palette
import com.videotbd.app.util.formatBytes
import com.videotbd.app.util.formatDuration
import com.videotbd.app.util.quiet
import com.videotbd.app.work.JobService
import com.videotbd.app.work.JobState
import com.videotbd.app.work.Progress
import com.videotbd.core.Captions
import com.videotbd.core.Project
import com.videotbd.engine.DeviceTier
import com.videotbd.engine.ExportSettings
import com.videotbd.engine.Exporter
import kotlinx.coroutines.CancellationException
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Where an export ended up. */
data class ExportOutcome(val video: Uri, val srt: Uri?, val sizeBytes: Long)

private const val KIND = "export"

@Composable
fun ExportScreen(vm: EditorViewModel, p: Project, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val hevcOk = remember { quiet(false) { Exporter.supportsHevc() } }
    var hevc by rememberSaveable { mutableStateOf(false) }
    val maxRes = remember(hevc) { quiet(2160) { Exporter.maxResolution(hevc) } }
    val allow4k = remember { quiet(true) { DeviceTier.profile(ctx).allow4kExport } }
    var res by rememberSaveable { mutableStateOf(1080) }
    // 10-bit HDR: offered when the project has HDR clips (phone HDR video) and the phone can encode it.
    val hasHdr = remember(p) { Exporter.projectHasHdr(p) }
    val hdrOk = remember { quiet(false) { Exporter.supportsHdr() } }
    var hdr by rememberSaveable { mutableStateOf(true) }
    var fps by rememberSaveable { mutableStateOf(p.canvas.frameRate.coerceIn(24, 60)) }
    var quality by rememberSaveable { mutableStateOf("recommended") }
    var burn by rememberSaveable { mutableStateOf(p.captions.isNotEmpty() && p.captionsVisible) }
    var srt by rememberSaveable { mutableStateOf(false) }
    val job by JobService.state.collectAsState()
    val mine = job?.takeIf { it.kind() == KIND }
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    // Size of the output keeping the canvas aspect, short side = res.
    val (ow, oh) = outputSize(p, min(res, maxRes))
    val bpp = when (quality) { "low" -> 0.05; "high" -> 0.15; else -> 0.09 } * (if (hevc) 0.6 else 1.0)
    val bytes = ((ow.toLong() * oh * fps * bpp + 192_000) / 8 * (p.durationUs / 1e6)).toLong()

    Column(Modifier.fillMaxSize().background(Palette.Bg0).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (mine is JobState.Running) Unit else { mine?.let { JobService.consume(it.id) }; onClose() } }) {
                Icon(Icons.Default.Close, "Close", tint = Palette.Text)
            }
            Text("Export", color = Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        }
        when (val s = mine) {
            is JobState.Running -> Running(s.progress) { JobService.cancel(ctx) }
            is JobState.Done -> Done(s.result as? ExportOutcome, onShare = { o -> share(ctx, o) }, onClose = { JobService.consume(s.id); onClose() })
            is JobState.Failed -> Failed(s.error) { JobService.consume(s.id) }
            else -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                if (s is JobState.Cancelled) Text("Export cancelled", color = Palette.Muted, modifier = Modifier.padding(16.dp))
                Column(Modifier.fillMaxWidth().padding(16.dp).background(Palette.Surface1, RoundedCornerShape(14.dp)).padding(16.dp)) {
                    Text(p.name, color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    Text("${formatDuration(p.durationUs)} · ${ow}×$oh · $fps fps · ~${formatBytes(bytes)}", color = Palette.Muted, fontSize = 13.sp)
                }
                SectionLabel("Resolution")
                PillRow {
                    for ((r, label) in listOf(720 to "720p", 1080 to "1080p", 1440 to "1440p", 2160 to "4K")) {
                        Pill(label, res == r, { res = r }, enabled = r <= maxRes)
                    }
                }
                if (res >= 2160 && !allow4k) Text(
                    "4K isn't recommended on this phone: the export may be slow and run hot.",
                    color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                SectionLabel("Frame rate")
                PillRow { for (f in listOf(24, 25, 30, 50, 60)) Pill("$f", fps == f, { fps = f }) }
                SectionLabel("Quality")
                PillRow {
                    for ((q, label) in listOf("low" to "Smaller file", "recommended" to "Recommended", "high" to "Higher quality")) Pill(label, quality == q, { quality = q })
                }
                SectionLabel("Format")
                PillRow {
                    Pill("H.264 (most compatible)", !hevc, { hevc = false })
                    Pill("HEVC (smaller)", hevc, { hevc = true }, enabled = hevcOk)
                }
                if (hasHdr) ToggleRow("HDR (10-bit)", hdr && hdrOk, { hdr = it }, enabled = hdrOk,
                    sub = if (hdrOk) "Keeps the brightness and colour of your HDR footage (HEVC). Off: standard video for any screen."
                    else "This phone can't encode HDR video; it exports as standard video")
                ToggleRow("Burn in captions", burn, { burn = it }, enabled = p.captions.isNotEmpty(), sub = if (p.captions.isEmpty()) "No captions in this project" else null)
                ToggleRow("Also save captions (.srt)", srt, { srt = it }, enabled = p.captions.isNotEmpty())
                Spacer(Modifier.height(16.dp))
            }
        }
        if (mine == null || mine is JobState.Cancelled) {
            AccentButton("Export video", icon = Icons.Default.FileUpload, modifier = Modifier.fillMaxWidth().padding(16.dp), height = 52.dp, onClick = {
                if (Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS)
                vm.saveNow()
                val settings = ExportSettings(resolution = min(res, maxRes), fps = fps, quality = quality, hevc = hevc && hevcOk, burnCaptions = burn, writeSrt = srt, hdr = hasHdr && hdr && hdrOk)
                (mine as? JobState.Cancelled)?.let { JobService.consume(it.id) }
                startExport(ctx.applicationContext, p, settings)
            })
        }
    }
}

private fun JobState.kind(): String = when (this) {
    is JobState.Running -> kind
    is JobState.Done -> kind
    is JobState.Failed -> kind
    is JobState.Cancelled -> kind
}

private fun outputSize(p: Project, shortSide: Int): Pair<Int, Int> {
    val a = p.canvas.aspect
    fun even(v: Double) = (v / 2).roundToInt() * 2
    return if (a >= 1f) even(shortSide * a.toDouble()) to shortSide else shortSide to even(shortSide / a.toDouble())
}

@Composable
private fun Running(progress: Float, onCancel: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(contentAlignment = Alignment.Center) {
            CircularProgressIndicator(progress = { progress }, modifier = Modifier.size(140.dp), color = Palette.Accent, trackColor = Palette.Surface2, strokeWidth = 8.dp)
            Text("${(progress * 100).roundToInt()}%", color = Palette.Text, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(24.dp))
        Text("Exporting…", color = Palette.Text, fontSize = 16.sp)
        Text("You can lock the phone or leave the app; the export carries on.", color = Palette.Muted, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp))
        Spacer(Modifier.height(16.dp))
        GhostButton("Cancel", onClick = onCancel)
    }
}

@Composable
private fun Done(o: ExportOutcome?, onShare: (ExportOutcome) -> Unit, onClose: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.CheckCircle, null, tint = Palette.Accent, modifier = Modifier.size(84.dp))
        Spacer(Modifier.height(16.dp))
        Text("Saved to Movies/VidGO", color = Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        if (o != null) Text(formatBytes(o.sizeBytes) + if (o.srt != null) " · captions saved to Downloads/VidGO" else "", color = Palette.Muted, fontSize = 13.sp)
        Spacer(Modifier.height(28.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (o != null) AccentButton("Share", icon = Icons.Default.Share, onClick = { onShare(o) })
            GhostButton("Done", onClick = onClose)
        }
    }
}

@Composable
private fun Failed(error: String, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 64.dp, start = 24.dp, end = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.ErrorOutline, null, tint = Palette.Danger, modifier = Modifier.size(72.dp))
        Spacer(Modifier.height(16.dp))
        Text("Export failed", color = Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text(error, color = Palette.Muted, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(8.dp))
        Spacer(Modifier.height(16.dp))
        GhostButton("Back to settings", onClick = onRetry)
    }
}

private fun share(ctx: Context, o: ExportOutcome) {
    val send = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, o.video).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, "Share video").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Runs the export in the foreground service, then copies the file into MediaStore Movies/VidGO. */
private fun startExport(ctx: Context, p: Project, s: ExportSettings) {
    JobService.start(ctx, "Exporting ${p.name}", KIND) { pr: Progress ->
        val dir = File(ctx.cacheDir, "export").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val safeName = p.name.replace(Regex("[^A-Za-z0-9 _-]"), "_").trim().ifEmpty { "VidGO" }
        val out = File(dir, "$safeName.mp4")
        val r = Exporter(ctx).export(p, s, out) { f -> pr.report(f * 0.97f) }
        if (r.cancelled) throw CancellationException("cancelled")
        if (!r.ok || r.file == null) throw IllegalStateException(r.error ?: "The encoder stopped")
        val video = copyToMediaStore(ctx, r.file!!, "video/mp4", MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), Environment.DIRECTORY_MOVIES + "/VidGO")
        val srtFile = r.srt ?: if (s.writeSrt && p.captions.isNotEmpty()) File(dir, "$safeName.srt").apply { writeText(Captions.toSrt(p.captions)) } else null
        val srt = srtFile?.let { copyToMediaStore(ctx, it, "application/x-subrip", MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), Environment.DIRECTORY_DOWNLOADS + "/VidGO") }
        val size = r.file!!.length()
        r.file!!.delete()
        pr.report(1f)
        ExportOutcome(video, srt, size)
    }
}

private fun copyToMediaStore(ctx: Context, file: File, mime: String, collection: Uri, relPath: String): Uri {
    val cr = ctx.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = cr.insert(collection, values) ?: throw IllegalStateException("Couldn't create the file in $relPath")
    try {
        cr.openOutputStream(uri)!!.use { o -> file.inputStream().use { it.copyTo(o, 1 shl 20) } }
        cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    } catch (e: Exception) {
        cr.delete(uri, null, null)
        throw e
    }
    return uri
}
