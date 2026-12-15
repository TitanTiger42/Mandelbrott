package de.mandeltouch.app

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.util.Log
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Sichtbarer GLES2-Test mit RGB565-EGL-Format.
 * Zeichnet vier farbige Flächen ohne Shader oder Texturen.
 */
class MandelbrotView(context: Context) : GLSurfaceView(context), GLSurfaceView.Renderer {
    private var surfaceWidth = 1
    private var surfaceHeight = 1

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(5, 6, 5, 0, 16, 0)
        preserveEGLContextOnPause = false
        setRenderer(this)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        Log.i("MandelTouch", "GLES2 color test surface created (RGB565)")
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        val halfWidth = surfaceWidth / 2
        val halfHeight = surfaceHeight / 2

        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)

        // Oben links: Rot
        GLES20.glScissor(0, halfHeight, halfWidth, surfaceHeight - halfHeight)
        GLES20.glClearColor(0.85f, 0.08f, 0.08f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        // Oben rechts: Grün
        GLES20.glScissor(halfWidth, halfHeight, surfaceWidth - halfWidth, surfaceHeight - halfHeight)
        GLES20.glClearColor(0.08f, 0.75f, 0.18f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        // Unten links: Blau
        GLES20.glScissor(0, 0, halfWidth, halfHeight)
        GLES20.glClearColor(0.08f, 0.20f, 0.90f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        // Unten rechts: Gelb
        GLES20.glScissor(halfWidth, 0, surfaceWidth - halfWidth, halfHeight)
        GLES20.glClearColor(0.95f, 0.72f, 0.05f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
    }
}
