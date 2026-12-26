package com.aalysy.pocketcat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** Images du monde, chargées à la demande (préparées par tools/cut_dragon.py). */
class DragonArt(private val context: Context) {
    private val cache = HashMap<String, Bitmap>()

    fun get(name: String): Bitmap = cache.getOrPut(name) { load(name, Bitmap.Config.ARGB_8888) }

    /** Grands décors : gardés en mémoire graphique, pas en double. */
    fun scenery(name: String): Bitmap = cache.getOrPut(name) { load(name, Bitmap.Config.HARDWARE) }

    private fun load(name: String, config: Bitmap.Config): Bitmap =
        context.assets.open("dragon/$name.webp").use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPreferredConfig = config })!!
        }
}

/**
 * Le volcan et son dragon. Tout est exprimé dans un écran de 1080 x 2400, puis mis à l'échelle.
 * Ne connaît ni la voix ni l'IA : World lui dit quoi jouer.
 */
class DragonScene(context: Context) {

    enum class Act {
        IDLE, WALK, YAWN, STRETCH, NAP,                    // sa vie
        POKED, HAPPY, WORRIED, SAD, FLAME,                 // réactions
        LISTEN, THINK, SALUTE, LEAVE, AWAY, BACK,          // travail
    }

    val art = DragonArt(context)
    var hold = false
    var battery = 100
    var charging = false

    var act = Act.IDLE
        private set
    private var t0 = 0L
    private var now = 0L
    private var nextIdle = 0L
    private var idleSince = 0L
    private var lastCare = 0L                            // dernière attention reçue : il ne s'endort pas au nez des gens
    private var x = 390f
    private var walkFrom = 390f
    private var walkTo = 390f
    private var found = false
    private var speech = ""
    private var speechUntil = 0L

    // réglages : hauteur et taille
    private var ground = GROUND
    private var size = 1f

    fun adjust(height: Int, percent: Int) { ground = GROUND + height; size = percent / 100f; place() }

    // repère écran
    private var s = 1f
    private var dx = 0f
    private var dy = 0f
    var headX = 0f
        private set
    var headY = 0f
        private set

