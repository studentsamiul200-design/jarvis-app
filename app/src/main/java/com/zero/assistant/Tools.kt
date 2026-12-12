package com.zero.assistant

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

/** The functions Gemini may call. execute() must run on a background thread. */
class Tools(private val app: Context, private val sendImage: (ByteArray) -> Unit) {
    private var lastNodes: List<AccessibilityNodeInfo> = emptyList()
    private val quick = Quick(app)
    // successful actions of this call, so that they can be saved as a routine
    private val history = ArrayList<JSONObject>()
    private var lastStep: JSONObject? = null
    private val tasks = ArrayList<String>()
    // what the user said and what was done for it, saved automatically as a routine
    private val utterance = StringBuilder()
    private val episode = ArrayList<JSONObject>()
    private var episodeClosed = false
    private var suggested = false
    private var lastCall = ""
    private var repeats = 0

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
            .put(fn("open_app", "Open an installed app. Use a name from the installed apps list. Fastest way to open anything.",
                "name" to "STRING", required = listOf("name")))
            .put(fn("chrome_search", "All web browsing, in Google Chrome. For a known website give its address such as f-droid.org, not search words. Returns the page.",
                "query" to "STRING", required = listOf("query")))
            .put(fn("read_screen", "List what is on the screen now, with an id for every element."))
            .put(fn("tap", "Tap an element by id or visible text, or a point x,y.",
                "id" to "INTEGER", "text" to "STRING", "x" to "INTEGER", "y" to "INTEGER",
                "from_image" to "BOOLEAN"))
            .put(fn("long_press", "Long press an element by id or visible text, or a point x,y.",
                "id" to "INTEGER", "text" to "STRING", "x" to "INTEGER", "y" to "INTEGER"))
            .put(fn("type_text", "Write into a text field. send=true then presses the send button (messages, comments). submit=true presses enter or search. append=true keeps the old text.",
                "text" to "STRING", "id" to "INTEGER", "submit" to "BOOLEAN", "append" to "BOOLEAN",
                "send" to "BOOLEAN",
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
            .put(fn("find_and_tap", "Search the whole list for these words, scrolling from the top, and tap them. Use when something is not on screen.",
                "text" to "STRING", required = listOf("text")))
            .put(fn("youtube_search", "Open search results in the YouTube app. Then tap the video to play.",
                "query" to "STRING", required = listOf("query")))
            .put(fn("media", "Control the music or video that is playing. action: play, pause, next or previous.",
                "action" to "STRING", required = listOf("action")))
            .put(fn("remember", "Keep a fact for future calls: a preference, a name, or where something is in an app.",
                "fact" to "STRING", required = listOf("fact")))
            .put(fn("forget", "Delete remembered facts or routines containing these words.",
                "words" to "STRING", required = listOf("words")))
            .put(fn("save_routine", "Save your last successful actions under a name. last_steps: how many of them.",
                "name" to "STRING", "last_steps" to "INTEGER", required = listOf("name", "last_steps")))
            .put(fn("run_routine", "Replay a learned routine at once. new_text replaces what it typed, for example another song.",
                "name" to "STRING", "new_text" to "STRING", required = listOf("name")))
            .put(fn("plan_tasks", "When the user gives several tasks at once, store them all first, one per line, in order.",
                "tasks" to "STRING", required = listOf("tasks")))
            .put(fn("task_done", "Mark the current task finished and get the next one."))
            .put(fn("send_message", "Press the send button for the text already written. Works with the keyboard open."))
            .put(fn("go_to_bottom", "Scroll to the very end. Always use before reading the last or newest message."))
            .put(fn("look_screen", "Get a picture of the screen. Use when read_screen shows little or nothing."))
            .put(fn("torch", "Turn the flashlight on or off.", "on" to "BOOLEAN", required = listOf("on")))
            .put(fn("volume", "Sound volume. stream: media, ring, alarm or call (your own voice). Give percent, or change: up, down, mute.",
                "stream" to "STRING", "percent" to "INTEGER", "change" to "STRING"))
            .put(fn("brightness", "Screen brightness. Give percent, or change: up or down.",
                "percent" to "INTEGER", "change" to "STRING"))
            .put(fn("auto_rotate", "Turn auto rotate on or off.", "on" to "BOOLEAN", required = listOf("on")))
            .put(fn("take_screenshot", "Save a screenshot to the phone."))
            .put(fn("quick_setting", "Use a button of the quick settings panel. name: wifi, bluetooth, location, mobile_data, hotspot, eye_comfort, quick_share, or the label of any other button. state: on, off or toggle.",
                "name" to "STRING", "state" to "STRING", "confirmed" to "BOOLEAN",
                required = listOf("name")))

        private val riskyWords = setOf("pay", "payment", "delete", "remove", "buy",
            "purchase", "order", "checkout", "confirm", "transfer", "uninstall", "call")
        private val riskyBangla = listOf("মুছ", "ডিলিট", "পেমেন্ট", "কিনুন", "অর্ডার", "নিশ্চিত")
        private val moneyApps = listOf("bkash", "nagad", "konasl", "upay", "rocket", "bank",
            "wallet", "paypal", "paisa")
        private val moneyWords = listOf("money", "pay", "টাকা", "পেমেন্ট", "cash out")
        private val messagingApps = listOf("whatsapp", "orca", "telegram", "messaging", "mms",
            "imo", "android.gm", "viber", "signal", "instagram")
    }

    /** Words of the user, as they are transcribed. */
    fun heard(text: String) {
        utterance.append(text)
        repeats = 0
        lastCall = ""
    }

    /** The model finished answering: keep what worked for next time. */
    fun turnDone() {
        val name = utterance.toString().trim().replace(Regex("\\s+"), " ").take(80)
        if (episode.size >= 2 && name.length >= 6) {
            Memory.saveRoutine(app, name, episode.toList())
            Logs.add("রুটিন সেভ হলো (${episode.size} ধাপ)")
        }
        episode.clear()
        utterance.setLength(0)
        episodeClosed = false
        suggested = false
    }

    fun execute(name: String, args: JSONObject): JSONObject {
        val call = name + args.toString()
        repeats = if (call == lastCall) repeats + 1 else 0
        lastCall = call
        if (repeats >= 2 && name in loopProne) {
            return error("You have tried exactly this several times. Stop. Tell the user once " +
                "what is blocking you and wait for them.")
        }
        if (!suggested && episode.isEmpty() && name in replayable) {
            suggested = true
            val known = Memory.similar(app, utterance.toString())
            if (known != null) {
                lastCall = ""
                return error("A learned routine looks like this request: '$known'. If it is the " +
                    "same task call run_routine with that name, otherwise repeat your call.")
            }
        }
        val started = System.currentTimeMillis()
        lastStep = null
        val result = try {
            dispatch(name, args)
        } catch (e: Exception) {
            error("failed: ${e.message}")
        }
        // never learn sending: a replay must not post an old message by itself
        if (name == "send_message" || args.optBoolean("send")) episodeClosed = true
        if (result.optBoolean("ok") && name in replayable) {
            val done = lastStep ?: step(name, args)
            history.add(done)
            while (history.size > 30) history.removeAt(0)
            val front = ControlService.instance?.frontApp().orEmpty().lowercase()
            if (moneyApps.any { front.contains(it) }) episodeClosed = true
            if (!episodeClosed && episode.size < 15) episode.add(done)
        }
        // shows in the log whether time goes to the phone or to the model
        Logs.add("টুল $name: ${System.currentTimeMillis() - started} ms")
        return result
    }

    private val loopProne = setOf("tap", "find_and_tap", "type_text", "send_message",
        "chrome_search", "youtube_search", "run_routine")

    private fun step(name: String, args: JSONObject) =
        JSONObject().put("tool", name).put("args", JSONObject(args.toString()))

    private val replayable = setOf("open_app", "open_browser", "chrome_search", "youtube_search",
        "media", "torch", "volume", "brightness", "auto_rotate", "quick_setting", "tap",
        "long_press", "type_text", "scroll", "swipe", "press_key", "go_to_bottom", "find_and_tap")

    private fun dispatch(name: String, args: JSONObject): JSONObject = when (name) {
        "open_app" -> openApp(args.getString("name"))
        "open_browser" -> openChrome(args.getString("query"))
        "chrome_search" -> openChrome(args.getString("query"))
        "youtube_search" -> youtube(args.getString("query"))
        "media" -> media(args.getString("action"))
        "torch" -> quick.torch(args.getBoolean("on"))
        "volume" -> quick.volume(args)
        "brightness" -> quick.brightness(args)
        "auto_rotate" -> quick.autoRotate(args.getBoolean("on"))
        "remember" -> {
            Memory.remember(app, args.getString("fact"))
            ok("remembered")
        }
        "forget" -> ok("removed ${Memory.forget(app, args.getString("words"))}")
        "save_routine" -> saveRoutine(args.getString("name"), args.getInt("last_steps"))
        "run_routine" -> runRoutine(args.getString("name"), args.optString("new_text"))
        "plan_tasks" -> {
            tasks.clear()
            tasks.addAll(args.getString("tasks").lines().filter { it.isNotBlank() })
            ok("do them one after another without asking; start with: ${tasks.firstOrNull()}")
        }
        "task_done" -> {
            if (tasks.isNotEmpty()) tasks.removeAt(0)
            ok(if (tasks.isEmpty()) "all tasks finished, report briefly"
                else "${tasks.size} left, now do: ${tasks[0]}")
        }
        else -> control(name, args)
    }

    private fun saveRoutine(name: String, count: Int): JSONObject {
        val steps = history.takeLast(count.coerceIn(1, 15))
        if (steps.isEmpty()) return error("nothing to save yet")
        Memory.saveRoutine(app, name, steps)
        return ok("saved ${steps.size} steps as $name")
    }

    private fun runRoutine(name: String, newText: String): JSONObject {
        val steps = Memory.routine(app, name)
            ?: return error("no such routine").put("routines", JSONArray(Memory.routineNames(app)))
        var replaced = false
        for (i in 0 until steps.length()) {
            if (!CallState.active) return error("stopped")
            val item = steps.getJSONObject(i)
            val tool = item.getString("tool")
            val args = JSONObject(item.getJSONObject("args").toString())
            if (newText.isNotEmpty() && !replaced &&
                tool in listOf("type_text", "youtube_search", "open_browser", "chrome_search")) {
                args.put(if (tool == "type_text") "text" else "query", newText)
                replaced = true
            }
            val saved = args.optString("app")
            val now = ControlService.instance?.frontApp().orEmpty()
            if (saved.isNotEmpty() && !saved.equals(now, ignoreCase = true)) {
                return error("step ${i + 1} expects $saved but $now is open. Finish by hand.")
            }
            // wait for the saved words to appear before touching the screen
            val words = args.optString("text")
            val service = ControlService.instance
            if (service != null && tool in listOf("tap", "long_press") && words.isNotEmpty()) {
                var waited = 0
                while (waited++ < 8 && findByText(service, words).isEmpty()) Thread.sleep(300)
            }
            val result = dispatch(tool, args)
            if (!result.optBoolean("ok")) {
                return error("step ${i + 1} ($tool) failed: ${result.optString("error")}. Finish by hand and save the routine again.")
            }
            // wait for the next screen before the next step
            ControlService.instance?.settle(1500)
        }
        val result = ok("routine finished, verify the screen")
        ControlService.instance?.let { result.put("screen", screen(it).opt("elements")) }
        return result
    }

    private fun youtube(query: String): JSONObject {
        launch(Intent(Intent.ACTION_VIEW,
            Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query)))
            .setPackage("com.google.android.youtube"))
        val result = ok("YouTube ${launchNote()}")
        ControlService.instance?.let {
            it.settle(2500)
            result.put("screen", screen(it).opt("elements"))
        }
        return result
    }

    private fun media(action: String): JSONObject {
        val code = when (action) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> return error("action must be play, pause, next or previous")
        }
        val audio = app.getSystemService(AudioManager::class.java)
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return ok("$action sent to the player")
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
        val found = Apps.find(app, name)
            ?: return error("not installed. Use a name from the installed apps list.")
        val intent = app.packageManager.getLaunchIntentForPackage(found.pack)
            ?: return error("cannot open")
        launch(intent)
        val result = ok("${found.label} ${launchNote()}")
        ControlService.instance?.let {
            it.settle(1500)
            result.put("screen", screen(it).opt("elements"))
        }
        return result
    }

    private fun toUrl(query: String): String {
        val text = query.trim()
        return when {
            text.startsWith("http://") || text.startsWith("https://") -> text
            !text.contains(' ') && Regex("^[\\w-]+(\\.[\\w-]+)+(/.*)?$").matches(text) -> "https://$text"
            else -> "https://www.google.com/search?q=" + Uri.encode(text)
        }
    }

    private fun openChrome(query: String): JSONObject {
        launch(Intent(Intent.ACTION_VIEW, Uri.parse(toUrl(query))).setPackage("com.android.chrome"))
        val result = ok("Chrome ${launchNote()}")
        ControlService.instance?.let {
            Thread.sleep(900) // let the page start loading
            it.settle(3000)
            result.put("screen", screen(it).opt("elements"))
        }
        return result
    }

    private fun control(name: String, args: JSONObject): JSONObject {
        val service = ControlService.instance
            ?: return error("Phone control is off. Ask the user to enable it in ZERO settings.")
        if (app.getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            return error("The phone is locked.")
        }
        // close the keyboard before moving the page; taps handle it themselves
        if (name in listOf("scroll", "swipe", "go_to_bottom")) hideKeyboard(service)
        val result = when (name) {
            "read_screen" -> return screen(service)
            "look_screen" -> return look(service)
            "quick_setting" -> return quick.quickSetting(service, args)
            "take_screenshot" -> return quick.screenshot(service)
            "go_to_bottom" -> goToBottom(service)
            "send_message" -> send(service)
            "find_and_tap" -> findAndTap(service, args.getString("text"))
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
            service.settle()
            result.put("app", service.frontApp())
            result.put("screen", screen(service).opt("elements"))
        }
        return result
    }

    private fun hideKeyboard(service: ControlService) {
        if (!service.keyboardVisible()) return
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        service.settle(900)
    }

    private fun clickableOf(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        var current: AccessibilityNodeInfo? = node
        while (current != null && !current.isClickable) current = current.parent
        return current ?: node
    }

    /** Exact words first, then partial. Texts inside one button count once. */
    private fun findByText(service: ControlService, text: String): List<AccessibilityNodeInfo> {
        fun search(): List<AccessibilityNodeInfo> {
            val all = service.nodes()
            var found = all.filter { ownLabel(it).equals(text, true) }
            if (found.isEmpty()) found = all.filter { ownLabel(it).contains(text, true) }
            return found.distinctBy {
                val box = android.graphics.Rect()
                clickableOf(it).getBoundsInScreen(box)
                box.flattenToString()
            }
        }
        return search().ifEmpty { service.deeply { search() } }
    }

    private fun sendButton(service: ControlService): AccessibilityNodeInfo? {
        val words = Regex("^(send( message| comment| reply| sms)?(\\W.*)?|post|পাঠান|পাঠাও|সেন্ড)$",
            RegexOption.IGNORE_CASE)
        fun search() = service.nodes().filter {
            val id = it.viewIdResourceName?.substringAfterLast('/')?.lowercase() ?: ""
            !it.isEditable && (words.matches(ownLabel(it)) ||
                id.contains("send") && !id.contains("voice") && !id.contains("money"))
        }.maxByOrNull { service.center(it).second }
        return search() ?: service.deeply { search() }
    }

    private fun send(service: ControlService): JSONObject {
        if (moneyApps.any { service.frontApp().lowercase().contains(it) }) {
            return error("this is a payment app; use tap, the user will be asked")
        }
        val field = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val before = field?.text?.toString().orEmpty()
        val button = sendButton(service)
            ?: return error("no send button found. Use look_screen and tap it in the picture.")
        val (x, y) = service.center(button)
        val done = !service.underStopButton(x, y) && service.gesture(x, y, x, y, 60) ||
            clickableOf(button).performAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (!done) return error("could not press send")
        service.settle(1500)
        if (field == null || before.isEmpty() || !field.refresh()) {
            return ok("pressed send; check the screen before saying it was sent")
        }
        val left = if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
        return if (left != before) ok("sent: the text box is empty now")
        else error("pressed send but the text is still in the box")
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
        val useful = service.nodes().filter {
            it.isClickable || it.isEditable || it.isScrollable || ownLabel(it).isNotEmpty()
        }
        // on long screens keep the top bar and, above all, the newest content at the end
        lastNodes = if (useful.size <= 200) useful else useful.take(40) + useful.takeLast(160)
        val list = JSONArray()
        lastNodes.forEachIndexed { id, node ->
            val (x, y) = service.center(node)
            val type = when {
                node.isPassword -> "password"
                node.isEditable -> "input"
                node.isClickable -> "button"
                node.isScrollable -> "scroll"
                else -> "text"
            }
            var text = label(node).take(160)
            if (text.isEmpty()) text = node.viewIdResourceName?.substringAfterLast('/') ?: ""
            // one short line per element keeps replies fast
            list.put("$id $type \"$text\" @${x.toInt()},${y.toInt()}")
        }
        return JSONObject().put("ok", true).put("app", service.frontApp()).put("elements", list)
    }

    private fun signature(service: ControlService): String =
        service.nodes().joinToString("|") {
            val (_, y) = service.center(it)
            ownLabel(it) + "@" + y.toInt()
        }

    private fun goToBottom(service: ControlService): JSONObject {
        val size = service.resources.displayMetrics
        val x = size.widthPixels / 2f
        val h = size.heightPixels.toFloat()
        var before = signature(service)
        repeat(15) {
            if (!CallState.active) return error("stopped")
            service.gesture(x, h * 0.72f, x, h * 0.25f, 200)
            service.settle(900)
            val after = signature(service)
            if (after == before) return ok("at the bottom; the newest content is at the end of the list")
            before = after
        }
        return ok("scrolled far, but there may still be more below")
    }

    private fun findAndTap(service: ControlService, text: String): JSONObject {
        fun visible() = service.nodes().any { ownLabel(it).contains(text, true) }
        if (!visible()) hideKeyboard(service)
        fun tapIt() = press(service, JSONObject().put("text", text), false).also { lastStep = null }
        if (visible()) return tapIt()
        val size = service.resources.displayMetrics
        val x = size.widthPixels / 2f
        val h = size.heightPixels.toFloat()
        // first to the top, then page by page down
        for (down in listOf(false, true)) {
            var before = signature(service)
            for (page in 0 until 12) {
                if (!CallState.active) return error("stopped")
                if (down) service.gesture(x, h * 0.70f, x, h * 0.35f, 300)
                else service.gesture(x, h * 0.30f, x, h * 0.80f, 150)
                service.settle(700)
                if (visible()) return tapIt()
                val after = signature(service)
                if (after == before) break
                before = after
            }
        }
        return error("'$text' was not found in this list")
    }

    private fun look(service: ControlService): JSONObject {
        if (!app.getSharedPreferences("zero", Context.MODE_PRIVATE).getBoolean("picture", true)) {
            return error("The user turned screen pictures off in settings.")
        }
        if (moneyApps.any { service.frontApp().lowercase().contains(it) }) {
            return error("ZERO does not take pictures of banking or payment apps.")
        }
        val (jpeg, _) = service.picture()
            ?: return error("Android did not allow a picture of this screen")
        sendImage(jpeg)
        Thread.sleep(300)
        return ok("The picture was sent to you. To tap something in it, give x and y from 0 to " +
            "1000 across the picture's width and height, with from_image=true.")
    }

    private fun byId(args: JSONObject): AccessibilityNodeInfo? =
        if (args.has("id")) lastNodes.getOrNull(args.getInt("id"))?.takeIf { it.refresh() } else null

    private fun isRisky(text: String): Boolean {
        val lower = text.lowercase()
        return lower.split(Regex("[^\\p{L}\\p{M}]+")).any { it in riskyWords } ||
            riskyBangla.any { lower.contains(it) }
    }

    private fun isSend(text: String): Boolean =
        text.split(Regex("[^\\p{L}\\p{M}]+")).any { it == "send" } ||
            text.contains("সেন্ড") || text.contains("পাঠা")

    private fun press(service: ControlService, args: JSONObject, long: Boolean): JSONObject {
        var node = byId(args)
        val text = args.optString("text").trim()
        if (args.has("id") && node == null) return error("that id is gone, call read_screen again")
        if (node == null && text.isNotEmpty()) {
            val found = findByText(service, text)
            if (found.isEmpty() && !args.has("x")) return error("'$text' is not on the screen")
            if (found.size > 1 && !args.has("x")) {
                return error("several matches, pick an id from this list")
                    .put("screen", screen(service).opt("elements"))
            }
            node = if (found.size == 1) found[0] else null
        }
        // only if the keyboard covers the target, close it first
        val top = service.keyboardTop()
        if (top != null) {
            val targetY = node?.let { service.center(it).second } ?: args.optInt("y").toFloat()
            if (targetY >= top) {
                hideKeyboard(service)
                if (node == null || !node.refresh()) {
                    return error("the keyboard was closed and the screen moved; read it again")
                }
            }
        }
        val x: Float
        val y: Float
        if (node != null) {
            val point = service.center(node)
            x = point.first
            y = point.second
        } else {
            if (!args.has("x") || !args.has("y")) return error("give id, text or x and y")
            val size = service.resources.displayMetrics
            val real = android.graphics.Point()
            @Suppress("DEPRECATION")
            service.getSystemService(android.view.WindowManager::class.java)
                .defaultDisplay.getRealSize(real)
            val fromImage = args.optBoolean("from_image")
            x = if (fromImage) args.getInt("x") * maxOf(real.x, size.widthPixels) / 1000f
                else args.getInt("x").toFloat()
            y = if (fromImage) args.getInt("y") * maxOf(real.y, size.heightPixels) / 1000f
                else args.getInt("y").toFloat()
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
        val front = service.frontApp().lowercase()
        val lower = words.lowercase()
        val money = moneyApps.any { front.contains(it) } && (isSend(lower) || isRisky(lower)) ||
            isSend(lower) && moneyWords.any { lower.contains(it) }
        if (money || isRisky(lower)) {
            if (!service.confirm("ZERO \"${words.trim().take(60)}\" চাপতে চায়। অনুমতি দেবেন?")) {
                return error("the user did not allow this")
            }
        }
        val screenSize = service.resources.displayMetrics
        if (clickable != null && clickable != node) {
            val box = android.graphics.Rect()
            clickable.getBoundsInScreen(box)
            if (box.width().toLong() * box.height() >
                screenSize.widthPixels.toLong() * screenSize.heightPixels / 3) clickable = null
        }
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        // a real touch works where apps ignore the accessibility click
        val done = !service.underStopButton(x, y) &&
            service.gesture(x, y, x, y, if (long) 800L else 60L) ||
            clickable?.performAction(action) == true
        if (done) {
            val saved = JSONObject().put("x", x.toInt()).put("y", y.toInt()).put("app", front)
            val own = node?.let { ownLabel(it) }.orEmpty()
            if (own.isNotEmpty()) saved.put("text", own)
            lastStep = step(if (long) "long_press" else "tap", saved)
        }
        return if (done) ok("pressed") else error("could not press")
    }

    private fun inputField(service: ControlService, args: JSONObject): AccessibilityNodeInfo? {
        if (args.has("id")) return byId(args)?.takeIf { it.isEditable }
        fun search(): AccessibilityNodeInfo? {
            service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
                ?.let { return it }
            val inputs = service.nodes().filter { it.isEditable }
            return inputs.firstOrNull { it.isFocused } ?: inputs.firstOrNull()
        }
        // a field often appears a moment after the tap that opened it
        for (attempt in 0 until 5) {
            search()?.let { return it }
            Thread.sleep(300)
        }
        return service.deeply { search() }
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
        val target = field.packageName?.toString() ?: ""
        val chat = messagingApps.any { target.contains(it) }
        if (args.optBoolean("send") || args.optBoolean("submit") && chat) {
            service.settle(600) // the send button appears once there is text
            return send(service)
        }
        if (args.optBoolean("submit")) {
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
        val before = if (key == "back") signature(service) else ""
        if (!service.performGlobalAction(action)) return error("could not press $key")
        service.settle()
        if (key == "back" && signature(service) == before) {
            return error("The screen did not change. Look for a close or X button, or press home.")
        }
        return ok(key)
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
