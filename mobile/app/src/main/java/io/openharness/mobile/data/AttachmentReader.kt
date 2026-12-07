package io.openharness.mobile.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import java.io.ByteArrayOutputStream

/** Why a picked file could not be attached (mapped to a message by the caller). */
class AttachmentException(val reason: Reason, val fileName: String = "") : Exception(reason.name) {
    enum class Reason { TOO_LARGE, UNSUPPORTED, UNREADABLE }
}

/**
 * Turns a SAF uri into the same attachment shape the desktop build sends:
 * images and PDFs as base64, text files as an extract. The uri grant is only
 * needed while reading, so everything is copied into memory here.
 */
object AttachmentReader {
    const val MAX_FILES = 4
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_TEXT = 200_000
    /** Photos are resized to this largest side; keeps requests and memory small. */
    private const val MAX_IMAGE_PX = 1568
    private const val MAX_IMAGE_BASE64 = 4_000_000

    private val textExtensions = setOf(
        "txt", "md", "json", "csv", "log", "ts", "tsx", "js", "jsx", "py",
        "html", "css", "yml", "yaml", "kt", "java", "xml", "sh", "toml", "ini"
    )
    private val imageMimes = mapOf(
        "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg",
        "webp" to "image/webp", "gif" to "image/gif"
    )
    /** Formats both providers read natively (HEIC and RAW are refused clearly). */
    private val supportedImages = setOf("image/png", "image/jpeg", "image/webp", "image/gif")

    fun read(context: Context, uri: Uri): Attachment {
        val name = displayName(context, uri)?.take(160)?.takeIf { it.isNotBlank() } ?: "fichier"
        val mime = (context.contentResolver.getType(uri) ?: mimeFor(name)).take(120)
        val bytes = readBytes(context, uri, name)
        return when {
            mime in supportedImages -> {
                // A phone photo is several megabytes: re-encode it to a bounded
                // JPEG so state, storage and the API request stay small.
                val payload = if (mime == "image/gif") bytes else compressImage(bytes) ?: bytes
                val encoded = Base64.encodeToString(payload, Base64.NO_WRAP)
                if (encoded.length > MAX_IMAGE_BASE64) {
                    throw AttachmentException(AttachmentException.Reason.TOO_LARGE, name)
                }
                Attachment(
                    name = name, mime = if (payload === bytes) mime else "image/jpeg",
                    size = payload.size.toLong(), kind = "image", data = encoded
                )
            }
            mime.startsWith("image/") -> throw AttachmentException(AttachmentException.Reason.UNSUPPORTED, name)
            mime == "application/pdf" -> Attachment(
                name = name, mime = mime, size = bytes.size.toLong(), kind = "pdf",
                data = Base64.encodeToString(bytes, Base64.NO_WRAP)
            )
            isText(name, mime) -> Attachment(
                name = name, mime = mime, size = bytes.size.toLong(), kind = "text",
                text = String(bytes, Charsets.UTF_8).take(MAX_TEXT)
            )
            else -> throw AttachmentException(AttachmentException.Reason.UNSUPPORTED, name)
        }
    }

    /** Decodes with a sample size, scales to [MAX_IMAGE_PX] and writes a JPEG. */
    private fun compressImage(bytes: ByteArray): ByteArray? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_IMAGE_PX * 2) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val largest = maxOf(decoded.width, decoded.height)
        val scaled = if (largest > MAX_IMAGE_PX) {
            val ratio = MAX_IMAGE_PX.toFloat() / largest
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * ratio).toInt().coerceAtLeast(1),
                (decoded.height * ratio).toInt().coerceAtLeast(1),
                true
            )
        } else {
            decoded
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
        if (scaled !== decoded) decoded.recycle()
        scaled.recycle()
        out.toByteArray()
    }.getOrNull()

    private fun readBytes(context: Context, uri: Uri, name: String): ByteArray {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw AttachmentException(AttachmentException.Reason.UNREADABLE, name)
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_BYTES) throw AttachmentException(AttachmentException.Reason.TOO_LARGE, name)
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    private fun mimeFor(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        return imageMimes[extension]
            ?: if (extension == "pdf") "application/pdf"
            else if (extension in textExtensions) "text/plain"
            else "application/octet-stream"
    }

    private fun isText(name: String, mime: String): Boolean =
        mime.startsWith("text/") || mime == "application/json" ||
            name.substringAfterLast('.', "").lowercase() in textExtensions
}
