package ru.fcensor.android.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Token ciphertext lives in noBackupFilesDir; its AES key never leaves Android Keystore. */
class TokenStore(context: Context) {
    private val file = File(context.noBackupFilesDir, "yandex-token.bin")
    private val alias = "ru.fcensor.android.yandex-token"

    @Synchronized
    fun read(): String? = runCatching {
        if (!file.exists()) return null
        val blob = file.readBytes()
        require(blob.size > 13)
        val ivSize = blob[0].toInt() and 0xff
        require(ivSize in 12..16 && blob.size > 1 + ivSize)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob.copyOfRange(1, 1 + ivSize)))
        String(cipher.doFinal(blob.copyOfRange(1 + ivSize, blob.size)), Charsets.UTF_8).takeIf { it.isNotBlank() }
    }.getOrNull()

    @Synchronized
    fun save(token: String) {
        val value = token.trim()
        require(value.isNotEmpty()) { "Введите токен Яндекс Музыки." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        file.parentFile?.mkdirs()
        file.writeBytes(byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + encrypted)
    }

    @Synchronized
    fun delete() {
        file.delete()
        runCatching {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (store.containsAlias(alias)) store.deleteEntry(alias)
        }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }
}
