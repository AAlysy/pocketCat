package com.aalysy.pocketcat

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.view.View

/**
 * Dessine le chat. La fenêtre est un peu plus grande que le sprite pour qu'il
 * puisse pencher (vaciller) sans être coupé. Pivot = milieu des pattes.
 */
@SuppressLint("ViewConstructor")
class CatView(context: Context, var sprites: Sprites, private val spriteWidthPx: Int) : View(context) {

    val spriteHeightPx = spriteWidthPx * Sprites.H / Sprites.W
    val viewWidth = (spriteWidthPx * 1.35f).toInt()
    val viewHeight = (spriteHeightPx * 1.2f).toInt()

    var frame = "sit"
    var facingRight = true
    var tiltDeg = 0f          // vacillement
    var squash = 1f           // écrasement à l'atterrissage (scaleY)
    var collarColor = MOOD_CALM

    private val bodyPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val collarPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(45, 0, 0, 0) }
    private val dst = RectF()
    private val shadow = RectF()
    private var lastCollarColor = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(viewWidth, viewHeight)
    }

    override fun onDraw(canvas: Canvas) {
        val f = sprites.get(frame)
        val cx = width / 2f
        val feetY = height - spriteHeightPx * 0.06f

        // ombre au sol (ne penche pas)
        val sw = spriteWidthPx * 0.5f * (2f - squash).coerceIn(0.8f, 1.3f)
        shadow.set(cx - sw / 2, feetY - 6f, cx + sw / 2, feetY + 6f)
        canvas.drawOval(shadow, shadowPaint)

        canvas.save()
        canvas.rotate(tiltDeg, cx, feetY)
        canvas.scale(if (facingRight) 1f else -1f, squash, cx, feetY)
        dst.set(cx - spriteWidthPx / 2f, feetY - spriteHeightPx * 0.94f, cx + spriteWidthPx / 2f, feetY + spriteHeightPx * 0.06f)
        canvas.drawBitmap(f.body, null, dst, bodyPaint)
        f.collar?.let {
            if (lastCollarColor != collarColor) {
                collarPaint.colorFilter = PorterDuffColorFilter(collarColor, PorterDuff.Mode.SRC_IN)
                lastCollarColor = collarColor
            }
            canvas.drawBitmap(it, null, dst, collarPaint)
        }
        canvas.restore()
    }

    companion object {
        val MOOD_CALM = Color.parseColor("#D946EF")     // magenta, comme le collier d'origine
        val MOOD_HAPPY = Color.parseColor("#22C55E")
        val MOOD_WORRIED = Color.parseColor("#F59E0B")
        val MOOD_PANIC = Color.parseColor("#EF4444")
        val MOOD_THINKING = Color.parseColor("#3B82F6")
    }
}
