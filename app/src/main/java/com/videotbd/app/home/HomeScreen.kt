package com.videotbd.app.home

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.videotbd.app.VideoTbdApp
import com.videotbd.app.data.ProjectSummary
import com.videotbd.app.ui.theme.Palette
import com.videotbd.app.util.Errors
import com.videotbd.app.util.formatDate
import com.videotbd.app.util.formatDuration
import com.videotbd.app.util.safe
import com.videotbd.core.Canvas
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import com.videotbd.core.Project
import com.videotbd.core.TimelineEdit
import com.videotbd.engine.MediaProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val store = (app as VideoTbdApp).store
    val thumbs = app.let { (it as VideoTbdApp).thumbs }
    val projects = store.summaries
    val importing = MutableStateFlow(false)
    /** Probed media waiting for the aspect choice. */
    val pendingMedia = MutableStateFlow<List<MediaItem>?>(null)

    fun refresh() = viewModelScope.launch { store.refresh() }

    fun onPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            importing.value = true
            val items = withContext(Dispatchers.IO) {
                uris.mapNotNull { u ->
                    try {
                        ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: SecurityException) {
                    }
                    safe("Import", null) { com.videotbd.app.media.Probe.probe(ctx, u) }
                }
            }
            importing.value = false
            if (items.isEmpty()) Errors.toast("Couldn't read the selected media") else pendingMedia.value = items
        }
    }

    /** The aspect preset that suits the first clip. */
    fun defaultAspect(items: List<MediaItem>): String {
        val m = items.firstOrNull { it.width > 0 } ?: return "9:16"
        val sideways = m.rotation % 180 != 0
        val w = if (sideways) m.height else m.width
        val h = if (sideways) m.width else m.height
        val r = w.toFloat() / h
        return when {
            abs(r - 1f) < 0.05f -> "1:1"
            r < 1f -> if (r > 0.7f) "4:5" else "9:16"
            r > 2f -> "21:9"
            r < 1.45f -> "4:3"
            else -> "16:9"
        }
    }

    fun create(aspect: String, onCreated: (String) -> Unit) {
        val items = pendingMedia.value ?: return
        pendingMedia.value = null
        val (w, h) = Canvas.presets.first { it.first == aspect }.second
        val fps = items.firstOrNull { it.kind == MediaKind.VIDEO }?.frameRate?.let { f ->
            listOf(24, 25, 30, 50, 60).minBy { abs(it - f) }
        } ?: 30
        val now = System.currentTimeMillis()
        val name = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(now))
        val base = Project(name = name, createdMs = now, modifiedMs = now, canvas = Canvas(width = w, height = h, frameRate = fps))
        val p = TimelineEdit.addToMain(base, items)
        viewModelScope.launch {
            store.save(p)
            onCreated(p.id)
        }
    }

    fun rename(id: String, name: String) = viewModelScope.launch { store.rename(id, name.trim()) }
    fun duplicate(id: String) = viewModelScope.launch { store.duplicate(id) }
    fun delete(id: String) = viewModelScope.launch { store.delete(id) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(onOpen: (String) -> Unit) {
    val vm: HomeViewModel = viewModel()
    val projects by vm.projects.collectAsState()
    val importing by vm.importing.collectAsState()
    val pending by vm.pendingMedia.collectAsState()
    var menuFor by remember { mutableStateOf<ProjectSummary?>(null) }
    var renaming by remember { mutableStateOf<ProjectSummary?>(null) }
    var deleting by remember { mutableStateOf<ProjectSummary?>(null) }

    LifecycleResumeEffect(Unit) {
        vm.refresh()
        onPauseOrDispose { }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { uris -> vm.onPicked(uris) }
    val newProject = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }

    Box(Modifier.fillMaxSize().background(Palette.Bg0)) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(span = { GridItemSpan(2) }) { Header() }
            item(span = { GridItemSpan(2) }) { NewProjectCard(onClick = newProject) }
            item(span = { GridItemSpan(2) }) {
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Projects", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text, modifier = Modifier.semantics { heading() })
                    Spacer(Modifier.width(8.dp))
                    val n = projects?.size ?: 0
                    if (n > 0) Text("$n", color = Palette.Muted, fontSize = 14.sp)
                }
            }
            val list = projects
            if (list == null) {
                item(span = { GridItemSpan(2) }) {
                    Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Palette.Accent) }
                }
            } else if (list.isEmpty()) {
                item(span = { GridItemSpan(2) }) { EmptyState() }
            } else {
                items(list, key = { it.id }) { s ->
                    ProjectCard(
                        s, vm, onClick = { onOpen(s.id) }, onLongClick = { menuFor = s }, modifier = Modifier.animateItem(),
                        onRename = { renaming = s }, onDuplicate = { vm.duplicate(s.id) }, onDelete = { deleting = s },
                    )
                }
            }
        }

        if (importing) {
            Box(Modifier.fillMaxSize().background(Color(0x99000000)).clickable(enabled = true) {}, contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    CircularProgressIndicator(color = Palette.Accent)
                    Spacer(Modifier.height(12.dp))
                    Text("Reading media…", color = Palette.Text)
                }
            }
        }
    }

    pending?.let { items ->
        AspectSheet(
            default = vm.defaultAspect(items),
            count = items.size,
            onDismiss = { vm.pendingMedia.value = null },
            onPick = { a -> vm.create(a, onOpen) },
        )
    }

    menuFor?.let { s ->
        ModalBottomSheet(onDismissRequest = { menuFor = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Palette.Bg1) {
            Text(s.name, fontWeight = FontWeight.SemiBold, color = Palette.Text, fontSize = 16.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            MenuRow(Icons.Default.Edit, "Rename") { renaming = s; menuFor = null }
            MenuRow(Icons.Default.ContentCopy, "Duplicate") { vm.duplicate(s.id); menuFor = null }
            MenuRow(Icons.Default.Delete, "Delete", danger = true) { deleting = s; menuFor = null }
            Spacer(Modifier.navigationBarsPadding().height(16.dp))
        }
    }

    renaming?.let { s ->
        RenameDialog(s.name, onDismiss = { renaming = null }, onRename = { vm.rename(s.id, it); renaming = null })
    }

    deleting?.let { s ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete project?") },
            text = { Text("\"${s.name}\" will be deleted. Your original photos and videos are not affected.") },
            confirmButton = { TextButton(onClick = { vm.delete(s.id); deleting = null }) { Text("Delete", color = Palette.Danger) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
            containerColor = Palette.Surface1,
        )
    }
}

@Composable
private fun Header() {
    Row(Modifier.statusBarsPadding().padding(top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Brush.verticalGradient(listOf(Color(0xFF2C333B), Color(0xFF14181C)))), contentAlignment = Alignment.Center) {
            AppGlyph(Modifier.size(26.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text("VidGO", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Palette.Text, modifier = Modifier.semantics { heading() })
    }
}

/** The app icon's three clips and playhead, drawn in Compose. */
@Composable
fun AppGlyph(modifier: Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
        val s = size.width / 256f
        fun bar(x: Float, y: Float, w: Float, c: Color) = drawRoundRect(c, androidx.compose.ui.geometry.Offset(x * s, y * s), androidx.compose.ui.geometry.Size(w * s, 32 * s), androidx.compose.ui.geometry.CornerRadius(9 * s))
        bar(38f, 72f, 122f, Color(0xFF2FB5A3))
        bar(98f, 114f, 122f, Color(0xFF8E7CF0))
        bar(38f, 156f, 152f, Color(0xFFF2A541))
        drawRoundRect(Color(0xFFF4F6F8), androidx.compose.ui.geometry.Offset(135 * s, 54 * s), androidx.compose.ui.geometry.Size(10 * s, 150 * s), androidx.compose.ui.geometry.CornerRadius(5 * s))
        val path = androidx.compose.ui.graphics.Path().apply { moveTo(121 * s, 40 * s); lineTo(159 * s, 40 * s); lineTo(140 * s, 62 * s); close() }
        drawPath(path, Color(0xFFF4F6F8))
    }
}

@Composable
private fun NewProjectCard(onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().heightIn(min = 112.dp).clip(RoundedCornerShape(18.dp))
            // Deep enough under white text for 4.5:1 everywhere (5.0:1 at the lightest end).
            .background(Brush.linearGradient(listOf(Color(0xFF1A7D72), Color(0xFF17716A), Color(0xFF256E8C))))
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 112.dp).padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)).background(Color(0x33FFFFFF)), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Add, null, tint = Color.White, modifier = Modifier.size(34.dp))
            }
            Spacer(Modifier.width(16.dp))
            Column {
                Text("New project", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text("Pick videos and photos", fontSize = 13.sp, color = Color.White)
            }
        }
    }
}

