package com.guillermo.calcadorar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.os.Build
import java.io.File
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Carga de imágenes y filtros (se llama fuera del hilo de UI). */
object Imagenes {
  private const val MAX_LADO = 2048

  fun archivoGuardado(ctx: Context) = File(ctx.filesDir, "imagen_actual")

  /** Copia la imagen elegida a la app para que siga ahí la próxima vez. */
  fun guardar(ctx: Context, uri: Uri): File {
    val f = archivoGuardado(ctx)
    ctx.contentResolver.openInputStream(uri).use { input ->
      requireNotNull(input) { "No se pudo abrir la imagen" }
      f.outputStream().use { input.copyTo(it) }
    }
    return f
  }

  /** Decodifica respetando la rotación de la foto y limitando el tamaño. */
  fun decodificar(f: File): Bitmap {
    val bmp =
      if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { decoder, info, _ ->
          decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
          val w = info.size.width
          val h = info.size.height
          val esc = min(1f, MAX_LADO.toFloat() / max(w, h))
          if (esc < 1f) {
            decoder.setTargetSize(max(1, (w * esc).roundToInt()), max(1, (h * esc).roundToInt()))
          }
        }
      } else {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (max(o.outWidth, o.outHeight) / s > MAX_LADO) s *= 2
        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
          ?: throw IllegalArgumentException("Formato de imagen no soportado")
      }
    return if (bmp.config == Bitmap.Config.ARGB_8888) bmp
    else bmp.copy(Bitmap.Config.ARGB_8888, false)
  }

  /** "Solo líneas": bordes de la imagen en gris oscuro sobre fondo transparente. */
  fun lineas(src: Bitmap, detalle: Int = 50): Bitmap {
    val esc = min(1f, 1024f / max(src.width, src.height))
    val w = max(8, (src.width * esc).roundToInt())
    val h = max(8, (src.height * esc).roundToInt())
    val base = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    Canvas(base).apply {
      drawColor(Color.WHITE)
      drawBitmap(Bitmap.createScaledBitmap(src, w, h, true), 0f, 0f, null)
    }
    val px = IntArray(w * h)
    base.getPixels(px, 0, w, 0, 0, w, h)
    val g = FloatArray(w * h)
    for (i in px.indices) {
      val c = px[i]
      g[i] = 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
    }
    val b = FloatArray(w * h)
    for (y in 1 until h - 1) for (x in 1 until w - 1) {
      val p = y * w + x
      b[p] =
        (g[p - w - 1] + g[p - w] + g[p - w + 1] + g[p - 1] + g[p] + g[p + 1] + g[p + w - 1] +
          g[p + w] + g[p + w + 1]) / 9f
    }
    val t = 6f + (100 - detalle) * 0.9f
    val out = IntArray(w * h)
    for (y in 2 until h - 2) for (x in 2 until w - 2) {
      val p = y * w + x
      val gx = b[p - w + 1] + 2 * b[p + 1] + b[p + w + 1] - b[p - w - 1] - 2 * b[p - 1] - b[p + w - 1]
      val gy = b[p + w - 1] + 2 * b[p + w] + b[p + w + 1] - b[p - w - 1] - 2 * b[p - w] - b[p - w + 1]
      val a = ((hypot(gx, gy) / 4f - t) * 14f).coerceIn(0f, 255f).roundToInt()
      out[p] = Color.argb(a, 18, 18, 18)
    }
    return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
  }

  /** Imagen de ejemplo: rama con flores de cerezo. */
  fun ejemplo(): Bitmap {
    val w = 800
    val h = 840
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val trazo =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.rgb(58, 16, 32)
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
      }
    val relleno =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(255, 211, 224)
      }
    val rama =
      Path().apply {
        moveTo(60f, 800f)
        cubicTo(180f, 680f, 300f, 640f, 460f, 660f)
        cubicTo(580f, 676f, 680f, 640f, 760f, 580f)
      }
    c.drawPath(rama, trazo.apply { strokeWidth = 12f })
    trazo.strokeWidth = 6f
    fun flor(cx: Float, cy: Float, s: Float, rot: Float) {
      c.save()
      c.translate(cx, cy)
      c.scale(s, s)
      c.rotate(rot)
      val petalo =
        Path().apply {
          moveTo(0f, 0f)
          cubicTo(-52f, -40f, -60f, -116f, -24f, -148f)
          lineTo(0f, -128f)
          lineTo(24f, -148f)
          cubicTo(60f, -116f, 52f, -40f, 0f, 0f)
          close()
        }
      for (i in 0 until 5) {
        c.save()
        c.rotate(i * 72f)
        c.drawPath(petalo, relleno)
        c.drawPath(petalo, trazo)
        c.restore()
      }
      relleno.color = Color.rgb(244, 154, 182)
      c.drawCircle(0f, 0f, 22f, relleno)
      relleno.color = Color.rgb(255, 211, 224)
      for (i in 0 until 6) {
        c.save()
        c.rotate(i * 60f + 30f)
        c.drawLine(0f, -16f, 0f, -60f, trazo)
        c.drawCircle(0f, -64f, 7f, Paint(trazo).apply { style = Paint.Style.FILL })
        c.restore()
      }
      c.restore()
    }
    flor(280f, 340f, 1.15f, 8f)
    flor(570f, 430f, 0.85f, -24f)
    return bmp
  }
}
