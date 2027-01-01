package dev.couchside.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import kotlin.experimental.xor

class PairingServerTest {
    private val key = "sk-ant-api03-" + "aB3_-".repeat(18)
    private val received = mutableListOf<String>()
    private val server = PairingServer { received += it }.also { it.start() }

    private fun post(body: String) = (URL("http://127.0.0.1:${server.port}/key").openConnection() as HttpURLConnection).run {
        requestMethod = "POST"; doOutput = true
        outputStream.use { it.write(body.toByteArray()) }
        responseCode
    }

    @Test fun acceptsOnePaddedKeyOnly() {
        val pad = Base64.getUrlDecoder().decode(server.fragment)
        val padded = Base64.getEncoder().encodeToString(ByteArray(key.length) { key[it].code.toByte() xor pad[it] })
        assertTrue(URL("http://127.0.0.1:${server.port}/").readText().contains("Send to TV"))
        assertEquals(400, post(Base64.getEncoder().encodeToString(key.toByteArray()))) // sent without the pad
        assertEquals(400, post("not base64!"))
        assertEquals(200, post(padded))
        assertEquals(400, post(padded)) // one use
        assertEquals(listOf(key), received)
        server.stop()
    }
}
