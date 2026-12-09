package com.zero.assistant

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** The installed apps, scanned once and kept in a file so opening one is instant. */
object Apps {
    data class Item(val label: String, val pack: String)

    @Volatile private var cache: List<Item>? = null

    private fun file(context: Context) = File(context.filesDir, "apps.json")

    private fun launchable(context: Context) = context.packageManager.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)

    fun all(context: Context): List<Item> {
        cache?.let { return it }
        val saved = runCatching {
            val array = JSONArray(file(context).readText())
            List(array.length()) {
                val item = array.getJSONObject(it)
                Item(item.getString("label"), item.getString("package"))
            }
        }.getOrNull()
        if (saved != null) cache = saved
        return saved ?: emptyList()
    }

    /** True when never scanned, or apps were installed or removed since. */
    fun needsScan(context: Context): Boolean {
        val now = launchable(context).map { it.activityInfo.packageName }.toSet()
        return all(context).map { it.pack }.toSet() != now
    }

    @Synchronized
    fun scan(context: Context, progress: (Int, Int, Item) -> Unit = { _, _, _ -> }): List<Item> {
        val manager = context.packageManager
        val found = launchable(context).distinctBy { it.activityInfo.packageName }
        val items = found.mapIndexed { i, info ->
            val item = Item(info.loadLabel(manager).toString(), info.activityInfo.packageName)
            progress(i + 1, found.size, item)
            item
        }.sortedBy { it.label.lowercase() }
        val array = JSONArray()
        items.forEach { array.put(JSONObject().put("label", it.label).put("package", it.pack)) }
        file(context).writeText(array.toString())
        cache = items
        return items
    }

    fun find(context: Context, name: String): Item? {
        val wanted = name.trim().lowercase()
        fun search(list: List<Item>) = list.firstOrNull { it.pack.lowercase() == wanted }
            ?: list.firstOrNull { it.label.lowercase() == wanted }
            ?: list.firstOrNull { it.label.lowercase().startsWith(wanted) }
            ?: list.firstOrNull { it.label.lowercase().contains(wanted) }
        if (wanted.isEmpty()) return null
        return search(all(context)) ?: search(scan(context))
    }
}
