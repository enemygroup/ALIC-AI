package com.alic.ai.ui

import android.annotation.SuppressLint
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavController

/** The 17 overlay characters. Files are the originals in assets/overlay-toys/ (names unchanged). */
val OVERLAY_AVATARS = listOf("alien", "blob", "cat", "circle", "cloud", "droid", "drop", "flower", "ghost", "hexagon", "mech", "pebble", "pill", "puddle", "square", "star", "triangle")

/** Pick the floating overlay character. The preview loads the same HTML used by the overlay. */
@Composable
fun AvatarScreen(vm: AlicViewModel, nav: NavController) {
    val current = vm.settings.overlayAvatar
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Overlay character", onBack = { nav.popBackStack() }) {}
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            PreviewBox(current)
            Spacer(Modifier.height(12.dp))
            OVERLAY_AVATARS.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                    row.forEach { name ->
                        val selected = name == current
                        Box(
                            Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                                .background(if (selected) C.Neon.copy(alpha = 0.18f) else C.Card)
                                .border(1.dp, if (selected) C.Neon else C.Muted.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                                .clickable { vm.updateSettings { it.copy(overlayAvatar = name) } }
                                .padding(vertical = 14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(name.replaceFirstChar { it.uppercase() }, color = if (selected) C.Neon else C.Text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PreviewBox(name: String) {
    Box(Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(20.dp)).background(C.Card)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    setBackgroundColor(0)
                    settings.javaScriptEnabled = true
                    webViewClient = WebViewClient()
                }
            },
            update = { wv -> wv.loadUrl("file:///android_asset/overlay-toys/$name.html") }
        )
    }
}
