package com.lucas.captura7

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager
import java.util.concurrent.Executors

/** Conexión USB (OTG) con la placa Arduino Uno a 115200 bps. */
class ArduinoLink(private val context: Context, private val alEstado: (String) -> Unit) {

    companion object { private const val PERMISO = "com.lucas.captura7.USB_PERMISO" }

    private val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private var puerto: UsbSerialPort? = null
    private var lector: SerialInputOutputManager? = null
    private val escritor = Executors.newSingleThreadExecutor()
    private val recibido = StringBuilder()

    @Volatile var conectado = false
        private set

    private val receptor = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == PERMISO) conectar()
        }
    }

    init {
        ContextCompat.registerReceiver(context, receptor, IntentFilter(PERMISO), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun conectar() {
        if (conectado) { alEstado("Arduino ya conectado"); return }
        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usb)
        if (drivers.isEmpty()) { alEstado("No encuentro el Arduino. Conectalo con el cable OTG."); return }
        val driver = drivers[0]
        if (!usb.hasPermission(driver.device)) {
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val intent = Intent(PERMISO).setPackage(context.packageName)
            usb.requestPermission(driver.device, PendingIntent.getBroadcast(context, 0, intent, flags))
            alEstado("Aceptá el permiso USB para el Arduino")
            return
        }
        val conexion = usb.openDevice(driver.device)
        if (conexion == null) { alEstado("No se pudo abrir el Arduino"); return }
        try {
            val p = driver.ports[0]
            p.open(conexion)
            p.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            p.dtr = true
            p.rts = true
            puerto = p
            val l = SerialInputOutputManager(p, object : SerialInputOutputManager.Listener {
                override fun onNewData(data: ByteArray) {
                    for (b in data) {
                        val ch = b.toInt().toChar()
                        if (ch == '\n') {
                            val txt = recibido.toString().trim()
                            recibido.setLength(0)
                            if (txt.isNotEmpty()) alEstado("Arduino: $txt")
                        } else if (ch != '\r') recibido.append(ch)
                    }
                }
                override fun onRunError(e: Exception) {
                    conectado = false
                    alEstado("Se desconectó el Arduino")
                }
            })
            lector = l
            l.start()
            conectado = true
            alEstado("Arduino conectado (esperá 2 segundos a que diga LISTO)")
        } catch (e: Exception) {
            conectado = false
            alEstado("Error al conectar: ${e.message}")
        }
    }

    fun enviar(orden: String) {
        val p = puerto ?: return
        escritor.execute {
            try { p.write((orden + "\n").toByteArray(), 200) } catch (e: Exception) { alEstado("No se pudo enviar al Arduino") }
        }
    }

    fun cerrar() {
        try { context.unregisterReceiver(receptor) } catch (_: Exception) {}
        lector?.stop()
        try { puerto?.close() } catch (_: Exception) {}
        conectado = false
        escritor.shutdown()
    }
}
