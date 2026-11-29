package com.buct.course

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.buct.one.data.model.ScsManualEntry
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 记一笔证明材料的本机导入：复制到应用私有目录，避免选择器 URI 过期后失效。 */
object ScsEvidenceStore {

    fun import(context: Context, entryId: String, uris: List<Uri>): List<String> {
        if (uris.isEmpty()) return emptyList()
        val dir = File(context.filesDir, "scs_evidence/$entryId").apply { mkdirs() }
        val out = mutableListOf<String>()
        uris.forEachIndexed { index, uri ->
            runCatching {
                val mime = context.contentResolver.getType(uri).orEmpty()
                val ext = when {
                    mime.contains("png") -> "png"
                    mime.contains("webp") -> "webp"
                    mime.contains("heic") || mime.contains("heif") -> "heic"
                    mime.contains("gif") -> "gif"
                    else -> "jpg"
                }
                val target = File(dir, "proof_${System.currentTimeMillis()}_$index.$ext")
                context.contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "无法读取所选图片" }
                    FileOutputStream(target).use { output -> input.copyTo(output) }
                }
                out.add(target.absolutePath)
            }
        }
        return out
    }

    fun deleteEntry(context: Context, entryId: String) {
        runCatching { File(context.filesDir, "scs_evidence/$entryId").deleteRecursively() }
    }
}

/** 五育估分按维度导出 ZIP：5 个维度文件夹，每条记录一个子文件夹（记录.txt + 证明图片）。 */
object ScsManualExporter {

    private val dimFolders = linkedMapOf(
        1 to "1_德育",
        2 to "2_智育",
        3 to "3_体育",
        4 to "4_美育",
        5 to "5_劳动教育"
    )

    fun export(context: Context, entries: List<ScsManualEntry>, termLabel: String): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val safeTerm = termLabel.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_').ifBlank { "当前学期" }
        val dir = File(context.getExternalFilesDir(null), "Download").apply { mkdirs() }
        val zipFile = File(dir, "五育估分_${safeTerm}_$stamp.zip")
        val text = Charsets.UTF_8

        ZipOutputStream(FileOutputStream(zipFile).buffered()).use { zos ->
            fun writeText(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(text))
                zos.closeEntry()
            }

            val usedNames = mutableSetOf<String>()
            writeText(
                "汇总.txt",
                buildString {
                    appendLine("北京化工大学 五育估分导出")
                    appendLine("学期：$termLabel")
                    appendLine("导出时间：${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date())}")
                    appendLine("记录数：${entries.size}")
                    appendLine()
                    dimFolders.forEach { (typeId, folder) ->
                        val list = entries.filter { it.typeId == typeId }
                        appendLine("$folder：${list.size} 条，估分合计 ${format(list.sumOf { it.score })}")
                    }
                }
            )

            dimFolders.forEach { (typeId, folder) ->
                val list = entries.filter { it.typeId == typeId }
                if (list.isEmpty()) {
                    writeText("$folder/暂无记录.txt", "本学期该维度还没有记一笔记录。")
                    return@forEach
                }
                list.forEachIndexed { index, entry ->
                    val baseName = entry.title.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_')
                        .ifBlank { "记录" }.take(24)
                    var name = "${index + 1}_$baseName"
                    while (!usedNames.add("$folder/$name")) name += "_"
                    val prefix = "$folder/$name"
                    writeText(
                        "$prefix/记录.txt",
                        buildString {
                            appendLine("维度：${folder.substringAfter('_')}")
                            appendLine("类别：${if (entry.isBasic) "基础评定" else "拓展评定"}")
                            appendLine("名称：${entry.title}")
                            appendLine("估分：${format(entry.score)}")
                            if (entry.laborHours > 0) appendLine("劳育/志愿时长：${format(entry.laborHours)} 小时")
                            if (entry.dateText.isNotBlank()) appendLine("日期：${entry.dateText}")
                            if (entry.linkedItemShortDesc.isNotBlank()) appendLine("关联细则：${entry.linkedItemShortDesc}")
                            if (entry.note.isNotBlank()) appendLine("备注：${entry.note}")
                            appendLine("证明材料：${entry.evidencePaths.size} 张")
                        }
                    )
                    entry.evidencePaths.forEachIndexed { imgIndex, path ->
                        val src = File(path)
                        if (!src.exists() || !src.isFile) return@forEachIndexed
                        val ext = src.extension.ifBlank { "jpg" }
                        zos.putNextEntry(ZipEntry("$prefix/证明${imgIndex + 1}.$ext"))
                        src.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
        }
        return zipFile
    }

    fun share(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "导出五育估分 ZIP"))
    }

    private fun format(value: Double): String {
        val i = value.toInt()
        return if (kotlin.math.abs(value - i) < 0.001) i.toString() else String.format(Locale.US, "%.1f", value)
    }
}
