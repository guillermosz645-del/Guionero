package com.guillermo.calcadorar

import android.app.Activity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Session
import com.google.ar.core.examples.java.common.helpers.CameraPermissionHelper
import com.google.ar.core.exceptions.CameraNotAvailableException

/**
 * Crea, reanuda, pausa y cierra la sesión de ARCore siguiendo el ciclo de vida de la Activity.
 * Adaptado de ARCoreSessionLifecycleHelper (ejemplos de ARCore, Apache 2.0).
 */
class SesionAR(private val activity: Activity) : DefaultLifecycleObserver {
  private var instalacionPedida = false
  var session: Session? = null
    private set

  var alError: ((Exception) -> Unit)? = null
  var antesDeReanudar: ((Session) -> Unit)? = null

  private fun intentarCrear(): Session? {
    if (!CameraPermissionHelper.hasCameraPermission(activity)) {
      CameraPermissionHelper.requestCameraPermission(activity)
      return null
    }
    return try {
      when (ArCoreApk.getInstance().requestInstall(activity, !instalacionPedida)!!) {
        ArCoreApk.InstallStatus.INSTALL_REQUESTED -> {
          instalacionPedida = true
          return null
        }
        ArCoreApk.InstallStatus.INSTALLED -> {}
      }
      Session(activity)
    } catch (e: Exception) {
      alError?.invoke(e)
      null
    }
  }

  override fun onResume(owner: LifecycleOwner) {
    val s = session ?: intentarCrear() ?: return
    try {
      antesDeReanudar?.invoke(s)
      s.resume()
      session = s
    } catch (e: CameraNotAvailableException) {
      alError?.invoke(e)
    }
  }

  override fun onPause(owner: LifecycleOwner) {
    session?.pause()
  }

  override fun onDestroy(owner: LifecycleOwner) {
    session?.close()
    session = null
  }
}
