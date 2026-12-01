package com.jarvis.auto.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.jarvis.auto.data.AiProvider
import kotlinx.coroutines.flow.first
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.secretDataStore by preferencesDataStore(name = "jarvis_secret")

class ApiKeyStore(private val context: Context) {
    suspend fun save(apiKey: String) = save(AiProvider.GEMINI.id, apiKey)

    suspend fun save(providerId: String, apiKey: String) {
        require(apiKey.isNotBlank()) { "API key cannot be empty." }
        val provider = requireProvider(providerId)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, getOrCreateKey(provider))
        }
        val ciphertext = cipher.doFinal(apiKey.toByteArray(Charsets.UTF_8))
        val encoded = listOf(cipher.iv, ciphertext).joinToString(".") { Base64.encodeToString(it, Base64.NO_WRAP) }
        context.secretDataStore.edit { it[encryptedKey(provider)] = encoded }
    }

    suspend fun read(): String? = read(AiProvider.GEMINI.id)

    suspend fun read(providerId: String): String? {
        val provider = requireProvider(providerId)
        val encoded = context.secretDataStore.data.first()[encryptedKey(provider)] ?: return null
        val parts = encoded.split('.')
        require(parts.size == 2) { "Stored API key data is invalid. Please enter the key again." }
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(provider), GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
    }

    suspend fun clear() = clear(AiProvider.GEMINI.id)

    suspend fun clear(providerId: String) {
        context.secretDataStore.edit { it.remove(encryptedKey(requireProvider(providerId))) }
    }

    private fun getOrCreateKey(provider: AiProvider): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = keyAlias(provider)
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            generateKey()
        }
    }

    private fun requireProvider(providerId: String): AiProvider =
        AiProvider.fromId(providerId) ?: throw IllegalArgumentException("Unknown AI provider.")

    private fun encryptedKey(provider: AiProvider) =
        stringPreferencesKey(if (provider == AiProvider.GEMINI) LEGACY_ENCRYPTED_KEY else "api_key_ciphertext_${provider.id}")

    private fun keyAlias(provider: AiProvider) =
        if (provider == AiProvider.GEMINI) LEGACY_KEY_ALIAS else "jarvis_${provider.id}_api_key"

    private companion object {
        const val LEGACY_KEY_ALIAS = "jarvis_gemini_api_key"
        const val LEGACY_ENCRYPTED_KEY = "api_key_ciphertext"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
