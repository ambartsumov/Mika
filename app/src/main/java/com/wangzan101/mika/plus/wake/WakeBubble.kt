package com.wangzan101.mika.plus.wake

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import com.wangzan101.mika.voicecall.VoiceCallTurn

/**
 * Маленький круглый индикатор у правого края экрана, пока идёт разговор по «Эй, Мика»: дышит, когда Mika
 * слушает, крутит дугу, когда думает, пульсирует, когда говорит. Нажатие — закончить разговор.
 * Окно поверх других приложений (разрешение «поверх других окон» выдаёт full-access.sh); без него кружка нет,
 * разговор идёт и так.
 */
internal class WakeBubble(private val context: Context, private val onTap: () -> Unit) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val view = Dot(context)
    private var shown = false

    fun show() {
        if (shown) return
        val size = (56 * context.resources.displayMetrics.density).toInt()
        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            x = (12 * context.resources.displayMetrics.density).toInt()
        }
        view.setOnClickListener { onTap() }
        runCatching { wm.addView(view, lp) }.onSuccess { shown = true; view.start() }
    }

    fun turn(turn: VoiceCallTurn) = view.post { view.turn = turn; view.invalidate() }

    fun hide() {
        if (!shown) return
        shown = false
        view.stop()
        runCatching { wm.removeView(view) }
    }

    private class Dot(context: Context) : View(context) {
        var turn = VoiceCallTurn.Listening
        private var phase = 0f
        private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1_400
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { phase = it.animatedValue as Float; invalidate() }
        }
        private val core = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1E88FF") }
        private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1E88FF") }
        private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        fun start() = anim.start()
        fun stop() = anim.cancel()

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(cx, cy)
            val wave = if (phase < 0.5f) phase * 2 else (1 - phase) * 2
            when (turn) {
                VoiceCallTurn.Listening -> {
                    halo.alpha = (90 * (1 - wave)).toInt()
                    canvas.drawCircle(cx, cy, r * (0.62f + 0.38f * wave), halo)
                    canvas.drawCircle(cx, cy, r * 0.55f, core)
                }
                VoiceCallTurn.Thinking -> {
                    canvas.drawCircle(cx, cy, r * 0.62f, core)
                    arc.strokeWidth = r * 0.12f
                    val box = r * 0.38f
                    canvas.drawArc(cx - box, cy - box, cx + box, cy + box, phase * 360f, 100f, false, arc)
                }
                VoiceCallTurn.Speaking -> {
                    halo.alpha = 70
                    canvas.drawCircle(cx, cy, r * (0.7f + 0.25f * wave), halo)
                    canvas.drawCircle(cx, cy, r * (0.55f + 0.08f * wave), core)
                }
            }
        }
    }
}
