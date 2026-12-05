package com.alic.ai.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.alic.ai.data.SecureStore

/** All API keys in one place. Each key is stored on this phone only (encrypted storage). */
@Composable
fun ApiKeysScreen(vm: AlicViewModel, nav: NavController) {
    val ctx = LocalContext.current
    val store = SecureStore(ctx)
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("API Keys", onBack = { nav.popBackStack() }) {}
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text("Paste a key, then tap Save. Tap \"How to create\" to open the page where you make that key.", color = C.Sub, fontSize = 12.sp, modifier = Modifier.padding(bottom = 10.dp))

            KeyCard("Gemini API key", "Main AI brain and voice.",
                "https://aistudio.google.com/app/apikey", vm.hasKey) { vm.saveApiKey(it) }

            KeyCard("OpenAI (ChatGPT) API key", "Optional coding engine.",
                "https://platform.openai.com/api-keys", vm.hasOpenAIKey) { vm.saveOpenAIKey(it) }

            KeyCard("Groq API key", "Fast AI provider (saved for use).",
                "https://console.groq.com/keys", store.groqKey.isNotBlank()) { store.groqKey = it }

            KeyCard("Tavily API key", "Web search for ALIC (saved for use).",
                "https://app.tavily.com/home", store.tavilyKey.isNotBlank()) { store.tavilyKey = it }

            KeyCard("YouTube Data API key", "Plays songs and videos directly.",
                "https://console.cloud.google.com/apis/library/youtube.googleapis.com", store.youtubeKey.isNotBlank()) { vm.saveYouTubeKey(it) }
        }
    }
}

@Composable
private fun KeyCard(title: String, hint: String, url: String, saved: Boolean, onSave: (String) -> Unit) {
    val ctx = LocalContext.current
    var value by remember { mutableStateOf("") }
    var isSaved by remember(saved) { mutableStateOf(saved) }
    NeoCard(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(title, color = C.Text, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
            Text(if (isSaved) "Saved" else "Not set", color = if (isSaved) C.Neon else C.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(hint, color = C.Sub, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value, { value = it }, label = { Text("Paste key here") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(), colors = fieldColors(), shape = RoundedCornerShape(14.dp)
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            RedButton("Save", {
                if (value.isNotBlank()) {
                    onSave(value.trim())
                    isSaved = true
                    value = ""
                }
            }, Modifier.weight(1f))
            GhostButton("How to create", { openUrl(ctx, url) }, Modifier.weight(1f))
        }
    }
}

private fun openUrl(ctx: Context, url: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        // no browser available
    }
}
