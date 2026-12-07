package com.relaychat.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class KeyVault(context: Context) {
    private val directory = context.noBackupFilesDir

    fun providers(): Set<Provider> = synchronized(lock) {
        Provider.entries.filter { it.keyPage != null && file(it).baseFile.exists() }.toSet()
    }

    fun read(provider: Provider): String? = synchronized(lock) {
        val bytes = try {
            file(provider).readFully()
        } catch (_: java.io.FileNotFoundException) {
            return null
        }
        require(bytes.size > IV_BYTES && bytes[0] == FORMAT_VERSION)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            keyStore().getKey(alias(provider), null) as SecretKey,
            GCMParameterSpec(128, bytes, 1, IV_BYTES)
        )
        cipher.doFinal(bytes, IV_BYTES + 1, bytes.size - IV_BYTES - 1).decodeToString()
    }

    fun save(provider: Provider, key: String) = synchronized(lock) {
        val store = keyStore()
        val alias = alias(provider)
        val secret = store.getKey(alias, null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                        alias,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
            }.generateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secret)
        check(cipher.iv.size == IV_BYTES)
        val bytes = byteArrayOf(FORMAT_VERSION) + cipher.iv + cipher.doFinal(key.encodeToByteArray())
        val file = file(provider)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
    }

    fun remove(provider: Provider) = synchronized(lock) {
        val file = file(provider)
        file.delete()
        check(!file.baseFile.exists())
        keyStore().deleteEntry(alias(provider))
    }

    private fun file(provider: Provider): AtomicFile {
        require(provider.keyPage != null)
        return AtomicFile(File(directory, "${alias(provider)}.bin"))
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun alias(provider: Provider) = "relay_key_${provider.name.lowercase()}"

    private companion object {
        val lock = Any()
        const val IV_BYTES = 12
        const val FORMAT_VERSION: Byte = 1
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
