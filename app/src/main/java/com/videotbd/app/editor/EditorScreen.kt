package com.videotbd.app.editor

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.Brightness6
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.SpaceBar
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.FilterVintage
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Subject
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Texture
import androidx.compose.material.icons.filled.Title
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.FormatPaint
import androidx.compose.material.icons.filled.FontDownload
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.videotbd.app.editor.panels.PanelHost
import com.videotbd.app.export.ExportScreen
import com.videotbd.app.home.RenameDialog
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import com.videotbd.app.ui.AccentButton
import com.videotbd.app.ui.ToolButton
import com.videotbd.app.ui.touchTarget
import com.videotbd.app.util.spokenTime
import com.videotbd.app.ui.theme.Palette
import com.videotbd.app.util.Errors
import com.videotbd.app.util.formatTime
import com.videotbd.app.work.JobService
import com.videotbd.app.work.JobState
import com.videotbd.core.ClipKind
import com.videotbd.core.Project
import com.videotbd.core.TrackKind

/** Document pickers with a callback, for panels (fonts, LUTs, SRT, stickers…). */
class Pickers(
    val openDocument: (mimes: Array<String>, onPicked: (Uri) -> Unit) -> Unit,
    val createDocument: (name: String, mime: String, onCreated: (Uri) -> Unit) -> Unit,
    val pickVisual: (imagesOnly: Boolean, onPicked: (Uri) -> Unit) -> Unit,
)

val LocalPickers = staticCompositionLocalOf<Pickers> { error("No pickers") }

