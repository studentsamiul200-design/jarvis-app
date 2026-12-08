package com.zero.assistant

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

/** The functions Gemini may call. execute() must run on a background thread. */
class Tools(private val app: Context) {
    private var lastNodes: List<AccessibilityNodeInfo> = emptyList()

    companion object {
        private fun fn(name: String, description: String, vararg params: Pair<String, String>,
                       required: List<String> = emptyList()): JSONObject {
            val result = JSONObject().put("name", name).put("description", description)
            if (params.isEmpty()) return result
            val properties = JSONObject()
            for ((key, type) in params) properties.put(key, JSONObject().put("type", type))
            val schema = JSONObject().put("type", "OBJECT").put("properties", properties)
            if (required.isNotEmpty()) schema.put("required", JSONArray(required))
            return result.put("parameters", schema)
        }

        fun declarations(): JSONArray = JSONArray()
            .put(fn("open_app", "Open an installed app. Use the name as shown on the phone.",
                "name" to "STRING", required = listOf("name")))
            .put(fn("open_browser", "Open a URL or search words in ZERO's built-in browser.",
                "query" to "STRING", required = listOf("query")))
            .put(fn("chrome_search", "Open a URL or search words in Google Chrome. Use only when the user asks for Chrome.",
                "query" to "STRING", required = listOf("query")))
            .put(fn("read_screen", "List what is on the screen now, with an id for every element."))
            .put(fn("tap", "Tap an element by id or visible text, or a point x,y.",
                "id" to "INTEGER", "text" to "STRING", "x" to "INTEGER", "y" to "INTEGER"))
            .put(fn("long_press", "Long press an element by id or visible text, or a point x,y.",
                "id" to "INTEGER", "text" to "STRING", "x" to "INTEGER", "y" to "INTEGER"))
            .put(fn("type_text", "Write into a text field. submit=true presses enter or search. append=true keeps the old text.",
                "text" to "STRING", "id" to "INTEGER", "submit" to "BOOLEAN", "append" to "BOOLEAN",
                required = listOf("text")))
            .put(fn("scroll", "Show more content. direction: up, down, left or right.",
                "direction" to "STRING", required = listOf("direction")))
            .put(fn("swipe", "Move a finger across the screen. direction: up, down, left or right.",
                "direction" to "STRING", required = listOf("direction")))
            .put(fn("press_key", "key: back, home, recents or notifications.",
                "key" to "STRING", required = listOf("key")))
            .put(fn("close_app", "Remove the app in front from the recent apps list."))
            .put(fn("copy_text", "Copy to the clipboard. Give start and end words of text on screen, or only start to copy that whole block.",
                "start" to "STRING", "end" to "STRING", required = listOf("start")))
            .put(fn("paste", "Paste the clipboard into the focused field or the field with this id.",
                "id" to "INTEGER"))

        private val riskyWords = setOf("send", "pay", "payment", "delete", "remove", "buy",
            "purchase", "order", "checkout", "confirm", "transfer", "uninstall", "post",
            "publish", "call", "submit")
        private val riskyBangla = listOf("পাঠা", "মুছ", "ডিলিট", "পেমেন্ট", "কিনুন", "অর্ডার", "নিশ্চিত")
        private val messagingApps = listOf("whatsapp", "orca", "telegram", "messaging", "mms",
            "imo", "android.gm", "viber", "signal", "instagram")
    }

    fun execute(name: String, args: JSONObject): JSONObject = try {
        when (name) {
            "open_app" -> openApp(args.getString("name"))
            "open_browser" -> openBrowser(args.getString("query"))
            "chrome_search" -> openChrome(args.getString("query"))
            else -> control(name, args)
        }
    } catch (e: Exception) {
        error("failed: ${e.message}")
    }

    private fun ok(message: String) = JSONObject().put("ok", true).put("message", message)
    private fun error(message: String) = JSONObject().put("ok", false).put("error", message)

