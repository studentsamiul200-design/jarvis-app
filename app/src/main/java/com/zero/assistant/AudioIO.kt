package com.zero.assistant

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/** Mic: 16 kHz PCM16 mono in. Speaker: 24 kHz PCM16 mono out. */
class AudioIO(context: Context) {
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val queue = LinkedBlockingQueue<ByteArray>()
    @Volatile private var running = false
    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private var echo: AcousticEchoCanceler? = null
    private var recordThread: Thread? = null
    private var playThread: Thread? = null

    // re-route when Bluetooth or a headset is connected or removed during a call
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) { if (running) route() }
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) { if (running) route() }
    }

    @SuppressLint("MissingPermission")
    fun start(onChunk: (ByteArray) -> Unit) {
        if (running) return
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        route()

        val inMin = AudioRecord.getMinBufferSize(16000,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(inMin, 6400))
        check(rec.state == AudioRecord.STATE_INITIALIZED) { "মাইক চালু করা যায়নি" }
        if (AcousticEchoCanceler.isAvailable()) {
            echo = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
        }

        val outMin = AudioTrack.getMinBufferSize(24000,
            AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val out = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder()
                .setSampleRate(24000)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(outMin, 9600))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        record = rec
        track = out
        running = true
        manager.registerAudioDeviceCallback(devices, Handler(Looper.getMainLooper()))
        rec.startRecording()
        out.play()

        recordThread = thread {
            val buf = ByteArray(1280) // 40 ms
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n > 0) onChunk(buf.copyOf(n))
                else if (n < 0) { Logs.add("মাইক রিড এরর: $n"); break }
            }
        }
        playThread = thread {
            try {
                while (running) {
                    val data = queue.take()
                    out.write(data, 0, data.size)
                }
            } catch (_: InterruptedException) {
            }
        }
    }

    fun play(data: ByteArray) { if (running) queue.offer(data) }

    /** The user started talking over the reply: drop what is still waiting. */
    fun interrupt() {
        queue.clear()
        track?.run { pause(); flush(); play() }
    }

    fun stop() {
        if (!running) return
        running = false
        manager.unregisterAudioDeviceCallback(devices)
        queue.clear()
        runCatching { record?.stop() }
        runCatching { track?.pause(); track?.flush() }
        playThread?.interrupt()
        recordThread?.join(500)
        playThread?.join(500)
        echo?.release(); record?.release(); track?.release()
        echo = null; record = null; track = null
        restoreRoute()
    }

    /** Bluetooth first, then a wired or USB headset, and the loudspeaker last. */
    @Suppress("DEPRECATION")
    private fun route() {
        val wired = listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET)
        if (Build.VERSION.SDK_INT >= 31) {
            val order = listOf(AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO) + wired + AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            val available = manager.availableCommunicationDevices
            val target = order.firstNotNullOfOrNull { type -> available.firstOrNull { it.type == type } }
                ?: return
            val ok = manager.setCommunicationDevice(target)
            Logs.add("অডিও: ${target.productName} (টাইপ ${target.type}) ${if (ok) "চালু" else "ব্যর্থ"}")
        } else {
            val types = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
            if (AudioDeviceInfo.TYPE_BLUETOOTH_SCO in types) {
                manager.isSpeakerphoneOn = false
                manager.startBluetoothSco()
                manager.isBluetoothScoOn = true
                Logs.add("অডিও: ব্লুটুথ")
            } else {
                manager.isSpeakerphoneOn = types.none { it in wired }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun restoreRoute() {
        if (Build.VERSION.SDK_INT >= 31) {
            manager.clearCommunicationDevice()
        } else {
            manager.stopBluetoothSco()
            manager.isBluetoothScoOn = false
            manager.isSpeakerphoneOn = false
        }
        manager.mode = AudioManager.MODE_NORMAL
    }
}