@Composable
fun EditorScreen(projectId: String, onBack: () -> Unit) {
    // The editor's view model lives as long as this screen (its player is released on leaving).
    val owner = remember(projectId) {
        object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
    }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    val app = LocalContext.current.applicationContext as Application
    val vm: EditorViewModel = viewModel(viewModelStoreOwner = owner, factory = EditorViewModel.Factory(app, projectId))
    val project by vm.project.collectAsState()
    val loadFailed by vm.loadFailed.collectAsState()

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.onBackground() }

    val p = project
    if (p == null) {
        Box(Modifier.fillMaxSize().background(Palette.Bg0), contentAlignment = Alignment.Center) {
            if (loadFailed) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("This project couldn't be opened", color = Palette.Text)
                Spacer(Modifier.height(12.dp))
                AccentButton("Back", onClick = onBack)
            } else CircularProgressIndicator(color = Palette.Accent)
        }
        return
    }

    // ---- pickers ----
    var onDoc by remember { mutableStateOf<((Uri) -> Unit)?>(null) }
    var onCreate by remember { mutableStateOf<((Uri) -> Unit)?>(null) }
    var onVisual by remember { mutableStateOf<((Uri) -> Unit)?>(null) }
    val openDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
            onDoc?.invoke(uri)
        }
        onDoc = null
    }
    val createDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) { uri ->
        if (uri != null) onCreate?.invoke(uri)
        onCreate = null
    }
    val visualOne = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onVisual?.invoke(uri)
        onVisual = null
    }
    val addMain = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { uris -> vm.addToMain(uris, atEnd = true) }
    val pickers = remember {
        Pickers(
            openDocument = { mimes, cb -> onDoc = cb; openDoc.launch(mimes) },
            createDocument = { name, _, cb -> onCreate = cb; createDoc.launch(name) },
            pickVisual = { imagesOnly, cb ->
                onVisual = cb
                visualOne.launch(PickVisualMediaRequest(if (imagesOnly) ActivityResultContracts.PickVisualMedia.ImageOnly else ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            },
        )
    }
    val actions = remember {
        EditorActions(
            addMain = { addMain.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
            addOverlay = { pickers.pickVisual(false) { vm.addOverlay(it) } },
            addSticker = { pickers.openDocument(arrayOf("image/png", "image/webp", "image/gif")) { vm.addSticker(it) } },
            addAudio = { pickers.openDocument(arrayOf("audio/*", "video/*")) { vm.addAudio(it) } },
            replace = { pickers.pickVisual(false) { vm.replaceSelected(it) } },
        )
    }

    val panel by vm.panel.collectAsState()
    val fullscreen by vm.fullscreen.collectAsState()
    val exportOpen by vm.exportOpen.collectAsState()
    val selection by vm.selection.collectAsState()
    val menu by vm.menu.collectAsState()
    val busy by vm.busy.collectAsState()
    val multiMode by vm.multiMode.collectAsState()
    val batchEdit by vm.batchEdit.collectAsState()
    var renaming by remember { mutableStateOf(false) }
    // Kept across panels (the toolbar leaves composition while a panel is open); reset on a new selection or menu.
    val toolbarScroll = androidx.compose.foundation.rememberScrollState()
    androidx.compose.runtime.LaunchedEffect(selection, menu, multiMode, batchEdit) { toolbarScroll.scrollTo(0) }

    BackHandler {
        when {
            exportOpen -> vm.exportOpen.value = false
            vm.eyedropper.value != null -> vm.eyedropper.value = null
            fullscreen -> vm.fullscreen.value = false
            panel != null -> vm.openPanel(null)
            multiMode && batchEdit -> vm.closeBatchEdit()
            multiMode -> vm.exitMulti()
            selection != Selection.None -> vm.select(Selection.None)
            menu != Menu.ROOT -> vm.menu.value = Menu.ROOT
            else -> { vm.saveNow(); onBack() }
        }
    }

    CompositionLocalProvider(LocalPickers provides pickers) {
        Box(Modifier.fillMaxSize().background(if (fullscreen) Color.Black else Palette.Bg0)) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                if (!fullscreen) TopBar(p.name, onBack = { vm.saveNow(); onBack() }, onRename = { renaming = true }, onExport = { vm.pause(); vm.exportOpen.value = true })
                val pv = panel
                PreviewArea(
                    vm, p, Modifier.weight(1f).fillMaxWidth(), interactive = !fullscreen,
                    onEditText = { vm.openPanel(Panel.Text(0)) },
                )
                JobBanner()
                TransportRow(vm, p, fullscreen)
                if (!fullscreen) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        if (pv != null) {
                            val maxH = if (pv.tall) 460.dp else 360.dp
                            // A steady minimum height, except with the keyboard up (the preview needs that room).
                            val imeUp = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
                            Box(Modifier.fillMaxWidth().background(Palette.Bg1).imePadding().heightIn(min = if (imeUp) 0.dp else 300.dp, max = if (imeUp) 220.dp else maxH)) {
                                PanelHost(vm, p, pv)
                            }
                        } else {
                            Column {
                                Timeline(
                                    vm, p, Modifier.fillMaxWidth().height(236.dp), onAddMain = actions.addMain,
                                    // The Audio menu lives in the root toolbar: leave multi-select and any selection to show it now
                                    // (in multi-select its bar would hide it until Done, then pop up unasked).
                                    onAddAudio = {
                                        if (vm.multiMode.value) vm.exitMulti()
                                        vm.select(Selection.None)
                                        vm.menu.value = Menu.AUDIO
                                    },
                                )
                                if (multiMode) MultiSelectBar(vm, p, toolbarScroll) else BottomToolbar(vm, p, actions, toolbarScroll)
                            }
                        }
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().statusBarsPadding(), color = Palette.Accent)
            AnimatedVisibility(exportOpen, enter = slideInVertically(tween(250)) { it } + fadeIn(), exit = slideOutVertically(tween(200)) { it } + fadeOut()) {
                ExportScreen(vm, p, onClose = { vm.exportOpen.value = false })
            }
        }
    }

    if (renaming) RenameDialog(p.name, onDismiss = { renaming = false }, onRename = { vm.rename(it); renaming = false })
}

class EditorActions(
    val addMain: () -> Unit,
    val addOverlay: () -> Unit,
    val addSticker: () -> Unit,
    val addAudio: () -> Unit,
    val replace: () -> Unit,
)

@Composable
private fun TopBar(name: String, onBack: () -> Unit, onRename: () -> Unit, onExport: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Palette.Text) }
        Box(
            Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Rename project", role = Role.Button, onClick = onRename)
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(name, color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        AccentButton("Export", onClick = onExport, icon = Icons.Default.FileUpload, height = 38.dp, modifier = Modifier.padding(end = 8.dp))
    }
}

