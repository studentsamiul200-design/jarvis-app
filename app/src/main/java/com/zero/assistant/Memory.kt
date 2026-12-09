package com.zero.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.Period

/** What ZERO remembers between calls: facts the user told, and learned routines. */
object Memory {
    private fun file(context: Context) = File(context.filesDir, "memory.json")

    private fun load(context: Context): JSONObject {
        val data = runCatching { JSONObject(file(context).readText()) }.getOrDefault(JSONObject())
        if (!data.has("facts")) data.put("facts", JSONArray())
        if (!data.has("routines")) data.put("routines", JSONObject())
        return data
    }

    private fun save(context: Context, data: JSONObject) = file(context).writeText(data.toString())

    private fun facts(data: JSONObject): List<String> {
        val array = data.getJSONArray("facts")
        return List(array.length()) { array.getString(it) }
    }

    @Synchronized
    fun remember(context: Context, fact: String) {
        val data = load(context)
        val list = (facts(data) - fact + fact).takeLast(100)
        save(context, data.put("facts", JSONArray(list)))
    }

    /** Removes facts and routines containing the words. Returns how many. */
    @Synchronized
    fun forget(context: Context, words: String): Int {
        if (words.isBlank()) return 0
        val data = load(context)
        val old = facts(data)
        val kept = old.filterNot { it.contains(words, true) }
        data.put("facts", JSONArray(kept))
        val routines = data.getJSONObject("routines")
        val gone = routines.keys().asSequence().filter { it.contains(words, true) }.toList()
        gone.forEach { routines.remove(it) }
        save(context, data)
        return old.size - kept.size + gone.size
    }

    @Synchronized
    fun saveRoutine(context: Context, name: String, steps: List<JSONObject>) {
        val data = load(context)
        val routines = data.getJSONObject("routines")
        routines.remove(name)
        routines.put(name, JSONArray(steps))
        // keep the newest ones
        val names = routines.keys().asSequence().toList()
        names.take(maxOf(0, names.size - 40)).forEach { routines.remove(it) }
        save(context, data)
    }

    @Synchronized
    fun routine(context: Context, name: String): JSONArray? =
        load(context).getJSONObject("routines").optJSONArray(name)

    @Synchronized
    fun routineNames(context: Context): List<String> =
        load(context).getJSONObject("routines").keys().asSequence().toList()

    private fun words(text: String) =
        text.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.length > 1 }.toSet()

    /** A routine whose request used nearly the same words. */
    @Synchronized
    fun similar(context: Context, request: String): String? {
        val wanted = words(request)
        if (wanted.size < 2) return null
        return routineNames(context).firstOrNull {
            val have = words(it)
            (wanted intersect have).size.toDouble() / (wanted union have).size >= 0.75
        }
    }

    @Synchronized
    fun describe(context: Context): String {
        val data = load(context)
        val names = data.getJSONObject("routines").keys().asSequence().toList()
        return "Remembered facts:\n" + facts(data).joinToString("\n") { "- $it" } +
            "\n\nLearned routines:\n" + names.joinToString("\n") { "- $it" }
    }

    @Synchronized
    fun clear(context: Context) { file(context).delete() }

    fun personality(context: Context): String {
        val own = File(context.filesDir, "personality.txt")
        return if (own.exists()) own.readText()
        else context.assets.open("personality.txt").bufferedReader().use { it.readText() }
    }

    fun setPersonality(context: Context, text: String?) {
        val own = File(context.filesDir, "personality.txt")
        if (text.isNullOrBlank()) own.delete() else own.writeText(text.take(20_000))
    }

    /** Everything about ZERO and the user that goes into each call. */
    fun brief(context: Context): String {
        val today = LocalDate.now()
        val age = Period.between(LocalDate.of(2026, 12, 8), today)
        val user = context.getSharedPreferences("zero", Context.MODE_PRIVATE)
            .getString("user", "").orEmpty().ifEmpty { "Samiul Islam" }
        return personality(context) +
            "\n\nToday is $today. Your age: ${age.years} years, ${age.months} months, ${age.days} days." +
            "\nYour creator is Samiul Islam (সামিউল ইসলাম). If anyone asks who made you, say " +
            "his name proudly. The user's name is $user." +
            "\n\n" + describe(context) +
            "\n\nInstalled apps: " + Apps.all(context).joinToString(", ") { it.label }
    }
}
