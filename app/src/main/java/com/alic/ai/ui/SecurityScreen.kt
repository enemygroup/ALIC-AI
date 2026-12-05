package com.alic.ai.ui

import android.text.format.DateFormat
import androidx.biometric.BiometricManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.alic.ai.security.AppPin
import java.util.Date

/** Owner security: biometric status, last unlock, and PIN change (the current PIN re-verifies the owner). */
@Composable
fun SecuritySettingsScreen(vm: AlicViewModel, nav: NavController) {
    val ctx = LocalContext.current
    var current by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var facePin by remember { mutableStateOf("") }
    var faceMsg by remember { mutableStateOf("") }

    val bio = when (BiometricManager.from(ctx).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
        BiometricManager.BIOMETRIC_SUCCESS -> "Available (fingerprint)"
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "No fingerprint enrolled on this phone"
        BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> "No biometric hardware"
        else -> "Not available"
    }
    val last = AppPin.lastUnlockMs(ctx)

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Owner Security", onBack = { nav.popBackStack() }) {}
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            SectionTitle("STATUS")
            NeoCard(Modifier.fillMaxWidth()) {
                Text("PIN lock: ${if (AppPin.hasPin(ctx)) "On" else "Not set"}", color = C.Text, fontWeight = FontWeight.SemiBold)
                Text("Fingerprint: $bio", color = C.Sub, fontSize = 13.sp)
                Text(
                    "Last unlock: " + if (last == 0L) "never" else DateFormat.format("dd MMM yyyy, hh:mm a", Date(last)).toString(),
                    color = C.Sub, fontSize = 13.sp
                )
                Text("Relocks after 30 seconds in the background.", color = C.Sub, fontSize = 12.sp)
                Text(
                    "Note: the fingerprint prompt accepts any fingerprint enrolled on this phone. It cannot tell which person it is.",
                    color = C.Muted, fontSize = 11.sp
                )
            }

            Spacer(Modifier.height(16.dp))
            SectionTitle("OWNER FACE")
            NeoCard(Modifier.fillMaxWidth()) {
                Text("Owner face: " + if (com.alic.ai.face.FaceLock.hasOwner(ctx)) "Registered" else "Not registered", color = C.Text, fontWeight = FontWeight.SemiBold)
                Text("Enter your PIN to replace the owner face. The old face stays until the new one is saved.", color = C.Sub, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(facePin, { if (it.length <= 6 && it.all { c -> c.isDigit() }) facePin = it },
                    label = { Text("PIN") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(), colors = fieldColors(), shape = RoundedCornerShape(14.dp))
                Spacer(Modifier.height(10.dp))
                RedButton("Change owner face", {
                    val wait = AppPin.lockoutRemainingMs(ctx)
                    when {
                        wait > 0 -> faceMsg = "Too many wrong PINs. Try again in ${(wait + 999) / 1000}s."
                        facePin.length < 4 -> faceMsg = "Enter your PIN."
                        !AppPin.check(ctx, facePin) -> { AppPin.recordFailure(ctx); faceMsg = "Wrong PIN." }
                        else -> {
                            AppPin.recordSuccess(ctx)
                            facePin = ""
                            com.alic.ai.face.FaceLock.changing = true
                            vm.faceUnlocked = false
                        }
                    }
                }, Modifier.fillMaxWidth())
                if (faceMsg.isNotBlank()) Text(faceMsg, color = C.Sub, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            }

            Spacer(Modifier.height(16.dp))
            SectionTitle("CHANGE PIN")
            NeoCard(Modifier.fillMaxWidth()) {
                Text("Enter the current PIN to confirm it is you.", color = C.Sub, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(current, { if (it.length <= 6 && it.all { c -> c.isDigit() }) current = it },
                    label = { Text("Current PIN") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(), colors = fieldColors(), shape = RoundedCornerShape(14.dp))
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(newPin, { if (it.length <= 6 && it.all { c -> c.isDigit() }) newPin = it },
                    label = { Text("New PIN (4 to 6 digits)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(), colors = fieldColors(), shape = RoundedCornerShape(14.dp))
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(confirm, { if (it.length <= 6 && it.all { c -> c.isDigit() }) confirm = it },
                    label = { Text("Confirm new PIN") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(), colors = fieldColors(), shape = RoundedCornerShape(14.dp))
                Spacer(Modifier.height(10.dp))
                RedButton("Change PIN", {
                    val wait = AppPin.lockoutRemainingMs(ctx)
                    when {
                        wait > 0 -> msg = "Too many wrong PINs. Try again in ${(wait + 999) / 1000}s."
                        !AppPin.check(ctx, current) -> { AppPin.recordFailure(ctx); msg = "Current PIN is wrong." }
                        newPin.length < 4 -> msg = "New PIN must be at least 4 digits."
                        newPin != confirm -> msg = "The new PINs do not match."
                        else -> {
                            AppPin.setPin(ctx, newPin)
                            current = ""; newPin = ""; confirm = ""
                            msg = "PIN changed."
                        }
                    }
                }, Modifier.fillMaxWidth())
                if (msg.isNotBlank()) Text(msg, color = C.Sub, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}
