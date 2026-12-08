package com.zero.assistant

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject
import kotlin.math.roundToInt

/** Torch, volume, brightness, rotation and the tiles of the quick settings panel. */
class Quick(private val app: Context) {
    private fun ok(message: String) = JSONObject().put("ok", true).put("message", message)
    private fun error(message: String) = JSONObject().put("ok", false).put("error", message)

    fun torch(on: Boolean): JSONObject {
        val cameras = app.getSystemService(CameraManager::class.java)
        val id = cameras.cameraIdList.firstOrNull {
            cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return error("no flash")
        cameras.setTorchMode(id, on)
        return ok(if (on) "torch on" else "torch off")
    }

    fun volume(args: JSONObject): JSONObject {
        val audio = app.getSystemService(AudioManager::class.java)
        val stream = when (args.optString("stream")) {
            "ring" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "call" -> AudioManager.STREAM_VOICE_CALL
            else -> AudioManager.STREAM_MUSIC
        }
        val max = audio.getStreamMaxVolume(stream)
        val now = audio.getStreamVolume(stream)
        val step = maxOf(1, max / 6)
        val target = when {
            args.has("percent") -> (args.getInt("percent").coerceIn(0, 100) * max / 100.0).roundToInt()
            args.optString("change") == "up" -> now + step
            args.optString("change") == "down" -> now - step
            args.optString("change") == "mute" -> 0
            else -> return ok("volume is ${now * 100 / max} percent")
        }.coerceIn(0, max)
        audio.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
        return ok("volume now ${audio.getStreamVolume(stream) * 100 / max} percent")
    }

    private fun canWrite(): Boolean {
        if (Settings.System.canWrite(app)) return true
        val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
            Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        (ControlService.instance ?: app).startActivity(intent)
        return false
    }

    private val needWrite = "The user must allow 'Modify system settings' for ZERO, then ask again."

    fun brightness(args: JSONObject): JSONObject {
        if (!canWrite()) return error(needWrite)
        val resolver = app.contentResolver
        val now = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 128) * 100 / 255
        val percent = when {
            args.has("percent") -> args.getInt("percent")
            args.optString("change") == "up" -> now + 20
            args.optString("change") == "down" -> now - 20
            else -> return ok("brightness is about $now percent")
        }.coerceIn(1, 100)
        Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS,
            maxOf(1, percent * 255 / 100))
        return ok("brightness set to $percent percent")
    }

    fun autoRotate(on: Boolean): JSONObject {
        if (!canWrite()) return error(needWrite)
        Settings.System.putInt(app.contentResolver,
            Settings.System.ACCELEROMETER_ROTATION, if (on) 1 else 0)
        return ok(if (on) "auto rotate on" else "auto rotate off")
    }

    fun screenshot(service: ControlService): JSONObject {
        if (Build.VERSION.SDK_INT < 28) return error("needs Android 9 or newer")
        return if (service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT))
            ok("screenshot taken") else error("screenshot failed")
    }

    private val aliases = mapOf(
        "wifi" to listOf("wi-fi", "wifi", "internet"),
        "bluetooth" to listOf("bluetooth", "ব্লুটুথ"),
        "location" to listOf("location", "লোকেশন", "অবস্থান"),
        "mobile_data" to listOf("mobile data", "cellular data", "মোবাইল ডেটা", "মোবাইল ডাটা"),
        "hotspot" to listOf("hotspot", "হটস্পট"),
        "eye_comfort" to listOf("eye comfort", "night light", "reading mode", "blue light",
            "eye care", "eye protection", "night shield"),
        "quick_share" to listOf("quick share", "nearby share")
    )

    private fun tileText(node: AccessibilityNodeInfo, depth: Int = 0): String {
        val parts = mutableListOf<String>()
        node.text?.let { parts.add(it.toString()) }
        node.contentDescription?.let { parts.add(it.toString()) }
        if (Build.VERSION.SDK_INT >= 30) node.stateDescription?.let { parts.add(it.toString()) }
        if (depth < 3) {
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { parts.add(tileText(it, depth + 1)) }
            }
        }
        return parts.joinToString(" ").lowercase()
    }

    /** true = on, false = off, null = cannot tell. */
    private fun state(tile: AccessibilityNodeInfo): Boolean? {
        if (tile.isCheckable) return tile.isChecked
        val words = tileText(tile).split(Regex("[^\\p{L}\\p{M}]+"))
        return when {
            "off" in words || "বন্ধ" in words -> false
            "on" in words || "চালু" in words -> true
            else -> null
        }
    }

    private fun findTile(service: ControlService, names: List<String>): AccessibilityNodeInfo? {
        for (node in service.nodes()) {
            val own = ((node.text ?: node.contentDescription)?.toString() ?: "").lowercase()
            if (names.none { own.contains(it) }) continue
            var tile: AccessibilityNodeInfo? = node
            while (tile != null && !tile.isClickable) tile = tile.parent
            return tile ?: node
        }
        return null
    }

    fun quickSetting(service: ControlService, args: JSONObject): JSONObject {
        val name = args.getString("name").lowercase().trim()
        val wanted = args.optString("state", "toggle")
        if (name.contains("airplane") || name.contains("flight")) {
            return error("Airplane mode control is not supported.")
        }
        val key = aliases.keys.firstOrNull { k -> name == k || aliases.getValue(k).any { name.contains(it) } }
        val names = key?.let { aliases.getValue(it) } ?: listOf(name)
        val cutsInternet = key == "wifi" || key == "mobile_data"
        if (cutsInternet && wanted != "on" && !args.optBoolean("confirmed")) {
            return error("Warn the user that this call may drop and they cannot turn it back on " +
                "by voice. Call again with confirmed=true only after they say yes.")
        }
        if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)) {
            return error("could not open the panel")
        }
        service.settle(1500)
        var tile = findTile(service, names)
        val width = service.resources.displayMetrics.widthPixels.toFloat()
        val height = service.resources.displayMetrics.heightPixels.toFloat()
        var page = 0
        while (tile == null && page < 4) {
            service.gesture(width * 0.85f, height * 0.3f, width * 0.15f, height * 0.3f, 250)
            service.settle(900)
            tile = findTile(service, names)
            page++
        }
        if (tile == null) {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            return error("no '$name' button in the quick settings panel")
        }
        val before = state(tile)
        if (wanted != "toggle") {
            if (before == null) {
                return error("The panel is open but the on/off state is unclear. Use look_screen, " +
                    "then call again with state=toggle only if a change is needed.")
            }
            if (before == (wanted == "on")) {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                return ok("already $wanted")
            }
        }
        if (!tile.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            val (x, y) = service.center(tile)
            service.gesture(x, y, x, y, 60)
        }
        service.settle(1500)
        val after = findTile(service, names)?.let { state(it) }
        if (before != null && after != null && before != after) {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            return ok("$name is now ${if (after) "on" else "off"}")
        }
        return ok("tapped, but the change is not verified. Check with read_screen or look_screen, " +
            "finish in any dialog that opened, then press back.")
    }
}
