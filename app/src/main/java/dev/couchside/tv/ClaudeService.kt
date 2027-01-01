package dev.couchside.tv

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.helpers.BetaMessageAccumulator
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaMessage
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaWebSearchTool20260318
import com.anthropic.models.beta.messages.MessageCreateParams
import java.net.URI
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.concurrent.thread

class AskOptions(val model: ModelChoice, val depth: Depth, val webSearch: Boolean, val handheld: Boolean = false)

/** Callbacks arrive on a background thread. Exactly one of [onDone] and [onError] ends every request. */
interface AnswerListener {
    fun onSearching()
    fun onText(soFar: String)
    fun onDone(text: String, sources: List<String>, note: String?)
    fun onError(message: String)
}

/** Something that can answer a chat. [credential] is an API key or a sign-in, depending on the version. */
interface Answerer {
    fun ask(credential: String, turns: List<Turn>, options: AskOptions, listener: AnswerListener): Call

    /** A running request. [cancel] is safe on any thread, including the main one. */
    class Call {
        @Volatile var cancelled = false
            private set
        @Volatile private var stream: AutoCloseable? = null

        fun cancel() {
            cancelled = true
            closeStream()
        }

        internal fun attach(s: AutoCloseable) {
            stream = s
            if (cancelled) closeStream()
        }

        // Closing writes to the socket, which Android forbids on the main thread.
        private fun closeStream() {
            stream?.let { thread { runCatching { it.close() } } }
        }
    }
}

/** Talks to Claude directly with the user's own API key. */
class ClaudeService(private val baseUrl: String? = null) : Answerer {
    private var cached: Pair<String, AnthropicClient>? = null

    override fun ask(credential: String, turns: List<Turn>, options: AskOptions, listener: AnswerListener): Answerer.Call {
        val call = Answerer.Call()
        val history = turns.toList()
        thread(name = "claude-request") { run(call, credential, history, options, listener) }
        return call
    }

    private fun run(call: Answerer.Call, apiKey: String, turns: List<Turn>, options: AskOptions, listener: AnswerListener) {
        val text = StringBuilder()
        val sources = LinkedHashSet<String>()
        try {
            val client = client(apiKey)
            val params = request(turns, options)
            var final: BetaMessage
            var resumes = 0
            while (true) {
                final = stream(client, params.build(), call, text, listener)
                sources += sourcesOf(final)
                // A long web search can pause the turn. Sending the reply back unchanged resumes it.
                if (final.stopReason().orElse(null) != BetaStopReason.PAUSE_TURN || resumes++ >= MAX_RESUMES) break
                params.addMessage(final)
                final.container().ifPresent { params.container(it.id()) }
            }
            when (final.stopReason().orElse(null)) {
                BetaStopReason.REFUSAL ->
                    return listener.onError("Claude declined to answer that. Try asking it a different way.")
                BetaStopReason.MODEL_CONTEXT_WINDOW_EXCEEDED ->
                    return listener.onError("This chat has grown too long. Start a new one to carry on.")
            }
            if (text.isBlank()) return listener.onError("No answer came back. Please try again.")
            val note = when (final.stopReason().orElse(null)) {
                BetaStopReason.END_TURN -> null
                else -> "The answer was cut short. Ask Claude to continue."
            }
            listener.onDone(text.toString(), sources.toList(), note)
        } catch (e: Exception) {
            if (call.cancelled) listener.onDone(text.toString(), sources.toList(), "Stopped.")
            else listener.onError(describe(e))
        }
    }

