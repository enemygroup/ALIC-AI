package com.alic.ai.ui

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.alic.ai.security.AppPin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Look: pure black, electric blue and neon cyan. No white backgrounds.
private val BgBlack = Color(0xFF030712)
private val Blue = Color(0xFF1E6BFF)
private val Cyan = Color(0xFF5CE1FF)
private val Muted = Color(0xFF8FB8F0)
private val OkGreen = Color(0xFF39FFB0)
private val ErrRed = Color(0xFFFF4D6D)
private const val PIN_LEN = 6

/** Starts the fingerprint prompt (Android BiometricPrompt). [onFail] gets a readable message. */
fun showFingerprint(activity: FragmentActivity, onOk: () -> Unit, onFail: (String) -> Unit) {
    try {
        showFingerprintUnsafe(activity, onOk, onFail)
    } catch (e: SecurityException) {
        onFail("Fingerprint is not allowed on this phone. Use your PIN.")
    } catch (e: Exception) {
        onFail("Fingerprint could not start. Use your PIN.")
    }
}

private fun showFingerprintUnsafe(activity: FragmentActivity, onOk: () -> Unit, onFail: (String) -> Unit) {
    val can = BiometricManager.from(activity).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
    if (can != BiometricManager.BIOMETRIC_SUCCESS) {
        onFail("No fingerprint is set up on this phone. Use your PIN.")
        return
    }
    val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { onOk() }
        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { onFail(errString.toString()) }
    })
    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle("ALIC AI")
        .setSubtitle("Unlock with your fingerprint")
        .setNegativeButtonText("Use PIN")
        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        .build()
    prompt.authenticate(info)
}

/** Plain blue button, used by other lock screens too. */
@Composable
fun BlueButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.height(52.dp).clip(RoundedCornerShape(26.dp))
            .background(Brush.horizontalGradient(listOf(Color(0xFF0A2A6B), Blue, Cyan)))
            .border(1.dp, Cyan, RoundedCornerShape(26.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Text(text, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp) }
}

private enum class LockStage { CREATE, CONFIRM, PIN, FINGERPRINT }

