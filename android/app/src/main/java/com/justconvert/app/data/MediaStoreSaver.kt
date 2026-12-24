package com.justconvert.app.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

object MediaStoreSaver {

    fun saveToDevice(
        context: Context,
        sourceFile: File,
        displayName: String,
        format: MediaFormat,
    ): Uri {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            throw IOException("Converted output file is missing or empty.")
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveWithMediaStoreQ(context, sourceFile, displayName, format)
        } else {
            saveLegacyPublicDir(context, sourceFile, displayName, format)
        }
    }

    private fun saveWithMediaStoreQ(
        context: Context,
        sourceFile: File,
        displayName: String,
        format: MediaFormat,
    ): Uri {
        val resolver = context.contentResolver
        val (collection, relativePath) = when (format) {
            MediaFormat.MP4 -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to
                "${Environment.DIRECTORY_MOVIES}/JustConvert"
            MediaFormat.MP3 -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to
                "${Environment.DIRECTORY_MUSIC}/JustConvert"
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, format.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val uri = resolver.insert(collection, values)
            ?: throw IOException("Could not create MediaStore entry for $displayName")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                sourceFile.inputStream().use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            } ?: throw IOException("Could not open output stream for $displayName")

            val doneValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(uri, doneValues, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacyPublicDir(
        context: Context,
        sourceFile: File,
        displayName: String,
        format: MediaFormat,
    ): Uri {
        val baseDir = when (format) {
            MediaFormat.MP4 -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
            MediaFormat.MP3 -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
        }
        val targetDir = File(baseDir, "JustConvert").apply { mkdirs() }
        val targetFile = File(targetDir, displayName)
        sourceFile.copyTo(targetFile, overwrite = true)
        MediaScannerConnection.scanFile(context, arrayOf(targetFile.absolutePath), arrayOf(format.mimeType), null)
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", targetFile)
    }
}
