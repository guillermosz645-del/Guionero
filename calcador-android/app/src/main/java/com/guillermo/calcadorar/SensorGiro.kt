package com.guillermo.calcadorar

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs

/**
 * Orientación del celular con el sensor GAME_ROTATION_VECTOR (giroscopio + acelerómetro):
 * la inclinación queda anclada a la gravedad y solo el rumbo deriva despacio.
 * Guarda las últimas muestras para tomar la más cercana al instante de cada cuadro de la cámara.
 */
class SensorGiro(ctx: Context) : SensorEventListener {
  private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
  private val sensor: Sensor? =
    sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
      ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

  private val n = 128
  private val tiempos = LongArray(n)
  private val valores = Array(n) { FloatArray(5) }
  private var largo = IntArray(n)
  private var idx = 0
  private var cuantos = 0
  private val lock = Any()

  val disponible: Boolean
    get() = sensor != null

  fun iniciar() {
    sensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST) }
  }

  fun detener() {
    sm.unregisterListener(this)
  }

  override fun onSensorChanged(e: SensorEvent) {
    synchronized(lock) {
      tiempos[idx] = e.timestamp
      val k = minOf(5, e.values.size)
      for (i in 0 until k) valores[idx][i] = e.values[i]
      largo[idx] = k
      idx = (idx + 1) % n
      if (cuantos < n) cuantos++
    }
  }

  override fun onAccuracyChanged(s: Sensor?, a: Int) {}

  /** Rotación mundo <- dispositivo (por filas) más cercana al instante t (ns), o null. */
  fun rotacionEn(t: Long): DoubleArray? {
    val v: FloatArray
    synchronized(lock) {
      if (cuantos == 0) return null
      var mejor = -1
      var dif = Long.MAX_VALUE
      for (i in 0 until cuantos) {
        val d = abs(tiempos[i] - t)
        if (d < dif) {
          dif = d
          mejor = i
        }
      }
      // si los relojes no coinciden (más de 60 ms), se usa la muestra más reciente
      if (dif > 60_000_000L) mejor = (idx - 1 + n) % n
      v = valores[mejor].copyOf(largo[mejor])
    }
    val m = FloatArray(9)
    SensorManager.getRotationMatrixFromVector(m, v)
    return DoubleArray(9) { m[it].toDouble() }
  }
}