/** PIN + fingerprint lock. First launch: create PIN, confirm, then enable fingerprint. After that: PIN or fingerprint. */
@Composable
fun AppLockScreen(onUnlocked: () -> Unit) {
    val ctx = LocalContext.current
    val activity = ctx as? FragmentActivity
    val faceOn = AppPin.isOn(ctx, "face")
    val fpUsable = AppPin.isOn(ctx, "fp") && activity != null &&
        BiometricManager.from(ctx).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
    // Never leave the user with no way in: if nothing usable is on, PIN is used
    val pinOn = AppPin.isOn(ctx, "pin") || (!faceOn && !fpUsable)
    // Only the chosen method is shown. Face lock stands alone (PIN is a backup only if PIN is on)
    if (faceOn) {
        FaceLockScreen(onUnlocked = onUnlocked, allowPin = pinOn)
        return
    }
    val setup = pinOn && !AppPin.hasPin(ctx)
    var stage by remember {
        mutableStateOf(
            when {
                setup -> LockStage.CREATE
                pinOn -> LockStage.PIN
                else -> LockStage.FINGERPRINT
            }
        )
    }
    var entry by remember { mutableStateOf("") }
    var firstPin by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf(if (setup) "Create a $PIN_LEN-digit PIN" else "Enter your PIN") }
    var isError by remember { mutableStateOf(false) }
    var shakeTick by remember { mutableStateOf(0) }
    val shake = remember { Animatable(0f) }

    // Shake animation on a wrong PIN
    LaunchedEffect(shakeTick) {
        if (shakeTick > 0) {
            for (v in listOf(16f, -16f, 12f, -12f, 7f, -7f, 0f)) shake.animateTo(v, tween(45))
        }
    }

    fun fail(text: String) {
        isError = true
        msg = text
        entry = ""
        shakeTick++
    }

    fun press(d: String) {
        if (entry.length >= PIN_LEN) return
        isError = false
        entry += d
    }

    fun backspace() {
        if (entry.isNotEmpty()) entry = entry.dropLast(1)
        isError = false
    }

    fun confirm() {
        when (stage) {
            LockStage.CREATE -> {
                if (entry.length < 4) { fail("PIN must be at least 4 digits"); return }
                firstPin = entry
                entry = ""
                stage = LockStage.CONFIRM
                msg = "Confirm your PIN"
            }
            LockStage.CONFIRM -> {
                if (entry != firstPin) {
                    firstPin = ""
                    stage = LockStage.CREATE
                    fail("PINs do not match. Start again.")
                    return
                }
                AppPin.setPin(ctx, entry)   // stored as salted SHA-256, never as plain text
                entry = ""
                stage = LockStage.FINGERPRINT
                msg = "Turn on fingerprint unlock"
            }
            LockStage.PIN -> {
                val wait = AppPin.lockoutRemainingMs(ctx)
                if (wait > 0) { fail("Too many wrong PINs. Try again in ${(wait + 999) / 1000}s"); return }
                if (AppPin.check(ctx, entry)) { AppPin.recordSuccess(ctx); onUnlocked() }
                else {
                    AppPin.recordFailure(ctx)
                    val left = AppPin.lockoutRemainingMs(ctx)
                    fail(if (left > 0) "Locked for ${(left + 999) / 1000}s after repeated wrong PINs" else "Wrong PIN. Try again.")
                }
            }
            LockStage.FINGERPRINT -> {}
        }
    }

    val canConfirm = (stage == LockStage.CREATE || stage == LockStage.CONFIRM || stage == LockStage.PIN) && entry.length >= 4

    Box(
        Modifier.fillMaxSize().background(BgBlack),
        contentAlignment = Alignment.TopCenter
    ) {
        AnimatedContent(
            targetState = stage == LockStage.FINGERPRINT,
            transitionSpec = { fadeIn(tween(350)) togetherWith fadeOut(tween(250)) },
            label = "lockStage"
        ) { fingerprintMode ->
            if (fingerprintMode) {
                FingerprintPane(
                    setup = setup,
                    activity = activity,
                    allowPin = pinOn,
                    onSuccess = onUnlocked,
                    onUsePin = { stage = LockStage.PIN; msg = "Enter your PIN" }
                )
            } else {
                PinPane(
                    title = if (setup) "Create PIN" else "Enter PIN",
                    message = msg,
                    isError = isError,
                    entry = entry,
                    shakeX = shake.value,
                    canConfirm = canConfirm,
                    showFingerprintLink = fpUsable && !setup,
                    onDigit = { press(it) },
                    onBackspace = { backspace() },
                    onConfirm = { confirm() },
                    onFingerprint = {
                        stage = LockStage.FINGERPRINT
                    },
                    onForgot = { msg = "To reset the PIN, clear ALIC AI's app data." }
                )
            }
        }
    }
}

@Composable
private fun PinPane(
    title: String,
    message: String,
    isError: Boolean,
    entry: String,
    shakeX: Float,
    canConfirm: Boolean,
    showFingerprintLink: Boolean,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    onConfirm: () -> Unit,
    onFingerprint: () -> Unit,
    onForgot: () -> Unit
) {
    Column(
        Modifier.fillMaxSize().padding(top = 56.dp, start = 24.dp, end = 24.dp, bottom = 24.dp).widthIn(max = 420.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        LockBadge()
        Spacer(Modifier.height(18.dp))
        Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 26.sp)
        Spacer(Modifier.height(6.dp))
        Text(
            message, color = if (isError) ErrRed else Muted, fontSize = 14.sp, textAlign = TextAlign.Center,
            modifier = Modifier.graphicsLayer { translationX = shakeX }
        )
        Spacer(Modifier.height(22.dp))

        // 6 PIN indicators: filled as digits are entered
        Row(
            Modifier.graphicsLayer { translationX = shakeX },
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            repeat(PIN_LEN) { i -> PinDot(filled = i < entry.length, error = isError) }
        }

        Spacer(Modifier.height(26.dp))

        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val gap = 16.dp
            val key: Dp = minOf(84.dp, (maxWidth - gap * 2) / 3)
            Column(verticalArrangement = Arrangement.spacedBy(gap), horizontalAlignment = Alignment.CenterHorizontally) {
                val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"))
                val letters = mapOf("2" to "ABC", "3" to "DEF", "4" to "GHI", "5" to "JKL", "6" to "MNO", "7" to "PQRS", "8" to "TUV", "9" to "WXYZ", "0" to "")
                rows.forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        row.forEach { d ->
                            DigitKey(d, letters[d].orEmpty(), key) { onDigit(d) }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    ActionKey("⌫", key, onBackspace)
                    DigitKey("0", "", key) { onDigit("0") }
                    ActionKey("✓", key, onConfirm, enabled = canConfirm, primary = true)
                }
            }
        }

        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("Forgot PIN?", color = Cyan, fontSize = 14.sp, modifier = Modifier.clickable { onForgot() }.padding(8.dp))
            if (showFingerprintLink) {
                Text("Use fingerprint", color = Cyan, fontSize = 14.sp, modifier = Modifier.clickable { onFingerprint() }.padding(8.dp))
            }
        }
    }
}

