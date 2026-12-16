package pt.ipleiria.museuvirtual.data

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import pt.ipleiria.museuvirtual.domain.Exhibition
import pt.ipleiria.museuvirtual.domain.Label
import pt.ipleiria.museuvirtual.domain.Photo
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Estado persistido localmente para evitar repetir downloads e preservar fichas entre sessões (T047). */
data class CollectionSnapshot(
    val photos: List<Photo>,
    val exhibitions: List<Exhibition>,
    val syncedAtMillis: Long = 0L,
)

/**
 * Cache local simples em JSON para fichas e exposições (T047).
 * Evita Room/migrações e sincronização offline complexa no MVP, gravando de forma atómica em disco.
 */
class LocalCollectionCache(
    private val file: File,
    private val gson: Gson = GsonBuilder().create(),
) {
    fun read(): CollectionSnapshot? {
        if (!file.isFile) return null
        return runCatching {
            val dto = gson.fromJson(file.readText(Charsets.UTF_8), SnapshotRecord::class.java)
                ?: return null
            CollectionSnapshot(
                photos = dto.photos.orEmpty().mapNotNull { it.toDomainOrNull() },
                exhibitions = dto.exhibitions.orEmpty().mapNotNull { it.toDomainOrNull() },
                syncedAtMillis = dto.syncedAtMillis ?: 0L,
            )
        }.getOrNull()
    }

    fun write(snapshot: CollectionSnapshot) {
        val record = SnapshotRecord(
            photos = snapshot.photos.map { PhotoRecord.fromDomain(it) },
            exhibitions = snapshot.exhibitions.map { ExhibitionRecord.fromDomain(it) },
            syncedAtMillis = snapshot.syncedAtMillis,
        )
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile ?: File("."), "${file.name}.tmp")
        tmp.writeText(gson.toJson(record), Charsets.UTF_8)
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    fun clear() {
        runCatching { Files.deleteIfExists(file.toPath()) }
    }

    private data class SnapshotRecord(
        val photos: List<PhotoRecord>? = null,
        val exhibitions: List<ExhibitionRecord>? = null,
        val syncedAtMillis: Long? = null,
    )

    private data class LabelRecord(
        val name: String? = null,
        val fromAi: Boolean? = null,
        val score: Float? = null,
        val confirmed: Boolean? = null,
    ) {
        fun toDomainOrNull(): Label? {
            val n = name?.trim().orEmpty()
            if (n.isEmpty()) return null
            val ai = fromAi ?: false
            return Label(
                name = n,
                fromAi = ai,
                score = score,
                confirmed = confirmed ?: !ai,
            )
        }

        companion object {
            fun fromDomain(label: Label) = LabelRecord(
                name = label.name,
                fromAi = label.fromAi,
                score = label.score,
                confirmed = label.confirmed,
            )
        }
    }

    private data class PhotoRecord(
        val id: String? = null,
        val uri: String? = null,
        val thumbnailUri: String? = null,
        val width: Int? = null,
        val height: Int? = null,
        val title: String? = null,
        val description: String? = null,
        val memory: String? = null,
        val location: String? = null,
        val labels: List<LabelRecord>? = null,
        val exhibitionIds: List<String>? = null,
        val position: Int? = null,
    ) {
        fun toDomainOrNull(): Photo? {
            val photoId = id?.takeIf { it.isNotBlank() } ?: return null
            val photoUri = uri?.takeIf { it.isNotBlank() } ?: return null
            return Photo(
                id = photoId,
                uri = photoUri,
                width = width ?: 0,
                height = height ?: 0,
                title = title.orEmpty(),
                description = description.orEmpty(),
                memory = memory.orEmpty(),
                labels = labels.orEmpty().mapNotNull { it.toDomainOrNull() },
                exhibitionIds = exhibitionIds.orEmpty(),
                thumbnailUri = thumbnailUri?.takeIf { it.isNotBlank() } ?: photoUri,
                position = position ?: 0,
                location = location.orEmpty(),
            )
        }

        companion object {
            fun fromDomain(photo: Photo) = PhotoRecord(
                id = photo.id,
                uri = photo.uri,
                thumbnailUri = photo.thumbnailUri,
                width = photo.width,
                height = photo.height,
                title = photo.title,
                description = photo.description,
                memory = photo.memory,
                location = photo.location,
                labels = photo.labels.map { LabelRecord.fromDomain(it) },
                exhibitionIds = photo.exhibitionIds,
                position = photo.position,
            )
        }
    }

    private data class ExhibitionRecord(
        val id: String? = null,
        val name: String? = null,
        val description: String? = null,
        val photoIds: List<String>? = null,
    ) {
        fun toDomainOrNull(): Exhibition? {
            val exId = id?.takeIf { it.isNotBlank() } ?: return null
            val exName = name?.takeIf { it.isNotBlank() } ?: return null
            return Exhibition(
                id = exId,
                name = exName,
                description = description.orEmpty(),
                photoIds = photoIds.orEmpty(),
            )
        }

        companion object {
            fun fromDomain(exhibition: Exhibition) = ExhibitionRecord(
                id = exhibition.id,
                name = exhibition.name,
                description = exhibition.description,
                photoIds = exhibition.photoIds,
            )
        }
    }
}
