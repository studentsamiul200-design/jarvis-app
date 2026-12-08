package com.zero.assistant

/** Shared between the service and the screen. Touch only on the main thread. */
object CallState {
    class Message(val who: String, var text: String, var done: Boolean = false)

    @Volatile var active = false
    var connected = false
    var muted = false
    var status = "বন্ধ আছে"
    var startedAt = 0L
    val chat = ArrayList<Message>()
    var onChange: (() -> Unit)? = null

    @Volatile private var heard = ""
    @Volatile private var heardAt = 0L

    fun hear(text: String) {
        val now = System.currentTimeMillis()
        if (now - heardAt > 6000) heard = ""
        heard = (heard + text).takeLast(200)
        heardAt = now
    }

    /** True once if the user recently said to send. Call from a background thread. */
    fun takeSendOrder(): Boolean {
        val order = Regex("send|সেন্ড|সেণ্ড|পাঠা|भेज|सेंड", RegexOption.IGNORE_CASE)
        repeat(8) {
            // the transcript can arrive a moment after the tool call
            if (System.currentTimeMillis() - heardAt < 30_000 && order.containsMatchIn(heard)) {
                heard = ""
                return true
            }
            Thread.sleep(250)
        }
        return false
    }

    fun changed() { onChange?.invoke() }

    fun addText(who: String, text: String) {
        val last = chat.lastOrNull()
        if (last != null && last.who == who && !last.done) last.text += text
        else chat.add(Message(who, text))
        while (chat.size > 200) chat.removeAt(0)
        changed()
    }

    fun endTurn() { chat.lastOrNull()?.done = true }
}
