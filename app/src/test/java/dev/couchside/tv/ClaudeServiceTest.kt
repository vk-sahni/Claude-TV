package dev.couchside.tv

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ClaudeServiceTest {
    private val server = MockWebServer()
    private val opus = AskOptions(ModelChoice.OPUS, Depth.BALANCED, webSearch = true)

    @After fun tearDown() = server.shutdown()

    private class Recorder : AnswerListener {
        val end = CountDownLatch(1)
        val firstText = CountDownLatch(1)
        var searching = false; var text = ""; var sources = emptyList<String>(); var note: String? = null; var error: String? = null
        override fun onSearching() { searching = true }
        override fun onText(soFar: String) { text = soFar; firstText.countDown() }
        override fun onDone(text: String, sources: List<String>, note: String?) {
            this.text = text; this.sources = sources; this.note = note; end.countDown()
        }
        override fun onError(message: String) { error = message; end.countDown() }
        fun await() = apply { assertTrue("no result", end.await(20, TimeUnit.SECONDS)) }
    }

    private fun ask(r: Recorder = Recorder(), turns: List<Turn> = listOf(Turn(true, "Hi")), options: AskOptions = opus) =
        ClaudeService(server.url("/").toString().trimEnd('/')).ask("sk-ant-test", turns, options, r) to r

    private fun event(type: String, json: String) = "event: $type\ndata: {\"type\":\"$type\"$json}\n\n"
    private val start = event("message_start", ""","message":{"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5-6","content":[],"stop_reason":null,"stop_sequence":null,"usage":{"input_tokens":1,"output_tokens":1}}""")
    private fun block(i: Int, json: String, vararg deltas: String) =
        event("content_block_start", ""","index":$i,"content_block":$json""") +
            deltas.joinToString("") { event("content_block_delta", ""","index":$i,"delta":$it""") } +
            event("content_block_stop", ""","index":$i""")
    private fun text(i: Int, vararg parts: String) =
        block(i, """{"type":"text","text":""}""", *parts.map { """{"type":"text_delta","text":"$it"}""" }.toTypedArray())
    private fun stop(reason: String) =
        event("message_delta", ""","delta":{"stop_reason":"$reason","stop_sequence":null},"usage":{"output_tokens":5}""") + event("message_stop", "")
    private fun sse(body: String) = MockResponse().setHeader("content-type", "text/event-stream").setBody(body)

    @Test fun streamsAnswerAndSendsHistory() {
        server.enqueue(sse(start + text(0, "Hello", " there") + stop("end_turn")))
        val r = ask(turns = listOf(Turn(true, "One"), Turn(false, "Two"), Turn(true, "Three"))).second.await()
        assertEquals(null, r.error)
        assertEquals("Hello there", r.text)
        assertEquals(null, r.note)
        val req = server.takeRequest()
        val body = req.body.readUtf8()
        assertEquals("Bearer sk-ant-test", req.getHeader("Authorization"))
        assertTrue(req.headers.values("anthropic-beta").joinToString().contains("server-side-fallback-2026-07-01"))
        listOf("\"claude-opus-5-6\"", "\"stream\":true", "\"effort\":\"medium\"", "web_search_20260318", "\"fallbacks\":\"default\"", "\"One\"", "\"Two\"", "\"Three\"")
            .forEach { assertTrue("$it missing in $body", body.contains(it)) }
    }

    @Test fun haikuSendsNoFallbackAndSearchCanBeOff() {
        server.enqueue(sse(start + text(0, "ok") + stop("end_turn")))
        ask(options = AskOptions(ModelChoice.HAIKU, Depth.QUICK, webSearch = false)).second.await()
        val body = server.takeRequest().body.readUtf8()
        assertFalse(body.contains("fallbacks"))
        assertFalse(body.contains("web_search"))
    }

    @Test fun resumesPausedSearchAndCollectsSources() {
        val search = block(0, """{"type":"server_tool_use","id":"srvtoolu_1","name":"web_search","input":{}}""", """{"type":"input_json_delta","partial_json":"{\"query\":\"x\"}"}""")
        val cited = block(0, """{"type":"text","text":"","citations":[]}""", """{"type":"text_delta","text":"Found."}""",
            """{"type":"citations_delta","citation":{"type":"web_search_result_location","url":"https://www.example.com/a","title":"A page","encrypted_index":"e","cited_text":"c"}}""")
        server.enqueue(sse(start + search + stop("pause_turn")))
        server.enqueue(sse(start + cited + stop("end_turn")))
        val r = ask().second.await()
        assertEquals(null, r.error)
        assertTrue(r.searching)
        assertEquals("Found.", r.text)
        assertEquals(listOf("A page (example.com)"), r.sources)
        server.takeRequest()
        assertTrue(server.takeRequest().body.readUtf8().contains("srvtoolu_1"))
    }

    @Test fun explainsFailures() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}"""))
        assertTrue(ask().second.await().error!!.contains("wasn’t accepted"))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"type":"error","error":{"type":"invalid_request_error","message":"Your credit balance is too low"}}"""))
        assertEquals("Claude couldn’t answer: Your credit balance is too low", ask().second.await().error)
        server.enqueue(sse(start + stop("refusal")))
        assertTrue(ask().second.await().error!!.contains("declined"))
    }

    @Test fun cancelKeepsPartialAnswer() {
        server.enqueue(sse(start + text(0, "Partial") + stop("end_turn") + " ".repeat(4000)).throttleBody(600, 1, TimeUnit.SECONDS))
        val (call, r) = ask()
        assertTrue(r.firstText.await(20, TimeUnit.SECONDS))
        call.cancel()
        r.await()
        assertEquals(null, r.error)
        assertEquals("Partial", r.text)
        assertEquals("Stopped.", r.note)
    }
}
