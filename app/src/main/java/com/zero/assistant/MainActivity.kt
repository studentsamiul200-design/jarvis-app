package com.zero.assistant

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.WindowManager
import android.widget.*

class MainActivity : Activity() {
    private lateinit var arc: ArcView
    private lateinit var status: TextView
    private lateinit var caption: TextView
    private lateinit var toggle: Button
    private lateinit var audio: AudioIO
    private var client: LiveClient? = null
    private var speaker = ""

    private val prefs by lazy { getSharedPreferences("zero", Context.MODE_PRIVATE) }
    private val defaultModel = "gemini-4-live"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        audio = AudioIO(this)
        val pad = (16 * resources.displayMetrics.density).toInt()

        val logButton = Button(this).apply { text = "লগ"; setOnClickListener { showLogs() } }
        val settingsButton = Button(this).apply { text = "⚙"; setOnClickListener { showSettings() } }
        val top = LinearLayout(this).apply {
            gravity = Gravity.END
            addView(logButton)
            addView(settingsButton)
        }
        arc = ArcView(this)
        status = label("বন্ধ আছে", 18f)
        caption = label("", 15f).apply { maxLines = 4 }
        toggle = Button(this).apply {
            text = "START"
            textSize = 20f
            setOnClickListener { if (client == null) startSession() else stopSession("বন্ধ আছে") }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(8, 12, 18))
            setPadding(pad, pad, pad, pad)
            fitsSystemWindows = true
            addView(top, LinearLayout.LayoutParams(-1, -2))
            addView(arc, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(status, LinearLayout.LayoutParams(-1, -2))
            addView(caption, LinearLayout.LayoutParams(-1, -2))
            addView(toggle, LinearLayout.LayoutParams(-1, -2))
        }
        setContentView(root)
    }

    private fun label(value: String, size: Float) = TextView(this).apply {
        text = value
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setPadding(0, 12, 0, 12)
    }

    private fun startSession() {
        val key = prefs.getString("key", "").orEmpty()
        if (key.isEmpty()) { showSettings(); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        val model = prefs.getString("model", defaultModel) ?: defaultModel
        status.text = "কানেক্ট হচ্ছে..."
        toggle.text = "STOP"
        caption.text = ""
        speaker = ""
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        var current: LiveClient? = null
        // ignore late events from a session that was already stopped
        fun ui(block: () -> Unit) = runOnUiThread { if (client === current) block() }

        current = LiveClient(key, model, object : LiveClient.Listener {
            override fun onReady() = ui {
                try {
                    val target = current!!
                    audio.start { target.sendAudio(it) }
                    arc.active = true
                    status.text = "শুনছি, কথা বলুন"
                    Logs.add("সেশন রেডি")
                } catch (e: Exception) {
                    Logs.add("অডিও এরর: ${e.message}")
                    stopSession("অডিও এরর, লগ দেখুন")
                }
            }

            override fun onAudio(data: ByteArray) = ui { audio.play(data) }

            override fun onInterrupted() = ui { audio.interrupt() }

            override fun onText(who: String, text: String) = ui {
                if (who != speaker) { speaker = who; caption.text = "$who: " }
                caption.text = (caption.text.toString() + text).takeLast(160)
            }

            override fun onClosed(reason: String) = ui {
                Logs.add(reason)
                stopSession("কানেকশন বন্ধ, লগ দেখুন")
            }
        })
        client = current
        try {
            current?.connect()
        } catch (e: Exception) {
            Logs.add("শুরু করা যায়নি: ${e.javaClass.simpleName}. API key ঠিক আছে কিনা দেখুন")
            stopSession("শুরু হয়নি, লগ দেখুন")
        }
    }

    private fun stopSession(message: String) {
        client?.close()
        client = null
        audio.stop()
        arc.active = false
        status.text = message
        toggle.text = "START"
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun showSettings() {
        val keyBox = EditText(this).apply {
            hint = "Gemini API key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("key", ""))
        }
        val modelBox = EditText(this).apply {
            hint = "মডেলের নাম"
            setSingleLine()
            setText(prefs.getString("model", defaultModel))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
            addView(keyBox)
            addView(modelBox)
        }
        AlertDialog.Builder(this)
            .setTitle("সেটিংস")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                prefs.edit()
                    .putString("key", keyBox.text.toString().trim())
                    .putString("model", modelBox.text.toString().trim()
                        .removePrefix("models/").ifEmpty { defaultModel })
                    .apply()
                Toast.makeText(this, "সেভ হয়েছে", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showLogs() {
        val view = TextView(this).apply {
            text = Logs.text()
            setTextIsSelectable(true)
            setPadding(40, 24, 40, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("লগ")
            .setView(ScrollView(this).apply { addView(view) })
            .setPositiveButton("Copy") { _, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("ZERO log", Logs.text()))
            }
            .setNeutralButton("Clear") { _, _ -> Logs.clear() }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) startSession()
        else Logs.add("মাইক পারমিশন দেওয়া হয়নি")
    }

    override fun onStop() {
        super.onStop()
        if (client != null) stopSession("বন্ধ আছে")
    }
}
