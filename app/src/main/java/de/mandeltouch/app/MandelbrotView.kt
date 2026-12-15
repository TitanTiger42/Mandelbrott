package de.mandeltouch.app

import android.content.Context
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Environment
import android.os.Build
import android.provider.MediaStore
import android.view.MotionEvent
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

private data class Mark(val x: Float, val y: Float, val size: Float, val hue: Float, val density: Float)
private data class TouchState(var x: Float, var y: Float, var lastTime: Long, val downTime: Long)

class MandelbrotView(context: Context) : GLSurfaceView(context), GLSurfaceView.Renderer {
    private val marks = CopyOnWriteArrayList<Mark>()
    private val history = ArrayList<Mark>()
    private var program = 0
    private var widthPx = 1
    private var heightPx = 1
    private val touches = HashMap<Int, TouchState>()
    @Volatile private var videoRecorder: Mp4Recorder? = null
    private var lastVideoFrameNs = 0L
    private val vertexShader = """
        attribute vec2 aPos;
        attribute float aSize;
        attribute float aHue;
        attribute float aDensity;
        varying vec2 vCoord;
        varying float vHue;
        varying float vDensity;
        void main() {
          gl_Position = vec4(aPos, 0.0, 1.0);
          gl_PointSize = aSize;
          vCoord = aPos;
          vHue = aHue;
          vDensity = aDensity;
        }
    """.trimIndent()
    private val fragmentShader = """
        precision mediump float;
        varying vec2 vCoord;
        varying float vHue;
        varying float vDensity;
        void main() {
          vec2 p = gl_PointCoord * 2.0 - 1.0;
          float r = dot(p,p);
          if (r > 1.0) discard;
          vec2 c = p * vec2(1.7,1.7);
          vec2 z = vec2(0.0);
          float it = 0.0;
          for (int i=0; i<42; i++) {
            if (dot(z,z) > 16.0) break;
            z = vec2(z.x*z.x-z.y*z.y, 2.0*z.x*z.y) + c;
            it += 1.0;
          }
          float detail = it / 42.0;
          float glow = (1.0-r) * (0.25 + 0.75*vDensity);
          float hue = mod(vHue + detail*0.22 + r*0.06, 1.0);
          vec3 col = 0.5 + 0.5*cos(6.28318*(hue + vec3(0.0,0.67,0.33)));
          float alpha = (0.18 + 0.82*detail) * glow;
          gl_FragColor = vec4(col*glow, alpha);
        }
    """.trimIndent()

