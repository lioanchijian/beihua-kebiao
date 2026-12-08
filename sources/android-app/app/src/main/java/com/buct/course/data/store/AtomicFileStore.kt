package com.buct.course.data.store

import android.system.ErrnoException
import android.system.Os
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 单目录内的原子文件存储。
 *
 * 写入流程：同目录临时文件 -> fsync -> rename 覆盖目标。
 * 读取永远只会看到完整的旧文件或完整的新文件，不会读到半个 JSON。
 */
class AtomicFileStore(private val root: File) {

    private val locks = ConcurrentHashMap<String, ReentrantLock>()

    fun file(name: String): File = File(root, checkedName(name))

    fun readBytesNow(name: String): ByteArray? = lockFor(name).withLock {
        val target = file(name)
        if (!target.isFile) null else target.readBytes()
    }

    fun writeBytesNow(name: String, bytes: ByteArray) = lockFor(name).withLock {
        writeLocked(name, bytes)
    }

    suspend fun readBytes(name: String): ByteArray? = withContext(Dispatchers.IO) {
        readBytesNow(name)
    }

    suspend fun writeBytes(name: String, bytes: ByteArray) = withContext(Dispatchers.IO) {
        writeBytesNow(name, bytes)
    }

    fun deleteNow(name: String): Boolean = lockFor(name).withLock {
        val target = file(name)
        if (!target.exists()) true else target.delete()
    }

    private fun writeLocked(name: String, bytes: ByteArray) {
        root.mkdirs()
        val target = file(name)
        val tmp = File(root, ".${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            replaceAtomically(tmp, target)
        } catch (e: Exception) {
            tmp.delete()
            throw IOException("atomic write failed: ${target.name}", e)
        }
    }

    private fun replaceAtomically(tmp: File, target: File) {
        try {
            Os.rename(tmp.absolutePath, target.absolutePath)
        } catch (_: ErrnoException) {
            // 极少数文件系统不支持 Os.rename 覆盖；renameTo 在同一目录下仍是原子的。
            if (!tmp.renameTo(target)) {
                throw IOException("rename failed: ${tmp.name} -> ${target.name}")
            }
        } catch (_: UnsupportedOperationException) {
            if (!tmp.renameTo(target)) {
                throw IOException("rename failed: ${tmp.name} -> ${target.name}")
            }
        }
    }

    private fun checkedName(name: String): String {
        require(name.isNotBlank()) { "file name must not be blank" }
        require(!name.contains('/') && !name.contains('\\')) { "file name must be a single segment" }
        require(name != "." && name != "..") { "invalid file name" }
        return name
    }

    private fun lockFor(name: String): ReentrantLock =
        locks.computeIfAbsent(name) { ReentrantLock() }
}
