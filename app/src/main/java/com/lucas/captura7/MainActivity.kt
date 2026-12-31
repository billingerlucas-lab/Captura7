package com.lucas.captura7

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Size
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    companion object {
        const val OBJETIVO = 7.000   // segundos que muestra la máquina
    }

    private lateinit var previewView: PreviewView
    private lateinit var roiView: RoiView
    private lateinit var imgDebug: ImageView
    private lateinit var txtLectura: TextView
    private lateinit var txtEstado: TextView
    private lateinit var seekZoom: SeekBar
    private lateinit var seekExpo: SeekBar
    private lateinit var chkLuzAuto: CheckBox
    private lateinit var seekRetraso: SeekBar
    private lateinit var seekAnticipo: SeekBar
    private lateinit var txtAnticipo: TextView
    private lateinit var txtArduino: TextView
    private lateinit var arduino: ArduinoLink
    private lateinit var txtRetraso: TextView

    private lateinit var analisis: ExecutorService
    private val tracker = CounterTracker()
    private val buffer = FrameBuffer(capacidad = 20)

    // Solo se tocan desde el hilo de análisis
    private var armado = true
    private var cuadrosLeidos = 0
    private var cuadrosTotales = 0
    private var inicioConteoMs = SystemClock.elapsedRealtime()
    private var ultimoAjusteLuzMs = 0L
    private var indiceExpo = 0
    // Reloj propio: cuando se sincroniza, la app deja de depender de lo que ve
    private var sincronizado = false
    private var bloqueado = false       // a partir de 6.3 ya no se corrige con lo que ve
    private var instante7 = 0L          // ns de la cámara en que el reloj marca 7.000
    private var velocidadBloqueada = 1.0
    private var origenBloqueado = 0L    // ns en que el reloj marca 0.000

    @Volatile private var pedidoRearmar = false
    @Volatile private var luzAuto = true
    @Volatile private var camara: Camera? = null
    @Volatile private var retrasoMs = 0
    @Volatile private var anticipoMs = 100
    @Volatile private var usarArduino = true
    private var ordenEnviada = false   // solo hilo de análisis

    private val permiso = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) iniciarCamara() else txtEstado.text = "Sin permiso de cámara la app no puede funcionar."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        previewView = findViewById(R.id.previewView)
        roiView = findViewById(R.id.roiView)
        imgDebug = findViewById(R.id.imgDebug)
        txtLectura = findViewById(R.id.txtLectura)
        txtEstado = findViewById(R.id.txtEstado)
        seekZoom = findViewById(R.id.seekZoom)
        seekExpo = findViewById(R.id.seekExpo)
        chkLuzAuto = findViewById(R.id.chkLuzAuto)
        seekRetraso = findViewById(R.id.seekRetraso)
        txtRetraso = findViewById(R.id.txtRetraso)
        seekAnticipo = findViewById(R.id.seekAnticipo)
        txtAnticipo = findViewById(R.id.txtAnticipo)
        txtArduino = findViewById(R.id.txtArduino)

        arduino = ArduinoLink(this) { texto -> runOnUiThread { txtArduino.text = texto } }
        findViewById<Button>(R.id.btnConectar).setOnClickListener { arduino.conectar() }
        findViewById<Button>(R.id.btnProbar).setOnClickListener {
            if (arduino.conectado) arduino.enviar("T") else txtArduino.text = "Primero conectá el Arduino"
        }
        findViewById<CheckBox>(R.id.chkArduino).setOnCheckedChangeListener { _, marcado -> usarArduino = marcado }
        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER

        val prefs = getSharedPreferences("captura7", MODE_PRIVATE)
        roiView.roiFraction = RectF(
            prefs.getFloat("l", 0.2f), prefs.getFloat("t", 0.3f),
            prefs.getFloat("r", 0.8f), prefs.getFloat("b", 0.4f)
        )
        roiView.onRoiChanged = { r ->
            prefs.edit().putFloat("l", r.left).putFloat("t", r.top)
                .putFloat("r", r.right).putFloat("b", r.bottom).apply()
            enfocarEnRecuadro()
        }

        retrasoMs = prefs.getInt("retraso", 0)
        seekRetraso.max = 300
        seekRetraso.progress = retrasoMs + 150
        txtRetraso.text = textoRetraso(retrasoMs)
        seekRetraso.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                retrasoMs = p - 150
                txtRetraso.text = textoRetraso(retrasoMs)
                prefs.edit().putInt("retraso", retrasoMs).apply()
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })

        anticipoMs = prefs.getInt("anticipo", 100)
        seekAnticipo.max = 400
        seekAnticipo.progress = anticipoMs
        txtAnticipo.text = textoAnticipo(anticipoMs)
        seekAnticipo.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                anticipoMs = p
                txtAnticipo.text = textoAnticipo(p)
                prefs.edit().putInt("anticipo", p).apply()
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })

        chkLuzAuto.setOnCheckedChangeListener { _, marcado ->
            luzAuto = marcado
            seekExpo.isEnabled = !marcado
        }
        seekExpo.isEnabled = false

        findViewById<Button>(R.id.btnArmar).setOnClickListener {
            pedidoRearmar = true
            txtEstado.text = "Armado. Esperando que la cuenta llegue a 7.000…"
        }

        analisis = Executors.newSingleThreadExecutor()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            iniciarCamara()
        } else {
            permiso.launch(Manifest.permission.CAMERA)
        }
    }

    private fun iniciarCamara() {
        val futuro = ProcessCameraProvider.getInstance(this)
        futuro.addListener({
            val proveedor = futuro.get()
            previewView.post { vincular(proveedor) }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun vincular(proveedor: ProcessCameraProvider) {
        val viewPort = previewView.viewPort ?: run {
            previewView.post { vincular(proveedor) }; return
        }
        val preview = Preview.Builder().build().also {
            it.setSurfaceProvider(previewView.surfaceProvider)
        }
        val selector = ResolutionSelector.Builder()
            .setResolutionStrategy(
                ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
            ).build()
        val analizador = ImageAnalysis.Builder()
            .setResolutionSelector(selector)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
        analizador.setAnalyzer(analisis) { analizarCuadro(it) }

        val grupo = UseCaseGroup.Builder()
            .addUseCase(preview)
            .addUseCase(analizador)
            .setViewPort(viewPort)
            .build()
        proveedor.unbindAll()
        val cam = proveedor.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, grupo)
        camara = cam
        configurarControles(cam)
        enfocarEnRecuadro()
    }

    /** Enfoca y mide la luz en el centro del recuadro verde (el contador). */
    private fun enfocarEnRecuadro() {
        val cam = camara ?: return
        if (previewView.width == 0) return
        val r = roiView.roiFraction
        val punto = previewView.meteringPointFactory.createPoint(
            r.centerX() * previewView.width, r.centerY() * previewView.height,
            0.15f
        )
        val accion = FocusMeteringAction.Builder(punto, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .disableAutoCancel()
            .build()
        cam.cameraControl.startFocusAndMetering(accion)
    }

    private fun configurarControles(cam: Camera) {
        seekZoom.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                cam.cameraControl.setLinearZoom(p / 100f)
                if (fromUser) previewView.postDelayed({ enfocarEnRecuadro() }, 300)
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        val expo = cam.cameraInfo.exposureState
        if (expo.isExposureCompensationSupported) {
            val rango = expo.exposureCompensationRange
            indiceExpo = expo.exposureCompensationIndex
            seekExpo.max = rango.upper - rango.lower
            seekExpo.progress = indiceExpo - rango.lower
            seekExpo.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        indiceExpo = p + rango.lower
                        cam.cameraControl.setExposureCompensationIndex(indiceExpo)
                    }
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        } else {
            chkLuzAuto.isChecked = false
            chkLuzAuto.isEnabled = false
            seekExpo.isEnabled = false
        }
    }

    // ---------- Análisis de cada imagen (hilo de análisis) ----------

    private fun analizarCuadro(image: ImageProxy) {
        val tNs = image.imageInfo.timestamp
        val rotacion = image.imageInfo.rotationDegrees
        val recorte = Rect(image.cropRect)
        val crudo = try { image.toBitmap() } finally { image.close() }

        val visible = enderezarYRecortar(crudo, rotacion, recorte)
        if (visible !== crudo) crudo.recycle()

        if (pedidoRearmar) {
            pedidoRearmar = false
            if (ordenEnviada && arduino.conectado) arduino.enviar("C")
            reiniciar()
        }

        val cuadro = FrameBuffer.Cuadro(tNs, visible)
        buffer.agregar(cuadro)
        cuadrosTotales++

        val zona = recortarZona(visible, roiView.roiFraction)
        if (zona != null) {
            if (luzAuto) ajustarLuz(zona)
            val conDebug = cuadrosTotales % 3 == 0
            val lectura = SevenSegment.leer(zona, conDebug)
            zona.recycle()
            lectura.debug?.let { bmp -> runOnUiThread { imgDebug.setImageBitmap(bmp) } }
            cuadro.valor = lectura.valor
            procesarLectura(tNs, lectura)
        }
        programarPresion(tNs)
        revisarCaptura()
    }

    /**
     * Manda al Arduino la orden de presionar dentro de X ms. Se manda cuando el reloj
     * ya quedó fijo (desde 6.3), así el Arduino cuenta los últimos milisegundos con su
     * propio reloj y no importa la demora del teléfono.
     */
    private fun programarPresion(tNs: Long) {
        if (!usarArduino || ordenEnviada || !sincronizado || !armado || !arduino.conectado) return
        val ahora = ahoraEnRelojDeCamara(tNs) ?: return
        val objetivo = instante7 + retrasoMs * 1_000_000L - anticipoMs * 1_000_000L
        val faltaMs = (objetivo - ahora) / 1_000_000L
        if (!bloqueado && faltaMs > 600) return
        ordenEnviada = true
        if (faltaMs < 0) {
            runOnUiThread { txtArduino.text = "Llegué tarde para presionar (%d ms)".format(Locale.US, faltaMs) }
            return
        }
        arduino.enviar("P$faltaMs")
    }

    /** La hora actual en el mismo reloj que usan las imágenes de la cámara. */
    private fun ahoraEnRelojDeCamara(tsCuadro: Long): Long? {
        val r = SystemClock.elapsedRealtimeNanos()
        if (r - tsCuadro in 0..2_000_000_000L) return r
        val u = System.nanoTime()
        if (u - tsCuadro in 0..2_000_000_000L) return u
        return null
    }

    /**
     * Luz automática: mira el brillo de los segmentos encendidos dentro del recuadro.
     * Si están quemados (blancos) baja la exposición; si están apagados la sube.
     */
    private fun ajustarLuz(zona: Bitmap) {
        val ahora = SystemClock.elapsedRealtime()
        if (ahora - ultimoAjusteLuzMs < 350) return
        val cam = camara ?: return
        val estado = cam.cameraInfo.exposureState
        if (!estado.isExposureCompensationSupported) return
        val w = zona.width; val h = zona.height
        val px = IntArray(w * h)
        zona.getPixels(px, 0, w, 0, 0, w, h)
        val hist = IntArray(256)
        for (c in px) hist[(Color.red(c) * 30 + Color.green(c) * 59 + Color.blue(c) * 11) / 100]++
        // brillo del 2% más claro (los segmentos encendidos)
        var acumulado = 0; var p98 = 255
        for (v in 255 downTo 0) {
            acumulado += hist[v]
            if (acumulado >= px.size * 0.02) { p98 = v; break }
        }
        val rango = estado.exposureCompensationRange
        val nuevo = when {
            p98 >= 250 -> indiceExpo - 1   // quemado
            p98 < 150 -> indiceExpo + 1    // muy oscuro
            else -> indiceExpo
        }.coerceIn(rango.lower, rango.upper)
        if (nuevo != indiceExpo) {
            indiceExpo = nuevo
            ultimoAjusteLuzMs = ahora
            cam.cameraControl.setExposureCompensationIndex(nuevo)
            runOnUiThread { seekExpo.progress = nuevo - rango.lower }
        }
    }

    private fun reiniciar() {
        armado = true
        sincronizado = false
        bloqueado = false
        ordenEnviada = false
        tracker.limpiar()
    }

    private fun procesarLectura(tNs: Long, lectura: SevenSegment.Lectura) {
        val valor = lectura.valor
        if (valor != null) {
            cuadrosLeidos++
            if (bloqueado) {
                // Ya no hace falta leer: solo se mira si la máquina volvió a cero
                val esperado = (tNs - origenBloqueado) / 1e9 * velocidadBloqueada
                if (valor < 1.0 && esperado > 1.5) reiniciar()
            } else {
                val volvioACero = tracker.agregar(tNs, valor)
                if (volvioACero) reiniciar().also { tracker.agregar(tNs, valor) }
                intentarSincronizar(tNs)
            }
        }
        // Si pasó mucho del 7.000 y la máquina no volvió a cero, se suelta el reloj
        if (sincronizado && tNs - instante7 > 4_000_000_000L) reiniciar()

        val ahora = SystemClock.elapsedRealtime()
        if (ahora - inicioConteoMs >= 500 || cuadrosTotales % 2 == 0) {
            val segs = (ahora - inicioConteoMs) / 1000.0
            val lecturasPorSeg = if (segs > 0) cuadrosLeidos / segs else 0.0
            if (segs >= 2) { inicioConteoMs = ahora; cuadrosLeidos = 0; cuadrosTotales = 0 }
            val digs = lectura.digitos.joinToString("") { it?.toString() ?: "?" }
            val estado = when {
                bloqueado && armado -> "Reloj fijo · faltan %.2f s para el 7.000".format(
                    Locale.US, maxOf(0.0, (instante7 - tNs) / 1e9))
                sincronizado && armado -> "Reloj sincronizado, ajustándose · faltan %.2f s".format(
                    Locale.US, maxOf(0.0, (instante7 - tNs) / 1e9))
                !armado -> "Captura hecha · esperando que la máquina vuelva a cero"
                tracker.cantidad > 0 -> "Sincronizando… (%d lecturas)".format(Locale.US, tracker.cantidad)
                else -> "Esperando que arranque la cuenta"
            } + "\nVe: $digs · lee %.0f imágenes por segundo".format(Locale.US, lecturasPorSeg)
            val reloj = if (sincronizado) (tNs - origenBloqueado) / 1e9 * velocidadBloqueada else valor
            mostrar(reloj, estado)
        }
    }

    /**
     * Con suficientes lecturas claras (al menos medio segundo de cuenta y 10 lecturas)
     * se fija la recta y desde ahí la app usa su propio reloj.
     */
    private fun intentarSincronizar(tNs: Long) {
        if (!tracker.valido() || tracker.cantidad < 10 || tracker.recorrido < 0.5) return
        val t7 = tracker.instantePara(OBJETIVO) ?: return
        if (t7 < tNs && !sincronizado) return   // ya pasó: se sincronizó tarde
        velocidadBloqueada = tracker.velocidad
        origenBloqueado = tracker.instantePara(0.0) ?: return
        instante7 = t7
        sincronizado = true
        // Se sigue corrigiendo el reloj mientras la cuenta avanza; a partir de 6.3
        // queda fijo y la captura sale solo por el reloj.
        if ((tNs - origenBloqueado) / 1e9 * velocidadBloqueada >= 6.3) bloqueado = true
    }

    /** Guarda la imagen cuyo instante está más cerca del 7.000 que marca el reloj propio. */
    private fun revisarCaptura() {
        if (!armado || !sincronizado) return
        val objetivo = instante7 + retrasoMs * 1_000_000L
        val ultimo = buffer.ultimoInstante ?: return
        if (ultimo < objetivo) return
        val cuadro = buffer.masCercano(objetivo) ?: return
        val errorMs = (cuadro.tNs - objetivo) / 1e6
        val valorEstimado = (cuadro.tNs - origenBloqueado) / 1e9 * velocidadBloqueada - retrasoMs / 1000.0 * velocidadBloqueada

        armado = false
        val copia = cuadro.bitmap.copy(Bitmap.Config.ARGB_8888, true)
        val nombre = guardar(copia, valorEstimado, errorMs)
        copia.recycle()
        runOnUiThread {
            val signo = if (errorMs >= 0) "+" else ""
            txtLectura.text = "Captura: %.3f (%s%d ms)".format(Locale.US, valorEstimado, signo, errorMs.roundToInt())
            Toast.makeText(this, if (nombre != null) "Captura guardada en $nombre" else "No se pudo guardar", Toast.LENGTH_SHORT).show()
        }
    }

    private fun textoAnticipo(ms: Int) = "Anticipo del motor: %d ms (lo que tarda en llegar al botón)".format(Locale.US, ms)

    private fun textoRetraso(ms: Int) = "Ajuste de retraso: %+d ms (calibralo con el simulador)".format(Locale.US, ms)

    // ---------- Utilidades de imagen ----------

    private fun enderezarYRecortar(crudo: Bitmap, rotacion: Int, recorte: Rect): Bitmap {
        val m = Matrix().apply { postRotate(rotacion.toFloat()) }
        val girado = if (rotacion != 0) Bitmap.createBitmap(crudo, 0, 0, crudo.width, crudo.height, m, true) else crudo
        val limites = RectF(0f, 0f, crudo.width.toFloat(), crudo.height.toFloat()).also { m.mapRect(it) }
        val r = RectF(recorte).also { m.mapRect(it); it.offset(-limites.left, -limites.top) }
        val l = r.left.toInt().coerceIn(0, girado.width - 1)
        val t = r.top.toInt().coerceIn(0, girado.height - 1)
        val w = r.width().toInt().coerceIn(1, girado.width - l)
        val h = r.height().toInt().coerceIn(1, girado.height - t)
        val visible = if (l == 0 && t == 0 && w == girado.width && h == girado.height) girado
        else Bitmap.createBitmap(girado, l, t, w, h)
        if (visible !== girado && girado !== crudo) girado.recycle()
        return visible
    }

    private fun recortarZona(img: Bitmap, f: RectF): Bitmap? {
        val l = (f.left * img.width).toInt().coerceIn(0, img.width - 1)
        val t = (f.top * img.height).toInt().coerceIn(0, img.height - 1)
        val r = (f.right * img.width).toInt().coerceIn(l + 1, img.width)
        val b = (f.bottom * img.height).toInt().coerceIn(t + 1, img.height)
        if (r - l < 30 || b - t < 10) return null
        return Bitmap.createBitmap(img, l, t, r - l, b - t)
    }

    private fun guardar(img: Bitmap, valor: Double, errorMs: Double): String? {
        val alto = (img.height * 0.08f).toInt().coerceAtLeast(60)
        val salida = Bitmap.createBitmap(img.width, img.height + alto, Bitmap.Config.ARGB_8888)
        val c = Canvas(salida)
        c.drawColor(Color.BLACK)
        c.drawBitmap(img, 0f, 0f, null)
        val p = Paint().apply { color = Color.WHITE; textSize = alto * 0.45f; isAntiAlias = true }
        val signo = if (errorMs >= 0) "+" else ""
        c.drawText(
            "Estimado %.3f  (%s%d ms del 7.000)".format(Locale.US, valor, signo, errorMs.roundToInt()),
            20f, img.height + alto * 0.65f, p
        )
        val nombre = "Captura7_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + ".jpg"
        val datos = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, nombre)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Captura7")
        }
        return try {
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, datos) ?: return null
            contentResolver.openOutputStream(uri)?.use { salida.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            "Pictures/Captura7"
        } catch (e: Exception) {
            null
        } finally {
            salida.recycle()
        }
    }

    private fun mostrar(valor: Double?, estado: String) {
        runOnUiThread {
            if (valor != null && armado) txtLectura.text = "Reloj: %07.3f".format(Locale.US, valor)
            txtEstado.text = estado
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        analisis.execute { buffer.limpiar() }
        analisis.shutdown()
        arduino.cerrar()
    }
}
