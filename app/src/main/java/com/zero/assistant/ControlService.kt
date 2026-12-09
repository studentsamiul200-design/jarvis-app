package com.zero.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityWindowInfo
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Reads the screen and performs gestures. Enabled by the user in Android settings. */
class ControlService : AccessibilityService() {
    companion object {
        @Volatile var instance: ControlService? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private var stopButton: View? = null
    @Volatile private var lastChange = 0L
    @Volatile private var forceDeep = false

    override fun onServiceConnected() {
        instance = this
        if (CallState.active) showStopButton(true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        lastChange = SystemClock.uptimeMillis()
    }
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        showStopButton(false)
        instance = null
        return super.onUnbind(intent)
    }

    private fun overlayParams(width: Int, gravityValue: Int) = WindowManager.LayoutParams(
        width, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
    ).apply { gravity = gravityValue }

    /** A small button over every app that ends the call and all actions. */
    fun showStopButton(show: Boolean) {
        main.post {
            val windows = getSystemService(WindowManager::class.java)
            if (show && stopButton == null) {
                val button = Button(this).apply {
                    text = "■ ZERO"
                    setTextColor(Color.WHITE)
                    setBackgroundColor(Color.argb(190, 190, 30, 30))
                    setOnClickListener {
                        startService(Intent(this@ControlService, CallService::class.java)
                            .setAction(CallService.END))
                    }
                }
                val params = overlayParams(WindowManager.LayoutParams.WRAP_CONTENT,
                    Gravity.END or Gravity.CENTER_VERTICAL)
                runCatching { windows.addView(button, params); stopButton = button }
            } else if (!show) {
                stopButton?.let { runCatching { windows.removeView(it) } }
                stopButton = null
            }
        }
    }

    /** Blocks the calling (background) thread until the user taps. No answer means no. */
    fun confirm(question: String): Boolean {
        val latch = CountDownLatch(1)
        var allowed = false
        var shown: View? = null
        val windows = getSystemService(WindowManager::class.java)
        main.post {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.rgb(20, 30, 45))
                setPadding(40, 40, 40, 40)
                addView(TextView(context).apply {
                    text = question
                    textSize = 18f
                    setTextColor(Color.WHITE)
                })
                addView(Button(context).apply {
                    text = "অনুমতি দিন"
                    setOnClickListener { allowed = true; latch.countDown() }
                })
                addView(Button(context).apply {
                    text = "না"
                    setOnClickListener { latch.countDown() }
                })
            }
            runCatching {
                windows.addView(box,
                    overlayParams(WindowManager.LayoutParams.MATCH_PARENT, Gravity.BOTTOM))
                shown = box
            }.onFailure { latch.countDown() }
        }
        latch.await(20, TimeUnit.SECONDS)
        main.post { shown?.let { runCatching { windows.removeView(it) } } }
        Thread.sleep(300)
        return allowed && CallState.active
    }

    /** Visible nodes of the app in front. Only Messenger needs the slow, deep reading. */
    fun nodes(): List<AccessibilityNodeInfo> {
        val deep = forceDeep || frontApp() == "com.facebook.orca"
        setDeep(deep)
        val maxDepth = if (deep) 80 else 40
        val maxNodes = if (deep) 1500 else 500
        val result = ArrayList<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > maxDepth || result.size >= maxNodes) return
            if (node.isVisibleToUser) result.add(node)
            for (i in 0 until node.childCount) walk(node.getChild(i), depth + 1)
        }
        val front = rootInActiveWindow
        walk(front, 0)
        // Messenger may draw its content in a second window
        if (deep && result.count { it.text != null || it.contentDescription != null } < 5) {
            for (window in windows) {
                if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val root = window.root ?: continue
                if (root != front) walk(root, 0)
            }
        }
        return result
    }

    private fun setDeep(deep: Boolean) {
        val info = serviceInfo ?: return
        val flag = AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        if ((info.flags and flag != 0) == deep) return
        info.flags = if (deep) info.flags or flag else info.flags and flag.inv()
        serviceInfo = info
        Thread.sleep(400)
    }

    /** One slow, thorough look, for when the normal one did not find something. */
    fun <T> deeply(block: () -> T): T {
        forceDeep = true
        try {
            return block()
        } finally {
            forceDeep = false
        }
    }

    /** Top edge of the keyboard, or null when it is closed. */
    fun keyboardTop(): Int? {
        val window = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            ?: return null
        val box = Rect()
        window.getBoundsInScreen(box)
        return box.top
    }

    /** A real touch there would hit our own stop button. */
    fun underStopButton(x: Float, y: Float): Boolean {
        val button = stopButton ?: return false
        val at = IntArray(2)
        button.getLocationOnScreen(at)
        return x >= at[0] && x <= at[0] + button.width && y >= at[1] && y <= at[1] + button.height
    }

    fun frontApp(): String = rootInActiveWindow?.packageName?.toString() ?: ""

    fun keyboardVisible(): Boolean =
        windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

    /** Waits until the screen stops changing, instead of a fixed pause. */
    fun settle(maxMillis: Long = 800) {
        val start = SystemClock.uptimeMillis()
        Thread.sleep(100)
        while (SystemClock.uptimeMillis() - start < maxMillis &&
            SystemClock.uptimeMillis() - lastChange < 150) Thread.sleep(40)
    }

    /** JPEG of the screen and how much it was shrunk. Null if Android refuses. */
    fun picture(): Pair<ByteArray, Float>? {
        if (Build.VERSION.SDK_INT < 30) return null
        val latch = CountDownLatch(1)
        var bitmap: Bitmap? = null
        takeScreenshot(Display.DEFAULT_DISPLAY, Executor { main.post(it) },
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val buffer = screenshot.hardwareBuffer
                    bitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                        ?.copy(Bitmap.Config.ARGB_8888, false)
                    buffer.close()
                    latch.countDown()
                }

                override fun onFailure(errorCode: Int) = latch.countDown()
            })
        latch.await(3, TimeUnit.SECONDS)
        val full = bitmap ?: return null
        val scale = minOf(1f, 1280f / full.height)
        val small = Bitmap.createScaledBitmap(full,
            (full.width * scale).toInt(), (full.height * scale).toInt(), true)
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 70, out)
        return out.toByteArray() to scale
    }

    fun center(node: AccessibilityNodeInfo): Pair<Float, Float> {
        val box = Rect()
        node.getBoundsInScreen(box)
        return box.exactCenterX() to box.exactCenterY()
    }

    fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, millis: Long): Boolean {
        val path = Path().apply {
            moveTo(maxOf(0f, x1), maxOf(0f, y1))
            if (x1 != x2 || y1 != y2) lineTo(maxOf(0f, x2), maxOf(0f, y2))
        }
        val description = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, millis))
            .build()
        val latch = CountDownLatch(1)
        var done = false
        val callback = object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                done = true
                latch.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) = latch.countDown()
        }
        if (!dispatchGesture(description, callback, main)) return false
        latch.await(3, TimeUnit.SECONDS)
        return done
    }

    fun pressEnter(node: AccessibilityNodeInfo): Boolean =
        Build.VERSION.SDK_INT >= 30 &&
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
}
