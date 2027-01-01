package dev.couchside.tv

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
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

class SettingsActivity : Activity() {
    private var pairing: PairingServer? = null
    private val rows = mutableListOf<() -> Unit>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keeps the QR code and a typed key out of screenshots and recordings.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_settings)
        val prefs = app.prefs

        row({ "Model: ${prefs.model.label} (${prefs.model.note})" }) { prefs.model = prefs.model.next() }
        row({ "Thinking: ${prefs.depth.label}" }) { prefs.depth = prefs.depth.next() }
        row({ "Web search: ${if (prefs.webSearch) "On" else "Off"}" }) { prefs.webSearch = !prefs.webSearch }
        row({ "Text size: ${prefs.textSize.label}" }) { prefs.textSize = prefs.textSize.next() }
        row({ if (app.vault.read() == null) "Type API key with the remote" else "Remove API key" }) {
            if (app.vault.read() == null) typeKey() else confirm("Remove the API key from this TV?", "Remove") { setKey(null) }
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
        if (app.vault.read() != null) {
            stopPairing()
            title.text = "API key connected"
            body.text = "It’s stored encrypted on this TV and only sent to Anthropic. Questions are billed to your " +
                "Claude Console account; web searches cost extra."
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

    private fun stopPairing() {
        pairing?.stop()
        pairing = null
    }

    private fun setKey(key: String?) {
        runCatching { app.vault.write(key) }.onFailure {
            AlertDialog.Builder(this).setMessage("This TV couldn’t store the key securely.").setPositiveButton("OK", null).show()
        }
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
                else AlertDialog.Builder(this).setMessage("That doesn’t look like an API key. It should start with sk-ant-")
                    .setPositiveButton("OK", null).show()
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
