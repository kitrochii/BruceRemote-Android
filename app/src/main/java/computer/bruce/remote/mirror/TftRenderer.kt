// SPDX-License-Identifier: AGPL-3.0-only
package computer.bruce.remote.mirror

import android.graphics.*
import computer.bruce.remote.protocol.TftPacket

/**
 * Incremental framebuffer: constant memory even if firmware never emits fillScreen.
 * Called only on the main thread. Device-local image files cannot be resolved over BLE.
 */
class TftRenderer {
    var bitmap: Bitmap = Bitmap.createBitmap(320, 170, Bitmap.Config.ARGB_8888)
        private set
    private var canvas = Canvas(bitmap)
    private val paint = Paint().apply { typeface = Typeface.MONOSPACE }
    var operations = 0L
        private set
    var unsupportedImages = 0L
        private set

    fun clear() {
        bitmap.eraseColor(Color.BLACK)
        operations = 0
        unsupportedImages = 0
    }

    fun accept(p: TftPacket) {
        fun c(i: Int) = p.coord(i)
        fun color(i: Int) = rgb565(p.raw(i))
        fun set(i: Int, fill: Boolean = false, width: Float = 1f) {
            paint.color = color(i)
            paint.style = if (fill) Paint.Style.FILL else Paint.Style.STROKE
            paint.strokeWidth = width
            paint.strokeCap = Paint.Cap.ROUND
            paint.isAntiAlias = false
        }
        fun rect() = RectF(c(0), c(1), c(0) + c(2), c(1) + c(3))
        when (p.function) {
            99 -> {
                val w = p.raw(0)
                val h = p.raw(1)
                // Bound dimensions before allocating memory from untrusted radio input.
                if (w in 1..1024 && h in 1..1024 &&
                    (w != bitmap.width || h != bitmap.height)) {
                    val old = bitmap
                    bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    canvas = Canvas(bitmap)
                    clear()
                    old.recycle()
                }
                return
            }
            0 -> { bitmap.eraseColor(color(0)); operations = 0 }
            1, 2 -> { set(4, p.function == 2); canvas.drawRect(rect(), paint) }
            3, 4 -> {
                set(5, p.function == 4)
                canvas.drawRoundRect(rect(), c(4).coerceAtLeast(0f), c(4).coerceAtLeast(0f), paint)
            }
            5, 6 -> {
                set(3, p.function == 6)
                canvas.drawCircle(c(0), c(1), c(2).coerceAtLeast(0f), paint)
            }
            7, 8 -> {
                set(6, p.function == 8)
                val path = Path().apply {
                    moveTo(c(0), c(1)); lineTo(c(2), c(3)); lineTo(c(4), c(5)); close()
                }
                canvas.drawPath(path, paint)
            }
            9, 10 -> {
                set(4, p.function == 10)
                canvas.drawOval(c(0) - c(2), c(1) - c(3), c(0) + c(2), c(1) + c(3), paint)
            }
            11, 13 -> {
                set(if (p.function == 11) 4 else 5, width =
                    if (p.function == 11) 1f else c(4).coerceAtLeast(1f))
                canvas.drawLine(c(0), c(1), c(2), c(3), paint)
            }
            12 -> {
                val radius = (c(2) + c(3)) / 2
                set(6, width = (c(2) - c(3)).coerceAtLeast(1f))
                val start = p.raw(4).toFloat() + 90
                val sweep = ((p.raw(5) - p.raw(4) + 360) % 360).toFloat()
                canvas.drawArc(c(0) - radius, c(1) - radius, c(0) + radius,
                    c(1) + radius, start, if (sweep == 0f) 360f else sweep, false, paint)
            }
            in 14..17 -> {
                val text = p.text.replace("\n", "").replace("\r", "")
                val scale = p.raw(2).coerceIn(1, 64).toFloat()
                val advance = 6f * scale
                val height = 8f * scale
                val width = text.length * advance
                val x = c(0) - when (p.function) { 14 -> width / 2; 15 -> width; else -> 0f }
                paint.style = Paint.Style.FILL
                paint.color = if (p.raw(3) == p.raw(4)) Color.BLACK else color(4)
                canvas.drawRect(x, c(1), x + width, c(1) + height, paint)
                paint.color = color(3)
                paint.textSize = 8f * scale
                paint.textAlign = Paint.Align.CENTER
                paint.isAntiAlias = true
                val baseline = c(1) + height / 2 - (paint.ascent() + paint.descent()) / 2
                text.forEachIndexed { index, char ->
                    canvas.drawText(char.toString(), x + (index + 0.5f) * advance, baseline, paint)
                }
            }
            18 -> { unsupportedImages++; return }
            19 -> {
                set(2, true); canvas.drawRect(c(0), c(1), c(0) + 1, c(1) + 1, paint)
            }
            20, 21 -> {
                set(3, true)
                canvas.drawRect(c(0), c(1), c(0) + if (p.function == 20) 1f else c(2),
                    c(1) + if (p.function == 21) 1f else c(2), paint)
            }
            else -> return
        }
        operations++
    }

    companion object {
        fun rgb565(value: Int): Int = Color.rgb(
            ((value shr 11) and 31) * 255 / 31,
            ((value shr 5) and 63) * 255 / 63,
            (value and 31) * 255 / 31
        )
    }
}
