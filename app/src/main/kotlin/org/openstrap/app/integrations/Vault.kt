package org.openstrap.app.integrations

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

/** Where a platform's keys are kept. Every call blocks, and throws when it fails. */
interface Vault {
    /** What was last written, or null when there is nothing. */
    fun read(): String?
    fun write(text: String)
    fun clear()
}

/**
 * A [Vault] in a file encrypted with a key that never leaves this phone's keystore. The file is in the folder Android
 * leaves out of its backups and transfers, and the app's own backup doesn't know it.
 */
class KeystoreVault(context: Context, name: String) : Vault {
    private val file = AtomicFile(File(context.noBackupFilesDir, "integrations/$name"))

    override fun read(): String? {
        if (!file.baseFile.exists()) return null
        val bytes = file.readFully()
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        return String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
    }

    override fun write(text: String) {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val sealed = cipher.iv + cipher.doFinal(text.toByteArray(Charsets.UTF_8))
        file.baseFile.parentFile?.mkdirs()
        val out = file.startWrite()
        runCatching { out.write(sealed) }.onSuccess { file.finishWrite(out) }.onFailure { file.failWrite(out) }.getOrThrow()
    }

    override fun clear() = file.delete()

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_BITS).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply { init(spec) }.generateKey()
    }

    private companion object {
        const val STORE = "AndroidKeyStore"
        const val ALIAS = "integrations"
        const val CIPHER = "AES/GCM/NoPadding"
        const val KEY_BITS = 256
        const val TAG_BITS = 128

        /** The length of the nonce the keystore makes for GCM, kept in front of the text. */
        const val IV_BYTES = 12
    }
}
