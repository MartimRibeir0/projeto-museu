package pt.ipleiria.museuvirtual.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

/** Estado de progresso de envio multipart de uma ou várias fotografias (T065). */
data class UploadProgress(
    val currentFileIndex: Int,
    val totalFiles: Int,
    val bytesSent: Long,
    val totalBytes: Long,
) {
    /** Fração por ficheiro [0f..1f], ou `null` quando o tamanho do stream é desconhecido (`totalBytes <= 0`). */
    val fileFraction: Float?
        get() = if (totalBytes > 0L) (bytesSent.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null

    /** Fração global [0f..1f] do lote de fotografias a enviar. */
    val overallFraction: Float
        get() {
            if (totalFiles <= 0) return 0f
            val completedFiles = (currentFileIndex - 1).coerceAtLeast(0).toFloat()
            val currentPart = fileFraction ?: 0f
            return ((completedFiles + currentPart) / totalFiles.toFloat()).coerceIn(0f, 1f)
        }
}

/** Metadados e abertura repetível de `InputStream` para um URI escolhido, desacoplável de Android em testes JVM. */
class UploadPayload(
    val fileName: String,
    val mimeType: String?,
    val contentLength: Long = -1L,
    val openStream: () -> InputStream,
) {
    fun toMultipartPart(
        formFieldName: String = "file",
        isCancelled: () -> Boolean = { Thread.currentThread().isInterrupted },
        onBytesSent: (bytesSent: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): MultipartBody.Part {
        val body = StreamingMultipartRequestBody(
            mimeType = mimeType,
            totalBytes = contentLength,
            openStream = openStream,
            isCancelled = isCancelled,
            onProgress = onBytesSent,
        )
        return MultipartBody.Part.createFormData(formFieldName, fileName, body)
    }
}

/** Resolve um `Uri` Android via `ContentResolver` (tipo MIME, nome, tamanho e stream sob pedido). */
fun interface PhotoStreamOpener {
    fun open(uriString: String): UploadPayload
}

/** Implementação real Android que lê metadados e `InputStream` diretamente do `ContentResolver`. */
class ContentResolverPhotoStreamOpener(
    private val contentResolver: ContentResolver,
) : PhotoStreamOpener {
    override fun open(uriString: String): UploadPayload {
        val uri = Uri.parse(uriString)
        val mimeType = contentResolver.getType(uri)
        var displayName: String? = null
        var sizeBytes = -1L

        runCatching {
            contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
            }
        }

        if (sizeBytes < 0L) {
            sizeBytes = runCatching {
                contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    afd.length.takeIf { it >= 0L } ?: -1L
                } ?: -1L
            }.getOrDefault(-1L)
        }

        val resolvedName = sanitizeUploadFileName(displayName ?: uri.lastPathSegment, mimeType)

        return UploadPayload(
            fileName = resolvedName,
            mimeType = mimeType,
            contentLength = sizeBytes,
            openStream = {
                contentResolver.openInputStream(uri)
                    ?: throw FileNotFoundException("Não foi possível abrir o stream para $uriString")
            },
        )
    }
}

internal fun sanitizeUploadFileName(rawName: String?, mimeType: String?): String {
    val cleaned = rawName
        ?.substringAfterLast('/')
        ?.substringAfterLast('\\')
        ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
        ?.trim('_')
        .orEmpty()
    val ext = when (mimeType?.lowercase()) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/heic" -> "heic"
        "image/heif" -> "heif"
        else -> "jpg"
    }
    return when {
        cleaned.isEmpty() -> "photo.$ext"
        '.' !in cleaned -> "$cleaned.$ext"
        else -> cleaned
    }
}

/**
 * `RequestBody` em streaming (blocos de 8 KiB) que:
 * - não carrega a imagem inteira em memória;
 * - emite progresso incremental (`bytesSent`, `totalBytes`);
 * - interrompe imediatamente a escrita com `InterruptedIOException` quando cancelado.
 */
class StreamingMultipartRequestBody(
    mimeType: String?,
    private val totalBytes: Long = -1L,
    private val chunkSize: Int = DEFAULT_CHUNK_BYTES,
    private val openStream: () -> InputStream,
    private val isCancelled: () -> Boolean = { Thread.currentThread().isInterrupted },
    private val onProgress: (bytesSent: Long, totalBytes: Long) -> Unit = { _, _ -> },
) : RequestBody() {

    private val mediaType: MediaType? = (mimeType ?: DEFAULT_MIME).toMediaTypeOrNull()

    override fun contentType(): MediaType? = mediaType

    override fun contentLength(): Long = if (totalBytes >= 0L) totalBytes else -1L

    @Throws(IOException::class)
    override fun writeTo(sink: BufferedSink) {
        checkNotCancelled()
        openStream().use { input ->
            val buffer = ByteArray(chunkSize.coerceAtLeast(1024))
            var sent = 0L
            onProgress(0L, totalBytes)
            while (true) {
                checkNotCancelled()
                val read = input.read(buffer)
                if (read == -1) break
                if (read == 0) continue
                checkNotCancelled()
                sink.write(buffer, 0, read)
                sink.flush()
                sent += read
                onProgress(sent, totalBytes)
            }
        }
    }

    @Throws(InterruptedIOException::class)
    private fun checkNotCancelled() {
        if (isCancelled() || Thread.currentThread().isInterrupted) {
            throw InterruptedIOException("Upload cancelado")
        }
    }

    companion object {
        const val DEFAULT_CHUNK_BYTES = 8 * 1024
        private const val DEFAULT_MIME = "application/octet-stream"
    }
}