    private val img = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val plus = Paint(Paint.FILTER_BITMAP_FLAG).apply { blendMode = BlendMode.PLUS }
    private val shape = Paint(Paint.ANTI_ALIAS_FLAG)
    private val firelight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        blendMode = BlendMode.PLUS
        shader = RadialGradient(0f, 0f, 300f, intArrayOf(Color.rgb(95, 46, 12), Color.rgb(34, 16, 4), Color.BLACK),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
    }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(45, 40, 70); textSize = 40f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
    }
    private val dst = RectF()
    private val stars = Random(5).let { r -> List(46) { Triple(r.nextFloat() * W, r.nextFloat() * 1300f, r.nextFloat()) } }

    private val tired get() = battery <= 15 && !charging
    val sleeping get() = act == Act.NAP

    fun resize(w: Int, h: Int) {
        s = max(w / W, h / H)
        dx = (w - W * s) / 2f
        dy = h - H * s                                    // calé en bas : le sol reste au-dessus de la barre d'applis
        place()
    }

    // ------------------------------------------------------------ jeu

    fun play(a: Act) {
        now = System.currentTimeMillis()
        if (act == Act.WALK) x = walkX()
        if (a == Act.THINK) { walkFrom = x; walkTo = x }
        act = a; t0 = now
        if (a >= Act.POKED) lastCare = now
        if (a != Act.IDLE) speechUntil = 0L
        place()
    }

    fun back(ok: Boolean) { found = ok; x = LAND_X; play(Act.BACK) }

    fun idle() {
        play(Act.IDLE)
        idleSince = now
        nextIdle = now + Random.nextLong(3500, 8000)
    }

    /** Touché au doigt. Ignoré pendant qu'il travaille. */
    fun poke() { if (act < Act.LISTEN) play(Act.POKED) }

    fun say(text: String) { speech = text; speechUntil = System.currentTimeMillis() + 3500 }

    fun hit(px: Float, py: Float): Boolean {
        val ux = (px - dx) / s
        val uy = (py - dy) / s
        return act != Act.AWAY && abs(ux - bodyX()) < 170f * size && uy > ground - 310f * size && uy < ground + 40f
    }

    private fun walkX(): Float {
        val d = abs(walkTo - walkFrom) / SPEED * 1000f
        return if (d < 1f) walkTo else walkFrom + (walkTo - walkFrom) * min(1f, (now - t0) / d)
    }

    private fun bodyX() = if (act == Act.WALK) walkX() else x

    private fun update() {
        val el = now - t0
        when (act) {
            Act.IDLE -> when {
                hold -> { nextIdle = now + 3000; lastCare = now }
                tired && now - idleSince > 8_000 && now - lastCare > 25_000 -> play(Act.NAP)
                nightAmount() == 1f && now - lastCare > 60_000 && now - idleSince > 45_000 -> play(Act.NAP)
                now > nextIdle -> {
                    val since = idleSince
                    val r = Random.nextFloat()
                    if (r < 0.6f) {
                        walkFrom = x
                        do walkTo = MIN_X + Random.nextFloat() * (MAX_X - MIN_X) while (abs(walkTo - x) < 110f)
                        play(Act.WALK)
                    } else play(if (r < 0.8f) Act.YAWN else Act.STRETCH)
                    idleSince = since
                }
            }
            Act.WALK -> { val n = walkX(); if (n == walkTo || hold) { x = n; rest() } }
            Act.YAWN -> if (el > 1300) rest()
            Act.STRETCH -> if (el > 1400) rest()
            Act.NAP -> if (!tired && nightAmount() < 1f) idle()
            Act.POKED -> if (el > 1900) idle()
            Act.HAPPY -> if (el > 1800) idle()
            Act.WORRIED, Act.SAD -> if (el > 4500) idle()
            Act.FLAME -> if (el > 5200) idle()
            Act.LISTEN -> if (el > 40_000) idle()          // filet de sécurité si personne ne répond
            Act.THINK -> if (el > 100_000) idle()
            Act.SALUTE, Act.LEAVE, Act.AWAY, Act.BACK -> Unit      // menés par CatService
        }
    }

    /** Fin d'un petit geste, sans remettre à zéro le compteur d'ennui. */
    private fun rest() { val since = idleSince; idle(); idleSince = since }

    private fun place() {
        headX = dx + bodyX() * s
        headY = dy + (ground - (if (act == Act.NAP) 215f else 300f) * size) * s
    }

    // ------------------------------------------------------------ dessin

    fun draw(c: Canvas) {
        now = System.currentTimeMillis()
        update()
        place()
        val time = now % 3_600_000L / 1000f
        val night = nightAmount()
        c.save()
        c.translate(dx, dy)
        c.scale(s, s)

        dst.set(0f, 0f, W, H)
        img.alpha = 255
        if (night < 1f) c.drawBitmap(art.scenery("dusk"), null, dst, img)
        if (night > 0f) { img.alpha = (night * 255).toInt(); c.drawBitmap(art.scenery("night"), null, dst, img); img.alpha = 255 }
        plus.alpha = ((0.35f + 0.3f * sin(time * 2.1f) + 0.15f * sin(time * 5.3f)).coerceIn(0f, 1f) * 255).toInt()
        c.drawBitmap(art.scenery("glow"), null, dst, plus)
        if (night > 0f) sky(c, time, night)

        if (act == Act.AWAY) {                              // il explore : une lueur au cratère
            shape.color = Color.argb((140 + 110 * sin(time * 4f)).toInt(), 255, 214, 120)
            c.drawCircle(CRATER_X, CRATER_Y - 26f, 7f + 3f * sin(time * 4f), shape)
        }
        // il s'envole vers le volcan : derrière le feu
        if (act == Act.LEAVE) dragon(c, time)
        fire(c, time)
        if (act != Act.LEAVE && act != Act.AWAY) dragon(c, time)
        if (now < speechUntil) bubble(c)
        c.restore()
    }

    private fun sky(c: Canvas, time: Float, night: Float) {
        for ((sx, sy, p) in stars) {
            val v = sin(time * 1.8f + p * 9f)
            if (v < 0.3f) continue
            shape.color = Color.argb((v * night * 235).toInt(), 255, 250, 232)
            c.drawCircle(sx, sy, 1.4f + p * 2f, shape)
        }
        val q = (time % 23f) / 0.6f                          // une étoile filante de temps en temps
        if (q < 1f && night == 1f) {
            shape.color = Color.argb(230, 255, 250, 225); shape.strokeWidth = 4f
            val px = 120f + q * 620f
            val py = 1500f + q * 60f
            c.drawLine(px - 90f, py - 9f, px, py, shape)
        }
    }

    private fun fire(c: Canvas, time: Float) {
        val out = !charging && (battery <= 8 || (tired && act == Act.NAP && now - t0 > 3500))
        val name = when {
            out -> "embers"
            tired -> "fire_low"
            else -> if ((time / 0.16f).toInt() % 2 == 0) "fire_0" else "fire_1"
        }
        val r = (if (out) 0.35f else if (tired) 0.6f else 1f) * (1f + 0.04f * sin(time * 17f))
        c.save()
        c.translate(FIRE_X, ground)
        c.scale(r * size, r * 0.3f * size)
        c.drawCircle(0f, 0f, 300f, firelight)
        c.restore()
        sprite(c, name, FIRE_X, ground + 18f * size, size)
    }

    private fun dragon(c: Canvas, time: Float) {
        val el = now - t0
        var name = "sit"
        var px = bodyX()
        var py = ground
        var scale = 1f
        var flip = false
        var grounded = true
        val blink = (now % 3300) < 140
        when (act) {
            Act.IDLE -> name = if (blink) "blink" else "sit"
            Act.WALK -> { name = "walk_${(el / 170) % 4}"; flip = walkTo < walkFrom; py -= abs(sin(el / 170f * PI / 2)).toFloat() * 5f }
            Act.YAWN -> name = "yawn"
            Act.STRETCH -> name = "stretch"
            Act.NAP -> name = when {
                el < 1100 -> "yawn"
                el < 2300 -> "lie"
                (el / 900) % 2 == 0L -> "sleep_0"
                else -> "sleep_1"
            }
            Act.POKED -> if (el < 420) { name = "surprised"; py -= 30f * sin(el / 420f * PI).toFloat() } else {
                name = "happy"; py -= abs(sin(el / 145f)) * 44f
            }
            Act.HAPPY -> { name = "happy"; py -= abs(sin(el / 145f)) * 44f }
            Act.WORRIED -> { name = "worried"; px += 2f * sin(el / 22f) }
            Act.SAD -> name = "sad"
            Act.FLAME -> name = when {
                el < 700 -> "growl"
                el < 1300 -> "puff"
                el < 2300 -> "flame"
                el < 2700 -> "puff"
                el < 3700 -> "flame"
                else -> "proud"
            }.also { if (it == "flame") px += 3f * sin(el / 18f) }
            Act.LISTEN -> name = "ear"
            Act.THINK -> {                                  // il fait les cent pas
                val p = (el % 2800) / 2800f
                flip = p >= 0.5f
                px += (if (p < 0.5f) p * 2f else 2f - p * 2f) * 150f
                name = "walk_${(el / 150) % 4}"
            }
            Act.SALUTE -> name = if (el < 2300) "salute" else "crouch"
            Act.LEAVE -> when {
                el < 350 -> name = "crouch"
                el < 750 -> { name = "leap"; py -= 210f * ease((el - 350) / 400f); grounded = false }
                else -> {
                    val u = ease(min(1f, (el - 750) / 1450f))
                    name = "away"; grounded = false
                    scale = 1f - 0.9f * u
                    px += (CRATER_X - px) * u
                    py = ground - 210f + (CRATER_Y - (ground - 210f)) * u - 120f * sin(u * PI).toFloat() + 9f * sin(el / 60f)
                }
            }
            Act.BACK -> when {
                el < 1150 -> {
                    val u = ease(el / 1150f)
                    name = FLAP[((el / 95) % 4).toInt()]; grounded = false
                    px = -210f + (LAND_X + 210f) * u
                    py = ground - 420f * (1f - u) - 30f
                }
                el < 1500 -> name = "land"
                !found -> name = "sad"
                el < 2700 -> { name = "scroll"; py -= abs(sin(el / 145f)) * 26f }
                else -> name = "give"
            }
            Act.AWAY -> return
        }
        if (grounded) {
            shape.color = Color.argb(80, 0, 0, 0)
            dst.set(px - 135f * size, ground - 22f * size, px + 135f * size, ground + 14f * size)
            c.drawOval(dst, shape)
        }
        val low = name.startsWith("sleep") || name == "lie"
        val breath = if (act == Act.WALK || act == Act.THINK || !grounded) 1f else 1f + 0.012f * sin(time * if (low) 1.7f else 2.6f)
        sprite(c, name, px, py + if (low) 12f * size else 0f, scale * size, flip, breath)
    }

    private fun sprite(c: Canvas, name: String, cx: Float, bottom: Float, scale: Float = 1f, flip: Boolean = false, stretch: Float = 1f) {
        val b = art.get(name)
        val w = b.width * scale
        val h = b.height * scale * stretch
        dst.set(cx - w / 2, bottom - h, cx + w / 2, bottom)
        if (!flip) { c.drawBitmap(b, null, dst, img); return }
        c.save(); c.scale(-1f, 1f, cx, 0f); c.drawBitmap(b, null, dst, img); c.restore()
    }

    private fun bubble(c: Canvas) {
        val w = ink.measureText(speech) + 70f
        val cx = bodyX().coerceIn(w / 2 + 20f, W - w / 2 - 20f)
        val y = ground - 300f * size - 90f
        shape.color = Color.WHITE
        dst.set(cx - w / 2, y, cx + w / 2, y + 78f)
        c.drawRoundRect(dst, 39f, 39f, shape)
        c.drawText(speech, cx, y + 53f, ink)
    }

    /** 0 = crépuscule, 1 = nuit. Passage progressif matin et soir. */
    private fun nightAmount(): Float {
        val cal = Calendar.getInstance()
        val h = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60f
        return when {
            h < 6f || h >= 21f -> 1f
            h < 8f -> 1f - (h - 6f) / 2f
            h >= 19f -> (h - 19f) / 2f
            else -> 0f
        }
    }

    private fun ease(u: Float) = u * u * (3f - 2f * u)

    private companion object {
        const val W = 1080f
        const val H = 2400f
        const val GROUND = 1897f                             // au-dessus de la barre « Recherche » de Xiaomi
        const val FIRE_X = 800f
        const val CRATER_X = 755f
        const val CRATER_Y = 1384f
        const val LAND_X = 390f
        const val MIN_X = 190f
        const val MAX_X = 560f
        const val SPEED = 110f                              // unités par seconde
        val FLAP = arrayOf("fly_0", "fly_1", "fly_2", "fly_1")
    }
}
