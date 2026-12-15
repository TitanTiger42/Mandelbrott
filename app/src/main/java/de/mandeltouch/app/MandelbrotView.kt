package de.mandeltouch.app

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.util.Log
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Robuster GLES2-Diagnosetest mit verbreitetem RGB565-EGL-Format.
 */
class MandelbrotView(context: Context) : GLSurfaceView(context), GLSurfaceView.Renderer {
    init {
        // GLES 2.0 mit RGB565 statt RGBA8888: möglichst breite Gerätekompatibilität.
        setEGLContextClientVersion(2)
        setEGLConfigChooser(5, 6, 5, 0, 16, 0)
        preserveEGLContextOnPause = false
        setRenderer(this)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        Log.i("MandelTouch", "GLES2 surface created (RGB565)")
        GLES20.glClearColor(0.02f, 0.02f, 0.04f, 1.0f)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width.coerceAtLeast(1), height.coerceAtLeast(1))
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
    }
}
