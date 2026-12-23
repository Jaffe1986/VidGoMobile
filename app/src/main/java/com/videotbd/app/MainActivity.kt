package com.videotbd.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.videotbd.app.editor.EditorScreen
import com.videotbd.app.home.HomeScreen
import com.videotbd.app.ui.theme.Palette
import com.videotbd.app.ui.theme.VideoTbdTheme
import com.videotbd.app.util.Errors

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        setContent {
            VideoTbdTheme { AppRoot() }
        }
    }
}

@Composable
private fun AppRoot() {
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        Errors.messages.collect { msg ->
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(msg)
        }
    }
    Box(Modifier.fillMaxSize().background(Palette.Bg0)) {
        AnimatedContent(
            targetState = openId,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "screen",
        ) { id ->
            if (id == null) HomeScreen(onOpen = { openId = it })
            else EditorScreen(projectId = id, onBack = { openId = null })
        }
        SnackbarHost(
            snackbar,
            Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 60.dp, start = 16.dp, end = 16.dp),
        ) { data ->
            Snackbar(containerColor = Palette.Surface2, contentColor = Palette.Text, shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) {
                Text(data.visuals.message)
            }
        }
        // Background job progress for screen readers (polite live region, above every screen).
        com.videotbd.app.editor.JobAnnouncer(Modifier.align(Alignment.TopCenter).statusBarsPadding())
    }
}
