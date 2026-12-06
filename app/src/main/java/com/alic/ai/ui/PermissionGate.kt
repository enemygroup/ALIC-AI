package com.alic.ai.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

private val PgBlue = Color(0xFF008CFF)
private val PgIce = Color(0xFF8FD0FF)
private val PgGreen = Color(0xFF3DFFD0)
private val PgRed = Color(0xFFFF4D6D)

/** Permissions the app needs to work. Everything in this list is requested together. */
private fun runtimePermissions(): List<String> = buildList {
    add(Manifest.permission.RECORD_AUDIO)
    add(Manifest.permission.CAMERA)
    add(Manifest.permission.READ_CONTACTS)
    add(Manifest.permission.CALL_PHONE)
    add(Manifest.permission.READ_PHONE_STATE)
    add(Manifest.permission.READ_CALL_LOG)
    add(Manifest.permission.ANSWER_PHONE_CALLS)
    if (Build.VERSION.SDK_INT >= 33) {
        add(Manifest.permission.POST_NOTIFICATIONS)
        add(Manifest.permission.READ_MEDIA_IMAGES)
    } else {
        add(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
}

private fun isGranted(ctx: Context, p: String) =
    ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

private fun overlayOn(ctx: Context) = Settings.canDrawOverlays(ctx)
private fun accessibilityOn(ctx: Context): Boolean {
    val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
    return enabled.contains(ctx.packageName + "/")
}
private fun listenerOn(ctx: Context) =
    Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")?.contains(ctx.packageName) == true

private fun permName(p: String) = p.substringAfterLast('.').replace('_', ' ').lowercase()
    .replaceFirstChar { it.uppercase() }

/**
 * Permissions step: shown after the login and licence, before the PIN.
 * Continue unlocks only when the required runtime permissions are granted. Special permissions
 * (overlay, accessibility, notification access) open their settings page and are shown as status.
 * It skips itself when everything is already granted.
 */
@Composable
fun PermissionGate(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var tick by remember { mutableStateOf(0) }

    // Refresh the status when the user comes back from a settings page
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    val runtime = runtimePermissions()
    val missing = runtime.filter { isGranted(ctx, it) }.size < runtime.size
    val allSpecial = overlayOn(ctx) && accessibilityOn(ctx) && listenerOn(ctx)
    val requiredOk = !missing
    val requestLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }

    // Everything already granted: go on without showing this screen
    LaunchedEffect(tick) {
        if (!missing && allSpecial) onDone()
    }

    fun openSettings(action: String, withPackage: Boolean = false) {
        val i = if (withPackage) Intent(action, Uri.parse("package:${ctx.packageName}")) else Intent(action)
        try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) {}
    }

    Box(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF030712), Color(0xFF061A35), Color(0xFF030712)))),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 44.dp).widthIn(max = 420.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("PERMISSIONS", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 22.sp)
            Spacer(Modifier.height(6.dp))
            Text(
                "ALIC AI needs these to work: voice, camera, contacts, calls, notifications and media.",
                color = PgIce, fontSize = 13.sp, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(18.dp))

            runtime.forEach { p ->
                val ok = isGranted(ctx, p)
                StatusRow(permName(p), ok) {}
                Spacer(Modifier.height(8.dp))
            }

            Spacer(Modifier.height(10.dp))
            Text("Special access", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            StatusRow("Draw over other apps (floating orb)", overlayOn(ctx)) {
                openSettings(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, withPackage = true)
            }
            Spacer(Modifier.height(8.dp))
            StatusRow("Accessibility (screen tap and scroll)", accessibilityOn(ctx)) {
                openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            }
            Spacer(Modifier.height(8.dp))
            StatusRow("Notification access (media control)", listenerOn(ctx)) {
                openSettings(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            }

            Spacer(Modifier.height(22.dp))
            if (missing) {
                BlueButton("Allow permissions", {
                    requestLauncher.launch(runtime.filter { !isGranted(ctx, it) }.toTypedArray())
                }, Modifier.fillMaxWidth())
                Spacer(Modifier.height(10.dp))
            }
            BlueButton(
                if (requiredOk) "Continue" else "Allow the required permissions first",
                { if (requiredOk) onDone() },
                Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Special access can be turned on later from the settings pages above.",
                color = PgIce, fontSize = 11.sp, textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun StatusRow(label: String, ok: Boolean, onFix: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(Color(0x14008CFF))
            .border(1.dp, if (ok) PgGreen else PgRed, RoundedCornerShape(16.dp))
            .clickable(enabled = !ok) { onFix() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(if (ok) "Allowed" else "Tap to allow", color = if (ok) PgGreen else PgRed, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

