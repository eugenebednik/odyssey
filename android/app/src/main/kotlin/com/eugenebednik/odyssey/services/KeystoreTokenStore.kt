package com.eugenebednik.odyssey.services

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import com.eugenebednik.odyssey.core.AccountTokenStoring
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The sign-in token, encrypted with an AES key that lives in the Android keystore and never
 * leaves it. The ciphertext sits in app-private storage that backups skip, so like the iPhone's
 * this-device-only keychain entry it does not travel to another phone. Deleting the app's data
 * signs you out.
 */
class KeystoreTokenStore(context: Context) : AccountTokenStoring {
    private val prefs = context.getSharedPreferences("odyssey.account", Context.MODE_PRIVATE)

    override fun read(): String? {
        val stored = prefs.getString(TOKEN, null) ?: return null
        return try {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
            cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString().takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            // A key lost with a restore, or a tampered value: signed out is the safe answer.
            prefs.edit { remove(TOKEN) }
            null
        }
    }

    override fun write(token: String?) {
        if (token.isNullOrEmpty()) {
            prefs.edit { remove(TOKEN) }
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val sealed = cipher.iv + cipher.doFinal(token.encodeToByteArray())
        prefs.edit { putString(TOKEN, Base64.encodeToString(sealed, Base64.NO_WRAP)) }
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "odyssey.sign-in-token"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TOKEN = "sign-in-token"
    }
}
