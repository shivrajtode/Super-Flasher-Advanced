package com.shivrajtode.superflasher.ui

import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Software blur fallback for the job popup background.
 *
 * Window blur flags respect the device's blur-off setting and Compose
 * Modifier.blur (RenderEffect) can no-op on some GPUs/OEM builds, so on
 * those phones the popup background stayed sharp. This path is fully
 * in-app: snapshot the activity, downscale hard, box-blur on CPU, show
 * the blurred bitmap behind the popup. No system setting can disable it.
 * Downscale to ~1/10 keeps it to a few ms and a tiny bitmap.
 */
object SoftwareBlur {

    /**
     * Capture the activity window with PixelCopy (main thread) and blur it.
     *
     * NEVER draw a Compose view from a background thread: vc38 did
     * view.draw() on Dispatchers.Default, which poisoned Compose's
     * SnapshotStateObserver and crashed the next main-thread layout with
     * "Detected multithreaded access to SnapshotStateObserver".
     * PixelCopy copies the already-presented surface, so no Compose
     * draw/layout runs at all; only plain bitmap maths goes off-main.
     * Any failure returns null and the caller falls back to scrim+blur.
     */
    suspend fun captureWindowBlurred(activity: Activity, downscale: Int = 10, radius: Int = 6): Bitmap? {
        val full = try {
            withContext(Dispatchers.Main) {
                // Low-RAM devices: no snapshot at all, scrim fallback.
                val am = activity.getSystemService(android.app.ActivityManager::class.java)
                if (am?.isLowRamDevice == true) return@withContext null
                val decor = activity.window?.decorView ?: return@withContext null
                if (decor.width <= 0 || decor.height <= 0) return@withContext null
                // PixelCopy scales into the small destination bitmap, so a
                // full-screen bitmap is never allocated (low-end memory).
                val bmp = Bitmap.createBitmap(
                    (decor.width / downscale).coerceAtLeast(1),
                    (decor.height / downscale).coerceAtLeast(1),
                    Bitmap.Config.ARGB_8888,
                )
                val ok = suspendCancellableCoroutine { cont ->
                    try {
                        PixelCopy.request(
                            activity.window, bmp,
                            { result -> if (cont.isActive) cont.resume(result == PixelCopy.SUCCESS) },
                            Handler(Looper.getMainLooper()),
                        )
                    } catch (t: Throwable) {
                        if (cont.isActive) cont.resume(false)
                    }
                }
                if (ok) bmp else { bmp.recycle(); null }
            }
        } catch (t: Throwable) {
            null
        } ?: return null
        return try {
            withContext(Dispatchers.Default) { blurBitmap(full, 1, radius) }
        } catch (t: Throwable) {
            null
        }
    }

    /** Downscale + box-blur a plain bitmap. Safe on any thread. */
    fun blurBitmap(full: Bitmap, downscale: Int = 10, radius: Int = 6): Bitmap? {
        return try {
            val w = (full.width / downscale).coerceAtLeast(1)
            val h = (full.height / downscale).coerceAtLeast(1)
            val small = Bitmap.createScaledBitmap(full, w, h, true)
            if (small !== full) full.recycle()
            val pixels = IntArray(w * h)
            small.getPixels(pixels, 0, w, 0, 0, w, h)
            // PixelCopy surfaces can carry alpha=0; a transparent-black
            // bitmap over the scrim looked like a black screen (vc39).
            // Force opaque, and reject near-black frames (captured after
            // the scrim/dim drew) so the caller uses translucent scrim.
            for (i in pixels.indices) pixels[i] = pixels[i] or 0xFF000000.toInt()
            if (averageLuminance(pixels) < 6) { small.recycle(); return null }
            small.setPixels(boxBlur(pixels, w, h, radius), 0, w, 0, 0, w, h)
            small
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * Legacy view capture. Main thread ONLY — off-main it returns null
     * instead of touching Compose draw state from the wrong thread.
     */
    fun captureBlurred(view: View, downscale: Int = 10, radius: Int = 6): Bitmap? {
        if (Looper.myLooper() != Looper.getMainLooper()) return null
        return try {
            if (view.width <= 0 || view.height <= 0) return null
            val full = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(full))
            blurBitmap(full, downscale, radius)
        } catch (t: Throwable) {
            null
        }
    }

    /** Mean luminance 0-255 of ARGB pixels. Pure, unit-tested. */
    fun averageLuminance(pixels: IntArray): Int {
        if (pixels.isEmpty()) return 0
        var sum = 0L
        for (p in pixels) {
            sum += ((p shr 16) and 0xFF) * 299L + ((p shr 8) and 0xFF) * 587L +
                (p and 0xFF) * 114L
        }
        return (sum / (pixels.size * 1000L)).toInt()
    }

    /** Two-pass (horizontal+vertical) box blur on ARGB pixels. Pure. */
    fun boxBlur(pixels: IntArray, width: Int, height: Int, radius: Int): IntArray {
        if (radius <= 0 || width <= 0 || height <= 0) return pixels.copyOf()
        val tmp = IntArray(pixels.size)
        val out = IntArray(pixels.size)
        // Horizontal
        for (y in 0 until height) {
            var a = 0; var r = 0; var g = 0; var b = 0
            val row = y * width
            for (x in -radius..radius) {
                val p = pixels[row + x.coerceIn(0, width - 1)]
                a += p ushr 24; r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
            }
            val count = radius * 2 + 1
            for (x in 0 until width) {
                tmp[row + x] = ((a / count) shl 24) or ((r / count) shl 16) or
                    ((g / count) shl 8) or (b / count)
                val pOut = pixels[row + (x - radius).coerceIn(0, width - 1)]
                val pIn = pixels[row + (x + radius + 1).coerceIn(0, width - 1)]
                a += (pIn ushr 24) - (pOut ushr 24)
                r += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                g += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                b += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
        // Vertical
        for (x in 0 until width) {
            var a = 0; var r = 0; var g = 0; var b = 0
            for (y in -radius..radius) {
                val p = tmp[y.coerceIn(0, height - 1) * width + x]
                a += p ushr 24; r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
            }
            val count = radius * 2 + 1
            for (y in 0 until height) {
                out[y * width + x] = ((a / count) shl 24) or ((r / count) shl 16) or
                    ((g / count) shl 8) or (b / count)
                val pOut = tmp[(y - radius).coerceIn(0, height - 1) * width + x]
                val pIn = tmp[(y + radius + 1).coerceIn(0, height - 1) * width + x]
                a += (pIn ushr 24) - (pOut ushr 24)
                r += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                g += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                b += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
        return out
    }
}
