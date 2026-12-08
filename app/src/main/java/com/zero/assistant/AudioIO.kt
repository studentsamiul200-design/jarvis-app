package com.zero.assistant

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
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

    @SuppressLint("MissingPermission")
    fun start(onChunk: (ByteArray) -> Unit) {
        if (running) return
        routeToSpeaker()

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

    @Suppress("DEPRECATION")
    private fun routeToSpeaker() {
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        // keep a connected headset; otherwise use the loudspeaker
        val headset = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        if (headset) return
        if (Build.VERSION.SDK_INT >= 31) {
            manager.availableCommunicationDevices
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                ?.let { manager.setCommunicationDevice(it) }
        } else {
            manager.isSpeakerphoneOn = true
        }
    }

    @Suppress("DEPRECATION")
    private fun restoreRoute() {
        if (Build.VERSION.SDK_INT >= 31) manager.clearCommunicationDevice()
        else manager.isSpeakerphoneOn = false
        manager.mode = AudioManager.MODE_NORMAL
    }
}
