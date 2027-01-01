package dev.couchside.tv

import android.app.Application

class CouchsideApp : Application() {
    lateinit var prefs: Prefs
    lateinit var vault: KeyVault
    lateinit var chats: ChatStore
    /** Set when this build uses a Couchside server instead of each person's own API key. */
    var hosted: HostedService? = BuildConfig.SERVER_URL.ifEmpty { null }?.let(::HostedService)
    private val direct by lazy { ClaudeService() }
    val claude: Answerer get() = hosted ?: direct

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        vault = KeystoreVault(this)
        chats = ChatStore(filesDir.resolve("chats"))
    }
}

val android.app.Activity.app get() = application as CouchsideApp
