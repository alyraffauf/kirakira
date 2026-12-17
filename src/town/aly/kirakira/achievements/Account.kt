package town.aly.kirakira

import android.content.*
import java.io.IOException
import java.util.Base64

class Account
internal constructor(
    private val prefs: SharedPreferences,
    private val encryptor: (String) -> Pair<ByteArray, ByteArray>,
    private val decryptor: (ByteArray, ByteArray) -> String,
) {
    data class Credentials(val username: String, val apiKey: String)

    class KeystoreException(cause: Throwable) : IOException("Account key unavailable", cause)

    private val lock = Any()

    constructor(
        context: Context
    ) : this(
        context.getSharedPreferences("account", Context.MODE_PRIVATE),
        cipher::encrypt,
        cipher::decrypt,
    )

    fun username(): String = synchronized(lock) { prefs.getString("name", "").orEmpty() }

    fun prepareSave(username: String, value: String): SharedPreferences.Editor =
        synchronized(lock) {
            if (username.isEmpty() || value.isEmpty()) throw IllegalArgumentException()
            val (iv, encoded) = encryptor(value)
            prefs
                .edit()
                .putString("name", username)
                .putString("iv", Base64.getEncoder().encodeToString(iv))
                .putString("key", Base64.getEncoder().encodeToString(encoded))
        }

    fun applySave(editor: SharedPreferences.Editor) {
        synchronized(lock) { editor.apply() }
    }

    fun snapshot(): Credentials? =
        synchronized(lock) {
            val user = prefs.getString("name", "").orEmpty()
            if (user.isEmpty()) return null
            val ivEncoded = prefs.getString("iv", "").orEmpty()
            val keyEncoded = prefs.getString("key", "").orEmpty()
            if (ivEncoded.isEmpty() || keyEncoded.isEmpty()) {
                throw KeystoreException(IllegalStateException("Missing encrypted account key"))
            }
            Credentials(user, cipher.decode(ivEncoded, keyEncoded, decryptor))
        }

    fun apiKey(): String =
        snapshot()?.apiKey ?: throw KeystoreException(IllegalStateException("Account not signed in"))

    fun clear() {
        synchronized(lock) { prefs.edit().clear().apply() }
    }

    companion object Keys {
        private const val ALIAS = "kirakira.retroachievements.v1"

        private val cipher = CredentialCipher(ALIAS, ::KeystoreException)
    }
}
