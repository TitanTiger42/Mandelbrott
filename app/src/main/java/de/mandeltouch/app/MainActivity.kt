package de.mandeltouch.app

import android.app.Activity
import android.os.Bundle
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.Toast
import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var fractal: MandelbrotView
    private lateinit var toolbar: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE

        fractal = MandelbrotView(this)
        val root = FrameLayout(this)
        val canvasParams = FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = dp(54) }
        root.addView(fractal, canvasParams)

        toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(6, 5, 6, 5)
            setBackgroundColor(Color.argb(218, 12, 14, 24))
        }
        addTool("Reset") { fractal.clearDrawing(); toast("Bild zurückgesetzt") }
        addTool("Undo") { toast(if(fractal.undo()) "Letzte Spur entfernt" else "Nichts zum Rückgängigmachen") }
        addTool("◐") { val white=fractal.toggleBackground(); toast(if(white) "Weißer Hintergrund" else "Schwarzer Hintergrund") }
        addTool("JPG") { exportJpg() }
        addTool("MP4") { toggleRecording() }

        val barParams = FrameLayout.LayoutParams(-1, dp(54), Gravity.BOTTOM)
        root.addView(toolbar, barParams)
        setContentView(root)
    }

    private fun addTool(label: String, action: () -> Unit) {
        val button = Button(this).apply {
            text = label
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(9), 0, dp(9), 0)
            setOnClickListener { action() }
        }
        toolbar.addView(button, LinearLayout.LayoutParams(0, -1, 1f))
    }

    private fun toggleRecording() {
        fractal.toggleRecording { active, message ->
            runOnUiThread {
                val button = toolbar.getChildAt(4) as Button
                button.text = if (active) "STOP" else "MP4"
                toast(message)
            }
        }
    }

    private fun exportJpg() {
        fractal.capture { bitmap ->
            if (bitmap == null) {
                toast("Bildexport fehlgeschlagen")
                return@capture
            }
            Thread {
                try {
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val name = "MandelTouch_$stamp.jpg"
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        if (Build.VERSION.SDK_INT >= 29) {
                            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/MandelTouch")
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        }
                    }
                    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("Datei konnte nicht angelegt werden")
                    contentResolver.openOutputStream(uri)?.use { out ->
                        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)) throw IllegalStateException("JPEG-Encoding fehlgeschlagen")
                    }
                    if (Build.VERSION.SDK_INT >= 29) {
                        val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                        contentResolver.update(uri, done, null, null)
                    }
                    bitmap.recycle()
                    runOnUiThread { toast("JPG in Bilder/MandelTouch gespeichert") }
                } catch (e: Exception) {
                    runOnUiThread { toast("JPG-Export: ${e.message}") }
                }
            }.start()
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    override fun onResume() {
        super.onResume()
        if (::fractal.isInitialized) fractal.onResume()
    }

    override fun onPause() {
        if (::fractal.isInitialized) fractal.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        if (::fractal.isInitialized) fractal.releaseRecorder()
        super.onDestroy()
    }
}