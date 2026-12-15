package com.example.engine

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.example.config.NameConflictPolicy
import java.io.File
import java.io.FileInputStream

object FileExportHelper {

    fun taskStagingDir(context: Context, taskId: String): File {
        return File(File(context.filesDir, "downloads"), taskId).apply { mkdirs() }
    }

    fun exportToPublicDownloads(
        context: Context,
        sourceFile: File,
        fileName: String,
        subfolderPath: String,
        conflictPolicy: NameConflictPolicy
    ): Pair<String, String> {
        val mime = guessMimeType(fileName)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/$subfolderPath"
            val finalName = resolveUniqueNameForMediaStore(context, relativePath, fileName, conflictPolicy)
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, finalName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(sourceFile).use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                // Remove staging copy once exported cleanly to public Downloads
                sourceFile.delete()
                uri.toString() to "$relativePath/$finalName"
            } else {
                val fallbackUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", sourceFile)
                fallbackUri.toString() to sourceFile.absolutePath
            }
        } else {
            @Suppress("DEPRECATION")
            val downloadsRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val targetDir = File(downloadsRoot, subfolderPath).apply { mkdirs() }
            val destFile = resolveUniqueFile(targetDir, fileName, conflictPolicy)
            sourceFile.copyTo(destFile, overwrite = true)
            sourceFile.delete()
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", destFile)
            uri.toString() to destFile.absolutePath
        }
    }

    private fun resolveUniqueNameForMediaStore(
        context: Context,
        relativePath: String,
        fileName: String,
        conflictPolicy: NameConflictPolicy
    ): String {
        if (conflictPolicy == NameConflictPolicy.OVERWRITE) {
            // Best-effort cleanup of existing entry in our app-owned Downloads subfolder
            runCatching {
                context.contentResolver.delete(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                    arrayOf(fileName, "$relativePath%")
                )
            }
            return fileName
        }
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var candidate = fileName
        var idx = 1
        while (mediaStoreExists(context, relativePath, candidate)) {
            candidate = "$stem ($idx)$ext"
            idx++
        }
        return candidate
    }

    private fun mediaStoreExists(context: Context, relativePath: String, name: String): Boolean {
        return runCatching {
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                arrayOf(name, "$relativePath%"),
                null
            )?.use { it.count > 0 } ?: false
        }.getOrDefault(false)
    }

    private fun resolveUniqueFile(dir: File, fileName: String, policy: NameConflictPolicy): File {
        var target = File(dir, fileName)
        if (!target.exists() || policy == NameConflictPolicy.OVERWRITE) return target
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var idx = 1
        while (target.exists()) {
            target = File(dir, "$stem ($idx)$ext")
            idx++
        }
        return target
    }

    fun openFileIntent(context: Context, localPath: String, publicUri: String, fileName: String): Intent? {
        val uri = resolvePlayableUri(context, localPath, publicUri) ?: return null
        val mime = guessMimeType(fileName)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun shareFileIntent(context: Context, localPath: String, publicUri: String, fileName: String): Intent? {
        val uri = resolvePlayableUri(context, localPath, publicUri) ?: return null
        val mime = guessMimeType(fileName)
        return Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.let { Intent.createChooser(it, "Share $fileName") }
    }

    private fun resolvePlayableUri(context: Context, localPath: String, publicUri: String): Uri? {
        if (publicUri.isNotBlank()) return Uri.parse(publicUri)
        val file = File(localPath)
        return if (file.exists()) {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } else {
            null
        }
    }

    fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext == "ts") return "video/mp2t"
        if (ext == "m3u8") return "application/vnd.apple.mpegurl"
        if (ext == "apk") return "application/vnd.android.package-archive"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
}
