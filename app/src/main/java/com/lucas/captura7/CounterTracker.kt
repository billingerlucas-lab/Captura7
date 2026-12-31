package com.lucas.captura7

/**
 * Junta las lecturas del contador (tiempo de la imagen, valor en segundos)
 * y ajusta una recta para saber a qué velocidad sube la cuenta.
 * Con eso calcula en qué instante exacto el contador marca el objetivo (7.000).
 */
class CounterTracker(private val maxPuntos: Int = 200) {

    private val tiempos = ArrayDeque<Long>()   // nanosegundos de la cámara
    private val valores = ArrayDeque<Double>()
    private var pendiente = 0.0   // unidades del contador por segundo real
    private var ordenada = 0.0    // valor del contador en t0
    private var t0 = 0L
    private var rechazosSeguidos = 0

    val cantidad: Int get() = valores.size
    val ultimoValor: Double? get() = valores.lastOrNull()

    /** Cuánto subió la cuenta entre la primera y la última lectura guardada. */
    val recorrido: Double get() = if (valores.size < 2) 0.0 else valores.last() - valores.first()

    /** Velocidad de la cuenta (debería ser cercana a 1.0). */
    val velocidad: Double get() = pendiente

    fun limpiar() {
        tiempos.clear(); valores.clear(); pendiente = 0.0; ordenada = 0.0; rechazosSeguidos = 0
    }

    /** Agrega una lectura. Devuelve true si detectó que la máquina volvió a cero. */
    fun agregar(tNs: Long, valor: Double): Boolean {
        val ultimo = valores.lastOrNull()
        if (ultimo != null && valor < ultimo - 0.3) {
            limpiar()
            tiempos.addLast(tNs); valores.addLast(valor)
            return true
        }
        if (valido() && valores.size >= 4) {
            val esperado = valorEn(tNs)
            if (kotlin.math.abs(valor - esperado) > 0.15) {
                // Lectura dudosa (el OCR leyó mal un dígito). Se descarta.
                rechazosSeguidos++
                if (rechazosSeguidos >= 3) limpiar() else return false
            }
        }
        rechazosSeguidos = 0
        tiempos.addLast(tNs); valores.addLast(valor)
        while (valores.size > maxPuntos) { tiempos.removeFirst(); valores.removeFirst() }
        ajustar()
        return false
    }

    private fun ajustar() {
        val n = valores.size
        if (n < 2) return
        t0 = tiempos.first()
        var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
        for (i in 0 until n) {
            val x = (tiempos[i] - t0) / 1e9
            val y = valores[i]
            sx += x; sy += y; sxx += x * x; sxy += x * y
        }
        val den = n * sxx - sx * sx
        if (den <= 1e-12) return
        pendiente = (n * sxy - sx * sy) / den
        ordenada = (sy - pendiente * sx) / n
    }

    fun valido(): Boolean = valores.size >= 8 && pendiente in 0.5..2.0

    fun valorEn(tNs: Long): Double = ordenada + pendiente * ((tNs - t0) / 1e9)

    /** Instante (ns de la cámara) en que el contador marca [objetivo], o null si todavía no se sabe. */
    fun instantePara(objetivo: Double): Long? {
        if (!valido()) return null
        val seg = (objetivo - ordenada) / pendiente
        return t0 + (seg * 1e9).toLong()
    }
}
