package com.alic.ai.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import androidx.fragment.app.FragmentActivity
import com.alic.ai.face.FaceLock
import com.alic.ai.security.AppPin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

// Midnight black, electric blue, deep navy
private val Midnight = Color(0xFF030712)
private val ElectricBlue = Color(0xFF008CFF)
private val Navy = Color(0xFF061A35)
private val IceBlue = Color(0xFF8FD0FF)
private val SuccessBlue = Color(0xFF3DFFD0)
private val ErrorRed = Color(0xFFFF4D6D)

/**
 * Owner face lock, done inside ALIC AI. The front camera feed shows inside the hologram.
 * The photo is matched with the MobileFaceNet embedding (see FaceLock). The animation never unlocks by itself.
 */
@Composable
fun FaceLockScreen(onUnlocked: () -> Unit, allowPin: Boolean = false) {
    val ctx = LocalContext.current
    val activity = ctx as? FragmentActivity
    val scope = rememberCoroutineScope()
    val setup = !FaceLock.hasOwner(ctx) || FaceLock.changing
    var state by remember { mutableStateOf(0) }            // 0 idle, 1 scanning, 2 verified, 3 error
    var msg by remember { mutableStateOf(if (setup) "Register your face in the frame" else "Position your face inside the frame") }
    var tries by remember { mutableStateOf(0) }
    var showPin by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf("") }
    var cameraOn by remember { mutableStateOf(false) }
    var captureTick by remember { mutableStateOf(0) }
    val samples = remember { mutableListOf<FloatArray>() }

    fun succeed() {
        state = 2
        msg = "Face verified"
        cameraOn = false
        scope.launch { delay(700); onUnlocked() }
    }

    fun fail(text: String) {
        state = 3
        msg = text
        cameraOn = false
    }

    // A photo was taken: find the face and match it
    fun handlePhoto(bmp: Bitmap) {
        state = 1
        msg = "Scanning..."
        scope.launch {
            val f = FaceLock.featuresOf(ctx, bmp)
            if (f == null) {
                fail("No clear face found. Face the camera in good light.")
                return@launch
            }
            if (setup) {
                samples += f
                if (samples.size < 3) {
                    state = 0
                    msg = "Good. Capture ${samples.size + 1} of 3. Move your head slightly."
                } else {
                    FaceLock.enroll(ctx, samples.toList())
                    samples.clear()
                    FaceLock.changing = false
                    succeed()
                }
            } else if (FaceLock.matches(ctx, f)) {
                succeed()
            } else {
                tries++
                fail(if (tries >= 5) "Access denied. Close and open ALIC AI again."
                else "Access denied. Face does not match. Attempt $tries of 5.")
            }
        }
    }

    // Start: show the live camera inside the hologram, then take the photo after a short hold
    fun startScan() {
        if (tries >= 5) return
        state = 1
        msg = "Hold still..."
        cameraOn = true
    }

    LaunchedEffect(cameraOn) {
        if (cameraOn) {
            delay(2200)
            captureTick++
        }
    }

    Box(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Midnight, Navy, Midnight))),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 48.dp).widthIn(max = 420.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("FACE RECOGNITION", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 22.sp, letterSpacing = 3.sp)
            Spacer(Modifier.height(6.dp))
            Text(
                msg,
                color = when (state) { 2 -> SuccessBlue; 3 -> ErrorRed; else -> IceBlue },
                fontSize = 14.sp, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(26.dp))

            HoloScanner(state = state, modifier = Modifier) {
                CameraFeed(
                    active = cameraOn,
                    captureTick = captureTick,
                    onCaptured = { handlePhoto(it) },
                    onFail = { fail(it) }
                )
            }

            Spacer(Modifier.height(22.dp))
            ScanIndicator(active = state == 1)
            Spacer(Modifier.height(22.dp))

            if (showPin) {
                OutlinedTextField(
                    pin, { if (it.length <= 6 && it.all { c -> c.isDigit() }) pin = it },
                    label = { Text("Enter PIN") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                OutlineButton("Unlock with PIN", Modifier.fillMaxWidth()) {
                    val wait = AppPin.lockoutRemainingMs(ctx)
                    when {
                        wait > 0 -> msg = "Too many wrong PINs. Try again in ${(wait + 999) / 1000}s."
                        pin.length < 4 -> msg = "Enter your PIN."
                        AppPin.check(ctx, pin) -> { AppPin.recordSuccess(ctx); succeed() }
                        else -> { AppPin.recordFailure(ctx); pin = ""; msg = "Wrong PIN." }
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlineButton("Back to face", Modifier.fillMaxWidth()) { showPin = false; cameraOn = false; state = 0 }
            } else {
                OutlineButton(if (setup) "Register my face" else "Scan face", Modifier.fillMaxWidth()) { startScan() }

                if (!setup && allowPin) {
                    Spacer(Modifier.height(10.dp))
                    OutlineButton("Use PIN", Modifier.fillMaxWidth()) { showPin = true; msg = "Enter your PIN" }
                }
            }
        }
    }
}

/**
 * Live front-camera preview (CameraX). When [captureTick] changes, one photo is taken into a
 * temporary file, decoded upright, and the file is deleted at once. Nothing is kept on the device.
 */
@Composable
private fun CameraFeed(active: Boolean, captureTick: Int, onCaptured: (Bitmap) -> Unit, onFail: (String) -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val imageCapture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build() }

    DisposableEffect(active) {
        if (!active) return@DisposableEffect onDispose { }
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            try {
                val provider = future.get()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                provider.unbindAll()
                provider.bindToLifecycle(owner, CameraSelector.DEFAULT_FRONT_CAMERA, preview, imageCapture)
            } catch (e: Exception) {
                onFail("Camera could not start. Allow the camera permission and try again.")
            }
        }, ContextCompat.getMainExecutor(ctx))
        onDispose {
            try { future.get().unbindAll() } catch (e: Exception) { }
        }
    }

    LaunchedEffect(captureTick) {
        if (captureTick == 0) return@LaunchedEffect
        val file = java.io.File(ctx.cacheDir, "face_${System.nanoTime()}.jpg")
        val opts = ImageCapture.OutputFileOptions.Builder(file).build()
        imageCapture.takePicture(opts, ContextCompat.getMainExecutor(ctx), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                val bmp = loadUpright(file)
                file.delete()
                if (bmp == null) onFail("Photo could not be read. Try again.") else onCaptured(bmp)
            }

            override fun onError(exception: ImageCaptureException) {
                file.delete()
                onFail("Capture failed. Try again.")
            }
        })
    }

    if (active) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize().clip(CircleShape).graphicsLayer { scaleX = -1f; alpha = 0.92f }
        )
    }
}