@Composable
private fun EmptyState() {
    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Outlined.VideoLibrary, null, tint = Palette.Muted, modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(12.dp))
        Text("No projects yet", color = Palette.Text, fontSize = 16.sp)
        Text("Tap New project to start editing", color = Palette.Muted, fontSize = 13.sp)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProjectCard(
    s: ProjectSummary, vm: HomeViewModel, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier,
    onRename: () -> Unit, onDuplicate: () -> Unit, onDelete: () -> Unit,
) {
    val haptic = com.videotbd.app.ui.rememberHaptics()
    Column(
        modifier
            .combinedClickable(onClickLabel = "Open", onLongClickLabel = "Show options", onClick = onClick, onLongClick = { haptic.long(); onLongClick() })
            .semantics {
                // Name first (the duration badge comes first in the layout), and the menu's actions directly.
                contentDescription = "${s.name}, ${formatDuration(s.durationUs)}, edited ${formatDate(s.modifiedMs)}"
                customActions = listOf(
                    CustomAccessibilityAction("Rename") { onRename(); true },
                    CustomAccessibilityAction("Duplicate") { onDuplicate(); true },
                    CustomAccessibilityAction("Delete") { onDelete(); true },
                )
            },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(0.8f).clip(RoundedCornerShape(14.dp)).background(Palette.Surface1)) {
            val cover by produceState<ImageBitmap?>(null, s.coverMedia?.uri, s.coverSourceUs) {
                val m = s.coverMedia ?: return@produceState
                value = vm.thumbs.load(m, s.coverSourceUs, 400)?.asImageBitmap()
            }
            val c = cover
            if (c != null) Image(c, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Icon(Icons.Default.Movie, null, tint = Palette.Border, modifier = Modifier.size(40.dp).align(Alignment.Center))
            Text(
                formatDuration(s.durationUs), fontSize = 11.sp, color = Color.White, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).background(Color(0x99000000), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        Text(s.name, color = Palette.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        Text(formatDate(s.modifiedMs), color = Palette.Muted, fontSize = 12.sp)
    }
}

@Composable
private fun MenuRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, danger: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (danger) Palette.Danger else Palette.Text)
        Spacer(Modifier.width(20.dp))
        Text(label, color = if (danger) Palette.Danger else Palette.Text, fontSize = 15.sp)
    }
}

