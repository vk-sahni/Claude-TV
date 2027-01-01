package dev.couchside.tv

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import io.noties.markwon.Markwon
import io.noties.markwon.ext.tables.TablePlugin

class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var markwon: Markwon

    private lateinit var chatList: LinearLayout
    private lateinit var transcript: TranscriptView
    private lateinit var messages: LinearLayout
    private lateinit var empty: View
    private lateinit var status: TextView
    private lateinit var input: EditText
    private lateinit var send: Button
    private lateinit var read: Button

    private var handheld = false
    private var rail: View? = null // the chat list, when it opens over the chat
    private var chat = Chat()
    private var call: Answerer.Call? = null
    private var question: View? = null
    private var tts: TextToSpeech? = null
    private var reading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handheld = isHandheld
        setContentView(if (handheld) R.layout.activity_main_phone else R.layout.activity_main)
        markwon = Markwon.builder(this).usePlugin(TablePlugin.create(this)).build()
        chatList = findViewById(R.id.chats)
        transcript = findViewById(R.id.transcript)
        messages = findViewById(R.id.messages)
        empty = findViewById(R.id.empty)
        status = findViewById(R.id.status)
        input = findViewById(R.id.input)
        send = findViewById(R.id.send)
        read = findViewById(R.id.read)

        if (handheld) {
            padForSystemBars(findViewById(R.id.root))
            rail = findViewById(R.id.rail)
            findViewById<View>(R.id.menu).setOnClickListener {
                getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
                rail?.run { visibility = if (visibility == View.VISIBLE) View.GONE else View.VISIBLE }
            }
            // Wraps long questions while the keyboard keeps its Send key.
            input.setHorizontallyScrolling(false)
            input.maxLines = 4
        }

        findViewById<View>(R.id.new_chat).setOnClickListener { open(Chat()); focusStart() }
        findViewById<View>(R.id.settings).setOnClickListener { openSettings() }
        findViewById<View>(R.id.speak).apply {
            val canListen = packageManager.resolveActivity(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), 0) != null
            visibility = if (canListen) View.VISIBLE else View.GONE
            setOnClickListener { listen() }
        }
        send.setOnClickListener { if (call != null) stopAnswer() else submit(input.text.toString()) }
        read.setOnClickListener { toggleReading() }
        input.setOnEditorActionListener { _, action, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (action == EditorInfo.IME_ACTION_SEND || enter) submit(input.text.toString())
            true
        }
        open(Chat())
    }

    override fun onResume() {
        super.onResume()
        // Settings may have changed the key, the text size or the saved chats.
        if (call == null) {
            val kept = chat.turns.isEmpty() || app.chats.list().any { it.id == chat.id }
            open(if (kept) chat else Chat())
        }
        // Posted, because focus set before the window is attached can be lost to the first button in the rail.
        window.decorView.post { if (call == null && !(chat.turns.isNotEmpty() && transcript.requestFocus())) focusStart() }
    }

    override fun onStop() {
        super.onStop()
        stopReading()
    }

    override fun onDestroy() {
        call?.cancel()
        main.removeCallbacksAndMessages(null)
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && read.visibility == View.VISIBLE) {
            toggleReading()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            rail?.visibility == View.VISIBLE -> rail?.visibility = View.GONE
            call != null -> stopAnswer()
            reading -> stopReading()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    // ---- Chats ----

    private fun open(next: Chat) {
        if (next !== chat) {
            call?.cancel()
            call = null
            stopReading()
            input.text.clear()
        }
        chat = next
        rail?.visibility = View.GONE
        status("")
        messages.removeAllViews()
        question = null
        transcript.userScrolled = false
        next.turns.forEach { if (it.fromUser) question = addQuestion(it.text) else addAnswer().show(it.text, it.sources) }
        refresh()
        refreshChatList()
        pinQuestion()
    }

    private fun refreshChatList() {
        chatList.removeAllViews()
        app.chats.list().take(50).forEach { saved ->
            chatList.addView(Button(this, null, 0, R.style.Btn_Row).apply {
                text = saved.title
                isActivated = saved.id == chat.id
                setOnClickListener { open(saved); if (!transcript.requestFocus()) focusStart() }
                setOnLongClickListener { confirmDelete(saved); true }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    private fun confirmDelete(saved: Chat) {
        AlertDialog.Builder(this)
            .setTitle("Delete this chat?")
            .setMessage(saved.title)
            .setNegativeButton("Keep", null)
            .setPositiveButton("Delete") { _, _ ->
                app.chats.delete(saved)
                if (saved.id == chat.id) open(Chat()) else refreshChatList()
                focusStart()
            }
            .show()
    }

    /** Brings every control in line with the current chat, key and request. */
    private fun refresh() {
        val hasKey = app.vault.read() != null
        val isEmpty = messages.childCount == 0
        empty.visibility = if (isEmpty) View.VISIBLE else View.GONE
        transcript.visibility = if (isEmpty) View.INVISIBLE else View.VISIBLE
        findViewById<View>(R.id.composer).visibility = if (hasKey) View.VISIBLE else View.INVISIBLE
        send.setText(if (call != null) R.string.stop else R.string.send)
        transcript.nextFocusDownId = if (call != null) R.id.send else R.id.input
        read.visibility = if (call == null && chat.turns.any { !it.fromUser }) View.VISIBLE else View.GONE
        if (isEmpty) showEmpty(hasKey)
    }

    private fun showEmpty(hasKey: Boolean) {
        val hosted = app.hosted != null
        findViewById<TextView>(R.id.empty_title).setText(
            if (hasKey) R.string.empty_title else if (hosted) R.string.empty_signed_out_title else R.string.empty_no_key_title
        )
        findViewById<TextView>(R.id.empty_body).setText(
            if (hosted) (if (handheld) R.string.empty_signed_out_body_phone else R.string.empty_signed_out_body)
            else if (handheld) R.string.empty_no_key_body_phone else R.string.empty_no_key_body
        )
        findViewById<View>(R.id.empty_body).visibility = if (hasKey) View.GONE else View.VISIBLE
        val box = findViewById<LinearLayout>(R.id.starters)
        box.removeAllViews()
        fun add(label: String, action: () -> Unit) = box.addView(Button(this, null, 0, R.style.Btn).apply {
            text = label
            if (handheld) setPadding(dp(18), dp(10), dp(18), dp(10))
            setOnClickListener { action() }
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })
        if (hasKey) resources.getStringArray(R.array.starters).forEach { s -> add(s) { submit(s) } }
        else add(getString(if (hosted) R.string.sign_in else R.string.connect)) { openSettings() }
    }

    private fun focusStart() {
        if (app.vault.read() == null) findViewById<LinearLayout>(R.id.starters).getChildAt(0)?.requestFocus()
        else input.requestFocus()
    }

    private fun openSettings() = startActivity(Intent(this, SettingsActivity::class.java))

    // ---- Asking ----

    private fun submit(raw: String) {
        val text = raw.trim()
        if (text.isEmpty() || call != null) return
        val key = app.vault.read() ?: return openSettings()
        stopReading()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
        input.text.clear()

        val current = chat
        current.turns += Turn(true, text)
        question = addQuestion(text)
        val answer = addAnswer()
        transcript.userScrolled = false
        status("Thinking…")

        // Drops callbacks from a request that the viewer has already left behind.
        var mine: Answerer.Call? = null
        fun ifCurrent(block: () -> Unit) = main.post { if (call != null && call === mine) block() }

        var latest = ""
        var drawQueued = false
        mine = app.claude.ask(key, current.turns, AskOptions(app.prefs.model, app.prefs.depth, app.prefs.webSearch, handheld),
            object : AnswerListener {
                override fun onSearching() { ifCurrent { status("Searching the web…") } }

                // Re-rendering Markdown for every token is too much for TV processors, so draw a few times a second.
                override fun onText(soFar: String) {
                    main.post {
                        latest = soFar
                        if (drawQueued) return@post
                        drawQueued = true
                        main.postDelayed({
                            drawQueued = false
                            if (call != null && call === mine) {
                                status("Writing…")
                                answer.show(latest, emptyList())
                                pinQuestion()
                            }
                        }, 120)
                    }
                }

                override fun onDone(text: String, sources: List<String>, note: String?) {
                    ifCurrent {
                        if (text.isBlank()) return@ifCurrent giveBack(current, answer, note ?: "")
                        call = null
                        current.turns += Turn(false, text, sources)
                        current.updated = System.currentTimeMillis()
                        answer.show(text, sources)
                        val saved = runCatching { app.chats.save(current) }.isSuccess
                        status(if (saved) note ?: "" else "This chat couldn’t be saved. This device may be out of storage.")
                        refresh()
                        refreshChatList()
                        pinQuestion()
                    }
                }

                override fun onError(message: String) { ifCurrent { giveBack(current, answer, message) } }
            })
        call = mine
        refresh()
        pinQuestion()
        // From here the down key reads on, and down at the end returns to the composer.
        transcript.requestFocus()
    }

    /** No answer came: return the question to the input box so it can be sent again. */
    private fun giveBack(from: Chat, answer: TextView, message: String) {
        call = null
        val asked = from.turns.removeAt(from.turns.lastIndex)
        messages.removeView(answer)
        messages.removeView(question)
        question = null
        input.setText(asked.text)
        input.setSelection(input.text.length)
        status(message, warn = true)
        refresh()
        input.requestFocus()
    }

    private fun stopAnswer() {
        status("Stopping…")
        call?.cancel()
    }

    private fun listen() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.ask_hint))
        try {
            stopReading()
            @Suppress("DEPRECATION") startActivityForResult(intent, SPEECH)
        } catch (e: ActivityNotFoundException) {
            status("This device has no voice input. Use the keyboard instead.", warn = true)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != SPEECH || resultCode != RESULT_OK) return
        data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let {
            if (call == null) submit(it)
        }
    }

    // ---- Reading aloud ----

    private fun toggleReading() {
        if (reading) return stopReading()
        val answer = chat.turns.lastOrNull { !it.fromUser } ?: return
        reading = true
        read.setText(R.string.stop_reading)
        val engine = tts
        if (engine != null) return speak(engine, answer.text)
        tts = TextToSpeech(this) { result ->
            main.post {
                val ready = tts
                if (result == TextToSpeech.SUCCESS && ready != null) {
                    ready.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) = Unit
                        override fun onDone(id: String?) { if (id == LAST) main.post { stopReading() } }
                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String?) { main.post { stopReading() } }
                    })
                    if (reading) speak(ready, answer.text)
                } else {
                    tts?.shutdown()
                    tts = null
                    stopReading()
                    status("This device has no text-to-speech voice installed.", warn = true)
                }
            }
        }
    }

    private fun speak(engine: TextToSpeech, markdown: String) {
        // Rendering first removes the Markdown symbols. Engines limit the length of one utterance.
        val parts = markwon.toMarkdown(markdown).toString().split('\n').filter { it.isNotBlank() }
            .flatMap { it.chunked(TextToSpeech.getMaxSpeechInputLength() - 1) }
        parts.forEachIndexed { i, part ->
            engine.speak(part, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, if (i == parts.lastIndex) LAST else "part")
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun stopReading() {
        reading = false
        tts?.stop()
        read.setText(R.string.read_aloud)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // ---- Drawing ----

    private fun addQuestion(text: String) = TextView(this).also {
        it.text = text
        it.setTextColor(getColor(R.color.text))
        it.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSize)
        it.setBackgroundResource(R.drawable.question_bg)
        it.setPadding(dp(16), dp(10), dp(16), dp(10))
        messages.addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(8) })
    }

    private fun addAnswer() = TextView(this).also {
        it.setTextColor(getColor(R.color.text))
        it.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSize)
        it.setLineSpacing(0f, 1.25f)
        if (handheld) it.setOnLongClickListener { view ->
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Answer", (view as TextView).text.toString()))
            status("Answer copied.")
            true
        }
        it.setPadding(0, dp(12), 0, dp(16))
        messages.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun TextView.show(markdown: String, sources: List<String>) {
        val footer = if (sources.isEmpty()) "" else "\n\n###### Sources\n" +
            sources.take(6).joinToString("\n") { "- " + it.replace(Regex("([\\\\`*_\\[\\]<>#|])"), "\\\\$1") }
        markwon.setMarkdown(this, markdown + footer)
    }

    /** Keeps the newest question at the top, so the start of a long answer doesn't run off the screen. */
    private fun pinQuestion() {
        transcript.post { if (!transcript.userScrolled) question?.let { transcript.scrollTo(0, it.top) } }
    }

    private fun status(text: String, warn: Boolean = false) {
        status.text = text
        status.setTextColor(getColor(if (warn) R.color.warn else R.color.muted))
    }

    /** The sizes are chosen for a sofa, so a phone in the hand needs less. */
    private val textSize get() = app.prefs.textSize.sp * if (handheld) 0.82f else 1f

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val SPEECH = 1
        const val LAST = "last"
    }
}