/** Decodes the photo and applies the EXIF rotation so the face is upright. */
private fun loadUpright(file: java.io.File): Bitmap? {
    val src = BitmapFactory.decodeFile(file.absolutePath) ?: return null
    val rot = ExifInterface(file.absolutePath).rotationDegrees
    if (rot == 0) return src
    val m = Matrix().apply { postRotate(rot.toFloat()) }
    return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
}

/** Holographic scanner: rotating ring, dashed inner ring, camera feed, face mesh, laser and particles. */
@Composable
private fun HoloScanner(state: Int, modifier: Modifier, camera: @Composable () -> Unit) {
    val spin by rememberInfiniteTransition(label = "spin").animateFloat(
        0f, 360f, infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "spin"
    )
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        0.85f, 1f, infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse"
    )
    val laser by rememberInfiniteTransition(label = "laser").animateFloat(
        -1f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Reverse), label = "laser"
    )
    val accent = when (state) { 2 -> SuccessBlue; 3 -> ErrorRed; else -> ElectricBlue }

    Box(modifier.size(270.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                Brush.radialGradient(listOf(accent.copy(alpha = 0.35f * pulse), Color.Transparent), center = center, radius = size.minDimension / 2f),
                radius = size.minDimension / 2f, center = center
            )
        }
        Box(
            Modifier.fillMaxSize().graphicsLayer { rotationZ = spin }
                .border(3.dp, Brush.sweepGradient(listOf(accent, Color.Transparent, accent, Color.Transparent, accent)), CircleShape)
        )
        Canvas(Modifier.size(236.dp).graphicsLayer { rotationZ = -spin * 0.6f }) {
            for (i in 0 until 24) {
                drawArc(
                    color = accent.copy(alpha = 0.7f),
                    startAngle = i * 15f, sweepAngle = 8f, useCenter = false,
                    topLeft = Offset.Zero, size = size,
                    style = Stroke(2f, cap = StrokeCap.Round)
                )
            }
        }
        Box(
            Modifier.size(196.dp).clip(CircleShape).background(Navy.copy(alpha = 0.6f)),
            contentAlignment = Alignment.Center
        ) {
            camera()
            Canvas(Modifier.fillMaxSize()) {
                val c = center
                val w = size.width
                for (k in 1..5) {
                    val rx = w * 0.08f * k
                    val ry = w * 0.11f * k
                    drawOval(
                        color = ElectricBlue.copy(alpha = 0.22f),
                        topLeft = Offset(c.x - rx, c.y - ry), size = Size(rx * 2f, ry * 2f),
                        style = Stroke(1f)
                    )
                }
                for (k in 0 until 16) {
                    val a = k * (2.0 * Math.PI / 16.0)
                    drawLine(
                        ElectricBlue.copy(alpha = 0.18f), c,
                        Offset(c.x + (cos(a) * w * 0.5f).toFloat(), c.y + (sin(a) * w * 0.6f).toFloat()),
                        strokeWidth = 1f
                    )
                }
                val pts = listOf(0.5f to 0.36f, 0.40f to 0.44f, 0.60f to 0.44f, 0.5f to 0.54f,
                    0.42f to 0.68f, 0.58f to 0.68f, 0.5f to 0.78f)
                pts.forEach { (x, y) ->
                    drawCircle(IceBlue.copy(alpha = 0.85f), radius = 2.6f, center = Offset(w * x, size.height * y))
                }
            }
            Box(
                Modifier.fillMaxWidth().height(3.dp).offset(y = (92 * laser).dp)
                    .background(Brush.horizontalGradient(listOf(Color.Transparent, accent, Color.Transparent)))
            )
        }
        Particles(Modifier.fillMaxSize())
    }
}

