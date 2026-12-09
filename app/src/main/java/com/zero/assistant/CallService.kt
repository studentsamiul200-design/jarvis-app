package com.zero.assistant

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.*
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Keeps the call alive while the app is in the background or the screen is off. */
class CallService : Service() {
    companion object {
        const val START = "start"
        const val END = "end"
        const val MUTE = "mute"
        const val DEFAULT_MODEL = "gemini-4-live"
        const val DEFAULT_VOICE = "Charon"
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var audio: AudioIO
    @Volatile private var client: LiveClient? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var resumeHandle: String? = null
    private var retries = 0
    private var readyAt = 0L
    private val reconnect = Runnable { connect() }
    private lateinit var tools: Tools
    // one action at a time, in the order the model asked
    private val worker = Executors.newSingleThreadExecutor()
    private val cancelled: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        audio = AudioIO(this)
        tools = Tools(applicationContext) { client?.sendImage(it) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> if (!CallState.active) startCall()
            MUTE -> if (CallState.active) {
                CallState.muted = !CallState.muted
                CallState.changed()
            } else stopSelf()
            else -> end("কল শেষ")
        }
        return START_NOT_STICKY
    }

    private fun startCall() {
        CallState.active = true
        CallState.connected = false
        CallState.muted = false
        CallState.startedAt = 0L
        CallState.endTurn()
        resumeHandle = null
        retries = 0
        readyAt = 0L
        try {
            showNotification()
        } catch (e: Exception) {
            Logs.add("ব্যাকগ্রাউন্ড কল চালু হয়নি: ${e.message}")
            end("শুরু হয়নি, লগ দেখুন")
            return
        }
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "zero:call")
            .apply { acquire(60 * 60 * 1000L) }
        ControlService.instance?.showStopButton(true)
        CallState.status = "কল যাচ্ছে..."
        CallState.changed()
        connect()
    }

    private fun connect() {
        if (!CallState.active) return
        val prefs = getSharedPreferences("zero", Context.MODE_PRIVATE)
        var current: LiveClient? = null
        // ignore late events from a connection that was already replaced
        fun post(block: () -> Unit) {
            main.post { if (client === current && CallState.active) block() }
        }

        current = LiveClient(
            prefs.getString("key", "").orEmpty(),
            prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL,
            prefs.getString("voice", DEFAULT_VOICE) ?: DEFAULT_VOICE,
            resumeHandle,
            prefs.getBoolean("search", false),
            Memory.brief(this),
            object : LiveClient.Listener {
                override fun onReady() = post { ready() }
                override fun onAudio(data: ByteArray) = post { audio.play(data) }
                override fun onInterrupted() = post { audio.interrupt(); CallState.endTurn() }
                override fun onTurnComplete() = post {
                    CallState.endTurn()
                    worker.execute { tools.turnDone() }
                }
                override fun onText(who: String, text: String) = post {
                    if (who != "ZERO") worker.execute { tools.heard(text) }
                    CallState.addText(who, text)
                }
                override fun onResumeHandle(handle: String) = post { resumeHandle = handle }
                override fun onClosed(reason: String) = post { dropped(reason) }
                override fun onToolCall(id: String, name: String, args: JSONObject) =
                    post { runTool(current, id, name, args) }
                override fun onToolCancelled(ids: List<String>) = post { cancelled.addAll(ids) }
            })
        client = current
        try {
            current?.connect()
        } catch (e: Exception) {
            Logs.add("শুরু করা যায়নি: ${e.javaClass.simpleName}. API key ঠিক আছে কিনা দেখুন")
            end("শুরু হয়নি, লগ দেখুন")
        }
    }

    private fun runTool(source: LiveClient?, id: String, name: String, args: JSONObject) {
        Logs.add("টুল: $name")
        worker.execute {
            if (!CallState.active || cancelled.contains(id)) return@execute
            val result = tools.execute(name, args)
            if (!result.optBoolean("ok")) Logs.add("টুল $name: ${result.optString("error")}")
            if (!cancelled.contains(id) && client === source) source?.sendToolResponse(id, name, result)
        }
    }

    private fun ready() {
        try {
            val hd = getSharedPreferences("zero", Context.MODE_PRIVATE).getBoolean("hd", false)
            audio.start(hd) { chunk ->
                // while muted send silence, so the server still hears the turn end
                client?.sendAudio(if (CallState.muted) ByteArray(chunk.size) else chunk)
            }
        } catch (e: Exception) {
            Logs.add("অডিও এরর: ${e.message}")
            end("অডিও এরর, লগ দেখুন")
            return
        }
        // on a new call ZERO speaks first; not again after a reconnect
        if (CallState.startedAt == 0L) {
            client?.sendText("(The call has just connected. You speak first: greet your Chief " +
                "in character, in Bangla, ask how things are going. One or two lively " +
                "sentences, different from last time. No tools.)")
        }
        readyAt = SystemClock.elapsedRealtime()
        if (CallState.startedAt == 0L) CallState.startedAt = readyAt
        CallState.connected = true
        CallState.status = "কলে আছেন"
        Logs.add("সেশন রেডি")
        CallState.changed()
    }

    private fun dropped(reason: String) {
        Logs.add(reason)
        client?.close()
        client = null
        // never connected at all: almost always a wrong key or model, so stop
        if (CallState.startedAt == 0L) { end("কানেক্ট হয়নি, লগ দেখুন"); return }
        if (SystemClock.elapsedRealtime() - readyAt > 30_000) retries = 0
        retries++
        if (retries > 4) { end("কল কেটে গেছে, লগ দেখুন"); return }
        if (retries > 2) resumeHandle = null
        CallState.connected = false
        CallState.status = "আবার কানেক্ট হচ্ছে..."
        CallState.endTurn()
        CallState.changed()
        main.postDelayed(reconnect, retries * 1000L)
    }

    private fun end(message: String) {
        main.removeCallbacks(reconnect)
        client?.close()
        client = null
        audio.stop()
        ControlService.instance?.showStopButton(false)
        cancelled.clear()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        CallState.active = false
        CallState.connected = false
        CallState.status = message
        CallState.endTurn()
        CallState.changed()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun showNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("call", "ZERO কল", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val hangUp = PendingIntent.getService(this, 1,
            Intent(this, CallService::class.java).setAction(END), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, "call")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("ZERO")
            .setContentText("কল চলছে")
            .setContentIntent(open)
            .setOngoing(true)
            .setUsesChronometer(true)
            .addAction(Notification.Action.Builder(null, "কল কাটুন", hangUp).build())
            .build()
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(1, notification)
        }
    }

    override fun onDestroy() {
        if (CallState.active) end("কল শেষ")
        worker.shutdownNow()
        super.onDestroy()
    }
}
