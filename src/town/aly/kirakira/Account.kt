package town.aly.kirakira

import android.content.*
import android.security.keystore.*
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec

class Account(context: Context) {
    private val prefs = context.getSharedPreferences("account", Context.MODE_PRIVATE)
    @Volatile private var cachedUsername: String? = null

    fun username(): String =
        cachedUsername ?: prefs.getString("name", "").orEmpty().also { cachedUsername = it }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore")
        store.load(null)
        if (store.containsAlias(ALIAS)) return store.getKey(ALIAS, null) as SecretKey
        val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                    ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return generator.generateKey()
    }

    fun save(username: String, value: String) {
        if (username.isEmpty() || value.isEmpty()) throw IllegalArgumentException()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encoded = cipher.doFinal(value.toByteArray())
        cachedUsername = username
        prefs
            .edit()
            .putString("name", username)
            .putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
            .putString("key", Base64.encodeToString(encoded, Base64.NO_WRAP))
            .apply()
    }

    fun apiKey(): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val iv = Base64.decode(prefs.getString("iv", ""), Base64.NO_WRAP)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        return String(
            cipher.doFinal(Base64.decode(prefs.getString("key", ""), Base64.NO_WRAP)),
            StandardCharsets.UTF_8,
        )
    }

    fun clear() {
        cachedUsername = ""
        prefs.edit().clear().apply()
    }

    companion object {
        private const val ALIAS = "kirakira.retroachievements.v1"
    }
}
