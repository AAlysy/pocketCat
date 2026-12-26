package com.aalysy.pocketcat

import android.app.KeyguardManager
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.Choreographer
import android.view.MotionEvent
import android.view.SurfaceHolder
import kotlin.math.hypot

/** Le fond d'écran animé. Android le met en pause dès que l'écran d'accueil n'est plus visible. */
class DragonWallpaper : WallpaperService() {

    override fun onCreateEngine(): Engine = DragonEngine()

    private inner class DragonEngine : Engine(), Choreographer.FrameCallback {
        private val scene = DragonScene(this@DragonWallpaper)
        private val main = Handler(Looper.getMainLooper())
        private var drawing = false
        private var ready = false
        private var lastDraw = 0L
        private var lastBattery = 0L

        private var downX = 0f
        private var downY = 0f
        private var lastTouch = 0L
        private var lastTap = 0L
        private val singleTap = Runnable { World.onTap?.invoke() }

        override fun onCreate(holder: SurfaceHolder) {
            super.onCreate(holder)
            setTouchEventsEnabled(true)
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            ready = true
            scene.resize(width, height)
            if (isVisible) start()
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            ready = false
            stop()
            super.onSurfaceDestroyed(holder)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            if (visible) start() else stop()
        }

        override fun onDestroy() {
            stop()
            super.onDestroy()
        }

        private fun start() {
            if (drawing || !ready) return
            drawing = true
            readBattery()
            if (isPreview) scene.idle() else World.show(scene)
            Choreographer.getInstance().postFrameCallback(this)
        }

        private fun stop() {
            main.removeCallbacks(singleTap)
            World.hide(scene)
            if (!drawing) return
            drawing = false
            Choreographer.getInstance().removeFrameCallback(this)
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (!drawing) return
            val t = System.currentTimeMillis()
            // 30 images/s, 12 quand il dort
            if (t - lastDraw >= if (scene.sleeping) 80 else 30) {
                lastDraw = t
                if (t - lastBattery > 30_000) readBattery()
                val c = runCatching { surfaceHolder.lockHardwareCanvas() }.getOrNull()
                if (c != null) try { scene.draw(c) } finally { runCatching { surfaceHolder.unlockCanvasAndPost(c) } }
            }
            Choreographer.getInstance().postFrameCallback(this)
        }

        private fun readBattery() {
            lastBattery = System.currentTimeMillis()
            val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
            val max = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            scene.battery = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / max
            scene.charging = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        }

        // --- toucher : selon le lanceur, il arrive en direct ou seulement comme une « commande » sur une zone vide

        override fun onTouchEvent(e: MotionEvent) {
            super.onTouchEvent(e)
            lastTouch = System.currentTimeMillis()
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y }
                MotionEvent.ACTION_UP ->
                    if (hypot(e.x - downX, e.y - downY) < 40f && e.eventTime - e.downTime < 400) tap(e.x, e.y)
            }
        }

        override fun onCommand(action: String?, x: Int, y: Int, z: Int, extras: Bundle?, resultRequested: Boolean): Bundle? {
            if (action == WallpaperManager.COMMAND_TAP && System.currentTimeMillis() - lastTouch > 1000) tap(x.toFloat(), y.toFloat())
            return super.onCommand(action, x, y, z, extras, resultRequested)
        }

        /** Pixel n'est pas lancé : un deuxième toucher le réveille. Passer par l'app est obligatoire pour avoir le micro. */
        private fun wake(t: Long) {
            if (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) return
            if (t - askedAt > 4000) {
                askedAt = t
                scene.say("Touche-moi encore pour me parler")
                return
            }
            askedAt = 0L
            runCatching {
                startActivity(
                    Intent(this@DragonWallpaper, MainActivity::class.java).setAction(ACTION_WAKE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure { scene.say("Ouvre PocketCat pour me réveiller") }
        }

        private var askedAt = 0L

        private fun tap(x: Float, y: Float) {
            if (!scene.hit(x, y)) return
            val t = System.currentTimeMillis()
            val double = t - lastTap < 330
            lastTap = if (double) 0L else t
            main.removeCallbacks(singleTap)
            scene.poke()
            when {
                isPreview -> Unit
                World.onTap == null -> wake(t)
                double -> World.onDoubleTap?.invoke()
                else -> main.postDelayed(singleTap, 340)
            }
        }
    }

    companion object {
        const val ACTION_WAKE = "com.aalysy.pocketcat.WAKE"

        fun isSet(c: Context) =
            WallpaperManager.getInstance(c).wallpaperInfo?.component == ComponentName(c, DragonWallpaper::class.java)

        fun chooser(c: Context): Intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, ComponentName(c, DragonWallpaper::class.java))
    }
}
