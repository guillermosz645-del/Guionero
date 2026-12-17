package com.guillermo.calcadorar

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.examples.java.common.helpers.CameraPermissionHelper
import com.google.ar.core.examples.java.common.helpers.FullScreenHelper
import com.google.ar.core.examples.java.common.samplerender.SampleRender
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.UnavailableApkTooOldException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableSdkTooOldException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import kotlin.concurrent.thread
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

class MainActivity : AppCompatActivity() {
  companion object {
    private const val TAG = "Calcador"
    private const val MIN_CM = 3f
    private const val MAX_CM = 80f
  }

  val est = Estado()
  lateinit var sesion: SesionAR
  private lateinit var render: Render

  private lateinit var surface: GLSurfaceView
  private lateinit var txtEstado: TextView
  private lateinit var txtPista: TextView
  private lateinit var panel: View
  private lateinit var top: View
  private lateinit var btnMostrar: Button
  private lateinit var sbOpacidad: SeekBar
  private lateinit var sbTam: SeekBar
  private lateinit var sbGiro: SeekBar
  private lateinit var txtOpacidad: TextView
  private lateinit var txtTam: TextView
  private lateinit var txtGiro: TextView
  private lateinit var btnFiltro: Button
  private lateinit var btnEspejo: Button
  private lateinit var btnCuadricula: Button
  private lateinit var btnFijar: Button
  private lateinit var btnSuperficie: Button
  private lateinit var btnFlash: Button

  private var configCamaraElegida = false
  private var original: Bitmap? = null
  private var lineas: Bitmap? = null

  private val prefs by lazy { getSharedPreferences("calcador", Context.MODE_PRIVATE) }

  private val elegirImagen =
    registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
      if (uri != null) cargarImagen(uri)
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

    sesion = SesionAR(this)
    sesion.alError = { e ->
      val m =
        when (e) {
          is UnavailableUserDeclinedInstallationException ->
            "Instala \"Servicios de Google Play para RA\" para usar la app."
          is UnavailableApkTooOldException ->
            "Actualiza \"Servicios de Google Play para RA\" en Play Store."
          is UnavailableSdkTooOldException -> "Esta versión de la app es vieja, actualízala."
          is UnavailableDeviceNotCompatibleException -> "Este celular no es compatible con ARCore."
          is CameraNotAvailableException -> "La cámara no está disponible. Reinicia la app."
          else -> "No se pudo iniciar la AR: $e"
        }
      Log.e(TAG, "ARCore", e)
      mostrarError(m)
    }
    sesion.antesDeReanudar = ::configurar
    lifecycle.addObserver(sesion)

    render = Render(this, est)
    lifecycle.addObserver(render)

    setContentView(R.layout.activity_main)
    surface = findViewById(R.id.surfaceview)
    SampleRender(surface, render, assets)
    lifecycle.addObserver(
      object : androidx.lifecycle.DefaultLifecycleObserver {
        override fun onResume(owner: androidx.lifecycle.LifecycleOwner) = surface.onResume()
        override fun onPause(owner: androidx.lifecycle.LifecycleOwner) = surface.onPause()
      }
    )

