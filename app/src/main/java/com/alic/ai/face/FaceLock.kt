package com.alic.ai.face

import android.content.Context
import android.graphics.Bitmap
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.tasks.await
import kotlin.math.sqrt
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Owner face recognition. ML Kit only finds and crops the face. The MobileFaceNet embedding decides identity.
 * The owner template is encrypted on the device with an Android Keystore key. No photo or template is uploaded.
 */
object FaceLock {
    /** True while the owner replaces the face: the old template stays until the new one is saved. */
    @Volatile var changing = false

    private const val PREF = "face_owner"
    private const val KEY_ALIAS = "alic_owner_face_key_v1"
    /** Cosine similarity needed to accept. Must be tuned on real phones (false accept / false reject tests). */
    /** Used only for owners registered before per-owner calibration. Strict on purpose. */
    private const val DEFAULT_THRESHOLD = 0.75f

    private val detector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .build()
        )
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun hasOwner(ctx: Context): Boolean = prefs(ctx).contains("template")

    /**
     * Registers the owner from several captures: the template is the normalized mean of the samples,
     * and the threshold is set from how similar the owner's own captures are (never below 0.70).
     */
    fun enroll(ctx: Context, samples: List<FloatArray>) {
        val dim = samples[0].size
        val mean = FloatArray(dim)
        for (s in samples) for (i in 0 until dim) mean[i] += s[i]
        var norm = 0f
        for (x in mean) norm += x * x
        norm = sqrt(norm).coerceAtLeast(1e-6f)
        val template = FloatArray(dim) { mean[it] / norm }
        var minSim = 1f
        for (i in samples.indices) for (j in i + 1 until samples.size) {
            var d = 0f
            for (k in 0 until dim) d += samples[i][k] * samples[j][k]
            if (d < minSim) minSim = d
        }
        val threshold = (minSim - 0.08f).coerceIn(0.70f, 0.90f)
        saveOwner(ctx, template)
        prefs(ctx).edit().putFloat("threshold", threshold).apply()
    }

    fun saveOwner(ctx: Context, v: FloatArray) {
        val bytes = ByteBuffer.allocate(v.size * 4).also { b -> v.forEach { b.putFloat(it) } }.array()
        prefs(ctx).edit().putString("template", hex(wrap(bytes))).apply()
    }

    fun owner(ctx: Context): FloatArray? {
        val raw = prefs(ctx).getString("template", null) ?: return null
        val bytes = unwrap(unhex(raw)) ?: return null
        if (bytes.size != FaceEmbedder.DIM * 4) return null
        val b = ByteBuffer.wrap(bytes)
        return FloatArray(FaceEmbedder.DIM) { b.getFloat() }
    }

    /** Finds the largest face, crops it with a margin, and returns its embedding. Null if no usable face. */
    suspend fun featuresOf(ctx: Context, bmp: Bitmap): FloatArray? {
        val faces = detector.process(InputImage.fromBitmap(bmp, 0)).await()
        val face = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() } ?: return null
        val r = face.boundingBox
        val pad = (r.width() * 0.3f).toInt()
        val left = (r.left - pad).coerceAtLeast(0)
        val top = (r.top - pad).coerceAtLeast(0)
        val right = (r.right + pad).coerceAtMost(bmp.width)
        val bottom = (r.bottom + pad).coerceAtMost(bmp.height)
        if (right <= left || bottom <= top) return null
        val crop = Bitmap.createBitmap(bmp, left, top, right - left, bottom - top)
        return FaceEmbedder.embed(ctx, crop)
    }

    /** Compares the live embedding with the owner template. Embeddings are normalized, so the dot product is cosine similarity. */
    fun matches(ctx: Context, f: FloatArray): Boolean {
        val o = owner(ctx) ?: return false
        if (o.size != f.size) return false
        var dot = 0f
        for (i in o.indices) dot += o[i] * f[i]
        val threshold = prefs(ctx).getFloat("threshold", DEFAULT_THRESHOLD)
        return dot >= threshold
    }

    // ---- Keystore encryption ----
    private fun wrapKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun wrap(data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, wrapKey())
        return c.iv + c.doFinal(data)
    }

    private fun unwrap(blob: ByteArray): ByteArray? = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, blob.copyOfRange(0, 12)))
        c.doFinal(blob.copyOfRange(12, blob.size))
    } catch (e: Exception) {
        null
    }

    private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }
    private fun unhex(s: String): ByteArray = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
