package dev.couchside.tv

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Holds the user's API key or, with a Couchside server, their sign-in. */
interface KeyVault {
    fun read(): String?
    fun write(key: String?)
}

/** Encrypts it with an AES key that stays inside the Android Keystore. */
class KeystoreVault(context: Context) : KeyVault {
    private val sp = context.getSharedPreferences("vault", Context.MODE_PRIVATE)

    // Keystore calls are slow on some TVs, and the screens ask often.
    private var loaded = false
    private var value: String? = null

    override fun read(): String? {
        if (!loaded) {
            value = decrypt()
            loaded = true
        }
        return value
    }

    private fun decrypt(): String? {
        val stored = sp.getString("key", null) ?: return null
        return try {
            val raw = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, raw, 0, IV))
            String(cipher.doFinal(raw, IV, raw.size - IV))
        } catch (e: Exception) {
            null // Keystore was reset: the user has to connect the key again.
        }
    }

    override fun write(key: String?) {
        if (key == null) {
            sp.edit().remove("key").apply()
            value = null
            loaded = true
            return
        }
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, secret())
        val raw = cipher.iv + cipher.doFinal(key.toByteArray())
        sp.edit().putString("key", Base64.encodeToString(raw, Base64.NO_WRAP)).apply()
        value = key
        loaded = true
    }

    private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }

    private companion object {
        const val ALIAS = "couchside-api-key"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV = 12
    }
}
