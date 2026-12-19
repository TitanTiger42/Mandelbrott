package de.mandeltouch.app

import android.content.Context
import android.graphics.*
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*

class MandelbrotView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    GLSurfaceView(context, attrs), GLSurfaceView.Renderer {

    private data class Finger(var x: Float, var y: Float, var lastX: Float, var lastY: Float,
                              var speed: Float, var size: Float, val started: Long, var seed: Int, var color: Int, var lastMoveAt: Long, var lastStampAt: Long, var uncertainty: Float)
    private val fingers = HashMap<Int, Finger>()
    private val handler = Handler(Looper.getMainLooper())
    private var drawing: Bitmap? = null
    private var drawingCanvas: Canvas? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val history = ArrayDeque<Bitmap>()
    private var textureId = 0
    private var program = 0
    private var backgroundHandle = -1
    private var textureHandle = -1
    private var posHandle = -1
    private var uvHandle = -1
    private var whiteBackground = false
    private var widthPx = 1
    private var heightPx = 1
    private lateinit var vertices: FloatBuffer
    private var recorder: Mp4Recorder? = null
    private var recording = false
    private var lastVideoFrame = 0L
    private val recordingLock = Any()
    private var recordCallback: ((Boolean, String) -> Unit)? = null
    private val readBuffer = AtomicBoolean(false)

    private val vertexShader = """
        attribute vec2 aPosition; attribute vec2 aUv; varying vec2 vUv;
        void main(){ vUv=aUv; gl_Position=vec4(aPosition,0.0,1.0); }
    """.trimIndent()

    private val fragmentShader = """
        precision mediump float;
        varying vec2 vUv;
        uniform sampler2D uDrawing;
        uniform vec3 uBackground;
        void main(){
          vec4 ink=texture2D(uDrawing,vec2(vUv.x,1.0-vUv.y));
          gl_FragColor=vec4(mix(uBackground,ink.rgb,ink.a),1.0);
        }
    """.trimIndent()

