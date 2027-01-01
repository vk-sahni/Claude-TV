package dev.couchside.tv

import android.app.Application

class CouchsideApp : Application() {
    lateinit var prefs: Prefs
    lateinit var vault: KeyVault
    lateinit var chats: ChatStore
    val claude = ClaudeService()

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        vault = KeystoreVault(this)
        chats = ChatStore(filesDir.resolve("chats"))
    }
}

val android.app.Activity.app get() = application as CouchsideApp
