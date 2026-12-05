package com.alic.ai.wake

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import com.alic.ai.MainActivity
import com.alic.ai.live.LiveSessionController.Phase
import kotlin.math.min

/**
 * Floating ALIC orb (the green glowing "A"). Small on purpose: only this area takes touches,
 * so the screen below stays usable. Tap opens the ALIC page. Long press closes the orb.
 */
class PopupView(ctx: Context, private val entranceAnimation: Boolean, private val onClose: () -> Unit) : View(ctx) {
    private val dm = ctx.resources.displayMetrics
    private var phase: Phase = Phase.LISTENING
    private var level = 0f
    private var t = 0f
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0xFF2BFF7A.toInt()
    }
    private val path = Path()

    private val tick = object : Runnable {
        override fun run() {
            t = (t + 0.012f) % 1f
            invalidate()
            postDelayed(this, 33)
        }
    }

    init {
        setOnClickListener {
            try {
                ctx.startActivity(
                    Intent(ctx, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            } catch (e: Exception) {
                // no activity to open: nothing else to do
            }
        }
        setOnLongClickListener { onClose(); true }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val s = (112 * dm.density).toInt()
        setMeasuredDimension(s, s)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(tick)
        post(tick)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    /** Called by the driver with the current state and microphone or speech level. */
    fun render(p: Phase, l: Float) {
        phase = p
        level = l.coerceIn(0f, 1f)
    }

    fun playEntrance() {
        if (!entranceAnimation) return
        alpha = 0f
        animate().alpha(1f).setDuration(250).start()
    }

    /** Stops the animation. Safe to call more than once. */
    fun release() {
        removeCallbacks(tick)
        animate().cancel()
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val boost = when (phase) {
            Phase.SPEAKING -> 1f + level * 0.15f
            Phase.THINKING -> 1f + 0.04f * kotlin.math.sin(t * 6.28f * 3f)
            Phase.LISTENING -> 1f + level * 0.10f
        }
        val r = min(width, height) / 2f * 0.5f * boost

        // soft green glow
        glow.shader = RadialGradient(cx, cy, r * 2f,
            intArrayOf(0x992BFF7A.toInt(), 0x002BFF7A), null, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r * 2f, glow)

        // dark glossy body
        body.shader = RadialGradient(cx - r * 0.25f, cy - r * 0.3f, r * 1.4f,
            intArrayOf(0xFF0E3B22.toInt(), 0xFF020A06.toInt()), null, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, body)

        // rotating green arcs
        line.strokeWidth = r * 0.07f
        for (k in 0 until 3) {
            val rr = r * (1.18f + 0.13f * k)
            line.alpha = 220 - k * 55
            val dir = if (k % 2 == 0) 1f else -1f
            val start = t * 360f * dir * (1f + k * 0.3f) + k * 70f
            c.drawArc(cx - rr, cy - rr, cx + rr, cy + rr, start, 110f, false, line)
        }

        // the "A"
        line.alpha = 255
        line.strokeWidth = r * 0.17f
        path.reset()
        path.moveTo(cx - r * 0.55f, cy + r * 0.5f)
        path.lineTo(cx, cy - r * 0.55f)
        path.lineTo(cx + r * 0.55f, cy + r * 0.5f)
        path.moveTo(cx - r * 0.27f, cy + r * 0.14f)
        path.lineTo(cx + r * 0.27f, cy + r * 0.14f)
        c.drawPath(path, line)
    }
}
