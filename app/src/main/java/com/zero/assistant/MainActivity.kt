package com.zero.assistant

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.*
import android.provider.Settings
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.*

class MainActivity : Activity() {
    private lateinit var arc: ArcView
    private lateinit var status: TextView
    private lateinit var callButton: Button
    private lateinit var muteButton: Button
    private lateinit var chatButton: Button
    private lateinit var chatScroll: ScrollView
    private lateinit var chatList: LinearLayout

    private val prefs by lazy { getSharedPreferences("zero", Context.MODE_PRIVATE) }
    private val voices = arrayOf("Charon", "Orus", "Puck", "Fenrir")
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            showStatus()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()

        val top = LinearLayout(this).apply {
            gravity = Gravity.END
            addView(button("লগ") { showLogs() })
            addView(button("⚙") { showSettings() })
        }
        arc = ArcView(this)
        status = TextView(this).apply {
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(0, 12, 0, 12)
        }
        muteButton = button("মিউট") { send(CallService.MUTE) }
        callButton = button("START") { if (CallState.active) send(CallService.END) else startCall() }
        val controls = LinearLayout(this).apply {
            addView(muteButton, LinearLayout.LayoutParams(0, -2, 1f))
            addView(callButton, LinearLayout.LayoutParams(0, -2, 2f))
        }
        chatList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        chatScroll = ScrollView(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.rgb(16, 24, 34))
            addView(chatList)
        }
        chatButton = button("💬 চ্যাট দেখুন") { toggleChat() }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(8, 12, 18))
            setPadding(pad, pad, pad, pad)
            fitsSystemWindows = true
            addView(top, LinearLayout.LayoutParams(-1, -2))
            addView(arc, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(status, LinearLayout.LayoutParams(-1, -2))
            addView(controls, LinearLayout.LayoutParams(-1, -2))
            addView(chatButton, LinearLayout.LayoutParams(-1, -2))
            addView(chatScroll, LinearLayout.LayoutParams(-1, 0, 1.4f))
        }
        setContentView(root)
        scanApps(false)
    }

    /** Shows every app as it is read. Runs on first start and after apps change. */
    private fun scanApps(force: Boolean) {
        val view = TextView(this).apply { setPadding(48, 24, 48, 24); textSize = 15f }
        Thread {
            if (!force && !Apps.needsScan(applicationContext)) return@Thread
            var dialog: AlertDialog? = null
            val lines = ArrayDeque<String>()
            runOnUiThread {
                if (!isFinishing) dialog = AlertDialog.Builder(this)
                    .setTitle("অ্যাপ স্ক্যান হচ্ছে...")
                    .setView(view)
                    .setPositiveButton("ঠিক আছে", null)
                    .show()
            }
            val found = Apps.scan(applicationContext) { number, total, item ->
                lines.addLast("$number/$total  ${item.label}")
                if (lines.size > 8) lines.removeFirst()
                val shown = lines.joinToString("\n")
                runOnUiThread { view.text = shown }
                Thread.sleep(25)
            }
            runOnUiThread {
                dialog?.setTitle("স্ক্যান শেষ")
                view.text = "মোট ${found.size}টা অ্যাপ সেভ হয়েছে"
            }
        }.start()
    }

    private fun editPersonality() {
        val box = EditText(this).apply {
            setText(Memory.personality(this@MainActivity))
            textSize = 13f
            gravity = Gravity.TOP
        }
        AlertDialog.Builder(this)
            .setTitle("পার্সোনালিটি (পরের কল থেকে)")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save") { _, _ -> Memory.setPersonality(this, box.text.toString()) }
            .setNeutralButton("আসলটা ফেরাও") { _, _ -> Memory.setPersonality(this, null) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickPersonalityFile() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/*"), 2)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != 2 || resultCode != RESULT_OK || uri == null) return
        runCatching {
            val text = contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            Memory.setPersonality(this, text)
            Toast.makeText(this, "পার্সোনালিটি বসেছে", Toast.LENGTH_SHORT).show()
        }.onFailure { Logs.add("ফাইল পড়া যায়নি: ${it.message}") }
    }

    private fun showMemory() {
        AlertDialog.Builder(this)
            .setTitle("ZERO-র স্মৃতি")
            .setMessage(Memory.describe(this))
            .setPositiveButton("Close", null)
            .setNeutralButton("সব মুছুন") { _, _ -> Memory.clear(this) }
            .show()
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { action() }
    }

    override fun onStart() {
        super.onStart()
        CallState.onChange = { render() }
        render()
        handler.post(tick)
    }

    override fun onStop() {
        super.onStop()
        // the call itself keeps running in CallService
        CallState.onChange = null
        handler.removeCallbacks(tick)
    }

    private fun render() {
        showStatus()
        arc.active = CallState.connected
        callButton.text = if (CallState.active) "STOP" else "START"
        muteButton.isEnabled = CallState.active
        muteButton.text = if (CallState.muted) "আনমিউট" else "মিউট"
        renderChat()
    }

    private fun showStatus() {
        var text = CallState.status
        if (CallState.active && CallState.startedAt > 0) {
            val seconds = (SystemClock.elapsedRealtime() - CallState.startedAt) / 1000
            text += "  " + DateUtils.formatElapsedTime(seconds)
        }
        status.text = text
    }

    private fun toggleChat() {
        val open = chatScroll.visibility != View.VISIBLE
        chatScroll.visibility = if (open) View.VISIBLE else View.GONE
        chatButton.text = if (open) "চ্যাট লুকান" else "💬 চ্যাট দেখুন"
        renderChat()
    }

    private fun renderChat() {
        if (chatScroll.visibility != View.VISIBLE) return
        val messages = CallState.chat
        while (chatList.childCount < messages.size) {
            chatList.addView(TextView(this).apply {
                textSize = 15f
                setPadding(24, 12, 24, 12)
                setTextIsSelectable(true)
            })
        }
        messages.forEachIndexed { i, message ->
            val view = chatList.getChildAt(i) as TextView
            val line = "${message.who}: ${message.text.trim()}"
            if (view.text.toString() != line) {
                view.text = line
                view.setTextColor(
                    if (message.who == "ZERO") Color.rgb(0, 229, 255) else Color.WHITE)
            }
        }
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun send(action: String) {
        startService(Intent(this, CallService::class.java).setAction(action))
    }

    private fun startCall() {
        if (prefs.getString("key", "").isNullOrEmpty()) { showSettings(); return }
        val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) launchCall() else requestPermissions(missing.toTypedArray(), 1)
    }

    private fun launchCall() {
        startForegroundService(Intent(this, CallService::class.java).setAction(CallService.START))
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (results.isEmpty()) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            launchCall()
        } else {
            Logs.add("মাইক পারমিশন দেওয়া হয়নি")
        }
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
            setText(prefs.getString("model", CallService.DEFAULT_MODEL))
        }
        val nameBox = EditText(this).apply {
            hint = "আপনার নাম"
            setSingleLine()
            setText(prefs.getString("user", ""))
        }
        val voiceBox = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item, voices)
            setSelection(maxOf(0, voices.indexOf(prefs.getString("voice", CallService.DEFAULT_VOICE))))
        }
        val hdBox = CheckBox(this).apply {
            text = "HD সাউন্ড (ব্লুটুথে ফোনের মাইক ব্যবহার হবে)"
            isChecked = prefs.getBoolean("hd", false)
        }
        val searchBox = CheckBox(this).apply {
            text = "Google Search (পেইড API key লাগতে পারে)"
            isChecked = prefs.getBoolean("search", false)
        }
        val pictureBox = CheckBox(this).apply {
            text = "দরকারে স্ক্রিনের ছবি দেখতে দিন (Google-এ যাবে)"
            isChecked = prefs.getBoolean("picture", true)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
            addView(keyBox)
            addView(nameBox)
            addView(modelBox)
            addView(TextView(this@MainActivity).apply { text = "পুরুষ কণ্ঠ (পরের কল থেকে)" })
            addView(voiceBox)
            addView(hdBox)
            addView(searchBox)
            addView(pictureBox)
            addView(button("পার্সোনালিটি এডিট") { editPersonality() })
            addView(button("পার্সোনালিটি ফাইল বসান") { pickPersonalityFile() })
            addView(button("স্মৃতি দেখুন") { showMemory() })
            addView(button("অ্যাপ আবার স্ক্যান") { scanApps(true) })
            addView(button(if (ControlService.instance != null) "ফোন কন্ট্রোল: চালু ✓"
                else "ফোন কন্ট্রোল চালু করুন") { openAccessibility() })
        }
        AlertDialog.Builder(this)
            .setTitle("সেটিংস")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save") { _, _ ->
                prefs.edit()
                    .putString("key", keyBox.text.toString().trim())
                    .putString("user", nameBox.text.toString().trim())
                    .putString("model", modelBox.text.toString().trim()
                        .removePrefix("models/").ifEmpty { CallService.DEFAULT_MODEL })
                    .putString("voice", voices[voiceBox.selectedItemPosition])
                    .putBoolean("hd", hdBox.isChecked)
                    .putBoolean("search", searchBox.isChecked)
                    .putBoolean("picture", pictureBox.isChecked)
                    .apply()
                Toast.makeText(this, "সেভ হয়েছে", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openAccessibility() {
        AlertDialog.Builder(this)
            .setTitle("ফোন কন্ট্রোল")
            .setMessage(getString(R.string.access_description) +
                "\n\nব্যাংকিং বা গোপন স্ক্রিনে ব্যবহার করবেন না। পরের পাতায় ZERO চালু করুন।")
            .setPositiveButton("চালিয়ে যান") { _, _ ->
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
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
}