/** A thin bar showing a background job (export, captions, AI) while the editor stays usable. */
@Composable
private fun JobBanner() {
    val st by JobService.state.collectAsState()
    val s = st
    if (s is JobState.Running) {
        val ctx = LocalContext.current
        val src = remember { MutableInteractionSource() }
        Row(Modifier.fillMaxWidth().background(Palette.Surface1).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            // Read as one line; the polite announcements come from JobAnnouncer (always on top).
            Row(
                Modifier.weight(1f).clearAndSetSemantics {
                    contentDescription = "${s.title}, ${(s.progress * 100).toInt()} percent"
                    progressBarRangeInfo = ProgressBarRangeInfo(s.progress.coerceIn(0f, 1f), 0f..1f)
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(s.title, color = Palette.Text, fontSize = 12.sp, modifier = Modifier.width(140.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.weight(1f).padding(horizontal = 8.dp), color = Palette.Accent, trackColor = Palette.Surface2)
                Text("${(s.progress * 100).toInt()}%", color = Palette.Muted, fontSize = 12.sp)
            }
            Box(
                Modifier.padding(start = 6.dp).touchTarget(src) { JobService.cancel(ctx) }.semantics { contentDescription = "Cancel ${s.title}" }
                    .clip(RoundedCornerShape(6.dp)).indication(src, ripple()).padding(horizontal = 6.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Cancel", color = Palette.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun TransportRow(vm: EditorViewModel, p: Project, fullscreen: Boolean) {
    val playhead by vm.playhead.collectAsState()
    val playing by vm.playing.collectAsState()
    val canUndo by vm.canUndo.collectAsState()
    val canRedo by vm.canRedo.collectAsState()
    val selection by vm.selection.collectAsState()
    val multiMode by vm.multiMode.collectAsState()
    val sel = (selection as? Selection.ClipSel)?.let { p.clipById(it.id) }
    // One clip's keyframes: never in multi-select mode (its bar and panels act on every picked clip).
    val keyable = !multiMode && sel != null && sel.hasPicture && sel.kind != ClipKind.ADJUSTMENT
    val hasKey = keyable && remember(sel, playhead) { vm.hasTransformKeyAtPlayhead(sel) }
    val inClip = sel != null && playhead >= sel.startUs && playhead <= sel.endUs

    // The time readout gets the room the buttons leave. Measured at the current font size, so the duration is never
    // cut off: "time / duration" on one line, else the time over the duration, else (narrow phone, large font) a line
    // of its own above the buttons.
    // Tight lines (not the theme's 24 sp), so time over duration still fits the 48 dp row.
    val readStyle = LocalTextStyle.current.merge(
        TextStyle(fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium, fontFamily = FontFamily.Monospace, letterSpacing = 0.sp),
    )
    val measurer = rememberTextMeasurer()
    val total = formatTime(p.durationUs)
    val now = formatTime(playhead)
    // Monospace: the duration is as wide as any time up to it.
    val stampPx = remember(total, readStyle, measurer) { measurer.measure(total, readStyle).size.width }
    val linePx = remember(total, readStyle, measurer) { measurer.measure("$total / $total", readStyle).size.width }

    @Composable
    fun Readout(modifier: Modifier, stacked: Boolean, center: Boolean = false) = Text(
        if (stacked) buildAnnotatedString { append(now); append("\n"); withStyle(SpanStyle(color = Palette.Muted)) { append(total) } }
        else AnnotatedString("$now / $total"),
        style = readStyle, color = Palette.Text, maxLines = 2, textAlign = if (center) TextAlign.Center else TextAlign.Start,
        modifier = modifier.playheadSemantics(vm, playhead, p.durationUs),
    )

    BoxWithConstraints(Modifier.fillMaxWidth().background(if (fullscreen) Color.Black else Palette.Bg0)) {
        // Beside the readout: the row's padding (16), the readout's own (8), Play, the buttons' row padding (4) and
        // its 48 dp buttons. Full screen splits what's left with a spacer that keeps Play centred.
        val buttons = if (fullscreen) 1 else 5
        val fixed = 16.dp + 8.dp + 48.dp + 4.dp + 48.dp * buttons
        val room = if (fullscreen) (maxWidth - fixed + 8.dp) / 2 - 8.dp else maxWidth - fixed
        val roomPx = with(LocalDensity.current) { (room - 1.dp).toPx() }
        val oneLine = linePx <= roomPx
        val above = !oneLine && stampPx > roomPx
        Column(Modifier.fillMaxWidth()) {
            if (above) Readout(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp), stacked = false, center = true)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (above) Spacer(Modifier.weight(1f)) else Readout(Modifier.weight(1f).padding(start = 8.dp), stacked = !oneLine)
                Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button) { vm.togglePlay() }, contentAlignment = Alignment.Center) {
                    Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Pause" else "Play", tint = Palette.Text, modifier = Modifier.size(32.dp))
                }
                // Full screen has room to keep Play centred.
                if (fullscreen) Spacer(Modifier.weight(1f))
                // Not weighted: the buttons keep their 48 dp on a narrow phone (the time readout gives way, see above).
                Row(Modifier.padding(start = 4.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    if (!fullscreen) {
                        // Multi-select: tap clips to pick several, then move, delete or edit them together.
                        androidx.compose.material3.IconToggleButton(
                            checked = multiMode,
                            onCheckedChange = { on -> vm.pause(); if (on) vm.enterMulti() else vm.exitMulti() },
                            modifier = Modifier.semantics { stateDescription = if (multiMode) "On" else "Off" },
                        ) {
                            Icon(Icons.Default.Checklist, "Select several clips", tint = if (multiMode) Palette.Accent else Palette.Text)
                        }
                        IconButton(onClick = { vm.undo() }, enabled = canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo", tint = if (canUndo) Palette.Text else Palette.Border) }
                        IconButton(onClick = { vm.redo() }, enabled = canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "Redo", tint = if (canRedo) Palette.Text else Palette.Border) }
                        IconButton(onClick = { vm.toggleKeyframe() }, enabled = keyable && inClip) {
                            KeyDiamondIcon(filled = hasKey, enabled = keyable && inClip, contentDescription = if (hasKey) "Remove keyframe" else "Add keyframe")
                        }
                    }
                    IconButton(onClick = { vm.fullscreen.value = !fullscreen; if (!fullscreen) vm.select(Selection.None) }) {
                        Icon(if (fullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen, if (fullscreen) "Exit full screen" else "Full screen", tint = Palette.Text)
                    }
                }
            }
        }
    }
}

@Composable
fun KeyDiamondIcon(filled: Boolean, enabled: Boolean, size: androidx.compose.ui.unit.Dp = 20.dp, contentDescription: String? = null) {
    androidx.compose.foundation.Canvas(Modifier.size(size).then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier)) {
        val c = center
        val r = this.size.minDimension / 2 * 0.8f
        val path = androidx.compose.ui.graphics.Path().apply { moveTo(c.x, c.y - r); lineTo(c.x + r, c.y); lineTo(c.x, c.y + r); lineTo(c.x - r, c.y); close() }
        val col = when {
            !enabled -> Palette.Border
            filled -> Palette.Keyframe
            else -> Palette.Text
        }
        if (filled) drawPath(path, col) else drawPath(path, col, style = androidx.compose.ui.graphics.drawscope.Stroke(1.8.dp.toPx()))
        if (!filled && enabled) {
            drawLine(col, androidx.compose.ui.geometry.Offset(c.x - r * 0.4f, c.y), androidx.compose.ui.geometry.Offset(c.x + r * 0.4f, c.y), 1.5.dp.toPx())
            drawLine(col, androidx.compose.ui.geometry.Offset(c.x, c.y - r * 0.4f), androidx.compose.ui.geometry.Offset(c.x, c.y + r * 0.4f), 1.5.dp.toPx())
        }
    }
}

private data class Tool(val icon: ImageVector, val label: String, val enabled: Boolean = true, val badge: String? = null, val onClick: () -> Unit)

@Composable
private fun BottomToolbar(vm: EditorViewModel, p: Project, actions: EditorActions, scroll: androidx.compose.foundation.ScrollState) {
    val selection by vm.selection.collectAsState()
    val menu by vm.menu.collectAsState()
    val playhead by vm.playhead.collectAsState()
    val sel = (selection as? Selection.ClipSel)?.let { p.clipById(it.id) }
    val onMain = sel != null && p.trackOf(sel.id)?.kind == TrackKind.MAIN
    val media = sel?.let { p.mediaById(it.mediaId) }
    fun open(panel: Panel) = vm.openPanel(panel)

    val tools: List<Tool> = when {
        sel != null -> when (sel.kind) {
            ClipKind.VIDEO, ClipKind.IMAGE -> buildList {
                val video = sel.kind == ClipKind.VIDEO
                add(Tool(Icons.Default.ContentCut, "Split") { vm.splitSelected() })
                if (video) add(Tool(Icons.Default.Speed, "Speed") { open(Panel.Speed) })
                if (video) add(Tool(Icons.Default.VolumeUp, "Volume") { open(Panel.Volume) })
                add(Tool(Icons.Default.OpenWith, "Transform") { open(Panel.Transform) })
                add(Tool(Icons.Default.Crop, "Crop") { open(Panel.Crop) })
                add(Tool(Icons.Default.FilterVintage, "Filters") { open(Panel.Filters) })
                add(Tool(Icons.Default.Tune, "Adjust") { open(Panel.Adjust) })
                add(Tool(Icons.Default.AutoAwesome, "Effects") { open(Panel.Effects) })
                if (video && media?.hasAudio == true) add(Tool(Icons.Default.CleaningServices, "Clean audio") { open(Panel.CleanAudio) })
                add(Tool(Icons.Default.PersonRemove, "Cutout", badge = "AI") { open(Panel.Cutout) })
                if (video) add(Tool(Icons.Default.Vibration, "Stabilize", badge = "AI") { open(Panel.Stabilize) })
                add(Tool(Icons.Default.CenterFocusStrong, "Reframe", badge = "AI") { com.videotbd.app.editor.panels.Jobs.autoReframe(vm, sel.id) })
                add(Tool(Icons.Default.CropFree, "Mask") { open(Panel.Mask) })
                add(Tool(Icons.Default.Colorize, "Chroma key") { open(Panel.Chroma) })
                if (!onMain) add(Tool(Icons.Default.Layers, "Blend") { open(Panel.Blend) })
                if (video) add(Tool(Icons.Default.RecordVoiceOver, "Voice FX") { open(Panel.VoiceFx) })
                add(Tool(Icons.Default.FindReplace, "Replace") { actions.replace() })
                add(Tool(Icons.Default.ContentCopy, "Duplicate") { vm.duplicateSelected() })
                add(Tool(Icons.Default.Delete, "Delete") { vm.deleteSelected() })
            }
            ClipKind.AUDIO -> listOf(
                Tool(Icons.Default.ContentCut, "Split") { vm.splitSelected() },
                Tool(Icons.Default.VolumeUp, "Volume") { open(Panel.Volume) },
                Tool(Icons.Default.Speed, "Speed") { open(Panel.Speed) },
                Tool(Icons.Default.CleaningServices, "Clean audio") { open(Panel.CleanAudio) },
                Tool(Icons.Default.RecordVoiceOver, "Voice FX") { open(Panel.VoiceFx) },
                Tool(Icons.Default.GraphicEq, "Beats") { open(Panel.Beats) },
                Tool(Icons.Default.ContentCopy, "Duplicate") { vm.duplicateSelected() },
                Tool(Icons.Default.Delete, "Delete") { vm.deleteSelected() },
            )
            ClipKind.TEXT -> listOf(
                Tool(Icons.Default.Edit, "Edit") { open(Panel.Text(0)) },
                Tool(Icons.Default.FontDownload, "Font") { open(Panel.Text(1)) },
                Tool(Icons.Default.FormatPaint, "Style") { open(Panel.Text(2)) },
                Tool(Icons.Default.AutoAwesome, "Presets") { open(Panel.Text(3)) },
                Tool(Icons.Default.Animation, "Animation") { open(Panel.Text(4)) },
                Tool(Icons.Default.OpenWith, "Transform") { open(Panel.Transform) },
                Tool(Icons.Default.RecordVoiceOver, "Speak", badge = "AI") { open(Panel.Tts(sel.text?.text.orEmpty())) },
                Tool(Icons.Default.ContentCut, "Split") { vm.splitSelected() },
                Tool(Icons.Default.ContentCopy, "Duplicate") { vm.duplicateSelected() },
                Tool(Icons.Default.Delete, "Delete") { vm.deleteSelected() },
            )
            ClipKind.ADJUSTMENT -> listOf(
                Tool(Icons.Default.FilterVintage, "Filters") { open(Panel.Filters) },
                Tool(Icons.Default.Tune, "Adjust") { open(Panel.Adjust) },
                Tool(Icons.Default.AutoAwesome, "Effects") { open(Panel.Effects) },
                Tool(Icons.Default.ContentCut, "Split") { vm.splitSelected() },
                Tool(Icons.Default.ContentCopy, "Duplicate") { vm.duplicateSelected() },
                Tool(Icons.Default.Delete, "Delete") { vm.deleteSelected() },
            )
            else -> listOf(
                Tool(Icons.Default.OpenWith, "Transform") { open(Panel.Transform) },
                Tool(Icons.Default.FilterVintage, "Filters") { open(Panel.Filters) },
                Tool(Icons.Default.Tune, "Adjust") { open(Panel.Adjust) },
                Tool(Icons.Default.CropFree, "Mask") { open(Panel.Mask) },
                Tool(Icons.Default.Layers, "Blend") { open(Panel.Blend) },
                Tool(Icons.Default.ContentCut, "Split") { vm.splitSelected() },
                Tool(Icons.Default.ContentCopy, "Duplicate") { vm.duplicateSelected() },
                Tool(Icons.Default.Delete, "Delete") { vm.deleteSelected() },
            )
        }
        selection is Selection.CaptionSel -> {
            val cap = p.captions.firstOrNull { it.id == (selection as Selection.CaptionSel).id }
            listOf(
                Tool(Icons.Default.Edit, "Edit captions") { open(Panel.Captions) },
                Tool(Icons.Default.RecordVoiceOver, "Speak", badge = "AI") { open(Panel.Tts(cap?.text.orEmpty())) },
                Tool(Icons.Default.Delete, "Delete") { vm.deleteSelected() },
            )
        }
        menu == Menu.AUDIO -> listOf(
            Tool(Icons.Default.LibraryMusic, "Music") { actions.addAudio() },
            Tool(Icons.Default.MusicNote, "Sound FX") { actions.addAudio() },
            Tool(Icons.Default.Mic, "Voice-over") { open(Panel.VoiceOver) },
            Tool(Icons.Default.RecordVoiceOver, "Text to speech", badge = "AI") { open(Panel.Tts("")) },
            Tool(Icons.Default.Audiotrack, "Extract audio", enabled = p.main.clips.any { it.kind == ClipKind.VIDEO }) {
                val c = p.main.clips.firstOrNull { playhead >= it.startUs && playhead < it.endUs && it.kind == ClipKind.VIDEO }
                when {
                    c == null -> Errors.toast("Put the playhead over a video clip")
                    // The core refuses (a locked clip can't be muted, so its sound would play twice): say why.
                    p.main.locked -> Errors.toast(EditorViewModel.LANE_LOCKED)
                    else -> vm.edit { pr -> com.videotbd.core.TimelineEdit.detachAudio(pr, c.id).first }
                }
            },
        )
        menu == Menu.TEXT -> listOf(
            Tool(Icons.Default.Title, "Add text") { vm.addText() },
            Tool(Icons.Default.ClosedCaption, "Auto captions", badge = "AI") { open(Panel.Captions) },
            Tool(Icons.Default.Subject, "Transcript") { open(Panel.Transcript) },
            Tool(Icons.Default.RecordVoiceOver, "Text to speech", badge = "AI") { open(Panel.Tts("")) },
        )
        else -> listOf(
            Tool(Icons.Default.Movie, "Edit") {
                val c = p.main.clips.firstOrNull { playhead >= it.startUs && playhead < it.endUs } ?: p.main.clips.lastOrNull()
                if (c != null) vm.selectClip(c.id)
            },
            Tool(Icons.Default.MusicNote, "Audio") { vm.menu.value = Menu.AUDIO },
            Tool(Icons.Default.TextFields, "Text") { vm.menu.value = Menu.TEXT },
            Tool(Icons.Default.ClosedCaption, "Captions") { open(Panel.Captions) },
            Tool(Icons.Default.AutoFixHigh, "AI tools") { open(Panel.AiTools) },
            Tool(Icons.Default.AddPhotoAlternate, "Overlay") { actions.addOverlay() },
            Tool(Icons.Default.EmojiEmotions, "Stickers") { actions.addSticker() },
            Tool(Icons.Default.FilterVintage, "Filters") { vm.addAdjustmentLayer(Panel.Filters) },
            Tool(Icons.Default.Tune, "Adjust") { vm.addAdjustmentLayer(Panel.Adjust) },
            Tool(Icons.Default.AutoAwesome, "Effects") { vm.addAdjustmentLayer(Panel.Effects) },
            Tool(Icons.Default.Subject, "Transcript") { open(Panel.Transcript) },
            Tool(Icons.Default.AspectRatio, "Canvas") { open(Panel.Canvas) },
        )
    }

    val showBack = sel != null || selection is Selection.CaptionSel || menu != Menu.ROOT
    Row(Modifier.fillMaxWidth().heightIn(min = 76.dp).background(Palette.Bg1), verticalAlignment = Alignment.CenterVertically) {
        if (showBack) {
            Box(
                Modifier.width(48.dp).height(76.dp).clickable(role = Role.Button) { if (menu != Menu.ROOT && selection == Selection.None) vm.menu.value = Menu.ROOT else vm.select(Selection.None) },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Default.ChevronLeft, "Back", tint = Palette.Text, modifier = Modifier.size(28.dp)) }
            Box(Modifier.width(1.dp).height(40.dp).background(Palette.Border))
        }
        Row(Modifier.weight(1f).horizontalScroll(scroll).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            for (t in tools) ToolButton(t.icon, t.label, t.onClick, enabled = t.enabled, badge = t.badge)
        }
    }
}

/**
 * The bar shown in multi-select mode: a line with "N selected" (announced when it changes) and a hint, over the
 * actions. First Edit, Delete, Split, Duplicate and Done, sharing the width, so every one is in reach without
 * scrolling at any phone width or font size. Edit swaps in the clip tools that make sense for several clips at
 * once (each applies to every suitable clip), in a row that scrolls between Back and Done.
 */
@Composable
private fun MultiSelectBar(vm: EditorViewModel, p: Project, scroll: androidx.compose.foundation.ScrollState) {
    val multi by vm.multi.collectAsState()
    val batchEdit by vm.batchEdit.collectAsState()
    val clips = multi.mapNotNull { p.clipById(it) }
    val n = clips.size
    val editing = batchEdit && n > 0
    fun open(panel: Panel) = vm.openPanel(panel)
    fun anySuits(panel: Panel) = clips.any { vm.suits(panel, it, p) }
    val cuts = com.videotbd.app.editor.panels.rememberSpeechCuts()
    com.videotbd.app.editor.panels.SpeechCutDialogs(vm, p, cuts)
    @Composable
    fun BarDivider() = Box(Modifier.width(1.dp).height(40.dp).background(Palette.Border))

    Column(Modifier.fillMaxWidth().background(Palette.Bg1)) {
        // One node for TalkBack, read again when the count changes.
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (n == 0) "Tap clips" else "$n selected", color = Palette.Text, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(
                when {
                    n == 0 -> "to select them"
                    editing -> "Crop, Transform, Mask: one at a time"
                    else -> "Hold and drag one to move all"
                },
                color = Palette.Muted, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 8.dp),
            )
        }
        if (editing) {
            val tools = buildList {
                if (anySuits(Panel.Volume)) add(Tool(Icons.Default.VolumeUp, "Volume") { open(Panel.Volume) })
                if (anySuits(Panel.Speed)) add(Tool(Icons.Default.Speed, "Speed") { open(Panel.Speed) })
                if (anySuits(Panel.CleanAudio)) add(Tool(Icons.Default.CleaningServices, "Clean audio") { open(Panel.CleanAudio) })
                if (anySuits(Panel.VoiceFx)) add(Tool(Icons.Default.RecordVoiceOver, "Voice FX") { open(Panel.VoiceFx) })
                if (anySuits(Panel.Filters)) add(Tool(Icons.Default.FilterVintage, "Filters") { open(Panel.Filters) })
                if (anySuits(Panel.Adjust)) add(Tool(Icons.Default.Tune, "Adjust") { open(Panel.Adjust) })
                if (anySuits(Panel.Effects)) add(Tool(Icons.Default.AutoAwesome, "Effects") { open(Panel.Effects) })
                if (anySuits(Panel.Blend)) add(Tool(Icons.Default.Layers, "Blend") { open(Panel.Blend) })
                // Silence and filler cuts searched only within the selected clips with sound (a video and the audio
                // extracted from it, say); the cut ripples every lane so they stay in step.
                if (clips.any { it.hasSound }) {
                    add(Tool(Icons.Default.SpaceBar, "Silences", badge = "AI") { cuts.findSilences(vm) })
                    add(Tool(Icons.Default.ContentCut, "Fillers", badge = "AI") { cuts.findFillerWords(vm) })
                }
                add(Tool(Icons.Default.ContentCut, "Split") { vm.splitMulti() })
                add(Tool(Icons.Default.ContentCopy, "Duplicate") { vm.duplicateMulti() })
                add(Tool(Icons.Default.Delete, "Delete") { vm.deleteMulti() })
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(48.dp).heightIn(min = 64.dp).clickable(role = Role.Button) { vm.closeBatchEdit() }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.ChevronLeft, "Back", tint = Palette.Text, modifier = Modifier.size(28.dp))
                }
                BarDivider()
                Row(Modifier.weight(1f).horizontalScroll(scroll).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    for (t in tools) ToolButton(t.icon, t.label, t.onClick, enabled = t.enabled, badge = t.badge)
                }
                // Always in reach: leaves multi-select mode.
                BarDivider()
                ToolButton(Icons.Default.DoneAll, "Done", { vm.exitMulti() })
            }
        } else {
            val tools = listOf(
                Tool(Icons.Default.Edit, "Edit", enabled = n > 0) { vm.openBatchEdit() },
                Tool(Icons.Default.Delete, "Delete", enabled = n > 0) { vm.deleteMulti() },
                Tool(Icons.Default.ContentCut, "Split", enabled = n > 0) { vm.splitMulti() },
                Tool(Icons.Default.ContentCopy, "Duplicate", enabled = n > 0) { vm.duplicateMulti() },
            )
            // Equal shares of the width instead of a scrolling row: on a narrow phone the buttons get a little closer.
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                for (t in tools) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { ToolButton(t.icon, t.label, t.onClick, enabled = t.enabled) }
                BarDivider()
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { ToolButton(Icons.Default.DoneAll, "Done", { vm.exitMulti() }) }
            }
        }
    }
}

