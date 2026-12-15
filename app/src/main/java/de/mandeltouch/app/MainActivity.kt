package de.mandeltouch.app

import android.app.Activity
import android.os.Bundle
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private var graphicsView: MandelbrotView? = null
    private var graphicsStarted = false

    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                openFileOutput("mandeltouch_crash.txt", MODE_PRIVATE).use { out ->
                    out.write(("Thread: " + thread.name + "\n" + android.util.Log.getStackTraceString(error)).toByteArray(Charsets.UTF_8))
                }
            } catch (_: Exception) {}
            previous?.uncaughtException(thread, error)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLogger()
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28, 28, 28, 28)
            setBackgroundColor(Color.rgb(12, 12, 18))
        }
        val title = TextView(this).apply {
            text = "MandelTouch – Diagnose 2"
            textSize = 23f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        val message = TextView(this).apply {
            text = "Dieser Test verwendet eine besonders kompatible OpenGL-Konfiguration (RGB565)."
            textSize = 16f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(0, 24, 0, 28)
        }
        val test = Button(this).apply {
            text = "Grafiktest starten"
            isAllCaps = false
            setOnClickListener {
                try {
                    graphicsView = MandelbrotView(this@MainActivity)
                    setContentView(graphicsView)
                    graphicsView?.onResume()
                    graphicsStarted = true
                } catch (e: Throwable) {
                    Toast.makeText(this@MainActivity, "Grafikstart fehlgeschlagen: " + (e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
                    graphicsView = null
                    setContentView(root)
                }
            }
        }
        root.addView(title)
        root.addView(message)
        root.addView(test)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        if (graphicsStarted) graphicsView?.onResume()
    }

    override fun onPause() {
        graphicsView?.onPause()
        super.onPause()
    }
}
