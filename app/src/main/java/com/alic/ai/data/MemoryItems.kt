package com.alic.ai.data

import org.json.JSONArray
import org.json.JSONObject

/** One saved memory item. Saved only when the user asks for it. */
data class MemItem(val folder: String, val text: String, val at: Long)

object MemoryItems {
    fun list(json: String): List<MemItem> = try {
        val a = JSONArray(json)
        (0 until a.length()).map {
            val o = a.getJSONObject(it)
            MemItem(o.getString("f"), o.getString("t"), o.optLong("at"))
        }
    } catch (e: Exception) {
        emptyList()
    }

    fun toJson(items: List<MemItem>): String {
        val a = JSONArray()
        items.forEach { a.put(JSONObject().put("f", it.folder).put("t", it.text).put("at", it.at)) }
        return a.toString()
    }

    fun folders(csv: String): List<String> = csv.split('\u0001').filter { it.isNotBlank() }

    fun joinFolders(list: List<String>): String = list.joinToString("\u0001")

    /** Text added to the AI prompt. Only items the user saved. */
    fun promptBlock(s: AppSettings): String {
        if (!s.memoryEnabled) return ""
        val items = list(s.memoryItemsJson)
        if (items.isEmpty()) return ""
        return "\nSaved memory (saved only because the user asked; use when relevant, never invent):\n" +
            items.joinToString("\n") { "- [${it.folder}] ${it.text}" }
    }
}
