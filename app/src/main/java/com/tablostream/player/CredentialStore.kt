package com.tablostream.player

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class SavedTabloCredentials(
    val email: String,
    val password: String
)

/**
 * Stores Tablo session tokens and optional remembered login credentials.
 * Both are encrypted with separate AES keys protected by Android Keystore.
 */
object CredentialStore {
    private const val KEY_ALIAS = "tablo.signal.toolbox.tokens"
    private const val FILE_NAME = "tablo_session.bin"

    private const val LOGIN_KEY_ALIAS = "tablo.signal.toolbox.login"
    private const val LOGIN_FILE_NAME = "tablo_login.bin"

    fun save(context: Context, session: TabloSession) {
        val json = JSONObject().apply {
            put("email", session.email)
            put("accountToken", session.accountToken)
            put("tokenType", session.tokenType)
            put("lighthouseToken", session.lighthouseToken)
            put("localUrl", session.localUrl)
            put("serverId", session.serverId)
            put("deviceName", session.deviceName)
            put("profileId", session.profileId)
            put("clientId", session.clientId)
        }.toString()

        writeEncrypted(context, FILE_NAME, KEY_ALIAS, json.toByteArray(Charsets.UTF_8))
    }

    fun load(context: Context): TabloSession? {
        return try {
            val plaintext = readEncrypted(context, FILE_NAME, KEY_ALIAS) ?: return null
            val json = JSONObject(String(plaintext, Charsets.UTF_8))

            TabloSession(
                email = json.optString("email"),
                accountToken = json.getString("accountToken"),
                tokenType = json.optString("tokenType", "Bearer"),
                lighthouseToken = json.getString("lighthouseToken"),
                localUrl = json.getString("localUrl"),
                serverId = json.getString("serverId"),
                deviceName = json.optString("deviceName", "Tablo"),
                profileId = json.optString("profileId"),
                clientId = json.getString("clientId")
            )
        } catch (_: Exception) {
            null
        }
    }

    fun saveLoginCredentials(context: Context, email: String, password: String) {
        val json = JSONObject()
            .put("email", email)
            .put("password", password)
            .toString()

        writeEncrypted(
            context,
            LOGIN_FILE_NAME,
            LOGIN_KEY_ALIAS,
            json.toByteArray(Charsets.UTF_8)
        )
    }

    fun loadLoginCredentials(context: Context): SavedTabloCredentials? {
        return try {
            val plaintext = readEncrypted(
                context,
                LOGIN_FILE_NAME,
                LOGIN_KEY_ALIAS
            ) ?: return null

            val json = JSONObject(String(plaintext, Charsets.UTF_8))
            val email = json.getString("email")
            val password = json.getString("password")

            if (email.isBlank() || password.isBlank()) null
            else SavedTabloCredentials(email, password)
        } catch (_: Exception) {
            null
        }
    }

    fun clearLoginCredentials(context: Context) {
        File(context.filesDir, LOGIN_FILE_NAME).delete()
        deleteKey(LOGIN_KEY_ALIAS)
    }

    fun clear(context: Context) {
        File(context.filesDir, FILE_NAME).delete()
        deleteKey(KEY_ALIAS)
        clearLoginCredentials(context)
    }

    private fun writeEncrypted(
        context: Context,
        fileName: String,
        alias: String,
        plaintext: ByteArray
    ) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(alias))

        val encrypted = cipher.doFinal(plaintext)
        val iv = cipher.iv
        val output = ByteArray(1 + iv.size + encrypted.size)

        output[0] = iv.size.toByte()
        System.arraycopy(iv, 0, output, 1, iv.size)
        System.arraycopy(encrypted, 0, output, 1 + iv.size, encrypted.size)

        File(context.filesDir, fileName).writeBytes(output)
    }

    private fun readEncrypted(
        context: Context,
        fileName: String,
        alias: String
    ): ByteArray? {
        val file = File(context.filesDir, fileName)
        if (!file.exists()) return null

        val bytes = file.readBytes()
        if (bytes.isEmpty()) return null

        val ivLength = bytes[0].toInt() and 0xff
        if (ivLength !in 12..16 || bytes.size <= 1 + ivLength) return null

        val iv = bytes.copyOfRange(1, 1 + ivLength)
        val encrypted = bytes.copyOfRange(1 + ivLength, bytes.size)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateKey(alias),
            GCMParameterSpec(128, iv)
        )

        return cipher.doFinal(encrypted)
    }

    private fun getOrCreateKey(alias: String): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(alias, null)
        if (existing is SecretKey) return existing

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        )

        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )

        return generator.generateKey()
    }

    private fun deleteKey(alias: String) {
        try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            keyStore.deleteEntry(alias)
        } catch (_: Exception) {
            // Nothing to delete.
        }
    }
}