    private fun launch(intent: Intent) {
        // Android lets an enabled accessibility service open screens from the background
        val context: Context = ControlService.instance ?: app
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun launchNote(): String =
        if (ControlService.instance != null) "opened"
        else "requested. If nothing appeared, the user must enable phone control in ZERO settings"

    private fun openApp(name: String): JSONObject {
        val manager = app.packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = manager.queryIntentActivities(query, 0)
            .map { it.loadLabel(manager).toString() to it.activityInfo.packageName }
        val wanted = name.trim().lowercase()
        val match = apps.firstOrNull { it.first.lowercase() == wanted }
            ?: apps.firstOrNull { it.first.lowercase().startsWith(wanted) }
            ?: apps.firstOrNull { it.first.lowercase().contains(wanted) }
            ?: return error("not found").put("installed_apps", JSONArray(apps.map { it.first }.take(200)))
        val intent = manager.getLaunchIntentForPackage(match.second) ?: return error("cannot open")
        launch(intent)
        return ok("${match.first} ${launchNote()}")
    }

    private fun toUrl(query: String): String {
        val text = query.trim()
        return when {
            text.startsWith("http://") || text.startsWith("https://") -> text
            !text.contains(' ') && Regex("^[\\w-]+(\\.[\\w-]+)+(/.*)?$").matches(text) -> "https://$text"
            else -> "https://www.google.com/search?q=" + Uri.encode(text)
        }
    }

    private fun openBrowser(query: String): JSONObject {
        launch(Intent(app, BrowserActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("url", toUrl(query)))
        val result = ok("browser ${launchNote()}")
        ControlService.instance?.let {
            Thread.sleep(3500) // give the page time to load
            result.put("screen", screen(it).opt("elements"))
        }
        return result
    }

    private fun openChrome(query: String): JSONObject {
        launch(Intent(Intent.ACTION_VIEW, Uri.parse(toUrl(query))).setPackage("com.android.chrome"))
        return ok("Chrome ${launchNote()}")
    }

    private fun control(name: String, args: JSONObject): JSONObject {
        val service = ControlService.instance
            ?: return error("Phone control is off. Ask the user to enable it in ZERO settings.")
        if (app.getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            return error("The phone is locked.")
        }
        val result = when (name) {
            "read_screen" -> return screen(service)
            "tap" -> press(service, args, false)
            "long_press" -> press(service, args, true)
            "type_text" -> type(service, args)
            "scroll" -> move(service, args.getString("direction"), true)
            "swipe" -> move(service, args.getString("direction"), false)
            "press_key" -> key(service, args.getString("key"))
            "close_app" -> closeApp(service)
            "copy_text" -> copy(service, args.getString("start"), args.optString("end"))
            "paste" -> paste(service, args)
            else -> error("unknown tool")
        }
        // let the screen settle and show the model what happened
        if (result.optBoolean("ok")) {
            Thread.sleep(800)
            result.put("screen", screen(service).opt("elements"))
        }
        return result
    }

    private fun ownLabel(node: AccessibilityNodeInfo): String =
        if (node.isPassword) ""
        else (node.text?.toString() ?: node.contentDescription?.toString() ?: "").trim()

    /** Own text, or for a clickable box the texts inside it. */
    private fun label(node: AccessibilityNodeInfo, depth: Int = 0): String {
        val own = ownLabel(node)
        if (own.isNotEmpty() || node.isPassword || depth > 3) return own
        if (depth == 0 && !node.isClickable) return ""
        return (0 until node.childCount)
            .mapNotNull { node.getChild(it) }
            .map { label(it, depth + 1) }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
    }

    private fun screen(service: ControlService): JSONObject {
        lastNodes = service.nodes().filter {
            it.isClickable || it.isEditable || it.isScrollable || ownLabel(it).isNotEmpty()
        }.take(150)
        val list = JSONArray()
        lastNodes.forEachIndexed { id, node ->
            val (x, y) = service.center(node)
            val item = JSONObject().put("id", id).put("x", x.toInt()).put("y", y.toInt())
            val text = label(node)
            if (text.isNotEmpty()) item.put("text", text.take(120))
            when {
                node.isPassword -> item.put("type", "password")
                node.isEditable -> item.put("type", "input")
                node.isClickable -> item.put("type", "button")
                node.isScrollable -> item.put("type", "scroll")
            }
            val viewId = node.viewIdResourceName?.substringAfterLast('/')
            if (text.isEmpty() && viewId != null) item.put("name", viewId)
            list.put(item)
        }
        return JSONObject().put("ok", true).put("elements", list)
    }

    private fun byId(args: JSONObject): AccessibilityNodeInfo? =
        if (args.has("id")) lastNodes.getOrNull(args.getInt("id"))?.takeIf { it.refresh() } else null

    private fun isRisky(text: String): Boolean {
        val lower = text.lowercase()
        return lower.split(Regex("[^\\p{L}\\p{M}]+")).any { it in riskyWords } ||
            riskyBangla.any { lower.contains(it) }
    }

    private fun press(service: ControlService, args: JSONObject, long: Boolean): JSONObject {
        var node = byId(args)
        val text = args.optString("text").trim()
        if (args.has("id") && node == null) return error("that id is gone, call read_screen again")
        if (node == null && text.isNotEmpty()) {
            val all = service.nodes()
            var found = all.filter { ownLabel(it).equals(text, true) }
            if (found.isEmpty()) found = all.filter { ownLabel(it).contains(text, true) }
            if (found.isEmpty()) return error("'$text' is not on the screen")
            if (found.size > 1) {
                return error("several matches, ask the user or use an id").put("screen", screen(service).opt("elements"))
            }
            node = found[0]
        }
        val x: Float
        val y: Float
        if (node != null) {
            val point = service.center(node)
            x = point.first
            y = point.second
        } else {
            if (!args.has("x") || !args.has("y")) return error("give id, text or x and y")
            x = args.getInt("x").toFloat()
            y = args.getInt("y").toFloat()
            // find what is under the point, so risky buttons are still noticed
            node = service.nodes().lastOrNull {
                val box = android.graphics.Rect()
                it.getBoundsInScreen(box)
                box.contains(x.toInt(), y.toInt()) && (it.isClickable || ownLabel(it).isNotEmpty())
            }
        }
        var clickable = node
        while (clickable != null && !(if (long) clickable.isLongClickable else clickable.isClickable)) {
            clickable = clickable.parent
        }
        val words = listOfNotNull(node, clickable)
            .joinToString(" ") { label(it) + " " + (it.viewIdResourceName?.substringAfterLast('/') ?: "") }
        if (isRisky(words) && !service.confirm("ZERO \"${words.trim().take(60)}\" চাপতে চায়। অনুমতি দেবেন?")) {
            return error("the user did not allow this")
        }
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        val done = clickable?.performAction(action) == true ||
            service.gesture(x, y, x, y, if (long) 800L else 60L)
        return if (done) ok("pressed") else error("could not press")
    }

    private fun inputField(service: ControlService, args: JSONObject): AccessibilityNodeInfo? {
        if (args.has("id")) return byId(args)?.takeIf { it.isEditable }
        val inputs = service.nodes().filter { it.isEditable }
        return inputs.firstOrNull { it.isFocused } ?: inputs.firstOrNull()
    }

    private fun type(service: ControlService, args: JSONObject): JSONObject {
        val field = inputField(service, args) ?: return error("no text field found, tap one first")
        if (field.isPassword) return error("ZERO does not type passwords")
        val old = if (args.optBoolean("append") && !field.isShowingHintText) field.text?.toString() ?: "" else ""
        val value = old + args.getString("text")
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val bundle = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle)) {
            return error("this field did not accept text")
        }
        if (args.optBoolean("submit")) {
            val target = field.packageName?.toString() ?: ""
            if (messagingApps.any { target.contains(it) } &&
                !service.confirm("ZERO লেখাটা পাঠাতে চায়:\n${value.take(200)}")) {
                return error("typed, but the user did not allow sending")
            }
            Thread.sleep(300)
            field.refresh()
            if (!service.pressEnter(field)) return ok("typed, but enter did not work: tap the search button")
        }
        return ok("typed")
    }

