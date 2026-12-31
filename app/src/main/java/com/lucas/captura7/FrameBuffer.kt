package com.lucas.captura7

import android.graphics.Bitmap

/** Guarda las últimas imágenes de la cámara con su instante y lo que se leyó en cada una. */
class FrameBuffer(private val capacidad: Int) {
    class Cuadro(val tNs: Long, val bitmap: Bitmap, var valor: Double? = null)

    private val cuadros = ArrayDeque<Cuadro>()

    fun agregar(c: Cuadro) {
        cuadros.addLast(c)
        while (cuadros.size > capacidad) cuadros.removeFirst().bitmap.recycle()
    }

    val ultimoInstante: Long? get() = cuadros.lastOrNull()?.tNs

    fun masCercano(tNs: Long): Cuadro? = cuadros.minByOrNull { kotlin.math.abs(it.tNs - tNs) }

    /** El cuadro cuyo número leído quedó más cerca del objetivo. */
    fun masCercanoAlValor(objetivo: Double): Cuadro? =
        cuadros.filter { it.valor != null }.minByOrNull { kotlin.math.abs(it.valor!! - objetivo) }

    fun limpiar() {
        cuadros.forEach { it.bitmap.recycle() }
        cuadros.clear()
    }
}
