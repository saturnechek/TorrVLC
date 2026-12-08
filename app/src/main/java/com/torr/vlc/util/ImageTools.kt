package com.torr.vlc.util

import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * Дешёвый «морозный» фон для стеклянных панелей: снимаем кадр видео,
 * уменьшаем и размываем коробочным фильтром. Всё в памяти, без RenderScript.
 */
object ImageTools {

    fun captureBlur(view: View, radius: Int = 12, callback: (Bitmap?) -> Unit) {
        if (view.width < 4 || view.height < 4) {
            callback(null)
            return
        }
        if (view !is SurfaceView || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            callback(null)
            return
        }
        val handler = Handler(Looper.getMainLooper())
        val small = try {
            Bitmap.createBitmap(
                max(2, view.width / 8),
                max(2, view.height / 8),
                Bitmap.Config.ARGB_8888
            )
        } catch (_: Throwable) {
            callback(null)
            return
        }
        try {
            PixelCopy.request(view, small, { result ->
                if (result == PixelCopy.SUCCESS) {
                    blurAsync(small, radius, callback)
                } else {
                    small.recycle()
                    fullCopy(view, handler, radius, callback)
                }
            }, handler)
        } catch (_: Throwable) {
            small.recycle()
            fullCopy(view, handler, radius, callback)
        }
    }

    private fun fullCopy(
        view: SurfaceView,
        handler: Handler,
        radius: Int,
        callback: (Bitmap?) -> Unit
    ) {
        val full = try {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        } catch (_: Throwable) {
            callback(null)
            return
        }
        try {
            PixelCopy.request(view, full, { result ->
                if (result == PixelCopy.SUCCESS) {
                    val scaled = downscale(full)
                    full.recycle()
                    blurAsync(scaled, radius, callback)
                } else {
                    full.recycle()
                    callback(null)
                }
            }, handler)
        } catch (_: Throwable) {
            full.recycle()
            callback(null)
        }
    }

    fun downscale(src: Bitmap, targetWidth: Int = 180): Bitmap {
        val w = max(2, min(targetWidth, src.width))
        val h = max(2, (src.height.toFloat() * w / src.width).toInt())
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    fun blurAsync(src: Bitmap, radius: Int, callback: (Bitmap) -> Unit) {
        Thread {
            val out = try {
                boxBlur(src, radius)
            } catch (_: Throwable) {
                src
            }
            Handler(Looper.getMainLooper()).post { callback(out) }
        }.start()
    }

    /** Три прохода коробочного размытия — близко к гауссу, дешёво по CPU. */
    fun boxBlur(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        val pix = IntArray(w * h)
        src.getPixels(pix, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        val r = radius.coerceAtLeast(1)

        var pass = 0
        while (pass < 3) {
            for (y in 0 until h) {
                var sumR = 0; var sumG = 0; var sumB = 0
                val row = y * w
                for (x in -r..r) {
                    val xx = x.coerceIn(0, w - 1)
                    val c = pix[row + xx]
                    sumR += (c shr 16) and 0xFF
                    sumG += (c shr 8) and 0xFF
                    sumB += c and 0xFF
                }
                val div = 2 * r + 1
                for (x in 0 until w) {
                    tmp[row + x] = (0xFF shl 24) or
                        ((sumR / div) shl 16) or ((sumG / div) shl 8) or (sumB / div)
                    val addX = (x + r + 1).coerceAtMost(w - 1)
                    val remX = (x - r).coerceAtLeast(0)
                    val ca = pix[row + addX]
                    val cr = pix[row + remX]
                    sumR += ((ca shr 16) and 0xFF) - ((cr shr 16) and 0xFF)
                    sumG += ((ca shr 8) and 0xFF) - ((cr shr 8) and 0xFF)
                    sumB += (ca and 0xFF) - (cr and 0xFF)
                }
            }
            for (x in 0 until w) {
                var sumR = 0; var sumG = 0; var sumB = 0
                for (y in -r..r) {
                    val yy = y.coerceIn(0, h - 1)
                    val c = tmp[yy * w + x]
                    sumR += (c shr 16) and 0xFF
                    sumG += (c shr 8) and 0xFF
                    sumB += c and 0xFF
                }
                val div = 2 * r + 1
                for (y in 0 until h) {
                    pix[y * w + x] = (0xFF shl 24) or
                        ((sumR / div) shl 16) or ((sumG / div) shl 8) or (sumB / div)
                    val addY = (y + r + 1).coerceAtMost(h - 1)
                    val remY = (y - r).coerceAtLeast(0)
                    val ca = tmp[addY * w + x]
                    val cr = tmp[remY * w + x]
                    sumR += ((ca shr 16) and 0xFF) - ((cr shr 16) and 0xFF)
                    sumG += ((ca shr 8) and 0xFF) - ((cr shr 8) and 0xFF)
                    sumB += (ca and 0xFF) - (cr and 0xFF)
                }
            }
            pass++
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pix, 0, w, 0, 0, w, h)
        return out
    }
}
