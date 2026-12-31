package com.lucas.captura7

import android.graphics.Bitmap
import android.graphics.Color

/**
 * Lector de displays de 7 segmentos (como el visor rojo "BIG WIN" de la máquina).
 * No usa reconocimiento de texto: busca los 6 dígitos dentro del recuadro y mira
 * qué segmentos están encendidos. Tarda menos de un milisegundo por imagen.
 *
 * Los últimos dígitos cambian tan rápido (cada 1 y 10 ms) que la cámara los ve
 * borrosos; por eso se aceptan como desconocidos y se usa el valor hasta el último
 * dígito que sí se leyó. La recta del CounterTracker recupera la precisión.
 */
object SevenSegment {

    class Lectura(val valor: Double?, val digitos: List<Int?>, val debug: Bitmap?)

    // bits en orden a b c d e f g
    private val PATRONES = mapOf(
        0b1111110 to 0, 0b0110000 to 1, 0b1101101 to 2, 0b1111001 to 3, 0b0110011 to 4,
        0b1011011 to 5, 0b1011111 to 6, 0b1110000 to 7, 0b1111111 to 8, 0b1111011 to 9,
        0b1110010 to 7, 0b0011111 to 6, 0b1110011 to 9
    )

    fun leer(zona: Bitmap, conDebug: Boolean): Lectura {
        val w = zona.width
        val h = zona.height
        val px = IntArray(w * h)
        zona.getPixels(px, 0, w, 0, 0, w, h)

        // 1) Brillo de cada punto y umbral automático (Otsu)
        val lum = IntArray(px.size)
        val hist = IntArray(256)
        for (i in px.indices) {
            val c = px[i]
            val l = (Color.red(c) * 30 + Color.green(c) * 59 + Color.blue(c) * 11) / 100
            lum[i] = l; hist[l]++
        }
        val umbral = otsu(hist, px.size)
        val lit = BooleanArray(px.size) { lum[it] > umbral }

        val vacio = { Lectura(null, emptyList(), if (conDebug) dibujar(lit, w, h, -1, -1, emptyList()) else null) }

        // 2) Franja de filas donde están los dígitos (la más alta)
        val filas = BooleanArray(h) { y ->
            var n = 0
            for (x in 0 until w) if (lit[y * w + x]) n++
            n > w * 0.03
        }
        var top = 0; var bot = -1
        var y = 0
        while (y < h) {
            if (filas[y]) {
                val s = y
                while (y < h && (filas[y] || hayEn(filas, y, 3))) y++
                if (y - 1 - s > bot - top) { top = s; bot = y - 1 }
            }
            y++
        }
        val hh = bot - top + 1
        if (hh < 8) return vacio()

        // 3) Columnas con algo encendido (sin el 22% de abajo, donde están los puntos decimales)
        val bandaFin = top + (hh * 0.78).toInt()
        val minCol = maxOf(1, (hh * 0.03).toInt())
        val cols = BooleanArray(w) { x ->
            var n = 0
            for (yy in top until bandaFin) if (lit[yy * w + x]) n++
            n >= minCol
        }
        val tol = maxOf(1, w / 200)
        val tramos = mutableListOf<IntArray>()
        var x = 0
        while (x < w) {
            if (cols[x]) {
                val s = x
                while (x < w && (cols[x] || hayEn(cols, x, tol + 1))) x++
                if (x - 1 - s >= 2) tramos.add(intArrayOf(s, x - 1))
            }
            x++
        }
        if (tramos.size < 6) return vacio()
        val seis = tramos.sortedByDescending { it[1] - it[0] }.take(6).sortedBy { it[0] }
        val anchos = seis.map { it[1] - it[0] + 1 }.sorted()
        val med = anchos[3]

        // 4) Segmentos de cada dígito
        val celdas = mutableListOf<IntArray>()
        val digitos = mutableListOf<Int?>()
        for (t in seis) {
            var s = t[0]; val e = t[1]
            if (e - s + 1 < 0.6 * med) s = maxOf(0, e - med + 1)   // el "1" es angosto: se alinea a la derecha
            val dw = e - s + 1
            celdas.add(intArrayOf(s, e))
            fun hz(y0: Double, y1: Double): Boolean {
                val ya = top + (y0 * hh).toInt(); val yb = minOf(bot, top + (y1 * hh).toInt())
                val xa = s + (0.35 * dw).toInt(); val xb = s + (0.65 * dw).toInt()
                var mejor = 0.0
                for (yy in ya..yb) {
                    var n = 0
                    for (xx in xa..xb) if (lit[yy * w + xx]) n++
                    mejor = maxOf(mejor, n.toDouble() / (xb - xa + 1))
                }
                return mejor >= 0.5
            }
            fun vt(x0: Double, x1: Double, y0: Double, y1: Double): Boolean {
                val ya = top + (y0 * hh).toInt(); val yb = minOf(bot, top + (y1 * hh).toInt())
                val xa = s + (x0 * dw).toInt(); val xb = minOf(e, s + (x1 * dw).toInt())
                var mejor = 0.0
                for (xx in xa..xb) {
                    var n = 0
                    for (yy in ya..yb) if (lit[yy * w + xx]) n++
                    mejor = maxOf(mejor, n.toDouble() / (yb - ya + 1))
                }
                return mejor >= 0.5
            }
            val segs = booleanArrayOf(
                hz(0.0, 0.2), vt(0.5, 1.0, 0.2, 0.38), vt(0.5, 1.0, 0.62, 0.8), hz(0.8, 1.0),
                vt(0.0, 0.5, 0.62, 0.8), vt(0.0, 0.5, 0.2, 0.38), hz(0.38, 0.62)
            )
            var code = 0
            for (b in segs) code = code * 2 + if (b) 1 else 0
            digitos.add(PATRONES[code])
        }

        // 5) Valor: los dos primeros dígitos son ceros en este juego si no se leyeron;
        //    se necesitan al menos el de los segundos y el de las décimas.
        val d = digitos.toMutableList()
        if (d[0] == null) d[0] = 0
        if (d[1] == null) d[1] = 0
        var n = 0
        while (n < 6 && d[n] != null) n++
        val valor = if (n >= 4) {
            var entero = 0L
            for (i in 0 until n) entero = entero * 10 + d[i]!!
            var mult = 1L
            repeat(6 - n) { mult *= 10 }
            val medio = if (n < 6) mult / 2.0 else 0.0
            (entero * mult + medio) / 1000.0
        } else null

        val dbg = if (conDebug) dibujar(lit, w, h, top, bot, celdas) else null
        return Lectura(valor, digitos, dbg)
    }

