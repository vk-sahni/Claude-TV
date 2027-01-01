package dev.couchside.tv

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Talks to a Couchside server (see /server), which holds the API key and counts each person's questions. */
class HostedService(private val baseUrl: String) : Answerer {
    class Device(val secret: String, val code: String, val url: String)
    class Account(val email: String, val paid: Boolean, val left: Int, val limit: Int)

    /** The server answered with a message meant for the viewer. */
    open class Refused(message: String) : Exception(message)
    class SignedOut(message: String) : Refused(message)
    class CodeExpired : Exception()

    fun startSignIn(): Device = request("POST", "/v1/device", null, JSONObject()).let {
        Device(it.getString("secret"), it.getString("code"), it.getString("url"))
    }

    /** The sign-in token once a phone has approved this TV, or null while waiting. */
    fun claim(device: Device): String? {
        val answer = request("POST", "/v1/device/claim", null, JSONObject().put("secret", device.secret))
        return when (answer.getString("status")) {
            "ok" -> answer.getString("token")
            "waiting" -> null
            else -> throw CodeExpired()
        }
    }

    fun account(token: String): Account = request("GET", "/v1/account", token).let {
        Account(it.getString("email"), it.getString("plan") == "paid", it.getInt("left"), it.getInt("limit"))
    }

    fun signOut(token: String) { request("DELETE", "/v1/session", token) }

    fun deleteAccount(token: String) { request("DELETE", "/v1/account", token) }

    /** The server chooses the model and its settings, so [options] only says which screen this is. */
    override fun ask(credential: String, turns: List<Turn>, options: AskOptions, listener: AnswerListener): Answerer.Call {
        val call = Answerer.Call()
        val body = JSONObject().put("screen", if (options.handheld) "web" else "tv").put("turns", JSONArray().apply {
            turns.forEach { put(JSONObject().put("role", if (it.fromUser) "user" else "assistant").put("text", it.text)) }
        })
        thread(name = "hosted-request") {
            val text = StringBuilder()
            try {
                val connection = open("POST", "/v1/ask", credential)
                connection.readTimeout = 60_000 // the server sends a heartbeat every 15 seconds
                call.attach(AutoCloseable { connection.disconnect() })
                send(connection, body)
                check(connection)
                read(connection, text, listener)
            } catch (e: Exception) {
                when {
                    call.cancelled -> listener.onDone(text.toString(), emptyList(), "Stopped.")
                    text.isNotEmpty() -> listener.onDone(text.toString(), emptyList(), "The answer was cut short. ${describe(e)}")
                    else -> listener.onError(describe(e))
                }
            }
        }
        return call
    }

    private fun read(connection: HttpURLConnection, text: StringBuilder, listener: AnswerListener) {
        connection.inputStream.bufferedReader().use { reader ->
            var event = ""
            while (true) {
                val line = reader.readLine() ?: throw IOException("The answer ended early")
                if (line.startsWith("event: ")) event = line.substring(7)
                if (!line.startsWith("data: ")) continue
                val data = JSONObject(line.substring(6))
                when (event) {
                    "text" -> listener.onText(text.append(data.getString("text")).toString())
                    "error" -> throw Refused(data.getString("message"))
                    "done" -> {
                        if (text.isBlank()) throw Refused("No answer came back. Please try again.")
                        val left = data.getInt("left")
                        val note = if (data.isNull("note")) null else data.getString("note")
                        val warning = if (left <= 3) "$left question${if (left == 1) "" else "s"} left." else null
                        return listener.onDone(text.toString(), emptyList(), listOfNotNull(note, warning).joinToString(" ").ifEmpty { null })
                    }
                }
            }
        }
    }

    private fun request(method: String, path: String, token: String?, body: JSONObject? = null): JSONObject {
        val connection = open(method, path, token)
        try {
            body?.let { send(connection, it) }
            check(connection)
            return JSONObject(connection.inputStream.bufferedReader().readText())
        } finally {
            connection.disconnect()
        }
    }

    private fun open(method: String, path: String, token: String?) = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
        requestMethod = method
        connectTimeout = 15_000
        readTimeout = 20_000
        instanceFollowRedirects = false
        token?.let { setRequestProperty("Authorization", "Bearer $it") }
    }

    private fun send(connection: HttpURLConnection, body: JSONObject) {
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.outputStream.use { it.write(body.toString().toByteArray()) }
    }

    private fun check(connection: HttpURLConnection) {
        val status = connection.responseCode
        if (status == 200) return
        val message = runCatching { JSONObject(connection.errorStream.bufferedReader().readText()).getString("error") }.getOrNull()
            ?: "Couchside isn’t available right now. Try again in a moment."
        throw if (status == 401) SignedOut(message) else Refused(message)
    }

    companion object {
        fun describe(e: Throwable): String = when (e) {
            is Refused -> e.message!!
            is IOException -> "Can’t reach Couchside. Check your internet connection."
            else -> "Something went wrong. Please try again."
        }
    }
}
