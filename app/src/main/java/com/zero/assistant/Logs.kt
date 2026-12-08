package com.zero.assistant

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Logs {
    private val lines = ArrayDeque<String>()

    @Synchronized
    fun add(msg: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        lines.addLast("$time  $msg")
        while (lines.size > 300) lines.removeFirst()
    }

    @Synchronized
    fun text(): String = if (lines.isEmpty()) "এখনো কোনো লগ নেই" else lines.joinToString("\n")

    @Synchronized
    fun clear() = lines.clear()
}
