package com.sagarai.assistant

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Provider preferences and AES-GCM encrypted API keys.
 * The AES key is generated and retained by Android Keystore and is not exportable.
 */
class SecureKeyStore(context: Context) {
    private val preferences = context.getSharedPreferences("sagar_ai_secure_settings", Context.MODE_PRIVATE)

    fun getProvider(): String = preferences.getString("provider", "OpenAI") ?: "OpenAI"

    fun saveProvider(provider: String) {
        preferences.edit().putString("provider", provider).commit()
    }

    fun hasApiKey(provider: String): Boolean = !readApiKey(provider).isNullOrBlank()

    fun saveApiKey(provider: String, apiKey: String) {
        val normalizedKey = apiKey.trim()
        require(normalizedKey.isNotBlank()) { "API key cannot be empty" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val encrypted = cipher.doFinal(normalizedKey.toByteArray(Charsets.UTF_8))
        val packed = cipher.iv + encrypted
        val saved = preferences.edit()
            .putString(keyName(provider), Base64.encodeToString(packed, Base64.NO_WRAP))
            .commit()
        check(saved) { "Android could not persist the encrypted API key. Check device storage and retry." }
        check(readApiKey(provider) == normalizedKey) {
            preferences.edit().remove(keyName(provider)).commit()
            "API key was written but could not be verified after encryption. Please save it again."
        }
    }

    fun readApiKey(provider: String): String? {
        val encoded = preferences.getString(keyName(provider), null) ?: return null
        if (encoded.isBlank()) return null
        return try {
            val packed = Base64.decode(encoded, Base64.NO_WRAP)
            require(packed.size > IV_LENGTH)
            val iv = packed.copyOfRange(0, IV_LENGTH)
            val encrypted = packed.copyOfRange(IV_LENGTH, packed.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(TAG_LENGTH_BITS, iv))
            String(cipher.doFinal(encrypted), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun clearApiKey(provider: String) {
        preferences.edit().remove(keyName(provider)).commit()
    }

    private fun keyName(provider: String): String =
        if (provider.equals("Gemini", ignoreCase = true)) "encrypted_api_key_gemini"
        else "encrypted_api_key_openai"

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "sagar_ai_api_key_aes"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH = 12
        const val TAG_LENGTH_BITS = 128
    }
}
