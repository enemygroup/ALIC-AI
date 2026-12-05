package com.alic.ai.ui

import android.content.Intent
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alic.ai.face.FaceLock
import kotlinx.coroutines.launch

/** Shown before the app opens. First scan = owner. Later scans must match the owner. */
@Composable
fun FaceLockScreen(onUnlocked: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val setup = !FaceLock.hasOwner(ctx) || FaceLock.changing
    var tries by remember { mutableStateOf(0) }
    var msg by remember {
        mutableStateOf(if (setup) "Register your face. Only you will be able to open ALIC AI."
        else "Look at the front camera to unlock ALIC AI.")
    }
    var busy by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val bmp = res.data?.extras?.get("data") as? Bitmap
        if (bmp == null) {
            msg = "No photo was taken. Try again."
            return@rememberLauncherForActivityResult
        }
        busy = true
        scope.launch {
            val f = FaceLock.featuresOf(ctx, bmp)
            busy = false
            if (f == null) {
                msg = "No clear face found. Face the camera in good light."
                return@launch
            }
            if (setup) {
                FaceLock.saveOwner(ctx, f)
                FaceLock.changing = false
                onUnlocked()
            } else if (FaceLock.matches(ctx, f)) {
                onUnlocked()
            } else {
                tries++
                msg = if (tries >= 5) "Too many attempts. Close and open ALIC AI again."
                else "Face does not match. Attempt $tries of 5."
            }
        }
    }

    Column(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF020818), Color(0xFF0A2A6B), Color(0xFF020818)))).padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("🔒", fontSize = 56.sp)
        Spacer(Modifier.height(12.dp))
        Text(if (setup) "Face Setup" else "Face Lock", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 24.sp)
        Spacer(Modifier.height(10.dp))
        Text(msg, color = Color(0xFFB7CDBD), fontSize = 14.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        BlueButton(
            when {
                busy -> "Checking..."
                setup -> "Register my face"
                else -> "Scan face"
            },
            {
                if (tries >= 5 || busy) return@BlueButton
                val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra("android.intent.extras.CAMERA_FACING", 1)
                if (i.resolveActivity(ctx.packageManager) == null) {
                    msg = "No camera app found on this phone."
                } else {
                    launcher.launch(i)
                }
            },
            Modifier.fillMaxWidth()
        )
    }
}