    enlazarUI()
    restaurarAjustes()
    cargarImagenInicial()
  }

  // ---------------- ARCore ----------------

  /** Autoenfoque, flash, superficies horizontales y verticales, y la mejor cámara disponible. */
  fun configurar(session: Session) {
    if (!configCamaraElegida) {
      configCamaraElegida = true
      try {
        val filtro =
          CameraConfigFilter(session).setFacingDirection(CameraConfig.FacingDirection.BACK)
        val lista = session.getSupportedCameraConfigs(filtro)
        // Prioridad: textura más grande (más nitidez de cerca) y luego 60 fps.
        val mejor =
          lista.maxWithOrNull(
            compareBy<CameraConfig>(
              { it.textureSize.width * it.textureSize.height },
              { it.fpsRange.upper }
            )
          )
        if (mejor != null) session.setCameraConfig(mejor)
      } catch (e: Exception) {
        Log.w(TAG, "No se pudo elegir la configuración de cámara", e)
      }
    }
    aplicarConfig(session)
  }

  private fun aplicarConfig(session: Session) {
    val c = session.config
    // Autoenfoque: sin esto ARCore deja el enfoque fijo y de cerca se ve borroso.
    c.setFocusMode(Config.FocusMode.AUTO)
    c.setPlaneFindingMode(Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL)
    // Menos retraso: siempre se dibuja con la imagen más nueva de la cámara.
    c.setUpdateMode(Config.UpdateMode.LATEST_CAMERA_IMAGE)
    c.setLightEstimationMode(Config.LightEstimationMode.DISABLED)
    c.setDepthMode(Config.DepthMode.DISABLED)
    c.setInstantPlacementMode(Config.InstantPlacementMode.DISABLED)
    c.setFlashMode(if (est.flash) Config.FlashMode.TORCH else Config.FlashMode.OFF)
    session.configure(c)
  }

  private fun tieneFlash(): Boolean {
    val s = sesion.session ?: return false
    return try {
      val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
      cm.getCameraCharacteristics(s.cameraConfig.cameraId)
        .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
    } catch (e: Exception) {
      true
    }
  }

  // ---------------- Interfaz ----------------

  private fun enlazarUI() {
    txtEstado = findViewById(R.id.status)
    txtPista = findViewById(R.id.hint)
    panel = findViewById(R.id.panel)
    top = findViewById(R.id.top)
    btnMostrar = findViewById(R.id.show)
    sbOpacidad = findViewById(R.id.opacity)
    sbTam = findViewById(R.id.size)
    sbGiro = findViewById(R.id.rot)
    txtOpacidad = findViewById(R.id.opacityVal)
    txtTam = findViewById(R.id.sizeVal)
    txtGiro = findViewById(R.id.rotVal)
    btnFiltro = findViewById(R.id.filter)
    btnEspejo = findViewById(R.id.mirror)
    btnCuadricula = findViewById(R.id.grid)
    btnFijar = findViewById(R.id.lock)
    btnSuperficie = findViewById(R.id.planes)
    btnFlash = findViewById(R.id.torch)

    findViewById<Button>(R.id.pick).setOnClickListener { elegirImagen.launch("image/*") }
    findViewById<Button>(R.id.hide).setOnClickListener {
      panel.visibility = View.GONE
      top.visibility = View.GONE
      btnMostrar.visibility = View.VISIBLE
    }
    btnMostrar.setOnClickListener {
      panel.visibility = View.VISIBLE
      top.visibility = View.VISIBLE
      btnMostrar.visibility = View.GONE
    }
    findViewById<Button>(R.id.replace).setOnClickListener {
      est.recolocar = true
      aviso("Toca la hoja donde quieres poner la imagen.")
    }

    sbOpacidad.setOnSeekBarChangeListener(
      escuchar { p ->
        est.opacidad = (p + 5) / 100f
        txtOpacidad.text = "${p + 5}%"
        guardarAjustes()
      }
    )
    sbTam.setOnSeekBarChangeListener(
      escuchar { p ->
        val cm = MIN_CM + (MAX_CM - MIN_CM) * p / 1000f
        synchronized(est.lock) { est.anchoM = cm / 100f }
        txtTam.text = textoCm(cm)
        guardarAjustes()
      }
    )
    sbGiro.setOnSeekBarChangeListener(
      escuchar { p ->
        val g = p - 180
        synchronized(est.lock) { est.theta = Math.toRadians(-g.toDouble()).toFloat() }
        txtGiro.text = "$g°"
      }
    )

    btnFiltro.setOnClickListener {
      est.filtro = (est.filtro + 1) % 3
      aplicarFiltro()
      guardarAjustes()
    }
    btnEspejo.setOnClickListener {
      synchronized(est.lock) { est.espejo = !est.espejo }
      refrescarBotones()
    }
    btnCuadricula.setOnClickListener {
      est.cuadricula = !est.cuadricula
      refrescarBotones()
      guardarAjustes()
    }
    btnFijar.setOnClickListener {
      est.fijada = !est.fijada
      refrescarBotones()
      aviso(if (est.fijada) "Imagen fijada: los toques ya no la mueven." else "Puedes mover la imagen otra vez.")
    }
    btnSuperficie.setOnClickListener {
      est.verSuperficie = !est.verSuperficie
      refrescarBotones()
    }
    btnFlash.setOnClickListener {
      val s = sesion.session
      if (s == null) {
        aviso("Espera a que abra la cámara.")
        return@setOnClickListener
      }
      if (!est.flash && !tieneFlash()) {
        aviso("Esta cámara no tiene flash.")
        return@setOnClickListener
      }
      est.flash = !est.flash
      try {
        aplicarConfig(s)
      } catch (e: Exception) {
        est.flash = false
        aviso("No se pudo prender el flash.")
      }
      refrescarBotones()
    }

    configurarGestos()
    refrescarBotones()
    mostrarEstado("Iniciando", "Mueve el celular despacio sobre la mesa.")
  }

  private fun escuchar(f: (Int) -> Unit) =
    object : SeekBar.OnSeekBarChangeListener {
      override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
        if (fromUser) f(p)
      }
      override fun onStartTrackingTouch(sb: SeekBar) {}
      override fun onStopTrackingTouch(sb: SeekBar) {}
    }

  private fun textoCm(cm: Float) = if (cm < 10f) String.format("%.1f cm", cm) else "${cm.roundToInt()} cm"

  /** Pone los sliders de tamaño y giro donde están realmente (tras gestos). */
  private fun sincronizarSliders() {
    val (ancho, theta) = synchronized(est.lock) { est.anchoM to est.theta }
    val cm = (ancho * 100f).coerceIn(MIN_CM, MAX_CM)
    sbTam.progress = ((cm - MIN_CM) / (MAX_CM - MIN_CM) * 1000f).roundToInt()
    txtTam.text = textoCm(ancho * 100f)
    var g = -Math.toDegrees(theta.toDouble()).roundToInt()
    g = ((g % 360) + 540) % 360 - 180
    sbGiro.progress = g + 180
    txtGiro.text = "$g°"
  }

  private fun refrescarBotones() {
    btnFiltro.text = arrayOf("Original", "B/N", "Solo líneas")[est.filtro]
    btnFiltro.isSelected = est.filtro != 0
    btnEspejo.isSelected = est.espejo
    btnCuadricula.isSelected = est.cuadricula
    btnFijar.isSelected = est.fijada
    btnSuperficie.isSelected = est.verSuperficie
    btnFlash.isSelected = est.flash
  }

  fun mostrarEstado(estado: String, pista: String?) {
    txtEstado.text = "● $estado"
    txtPista.text = pista ?: ""
    txtPista.visibility = if (pista == null) View.GONE else View.VISIBLE
  }

  fun aviso(m: String) = runOnUiThread { Toast.makeText(this, m, Toast.LENGTH_SHORT).show() }

  fun mostrarError(m: String) =
    runOnUiThread { Toast.makeText(this, m, Toast.LENGTH_LONG).show(); mostrarEstado("Error", m) }

  /** Llamado por el render cuando la imagen queda colocada. */
  fun alColocar() = runOnUiThread { sincronizarSliders() }

  // ---------------- Gestos: 1 dedo mueve, 2 dedos escalan y giran ----------------

  private var abajoX = 0f
  private var abajoY = 0f
  private var abajoT = 0L
  private var movio = false
  // Gesto en curso, en coordenadas del plano
  private var g0a: FloatArray? = null
  private var g0b: FloatArray? = null
  private var e0x = 0f
  private var e0z = 0f
  private var e0theta = 0f
  private var e0ancho = 0f

  private fun angulo(dx: Float, dz: Float) = atan2(-dz, dx)

  private fun empezarGesto(e: MotionEvent) {
    g0a = est.puntoEnPlano(e.getX(0), e.getY(0))
    g0b = if (e.pointerCount > 1) est.puntoEnPlano(e.getX(1), e.getY(1)) else null
    synchronized(est.lock) {
      e0x = est.tx
      e0z = est.tz
      e0theta = est.theta
      e0ancho = est.anchoM
    }
  }

  @SuppressLint("ClickableViewAccessibility")
  private fun configurarGestos() {
    surface.setOnTouchListener { _, e ->
      when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          abajoX = e.x
          abajoY = e.y
          abajoT = System.currentTimeMillis()
          movio = false
          if (est.colocada && !est.fijada) empezarGesto(e)
        }
        MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
          movio = true
          if (est.colocada && !est.fijada) {
            // Reinicia el gesto con los dedos que quedan (el que se levanta aún cuenta aquí).
            if (e.actionMasked == MotionEvent.ACTION_POINTER_UP && e.pointerCount == 2) {
              val queda = if (e.actionIndex == 0) 1 else 0
              g0a = est.puntoEnPlano(e.getX(queda), e.getY(queda))
              g0b = null
              synchronized(est.lock) {
                e0x = est.tx
                e0z = est.tz
                e0theta = est.theta
                e0ancho = est.anchoM
              }
            } else if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
              empezarGesto(e)
            }
          }
        }
        MotionEvent.ACTION_MOVE -> {
          if (hypot(e.x - abajoX, e.y - abajoY) > 12f) movio = true
          if (est.colocada && !est.fijada) mover(e)
        }
        MotionEvent.ACTION_UP -> {
          val toque = !movio && System.currentTimeMillis() - abajoT < 500
          if (toque && !est.colocada) est.toquePendiente = floatArrayOf(e.x, e.y)
          g0a = null
          g0b = null
        }
        MotionEvent.ACTION_CANCEL -> {
          g0a = null
          g0b = null
        }
      }
      true
    }
  }

  private fun mover(e: MotionEvent) {
    val a0 = g0a ?: return
    val b0 = g0b
    if (b0 == null || e.pointerCount < 2) {
      val a = est.puntoEnPlano(e.getX(0), e.getY(0)) ?: return
      synchronized(est.lock) {
        est.tx = e0x + (a[0] - a0[0])
        est.tz = e0z + (a[1] - a0[1])
      }
      return
    }
    val a = est.puntoEnPlano(e.getX(0), e.getY(0)) ?: return
    val b = est.puntoEnPlano(e.getX(1), e.getY(1)) ?: return
    val d0 = hypot(b0[0] - a0[0], b0[1] - a0[1])
    val d1 = hypot(b[0] - a[0], b[1] - a[1])
    if (d0 < 1e-4f) return
    val esc = d1 / d0
    val nuevoAncho = (e0ancho * esc).coerceIn(MIN_CM / 100f, MAX_CM / 100f)
    val escReal = nuevoAncho / e0ancho
    val dTheta = angulo(b[0] - a[0], b[1] - a[1]) - angulo(b0[0] - a0[0], b0[1] - a0[1])
    // El centro de la imagen sigue al punto medio de los dedos, girando y escalando con ellos.
    val m0x = (a0[0] + b0[0]) / 2f
    val m0z = (a0[1] + b0[1]) / 2f
    val m1x = (a[0] + b[0]) / 2f
    val m1z = (a[1] + b[1]) / 2f
    val vx = (e0x - m0x) * escReal
    val vz = (e0z - m0z) * escReal
    val c = cos(dTheta)
    val s = sin(dTheta)
    synchronized(est.lock) {
      est.anchoM = nuevoAncho
      est.theta = e0theta + dTheta
      est.tx = m1x + (vx * c + vz * s)
      est.tz = m1z + (-vx * s + vz * c)
    }
    sincronizarSliders()
  }

  // ---------------- Imagen ----------------

  private fun cargarImagenInicial() {
    thread {
      val f = Imagenes.archivoGuardado(this)
      val bmp =
        try {
          if (f.exists()) Imagenes.decodificar(f) else Imagenes.ejemplo()
        } catch (e: Exception) {
          Imagenes.ejemplo()
        }
      usarBitmap(bmp)
    }
  }

  private fun cargarImagen(uri: Uri) {
    thread {
      try {
        val f = Imagenes.guardar(this, uri)
        usarBitmap(Imagenes.decodificar(f))
      } catch (e: Exception) {
        Log.e(TAG, "imagen", e)
        aviso("No pude abrir esa imagen.")
      }
    }
  }

  private fun usarBitmap(bmp: Bitmap) {
    original = bmp
    lineas = null
    aplicarFiltro()
  }

  private fun aplicarFiltro() {
    runOnUiThread { refrescarBotones() }
    val src = original ?: return
    if (est.filtro == 2) {
      thread {
        val l = lineas ?: Imagenes.lineas(src).also { lineas = it }
        if (est.filtro == 2) est.bitmapPendiente = l
      }
    } else {
      est.bitmapPendiente = src
    }
  }

  // ---------------- Ajustes guardados ----------------

  private fun restaurarAjustes() {
    est.opacidad = prefs.getFloat("opacidad", 0.5f)
    est.filtro = prefs.getInt("filtro", 0).coerceIn(0, 2)
    est.cuadricula = prefs.getBoolean("cuadricula", false)
    est.anchoM = prefs.getFloat("anchoM", 0.20f).coerceIn(MIN_CM / 100f, MAX_CM / 100f)
    sbOpacidad.progress = (est.opacidad * 100).roundToInt() - 5
    txtOpacidad.text = "${(est.opacidad * 100).roundToInt()}%"
    sincronizarSliders()
    refrescarBotones()
  }

  private fun guardarAjustes() {
    prefs
      .edit()
      .putFloat("opacidad", est.opacidad)
      .putInt("filtro", est.filtro)
      .putBoolean("cuadricula", est.cuadricula)
      .putFloat("anchoM", synchronized(est.lock) { est.anchoM })
      .apply()
  }

  // ---------------- Sistema ----------------

  override fun onRequestPermissionsResult(
    requestCode: Int,
    permissions: Array<String>,
    results: IntArray
  ) {
    super.onRequestPermissionsResult(requestCode, permissions, results)
    if (!CameraPermissionHelper.hasCameraPermission(this)) {
      Toast.makeText(this, "Calcador AR necesita la cámara para funcionar.", Toast.LENGTH_LONG).show()
      if (!CameraPermissionHelper.shouldShowRequestPermissionRationale(this)) {
        CameraPermissionHelper.launchPermissionSettings(this)
      }
      finish()
    }
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    FullScreenHelper.setFullScreenOnWindowFocusChanged(this, hasFocus)
  }
}
