package com.alic.ai.face

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import kotlinx.coroutines.tasks.await
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Face lock without any extra model file. Uses ML Kit face landmarks: the distances between 10 facial points,
 * divided by the eye distance, form the face's "shape". The first scan becomes the owner.
 * Limits: this is NOT a secure biometric. Similar faces, photos and different lighting can fool it.
 */
object FaceLock {
    private const val PREF = "face_lock"
    private const val THRESHOLD = 0.08f
    private val points = listOf(
        FaceLandmark.LEFT_EYE, FaceLandmark.RIGHT_EYE, FaceLandmark.NOSE_BASE,
        FaceLandmark.MOUTH_LEFT, FaceLandmark.MOUTH_RIGHT, FaceLandmark.MOUTH_BOTTOM,
        FaceLandmark.LEFT_EAR, FaceLandmark.RIGHT_EAR, FaceLandmark.LEFT_CHEEK, FaceLandmark.RIGHT_CHEEK
    )

    private val detector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .build()
        )
    }

    fun hasOwner(ctx: Context): Boolean = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).contains("owner")

    fun saveOwner(ctx: Context, v: FloatArray) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("owner", v.joinToString(",")).apply()
    }

    fun owner(ctx: Context): FloatArray? {
        val raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("owner", null) ?: return null
        return raw.split(",").map { it.toFloat() }.toFloatArray()
    }

    /** Features of the largest front-facing face, or null if none is clear. */
    suspend fun featuresOf(bmp: Bitmap): FloatArray? {
        val faces = detector.process(InputImage.fromBitmap(bmp, 0)).await()
        val face = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() } ?: return null
        if (abs(face.headEulerAngleY) > 20f || abs(face.headEulerAngleZ) > 20f) return null
        return features(face)
    }

    private fun features(face: Face): FloatArray? {
        val pts = points.map { face.getLandmark(it)?.position ?: return null }
        val eye = dist(pts[0], pts[1])
        if (eye < 1f) return null
        val out = ArrayList<Float>()
        for (i in pts.indices) for (j in i + 1 until pts.size) out.add(dist(pts[i], pts[j]) / eye)
        return out.toFloatArray()
    }

    private fun dist(a: PointF, b: PointF): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return sqrt(dx * dx + dy * dy)
    }

    /** True when the scanned face is close enough to the saved owner face. */
    fun matches(ctx: Context, f: FloatArray): Boolean {
        val o = owner(ctx) ?: return false
        if (o.size != f.size) return false
        var s = 0f
        for (i in o.indices) s += abs(o[i] - f[i])
        return s / o.size < THRESHOLD
    }
}
