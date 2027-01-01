package dev.couchside.tv

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class HostedServiceTest {
    private val server = MockWebServer()
    private val service by lazy { HostedService(server.url("/").toString().trimEnd('/')) }

    @After fun tearDown() = server.shutdown()

    private fun json(body: String, status: Int = 200) = server.enqueue(MockResponse().setResponseCode(status).setBody(body))
    private fun sse(body: String) = server.enqueue(MockResponse().setHeader("content-type", "text/event-stream").setBody(body))

    private fun ask(): Triple<String?, String?, String?> {
        val end = CountDownLatch(1)
        var result = Triple<String?, String?, String?>(null, null, null)
        service.ask("tok", listOf(Turn(true, "One"), Turn(false, "Two"), Turn(true, "Three")), AskOptions(ModelChoice.OPUS, Depth.DEEP, true),
            object : AnswerListener {
                override fun onSearching() = Unit
                override fun onText(soFar: String) = Unit
                override fun onDone(text: String, sources: List<String>, note: String?) { result = Triple(text, note, null); end.countDown() }
                override fun onError(message: String) { result = Triple(null, null, message); end.countDown() }
            })
        assertTrue(end.await(20, TimeUnit.SECONDS))
        return result
    }

    @Test fun signsIn() {
        json("""{"secret":"s","code":"BCDF2345","url":"https://x/link?code=BCDF2345"}""")
        json("""{"status":"waiting"}""")
        json("""{"status":"ok","token":"tok"}""")
        json("""{"status":"expired"}""")
        val device = service.startSignIn()
        assertNull(service.claim(device))
        assertEquals("tok", service.claim(device))
        assertThrows(HostedService.CodeExpired::class.java) { service.claim(device) }
        json("""{"error":"Signed out"}""", 401)
        assertThrows(HostedService.SignedOut::class.java) { service.account("old") }
    }

    @Test fun streamsAnswerAndWarnsWhenFewAreLeft() {
        sse(": waiting\n\nevent: text\ndata: {\"text\":\"Hello\"}\n\nevent: text\ndata: {\"text\":\" there\"}\n\nevent: done\ndata: {\"note\":null,\"left\":1}\n\n")
        assertEquals(Triple("Hello there", "1 question left.", null), ask())
        val sent = server.takeRequest()
        assertEquals("Bearer tok", sent.getHeader("Authorization"))
        val turns = JSONObject(sent.body.readUtf8()).getJSONArray("turns")
        assertEquals(listOf("user", "assistant", "user"), List(3) { turns.getJSONObject(it).getString("role") })
    }

    @Test fun explainsFailures() {
        json("""{"error":"You’ve used all your free questions."}""", 402)
        assertEquals("You’ve used all your free questions.", ask().third)
        json("<html>bad gateway</html>", 502)
        assertTrue(ask().third!!.contains("isn’t available"))
        sse("event: text\ndata: {\"text\":\"Half\"}\n\n")
        val cut = ask()
        assertEquals("Half", cut.first)
        assertTrue(cut.second!!.contains("cut short"))
    }
}
