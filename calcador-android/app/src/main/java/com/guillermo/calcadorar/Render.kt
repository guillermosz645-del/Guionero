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
import kotlin.math.atan2
import kotlin.math.hypot

/** Dibuja la cámara, las superficies detectadas y la imagen anclada. Corre en el hilo de OpenGL. */
class Render(private val act: MainActivity, private val est: Estado) :
  SampleRender.Renderer, DefaultLifecycleObserver {

  companion object {
    private const val TAG = "CalcadorRender"
    // Cerca: 1 cm, para poder acercar el celular a pocos centímetros de la hoja.
    private const val Z_NEAR = 0.01f
    private const val Z_FAR = 30f
  }

  private lateinit var fondo: BackgroundRenderer
  private lateinit var planos: PlaneRenderer
  private lateinit var cuadro: Mesh
  private lateinit var shaderImg: Shader
  private var textura: Texture? = null
  private var texturaLista = false
  // Última imagen subida: si Android destruye el contexto de OpenGL, se vuelve a subir.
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
  private var anchoVp = 1
  private var altoVp = 1

  private val rotacion = DisplayRotationHelper(act)
  private var ultimoMensaje: String? = null

  private val session: Session?
    get() = act.sesion.session

  override fun onResume(owner: LifecycleOwner) {
    rotacion.onResume()
    nombresTexturaCamara = false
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

    if (est.recolocar) {
      est.recolocar = false
      ancla?.detach()
      ancla = null
      est.colocada = false
      est.olvidarFoto()
    }

    atenderToque(frame, camera)

    fondo.updateDisplayGeometry(frame)
    if (frame.timestamp != 0L) fondo.drawBackground(render)

    val a = ancla
    val anclaSigue = a != null && a.trackingState == TrackingState.TRACKING
    avisar(camera, session, a)

    if (camera.trackingState != TrackingState.TRACKING) return

    camera.getProjectionMatrix(proj, 0, Z_NEAR, Z_FAR)
    camera.getViewMatrix(view, 0)

    if (a == null || est.verSuperficie) {
      planos.drawPlanes(
        render,
        session.getAllTrackables(Plane::class.java),
        camera.displayOrientedPose,
        proj
      )
    }

    if (a != null && anclaSigue) {
      a.pose.toMatrix(anchorM, 0)
      est.guardarFoto(proj, view, anchorM, anchoVp, altoVp)
      if (texturaLista) {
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
    } else {
      est.olvidarFoto()
    }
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
    ancla = nueva
    est.colocada = true
    act.alColocar()
  }

  private fun avisar(camera: Camera, session: Session, a: Anchor?) {
    val hayPlano =
      session.getAllTrackables(Plane::class.java).any { it.trackingState == TrackingState.TRACKING }
    val (estado, pista) =
      when {
        camera.trackingState != TrackingState.TRACKING ->
          when (camera.trackingFailureReason) {
            TrackingFailureReason.INSUFFICIENT_FEATURES ->
              "Sin detalles a la vista" to
                "No veo textura. Aleja un poco el celular o enfoca algo con dibujo, la mesa o tus trazos."
            TrackingFailureReason.EXCESSIVE_MOTION ->
              "Muy rápido" to "Mueve el celular más despacio."
            TrackingFailureReason.INSUFFICIENT_LIGHT ->
              "Muy oscuro" to "Prende la luz o el flash."
            TrackingFailureReason.CAMERA_UNAVAILABLE ->
              "Cámara ocupada" to "Otra app está usando la cámara."
            TrackingFailureReason.BAD_STATE ->
              "Error de AR" to "Cierra y vuelve a abrir la app."
            else ->
              if (a == null) "Iniciando" to "Mueve el celular despacio sobre la mesa."
              else "Recuperando posición" to "Apunta de nuevo a la hoja y a la mesa."
          }
        a == null && !hayPlano ->
          "Buscando la mesa" to "Mueve el celular despacio, de lado a lado, sobre la mesa y la hoja."
        a == null -> "Mesa detectada" to "Toca la hoja donde quieres poner la imagen."
        a.trackingState != TrackingState.TRACKING ->
          "Recuperando posición" to "Apunta de nuevo a la hoja y a la mesa."
        else -> (if (est.fijada) "Anclada y fijada" else "Anclada") to null
      }
    val clave = estado + "|" + (pista ?: "")
    if (clave != ultimoMensaje) {
      ultimoMensaje = clave
      act.runOnUiThread { act.mostrarEstado(estado, pista) }
    }
  }
}