    private fun move(service: ControlService, direction: String, scroll: Boolean): JSONObject {
        val size = service.resources.displayMetrics
        val w = size.widthPixels.toFloat()
        val h = size.heightPixels.toFloat()
        // scrolling down means the finger moves up
        val finger = if (!scroll) direction else when (direction) {
            "down" -> "up"
            "up" -> "down"
            "left" -> "right"
            "right" -> "left"
            else -> direction
        }
        val done = when (finger) {
            "up" -> service.gesture(w / 2, h * 0.72f, w / 2, h * 0.28f, 350)
            "down" -> service.gesture(w / 2, h * 0.28f, w / 2, h * 0.72f, 350)
            "left" -> service.gesture(w * 0.85f, h / 2, w * 0.15f, h / 2, 300)
            "right" -> service.gesture(w * 0.15f, h / 2, w * 0.85f, h / 2, 300)
            else -> return error("direction must be up, down, left or right")
        }
        return if (done) ok("moved") else error("gesture failed")
    }

    private fun key(service: ControlService, key: String): JSONObject {
        val action = when (key) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            else -> return error("unknown key")
        }
        return if (service.performGlobalAction(action)) ok(key) else error("could not press $key")
    }

    private fun closeApp(service: ControlService): JSONObject {
        if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)) {
            return error("could not open recent apps")
        }
        Thread.sleep(1200)
        val size = service.resources.displayMetrics
        val x = size.widthPixels / 2f
        val h = size.heightPixels.toFloat()
        val done = service.gesture(x, h * 0.55f, x, h * 0.05f, 250)
        return if (done) ok("swiped the front card away, check the screen") else error("swipe failed")
    }

    private fun copy(service: ControlService, start: String, end: String): JSONObject {
        val blocks = service.nodes().map { ownLabel(it) }.filter { it.isNotEmpty() }
        val result = if (end.isEmpty()) {
            blocks.firstOrNull { it.contains(start, true) } ?: return error("start words not on screen")
        } else {
            val all = blocks.joinToString("\n")
            val from = all.indexOf(start, ignoreCase = true)
            if (from < 0) return error("start words not on screen")
            val to = all.indexOf(end, from, ignoreCase = true)
            if (to < 0) return error("end words not on screen")
            all.substring(from, minOf(all.length, to + end.length))
        }
        service.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("ZERO", result))
        return ok("copied: ${result.take(300)}")
    }

    private fun paste(service: ControlService, args: JSONObject): JSONObject {
        val field = inputField(service, args) ?: return error("no text field found, tap one first")
        if (field.isPassword) return error("ZERO does not paste into password fields")
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        return if (field.performAction(AccessibilityNodeInfo.ACTION_PASTE)) ok("pasted")
        else error("paste failed")
    }
}