    init {
        setEGLContextClientVersion(2)
        setRenderer(this)
        renderMode = RENDERMODE_CONTINUOUSLY
        preserveEGLContextOnPause = true
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f,0f,0f,1f)
        program = GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, compile(GLES20.GL_VERTEX_SHADER, vertexShader))
            GLES20.glAttachShader(it, compile(GLES20.GL_FRAGMENT_SHADER, fragmentShader))
            GLES20.glLinkProgram(it)
        }
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE)
    }

    private fun compile(type: Int, source: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, source)
        GLES20.glCompileShader(s)
        return s
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        widthPx = max(1,w); heightPx = max(1,h)
        GLES20.glViewport(0,0,w,h)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val snapshot = marks.toList()
        if (program == 0) return
        val data = ByteBuffer.allocateDirect(snapshot.size * 5 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        snapshot.forEach {
            data.put(it.x); data.put(it.y); data.put(it.size); data.put(it.hue); data.put(it.density)
        }
        data.position(0)
        GLES20.glUseProgram(program)
        val stride = 5 * 4
        val pos = GLES20.glGetAttribLocation(program,"aPos")
        val size = GLES20.glGetAttribLocation(program,"aSize")
        val hue = GLES20.glGetAttribLocation(program,"aHue")
        val density = GLES20.glGetAttribLocation(program,"aDensity")
        GLES20.glEnableVertexAttribArray(pos); GLES20.glVertexAttribPointer(pos,2,GLES20.GL_FLOAT,false,stride,data)
        data.position(2); GLES20.glEnableVertexAttribArray(size); GLES20.glVertexAttribPointer(size,1,GLES20.GL_FLOAT,false,stride,data)
        data.position(3); GLES20.glEnableVertexAttribArray(hue); GLES20.glVertexAttribPointer(hue,1,GLES20.GL_FLOAT,false,stride,data)
        data.position(4); GLES20.glEnableVertexAttribArray(density); GLES20.glVertexAttribPointer(density,1,GLES20.GL_FLOAT,false,stride,data)
        GLES20.glDrawArrays(GLES20.GL_POINTS,0,snapshot.size)
        GLES20.glDisableVertexAttribArray(pos); GLES20.glDisableVertexAttribArray(size)
        GLES20.glDisableVertexAttribArray(hue); GLES20.glDisableVertexAttribArray(density)
        val activeRecorder = videoRecorder
        val nowNs = System.nanoTime()
        if (activeRecorder != null && nowNs - lastVideoFrameNs >= 66_666_667L) {
            lastVideoFrameNs = nowNs
            val pixels = ByteBuffer.allocateDirect(widthPx * heightPx * 4)
            GLES20.glReadPixels(0, 0, widthPx, heightPx, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
            val frame = ByteArray(widthPx * heightPx * 4)
            pixels.position(0)
            pixels.get(frame)
            try { activeRecorder.addFrame(frame) } catch (_: Exception) {}
        }
    }

    fun startVideo(done: (Boolean) -> Unit) {
        queueEvent {
            try {
                if (videoRecorder == null) videoRecorder = Mp4Recorder(context, widthPx, heightPx)
                post { done(true) }
            } catch (_: Exception) {
                videoRecorder = null
                post { done(false) }
            }
        }
    }

    fun stopVideo(done: (String?) -> Unit) {
        queueEvent {
            val result = try { videoRecorder?.finish() } catch (_: Exception) { null }
            videoRecorder = null
            post { done(result) }
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                val id = e.getPointerId(i)
                val now = e.eventTime
                val x = e.getX(i)
                val y = e.getY(i)
                touches[id] = TouchState(x, y, now, now)
                addMark(x, y, e.getSize(i), 0.02f, 0L)
            }
            MotionEvent.ACTION_MOVE -> {
                val now = e.eventTime
                for (i in 0 until e.pointerCount) {
                    val id = e.getPointerId(i)
                    val state = touches[id] ?: continue
                    val x = e.getX(i)
                    val y = e.getY(i)
                    val dx = x - state.x
                    val dy = y - state.y
                    val distance = sqrt(dx * dx + dy * dy)
                    val elapsed = max(1L, now - state.lastTime)
                    val hue = speedToHue(distance / elapsed.toFloat())
                    val spacing = max(3f, min(10f, e.getSize(i) * 22f))
                    val steps = max(1, (distance / spacing).toInt())
                    val age = now - state.downTime
                    for (n in 1..steps) {
                        val t = n.toFloat() / steps
                        addMark(state.x + dx * t, state.y + dy * t, e.getSize(i), hue, age)
                    }
                    state.x = x
                    state.y = y
                    state.lastTime = now
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                touches.remove(e.getPointerId(e.actionIndex))
            }
            MotionEvent.ACTION_CANCEL -> touches.clear()
        }
        return true
    }

    private fun speedToHue(speed: Float): Float {
        // Red/IR end -> yellow -> green/cyan -> blue -> violet/UV end.
        return (0.02f + min(1f,speed/2.2f)*0.78f)
    }

    private fun addMark(x: Float,y: Float,touchSize: Float,hue: Float,age: Long) {
        val base=12f + min(90f,age/90f)
        val size=(base + touchSize*28f).coerceIn(8f,150f)
        val density=(0.35f+touchSize*1.7f).coerceIn(0.2f,1f)
        val mark=Mark(2f*x/widthPx-1f,1f-2f*y/heightPx,size,hue,density)
        marks.add(mark); history.add(mark)
        if (marks.size>12000) marks.removeAt(0)
    }

    fun clear() { marks.clear(); history.clear() }
    fun undo() {
        if (history.isNotEmpty()) {
            val m=history.removeAt(history.lastIndex)
            marks.remove(m)
        }
    }

    fun saveJpeg(done: (Boolean)->Unit) {
        queueEvent {
            try {
                val w=widthPx; val h=heightPx
                val buf=ByteBuffer.allocateDirect(w*h*4).order(ByteOrder.nativeOrder())
                GLES20.glReadPixels(0,0,w,h,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,buf)
                val pixels=IntArray(w*h)
                for (y in 0 until h) for (x in 0 until w) {
                    val k=(y*w+x)*4
                    val r=buf.get(k).toInt() and 255; val g=buf.get(k+1).toInt() and 255
                    val b=buf.get(k+2).toInt() and 255
                    pixels[(h-1-y)*w+x]=Color.rgb(r,g,b)
                }
                val bmp=Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888)
                val name="MandelTouch_"+SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(Date())+".jpg"
                if (Build.VERSION.SDK_INT >= 29) {
                    val values=ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME,name)
                        put(MediaStore.Images.Media.MIME_TYPE,"image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH,Environment.DIRECTORY_PICTURES+"/MandelTouch")
                        put(MediaStore.Images.Media.IS_PENDING,1)
                    }
                    val uri=context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values)
                        ?: throw IllegalStateException("JPG konnte nicht angelegt werden")
                    val output=context.contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("JPG konnte nicht geöffnet werden")
                    output.use { bmp.compress(Bitmap.CompressFormat.JPEG,95,it) }
                    val ready=ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING,0) }
                    context.contentResolver.update(uri,ready,null,null)
                } else {
                    val dir=File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES),"MandelTouch")
                    dir.mkdirs()
                    FileOutputStream(File(dir,name)).use { bmp.compress(Bitmap.CompressFormat.JPEG,95,it) }
                }
                bmp.recycle()
                post { done(true) }
            } catch (_: Exception) { post { done(false) } }
        }
    }
}
