package dev.couchside.tv

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Turn(val fromUser: Boolean, val text: String, val sources: List<String> = emptyList())

class Chat(val id: String = UUID.randomUUID().toString(), var updated: Long = 0, val turns: MutableList<Turn> = mutableListOf()) {
    val title get() = turns.firstOrNull()?.text?.replace(Regex("\\s+"), " ")?.take(80) ?: "New chat"
}

/** One JSON file per chat in the app's private storage. */
class ChatStore(private val dir: File) {
    fun list(): List<Chat> = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
        .mapNotNull { runCatching { parse(String(AtomicFile(it).readFully())) }.getOrNull() }
        .sortedByDescending { it.updated }

    fun save(chat: Chat) {
        dir.mkdirs()
        val json = JSONObject().put("id", chat.id).put("updated", chat.updated).put("turns", JSONArray().apply {
            chat.turns.forEach {
                put(JSONObject().put("user", it.fromUser).put("text", it.text).put("sources", JSONArray(it.sources)))
            }
        })
        val file = AtomicFile(file(chat))
        val out = file.startWrite()
        try {
            out.write(json.toString().toByteArray())
            file.finishWrite(out)
        } catch (e: java.io.IOException) {
            file.failWrite(out)
            throw e
        }
    }

    fun delete(chat: Chat) = AtomicFile(file(chat)).delete()

    fun clear() {
        dir.deleteRecursively()
    }

    private fun file(chat: Chat) = dir.resolve("${chat.id}.json")

    private fun parse(text: String): Chat {
        val o = JSONObject(text)
        val turns = o.getJSONArray("turns")
        return Chat(o.getString("id"), o.getLong("updated"), MutableList(turns.length()) { i ->
            val t = turns.getJSONObject(i)
            val s = t.getJSONArray("sources")
            Turn(t.getBoolean("user"), t.getString("text"), List(s.length()) { s.getString(it) })
        })
    }
}
