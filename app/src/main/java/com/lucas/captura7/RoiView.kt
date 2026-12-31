package com.lucas.captura7

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * Recuadro que marca dónde está el visor rojo de la máquina.
 * Se dibuja arrastrando el dedo de una esquina a la otra.
 * Guarda la posición como fracciones (0..1) del tamaño de la vista.
 */
class RoiView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    @Volatile
    var roiFraction: RectF = RectF(0.2f, 0.3f, 0.8f, 0.4f)
        set(value) { field = RectF(value); postInvalidate() }

    var onRoiChanged: ((RectF) -> Unit)? = null

    private val borde = Paint().apply {
        color = Color.GREEN; style = Paint.Style.STROKE; strokeWidth = 5f
    }
    private val sombra = Paint().apply { color = Color.argb(110, 0, 0, 0) }
    private var startX = 0f
    private var startY = 0f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = roiFraction
        val l = r.left * width; val t = r.top * height
        val rr = r.right * width; val b = r.bottom * height
        canvas.drawRect(0f, 0f, width.toFloat(), t, sombra)
        canvas.drawRect(0f, b, width.toFloat(), height.toFloat(), sombra)
        canvas.drawRect(0f, t, l, b, sombra)
        canvas.drawRect(rr, t, width.toFloat(), b, sombra)
        canvas.drawRect(l, t, rr, b, borde)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (width == 0 || height == 0) return false
        val x = (event.x / width).coerceIn(0f, 1f)
        val y = (event.y / height).coerceIn(0f, 1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { startX = x; startY = y }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val nuevo = RectF(minOf(startX, x), minOf(startY, y), maxOf(startX, x), maxOf(startY, y))
                if (nuevo.width() > 0.05f && nuevo.height() > 0.02f) {
                    roiFraction = nuevo
                    if (event.actionMasked == MotionEvent.ACTION_UP) onRoiChanged?.invoke(nuevo)
                }
            }
        }
        return true
    }
}
