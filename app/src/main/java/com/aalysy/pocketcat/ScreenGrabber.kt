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
            }
        }, handler)

        display = projection.createVirtualDisplay(
            "pocketcat", width, height, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface, null, handler
        ) ?: throw IllegalStateException("impossible de créer l'écran virtuel")
    }

    /**
     * Renvoie la dernière image de l'écran en JPEG base64 (côté long ≤ maxSide), ou null.
     * Appeler APRÈS avoir masqué le chat et laissé passer ~250 ms.
     */
    fun grabJpegBase64(maxSide: Int = 1280, quality: Int = 80): String? {
        if (!active) return null
        val bmp = synchronized(lock) { latest?.let { toBitmap(it) } } ?: return null
        val scale = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
        val out = if (scale < 1f) {
            Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
                .also { bmp.recycle() }
        } else bmp
        val bytes = ByteArrayOutputStream().use { os ->
            out.compress(Bitmap.CompressFormat.JPEG, quality, os)
            os.toByteArray()
        }
        out.recycle()
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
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
