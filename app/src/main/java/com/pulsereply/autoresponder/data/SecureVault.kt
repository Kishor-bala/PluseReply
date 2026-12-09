package com.pulsereply.autoresponder.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class GmailCredentials(
    val email: String,
    val appPassword: String
)

/**
 * Encrypts sensitive local credentials (e.g. Gmail App Password) using AndroidKeyStore AES-GCM.
 * Credentials stay strictly on-device and are never stored in plain JSON or source code.
 */
object SecureVault {

    private const val PREFS_NAME = "pulsereply_secure_vault"
    private const val KEY_EMAIL = "gmail_email"
    private const val KEY_PASS_ENC = "gmail_pass_enc"
    private const val KEY_GEMINI_ENC = "gemini_api_key_enc"
    private const val KEY_ALIAS = "PulseReplyVaultKey"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    fun saveGmailCredentials(context: Context, email: String, rawAppPassword: String) {
        val cleanEmail = email.trim()
        val cleanPass = rawAppPassword.replace("\\s+".toRegex(), "")
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (cleanEmail.isEmpty() || cleanPass.isEmpty()) {
            clearGmailCredentials(context)
            return
        }
        val encrypted = encrypt(cleanPass)
        prefs.edit()
            .putString(KEY_EMAIL, cleanEmail)
            .putString(KEY_PASS_ENC, encrypted)
            .apply()
    }

    fun getGmailCredentials(context: Context): GmailCredentials? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val email = prefs.getString(KEY_EMAIL, null)?.trim().orEmpty()
        val enc = prefs.getString(KEY_PASS_ENC, null).orEmpty()
        if (email.isEmpty() || enc.isEmpty()) return null
        val decrypted = runCatching { decrypt(enc) }.getOrNull().orEmpty()
        if (decrypted.isEmpty()) return null
        return GmailCredentials(email, decrypted)
    }

    fun clearGmailCredentials(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_EMAIL)
            .remove(KEY_PASS_ENC)
            .apply()
    }

    fun saveGeminiApiKey(context: Context, rawKey: String) {
        val clean = rawKey.trim()
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (clean.isEmpty()) {
            prefs.edit().remove(KEY_GEMINI_ENC).apply()
            return
        }
        prefs.edit().putString(KEY_GEMINI_ENC, encrypt(clean)).apply()
    }

    fun getGeminiApiKey(context: Context): String? {
        val enc = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_GEMINI_ENC, null)
            .orEmpty()
        if (enc.isEmpty()) return null
        return runCatching { decrypt(enc) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + cipherBytes.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(cipherBytes, 0, combined, 1 + iv.size, cipherBytes.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLen = combined[0].toInt() and 0xFF
        val iv = combined.copyOfRange(1, 1 + ivLen)
        val cipherBytes = combined.copyOfRange(1 + ivLen, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
    }
}
