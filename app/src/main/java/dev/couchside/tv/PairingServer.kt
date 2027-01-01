package dev.couchside.tv

import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import kotlin.concurrent.thread
import kotlin.experimental.xor

/**
 * Lets a phone on the same Wi-Fi hand the API key to the TV.
 *
 * The page is served over plain HTTP, so the key itself is never sent readable: the QR code carries a
 * random one-time pad in the URL fragment, which browsers do not transmit. The phone XORs the key with
 * the pad; only this TV, which made the pad, can undo it. A sender without the pad produces garbage,
 * which fails the format check. This protects against someone listening on the network, not against
 * someone able to rewrite the page in transit.
 */
class PairingServer(private val onKey: (String) -> Unit) {
    private val pad = ByteArray(MAX_KEY).also { SecureRandom().nextBytes(it) }
    private val server = ServerSocket(0)
    @Volatile private var done = false

    val fragment: String = Base64.getUrlEncoder().withoutPadding().encodeToString(pad)
    val port get() = server.localPort

    fun start() {
        thread(name = "pairing", isDaemon = true) {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (e: java.io.IOException) { break }
                thread(isDaemon = true) { runCatching { socket.use(::serve) } }
            }
        }
    }

    fun stop() = runCatching { server.close() }.let { }

    private fun serve(socket: Socket) {
        socket.soTimeout = 5_000
        val input = socket.getInputStream().buffered()
        val request = readLine(input).split(' ')
        var length = 0
        for (i in 0 until 100) {
            val line = readLine(input)
            if (line.isEmpty()) break
            if (line.startsWith("content-length:", ignoreCase = true)) length = line.substringAfter(':').trim().toIntOrNull() ?: 0
        }
        val (status, type, body) = when {
            request.size < 2 -> Triple("400 Bad Request", "text/plain", "")
            request[0] == "GET" && request[1] == "/" -> Triple("200 OK", "text/html; charset=utf-8", PAGE)
            request[0] == "POST" && request[1] == "/key" && length in 1..MAX_KEY * 2 -> {
                val bytes = ByteArray(length)
                var read = 0
                while (read < length) { val n = input.read(bytes, read, length - read); if (n < 0) break; read += n }
                if (accept(String(bytes, 0, read))) Triple("200 OK", "text/plain", "ok")
                else Triple("400 Bad Request", "text/plain", "bad key")
            }
            else -> Triple("404 Not Found", "text/plain", "")
        }
        val payload = body.toByteArray()
        socket.getOutputStream().run {
            write(
                ("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${payload.size}\r\n" +
                    "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n").toByteArray()
            )
            write(payload)
            flush()
        }
    }

    @Synchronized
    private fun accept(encoded: String): Boolean {
        if (done) return false
        val bytes = runCatching { Base64.getDecoder().decode(encoded.trim()) }.getOrNull() ?: return false
        if (bytes.size > pad.size) return false
        val key = String(ByteArray(bytes.size) { bytes[it] xor pad[it] }, Charsets.ISO_8859_1)
        if (!looksLikeKey(key)) return false
        done = true // the pad is used up
        onKey(key)
        return true
    }

    private fun readLine(input: InputStream): String {
        val line = StringBuilder()
        while (line.length < 4096) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) line.append(c.toChar())
        }
        return line.toString()
    }

    companion object {
        const val MAX_KEY = 200

        fun looksLikeKey(key: String) = Regex("sk-ant-[A-Za-z0-9_-]{20,}").matches(key)

        /** This TV's address on the home network, or null when it is offline. */
        fun localAddress(): String? = NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.asSequence() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            ?.hostAddress

        val PAGE = """
<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Connect your TV</title>
<style>
body{margin:0;background:#10171a;color:#eaf1ee;font:17px/1.5 system-ui,sans-serif}
main{max-width:28rem;margin:0 auto;padding:2.5rem 1.25rem}
h1{font-size:1.6rem;font-weight:500;margin:0 0 .5rem}
p{color:#9aadab}label{display:block;margin:1.5rem 0 .4rem}
input{width:100%;box-sizing:border-box;padding:.9rem;font-size:1rem;border-radius:.6rem;border:1px solid #9aadab;background:#1d282c;color:inherit}
button{width:100%;margin-top:1rem;padding:.9rem;font-size:1.05rem;font-weight:600;border:0;border-radius:.6rem;background:#8fe3c0;color:#0b1b15}
#m{min-height:1.5rem;color:#ffc98a}a{color:#8fe3c0}
</style>
<main><h1>Connect your TV</h1>
<p>Paste an API key from <a href="https://platform.claude.com/settings/keys" rel="noreferrer">your Claude Console account</a>. API use is billed there, separately from a claude.ai subscription.</p>
<form id="f"><label for="k">API key</label>
<input id="k" type="password" autocomplete="off" autocapitalize="none" spellcheck="false" placeholder="sk-ant-...">
<button>Send to TV</button></form><p id="m" role="status"></p></main>
<script>
const m=document.getElementById('m'),f=document.getElementById('f');
const pad=location.hash.slice(1);
if(!pad)m.textContent='Open this page by scanning the QR code on the TV.';
f.onsubmit=async e=>{e.preventDefault();
const k=document.getElementById('k').value.trim();
if(!/^sk-ant-[A-Za-z0-9_-]{20,}$/.test(k)||k.length>$MAX_KEY){m.textContent='That doesn\'t look like an API key. It should start with sk-ant-';return}
if(!pad){m.textContent='Scan the QR code on the TV again.';return}
const p=atob(pad.replace(/-/g,'+').replace(/_/g,'/'));
let o='';for(let i=0;i<k.length;i++)o+=String.fromCharCode(k.charCodeAt(i)^p.charCodeAt(i));
try{const r=await fetch('/key',{method:'POST',body:btoa(o)});
if(r.ok){f.remove();m.textContent='Done. Look at your TV.'}
else m.textContent='The TV didn\'t accept it. Scan the QR code again.'}
catch(x){m.textContent='Can\'t reach the TV. Use the same Wi-Fi and keep Settings open.'}};
</script></html>
""".trim()
    }
}
