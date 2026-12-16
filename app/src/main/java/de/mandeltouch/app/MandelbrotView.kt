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
                              var speed: Float, var size: Float, val started: Long, var seed: Int)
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
                drawing?.recycle()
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
                    fingers[id]=Finger(x,y,x,y,0f,size,now,id*7919+now.toInt())
                    grow(fingers[id]!!,id); uploadDrawing()
                    handler.removeCallbacks(ticker); handler.postDelayed(ticker,65L)
                }
                MotionEvent.ACTION_MOVE -> {
                    for(i in 0 until event.pointerCount) {
                        val id=event.getPointerId(i); val f=fingers[id]?:continue
                        val x=event.getX(i); val y=event.getY(i)
                        val distance=hypot(x-f.lastX,y-f.lastY)
                        f.speed=(distance/65f).coerceIn(0f,8f)
                        f.x=x; f.y=y
                        val touch=event.getTouchMajor(i)
                        f.size=(touch.coerceAtLeast(22f)*0.48f).coerceIn(10f,58f)
                        if(distance>0.5f) {
                            synchronized(this) {
                                val c=drawingCanvas
                                if(c!=null) {
                                    val col=spectrum(f.speed)
                                    paint.style=Paint.Style.STROKE
                                    paint.strokeCap=Paint.Cap.ROUND
                                    paint.strokeJoin=Paint.Join.ROUND
                                    paint.strokeWidth=(f.size*0.72f).coerceIn(5f,42f)
                                    paint.color=Color.argb(235,Color.red(col),Color.green(col),Color.blue(col))
                                    c.drawLine(f.lastX,f.lastY,x,y,paint)
                                    val steps=ceil(distance/5f).toInt().coerceIn(1,80)
                                    for(k in 1..steps) {
                                        val t=k.toFloat()/steps
                                        val px=f.lastX+(x-f.lastX)*t
                                        val py=f.lastY+(y-f.lastY)*t
                                        if(k%3==0) sprout(c,px,py,f.size*0.65f,col,f.seed+k+now.toInt()/90)
                                    }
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
            val elapsed=((System.currentTimeMillis()-f.started)/1000f).coerceAtLeast(0f)
            val radius=(f.size*0.7f+elapsed*10f).coerceAtMost(190f)
            val color=spectrum(f.speed)
            val halo=Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color=Color.argb(18,Color.red(color),Color.green(color),Color.blue(color))
                style=Paint.Style.FILL
            }
            c.drawCircle(f.x,f.y,(f.size*0.55f).coerceAtLeast(8f),halo)
            val rnd=java.util.Random((f.seed.toLong()+elapsed.toInt()*31L+id).toLong())
            val count=12
            for(n in 0 until count) {
                val angle=2.0*PI*n/count+rnd.nextDouble()*0.16
                val reach=radius*(0.45f+rnd.nextFloat()*0.55f)
                val sx=f.x+cos(angle).toFloat()*f.size*0.22f
                val sy=f.y+sin(angle).toFloat()*f.size*0.22f
                val ex=f.x+cos(angle).toFloat()*reach
                val ey=f.y+sin(angle).toFloat()*reach
                val bend=(rnd.nextFloat()-0.5f)*radius*0.34f
                val mx=(sx+ex)*0.5f-cos(angle).toFloat()*bend
                val my=(sy+ey)*0.5f-sin(angle).toFloat()*bend
                val path=Path().apply { moveTo(sx,sy); quadTo(mx,my,ex,ey) }
                paint.style=Paint.Style.STROKE
                paint.strokeCap=Paint.Cap.ROUND
                paint.strokeWidth=(f.size*0.11f).coerceIn(1.2f,5f)
                paint.color=Color.argb(185,Color.red(color),Color.green(color),Color.blue(color))
                c.drawPath(path,paint)
                val branchAngle=angle+(if(n%2==0) 1 else -1)*(0.35+rnd.nextDouble()*0.55)
                val bx=sx+(ex-sx)*0.58f
                val by=sy+(ey-sy)*0.58f
                val branchLength=reach*(0.28f+rnd.nextFloat()*0.24f)
                val branch=Path().apply {
                    moveTo(bx,by)
                    quadTo(bx+cos(branchAngle+0.35).toFloat()*branchLength*0.45f,
                           by+sin(branchAngle+0.35).toFloat()*branchLength*0.45f,
                           bx+cos(branchAngle).toFloat()*branchLength,
                           by+sin(branchAngle).toFloat()*branchLength)
                }
                paint.strokeWidth=(f.size*0.065f).coerceIn(0.9f,3f)
                paint.color=Color.argb(145,Color.red(color),Color.green(color),Color.blue(color))
                c.drawPath(branch,paint)
            }
        }
    }

    private fun sprout(c:Canvas,x:Float,y:Float,size:Float,color:Int,seed:Int) {
        val rnd=java.util.Random(seed.toLong())
        repeat(2) { n ->
            val angle=rnd.nextDouble()*2.0*PI
            val len=size*(0.9f+rnd.nextFloat()*1.8f)
            val path=Path().apply {
                moveTo(x,y)
                quadTo(x+cos(angle+0.4).toFloat()*len*0.55f,
                       y+sin(angle+0.4).toFloat()*len*0.55f,
                       x+cos(angle).toFloat()*len,
                       y+sin(angle).toFloat()*len)
            }
            paint.style=Paint.Style.STROKE
            paint.strokeCap=Paint.Cap.ROUND
            paint.strokeWidth=(size*0.10f).coerceAtLeast(1f)
            paint.color=Color.argb(155,Color.red(color),Color.green(color),Color.blue(color))
            c.drawPath(path,paint)
        }
    }

    private fun spectrum(speed:Float):Int {
        val stops=intArrayOf(Color.rgb(105,0,0),Color.RED,Color.YELLOW,Color.GREEN,Color.CYAN,Color.BLUE,Color.rgb(75,0,150))
        val t=(speed/5f).coerceIn(0f,0.999f)*(stops.size-1)
        val i=t.toInt(); val q=t-i
        return Color.rgb(
            (Color.red(stops[i])*(1-q)+Color.red(stops[i+1])*q).toInt(),
            (Color.green(stops[i])*(1-q)+Color.green(stops[i+1])*q).toInt(),
            (Color.blue(stops[i])*(1-q)+Color.blue(stops[i+1])*q).toInt())
    }

    private fun saveHistory() {
        synchronized(this) {
            drawing?.let {
                history.addLast(it.copy(Bitmap.Config.ARGB_8888,false))
                while(history.size>8) history.removeFirst().recycle()
            }
        }
    }

    fun undo() {
        synchronized(this) {
            if(history.isNotEmpty()) {
                drawing?.recycle()
                drawing=history.removeLast()
                drawingCanvas=Canvas(drawing!!)
            }
        }
        uploadDrawing()
    }

    fun clearDrawing() {
        synchronized(fingers) { fingers.clear(); handler.removeCallbacks(ticker) }
        synchronized(this) { drawingCanvas?.drawColor(Color.TRANSPARENT,PorterDuff.Mode.CLEAR); history.forEach{it.recycle()}; history.clear() }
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