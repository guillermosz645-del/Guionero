package com.guillermo.calcadorar

import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Grabador de diagnóstico: guarda lo que ve la cámara (la imagen gris de 640x480 que usa el
 * rastreo, en JPEG), lo que dice ARCore, el giroscopio y lo que calculó la app, cuadro por cuadro,
 * en un .zip en Descargas/CalcadorAR. Con ese archivo se reproduce la sesión exacta fuera del celular
 * para ajustar el rastreo con datos reales.
 *
 * El hilo de OpenGL solo copia bytes; comprimir y escribir va en otro hilo para no meter retraso.
 * Si ese hilo se atrasa, se salta imágenes (y queda anotado) en vez de frenar la app.
 */
class Grabador(private val ctx: Context) {
  companion object {
    /** Tope de tamaño (para que se pueda mandar) y de duración. */
    const val MAX_BYTES = 24L * 1024 * 1024
    const val MAX_SEG = 45
    private const val CALIDAD = 82
    /** Imagen en 1 de cada N cuadros (los datos de ARCore y giroscopio van en todos). */
    private const val CADA_IMAGEN = 2
    val CABECERA =
      "cuadro,img,ts,rastrea,razon,fx,fy,cx,cy,w,h," +
        (0 until 12).joinToString(",") { "pfis$it" } + "," +
        (0 until 12).joinToString(",") { "psen$it" } + "," +
        (0 until 9).joinToString(",") { "rdev$it" } + ",ancla," +
        (0 until 12).joinToString(",") { "pancla$it" } + "," +
        (0 until 12).joinToString(",") { "corr$it" } + ",hoja,W,H," +
        (0 until 12).joinToString(",") { "pose$it" } +
        ",orillas,marcas_usadas,marcas_conf,marcas_total,edad_marcas,ms_marcas,ms_cerca,cerca_perdido,usar_giro,modo_cerca,fuente\n"
  }

  @Volatile
  var activo = false
    private set
  @Volatile
  var bytes = 0L
    private set
  var cuadros = 0
    private set
  var saltados = 0
    private set
  var nombre = ""
    private set
  /** Se llama (desde el hilo de OpenGL) al llegar al tope de tamaño o duración. */
  var alTope: (() -> Unit)? = null

  private var zip: ZipOutputStream? = null
  private var archivo: File? = null
  private val csv = StringBuilder()
  private var exec: ExecutorService = Executors.newSingleThreadExecutor()
  private val pendientes = AtomicInteger(0)
  private var t0 = 0L
  private var avisoTope = false

  @Synchronized
  fun iniciar(info: String): Boolean {
    if (activo) return true
    return try {
      val f = File(ctx.cacheDir, "diag.zip")
      val z = ZipOutputStream(FileOutputStream(f).buffered(1 shl 16))
      zip = z
      archivo = f
      synchronized(csv) { csv.setLength(0) }
      bytes = 0
      cuadros = 0
      saltados = 0
      avisoTope = false
      t0 = System.currentTimeMillis()
      nombre =
        "calcador_diag_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".zip"
      if (exec.isShutdown) exec = Executors.newSingleThreadExecutor()
      exec.execute { escribir(z, "info.txt", info.toByteArray()) }
      activo = true
      true
    } catch (e: Exception) {
      false
    }
  }

  fun segundos(): Int = if (activo) ((System.currentTimeMillis() - t0) / 1000).toInt() else 0

  /** Un cuadro: la luminancia (puede ser null) y su línea de datos ya armada. */
  fun cuadro(n: Long, y: ByteArray?, w: Int, h: Int, stride: Int, linea: String) {
    if (!activo) return
    var conImagen = false
    val z = zip
    if (y != null && w > 0 && h > 0 && z != null && n % CADA_IMAGEN == 0L) {
      if (pendientes.get() < 8) {
        // NV21 con color neutro: el compresor JPEG del sistema lo hace rápido
        val nv21 = ByteArray(w * h * 3 / 2)
        for (j in 0 until h) System.arraycopy(y, j * stride, nv21, j * w, w)
        Arrays.fill(nv21, w * h, nv21.size, 128.toByte())
        pendientes.incrementAndGet()
        conImagen = true
        exec.execute {
          try {
            val out = ByteArrayOutputStream(64 * 1024)
            YuvImage(nv21, ImageFormat.NV21, w, h, null)
              .compressToJpeg(Rect(0, 0, w, h), CALIDAD, out)
            escribir(z, String.format(Locale.US, "f%06d.jpg", n), out.toByteArray())
          } catch (e: Exception) {
          } finally {
            pendientes.decrementAndGet()
          }
        }
      } else saltados++
    }
    synchronized(csv) {
      csv.append(n).append(',').append(if (conImagen) 1 else 0).append(',').append(linea).append('\n')
    }
    cuadros++
    if (!avisoTope && (bytes > MAX_BYTES || segundos() >= MAX_SEG)) {
      avisoTope = true
      alTope?.invoke()
    }
  }

  /** Algo que pasó (un toque, la colocación): línea que empieza con #. */
  fun evento(texto: String) {
    if (!activo) return
    synchronized(csv) { csv.append('#').append(texto).append('\n') }
  }

  private fun escribir(z: ZipOutputStream, nombre: String, datos: ByteArray) {
    try {
      z.putNextEntry(ZipEntry(nombre))
      z.write(datos)
      z.closeEntry()
      bytes += datos.size
    } catch (e: Exception) {}
  }

  /** Termina: escribe los datos, cierra el zip y lo copia a Descargas. Responde en el hilo principal. */
  fun detener(listo: (Uri?, String) -> Unit) {
    if (!activo) return
    activo = false
    val z = zip ?: return
    val f = archivo ?: return
    val texto = synchronized(csv) { CABECERA + csv.toString() }
    val nom = nombre
    exec.execute {
      var uri: Uri? = null
      var donde: String
      try {
        escribir(z, "datos.csv", texto.toByteArray())
        z.close()
        if (Build.VERSION.SDK_INT >= 29) {
          val v =
            ContentValues().apply {
              put(MediaStore.Downloads.DISPLAY_NAME, nom)
              put(MediaStore.Downloads.MIME_TYPE, "application/zip")
              put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/CalcadorAR")
            }
          uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
          uri?.let { u ->
            ctx.contentResolver.openOutputStream(u)?.use { o -> f.inputStream().use { it.copyTo(o) } }
          }
          donde = "Descargas/CalcadorAR/$nom"
        } else {
          val dst = File(ctx.getExternalFilesDir(null), nom)
          f.copyTo(dst, true)
          donde = dst.absolutePath
        }
      } catch (e: Exception) {
        donde = "no se pudo guardar (${e.message})"
      }
      zip = null
      val u = uri
      val d = donde
      Handler(Looper.getMainLooper()).post { listo(u, d) }
    }
  }
}