@Composable
fun RenameDialog(initial: String, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    // Opens with the old name selected, so typing replaces it.
    var field by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(0, initial.length))) }
    val text = field.text
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename project") },
        text = {
            OutlinedTextField(
                field, { field = it }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) onRename(text) }),
                modifier = Modifier.focusRequester(focus),
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        confirmButton = { TextButton(onClick = { if (text.isNotBlank()) onRename(text) }) { Text("Rename") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = Palette.Surface1,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AspectSheet(default: String, count: Int, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var choice by remember { mutableStateOf(default) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Palette.Bg1) {
        Column(Modifier.padding(horizontal = 20.dp).navigationBarsPadding()) {
            Text("Aspect ratio", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text, modifier = Modifier.semantics { heading() })
            Text("$count item${if (count == 1) "" else "s"} selected. You can change this later in Canvas.", fontSize = 13.sp, color = Palette.Muted)
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for ((label, wh) in Canvas.presets) {
                    val sel = label == choice
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clip(RoundedCornerShape(10.dp)).selectable(sel, role = Role.RadioButton) { choice = label }.padding(6.dp)) {
                        Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                            val r = wh.first.toFloat() / wh.second
                            val w = if (r >= 1) 40f else 40f * r
                            val h = if (r >= 1) 40f / r else 40f
                            Box(Modifier.size(w.roundToInt().dp, h.roundToInt().dp).clip(RoundedCornerShape(4.dp))
                                .border(2.dp, if (sel) Palette.Accent else Palette.Muted, RoundedCornerShape(4.dp))
                                .background(if (sel) Palette.Accent.copy(alpha = 0.2f) else Color.Transparent))
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(label, fontSize = 13.sp, color = if (sel) Palette.Accent else Palette.Text, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            com.videotbd.app.ui.AccentButton("Create project", onClick = { onPick(choice) }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(16.dp))
        }
    }
}
