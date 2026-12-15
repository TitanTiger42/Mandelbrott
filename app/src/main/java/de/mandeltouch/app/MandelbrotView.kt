package de.mandeltouch.app

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * GLES2-Shader-Test mit RGB565-EGL-Format.
 * Rendert einen berechneten Farbverlauf über ein Vollbild-Quadrat.
 */
class MandelbrotView(context: Context) : GLSurfaceView(context), GLSurfaceView.Renderer {
    private var program = 0
    private var positionHandle = -1
    private var uvHandle = -1
    private lateinit var vertices: FloatBuffer

    private val vertexShaderCode = """
        attribute vec2 aPosition;
        attribute vec2 aUv;
        varying vec2 vUv;
        void main() {
            vUv = aUv;
            gl_Position = vec4(aPosition, 0.0, 1.0);
        }
    """.trimIndent()

    private val fragmentShaderCode = """
        precision mediump float;
        varying vec2 vUv;
        void main() {
            float wave = 0.5 + 0.5 * sin(vUv.x * 12.0 + vUv.y * 8.0);
            vec3 color = vec3(vUv.x, vUv.y, wave);
            gl_FragColor = vec4(color, 1.0);
        }
    """.trimIndent()

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(5, 6, 5, 0, 16, 0)
        preserveEGLContextOnPause = false
        setRenderer(this)
        renderMode = RENDERMODE_CONTINUOUSLY

        val data = floatArrayOf(
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f
        )
        vertices = ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        vertices.put(data).position(0)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        Log.i("MandelTouch", "GLES2 shader test surface created (RGB565)")
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)

        val vertex = compileShader(GLES20.GL_VERTEX_SHADER, vertexShaderCode)
        val fragment = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentShaderCode)
        if (vertex == 0 || fragment == 0) {
            program = 0
            Log.e("MandelTouch", "Shader compilation failed")
            return
        }

        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertex)
        GLES20.glAttachShader(program, fragment)
        GLES20.glLinkProgram(program)

        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            Log.e("MandelTouch", "Program link failed: " + GLES20.glGetProgramInfoLog(program))
            GLES20.glDeleteProgram(program)
            program = 0
            return
        }

        positionHandle = GLES20.glGetAttribLocation(program, "aPosition")
        uvHandle = GLES20.glGetAttribLocation(program, "aUv")
        Log.i("MandelTouch", "Shader program linked successfully")
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e("MandelTouch", "Shader compile error: " + GLES20.glGetShaderInfoLog(shader))
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width.coerceAtLeast(1), height.coerceAtLeast(1))
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClearColor(0.03f, 0.03f, 0.05f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        if (program == 0) {
            // Sichtbarer Fehlerzustand, falls der Shader nicht kompiliert oder verlinkt.
            GLES20.glClearColor(0.8f, 0.0f, 0.7f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            return
        }

        GLES20.glUseProgram(program)
        vertices.position(0)
        GLES20.glEnableVertexAttribArray(positionHandle)
        GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, 16, vertices)
        vertices.position(2)
        GLES20.glEnableVertexAttribArray(uvHandle)
        GLES20.glVertexAttribPointer(uvHandle, 2, GLES20.GL_FLOAT, false, 16, vertices)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(positionHandle)
        GLES20.glDisableVertexAttribArray(uvHandle)
    }
}
