package town.aly.kirakira

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore-encrypted credential store for on-device artwork & metadata scrapers.
 * Stored in its own private SharedPreferences file ("scraper_account"), separate from
 * launcher preferences and excluded from JSON backup export/import.
 */
class ScraperAccount
internal constructor(
    private val prefs: SharedPreferences,
    private val encryptor: (String) -> Pair<ByteArray, ByteArray>,
    private val decryptor: (ByteArray, ByteArray) -> String,
) {
    data class ScreenScraperCredentials(
        val username: String,
        val password: String,
        val devId: String = "",
        val devPassword: String = "",
    )

    class KeystoreException(cause: Throwable) : IOException("Scraper key unavailable", cause)

    private val lock = Any()

    constructor(
        context: Context
    ) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        Keys::keystoreEncrypt,
        Keys::keystoreDecrypt,
    )

    fun hasSteamGridDb(): Boolean =
        synchronized(lock) {
            prefs.getString(KEY_SGDB_IV, "").orEmpty().isNotEmpty() &&
                prefs.getString(KEY_SGDB_KEY, "").orEmpty().isNotEmpty()
        }

    fun prepareSaveSteamGridDb(apiKey: String): SharedPreferences.Editor =
        synchronized(lock) {
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty()) throw IllegalArgumentException("Empty SteamGridDB API key")
            val (iv, encoded) = encryptor(trimmed)
            prefs
                .edit()
                .putString(KEY_SGDB_IV, Base64.getEncoder().encodeToString(iv))
                .putString(KEY_SGDB_KEY, Base64.getEncoder().encodeToString(encoded))
        }

    fun steamGridDbKey(): String? =
        synchronized(lock) {
            val ivEncoded = prefs.getString(KEY_SGDB_IV, "").orEmpty()
            val keyEncoded = prefs.getString(KEY_SGDB_KEY, "").orEmpty()
            if (ivEncoded.isEmpty() && keyEncoded.isEmpty()) return null
            if (ivEncoded.isEmpty() || keyEncoded.isEmpty()) {
                throw KeystoreException(IllegalStateException("Missing encrypted SteamGridDB key"))
            }
            decryptField(ivEncoded, keyEncoded)
        }

    fun clearSteamGridDb() {
        synchronized(lock) {
            prefs.edit().remove(KEY_SGDB_IV).remove(KEY_SGDB_KEY).apply()
        }
    }

    fun hasScreenScraper(): Boolean =
        synchronized(lock) {
            prefs.getString(KEY_SS_USER, "").orEmpty().isNotEmpty() &&
                prefs.getString(KEY_SS_PASS_IV, "").orEmpty().isNotEmpty() &&
                prefs.getString(KEY_SS_PASS, "").orEmpty().isNotEmpty() &&
                prefs.getString(KEY_SS_DEVID, "").orEmpty().isNotEmpty() &&
                prefs.getString(KEY_SS_DEVPASS_IV, "").orEmpty().isNotEmpty() &&
                prefs.getString(KEY_SS_DEVPASS, "").orEmpty().isNotEmpty()
        }

    fun screenScraperUsername(): String =
        synchronized(lock) { prefs.getString(KEY_SS_USER, "").orEmpty() }

    fun screenScraperDevId(): String =
        synchronized(lock) { prefs.getString(KEY_SS_DEVID, "").orEmpty() }

    fun prepareSaveScreenScraper(
        username: String,
        password: String,
        devId: String = "",
        devPassword: String = "",
    ): SharedPreferences.Editor =
        synchronized(lock) {
            val user = username.trim()
            val pass = password.trim()
            val dev = devId.trim()
            val devPass = devPassword.trim()
            if (user.isEmpty() || pass.isEmpty()) {
                throw IllegalArgumentException("ScreenScraper username and password are required")
            }
            if (dev.isEmpty() || devPass.isEmpty()) {
                throw IllegalArgumentException("ScreenScraper developer ID and password are required")
            }
            val (passIv, passEnc) = encryptor(pass)
            val (devIv, devEnc) = encryptor(devPass)
            prefs
                .edit()
                .putString(KEY_SS_USER, user)
                .putString(KEY_SS_PASS_IV, Base64.getEncoder().encodeToString(passIv))
                .putString(KEY_SS_PASS, Base64.getEncoder().encodeToString(passEnc))
                .putString(KEY_SS_DEVID, dev)
                .putString(KEY_SS_DEVPASS_IV, Base64.getEncoder().encodeToString(devIv))
                .putString(KEY_SS_DEVPASS, Base64.getEncoder().encodeToString(devEnc))
        }

    fun screenScraper(): ScreenScraperCredentials? =
        synchronized(lock) {
            val user = prefs.getString(KEY_SS_USER, "").orEmpty()
            if (user.isEmpty()) return null
            val passIv = prefs.getString(KEY_SS_PASS_IV, "").orEmpty()
            val passEnc = prefs.getString(KEY_SS_PASS, "").orEmpty()
            if (passIv.isEmpty() || passEnc.isEmpty()) {
                throw KeystoreException(IllegalStateException("Missing encrypted ScreenScraper password"))
            }
            val pass = decryptField(passIv, passEnc)
            val devId = prefs.getString(KEY_SS_DEVID, "").orEmpty()
            if (devId.isEmpty()) return null
            val devIv = prefs.getString(KEY_SS_DEVPASS_IV, "").orEmpty()
            val devEnc = prefs.getString(KEY_SS_DEVPASS, "").orEmpty()
            if (devIv.isEmpty() || devEnc.isEmpty()) {
                throw KeystoreException(
                    IllegalStateException("Missing encrypted ScreenScraper dev password")
                )
            }
            val devPass = decryptField(devIv, devEnc)
            ScreenScraperCredentials(user, pass, devId, devPass)
        }

    fun clearScreenScraper() {
        synchronized(lock) {
            prefs
                .edit()
                .remove(KEY_SS_USER)
                .remove(KEY_SS_PASS_IV)
                .remove(KEY_SS_PASS)
                .remove(KEY_SS_DEVID)
                .remove(KEY_SS_DEVPASS_IV)
                .remove(KEY_SS_DEVPASS)
                .apply()
        }
    }

    fun applySave(editor: SharedPreferences.Editor) {
        synchronized(lock) { editor.apply() }
    }

    fun hasAnyProvider(): Boolean = hasSteamGridDb() || hasScreenScraper()

    private fun decryptField(ivEncoded: String, dataEncoded: String): String {
        val iv =
            try {
                Base64.getDecoder().decode(ivEncoded)
            } catch (e: IllegalArgumentException) {
                throw KeystoreException(e)
            }
        val encoded =
            try {
                Base64.getDecoder().decode(dataEncoded)
            } catch (e: IllegalArgumentException) {
                throw KeystoreException(e)
            }
        return try {
            decryptor(iv, encoded)
        } catch (e: KeystoreException) {
            throw e
        } catch (e: Exception) {
            throw KeystoreException(e)
        }
    }

    internal data class LoadedCredentials(
        val sgdbKey: String?,
        val ssCreds: ScreenScraperCredentials?,
        val warning: String?,
    )

    internal fun loadCredentials(): LoadedCredentials {
        var sgdbKey: String? = null
        var ssCreds: ScreenScraperCredentials? = null
        val warnings = ArrayList<String>(2)
        try {
            sgdbKey = steamGridDbKey()
        } catch (_: KeystoreException) {
            warnings.add("SteamGridDB sign-in expired. Please reconnect.")
        }
        try {
            ssCreds = screenScraper()
        } catch (_: KeystoreException) {
            warnings.add("ScreenScraper sign-in expired. Please reconnect.")
        }
        val warning =
            when (warnings.size) {
                2 -> "Scraper credentials expired. Please reconnect."
                1 -> warnings[0]
                else -> null
            }
        return LoadedCredentials(sgdbKey = sgdbKey, ssCreds = ssCreds, warning = warning)
    }

    companion object Keys {
        private const val PREFS_NAME = "scraper_account"
        private const val ALIAS = "kirakira.scraper.v1"

        internal const val KEY_SGDB_IV = "sgdb_iv"
        internal const val KEY_SGDB_KEY = "sgdb_key"
        internal const val KEY_SS_USER = "ss_user"
        internal const val KEY_SS_PASS_IV = "ss_pass_iv"
        internal const val KEY_SS_PASS = "ss_pass"
        internal const val KEY_SS_DEVID = "ss_devid"
        internal const val KEY_SS_DEVPASS_IV = "ss_devpass_iv"
        internal const val KEY_SS_DEVPASS = "ss_devpass"

        private fun keystoreKey(create: Boolean): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore")
            store.load(null)
            if (store.containsAlias(ALIAS)) {
                (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            }
            if (!create) {
                throw KeystoreException(IllegalStateException("Scraper keystore key missing"))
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
