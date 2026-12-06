package com.alic.ai.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.flow.MutableStateFlow

/** Fires when the app should lock again (after returning from the background). */
object AppLockBus {
    val relock = MutableStateFlow(0)
}

/**
 * App PIN vault.
 * - PIN is never stored in plain text: PBKDF2-HMAC-SHA256 (120k iterations, random 16-byte salt).
 * - The derived verifier is encrypted with an AES-256-GCM key kept in the Android Keystore.
 * - Wrong PINs are throttled; repeated failures lock the keypad for a growing time.
 */
object AppPin {
    private const val PREF = "app_lock"
    private const val KEY_ALIAS = "alic_pin_wrap_v2"
    private const val ITERATIONS = 120_000
    private const val RELOCK_AFTER_MS = 30_000L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** Lock methods chosen in Settings: "pin", "fp" (fingerprint), "face". PIN is on by default. */
    fun isOn(ctx: Context, key: String): Boolean = prefs(ctx).getBoolean("m_$key", key == "pin")

    fun setOn(ctx: Context, key: String, on: Boolean) {
        prefs(ctx).edit().putBoolean("m_$key", on).apply()
    }

    fun hasPin(ctx: Context): Boolean = prefs(ctx).contains("verifier") || prefs(ctx).contains("hash")

    fun setPin(ctx: Context, pin: String) {
        if (pin.length < 4) return
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val wrapped = wrap(pbkdf2(pin, salt))
        prefs(ctx).edit()
            .putString("salt", hex(salt))
            .putString("verifier", hex(wrapped))
            .remove("hash")
            .apply()
        resetAttempts(ctx)
    }

    fun check(ctx: Context, pin: String): Boolean {
        if (pin.isEmpty()) return false
        val p = prefs(ctx)
        val salt = unhex(p.getString("salt", null) ?: return false)
        if (salt.isEmpty()) return false
        val verifier = p.getString("verifier", null)
        if (verifier != null) {
            val expected = unwrap(unhex(verifier)) ?: return false
            val got = pbkdf2(pin, salt)
            return got.isNotEmpty() && MessageDigest.isEqual(expected, got)
        }
        // Older installs stored a plain SHA-256. Verify once, then upgrade to the new format.
        val old = p.getString("hash", null) ?: return false
        val md = MessageDigest.getInstance("SHA-256")
        md.update(salt)
        val ok = hex(md.digest(pin.toByteArray(Charsets.UTF_8))) == old
        if (ok) setPin(ctx, pin)
        return ok
    }

    // ---- throttling ----
    fun recordFailure(ctx: Context) {
        val p = prefs(ctx)
        val n = p.getInt("fails", 0) + 1
        val lockUntil = if (n >= 5) System.currentTimeMillis() + minOf(15 * 60_000L, 30_000L * (1L shl minOf(n - 5, 10))) else 0L
        p.edit().putInt("fails", n).putLong("lockUntil", lockUntil).apply()
    }

    fun lockoutRemainingMs(ctx: Context): Long =
        maxOf(0L, prefs(ctx).getLong("lockUntil", 0L) - System.currentTimeMillis())

    fun recordSuccess(ctx: Context) {
        prefs(ctx).edit()
            .putInt("fails", 0).putLong("lockUntil", 0L)
            .putLong("lastUnlock", System.currentTimeMillis())
            .apply()
    }

    fun lastUnlockMs(ctx: Context): Long = prefs(ctx).getLong("lastUnlock", 0L)

    private fun resetAttempts(ctx: Context) {
        prefs(ctx).edit().putInt("fails", 0).putLong("lockUntil", 0L).apply()
    }

    // ---- relock after background ----
    fun markBackground(ctx: Context) {
        prefs(ctx).edit().putLong("stopAt", System.currentTimeMillis()).apply()
    }

    fun shouldRelock(ctx: Context): Boolean {
        val stoppedAt = prefs(ctx).getLong("stopAt", 0L)
        return hasPin(ctx) && stoppedAt > 0 && System.currentTimeMillis() - stoppedAt > RELOCK_AFTER_MS
    }

    // ---- crypto helpers ----
    /** Empty result means the key could not be derived (bad input); callers treat it as a failed check. */
    private fun pbkdf2(pin: String, salt: ByteArray): ByteArray = try {
        val spec = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, 256)
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    } catch (e: Exception) {
        ByteArray(0)
    }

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
        val iv = blob.copyOfRange(0, 12)
        val body = blob.copyOfRange(12, blob.size)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, iv))
        c.doFinal(body)
    } catch (e: Exception) {
        null   // Keystore key lost (for example after a restore): the PIN must be set again
    }

    private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }
    private fun unhex(s: String): ByteArray = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
