package com.qlarr.app.ui.survey

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.qlarr.app.db.ResponseDao
import com.qlarr.app.db.model.Response.Companion.STORED_FILENAME_KEY
import com.qlarr.app.ui.common.FileUtils
import id.zelory.compressor.Compressor
import id.zelory.compressor.constraint.destination
import id.zelory.compressor.constraint.resolution
import id.zelory.compressor.constraint.size
import java.net.URLConnection
import java.util.UUID

class CaptureStore(
    private val context: Context,
    private val surveyId: String,
    private val responseDao: ResponseDao,
    private val onTooLarge: (actualKb: Int, maxKb: Int, compression: Boolean) -> Unit,
    private val onDiscarded: () -> Unit,
) {
    suspend fun savePhoto(
        responseId: String,
        operation: PendingOperation,
    ): ResponseUploadFile? =
        discardOnFailure {
            val storedFilename =
                operation.captureUri
                    .toString()
                    .substringAfterLast("/")
                    .substringBefore(".")
            val file = FileUtils.getResponseFile(context, storedFilename, surveyId, responseId)
            check(file.length() > 0L) { "the captured photo is empty" }
            if (isTooLarge(file.length(), operation.maxSizeKb, compression = true)) {
                try {
                    Compressor.compress(context, file) {
                        resolution(MAX_DIMENSION, MAX_DIMENSION)
                        size(operation.maxSizeKb!! * 1024L)
                        destination(file)
                    }
                } catch (e: Throwable) {
                    Log.w(TAG, "compressing the captured photo failed", e)
                }
                check(file.length() > 0L) { "compressing the captured photo emptied it" }
            }
            responseDao.saveFileResponse(
                context = context,
                surveyId = surveyId,
                responseId = responseId,
                key = operation.key,
                fileName = "captured-image.jpg",
                storedFilename = storedFilename,
                fileSize = file.length(),
            )
        }

    suspend fun saveVideo(
        responseId: String,
        operation: PendingOperation,
        uri: Uri,
    ): ResponseUploadFile? = discardOnFailure { import(responseId, operation, uri, "captured-video.mp4") }

    suspend fun saveDocument(
        responseId: String,
        operation: PendingOperation,
        uri: Uri,
    ): ResponseUploadFile? =
        discardOnFailure {
            val type = context.contentResolver.getType(uri)
            check(
                operation.acceptedTypes?.split(",")?.contains(type) ?: true,
            ) { "$type is not accepted" }
            import(responseId, operation, uri, displayName(uri))
        }

    suspend fun saveBarcode(
        responseId: String,
        operation: PendingOperation,
        contents: String,
    ) {
        val values = responseDao.get(responseId).values
        responseDao.updateValues(responseId, values + ("${operation.key}.value" to contents))
    }

    private suspend fun import(
        responseId: String,
        operation: PendingOperation,
        uri: Uri,
        fileName: String,
    ): ResponseUploadFile? {
        if (isTooLarge(declaredSize(uri), operation.maxSizeKb)) return null
        val storedFilename = UUID.randomUUID().toString()
        val file = FileUtils.getResponseFile(context, storedFilename, surveyId, responseId)
        context.contentResolver.openInputStream(uri)?.use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        check(file.length() > 0L) { "the selected file is empty" }
        if (isTooLarge(file.length(), operation.maxSizeKb)) {
            file.delete()
            return null
        }
        return responseDao.saveFileResponse(
            context = context,
            surveyId = surveyId,
            responseId = responseId,
            key = operation.key,
            fileName = fileName,
            storedFilename = storedFilename,
            fileSize = file.length(),
        )
    }

    private fun isTooLarge(
        size: Long,
        maxKb: Int?,
        compression: Boolean = false,
    ): Boolean {
        val actualKb = size / 1024
        val tooLarge = maxKb != null && actualKb > maxKb
        if (tooLarge) onTooLarge(actualKb.toInt(), maxKb!!, compression)
        return tooLarge
    }

    private fun declaredSize(uri: Uri): Long =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
        } ?: 0L

    private fun displayName(uri: Uri): String =
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: error("the selected file has no name")

    private suspend fun <T> discardOnFailure(save: suspend () -> T?): T? =
        try {
            save()
        } catch (e: Exception) {
            Log.w(TAG, "saving the capture failed", e)
            onDiscarded()
            null
        }

    companion object {
        private const val TAG = "CaptureStore"
        private const val MAX_DIMENSION = 1024
    }
}

suspend fun ResponseDao.saveFileResponse(
    context: Context,
    surveyId: String,
    responseId: String,
    key: String,
    fileName: String,
    storedFilename: String,
    fileSize: Long,
): ResponseUploadFile {
    val uploadFile =
        ResponseUploadFile(
            filename = fileName,
            storedFilename = storedFilename,
            size = fileSize,
            type = URLConnection.guessContentTypeFromName(fileName),
        )
    val values = get(responseId).values
    (values["$key.value"] as? Map<*, *>)?.get(STORED_FILENAME_KEY)?.let {
        FileUtils.getResponseFile(context, it.toString(), surveyId, responseId).delete()
    }
    updateValues(responseId, values + ("$key.value" to uploadFile))
    return uploadFile
}