/**
 * The playhead as an accessible scrubber: its position in seconds as a range, set directly or moved by
 * one or five seconds with the custom actions (TalkBack's swipe up/down moves it by one second).
 */
fun Modifier.playheadSemantics(vm: EditorViewModel, playheadUs: Long, durationUs: Long, label: String = "Playhead"): Modifier = semantics {
    val durS = (durationUs / 1e6f).coerceAtLeast(0.1f)
    contentDescription = label
    stateDescription = "${spokenTime(playheadUs)} of ${spokenTime(durationUs)}"
    progressBarRangeInfo = ProgressBarRangeInfo((playheadUs / 1e6f).coerceIn(0f, durS), 0f..durS, steps = (durS.toInt() - 1).coerceAtLeast(0))
    setProgress("Seek") { v -> vm.pause(); vm.seek((v * 1e6).toLong(), true); true }
    fun step(name: String, d: Long) = CustomAccessibilityAction(name) { vm.pause(); vm.seek(vm.playhead.value + d, true); true }
    customActions = listOf(
        step("Back 1 second", -1_000_000), step("Forward 1 second", 1_000_000),
        step("Back 5 seconds", -5_000_000), step("Forward 5 seconds", 5_000_000),
    )
}

/**
 * Announces background jobs politely: every 10 % of progress, then how the job ended. A one-pixel node at the
 * top of the window, drawn last so no screen (the export sheet included) covers it.
 */
@Composable
fun JobAnnouncer(modifier: Modifier = Modifier) {
    val st by JobService.state.collectAsState()
    val msg = when (val s = st) {
        is JobState.Running -> "${s.title}, ${((s.progress * 100).toInt() / 10) * 10} percent"
        is JobState.Done -> "${s.title} finished"
        is JobState.Failed -> "${s.title} failed"
        is JobState.Cancelled -> "${s.title} cancelled"
        null -> ""
    }
    Box(modifier.fillMaxWidth().height(1.dp).clearAndSetSemantics {
        liveRegion = LiveRegionMode.Polite
        if (msg.isNotEmpty()) contentDescription = msg
    })
}