@Composable
private fun FingerprintPane(
    setup: Boolean,
    activity: FragmentActivity?,
    allowPin: Boolean,
    onSuccess: () -> Unit,
    onUsePin: () -> Unit
) {
    val ctxF = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(0) }            // 0 idle, 1 scanning, 2 success, 3 error
    var status by remember { mutableStateOf(if (setup) "Turn on fingerprint unlock" else "Place your finger on the sensor") }

    fun scan() {
        if (activity == null) { state = 3; status = "Fingerprint is not available on this screen."; return }
        state = 1
        status = "Scanning..."
        showFingerprint(
            activity,
            {
                state = 2
                status = "Unlocked"
                if (setup) AppPin.setOn(ctxF, "fp", true)
                scope.launch { delay(650); onSuccess() }
            },
            { err -> state = 3; status = err }
        )
    }

    // Start scanning right away in unlock mode
    LaunchedEffect(Unit) { if (!setup) scan() }

    val spin by rememberInfiniteTransition(label = "spin").animateFloat(
        0f, 360f, infiniteRepeatable(tween(6000, easing = LinearEasing)), label = "spin"
    )
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        0.96f, 1.04f, infiniteRepeatable(tween(1400, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse"
    )
    val scanY by rememberInfiniteTransition(label = "scan").animateFloat(
        -1f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Reverse), label = "scanY"
    )

    val ring = when (state) {
        2 -> Brush.sweepGradient(listOf(OkGreen, Cyan, OkGreen))
        3 -> Brush.sweepGradient(listOf(ErrRed, ErrRed, ErrRed))
        else -> Brush.sweepGradient(listOf(Blue, Cyan, Color.Transparent, Blue))
    }

    Column(
        Modifier.fillMaxSize().padding(top = 56.dp, start = 24.dp, end = 24.dp, bottom = 24.dp).widthIn(max = 420.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        LockBadge()
        Spacer(Modifier.height(18.dp))
        Text(if (setup) "Fingerprint Setup" else "Fingerprint Unlock", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 26.sp)
        Spacer(Modifier.height(6.dp))
        Text(status, color = when (state) { 2 -> OkGreen; 3 -> ErrRed; else -> Muted }, fontSize = 14.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(30.dp))

        // Scanner: rotating ring, pulse glow, moving scan line, fingerprint drawing
        Box(Modifier.size(230.dp).graphicsLayer { scaleX = pulse; scaleY = pulse }, contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxSize().clip(CircleShape).background(Color(0x221E6BFF)))
            Box(Modifier.fillMaxSize().graphicsLayer { rotationZ = spin }.border(4.dp, ring, CircleShape))
            Box(Modifier.size(196.dp).border(1.dp, Color(0x552F7BFF), CircleShape))
            // scanning line sweeping up and down inside the circle
            Box(Modifier.size(196.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
                if (state == 1 || state == 0) {
                    Box(
                        Modifier.fillMaxWidth().height(3.dp)
                            .offset(y = (98 * scanY).dp)
                            .background(Brush.horizontalGradient(listOf(Color.Transparent, Cyan, Color.Transparent)))
                    )
                }
            }
            FingerprintGlyph(if (state == 2) OkGreen else Cyan, Modifier.size(120.dp))
        }

        Spacer(Modifier.weight(1f))
        if (setup) {
            BlueButton("Enable fingerprint", { scan() }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp))
            BlueButton("Skip for now", { onSuccess() }, Modifier.fillMaxWidth())
        } else {
            BlueButton(if (state == 3) "Try again" else "Touch to unlock", { scan() }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp))
            if (allowPin) Text("Use PIN", color = Cyan, fontSize = 14.sp, modifier = Modifier.clickable { onUsePin() }.padding(8.dp))
        }
    }
}

