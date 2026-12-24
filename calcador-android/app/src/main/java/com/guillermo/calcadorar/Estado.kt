package com.guillermo.calcadorar

import android.graphics.Bitmap
import android.opengl.Matrix
import kotlin.math.abs

/**
 * Estado compartido entre la interfaz (hilo de UI) y el render (hilo de OpenGL).
 *
 * La imagen vive en el plano del ancla: x/z son metros sobre la superficie, y es la normal.
 * Su transformación local es T(tx,0,tz) * Ry(theta) * S(ancho, 1, ancho*aspecto).
 */
class Estado {
  val lock = Any()

  // --- colocación de la imagen (coordenadas del plano del ancla) ---
  @Volatile var colocada = false
  var tx = 0f
  var tz = 0f
  var theta = 0f // radianes, giro alrededor de la normal del plano
  var anchoM = 0.20f // ancho de la imagen en metros
  var aspecto = 1f // alto / ancho de la imagen
  var espejo = false

  // --- apariencia ---
  @Volatile var opacidad = 0.5f
  @Volatile var filtro = 0 // 0 original, 1 B/N, 2 solo líneas
  @Volatile var cuadricula = false
  @Volatile var fijada = false
  @Volatile var verSuperficie = false
  @Volatile var flash = false
  /** Modo cerca: ratón óptico + giroscopio para acercarse a la hoja. */
  @Volatile var modoCerca = true
  /** Vista desde arriba: la hoja aplanada y estable, como si la cámara estuviera justo encima. */
  @Volatile var vistaArriba = false
  /** El dibujo no se pinta encima de la mano ni del lápiz. */
  @Volatile var noTaparMano = false
  /** Revisar: líneas del dibujo en verde (ya trazadas) y rojo (faltan). */
  @Volatile var revisar = false

  // --- modo de la app ---
  /** 0 = AR sobre la hoja, 1 = Fija (la imagen quieta en la pantalla), 2 = Pantalla (calcar encima). */
  @Volatile var modo = AR

  /**
   * Colocación en los modos sin AR, en píxeles de la pantalla: centro x, centro y, ancho y giro
   * (radianes). Uno por modo; NaN = aún sin colocar (se centra al primer cuadro).
   */
  val pantalla = Array(3) { floatArrayOf(Float.NaN, 0f, 0f, 0f) }

  /** Devuelve (y si hace falta inicializa) la colocación en pantalla del modo dado. */
  fun enPantalla(m: Int, w: Int, h: Int): FloatArray {
    synchronized(lock) {
      val p = pantalla[m]
      if (p[0].isNaN() && w > 0) {
        p[0] = w / 2f
        p[1] = h / 2f
        p[2] = w * 0.8f
        p[3] = 0f
      }
      return p.clone()
    }
  }

  /** La hoja resultó de otro tamaño: la imagen conserva su tamaño relativo a la hoja. */
  fun escalar(f: Float) {
    synchronized(lock) {
      tx *= f
      tz *= f
      anchoM *= f
    }
  }

  companion object {
    const val AR = 0
    const val FIJA = 1
    const val PANTALLA = 2
  }

  // --- pedidos de la UI que atiende el render ---
  @Volatile var toquePendiente: FloatArray? = null // (x, y) en píxeles para colocar
  @Volatile var recolocar = false
  @Volatile var bitmapPendiente: Bitmap? = null

  // --- foto de las matrices del último cuadro, para convertir toques en puntos del plano ---
  private val proj = FloatArray(16)
  private val view = FloatArray(16)
  private val anchorM = FloatArray(16)
  private var hayFoto = false
  private var vpW = 1
  private var vpH = 1

  fun guardarFoto(p: FloatArray, v: FloatArray, a: FloatArray?, w: Int, h: Int) {
    synchronized(lock) {
      System.arraycopy(p, 0, proj, 0, 16)
      System.arraycopy(v, 0, view, 0, 16)
      vpW = w
      vpH = h
      if (a != null) {
        System.arraycopy(a, 0, anchorM, 0, 16)
        hayFoto = true
      } else {
        hayFoto = false
      }
    }
  }

  fun olvidarFoto() {
    synchronized(lock) { hayFoto = false }
  }

  /** Convierte un punto de la pantalla en (x, z) sobre el plano del ancla, o null. */
  fun puntoEnPlano(px: Float, py: Float): FloatArray? {
    synchronized(lock) {
      if (!hayFoto) return null
      val vp = FloatArray(16)
      val inv = FloatArray(16)
      val invA = FloatArray(16)
      Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
      if (!Matrix.invertM(inv, 0, vp, 0)) return null
      if (!Matrix.invertM(invA, 0, anchorM, 0)) return null
      val nx = 2f * px / vpW - 1f
      val ny = 1f - 2f * py / vpH
      val cerca = transformar(inv, floatArrayOf(nx, ny, -1f, 1f))
      val lejos = transformar(inv, floatArrayOf(nx, ny, 1f, 1f))
      val a = transformar(invA, cerca)
      val b = transformar(invA, lejos)
      val dy = b[1] - a[1]
      if (abs(dy) < 1e-7f) return null
      val t = -a[1] / dy
      if (t < 0f) return null
      return floatArrayOf(a[0] + t * (b[0] - a[0]), a[2] + t * (b[2] - a[2]))
    }
  }

  private fun transformar(m: FloatArray, v: FloatArray): FloatArray {
    val r = FloatArray(4)
    Matrix.multiplyMV(r, 0, m, 0, v, 0)
    val w = if (abs(r[3]) < 1e-12f) 1e-12f else r[3]
    return floatArrayOf(r[0] / w, r[1] / w, r[2] / w, 1f)
  }

  /** Matriz local de la imagen respecto al ancla. */
  fun matrizLocal(out: FloatArray) {
    synchronized(lock) {
      Matrix.setIdentityM(out, 0)
      Matrix.translateM(out, 0, tx, 0f, tz)
      Matrix.rotateM(out, 0, Math.toDegrees(theta.toDouble()).toFloat(), 0f, 1f, 0f)
      val sx = if (espejo) -anchoM else anchoM
      Matrix.scaleM(out, 0, sx, 1f, anchoM * aspecto)
    }
  }
}
