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
import com.google.ar.core.Coordinates2d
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
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Dibuja la cámara y la imagen. Corre en el hilo de OpenGL.
 *
 * Modo AR (v4.2): el ancla es LA HOJA, no la mesa. Al tocarla se detectan sus 4 orillas; con ellas
 * se calcula el plano real de la hoja (aunque esté sobre una laptop, chueca o con cosas alrededor).
 * Cada cuadro se vuelven a medir las orillas que se vean y se corrige dónde está la hoja. ARCore
 * sigue el movimiento del celular entre medición y medición, el "modo cerca" (textura + giroscopio)
 * ayuda cuando ya no se ven orillas, y el tamaño real de la hoja se mide comparando el movimiento.
 *
 * Modos Fija y Pantalla: la imagen se queda quieta en la pantalla (sin AR).
 */
class Render(private val act: MainActivity, private val est: Estado) :
  SampleRender.Renderer, DefaultLifecycleObserver {

  companion object {
    private const val TAG = "CalcadorRender"
    private const val Z_NEAR = 0.01f
    private const val Z_FAR = 30f
    /** Más lejos que esto (m) el modo cerca no hace falta: se ahorra batería. */
    private const val LEJOS = 0.40
    /** Si ARCore se separa de las marcas más que esto por cuadro (promedio), no se le cree (m). */
    private const val DUDA_AR = 0.003
    /** Cuadros que se sostiene el dibujo con el giroscopio si se tapan las marcas y ARCore no es confiable. */
    private const val SOSTENER = 30
    /** Cuadros después de la última pose comprobada en que se pueden crear marcas con la pose de ARCore. */
    private const val CREAR_CON_AR = 90
    /** Cuadros que se intenta encontrar la hoja después de tocarla. */
    private const val CUADROS_BUSCAR = 16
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

  // ---- imagen de CPU (luminancia) del cuadro actual ----
  private var yBuf = ByteArray(0)
  private var imgW = 0
  private var imgH = 0
  private var imgStride = 0
  private var intr = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
  private var hayIntr = false

  // ---- modo cerca ----
  val cerca = RastreoCercano()
  private var rDevAnt: DoubleArray? = null
  private var rSensorCam: DoubleArray? = null
  private var rCamAnt: DoubleArray? = null
  // autoverificación del giroscopio contra ARCore
  private var errGiro = 0.0
  private var movGiro = 0.0
  private var muestrasGiro = 0
  var usarGiro = true
    private set
  var msCerca = 0.0
    private set
  private var msMarcas = 0.0

  // ---- marcas en la hoja (cruces de lápiz, tape, trazos) ----
  val marcas = RastreoMarcas()
  /** Última pose buena por marcas, la anterior y cuántos cuadros hace. */
  private var ultM: DoubleArray? = null
  private var antM: DoubleArray? = null
  private var edadM = 99
  /** Qué tanto se separa ARCore de las marcas (promedio por cuadro, m). En la grabación real, cerca
   * del papel blanco, ARCore "rastreaba" pero se fue 24 cm mientras el celular estaba quieto. */
  private var errAr = 0.0
  /** Giro acumulado desde la última pose por marcas (antes solo se usaba el del último cuadro). */
  private var giroDesdeM: DoubleArray? = null
  /** Cuadros desde la última pose comprobada (por marcas u orillas). */
  private var desdeComprobada = 999
  /** Última pose final, girada con el giroscopio mientras no haya medición (para reubicarse). */
  private var poseIner: DoubleArray? = null

  // ---- para el grabador de diagnóstico ----
  private var regSen: DoubleArray? = null
  private var regAncla: DoubleArray? = null
  private var regPose: DoubleArray? = null
  private var regFuente = "-"

  // ---- la hoja (orillas) ----
  private val ha = HojaAncla()
  /** El ancla es la hoja detectada por sus orillas (no una superficie de ARCore). */
  private var hoja = false
  private var buscar = 0
  private var toqueVista: FloatArray? = null
  private var semilla: DoubleArray? = null
  private var candidato: DoubleArray? = null
  private var cuadroN = 0L
  /** Cuadros de cámara nuevos (la pantalla va a 60 Hz y la cámara a 30). */
  private var nCam = 0L
  private var tsCamara = 0L
  private var dibujoAnt = false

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
    act.alCambiarVista(width, height)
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
    cuadroN++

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
      } catch (e: Exception) {
        Log.w(TAG, "update", e)
        return
      }

    when (est.modo) {
      Estado.PANTALLA -> {
        render.clear(null, 1f, 1f, 1f, 1f)
        dibujarEnPantalla(render, Estado.PANTALLA, true)
        avisarSinAR(Estado.PANTALLA)
        return
      }
      Estado.FIJA -> {
        fondo.updateDisplayGeometry(frame)
        if (frame.timestamp != 0L) fondo.drawBackground(render)
        dibujarEnPantalla(render, Estado.FIJA, false)
        avisarSinAR(Estado.FIJA)
        return
      }
    }

    // mismo cuadro de cámara que la vez pasada: se vuelve a dibujar igual, sin repetir el rastreo
    // (antes todo se calculaba dos veces por cuadro de cámara: el doble de trabajo para nada)
    val ts = frame.timestamp
    if (ts != 0L && ts == tsCamara) {
      fondo.updateDisplayGeometry(frame)
      fondo.drawBackground(render)
      if (est.verSuperficie && hayProyeccion && frame.camera.trackingState == TrackingState.TRACKING) {
        planos.drawPlanes(
          render,
          session.getAllTrackables(Plane::class.java),
          frame.camera.displayOrientedPose,
          proj
        )
      }
      if (dibujoAnt && texturaLista) {
        est.matrizLocal(local)
        Matrix.multiplyMM(model, 0, anchorM, 0, local, 0)
        Matrix.multiplyMM(mv, 0, view, 0, model, 0)
        Matrix.multiplyMM(mvp, 0, proj, 0, mv, 0)
        dibujarImagen(render, mvp, est.opacidad)
      }
      return
    }
    tsCamara = ts
    nCam++

    val camera = frame.camera
    val rastrea = camera.trackingState == TrackingState.TRACKING
    ha.estadoArcore(rastrea)

    if (est.recolocar) {
      est.recolocar = false
      act.grabador.evento("recolocar,$cuadroN")
      ancla?.detach()
      ancla = null
      est.colocada = false
      est.olvidarFoto()
      cerca.reiniciar()
      hoja = false
      ha.reiniciar()
      olvidarMarcas()
      buscar = 0
      candidato = null
    }
    est.toquePendiente?.let { t ->
      est.toquePendiente = null
      if (ancla == null) {
        toqueVista = t
        semilla = null
        candidato = null
        buscar = CUADROS_BUSCAR
      }
    }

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
      regSen = pSen
      rSensorCam = Geo.rot(Geo.componer(Geo.inversa(pSen), pFis))
    }
    val rDev = act.giro.rotacionEn(frame.timestamp)
    val rsc = rSensorCam
    val ant = rDevAnt
    var giro: DoubleArray? = null
    if (rDev != null && ant != null && rsc != null) giro = Geo.giroCamara(ant, rDev, rsc)
    rDevAnt = rDev
    verificarGiro(giro, if (rastrea) Geo.rot(pFis) else null)
    if (giro != null && usarGiro) giroDesdeM = giroDesdeM?.let { RastreoCercano.mul3(it, giro) } ?: giro
    val arDudoso = !ha.arcoreEstable || errAr > DUDA_AR

    // imagen de CPU: hace falta para buscar la hoja, seguir sus orillas o el modo cerca
    val grabando = act.grabador.activo
    val necesito = buscar > 0 || (ancla != null && (hoja || est.modoCerca)) || grabando
    val hayImagen = necesito && leerImagen(frame, camera)

    if (buscar > 0) buscarHoja(frame, camera, session, rastrea, pFis, hayImagen)

    val a = ancla
    var dibujar = false
    ha.buenos = 0
    regAncla = null
    regPose = null
    regFuente = "-"
    if (a != null) {
      val pAncla = pose12(a.pose)
      val anclaOk = a.trackingState == TrackingState.TRACKING
      if (hoja && rastrea && anclaOk && nCam % 30 == 0L) {
        val f = ha.revisarEscala(pAncla, pFis)
        if (f != 1.0) {
          est.escalar(f.toFloat())
          marcas.escalar(f)
          ultM?.let { for (i in 9..11) it[i] *= f }
          antM = null
          if (cerca.tienePose()) {
            val p = cerca.pose()
            for (i in 9..11) p[i] *= f
            cerca.fijarPose(p)
          }
        }
      }
      var pHoja = Geo.componer(pAncla, ha.corr)
      var ar: DoubleArray? =
        if (rastrea && anclaOk) Geo.glAVision(Geo.componer(Geo.inversa(pHoja), pFis)) else null

      // la última pose buena por marcas, girada con el giroscopio (por si ARCore no ayuda)
      val propagada = propagarMarcas(arDudoso)
      poseIner?.let { pi ->
        if (giro != null && usarGiro)
          poseIner = Geo.pose(RastreoCercano.mul3(Geo.rot(pi), giro), doubleArrayOf(pi[9], pi[10], pi[11]))
      }

      // orillas de la hoja: dónde está de verdad la hoja en este cuadro
      var poseBordes: DoubleArray? = null
      if (hoja && hayImagen && hayIntr) {
        val pred =
          ar ?: propagada ?: if (cerca.tienePose() && !cerca.perdido) cerca.pose() else null
        if (pred != null) {
          val (fx, fy, cx, cy) = intr.toList()
          poseBordes =
            ha.medir(
              yBuf, imgW, imgH, imgStride, fx, fy, cx, cy, pred,
              if (rastrea && anclaOk) pFis else null, pAncla
            )
          if (poseBordes != null && rastrea && anclaOk) {
            pHoja = Geo.componer(pAncla, ha.corr)
            ar = Geo.glAVision(Geo.componer(Geo.inversa(pHoja), pFis))
          }
        }
      }
      // marcas en el papel: la referencia más precisa, de lejos, de cerca y con el celular inclinado
      var poseMarcas: DoubleArray? = null
      if (hayImagen && hayIntr) {
        val (fx, fy, cx, cy) = intr.toList()
        val t0 = System.nanoTime()
        marcas.imagen(yBuf, imgW, imgH, imgStride, fx, fy, cx, cy)
        val radio = min(40.0, 16.0 + 6.0 * min(edadM, 4))
        // si ARCore no es confiable, se predice con el giroscopio desde la última pose por marcas
        val predM = poseBordes ?: if (arDudoso) (propagada ?: ar) else (ar ?: propagada)
        if (predM != null && marcas.total() > 0) poseMarcas = marcas.seguir(predM, radio)
        if (poseMarcas == null && propagada != null && marcas.total() > 0)
          poseMarcas = marcas.seguir(propagada, radio * 1.5)
        if (poseMarcas == null && edadM >= 3 && nCam % 3 == 0L) {
          // perdida de verdad (se tapó todo o ARCore brincó): relocalizar con el mapa de marcas
          val u = ultM
          val base =
            if (arDudoso && u != null && (propagada != null || ar == null || nCam % 6 == 0L))
              propagada ?: Geo.pose(Geo.rot(poseIner ?: u), doubleArrayOf(u[9], u[10], u[11]))
            else ar ?: propagada ?: poseIner
          if (base != null) poseMarcas = marcas.reubicar(base, 0.12)
        }
        if (poseMarcas == null) edadM++
        else {
          antM = if (edadM == 1) ultM else null
          ultM = poseMarcas
          edadM = 1
          giroDesdeM = null
          if (rastrea && anclaOk) {
            // si ARCore quedó lejos (brincó o se perdió) se corrige de golpe; si no, a medias
            val lejos = ar != null && Geo.distancia(ar, poseMarcas) > 0.01
            if (ar != null && marcas.usadas >= 12) errAr = 0.85 * errAr + 0.15 * min(0.05, Geo.distancia(ar, poseMarcas))
            ha.corregirMundo(poseMarcas, pFis, pAncla, if (lejos) 1.0 else 0.5)
            // tamaño real de la hoja con las marcas contra los metros de ARCore
            if (hoja && !lejos && !arDudoso && marcas.usadas >= 12) ha.escalaConMarcas(poseMarcas, pFis)
            pHoja = Geo.componer(pAncla, ha.corr)
            ar = Geo.glAVision(Geo.componer(Geo.inversa(pHoja), pFis))
          }
          cerca.fijarPose(poseMarcas)
        }
        val ms = (System.nanoTime() - t0) / 1e6
        msMarcas = if (msMarcas == 0.0) ms else 0.9 * msMarcas + 0.1 * ms
      }

      val alfaBordes = if (poseBordes != null) ha.alfa() else -1.0
      val ref = if (poseBordes != null) (ar ?: poseBordes) else ar

      // pose de la cámara respecto a la hoja (convención visión) que se usará para dibujar
      var pose: DoubleArray? = null
      if (poseMarcas != null) {
        pose = poseMarcas
      } else if (arDudoso && propagada != null) {
        pose = propagada // se taparon las marcas y ARCore no es confiable: se sostiene con el giroscopio
      } else if (edadM <= 20 && ar != null) {
        pose = ar // las marcas se taparon hace un momento: ARCore (recién corregido) sostiene
      } else if (est.modoCerca && cerca.confiable()) {
        if (ref != null && abs(ref[10]) > LEJOS && (poseBordes != null || ar != null)) {
          cerca.fijarPose(ref) // lejos: ARCore y las orillas bastan
        } else {
          procesarCerca(giro, ref, rastrea || poseBordes != null, alfaBordes, hayImagen)
        }
        if (cerca.tienePose() && !cerca.perdido) pose = cerca.pose()
      } else {
        pose = ref
      }

      if (pose != null) poseIner = pose.clone()
      regAncla = pAncla
      regPose = pose
      regFuente =
        when {
          pose == null -> "-"
          poseMarcas != null -> "marcas"
          arDudoso && propagada != null -> "giro_tras_marcas"
          edadM <= 20 && ar != null -> "arcore_tras_marcas"
          poseBordes != null -> "orillas"
          est.modoCerca && cerca.confiable() -> "cerca"
          else -> "arcore"
        }

      // el mapa de marcas aprende: confirma las nuevas y agrega más cuando la pose es confiable
      if (pose != null && hayImagen && hayIntr) {
        // solo con una pose comprobada este cuadro (marcas u orillas): con una pose dudosa las marcas
        // "fallarían" por culpa de la pose y se borrarían las buenas
        val confiable = poseMarcas != null || ha.buenos >= 3 || (!hoja && ar != null && !arDudoso)
        desdeComprobada = if (poseMarcas != null || ha.buenos >= 3) 0 else desdeComprobada + 1
        if (confiable || !arDudoso) marcas.confirmar(pose, confiable)
        // al acercarse desde lejos las cruces de lápiz eran muy chicas para volverse marcas y de cerca ya
        // no había pose comprobada para crearlas: ARCore (si es confiable y se comprobó hace poco) basta
        val conAr = !confiable && ar != null && !arDudoso && desdeComprobada <= CREAR_CON_AR
        val base = if (confiable) pose else if (conAr) ar else null
        if (base != null && nCam % 2 == 0L && marcas.usadas < 20)
          marcas.agregar(base, if (hoja) ha.W else Double.NaN, if (hoja) ha.H else Double.NaN, 6)
      }

      if (pose != null && hayProyeccion) {
        val mundoCam = Geo.componer(pHoja, Geo.visionAGl(pose))
        val pPant = pose12(camera.displayOrientedPose)
        val fisPant = Geo.componer(Geo.inversa(pFis), pPant)
        val v = Geo.matrizVista(mundoCam, fisPant)
        System.arraycopy(v, 0, view, 0, 16)
        val am = Geo.aColumnas(pHoja)
        System.arraycopy(am, 0, anchorM, 0, 16)
        est.guardarFoto(proj, view, anchorM, anchoVp, altoVp)
        dibujar = true
      } else {
        est.olvidarFoto()
      }
    }

    if (rastrea && est.verSuperficie) {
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
      dibujarImagen(render, mvp, est.opacidad)
    }

    dibujoAnt = dibujar
    if (grabando) registrar(frame, camera, rastrea, pFis, rDev, a != null, hayImagen)
    avisar(camera, a, dibujar)
  }

  /** Una línea del grabador de diagnóstico con todo lo de este cuadro. */
  private fun registrar(
    frame: Frame,
    camera: Camera,
    rastrea: Boolean,
    pFis: DoubleArray,
    rDev: DoubleArray?,
    hayAncla: Boolean,
    hayImagen: Boolean
  ) {
    val b = StringBuilder(1400)
    fun num(v: Double) = b.append(String.format(Locale.US, "%.7g", v)).append(',')
    fun arr(v: DoubleArray?, n: Int) {
      if (v == null) repeat(n) { b.append(',') } else for (i in 0 until n) num(v[i])
    }
    b.append(frame.timestamp).append(',').append(if (rastrea) 1 else 0).append(',')
    b.append(camera.trackingFailureReason.ordinal).append(',')
    if (hayIntr) for (i in 0..3) num(intr[i]) else repeat(4) { b.append(',') }
    b.append(imgW).append(',').append(imgH).append(',')
    arr(if (rastrea) pFis else null, 12)
    arr(if (rastrea) regSen else null, 12)
    arr(rDev, 9)
    b.append(if (hayAncla) 1 else 0).append(',')
    arr(regAncla, 12)
    arr(if (hayAncla) ha.corr else null, 12)
    b.append(if (hoja) 1 else 0).append(',')
    num(ha.W)
    num(ha.H)
    arr(regPose, 12)
    b.append(ha.buenos).append(',').append(marcas.usadas).append(',')
    b.append(marcas.confirmadas()).append(',').append(marcas.total()).append(',').append(edadM).append(',')
    num(msMarcas)
    num(msCerca)
    b.append(if (cerca.perdido) 1 else 0).append(',').append(if (usarGiro) 1 else 0).append(',')
    b.append(if (est.modoCerca) 1 else 0).append(',').append(regFuente)
    act.grabador.cuadro(
      cuadroN, if (hayImagen) yBuf else null, imgW, imgH, imgStride, b.toString()
    )
  }

  /** La última pose por marcas girada con el giroscopio (y su velocidad), si es reciente. */
  private fun propagarMarcas(dudoso: Boolean): DoubleArray? {
    val u = ultM ?: return null
    if (edadM > (if (dudoso) SOSTENER else 15)) return null
    var r = Geo.rot(u)
    val g = giroDesdeM
    if (g != null && usarGiro) r = RastreoCercano.mul3(r, g)
    val t = doubleArrayOf(u[9], u[10], u[11])
    val a = antM
    if (a != null && edadM == 1) for (i in 0..2) t[i] += 0.7 * (u[9 + i] - a[9 + i])
    return Geo.pose(r, t)
  }

  private fun olvidarMarcas() {
    marcas.reiniciar()
    desdeComprobada = 0
    giroDesdeM = null
    errAr = 0.0
    ultM = null
    antM = null
    edadM = 99
    poseIner = null
  }

  private fun dibujarImagen(render: SampleRender, m: FloatArray, opacidad: Float) {
    shaderImg
      .setMat4("u_ModelViewProjection", m)
      .setTexture("u_Texture", textura!!)
      .setFloat("u_Opacity", opacidad)
      .setInt("u_Mode", if (est.filtro == 1) 1 else 0)
      .setInt("u_Grid", if (est.cuadricula) 1 else 0)
    render.draw(cuadro, shaderImg)
  }

  // =====================================================================================
  // Modos sin AR
  // =====================================================================================

  /** La imagen en coordenadas de pantalla (píxeles, y hacia abajo). */
  private fun dibujarEnPantalla(render: SampleRender, m: Int, opaca: Boolean) {
    if (!texturaLista) return
    val p = est.enPantalla(m, anchoVp, altoVp)
    val asp: Float
    val espejo: Boolean
    synchronized(est.lock) {
      asp = est.aspecto
      espejo = est.espejo
    }
    val orto = FloatArray(16)
    Matrix.orthoM(orto, 0, 0f, anchoVp.toFloat(), altoVp.toFloat(), 0f, -1f, 1f)
    // el cuadro está acostado en (x, 0, z): se pasa a (x, z) de la pantalla
    val plano = FloatArray(16)
    plano[0] = 1f
    plano[9] = 1f
    plano[15] = 1f
    val m1 = FloatArray(16)
    Matrix.setIdentityM(m1, 0)
    Matrix.translateM(m1, 0, p[0], p[1], 0f)
    Matrix.rotateM(m1, 0, Math.toDegrees(p[3].toDouble()).toFloat(), 0f, 0f, 1f)
    Matrix.scaleM(m1, 0, if (espejo) -p[2] else p[2], p[2] * asp, 1f)
    val m2 = FloatArray(16)
    Matrix.multiplyMM(m2, 0, m1, 0, plano, 0)
    Matrix.multiplyMM(mvp, 0, orto, 0, m2, 0)
    dibujarImagen(render, mvp, if (opaca) 1f else est.opacidad)
  }

  private fun avisarSinAR(m: Int) {
    publicar(if (m == Estado.FIJA) "Fija: la imagen no se mueve" else "Pantalla: calca encima", null)
  }

  // =====================================================================================
  // Imagen de CPU
  // =====================================================================================

  /** Copia la luminancia de la imagen de CPU de ARCore (640x480) y sus intrínsecos. */
  private fun leerImagen(frame: Frame, camera: Camera): Boolean {
    try {
      val ci = camera.imageIntrinsics
      val f = ci.focalLength
      val c = ci.principalPoint
      if (f[0] > 0f) {
        intr = doubleArrayOf(f[0].toDouble(), f[1].toDouble(), c[0].toDouble(), c[1].toDouble())
        hayIntr = true
      }
    } catch (e: Exception) {}
    if (!hayIntr) return false
    val img =
      (try {
        frame.acquireCameraImage()
      } catch (e: Exception) {
        null
      }) ?: return false
    return try {
      val plano = img.planes[0]
      val buf = plano.buffer
      val stride = plano.rowStride
      val w = img.width
      val h = img.height
      val necesito = stride * h
      if (yBuf.size < necesito) yBuf = ByteArray(necesito)
      buf.rewind()
      buf.get(yBuf, 0, minOf(buf.remaining(), necesito))
      imgW = w
      imgH = h
      imgStride = stride
      true
    } catch (e: Exception) {
      Log.w(TAG, "imagen de CPU", e)
      false
    } finally {
      img.close()
    }
  }

  /** Corre el rastreador de cerca con la imagen ya leída. */
  private fun procesarCerca(
    giro: DoubleArray?,
    ref: DoubleArray?,
    refBueno: Boolean,
    alfaExterno: Double,
    hayImagen: Boolean
  ) {
    if (!hayImagen || !hayIntr) return
    try {
      val t0 = System.nanoTime()
      cerca.procesar(
        yBuf, imgW, imgH, imgStride, intr[0], intr[1], intr[2], intr[3],
        if (usarGiro) giro else null, ref, refBueno, alfaExterno
      )
      val ms = (System.nanoTime() - t0) / 1e6
      msCerca = if (msCerca == 0.0) ms else 0.9 * msCerca + 0.1 * ms
    } catch (e: Exception) {
      Log.w(TAG, "modo cerca", e)
    }
  }

  // =====================================================================================
  // La hoja: colocación y seguimiento por sus orillas
  // =====================================================================================

  /** Tras un toque: busca la hoja que contiene el punto tocado durante unos cuadros. */
  private fun buscarHoja(
    frame: Frame,
    camera: Camera,
    session: Session,
    rastrea: Boolean,
    pFis: DoubleArray,
    hayImagen: Boolean
  ) {
    val t = toqueVista ?: run { buscar = 0; return }
    if (!rastrea) {
      // sin ARCore no se puede anclar todavía: se espera sin gastar intentos (con límite)
      if (nCam % 4 == 0L) buscar--
      if (buscar <= 0) act.aviso("Mueve un poco el celular para que arranque la AR y vuelve a tocar la hoja.")
      return
    }
    if (!hayImagen) { buscar--; return }
    if (semilla == null) {
      val out = FloatArray(2)
      try {
        frame.transformCoordinates2d(Coordinates2d.VIEW, t, Coordinates2d.IMAGE_PIXELS, out)
        semilla = doubleArrayOf(out[0].toDouble(), out[1].toDouble())
        act.grabador.evento("toque,$cuadroN,${t[0]},${t[1]},${out[0]},${out[1]}")
      } catch (e: Exception) {
        semilla = doubleArrayOf(imgW / 2.0, imgH / 2.0)
      }
    }
    buscar--
    // la detección completa es pesada: se intenta un cuadro sí y otro no
    if (buscar % 2 == 1 && buscar > 0) return
    val s = semilla!!
    ha.rast.imagen(yBuf, imgW, imgH, imgStride)
    val r = ha.rast.detectar(s[0], s[1])
    if (r != null) {
      val c = candidato
      val segura = r.calidad > 0.85 && r.minLado > 0.6
      val repetida =
        c != null &&
          RastreoHoja.distMedia(RastreoHoja.ordenar(r.q, c), c) < 0.04 * RastreoHoja.diagonal(c)
      if (segura || repetida) {
        if (colocarEnHoja(r.q, frame, camera, session, pFis)) {
          buscar = 0
          return
        }
      }
      candidato = r.q
    }
    if (buscar <= 0) colocarEnSuperficie(frame, camera, t)
  }

  /** Coloca el ancla en la hoja detectada. */
  private fun colocarEnHoja(
    q: DoubleArray,
    frame: Frame,
    camera: Camera,
    session: Session,
    pFis: DoubleArray
  ): Boolean {
    val (fx, fy, cx, cy) = intr.toList()
    val t = toqueVista
    val s = semilla ?: doubleArrayOf(imgW / 2.0, imgH / 2.0)
    // distancia que da ARCore en el punto tocado (aunque sea la de la mesa, sirve para empezar)
    val dist =
      if (t == null) -1.0
      else
        try {
          frame.hitTest(t[0], t[1]).firstOrNull()?.distance?.toDouble() ?: -1.0
        } catch (e: Exception) {
          -1.0
        }
    val tcp = ha.colocar(q, fx, fy, cx, cy, s[0], s[1], dist) ?: return false
    act.grabador.evento(
      "coloca_hoja,$cuadroN,$dist,${s[0]},${s[1]},${ha.W},${ha.H}," +
        q.joinToString(",") { String.format(Locale.US, "%.3f", it) }
    )
    val tws = Geo.componer(Geo.glAVision(pFis), tcp)
    val nueva =
      try {
        val qt = Geo.cuaternion(Geo.rot(tws))
        session.createAnchor(
          Pose(floatArrayOf(tws[9].toFloat(), tws[10].toFloat(), tws[11].toFloat()), qt)
        )
      } catch (e: Exception) {
        Log.w(TAG, "ancla", e)
        return false
      }
    hoja = true

    // la imagen: "arriba" = arriba de la pantalla, alineada con las orillas y del tamaño de la hoja
    val theta0 = anguloArriba(nueva, camera)
    val k = Math.round(theta0 / (PI / 2)).toInt()
    val theta = (k * PI / 2).toFloat()
    val asImg = synchronized(est.lock) { est.aspecto }
    val ajuste =
      if (k % 2 == 0) min(ha.W, ha.H / asImg) else min(ha.H, ha.W / asImg)
    synchronized(est.lock) {
      est.tx = 0f
      est.tz = 0f
      est.theta = theta
      est.anchoM = (0.92 * ajuste).toFloat()
    }
    cerca.reiniciar()
    olvidarMarcas()
    val (fx2, fy2, cx2, cy2) = intr.toList()
    marcas.imagen(yBuf, imgW, imgH, imgStride, fx2, fy2, cx2, cy2)
    marcas.agregar(Geo.inversa(tcp), ha.W, ha.H, 30)
    ancla = nueva
    est.colocada = true
    act.alColocar()
    act.aviso(
      "Hoja de ${(ha.W * 100).roundToInt()} × ${(ha.H * 100).roundToInt()} cm. Tip: haz cruces (+) con lápiz repartidas en la hoja; así no se pierde al inclinar ni al acercarte."
    )
    return true
  }

  /** Sin orillas: se ancla a la superficie de ARCore, como antes. */
  private fun colocarEnSuperficie(frame: Frame, camera: Camera, t: FloatArray) {
    if (ancla != null) return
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
      act.aviso("No encontré la hoja. Aléjate hasta que se vean sus 4 orillas y vuelve a tocarla.")
      return
    }
    val nueva = hit.createAnchor()
    act.grabador.evento("coloca_superficie,$cuadroN")
    val theta = anguloArriba(nueva, camera)
    synchronized(est.lock) {
      est.tx = 0f
      est.tz = 0f
      est.theta = theta
    }
    hoja = false
    ha.reiniciar()
    cerca.reiniciar()
    olvidarMarcas()
    ancla = nueva
    est.colocada = true
    act.alColocar()
    act.aviso("No vi las 4 orillas: la anclé a la superficie. Para más precisión aléjate, toca Recolocar y luego la hoja.")
  }

  /** Giro (alrededor de la normal) para que "arriba" de la imagen sea arriba de la pantalla. */
  private fun anguloArriba(a: Anchor, camera: Camera): Float {
    val m = FloatArray(16)
    val inv = FloatArray(16)
    a.pose.toMatrix(m, 0)
    Matrix.invertM(inv, 0, m, 0)
    val arriba = camera.displayOrientedPose.yAxis
    val loc = FloatArray(4)
    Matrix.multiplyMV(loc, 0, inv, 0, floatArrayOf(arriba[0], arriba[1], arriba[2], 0f), 0)
    return if (hypot(loc[0], loc[2]) > 1e-3f) atan2(-loc[0], -loc[2]) else 0f
  }

  // =====================================================================================
  // Giroscopio y avisos
  // =====================================================================================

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

  private fun avisar(camera: Camera, a: Anchor?, dibujando: Boolean) {
    val rastrea = camera.trackingState == TrackingState.TRACKING
    val cercaActivo = est.modoCerca && cerca.confiable()
    val detalle =
      buildString {
        if (hoja) append(" · orillas ${ha.buenos}/4")
        if (marcas.total() > 0) append(" · marcas ${marcas.usadas}/${marcas.confirmadas()} · ${msMarcas.roundToInt()} ms")
        if (act.grabador.activo)
          append(" · ● REC ${act.grabador.segundos()} s ${act.grabador.bytes / 1_000_000} MB")
        if (cercaActivo && (cerca.modo == 2 || cerca.modo == 3))
          append(" · cerca ${cerca.parchesBuenos}/9 · ${msCerca.roundToInt()} ms")
      }
    val (estado, pista) =
      when {
        buscar > 0 -> "Buscando la hoja…" to "Que se vean sus 4 orillas."
        a != null && cercaActivo && cerca.perdido ->
          "Me perdí" to
            "Aleja un poco el celular hasta que se vea una orilla de la hoja, o regresa a donde estabas."
        a != null && dibujando -> {
          val base =
            when {
              !rastrea -> "Modo cerca"
              hoja && est.fijada -> "En la hoja y fijada"
              hoja -> "En la hoja"
              est.fijada -> "Anclada y fijada"
              else -> "Anclada a la superficie"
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
                "No veo textura. Aleja un poco el celular para que se vea la hoja y lo de alrededor."
            TrackingFailureReason.EXCESSIVE_MOTION ->
              "Muy rápido" to "Mueve el celular más despacio."
            TrackingFailureReason.INSUFFICIENT_LIGHT ->
              "Muy oscuro" to "Prende la luz o el flash."
            TrackingFailureReason.CAMERA_UNAVAILABLE ->
              "Cámara ocupada" to "Otra app está usando la cámara."
            TrackingFailureReason.BAD_STATE -> "Error de AR" to "Cierra y vuelve a abrir la app."
            else ->
              if (a == null) "Iniciando" to "Mueve el celular despacio sobre la hoja."
              else "Recuperando posición" to "Apunta de nuevo a la hoja."
          }
        a == null -> "Listo" to "Aléjate hasta que se vea toda la hoja y tócala."
        else -> "Recuperando posición" to "Apunta de nuevo a la hoja."
      }
    publicar(estado, pista)
  }

  private fun publicar(estado: String, pista: String?) {
    // el detalle cambia seguido: se actualiza como mucho 2 veces por segundo
    val clave = estado.substringBefore(" · ") + "|" + (pista ?: "")
    val ahora = System.currentTimeMillis()
    if (clave != ultimoMensaje || ahora - ultimoAviso > 500) {
      ultimoMensaje = clave
      ultimoAviso = ahora
      act.runOnUiThread { act.mostrarEstado(estado, pista) }
    }
  }
}
