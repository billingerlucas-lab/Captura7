package com.lucas.captura7

import android.graphics.Bitmap

/** Guarda las últimas imágenes de la cámara con su instante, para elegir después la más cercana al 7.000. */
class FrameBuffer(private val capacidad: Int) {
    data class Cuadro(val tNs: Long, val bitmap: Bitmap)

    private val cuadros = ArrayDeque<Cuadro>()

    fun agregar(tNs: Long, bitmap: Bitmap) {
        cuadros.addLast(Cuadro(tNs, bitmap))
        while (cuadros.size > capacidad) cuadros.removeFirst().bitmap.recycle()
    }

    val ultimoInstante: Long? get() = cuadros.lastOrNull()?.tNs

    fun masCercano(tNs: Long): Cuadro? = cuadros.minByOrNull { kotlin.math.abs(it.tNs - tNs) }

    fun limpiar() {
        cuadros.forEach { it.bitmap.recycle() }
        cuadros.clear()
    }
}
