package com.guillermo.calcadorar

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.google.ar.core.Anchor
import com.google.ar.core.Camera
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.examples.java.common.helpers.DisplayRotationHelper
import com.google.ar.core.examples.java.common.samplerender.Mesh
import com.google.ar.core.examples.java.common.samplerender.SampleRender
import com.google.ar.core.examples.java.common.samplerender.Shader
import com.google.ar.core.examples.java.common.samplerender.Texture
import com.google.ar.core.examples.java.common.samplerender.VertexBuffer
import com.google.ar.core.examples.java.common.samplerender.arcore.BackgroundRenderer
import com.google.ar.core.examples.java.common.samplerender.arcore.PlaneRenderer
import com.google.ar.core.exceptions.CameraNotAvailableException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Dibuja la cámara, las superficies y la imagen anclada. Corre en el hilo de OpenGL.
 *
 * De lejos manda ARCore. De cerca manda el "modo cerca" (RastreoCercano): ratón óptico sobre la
 * textura de la hoja + giroscopio, con ARCore corrigiendo despacio (filtro complementario).
 */
class Render(private val act: MainActivity, private val est: Estado) :
  SampleRender.Renderer, DefaultLifecycleObserver {

  companion object {
    private const val TAG = "CalcadorRender"
    private const val Z_NEAR = 0.01f
    private const val Z_FAR = 30f
    /** Más lejos que esto (m) el modo cerca no hace falta: se ahorra batería. */
    private const val LEJOS = 0.40
  }

  private lateinit var fondo: BackgroundRenderer
  private lateinit var planos: PlaneRenderer
  private lateinit var cuadro: Mesh
  private lateinit var shaderImg: Shader
  private var textura: Texture? = null
  private var texturaLista = false
  private var ultimoBitmap: Bitmap? = null
  private var nombresTexturaCamara = false

  private var ancla: Anchor? = null

  private val proj = FloatArray(16)
  private val view = FloatArray(16)
  private val anchorM = FloatArray(16)
  private val local = FloatArray(16)
  private val model = FloatArray(16)
  private val mv = FloatArray(16)
  private val mvp = FloatArray(16)
  private val tmp16 = FloatArray(16)
  private var anchoVp = 1
  private var altoVp = 1
  private var hayProyeccion = false

  private val rotacion = DisplayRotationHelper(act)
  private var ultimoMensaje: String? = null
  private var ultimoAviso = 0L

  // ---- modo cerca ----
  val cerca = RastreoCercano()
  private var yBuf = ByteArray(0)
  private var rDevAnt: DoubleArray? = null
  private var rSensorCam: DoubleArray? = null
  private var rCamAnt: DoubleArray? = null
  private var intr = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
  private var hayIntr = false
  // autoverificación del giroscopio contra ARCore
  private var errGiro = 0.0
  private var movGiro = 0.0
  private var muestrasGiro = 0
  var usarGiro = true
    private set
  var msCerca = 0.0
    private set

  private val session: Session?
    get() = act.sesion.session

  override fun onResume(owner: LifecycleOwner) {
    rotacion.onResume()
    nombresTexturaCamara = false
    rDevAnt = null
  }

  override fun onPause(owner: LifecycleOwner) {
    rotacion.onPause()
  }

  override fun onSurfaceCreated(render: SampleRender) {
    try {
      fondo = BackgroundRenderer(render)
      fondo.setUseDepthVisualization(render, false)
      fondo.setUseOcclusion(render, false)
      planos = PlaneRenderer(render)
      cuadro = crearCuadro(render)
      shaderImg =
        Shader.createFromAssets(render, "shaders/image.vert", "shaders/image.frag", null)
          .setDepthTest(false)
          .setDepthWrite(false)
          .setCullFace(false)
          .setBlend(Shader.BlendFactor.ONE, Shader.BlendFactor.ONE_MINUS_SRC_ALPHA)
      textura = Texture(render, Texture.Target.TEXTURE_2D, Texture.WrapMode.CLAMP_TO_EDGE, true)
      texturaLista = false
      if (est.bitmapPendiente == null) est.bitmapPendiente = ultimoBitmap
    } catch (e: IOException) {
      Log.e(TAG, "No se pudo leer un archivo interno", e)
      act.mostrarError("No se pudo leer un archivo interno: $e")
    }
  }

  private fun crearCuadro(render: SampleRender): Mesh {
    // Tira de 2 triángulos acostada en el plano (y = 0). -z es "arriba" de la imagen.
    val pos = floatArrayOf(-0.5f, 0f, -0.5f, 0.5f, 0f, -0.5f, -0.5f, 0f, 0.5f, 0.5f, 0f, 0.5f)
    val uv = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
    val vbPos = VertexBuffer(render, 3, buffer(pos))
    val vbUv = VertexBuffer(render, 2, buffer(uv))
    return Mesh(render, Mesh.PrimitiveMode.TRIANGLE_STRIP, null, arrayOf(vbPos, vbUv))
  }

  private fun buffer(v: FloatArray): FloatBuffer =
    ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
      put(v)
      position(0)
    }

  override fun onSurfaceChanged(render: SampleRender, width: Int, height: Int) {
    rotacion.onSurfaceChanged(width, height)
    anchoVp = width
    altoVp = height
  }

  private fun subirTextura(bmp: Bitmap) {
    val t = textura ?: return
    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t.textureId)
    GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
    GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    texturaLista = true
    ultimoBitmap = bmp
    synchronized(est.lock) { est.aspecto = bmp.height.toFloat() / bmp.width.toFloat() }
  }

  private fun pose12(p: Pose): DoubleArray {
    p.toMatrix(tmp16, 0)
    return Geo.desdeColumnas(tmp16)
  }

  override fun onDrawFrame(render: SampleRender) {
    val session = session ?: return

    est.bitmapPendiente?.let {
      est.bitmapPendiente = null
      subirTextura(it)
    }
    if (!nombresTexturaCamara) {
      session.setCameraTextureNames(intArrayOf(fondo.cameraColorTexture.textureId))
      nombresTexturaCamara = true
    }
    rotacion.updateSessionIfNeeded(session)

    val frame =
      try {
        session.update()
      } catch (e: CameraNotAvailableException) {
        act.mostrarError("La cámara no está disponible. Cierra otras apps que la usen.")
        return
      }
    val camera = frame.camera
    val rastrea = camera.trackingState == TrackingState.TRACKING

    if (est.recolocar) {
      est.recolocar = false
      ancla?.detach()
      ancla = null
      est.colocada = false
      est.olvidarFoto()
      cerca.reiniciar()
    }
    atenderToque(frame, camera)

    fondo.updateDisplayGeometry(frame)
    if (frame.timestamp != 0L) fondo.drawBackground(render)

    if (rastrea) {
      camera.getProjectionMatrix(proj, 0, Z_NEAR, Z_FAR)
      hayProyeccion = true
    }

    // giro del celular entre cuadros (sensor) y extrínseca sensor <- cámara (de ARCore)
    val pFis = pose12(camera.pose)
    if (rastrea) {
      val pSen = pose12(frame.androidSensorPose)
      rSensorCam = Geo.rot(Geo.componer(Geo.inversa(pSen), pFis))
    }
    val rDev = act.giro.rotacionEn(frame.timestamp)
    val rsc = rSensorCam
    val ant = rDevAnt
    var giro: DoubleArray? = null
    if (rDev != null && ant != null && rsc != null) giro = Geo.giroCamara(ant, rDev, rsc)
    rDevAnt = rDev
    verificarGiro(giro, if (rastrea) Geo.rot(pFis) else null)

    val a = ancla
    var dibujar = false
    if (a != null) {
      val pAncla = pose12(a.pose)
      val anclaOk = a.trackingState == TrackingState.TRACKING
      val ar: DoubleArray? =
        if (rastrea && anclaOk) Geo.glAVision(Geo.componer(Geo.inversa(pAncla), pFis)) else null

      // pose de la cámara respecto al ancla (convención visión) que se usará para dibujar
      var pose: DoubleArray? = null
      if (est.modoCerca && cerca.confiable()) {
        if (ar != null && abs(ar[10]) > LEJOS) {
          cerca.fijarPose(ar) // lejos: ARCore basta
        } else {
          procesarCerca(frame, camera, giro, ar, rastrea)
        }
        if (cerca.tienePose() && !cerca.perdido) pose = cerca.pose()
      } else {
        pose = ar
      }

      if (pose != null && hayProyeccion) {
        val mundoCam = Geo.componer(pAncla, Geo.visionAGl(pose))
        val pPant = pose12(camera.displayOrientedPose)
        val fisPant = Geo.componer(Geo.inversa(pFis), pPant)
        val v = Geo.matrizVista(mundoCam, fisPant)
        System.arraycopy(v, 0, view, 0, 16)
        a.pose.toMatrix(anchorM, 0)
        est.guardarFoto(proj, view, anchorM, anchoVp, altoVp)
        dibujar = true
      } else {
        est.olvidarFoto()
      }
    }

    if (rastrea && (a == null || est.verSuperficie)) {
      planos.drawPlanes(
        render,
        session.getAllTrackables(Plane::class.java),
        camera.displayOrientedPose,
        proj
      )
    }

    if (dibujar && texturaLista) {
      est.matrizLocal(local)
      Matrix.multiplyMM(model, 0, anchorM, 0, local, 0)
      Matrix.multiplyMM(mv, 0, view, 0, model, 0)
      Matrix.multiplyMM(mvp, 0, proj, 0, mv, 0)
      shaderImg
        .setMat4("u_ModelViewProjection", mvp)
        .setTexture("u_Texture", textura!!)
        .setFloat("u_Opacity", est.opacidad)
        .setInt("u_Mode", if (est.filtro == 1) 1 else 0)
        .setInt("u_Grid", if (est.cuadricula) 1 else 0)
      render.draw(cuadro, shaderImg)
    }

    avisar(camera, session, a, dibujar)
  }

  /** Toma la luminancia de la imagen de CPU de ARCore y corre el rastreador de cerca. */
  private fun procesarCerca(
    frame: Frame,
    camera: Camera,
    giro: DoubleArray?,
    ar: DoubleArray?,
    rastrea: Boolean
  ) {
    try {
      val ci = camera.imageIntrinsics
      val f = ci.focalLength
      val c = ci.principalPoint
      if (f[0] > 0f) {
        intr = doubleArrayOf(f[0].toDouble(), f[1].toDouble(), c[0].toDouble(), c[1].toDouble())
        hayIntr = true
      }
    } catch (e: Exception) {}
    if (!hayIntr) return
    val img =
      (try {
        frame.acquireCameraImage()
      } catch (e: Exception) {
        null
      }) ?: return
    try {
      val plano = img.planes[0]
      val buf = plano.buffer
      val stride = plano.rowStride
      val w = img.width
      val h = img.height
      val necesito = stride * h
      if (yBuf.size < necesito) yBuf = ByteArray(necesito)
      buf.rewind()
      buf.get(yBuf, 0, minOf(buf.remaining(), necesito))
      val t0 = System.nanoTime()
      cerca.procesar(
        yBuf, w, h, stride, intr[0], intr[1], intr[2], intr[3],
        if (usarGiro) giro else null, ar, rastrea
      )
      val ms = (System.nanoTime() - t0) / 1e6
      msCerca = if (msCerca == 0.0) ms else 0.9 * msCerca + 0.1 * ms
    } catch (e: Exception) {
      Log.w(TAG, "modo cerca", e)
    } finally {
      img.close()
    }
  }

  /**
   * Si el giro que da el sensor no cuadra con el de ARCore (relojes o ejes distintos en algún
   * celular), se deja de usar y el modo cerca trabaja solo con la imagen.
   */
  private fun verificarGiro(giro: DoubleArray?, rCam: DoubleArray?) {
    val antC = rCamAnt
    if (giro != null && rCam != null && antC != null && muestrasGiro < 400) {
      val rel = Geo.giroRelativoGl(antC, rCam)
      val mov = Geo.angulo(Geo.identidad(), rel)
      if (mov > 0.4) {
        val e = Geo.angulo(giro, rel)
        errGiro = if (muestrasGiro == 0) e else 0.9 * errGiro + 0.1 * e
        movGiro = if (muestrasGiro == 0) mov else 0.9 * movGiro + 0.1 * mov
        muestrasGiro++
        if (muestrasGiro >= 30 && errGiro > 0.5 * movGiro) usarGiro = false
      }
    }
    rCamAnt = rCam
  }

  /** Coloca la imagen donde el usuario tocó: sobre una superficie detectada. */
  private fun atenderToque(frame: Frame, camera: Camera) {
    val t = est.toquePendiente ?: return
    est.toquePendiente = null
    if (camera.trackingState != TrackingState.TRACKING || ancla != null) return
    val hit =
      frame.hitTest(t[0], t[1]).firstOrNull { h ->
        when (val tr = h.trackable) {
          is Plane ->
            tr.isPoseInPolygon(h.hitPose) &&
              PlaneRenderer.calculateDistanceToPlane(h.hitPose, camera.pose) > 0
          is Point -> tr.orientationMode == Point.OrientationMode.ESTIMATED_SURFACE_NORMAL
          else -> false
        }
      }
    if (hit == null) {
      act.aviso("Ahí todavía no detecto la superficie. Mueve el celular despacio y vuelve a tocar.")
      return
    }
    val nueva = hit.createAnchor()
    // "Arriba" de la imagen = "arriba" de la pantalla, proyectado sobre el plano.
    val m = FloatArray(16)
    val inv = FloatArray(16)
    nueva.pose.toMatrix(m, 0)
    Matrix.invertM(inv, 0, m, 0)
    val arriba = camera.displayOrientedPose.yAxis
    val loc = FloatArray(4)
    Matrix.multiplyMV(loc, 0, inv, 0, floatArrayOf(arriba[0], arriba[1], arriba[2], 0f), 0)
    var theta = 0f
    if (hypot(loc[0], loc[2]) > 1e-3f) theta = atan2(-loc[0], -loc[2])
    synchronized(est.lock) {
      est.tx = 0f
      est.tz = 0f
      est.theta = theta
    }
    cerca.reiniciar()
    ancla = nueva
    est.colocada = true
    act.alColocar()
  }

  private fun avisar(camera: Camera, session: Session, a: Anchor?, dibujando: Boolean) {
    val rastrea = camera.trackingState == TrackingState.TRACKING
    val cercaActivo = est.modoCerca && cerca.confiable()
    val detalle =
      if (cercaActivo && (cerca.modo == 2 || cerca.modo == 3))
        " · cerca ${cerca.parchesBuenos}/9 · ${msCerca.roundToInt()} ms"
      else ""
    val (estado, pista) =
      when {
        a != null && cercaActivo && cerca.perdido ->
          "Me perdí" to
            "Aleja un poco el celular para que vuelva a ubicar la hoja, o regresa a donde estabas."
        a != null && dibujando -> {
          val base =
            when {
              !rastrea -> "Modo cerca"
              cercaActivo && cerca.modo == 2 -> "Anclada · modo cerca"
              est.fijada -> "Anclada y fijada"
              else -> "Anclada"
            }
          val extra =
            when {
              est.modoCerca && !cerca.confiable() -> " (modo cerca apagado: no cuadró)"
              est.modoCerca && !usarGiro -> " (sin giroscopio)"
              else -> ""
            }
          (base + extra + detalle) to null
        }
        !rastrea ->
          when (camera.trackingFailureReason) {
            TrackingFailureReason.INSUFFICIENT_FEATURES ->
              "Sin detalles a la vista" to
                "No veo textura. Aleja un poco el celular o enfoca la mesa o tus trazos."
            TrackingFailureReason.EXCESSIVE_MOTION ->
              "Muy rápido" to "Mueve el celular más despacio."
            TrackingFailureReason.INSUFFICIENT_LIGHT ->
              "Muy oscuro" to "Prende la luz o el flash."
            TrackingFailureReason.CAMERA_UNAVAILABLE ->
              "Cámara ocupada" to "Otra app está usando la cámara."
            TrackingFailureReason.BAD_STATE -> "Error de AR" to "Cierra y vuelve a abrir la app."
            else ->
              if (a == null) "Iniciando" to "Mueve el celular despacio sobre la mesa."
              else "Recuperando posición" to "Apunta de nuevo a la hoja y a la mesa."
          }
        a == null &&
          session.getAllTrackables(Plane::class.java).none {
            it.trackingState == TrackingState.TRACKING
          } ->
          "Buscando la mesa" to
            "Mueve el celular despacio, de lado a lado, sobre la mesa y la hoja."
        a == null -> "Mesa detectada" to "Toca la hoja donde quieres poner la imagen."
        else -> "Recuperando posición" to "Apunta de nuevo a la hoja y a la mesa."
      }
    // el detalle de ms cambia seguido: se actualiza como mucho 2 veces por segundo
    val clave = estado.substringBefore(" · cerca") + "|" + (pista ?: "")
    val ahora = System.currentTimeMillis()
    if (clave != ultimoMensaje || ahora - ultimoAviso > 500) {
      ultimoMensaje = clave
      ultimoAviso = ahora
      act.runOnUiThread { act.mostrarEstado(estado, pista) }
    }
  }
}
