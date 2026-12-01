package pt.ipleiria.museuvirtual.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONObject
import pt.ipleiria.museuvirtual.domain.Exhibition
import pt.ipleiria.museuvirtual.domain.Label
import pt.ipleiria.museuvirtual.domain.Photo
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** Coleção e exposições no backend (T046, T065, T068). Estado local = última resposta da API. */
class ApiPhotoRepository(private val context: Context, private val api: ApiClient) : PhotoRepository {
    private val _photos = MutableStateFlow<List<Photo>>(emptyList())
    private val _exhibitions = MutableStateFlow<List<Exhibition>>(emptyList())
    override val photos = _photos.asStateFlow()
    override val exhibitions = _exhibitions.asStateFlow()

    private fun PhotoDto.domain() = toDomain(api::url)

    override suspend fun refresh() = coroutineScope {
        val p = async { photoDtos(api.get("/photos")) }
        val e = async { exhibitionDtos(api.get("/exhibitions")) }
        _photos.value = p.await().map { it.domain() }
        _exhibitions.value = e.await().map { it.toDomain() }
    }

    /** Envia uma a uma; as que falham ficam de fora (o chamador compara quantas voltaram). */
    override suspend fun add(picked: List<PickedPhoto>): List<String> {
        var firstError: Exception? = null
        val added = picked.mapNotNull {
            try {
                photoDto(JSONObject(api.upload(jpegForUpload(context, Uri.parse(it.uri))))).domain()
            } catch (e: Exception) {
                firstError = firstError ?: e
                null
            }
        }
        if (added.isEmpty() && firstError != null) throw firstError!!
        _photos.update { added + it }
        return added.map { it.id }
    }

    override suspend fun saveCard(
        id: String, title: String, description: String, memory: String, labels: List<Label>, exhibitionIds: List<String>,
    ) {
        val body = PhotoUpdateDto(title.trim(), description.trim(), memory.trim(), labels.map { it.toDto() }).toJson()
        api.send("PATCH", "/photos/$id", body)
        val before = _photos.value.firstOrNull { it.id == id }?.exhibitionIds.orEmpty()
        for (e in exhibitionIds - before.toSet()) {
            val end = _exhibitions.value.firstOrNull { it.id == e }?.photoIds?.size ?: 0  // entra no fim da exposição
            api.send("PUT", "/exhibitions/$e/photos/$id", JSONObject().put("position", end))
        }
        for (e in before - exhibitionIds.toSet()) api.send("DELETE", "/exhibitions/$e/photos/$id")
        refresh()
    }

    override suspend fun delete(id: String) {
        api.send("DELETE", "/photos/$id")
        refresh()
    }

    override suspend fun createExhibition(name: String): String {
        val e = exhibitionDto(JSONObject(api.send("POST", "/exhibitions", JSONObject().put("name", name.trim()))!!)).toDomain()
        _exhibitions.update { it + e }
        return e.id
    }
}

const val UPLOAD_MAX_PX = 2560  // chega para o museu (512 px por quadro) e para ver no telemóvel; ~0,5–1,5 MB

/**
 * Fotografia pronta a enviar: JPEG reduzido (lado maior <= UPLOAD_MAX_PX) e já endireitado.
 * Também converte HEIC (o backend só aceita JPEG/PNG/WebP) e não leva os metadados EXIF (localização GPS).
 */
suspend fun jpegForUpload(context: Context, uri: Uri): ByteArray = withContext(Dispatchers.IO) {
    val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        val s = UPLOAD_MAX_PX.toFloat() / max(info.size.width, info.size.height)
        if (s < 1f) decoder.setTargetSize((info.size.width * s).roundToInt(), (info.size.height * s).roundToInt())
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE  // compress() não aceita bitmaps de hardware
    }
    ByteArrayOutputStream().use { out ->
        bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
        bmp.recycle()
        out.toByteArray()
    }
}
