package town.aly.kirakira

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Each account keeps its existing alias and stores the IV separately from the ciphertext. */
internal class CredentialCipher(private val alias: String, private val failure: (Throwable) -> IOException) {
    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore")
        store.load(null)
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        if (!create) throw IOException("Missing account key")
        val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return generator.generateKey()
    }

    fun encrypt(value: String): Pair<ByteArray, ByteArray> =
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
            cipher.iv to cipher.doFinal(value.toByteArray())
        } catch (e: Exception) {
            throw failure(e)
        }

    fun decrypt(iv: ByteArray, encoded: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, iv))
        return cipher.doFinal(encoded).decodeToString()
    }

    fun decode(iv: String, data: String, decryptor: (ByteArray, ByteArray) -> String): String =
        try {
            val decoder = Base64.getDecoder()
            decryptor(decoder.decode(iv), decoder.decode(data))
        } catch (e: Exception) {
            throw failure(e)
        }
}
