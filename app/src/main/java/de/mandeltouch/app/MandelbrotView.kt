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
 * GPU-basierter Mandelbrot-Renderer für OpenGL ES 2.0.
 * Verwendet bewusst das auf dem Testgerät funktionierende RGB565-EGL-Format.
 */
class MandelbrotView(context: Context) : GLSurfaceView(context), GLSurfaceView.Renderer {
    private var program = 0
    private var positionHandle = -1
    private var uvHandle = -1
    private var aspectHandle = -1
    private var aspect = 1f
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
        precision highp float;
        varying vec2 vUv;
        uniform float uAspect;

        vec3 palette(float t) {
            vec3 a = vec3(0.08, 0.02, 0.16);
            vec3 b = vec3(0.45, 0.18, 0.55);
            vec3 c = vec3(0.95, 0.72, 0.24);
            vec3 d = vec3(0.18, 0.62, 0.78);
            return a + b * cos(6.28318 * (c * t + d));
        }

        void main() {
            // Der Ausschnitt ist an das Seitenverhältnis angepasst.
            // So bleibt das Fraktal auf einem hochformatigen Smartphone groß sichtbar.
            vec2 c = vec2((vUv.x - 0.5) * 3.5 * uAspect - 0.5,
                          (vUv.y - 0.5) * 3.5);
            vec2 z = vec2(0.0);
            float iter = 0.0;
            const float maxIter = 180.0;

            for (int i = 0; i < 180; i++) {
                if (dot(z, z) > 256.0) break;
                z = vec2(z.x * z.x - z.y * z.y, 2.0 * z.x * z.y) + c;
                iter += 1.0;
            }

            if (iter >= maxIter) {
                gl_FragColor = vec4(0.008, 0.012, 0.025, 1.0);
            } else {
                float smoothIter = iter + 1.0 - log2(max(1.0, log2(max(dot(z, z), 1.0001))));
                float t = clamp(smoothIter / 38.0, 0.0, 1.0);
                vec3 color = palette(t * 2.4 + 0.08);
                float glow = 0.72 + 0.28 * sin(smoothIter * 0.16);
                gl_FragColor = vec4(color * glow, 1.0);
            }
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
        Log.i("MandelTouch", "Mandelbrot GLES2 surface created (RGB565)")
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)

        val vertex = compileShader(GLES20.GL_VERTEX_SHADER, vertexShaderCode)
        val fragment = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentShaderCode)
        if (vertex == 0 || fragment == 0) {
            program = 0
            Log.e("MandelTouch", "Mandelbrot shader compilation failed")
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
        aspectHandle = GLES20.glGetUniformLocation(program, "uAspect")
        Log.i("MandelTouch", "Mandelbrot shader linked successfully")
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
        val safeWidth = width.coerceAtLeast(1)
        val safeHeight = height.coerceAtLeast(1)
        aspect = safeWidth.toFloat() / safeHeight.toFloat()
        GLES20.glViewport(0, 0, safeWidth, safeHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClearColor(0.008f, 0.012f, 0.025f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        if (program == 0) {
            GLES20.glClearColor(0.8f, 0.0f, 0.7f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            return
        }

        GLES20.glUseProgram(program)
        GLES20.glUniform1f(aspectHandle, aspect)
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