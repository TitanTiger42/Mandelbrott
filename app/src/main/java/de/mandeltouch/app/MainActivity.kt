package de.mandeltouch.app

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import java.io.File

class MainActivity : Activity() {
    private lateinit var art: MandelbrotView
    private var recording = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLogger()
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        art = MandelbrotView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        root.addView(art, LinearLayout.LayoutParams(-1, 0, 1f))
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(12, 12, 18))
            setPadding(4, 5, 4, 5)
        }
        fun tool(label: String, action: () -> Unit) {
            bar.addView(Button(this).apply {
                text = label
                textSize = 11f
                isAllCaps = false
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.rgb(35, 35, 48))
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(0, 48, 1f).apply { setMargins(3, 0, 3, 0) })
        }
        tool("Reset") { art.clear() }
        tool("Undo") { art.undo() }
        tool("JPG") { art.saveJpeg { ok -> Toast.makeText(this, if (ok) "JPG gespeichert" else "Speichern fehlgeschlagen", Toast.LENGTH_SHORT).show() } }
        tool("MP4") {
            if (!recording) {
                art.startVideo { ok ->
                    recording = ok
                    Toast.makeText(this, if (ok) "MP4-Aufnahme läuft" else "MP4-Aufnahme konnte nicht gestartet werden", Toast.LENGTH_SHORT).show()
                }
            } else {
                art.stopVideo { path ->
                    recording = false
                    Toast.makeText(this, if (path != null) "MP4 gespeichert: Movies/MandelTouch" else "MP4 konnte nicht gespeichert werden", Toast.LENGTH_LONG).show()
                }
            }
        }
        root.addView(bar, LinearLayout.LayoutParams(-1, 56))
        setContentView(root)
        showPreviousCrashIfAny()
    }

    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                openFileOutput("mandeltouch_crash.txt", MODE_PRIVATE).use { out ->
                    out.write(("Thread: " + thread.name + "\\n" + android.util.Log.getStackTraceString(error)).toByteArray(Charsets.UTF_8))
                }
            } catch (_: Exception) {}
            previous?.uncaughtException(thread, error)
        }
    }

    private fun showPreviousCrashIfAny() {
        val file = File(filesDir, "mandeltouch_crash.txt")
        if (!file.exists()) return
        val report = try { file.readText().take(5000) } catch (_: Exception) { "Fehlerbericht konnte nicht gelesen werden." }
        file.delete()
        AlertDialog.Builder(this)
            .setTitle("MandelTouch – Fehlerdiagnose")
            .setMessage(report)
            .setPositiveButton("Schließen", null)
            .show()
    }

    override fun onPause() { super.onPause(); if (::art.isInitialized) art.onPause() }
    override fun onResume() { super.onResume(); if (::art.isInitialized) art.onResume() }
}