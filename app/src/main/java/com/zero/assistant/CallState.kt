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