@Composable
private fun Particles(modifier: Modifier) {
    val t by rememberInfiniteTransition(label = "particles").animateFloat(
        0f, 1f, infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "particleT"
    )
    Canvas(modifier) {
        val c = center
        for (i in 0 until 26) {
            val dir = if (i % 2 == 0) 1f else -1f
            val a = i * 2.39996f + t * 6.2831f * dir * 0.3f
            val d = size.minDimension * (0.40f + 0.06f * ((i * 37) % 10) / 10f)
            drawCircle(
                ElectricBlue.copy(alpha = 0.25f + 0.5f * ((i * 13) % 10) / 10f),
                radius = 1.5f + (i % 3),
                center = Offset(c.x + (cos(a) * d).toFloat(), c.y + (sin(a) * d).toFloat())
            )
        }
    }
}

@Composable
private fun ScanIndicator(active: Boolean) {
    val phase by rememberInfiniteTransition(label = "dots").animateFloat(
        0f, 3f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "dotPhase"
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        for (i in 0 until 3) {
            val on = if (active) (phase.toInt() % 3) == i else false
            Box(
                Modifier.size(8.dp).clip(CircleShape)
                    .background(if (on) ElectricBlue else ElectricBlue.copy(alpha = 0.25f))
            )
        }
    }
}

@Composable
private fun OutlineButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val scale = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    Box(
        modifier.height(52.dp).graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(RoundedCornerShape(26.dp))
            .background(Color(0x14008CFF))
            .border(1.5.dp, ElectricBlue, RoundedCornerShape(26.dp))
            .pointerInput(text) {
                detectTapGestures(
                    onPress = {
                        scope.launch { scale.animateTo(0.95f, tween(70)) }
                        tryAwaitRelease()
                        scope.launch { scale.animateTo(1f, spring(dampingRatio = 0.5f)) }
                    },
                    onTap = { onClick() }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}