    private fun hayEn(a: BooleanArray, desde: Int, largo: Int): Boolean {
        for (i in desde until minOf(a.size, desde + largo)) if (a[i]) return true
        return false
    }

    private fun otsu(hist: IntArray, total: Int): Int {
        var suma = 0.0
        for (i in 0 until 256) suma += i * hist[i].toDouble()
        var sumB = 0.0; var wB = 0.0; var mejor = 0.0; var umbral = 128
        for (t in 0 until 256) {
            wB += hist[t]
            if (wB == 0.0) continue
            val wF = total - wB
            if (wF == 0.0) break
            sumB += t * hist[t].toDouble()
            val mB = sumB / wB; val mF = (suma - sumB) / wF
            val entre = wB * wF * (mB - mF) * (mB - mF)
            if (entre > mejor) { mejor = entre; umbral = t }
        }
        return umbral
    }

    private fun dibujar(lit: BooleanArray, w: Int, h: Int, top: Int, bot: Int, celdas: List<IntArray>): Bitmap {
        val out = IntArray(w * h) { if (lit[it]) Color.WHITE else Color.BLACK }
        val verde = Color.GREEN
        if (top >= 0) {
            for (c in celdas) {
                for (xx in c[0]..c[1]) { out[top * w + xx] = verde; out[bot * w + xx] = verde }
                for (yy in top..bot) { out[yy * w + c[0]] = verde; out[yy * w + c[1]] = verde }
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }
}