    private fun stream(
        client: AnthropicClient, params: MessageCreateParams, call: Answerer.Call, text: StringBuilder, listener: AnswerListener,
    ): BetaMessage {
        val accumulator = BetaMessageAccumulator.create()
        client.beta().messages().createStreaming(params).use { response ->
            call.attach(response)
            var toolSinceText = false
            for (event in response.stream()) {
                if (call.cancelled) throw java.io.InterruptedIOException()
                accumulator.accumulate(event)
                event.contentBlockStart().ifPresent { start ->
                    if (start.contentBlock().serverToolUse().isPresent) {
                        toolSinceText = true
                        listener.onSearching()
                    }
                }
                event.contentBlockDelta().flatMap { it.delta().text() }.ifPresent { delta ->
                    // Cited answers arrive as many text blocks that join up; only a search starts a new paragraph.
                    if (toolSinceText && text.isNotEmpty()) text.append("\n\n")
                    toolSinceText = false
                    text.append(delta.text())
                    listener.onText(text.toString())
                }
            }
        }
        if (call.cancelled) throw java.io.InterruptedIOException()
        return accumulator.message()
    }

    private fun request(turns: List<Turn>, options: AskOptions): MessageCreateParams.Builder {
        val today = LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.ENGLISH))
        val params = MessageCreateParams.builder()
            .model(options.model.id)
            .maxTokens(64_000)
            .system("${if (options.handheld) PHONE else TV} $STYLE Today is $today.")
            .outputConfig(BetaOutputConfig.builder().effort(options.depth.effort).build())
            .cacheControl(BetaCacheControlEphemeral.builder().build())
        if (options.webSearch) params.addTool(BetaWebSearchTool20260318.builder().maxUses(5).build())
        if (options.model.hasFallback) {
            params.addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01).fallbacksDefault()
        }
        turns.forEach { if (it.fromUser) params.addUserMessage(it.text) else params.addAssistantMessage(it.text) }
        return params
    }

    private fun sourcesOf(message: BetaMessage): List<String> = message.content().flatMap { block ->
        block.text().flatMap { it.citations() }.orElse(emptyList()).mapNotNull { citation ->
            citation.webSearchResultLocation().orElse(null)?.let { hit ->
                val site = runCatching { URI(hit.url()).host?.removePrefix("www.") }.getOrNull() ?: hit.url()
                hit.title().map { "$it ($site)" }.orElse(site)
            }
        }
    }

    @Synchronized
    private fun client(apiKey: String): AnthropicClient {
        cached?.let { (key, client) -> if (key == apiKey) return client }
        val builder = AnthropicOkHttpClient.builder().apiKey(apiKey)
        baseUrl?.let { builder.baseUrl(it) }
        return builder.build().also { cached = apiKey to it }
    }

    private fun describe(e: Exception): String = when (e) {
        is UnauthorizedException -> "That API key wasn’t accepted. Connect a new one in Settings."
        is PermissionDeniedException -> "This API key isn’t allowed to do that. ${apiMessage(e)}"
        is RateLimitException -> "You’ve hit your API rate limit. Wait a moment, then send again."
        is AnthropicServiceException ->
            if (e.statusCode() >= 500) "Claude is busy right now. Try again in a moment."
            else "Claude couldn’t answer: ${apiMessage(e)}"
        is AnthropicIoException, is java.io.IOException -> "Can’t reach Claude. Check your internet connection."
        else -> "Something went wrong: ${e.message ?: e.javaClass.simpleName}"
    }

    private fun apiMessage(e: AnthropicServiceException): String = runCatching {
        val body = e.body().asObject().get()
        body.getValue("error").asObject().get().getValue("message").asString().get()
    }.getOrElse { e.message ?: "unknown error" }

    private companion object {
        const val MAX_RESUMES = 4
        const val TV = "You are answering in a TV app. People read your answers from a sofa several metres away, " +
            "and sometimes have them read aloud, often with others in the room. " +
            "They type with a remote or dictate, so expect brief or misheard wording."
        const val PHONE = "You are answering in a phone app. People sometimes dictate, so expect brief or misheard wording."
        const val STYLE = "Lead with the answer, keep paragraphs short, and prefer a few sentences or a short list " +
            "unless they ask for depth. Avoid wide tables and long code blocks."
    }
}