@Composable
private fun LockBadge() {
    val glow by rememberInfiniteTransition(label = "badge").animateFloat(
        0.6f, 1f, infiniteRepeatable(tween(1800), RepeatMode.Reverse), label = "badgeGlow"
    )
    Box(
        Modifier.size(96.dp).graphicsLayer { alpha = glow }.clip(CircleShape)
            .background(Color(0x141E6BFF))
            .border(2.dp, Brush.sweepGradient(listOf(Cyan, Blue, Cyan)), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        LockGlyph(Modifier.size(44.dp))
    }
}

/** Padlock drawn with shapes so it stays crisp on every screen size. */
@Composable
private fun LockGlyph(modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val bodyW = w * 0.62f
        val bodyH = h * 0.46f
        val left = (w - bodyW) / 2f
        val top = h * 0.46f
        drawArc(
            color = Cyan, startAngle = 180f, sweepAngle = 180f, useCenter = false,
            topLeft = Offset(w * 0.27f, h * 0.10f), size = Size(w * 0.46f, h * 0.62f),
            style = Stroke(w * 0.08f, cap = StrokeCap.Round)
        )
        drawRoundRect(
            brush = Brush.verticalGradient(listOf(Cyan, Blue)),
            topLeft = Offset(left, top), size = Size(bodyW, bodyH),
            cornerRadius = CornerRadius(w * 0.1f)
        )
        drawCircle(BgBlack, radius = w * 0.07f, center = Offset(w / 2f, top + bodyH * 0.45f))
    }
}

/** Fingerprint drawn with concentric arcs. */
@Composable
private fun FingerprintGlyph(color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val c = Offset(size.width / 2f, size.height / 2f)
        for (k in 0 until 5) {
            val r = size.width * (0.14f + 0.085f * k)
            drawArc(
                color = color.copy(alpha = 0.95f - k * 0.1f),
                startAngle = 200f - k * 8f, sweepAngle = 150f + k * 10f, useCenter = false,
                topLeft = Offset(c.x - r, c.y - r), size = Size(r * 2f, r * 2f),
                style = Stroke(size.width * 0.045f, cap = StrokeCap.Round)
            )
        }
        drawLine(color.copy(alpha = 0.9f), Offset(c.x, c.y), Offset(c.x, c.y + size.height * 0.36f), strokeWidth = size.width * 0.045f, cap = StrokeCap.Round)
    }
}

@Composable
private fun PinDot(filled: Boolean, error: Boolean) {
    val size by animateFloatAsState(if (filled) 1f else 0.7f, spring(dampingRatio = 0.5f), label = "dot")
    val color = if (error) ErrRed else Blue
    Box(
        Modifier.size(14.dp).graphicsLayer { scaleX = size; scaleY = size }.clip(CircleShape)
            .background(if (filled) color else Color.Transparent)
            .border(1.5.dp, if (filled) Cyan else Color(0x665CE1FF), CircleShape)
    )
}

@Composable
private fun DigitKey(digit: String, letters: String, size: Dp, onTap: () -> Unit) {
    val scale = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    Box(
        Modifier.size(size).graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(CircleShape)
            .background(Brush.verticalGradient(listOf(Color(0x332F7BFF), Color(0x0C1E6BFF))))
            .border(1.5.dp, Brush.linearGradient(listOf(Blue, Cyan, Blue)), CircleShape)
            .pointerInput(digit) {
                detectTapGestures(
                    onPress = {
                        scope.launch { scale.animateTo(0.9f, tween(70)) }
                        tryAwaitRelease()
                        scope.launch { scale.animateTo(1f, spring(dampingRatio = 0.45f)) }
                    },
                    onTap = { onTap() }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(digit, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = (size.value * 0.36f).sp)
            if (letters.isNotEmpty()) Text(letters, color = Muted, fontSize = (size.value * 0.12f).sp)
        }
    }
}

@Composable
private fun ActionKey(symbol: String, size: Dp, onTap: () -> Unit, enabled: Boolean = true, primary: Boolean = false) {
    val scale = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val fill = if (primary && enabled) Brush.verticalGradient(listOf(Blue, Color(0xFF0A2A6B)))
    else Brush.verticalGradient(listOf(Color(0x221E6BFF), Color(0x0A1E6BFF)))
    Box(
        Modifier.size(size).graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(CircleShape)
            .background(fill)
            .border(1.5.dp, if (enabled) Cyan else Color(0x335CE1FF), CircleShape)
            .pointerInput(symbol, enabled) {
                detectTapGestures(
                    onPress = {
                        scope.launch { scale.animateTo(0.9f, tween(70)) }
                        tryAwaitRelease()
                        scope.launch { scale.animateTo(1f, spring(dampingRatio = 0.45f)) }
                    },
                    onTap = { if (enabled) onTap() }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Text(symbol, color = if (enabled) Color.White else Muted, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.36f).sp)
    }
}
