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
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    companion object {
        const val OBJETIVO = 7.000          // segundos que muestra la máquina
        const val ANCHO_GUARDADO = 1080     // ancho máximo de las imágenes guardadas en memoria
    }

    private lateinit var previewView: PreviewView
    private lateinit var roiView: RoiView
    private lateinit var txtLectura: TextView
    private lateinit var txtEstado: TextView
    private lateinit var seekZoom: SeekBar
    private lateinit var seekExpo: SeekBar

    private lateinit var analisis: ExecutorService
    private val reconocedor = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val tracker = CounterTracker()
    private val buffer = FrameBuffer(capacidad = 20)

    // Estas variables solo se tocan desde el hilo de análisis
    private var ocrOcupado = false
    private var armado = true
    private var ultimaLecturaMs = 0L

    @Volatile private var pedidoRearmar = false
    private var camara: Camera? = null

    private val permiso = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) iniciarCamara() else txtEstado.text = "Sin permiso de cámara la app no puede funcionar."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        previewView = findViewById(R.id.previewView)
        roiView = findViewById(R.id.roiView)
        txtLectura = findViewById(R.id.txtLectura)
        txtEstado = findViewById(R.id.txtEstado)
        seekZoom = findViewById(R.id.seekZoom)
        seekExpo = findViewById(R.id.seekExpo)
        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER

        val prefs = getSharedPreferences("captura7", MODE_PRIVATE)
        roiView.roiFraction = RectF(
            prefs.getFloat("l", 0.2f), prefs.getFloat("t", 0.3f),
            prefs.getFloat("r", 0.8f), prefs.getFloat("b", 0.4f)
        )
        roiView.onRoiChanged = { r ->
            prefs.edit().putFloat("l", r.left).putFloat("t", r.top)
                .putFloat("r", r.right).putFloat("b", r.bottom).apply()
        }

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
                ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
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
    }

    private fun configurarControles(cam: Camera) {
        seekZoom.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                cam.cameraControl.setLinearZoom(p / 100f)
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        val expo = cam.cameraInfo.exposureState
        if (expo.isExposureCompensationSupported) {
            val rango = expo.exposureCompensationRange
            seekExpo.max = rango.upper - rango.lower
            seekExpo.progress = expo.exposureCompensationIndex - rango.lower
            seekExpo.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    cam.cameraControl.setExposureCompensationIndex(p + rango.lower)
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        } else {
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
            armado = true
            tracker.limpiar()
        }

        buffer.agregar(tNs, visible)

        // Leer el número solo si el OCR anterior ya terminó
        if (!ocrOcupado) {
            val zona = recortarZona(visible, roiView.roiFraction)
            if (zona != null) {
                ocrOcupado = true
                val preparada = prepararParaOcr(zona)
                reconocedor.process(InputImage.fromBitmap(preparada, 0))
                    .addOnCompleteListener(analisis) { tarea ->
                        ocrOcupado = false
                        val texto = if (tarea.isSuccessful) tarea.result.text else ""
                        procesarLectura(tNs, texto)
                    }
            }
        }

        revisarCaptura()
    }

    private fun procesarLectura(tNs: Long, texto: String) {
        val valor = interpretar(texto)
        if (valor == null) {
            mostrar(null, "Leído: \"${texto.replace('\n', ' ')}\"")
            return
        }
        ultimaLecturaMs = SystemClock.elapsedRealtime()
        val volvioACero = tracker.agregar(tNs, valor)
        if (volvioACero) armado = true
        val vel = if (tracker.valido()) " · velocidad %.3f".format(Locale.US, tracker.velocidad) else ""
        mostrar(valor, if (armado) "Armado$vel" else "Captura hecha. Esperando que vuelva a cero$vel")
        revisarCaptura()
    }

    /** Si ya pasamos el instante del 7.000, guarda la imagen más cercana. */
    private fun revisarCaptura() {
        if (!armado) return
        val instante = tracker.instantePara(OBJETIVO) ?: return
        val ultimo = buffer.ultimoInstante ?: return
        if (ultimo < instante) return

        val cuadro = buffer.masCercano(instante) ?: return
        val errorMs = (cuadro.tNs - instante) / 1e6
        if (abs(errorMs) > 120) return   // no hay imagen cerca del 7.000 (se perdió)

        armado = false
        val valorEstimado = tracker.valorEn(cuadro.tNs)
        val copia = cuadro.bitmap.copy(Bitmap.Config.ARGB_8888, true)
        val nombre = guardar(copia, valorEstimado, errorMs)
        copia.recycle()
        runOnUiThread {
            val signo = if (errorMs >= 0) "+" else ""
            txtEstado.text = "Captura guardada: %.3f (%s%d ms del 7.000)\n%s".format(
                Locale.US, valorEstimado, signo, errorMs.roundToInt(), nombre ?: "No se pudo guardar"
            )
            Toast.makeText(this, "Captura guardada", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- Utilidades de imagen ----------

    private fun enderezarYRecortar(crudo: Bitmap, rotacion: Int, recorte: Rect): Bitmap {
        val m = Matrix().apply { postRotate(rotacion.toFloat()) }
        val girado = if (rotacion != 0) Bitmap.createBitmap(crudo, 0, 0, crudo.width, crudo.height, m, true) else crudo
        // Pasar el recorte (zona visible en pantalla) al sistema de la imagen girada
        val limites = RectF(0f, 0f, crudo.width.toFloat(), crudo.height.toFloat()).also { m.mapRect(it) }
        val r = RectF(recorte).also { m.mapRect(it); it.offset(-limites.left, -limites.top) }
        val l = r.left.toInt().coerceIn(0, girado.width - 1)
        val t = r.top.toInt().coerceIn(0, girado.height - 1)
        val w = r.width().toInt().coerceIn(1, girado.width - l)
        val h = r.height().toInt().coerceIn(1, girado.height - t)
        var visible = if (l == 0 && t == 0 && w == girado.width && h == girado.height) girado
        else Bitmap.createBitmap(girado, l, t, w, h)
        if (visible !== girado && girado !== crudo) girado.recycle()
        if (visible.width > ANCHO_GUARDADO) {
            val chico = Bitmap.createScaledBitmap(
                visible, ANCHO_GUARDADO, visible.height * ANCHO_GUARDADO / visible.width, true
            )
            if (visible !== crudo) visible.recycle()
            visible = chico
        }
        return visible
    }

    private fun recortarZona(img: Bitmap, f: RectF): Bitmap? {
        val l = (f.left * img.width).toInt().coerceIn(0, img.width - 1)
        val t = (f.top * img.height).toInt().coerceIn(0, img.height - 1)
        val r = (f.right * img.width).toInt().coerceIn(l + 1, img.width)
        val b = (f.bottom * img.height).toInt().coerceIn(t + 1, img.height)
        if (r - l < 20 || b - t < 8) return null
        return Bitmap.createBitmap(img, l, t, r - l, b - t)
    }

    /**
     * Los números de la máquina son LEDs rojos. Se convierten en negro sobre blanco:
     * se busca el rojo más fuerte de la zona y se marca como número todo lo que pase la mitad.
     */
    private fun prepararParaOcr(zona: Bitmap): Bitmap {
        val escala = if (zona.width < 600) 600f / zona.width else 1f
        val base = if (escala > 1f) Bitmap.createScaledBitmap(
            zona, (zona.width * escala).toInt(), (zona.height * escala).toInt(), true
        ) else zona
        val w = base.width; val h = base.height
        val px = IntArray(w * h)
        base.getPixels(px, 0, w, 0, 0, w, h)
        var maxRojo = 1
        for (c in px) {
            val rojo = Color.red(c) - (Color.green(c) + Color.blue(c)) / 4
            if (rojo > maxRojo) maxRojo = rojo
        }
        val umbral = (maxRojo * 0.55).toInt()
        for (i in px.indices) {
            val c = px[i]
            val rojo = Color.red(c) - (Color.green(c) + Color.blue(c)) / 4
            px[i] = if (rojo >= umbral) Color.BLACK else Color.WHITE
        }
        // Margen blanco alrededor: ayuda al reconocedor
        val margen = h / 3
        val salida = Bitmap.createBitmap(w + margen * 2, h + margen * 2, Bitmap.Config.ARGB_8888)
        salida.eraseColor(Color.WHITE)
        salida.setPixels(px, 0, w, margen, margen, w, h)
        return salida
    }

    /** Convierte el texto leído en un valor: "007.000" -> 7.0 */
    private fun interpretar(texto: String): Double? {
        val limpio = texto.map {
            when (it) {
                'O', 'o', 'D', 'Q' -> '0'
                'I', 'l', '|', 'i' -> '1'
                'Z', 'z' -> '2'
                'S', 's' -> '5'
                'G', 'b' -> '6'
                'B' -> '8'
                'g', 'q' -> '9'
                else -> it
            }
        }.filter { it.isDigit() }.joinToString("")
        if (limpio.length !in 4..6) return null
        val valor = limpio.toLong() / 1000.0
        return if (valor in 0.0..99.999) valor else null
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
            "Pictures/Captura7/$nombre"
        } catch (e: Exception) {
            null
        } finally {
            salida.recycle()
        }
    }

    private fun mostrar(valor: Double?, estado: String) {
        runOnUiThread {
            if (valor != null) txtLectura.text = "Lectura: %07.3f".format(Locale.US, valor)
            if (!txtEstado.text.startsWith("Captura guardada") || armado) txtEstado.text = estado
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        analisis.execute { buffer.limpiar() }
        analisis.shutdown()
        reconocedor.close()
    }
}
