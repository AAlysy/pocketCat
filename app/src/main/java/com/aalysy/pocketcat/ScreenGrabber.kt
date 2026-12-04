package com.aalysy.pocketcat

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Base64
import java.io.ByteArrayOutputStream

/**
 * Garde une session MediaProjection ouverte et conserve la dernière image de l'écran.
 * Android 14+ : un consentement = une seule VirtualDisplay, d'où la session unique.
 */
class ScreenGrabber(
    context: Context,
    resultCode: Int,
    data: Intent,
    private val width: Int,
    private val height: Int,
    private val dpi: Int,
    private val onStopped: () -> Unit,
) {
    private val thread = HandlerThread("screen-grabber").apply { start() }
    private val handler = Handler(thread.looper)
    private val lock = Any()
    private var latest: Image? = null
    @Volatile private var latestAt = 0L          // elapsedRealtime de la dernière image reçue
    @Volatile var frameCount = 0L
        private set
    private val projection: MediaProjection
    private val reader: ImageReader
    private val display: VirtualDisplay
    @Volatile var active = true
        private set

    init {
        val mpm = context.getSystemService(MediaProjectionManager::class.java)
        projection = mpm.getMediaProjection(resultCode, data)
            ?: throw IllegalStateException("consentement de partage d'écran invalide")
        // Obligatoire avant createVirtualDisplay sur Android 14+
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (!active) return          // arrêt demandé par nous : rien à signaler
                active = false
                onStopped()
            }
        }, handler)

        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        reader.setOnImageAvailableListener({ r ->
            val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            synchronized(lock) {
                latest?.close()
                latest = img
                latestAt = SystemClock.elapsedRealtime()
                frameCount++
            }
        }, handler)

        display = projection.createVirtualDisplay(
            "pocketcat", width, height, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface, null, handler
        ) ?: throw IllegalStateException("impossible de créer l'écran virtuel")
    }

    /** Résultat d'une capture : l'image, ou la raison de l'échec. */
    class Grab(val jpegBase64: String?, val error: String?, val bitmap: Bitmap? = null)

    /**
     * Capture FRAÎCHE de l'écran en JPEG base64 (côté long ≤ maxSide).
     * Bloquant (≤ ~1,5 s) : à appeler hors du thread principal, APRÈS avoir masqué le chat.
     *
     * Une VirtualDisplay n'envoie une image que quand l'écran change, et certains Android (HyperOS…)
     * mettent le flux en pause. On force donc une nouvelle composition en rebranchant la surface,
     * puis on attend une image postérieure à la demande. Jamais d'image périmée : mieux vaut
     * dire « je ne vois pas » que commenter un ancien écran.
     */
    fun grab(maxSide: Int = 1280, quality: Int = 80, asBitmap: Boolean = false): Grab {
        if (!active) return Grab(null, "le partage d'écran est arrêté")
        val asked = SystemClock.elapsedRealtime()
        handler.post {
            runCatching {
                display.surface = null
                display.surface = reader.surface
            }
        }
        val deadline = asked + 1500
        while (latestAt <= asked && SystemClock.elapsedRealtime() < deadline) Thread.sleep(40)
        if (latestAt <= asked) {
            val age = if (latestAt == 0L) "jamais reçue" else "${(asked - latestAt) / 1000} s"
            return Grab(null, "Android ne m'envoie plus d'image de l'écran (dernière image : $age, $frameCount images au total)")
        }
        val bmp = synchronized(lock) { latest?.let { toBitmap(it) } } ?: return Grab(null, "image vide")
        val scale = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
        val out = if (scale < 1f) {
            Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
                .also { bmp.recycle() }
        } else bmp
        if (asBitmap) return Grab(null, null, out)      // l'appelant le recycle
        val bytes = ByteArrayOutputStream().use { os ->
            out.compress(Bitmap.CompressFormat.JPEG, quality, os)
            os.toByteArray()
        }
        out.recycle()
        return Grab(Base64.encodeToString(bytes, Base64.NO_WRAP), null)
    }

    private fun toBitmap(img: Image): Bitmap {
        val plane = img.planes[0]
        val rowPadding = plane.rowStride - plane.pixelStride * img.width
        val padded = Bitmap.createBitmap(img.width + rowPadding / plane.pixelStride, img.height, Bitmap.Config.ARGB_8888)
        plane.buffer.rewind()
        padded.copyPixelsFromBuffer(plane.buffer)
        if (rowPadding == 0) return padded
        return Bitmap.createBitmap(padded, 0, 0, img.width, img.height).also { padded.recycle() }
    }

    fun stop() {
        active = false
        runCatching { display.release() }
        runCatching { projection.stop() }
        synchronized(lock) { latest?.close(); latest = null }
        runCatching { reader.close() }
        thread.quitSafely()
    }
}
