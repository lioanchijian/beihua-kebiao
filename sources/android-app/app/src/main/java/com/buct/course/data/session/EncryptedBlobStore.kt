package com.buct.course.data.session

import com.buct.course.data.security.AesGcmCipher
import com.buct.course.data.store.AtomicFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 账号级加密 blob 存储。
 *
 * 解密失败（例如 Keystore key 被系统吊销、设备恢复备份）只返回 null，
 * 不自动删除文件；由上层在明确退出/删号时调用 [delete]。
 */
class EncryptedBlobStore(
    private val files: AtomicFileStore,
    private val cipher: AesGcmCipher,
    private val aad: ByteArray
) {
    fun readNow(name: String): ByteArray? {
        val encrypted = files.readBytesNow(name) ?: return null
        return try {
            cipher.decrypt(encrypted, aad)
        } catch (_: Exception) {
            null
        }
    }

    fun writeNow(name: String, plain: ByteArray) {
        files.writeBytesNow(name, cipher.encrypt(plain, aad))
    }

    suspend fun read(name: String): ByteArray? = withContext(Dispatchers.IO) { readNow(name) }

    suspend fun write(name: String, plain: ByteArray) = withContext(Dispatchers.IO) {
        writeNow(name, plain)
    }

    fun deleteNow(name: String): Boolean = files.deleteNow(name)

    suspend fun delete(name: String): Boolean = withContext(Dispatchers.IO) { deleteNow(name) }
}
