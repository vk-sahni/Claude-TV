package dev.couchside.tv

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlin.concurrent.thread

class SettingsActivity : Activity() {
    private var handheld = false
    private var pairing: PairingServer? = null
    private val rows = mutableListOf<() -> Unit>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keeps the QR code and a typed key out of screenshots and recordings.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        handheld = isHandheld
        setContentView(if (handheld) R.layout.activity_settings_phone else R.layout.activity_settings)
        if (handheld) padForSystemBars(findViewById(R.id.root))
        val prefs = app.prefs

        if (app.hosted == null) {
            row({ "Model: ${prefs.model.label} (${prefs.model.note})" }) { prefs.model = prefs.model.next() }
            row({ "Thinking: ${prefs.depth.label}" }) { prefs.depth = prefs.depth.next() }
            row({ "Web search: ${if (prefs.webSearch) "On" else "Off"}" }) { prefs.webSearch = !prefs.webSearch }
        }
        row({ "Text size: ${prefs.textSize.label}" }) { prefs.textSize = prefs.textSize.next() }
        val hosted = app.hosted
        if (hosted == null) {
            row({ if (app.vault.read() == null) if (handheld) "Add API key" else "Type API key with the remote" else "Remove API key" }) {
                if (app.vault.read() == null) typeKey() else confirm("Remove the API key from this device?", "Remove") { setKey(null) }
            }
        } else {
            row({ if (app.vault.read() == null) if (handheld) "Sign in" else "Get a new code" else "Sign out" }) {
                val token = app.vault.read()
                if (token == null) startSignIn(hosted) else confirm("Sign out of this device?", "Sign out") {
                    inBackground({ hosted.signOut(token) }) {}
                    setKey(null)
                }
            }
            row({ "Delete my account" }) {
                val token = app.vault.read() ?: return@row message("Sign in first.")
                confirm("Delete your account? Any time left on a plan is lost. Chats saved on this device stay until you delete them.", "Delete") {
                    inBackground({ hosted.deleteAccount(token) }) { result ->
                        result.onSuccess { setKey(null) }.onFailure { message(it.message.orEmpty()) }
                    }
                }
            }
        }
        row({ "Delete all chats" }) { confirm("Delete every saved chat?", "Delete") { app.chats.clear() } }
        row({ "Done" }) { finish() }
        window.decorView.post { findViewById<LinearLayout>(R.id.options).getChildAt(1).requestFocus() }
    }

    override fun onStart() {
        super.onStart()
        refresh()
    }

    override fun onStop() {
        super.onStop()
        stopPairing()
        // On a phone, signing in happens in the browser while this screen waits behind it.
        if (!handheld) cancelSignIn()
    }

    override fun onDestroy() {
        cancelSignIn()
        super.onDestroy()
    }

    private fun cancelSignIn() {
        signIn?.cancelled = true
        signIn = null
    }

    private inline fun <reified T : Enum<T>> T.next(): T = enumValues<T>().let { it[(ordinal + 1) % it.size] }

    private fun row(label: () -> String, action: () -> Unit) {
        val button = Button(this, null, 0, R.style.Btn_Row)
        button.setOnClickListener { action(); rows.forEach { it() } }
        rows += { button.text = label() }
        findViewById<LinearLayout>(R.id.options)
            .addView(button, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 6 })
    }

    private fun refresh() {
        rows.forEach { it() }
        val title = findViewById<TextView>(R.id.pair_title)
        val body = findViewById<TextView>(R.id.pair_body)
        val qr = findViewById<ImageView>(R.id.qr)
        qr.visibility = View.GONE
        app.hosted?.let { return showAccount(it, title, body) }
        if (app.vault.read() != null) {
            stopPairing()
            title.text = "API key connected"
            body.text = "It’s stored encrypted on this device and only sent to Anthropic. Questions are billed to your " +
                "Claude Console account; web searches cost extra."
            return
        }
        if (handheld) {
            title.text = "Connect your API key"
            body.text = "Create a key at https://platform.claude.com/settings/keys and copy it. Then tap “Add API key” above and paste it.\n\n" +
                "API use is billed there, separately from a claude.ai subscription."
            return
        }
        val address = PairingServer.localAddress()
        if (address == null) {
            title.text = "Connect this TV to your network"
            body.text = "Then reopen Settings to send the key from your phone, or type it with the remote."
            return
        }
        title.text = "Send your API key from your phone"
        val server = pairing ?: PairingServer { key -> runOnUiThread { if (!isDestroyed) setKey(key) } }
            .also { it.start(); pairing = it }
        qr.setImageBitmap(qrCode("http://$address:${server.port}/#${server.fragment}"))
        qr.visibility = View.VISIBLE
        body.text = "Scan with a phone on the same Wi-Fi. Create a key at platform.claude.com. " +
            "API use is billed there, separately from a claude.ai subscription."
    }

    // ---- Signing in to a Couchside server ----

    private class SignIn { @Volatile var cancelled = false }
    private var signIn: SignIn? = null

    private fun showAccount(hosted: HostedService, title: TextView, body: TextView) {
        val token = app.vault.read()
        if (token == null) {
            if (!handheld) return startSignIn(hosted)
            if (signIn == null) {
                title.text = "Signed out"
                body.text = "Tap “Sign in” above to continue in your browser."
            }
            return
        }
        cancelSignIn()
        title.text = "Signed in"
        body.text = "Checking your questions…"
        inBackground({ hosted.account(token) }) { result ->
            if (app.vault.read() != token) return@inBackground
            result.onSuccess {
                body.text = "${it.email}\n\n" + if (it.paid) "${it.left} of ${it.limit} questions left this month."
                else "${it.left} of ${it.limit} free questions left."
            }.onFailure {
                if (it is HostedService.SignedOut) setKey(null) else body.text = it.message
            }
        }
    }

    /** Shows a code for a phone to approve, then waits for that to happen. */
    private fun startSignIn(hosted: HostedService) {
        signIn?.cancelled = true
        val attempt = SignIn().also { signIn = it }
        val title = findViewById<TextView>(R.id.pair_title)
        val body = findViewById<TextView>(R.id.pair_body)
        val qr = findViewById<ImageView>(R.id.qr)
        qr.visibility = View.GONE
        title.text = if (handheld) "Sign in" else "Sign in with your phone"
        body.text = "Getting a code…"
        fun ifCurrent(block: () -> Unit) = runOnUiThread { if (!attempt.cancelled && !isDestroyed) block() }
        thread(name = "sign-in", isDaemon = true) {
            try {
                val device = hosted.startSignIn()
                val code = device.code.chunked(4).joinToString("-")
                if (handheld) ifCurrent {
                    body.text = "Sign in on the page that opens, then come back here. It should show this code:\n\n$code"
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(device.url))) }
                        .onFailure { body.text = "Open this page in a browser: ${device.url}" }
                } else ifCurrent {
                    qr.setImageBitmap(qrCode(device.url))
                    qr.visibility = View.VISIBLE
                    body.text = "Scan, then enter your email. Check that your phone shows this code:\n\n$code"
                }
                while (!attempt.cancelled) {
                    Thread.sleep(3_000)
                    if (attempt.cancelled) break
                    // A dropped connection shouldn't end the wait; the server says when the code has expired.
                    val token = try { hosted.claim(device) } catch (e: java.io.IOException) { continue }
                    if (token != null) {
                        ifCurrent { setKey(token) }
                        break
                    }
                }
            } catch (e: HostedService.CodeExpired) {
                ifCurrent { qr.visibility = View.GONE; body.text = "That code has expired. Choose “${if (handheld) "Sign in" else "Get a new code"}”." }
            } catch (e: Exception) {
                ifCurrent { qr.visibility = View.GONE; body.text = "${HostedService.describe(e)} Then choose “${if (handheld) "Sign in" else "Get a new code"}”." }
            }
        }
    }

    private fun <T> inBackground(work: () -> T, done: (Result<T>) -> Unit) {
        thread(isDaemon = true) {
            val result = runCatching(work).recoverCatching { throw if (it is HostedService.SignedOut) it else Exception(HostedService.describe(it)) }
            runOnUiThread { if (!isDestroyed) done(result) }
        }
    }

    private fun message(text: String) {
        AlertDialog.Builder(this).setMessage(text).setPositiveButton("OK", null).show()
    }

    private fun stopPairing() {
        pairing?.stop()
        pairing = null
    }

    private fun setKey(key: String?) {
        runCatching { app.vault.write(key) }.onFailure { message("This device couldn’t store your sign-in securely.") }
        refresh()
    }

    private fun typeKey() {
        val field = EditText(this).apply {
            hint = "sk-ant-..."
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }
        AlertDialog.Builder(this)
            .setTitle("API key")
            .setView(field)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val key = field.text.toString().trim()
                if (PairingServer.looksLikeKey(key)) setKey(key)
                else message("That doesn’t look like an API key. It should start with sk-ant-")
            }
            .show()
    }

    private fun confirm(question: String, yes: String, action: () -> Unit) {
        AlertDialog.Builder(this).setMessage(question).setNegativeButton("Cancel", null)
            .setPositiveButton(yes) { _, _ -> action() }.show()
    }

    private fun qrCode(text: String): Bitmap {
        // One pixel per module, then a native resize: much quicker on slow TVs than filling every pixel here.
        val bits = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 3))
        val pixels = IntArray(bits.width * bits.height) { if (bits[it % bits.width, it / bits.width]) 0xFF000000.toInt() else -1 }
        val small = Bitmap.createBitmap(pixels, bits.width, bits.height, Bitmap.Config.ARGB_8888)
        // A whole number of screen pixels per module keeps the code crisp for the camera.
        val scale = maxOf(1, (250 * resources.displayMetrics.density).toInt() / bits.width)
        return Bitmap.createScaledBitmap(small, bits.width * scale, bits.height * scale, false)
    }
}
