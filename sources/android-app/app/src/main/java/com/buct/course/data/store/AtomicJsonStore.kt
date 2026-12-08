package com.buct.course.data.store

import org.json.JSONException
import org.json.JSONObject

/** 在 [AtomicFileStore] 之上读写 JSON；损坏文件按“无快照”处理，不覆盖、不崩溃。 */
class AtomicJsonStore(private val files: AtomicFileStore) {

    fun readNow(name: String): JSONObject? {
        val bytes = files.readBytesNow(name) ?: return null
        return try {
            JSONObject(bytes.toString(Charsets.UTF_8))
        } catch (_: JSONException) {
            null
        }
    }

    suspend fun read(name: String): JSONObject? = readNow(name)

    fun writeNow(name: String, json: JSONObject) {
        files.writeBytesNow(name, json.toString().toByteArray(Charsets.UTF_8))
    }

    suspend fun write(name: String, json: JSONObject) = writeNow(name, json)

    fun deleteNow(name: String): Boolean = files.deleteNow(name)
}
