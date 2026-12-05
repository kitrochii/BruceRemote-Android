// SPDX-License-Identifier: AGPL-3.0-only
package computer.bruce.remote.mirror

import android.content.Context
import android.graphics.*
import android.view.View
import android.annotation.SuppressLint
import android.util.TypedValue
import computer.bruce.remote.R

@SuppressLint("ViewConstructor") // Created in code with a shared renderer, never inflated from XML.
class MirrorView(context: Context, private val renderer: TftRenderer) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val destination = RectF()
    var placeholder = context.getString(R.string.mirror_disconnected)
        set(value) { field = value; invalidate() }

    init { contentDescription = context.getString(R.string.screen_description) }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        if (renderer.operations == 0L) {
            paint.color = Color.rgb(174, 163, 190)
            paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics)
            paint.textAlign = Paint.Align.CENTER
            placeholder.split('\n').forEachIndexed { i, line ->
                canvas.drawText(line, width / 2f, height / 2f + i * paint.textSize * 1.5f, paint)
            }
            return
        }
        val bitmap = renderer.bitmap
        val scale = minOf(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
        val w = bitmap.width * scale
        val h = bitmap.height * scale
        paint.isFilterBitmap = false
        destination.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
        canvas.drawBitmap(bitmap, null, destination, paint)
    }
}
