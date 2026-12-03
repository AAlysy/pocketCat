package com.aalysy.pocketcat

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.view.View

/**
 * Dessine le chat. La fenêtre est plus grande que les frames pour qu'il puisse pencher
 * et pour accueillir les grandes poses (accroché au mur, suspendu, bond).
 *
 * Ancrage selon la frame :
 *  - FLOOR   : pattes en bas de la vue (centré)
 *  - WALL    : collé au bord DROIT de la vue (miroir = mur de gauche)
 *  - CEILING : pattes en haut de la vue (centré)
 */
@SuppressLint("ViewConstructor")
class CatView(context: Context, var sprites: Sprites, spriteWidthPx: Int) : View(context) {

    /** pixels écran par pixel de sprite */
    val k = spriteWidthPx / Sprites.W.toFloat()
    val viewWidth = (maxOf(Sprites.W * 1.35f, sprites.maxW + 30f) * k).toInt()
    val viewHeight = (maxOf(Sprites.H * 1.2f, sprites.maxH + 30f) * k).toInt()
    private val pad = 9f * k

    var frame = "sit"
    var facingRight = true
    var tiltDeg = 0f          // vacillement / balancier
    var squash = 1f           // écrasement à l'atterrissage (scaleY, sol uniquement)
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
        val bw = f.body.width * k
        val bh = f.body.height * k
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f

        canvas.save()
        // miroir autour du centre : un sprite ancré à droite se retrouve ancré à gauche
        if (!facingRight) canvas.scale(-1f, 1f, cx, h / 2f)

        when (Sprites.anchorOf(frame)) {
            Sprites.Anchor.FLOOR -> {
                val feetY = h - pad
                val sw = 200f * k * 0.5f * (2f - squash).coerceIn(0.8f, 1.3f)
                shadow.set(cx - sw / 2, feetY - 6f, cx + sw / 2, feetY + 6f)
                canvas.drawOval(shadow, shadowPaint)
                // le miroir a déjà inversé l'axe : on garde le signe du vacillement à l'écran
                canvas.rotate(if (facingRight) tiltDeg else -tiltDeg, cx, feetY)
                canvas.scale(1f, squash, cx, feetY)
                dst.set(cx - bw / 2, h - bh, cx + bw / 2, h)
            }
            Sprites.Anchor.WALL -> {
                canvas.rotate((if (facingRight) tiltDeg else -tiltDeg) * 0.25f, w, h / 2f)
                dst.set(w - bw, (h - bh) / 2f, w, (h + bh) / 2f)
            }
            Sprites.Anchor.CEILING -> {
                // balancier autour des pattes accrochées
                canvas.rotate(if (facingRight) tiltDeg else -tiltDeg, cx, pad)
                dst.set(cx - bw / 2, 0f, cx + bw / 2, bh)
            }
        }
        draw(canvas, f.body, f.collar)
        canvas.restore()
    }

    private fun draw(canvas: Canvas, body: Bitmap, collar: Bitmap?) {
        canvas.drawBitmap(body, null, dst, bodyPaint)
        if (collar != null) {
            if (lastCollarColor != collarColor) {
                collarPaint.colorFilter = PorterDuffColorFilter(collarColor, PorterDuff.Mode.SRC_IN)
                lastCollarColor = collarColor
            }
            canvas.drawBitmap(collar, null, dst, collarPaint)
        }
    }

    companion object {
        val MOOD_CALM = Color.parseColor("#D946EF")     // magenta, comme le collier d'origine
        val MOOD_HAPPY = Color.parseColor("#22C55E")
        val MOOD_WORRIED = Color.parseColor("#F59E0B")
        val MOOD_PANIC = Color.parseColor("#EF4444")
        val MOOD_THINKING = Color.parseColor("#3B82F6")
    }
}

/** La souris du jeu : une petite vue déplaçable au doigt. */
@SuppressLint("ViewConstructor")
class MouseView(context: Context, private val sprites: MouseSprites, private val k: Float) : View(context) {
    val viewWidth = ((sprites.maxW + 20) * k).toInt()
    val viewHeight = ((sprites.maxH + 20) * k).toInt()
    var frame = "look"
    var facingRight = true
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dst = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(viewWidth, viewHeight)
    }

    override fun onDraw(canvas: Canvas) {
        val b = sprites.get(frame)
        val bw = b.width * k
        val bh = b.height * k
        val cx = width / 2f
        canvas.save()
        if (!facingRight) canvas.scale(-1f, 1f, cx, height / 2f)
        dst.set(cx - bw / 2, height - bh, cx + bw / 2, height.toFloat())
        canvas.drawBitmap(b, null, dst, paint)
        canvas.restore()
    }
}
