package town.aly.kirakira

import android.content.*
import android.security.keystore.*
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.util.Base64
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec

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
        Companion::keystoreEncrypt,
        Companion::keystoreDecrypt,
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
            val iv =
                try {
                    Base64.getDecoder().decode(ivEncoded)
                } catch (e: IllegalArgumentException) {
                    throw KeystoreException(e)
                }
            val encoded =
                try {
                    Base64.getDecoder().decode(keyEncoded)
                } catch (e: IllegalArgumentException) {
                    throw KeystoreException(e)
                }
            val key =
                try {
                    decryptor(iv, encoded)
                } catch (e: KeystoreException) {
                    throw e
                } catch (e: Exception) {
                    throw KeystoreException(e)
                }
            Credentials(user, key)
        }

    fun apiKey(): String =
        snapshot()?.apiKey ?: throw KeystoreException(IllegalStateException("Account not signed in"))

    fun clear() {
        synchronized(lock) { prefs.edit().clear().apply() }
    }

    companion object {
        private const val ALIAS = "kirakira.retroachievements.v1"

        private fun keystoreKey(create: Boolean): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore")
            store.load(null)
            if (store.containsAlias(ALIAS)) {
                (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            }
            if (!create) {
                throw KeystoreException(IllegalStateException("Account keystore key missing"))
            }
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

        private fun keystoreEncrypt(value: String): Pair<ByteArray, ByteArray> {
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, keystoreKey(create = true))
                val encoded = cipher.doFinal(value.toByteArray(StandardCharsets.UTF_8))
                return cipher.iv to encoded
            } catch (e: KeystoreException) {
                throw e
            } catch (e: GeneralSecurityException) {
                throw KeystoreException(e)
            } catch (e: ProviderException) {
                throw KeystoreException(e)
            } catch (e: IOException) {
                throw KeystoreException(e)
            }
        }

        private fun keystoreDecrypt(iv: ByteArray, encoded: ByteArray): String {
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    keystoreKey(create = false),
                    GCMParameterSpec(128, iv),
                )
                return String(cipher.doFinal(encoded), StandardCharsets.UTF_8)
            } catch (e: KeystoreException) {
                throw e
            } catch (e: GeneralSecurityException) {
                throw KeystoreException(e)
            } catch (e: IllegalArgumentException) {
                throw KeystoreException(e)
            } catch (e: ProviderException) {
                throw KeystoreException(e)
            } catch (e: IOException) {
                throw KeystoreException(e)
            }
        }
    }
}
