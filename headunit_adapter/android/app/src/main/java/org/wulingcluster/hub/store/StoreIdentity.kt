package org.wulingcluster.hub.store

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun scopeKey(value: String) = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

/**
 * One anonymous installation per canonical source and repository. Never pass a vehicle
 * identifier. Protect the credential using a non-exportable Keystore key and exclude it
 * from Android auto backup. Losing a key must never silently change an author's identity.
 */
internal class StoreIdentity(private val noBackupDir: File) {
    private val lock = Mutex()
    private val alias = "theme-store-v1"
    private val key: SecretKey by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(alias, null) as? SecretKey
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(
                        alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
                generateKey()
            }
    }

    suspend fun token(scope: String, required: Boolean, issue: suspend () -> String): String? =
        lock.withLock {
            val path = File(noBackupDir, "store-" + scopeKey(scope))
            val file = AtomicFile(path)
            if (path.exists()) {
                val saved = try {
                    val bytes = file.readFully()
                    require(bytes.size in 29..1052)
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
                    cipher.updateAAD(scope.toByteArray())
                    cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
                } catch (e: Exception) {
                    if (!required) return@withLock null
                    throw IllegalStateException("无法读取本机投稿凭证，请检查车机密钥存储", e)
                }
                return@withLock saved
            }
            if (!required) return@withLock null
            val token = issue()
            require(token.length in 1..1024 && token.all { it in '!'..'~' }) { "投稿凭证格式无效" }
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key)
                cipher.updateAAD(scope.toByteArray())
                check(cipher.iv.size == 12)
                val encrypted = cipher.iv + cipher.doFinal(token.toByteArray())
                val output = file.startWrite()
                try {
                    output.write(encrypted)
                    file.finishWrite(output)
                } catch (e: Exception) {
                    file.failWrite(output)
                    throw e
                }
            } catch (e: Exception) {
                throw IllegalStateException("无法安全保存投稿凭证，请检查车机密钥存储和可用空间", e)
            }
            token
        }
}
