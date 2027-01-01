package dev.couchside.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Drives the real screens at 1080p TV size and saves pictures of them to build/screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi-notouch-keyshidden-nokeys-dpad")
class ScreensTest {
    private class MemoryVault(var key: String?) : KeyVault {
        override fun read() = key
        override fun write(key: String?) { this.key = key }
    }

    private val app get() = RuntimeEnvironment.getApplication() as CouchsideApp

    @Before fun setUp() {
        app.vault = MemoryVault("sk-ant-test")
        app.chats.clear()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false) // a remote, not a finger
    }

    private val long = "**Arrival** fits best: thoughtful, tense and under two hours.\n\n1. **Arrival** for a slow-burning mystery\n2. **Paddington 2** if children are watching\n3. **Knives Out** for a laugh\n\n" +
        (1..14).joinToString("\n\n") { "Paragraph $it gives some more detail so that this answer runs past the bottom of the screen and has to be scrolled." }

    private fun seed() = Chat(updated = 5, turns = mutableListOf(Turn(true, "What should we watch tonight?"), Turn(false, long, listOf("Film guide (example.com)")))).also(app.chats::save)

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))

    private val Activity.focused get() = window.decorView.findFocus()

    private fun Activity.draw(): Bitmap {
        idle()
        val root = window.decorView
        return Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
    }

    private fun shoot(a: Activity, name: String) {
        val bmp = a.draw()
        val dir = File("build/screens").apply { mkdirs() }
        dir.resolve("$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun Activity.press(code: Int) {
        // When no view uses an arrow key, Android moves the focus. That happens above the view tree, so do it here.
        if (!window.decorView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))) {
            val direction = when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
                KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
                else -> View.FOCUS_LEFT
            }
            focused?.focusSearch(direction)?.requestFocus(direction)
        }
        window.decorView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        repeat(2) { draw() } // smooth scrolling only advances while frames are drawn
    }

    private fun <T : Activity> launch(c: Class<T>): T = Robolectric.buildActivity(c).setup().visible().get().also { idle() }

    @Test fun setupIsOfferedWithoutKey() {
        app.vault = MemoryVault(null)
        val a = launch(MainActivity::class.java)
        assertEquals("Connect API key", (a.focused as TextView).text.toString())
        shoot(a, "1-no-key")
        shoot(launch(SettingsActivity::class.java), "2-connect")
    }

    @Test fun emptyAndSettings() {
        seed()
        shoot(launch(MainActivity::class.java), "3-home")
        val settings = launch(SettingsActivity::class.java)
        assertTrue((settings.focused as TextView).text.startsWith("Model"))
        shoot(settings, "4-settings")
    }

    @Test fun remoteScrollsThenReachesComposer() {
        seed()
        val a = launch(MainActivity::class.java)
        a.findViewById<LinearLayout>(R.id.chats).getChildAt(0).performClick()
        idle()
        val t = a.findViewById<TranscriptView>(R.id.transcript)
        assertTrue(t.isFocused)
        shoot(a, "5-chat")
        val top = t.scrollY
        a.press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue("did not scroll", t.scrollY > top)
        var presses = 0
        while (t.isFocused && presses++ < 60) a.press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue("stuck in transcript", presses < 60)
        assertEquals(R.id.input, a.focused.id)
        shoot(a, "6-chat-end")
        a.press(KeyEvent.KEYCODE_DPAD_UP)
        assertTrue(t.isFocused)
        a.press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertTrue("left should reach the rail", !t.isFocused)
    }

    @Test fun failedQuestionReturnsToInput() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"Sign in again in Settings."}"""))
        app.hosted = HostedService(server.url("/").toString().trimEnd('/'))
        val a = launch(MainActivity::class.java)
        val input = a.findViewById<EditText>(R.id.input)
        input.setText("Hello?")
        a.findViewById<View>(R.id.send).performClick()
        val status = a.findViewById<TextView>(R.id.status)
        val until = System.currentTimeMillis() + 20_000
        while (!status.text.contains("Sign in again") && System.currentTimeMillis() < until) { Thread.sleep(50); idle() }
        assertTrue(status.text.toString(), status.text.contains("Sign in again"))
        assertEquals("Hello?", input.text.toString())
        shoot(a, "7-error")
        server.shutdown()
    }

    /** Waits for background threads as well as the main one. */
    private fun waitFor(what: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (!what() && System.currentTimeMillis() < until) { Thread.sleep(50); idle() }
        assertTrue(what())
    }

    @Test fun signsInToServer() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("""{"secret":"s","code":"BCDF2345","url":"https://couchside.example.com/link?code=BCDF2345"}"""))
        server.enqueue(MockResponse().setBody("""{"status":"waiting"}"""))
        server.enqueue(MockResponse().setBody("""{"status":"ok","token":"tok"}"""))
        server.enqueue(MockResponse().setBody("""{"email":"ana@example.com","plan":"free","limit":10,"used":2,"left":8}"""))
        app.vault = MemoryVault(null)
        app.hosted = HostedService(server.url("/").toString().trimEnd('/'))
        val home = launch(MainActivity::class.java)
        assertEquals("Sign in", (home.focused as TextView).text.toString())
        shoot(home, "8-signed-out")
        val settings = launch(SettingsActivity::class.java)
        val body = settings.findViewById<TextView>(R.id.pair_body)
        waitFor { body.text.contains("BCDF-2345") }
        shoot(settings, "9-sign-in")
        waitFor { body.text.contains("8 of 10 free questions left") }
        assertEquals("tok", app.vault.read())
        shoot(settings, "10-signed-in")
        server.shutdown()
    }

    private fun asPhone() {
        shadowOf(app.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN, true)
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
    }

    @Test @Config(qualifiers = "w360dp-h740dp-port-xxhdpi-finger") fun phoneSetup() {
        asPhone()
        app.vault = MemoryVault(null)
        shoot(launch(MainActivity::class.java), "p1-no-key")
        val settings = launch(SettingsActivity::class.java)
        assertEquals(View.GONE, settings.findViewById<View>(R.id.qr).visibility)
        shoot(settings, "p2-settings")
    }

    @Test @Config(qualifiers = "w360dp-h740dp-port-xxhdpi-finger") fun phoneChats() {
        asPhone()
        seed()
        val a = launch(MainActivity::class.java)
        shoot(a, "p3-home")
        val rail = a.findViewById<View>(R.id.rail)
        a.findViewById<View>(R.id.menu).performClick()
        assertEquals(View.VISIBLE, rail.visibility)
        shoot(a, "p4-chats")
        a.findViewById<LinearLayout>(R.id.chats).getChildAt(0).performClick()
        assertEquals(View.GONE, rail.visibility)
        shoot(a, "p5-chat")
        a.findViewById<LinearLayout>(R.id.messages).getChildAt(1).performLongClick()
        val copied = a.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text
        assertTrue(copied.startsWith("Arrival fits best"))
        // Android 15 lays the app out behind the bars, and the keyboard.
        val bars = android.view.WindowInsets.Builder().setInsets(android.view.WindowInsets.Type.statusBars(), android.graphics.Insets.of(0, 90, 0, 0))
            .setInsets(android.view.WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, 900)).build()
        val root = a.findViewById<View>(R.id.root)
        root.dispatchApplyWindowInsets(bars)
        assertEquals(90 to 900, root.paddingTop to root.paddingBottom)
    }

    @Test @Config(qualifiers = "w360dp-h740dp-port-xxhdpi-finger") fun phoneSignsInWithBrowser() {
        asPhone()
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("""{"secret":"s","code":"BCDF2345","url":"https://couchside.example.com/link?code=BCDF2345"}"""))
        server.enqueue(MockResponse().setBody("""{"status":"ok","token":"tok"}"""))
        server.enqueue(MockResponse().setBody("""{"email":"ana@example.com","plan":"free","limit":10,"used":2,"left":8}"""))
        app.vault = MemoryVault(null)
        app.hosted = HostedService(server.url("/").toString().trimEnd('/'))
        val control = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible()
        val settings = control.get()
        val options = settings.findViewById<LinearLayout>(R.id.options)
        (0 until options.childCount).map { options.getChildAt(it) as TextView }.first { it.text.toString() == "Sign in" }.performClick()
        val body = settings.findViewById<TextView>(R.id.pair_body)
        waitFor { body.text.contains("BCDF-2345") }
        assertEquals("https://couchside.example.com/link?code=BCDF2345", shadowOf(settings).nextStartedActivity.dataString)
        control.pause().stop() // the browser is in front
        waitFor { app.vault.read() == "tok" }
        control.restart().start().resume()
        waitFor { body.text.contains("8 of 10") || server.requestCount >= 3 }
        server.shutdown()
    }
}