    private val ticker = object : Runnable {
        override fun run() {
            synchronized(fingers) {
                if (fingers.isNotEmpty()) {
                    for ((id, finger) in fingers) grow(finger, id)
                    uploadDrawing()
                    handler.postDelayed(this, 65L)
                }
            }
        }
    }

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(5, 6, 5, 0, 16, 0)
        preserveEGLContextOnPause = false
        setRenderer(this)
        renderMode = RENDERMODE_CONTINUOUSLY
        val data = floatArrayOf(-1f,-1f,0f,0f, 1f,-1f,1f,0f, -1f,1f,0f,1f, 1f,1f,1f,1f)
        vertices = ByteBuffer.allocateDirect(data.size*4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        vertices.put(data).position(0)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)
        val vs = compile(GLES20.GL_VERTEX_SHADER, vertexShader)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragmentShader)
        if (vs == 0 || fs == 0) { program=0; return }
        program=GLES20.glCreateProgram()
        GLES20.glAttachShader(program,vs); GLES20.glAttachShader(program,fs); GLES20.glLinkProgram(program)
        val status=IntArray(1); GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,status,0)
        if(status[0]==0){ Log.e("MandelTouch",GLES20.glGetProgramInfoLog(program)); program=0; return }
        posHandle=GLES20.glGetAttribLocation(program,"aPosition")
        uvHandle=GLES20.glGetAttribLocation(program,"aUv")
        backgroundHandle=GLES20.glGetUniformLocation(program,"uBackground")
        textureHandle=GLES20.glGetUniformLocation(program,"uDrawing")
        textureId=IntArray(1).also{GLES20.glGenTextures(1,it,0)}[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,textureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE)
        synchronized(this) { drawing?.let { GLUtils.texImage2D(GLES20.GL_TEXTURE_2D,0,it,0) } }
    }

    private fun compile(type:Int, source:String):Int {
        val s=GLES20.glCreateShader(type); GLES20.glShaderSource(s,source); GLES20.glCompileShader(s)
        val ok=IntArray(1); GLES20.glGetShaderiv(s,GLES20.GL_COMPILE_STATUS,ok,0)
        if(ok[0]==0){Log.e("MandelTouch",GLES20.glGetShaderInfoLog(s));GLES20.glDeleteShader(s);return 0}
        return s
    }

    override fun onSurfaceChanged(gl:GL10?, width:Int, height:Int) {
        widthPx=width.coerceAtLeast(2); heightPx=height.coerceAtLeast(2)
        GLES20.glViewport(0,0,widthPx,heightPx)
        synchronized(this) {
            if(drawing==null || drawing!!.width!=widthPx || drawing!!.height!=heightPx) {
                drawing=Bitmap.createBitmap(widthPx,heightPx,Bitmap.Config.ARGB_8888)
                drawingCanvas=Canvas(drawing!!)
            }
            drawing?.let { GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,textureId); GLUtils.texImage2D(GLES20.GL_TEXTURE_2D,0,it,0) }
        }
    }

    override fun onDrawFrame(gl:GL10?) {
        GLES20.glClearColor(0.006f,0.009f,0.018f,1f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if(program==0) return
        GLES20.glUseProgram(program)
        if (whiteBackground) GLES20.glUniform3f(backgroundHandle,1f,1f,1f) else GLES20.glUniform3f(backgroundHandle,0f,0f,0f)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,textureId)
        GLES20.glUniform1i(textureHandle,0)
        vertices.position(0); GLES20.glEnableVertexAttribArray(posHandle)
        GLES20.glVertexAttribPointer(posHandle,2,GLES20.GL_FLOAT,false,16,vertices)
        vertices.position(2); GLES20.glEnableVertexAttribArray(uvHandle)
        GLES20.glVertexAttribPointer(uvHandle,2,GLES20.GL_FLOAT,false,16,vertices)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4)
        GLES20.glDisableVertexAttribArray(posHandle); GLES20.glDisableVertexAttribArray(uvHandle)
        synchronized(recordingLock) {
            if(recording && System.currentTimeMillis()-lastVideoFrame>=66L) {
                lastVideoFrame=System.currentTimeMillis()
                try {
                    val bytes=ByteBuffer.allocateDirect(widthPx*heightPx*4)
                    GLES20.glReadPixels(0,0,widthPx,heightPx,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,bytes)
                    val frame=ByteArray(bytes.capacity()); bytes.position(0); bytes.get(frame)
                    recorder?.addFrame(frame)
                } catch(e:Exception) { Log.e("MandelTouch","Video frame failed",e) }
            }
        }
    }

    private fun uploadDrawing() {
        queueEvent {
            synchronized(this) {
                drawing?.let {
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,textureId)
                    GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D,0,0,0,it)
                }
            }
        }
    }

    fun toggleBackground(): Boolean { whiteBackground = !whiteBackground; return whiteBackground }

    override fun onTouchEvent(event:MotionEvent):Boolean {
        val now=System.currentTimeMillis()
        synchronized(fingers) {
            when(event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    val i=event.actionIndex; val id=event.getPointerId(i)
                    saveHistory()
                    val x=event.getX(i); val y=event.getY(i)
                    val size=(event.getTouchMajor(i).coerceAtLeast(18f)*0.45f).coerceIn(7f,42f)
                    fingers[id]=Finger(x,y,x,y,0f,size,now,id*7919+now.toInt(),spectrum(0f),event.eventTime,0L,0.12f)
                    grow(fingers[id]!!,id); uploadDrawing()
                    handler.removeCallbacks(ticker); handler.postDelayed(ticker,65L)
                }
                MotionEvent.ACTION_MOVE -> {
                    for(i in 0 until event.pointerCount) {
                        val id=event.getPointerId(i); val f=fingers[id]?:continue
                        val x=event.getX(i); val y=event.getY(i)
                        val distance=hypot(x-f.lastX,y-f.lastY)
                        val dt=(event.eventTime-f.lastMoveAt).coerceAtLeast(1L).toFloat()
                        if(distance>1f) {
                            val oldSpeed=f.speed
                            f.speed=(distance/dt).coerceIn(0f,5f)
                            f.color=spectrum(f.speed)
                            val acceleration=abs(f.speed-oldSpeed)
                            f.uncertainty=(0.10f+f.speed*0.13f+acceleration*0.10f).coerceIn(0.08f,0.85f)
                            f.seed=f.seed*31+(distance*17f).toInt()+event.eventTime.toInt()
                            f.lastMoveAt=event.eventTime
                        }
                        f.x=x; f.y=y
                        val touch=event.getTouchMajor(i)
                        f.size=(touch.coerceAtLeast(18f)*0.72f).coerceIn(12f,90f)
                        if(distance>0.5f) {
                            synchronized(this) {
                                val c=drawingCanvas
                                if(c!=null) {
                                    val col=f.color
                                    paint.style=Paint.Style.STROKE
                                    paint.strokeCap=Paint.Cap.ROUND
                                    paint.strokeJoin=Paint.Join.ROUND
                                    paint.strokeWidth=(f.size*0.72f).coerceIn(5f,42f)
                                    paint.color=Color.argb(235,Color.red(col),Color.green(col),Color.blue(col))
                                    c.drawLine(f.lastX,f.lastY,x,y,paint)
                                    if(distance>max(32f,f.size*1.4f)) drawMandelbrot(c,x,y,(f.size*2.5f).coerceIn(35f,150f),col,64,34,f.uncertainty,f.seed)
                                }
                            }
                            f.lastX=x; f.lastY=y
                        }
                    }
                    uploadDrawing()
                }
                MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val i=event.actionIndex; val id=event.getPointerId(i)
                    fingers[id]?.let { grow(it,id) }; fingers.remove(id); uploadDrawing()
                    if(fingers.isEmpty()) handler.removeCallbacks(ticker)
                }
            }
        }
        return true
    }

    private fun grow(f:Finger,id:Int) {
        synchronized(this) {
            val c=drawingCanvas?:return
            val now=System.currentTimeMillis()
            if(now-f.lastStampAt<105L) return
            f.lastStampAt=now
            val elapsed=((now-f.started)/1000f).coerceAtLeast(0f)
            val radius=(f.size*1.8f+elapsed*48f).coerceAtMost(300f)
            // Keep uncertainty visibly alive even while the finger is stationary.
            val pulse = abs(sin(now * 0.0031f + id * 1.73f))
            f.uncertainty=(0.46f + pulse*0.34f + f.speed*0.035f).coerceIn(0.45f,0.92f)
            f.seed=f.seed*31+now.toInt()+id*17
            drawMandelbrot(c,f.x,f.y,radius*2f,f.color,96,48,f.uncertainty,f.seed)
        }
    }

    private fun drawMandelbrot(c:Canvas,cx:Float,cy:Float,size:Float,color:Int,res:Int,maxIter:Int,uncertainty:Float,seed:Int) {
        val pixels=IntArray(res*res)
        val random=java.util.Random(seed.toLong())
        val variation=uncertainty.coerceIn(0f,0.9f)
        val hueShift=(random.nextFloat()*variation*150f).toInt()
        val cr=Color.red(color); val cg=Color.green(color); val cb=Color.blue(color)
        for(py in 0 until res) {
            val ciBase=py.toFloat()/(res-1)*3f-1.5f
            for(px in 0 until res) {
                val realBase=px.toFloat()/(res-1)*3.2f-2.2f
                // Stronger coordinate turbulence makes the fractal edge visibly uneven.
                val jitter=(random.nextFloat()-0.5f)*variation*0.58f
                val ci=ciBase+jitter
                val real=realBase+(random.nextFloat()-0.5f)*variation*0.58f
                var zr=0f; var zi=0f; var iter=0
                while(zr*zr+zi*zi<=4f && iter<maxIter) {
                    val next=zr*zr-zi*zi+real
                    zi=2f*zr*zi+ci; zr=next; iter++
                }
                val localShift=(random.nextFloat()*variation*190f).toInt()
                val hueNoise=(random.nextFloat()-0.5f)*variation*150f
                val rr=(cr+hueShift+localShift+hueNoise).toInt().coerceIn(0,255)
                val gg=(cg-localShift*0.72f-hueNoise*0.35f).toInt().coerceIn(0,255)
                val bb=(cb+hueShift/2+localShift-hueNoise).toInt().coerceIn(0,255)
                pixels[py*res+px]=when {
                    iter==maxIter -> Color.argb(242,rr,gg,bb)
                    iter>5 -> Color.argb(((iter-5).toFloat()/(maxIter-5)*190f).toInt().coerceIn(0,190),rr,gg,bb)
                    else -> Color.TRANSPARENT
                }
            }
        }
        val stamp=Bitmap.createBitmap(pixels,res,res,Bitmap.Config.ARGB_8888)
        val dst=RectF(cx-size/2f,cy-size/2f,cx+size/2f,cy+size/2f)
        paint.style=Paint.Style.FILL; paint.alpha=255; paint.isFilterBitmap=true
        c.drawBitmap(stamp,null,dst,paint)
        stamp.recycle()
    }

    private fun spectrum(speed:Float):Int {
        val stops=intArrayOf(Color.rgb(105,0,0),Color.RED,Color.YELLOW,Color.GREEN,Color.CYAN,Color.BLUE,Color.rgb(75,0,150))
        val t=(speed/2.2f).coerceIn(0f,0.999f)*(stops.size-1)
        val i=t.toInt(); val q=t-i
        return Color.rgb(
            (Color.red(stops[i])*(1-q)+Color.red(stops[i+1])*q).toInt(),
            (Color.green(stops[i])*(1-q)+Color.green(stops[i+1])*q).toInt(),
            (Color.blue(stops[i])*(1-q)+Color.blue(stops[i+1])*q).toInt())
    }

    private fun saveHistory() {
        synchronized(this) {
            val current=drawing ?: return
            val snapshot=current.copy(Bitmap.Config.ARGB_8888,false)
            history.addLast(snapshot)
            while(history.size>12) history.removeFirst().recycle()
        }
    }

    fun undo(): Boolean {
        synchronized(fingers) {
            fingers.clear()
            handler.removeCallbacks(ticker)
        }
        val restored=synchronized(this) {
            if(history.isEmpty()) {
                false
            } else {
                val snapshot=history.removeLast()
                if(snapshot.isRecycled) {
                    false
                } else {
                    val replacement=try {
                        snapshot.copy(Bitmap.Config.ARGB_8888,false)
                    } catch(e:Exception) {
                        Log.e("MandelTouch","Undo snapshot could not be copied",e)
                        null
                    }
                    snapshot.recycle()
                    if(replacement==null) {
                        false
                    } else {
                        val old=drawing
                        drawing=replacement
                        drawingCanvas=Canvas(replacement)
                        old?.recycle()
                        true
                    }
                }
            }
        }
        if(restored) uploadDrawing()
        return restored
    }

    fun clearDrawing() {
        synchronized(fingers) { fingers.clear(); handler.removeCallbacks(ticker) }
        synchronized(this) { drawingCanvas?.drawColor(Color.TRANSPARENT,PorterDuff.Mode.CLEAR); history.forEach { if(it !== drawing) it.recycle() }; history.clear() }
        uploadDrawing()
    }

    fun capture(callback:(Bitmap?)->Unit) {
        queueEvent {
            try {
                val buffer=ByteBuffer.allocateDirect(widthPx*heightPx*4).order(ByteOrder.nativeOrder())
                GLES20.glReadPixels(0,0,widthPx,heightPx,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,buffer)
                val raw=IntArray(widthPx*heightPx)
                for(y in 0 until heightPx) for(x in 0 until widthPx) {
                    val p=(y*widthPx+x)*4
                    val r=buffer.get(p).toInt() and 255; val g=buffer.get(p+1).toInt() and 255
                    val b=buffer.get(p+2).toInt() and 255
                    raw[(heightPx-1-y)*widthPx+x]=Color.rgb(r,g,b)
                }
                val bmp=Bitmap.createBitmap(raw,widthPx,heightPx,Bitmap.Config.ARGB_8888)
                post { callback(bmp) }
            } catch(e:Exception) { post { callback(null) } }
        }
    }

    fun toggleRecording(callback:(Boolean,String)->Unit) {
        synchronized(recordingLock) {
            if(recording) {
                queueEvent {
                    try {
                        val path=recorder?.finish().orEmpty()
                        recorder=null; recording=false
                        post { callback(false,"MP4 gespeichert: Movies/MandelTouch") }
                    } catch(e:Exception) {
                        recorder=null; recording=false
                        post { callback(false,"MP4-Fehler: ${e.message}") }
                    }
                }
            } else {
                queueEvent {
                    try {
                        val w=widthPx and -2; val h=heightPx and -2
                        recorder=Mp4Recorder(context,w,h)
                        recording=true; lastVideoFrame=0L
                        post { callback(true,"Aufnahme läuft") }
                    } catch(e:Exception) {
                        recorder=null; recording=false
                        post { callback(false,"MP4-Start fehlgeschlagen: ${e.message}") }
                    }
                }
            }
        }
    }

    fun releaseRecorder() {
        synchronized(recordingLock) {
            if(recording) {
                queueEvent { try { recorder?.finish() } catch(_:Exception) {}; recorder=null; recording=false }
            }
        }
    }
}