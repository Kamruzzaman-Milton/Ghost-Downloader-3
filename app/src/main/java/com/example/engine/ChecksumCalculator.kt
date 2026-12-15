package com.example.engine

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

enum class ChecksumAlgorithm(val displayName: String, val jcaName: String) {
    MD5("MD5", "MD5"),
    SHA1("SHA-1", "SHA-1"),
    SHA256("SHA-256", "SHA-256"),
    SHA512("SHA-512", "SHA-512")
}

object ChecksumCalculator {
    suspend fun compute(
        context: Context,
        localPath: String,
        publicUri: String,
        algorithm: ChecksumAlgorithm,
        onProgress: (Float) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val digest = MessageDigest.getInstance(algorithm.jcaName)
            val buffer = ByteArray(64 * 1024)
            val localFile = File(localPath)

            if (localFile.exists() && localFile.isFile) {
                val total = localFile.length().coerceAtLeast(1L)
                var readTotal = 0L
                FileInputStream(localFile).use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        digest.update(buffer, 0, read)
                        readTotal += read
                        onProgress((readTotal.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                    }
                }
            } else if (publicUri.isNotBlank()) {
                val uri = Uri.parse(publicUri)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        digest.update(buffer, 0, read)
                    }
                    onProgress(1f)
                } ?: error("File no longer accessible for checksum verification")
            } else {
                error("Downloaded file not found")
            }

            digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
