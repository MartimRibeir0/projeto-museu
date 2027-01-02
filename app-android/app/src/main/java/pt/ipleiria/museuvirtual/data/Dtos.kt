package pt.ipleiria.museuvirtual.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import pt.ipleiria.museuvirtual.BuildConfig
import pt.ipleiria.museuvirtual.domain.AiPrediction
import pt.ipleiria.museuvirtual.domain.CommandStatus
import pt.ipleiria.museuvirtual.domain.Device
import pt.ipleiria.museuvirtual.domain.Exhibition
import pt.ipleiria.museuvirtual.domain.Label
import pt.ipleiria.museuvirtual.domain.Photo

/*
 * DTOs com os mesmos campos (camelCase) que o backend devolve: backend/app/schemas.py.
 * Datas em ISO 8601 UTC (texto), ids UUID (texto). Quando houver cliente HTTP (T046) só muda o Repository.
 */

data class LabelDto(
    val name: String,
    val score: Float? = null,
    val source: String = "human",  // "ai" | "human"
    val modelVersion: String? = null,
    val confirmed: Boolean = false,
)

data class PhotoDto(
    val id: String,
    val title: String?,
    val description: String?,
    val memory: String?,
    val takenAt: String?,
    val location: String?,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val fileUrl: String,
    val thumbnailUrl: String,
    val labels: List<LabelDto>,
    val exhibitionIds: List<String>,
    val position: Int = 0,
    val version: Int,
    val createdAt: String,
    val updatedAt: String,
)

/** Corpo do PATCH /photos/{id}: só os campos não nulos mudam. */
data class PhotoUpdateDto(
    val title: String? = null,
    val description: String? = null,
    val memory: String? = null,
    val location: String? = null,
    val position: Int? = null,
    val labels: List<LabelDto>? = null,
)

/** Corpo do `PUT /photos/order` para gravar a ordem lógica da coleção no servidor (T088). */
data class PhotoOrderInDto(val photoIds: List<String>)

data class ExhibitionInDto(
    val name: String,
    val description: String? = null,
)

/** Corpo do `PATCH /exhibitions/{id}` (`contracts/v1.md` §3, T087). */
data class ExhibitionUpdateDto(
    val name: String? = null,
    val description: String? = null,
)

data class PositionInDto(val position: Int)

data class ExhibitionPhotoDto(val photoId: String, val position: Int)

data class ExhibitionDto(
    val id: String,
    val name: String,
    val description: String?,
    val photos: List<ExhibitionPhotoDto>,
    val createdAt: String,
    val updatedAt: String,
)

data class DeviceDto(
    val id: String,
    val kind: String,
    val name: String,
    val online: Boolean,
    val lastSeen: String?,
    val observedState: Map<String, Any?>?,
)

data class ReadingDto(val value: Double, val unit: String, val measuredAt: String)

/** Estado pretendido explícito (nunca "alternar"); repetir o mesmo `commandId` não cria outro comando. */
data class CommandInDto(val desiredState: Map<String, Any>, val commandId: String)

data class CommandDto(
    val id: String,
    val status: String, // requested | sent | confirmed | failed | timeout
    val observedState: Map<String, Any?>? = null,
)

data class PredictionDto(val labels: List<LabelDto>, val modelVersion: String)

/** Resposta de `POST /photos/{id}/analyze` e `GET /analysis/{taskId}` (contratos/v1.md §3, T066). */
data class AnalysisTaskDto(
    val taskId: String,
    val status: String, // "pending" | "running" | "done" | "failed"
    val labels: List<LabelDto>? = null,
    val modelVersion: String? = null,
    val detail: String? = null,
)

data class HealthDto(val status: String)

// ---- DTO <-> domínio ----

fun LabelDto.toDomain(fallbackModelVersion: String? = null) = Label(
    name = name,
    fromAi = source == "ai",
    score = score,
    confirmed = confirmed || source == "human",
    modelVersion = modelVersion ?: fallbackModelVersion?.takeIf { source == "ai" },
)

fun Label.toDto() = LabelDto(
    name = name,
    score = score,
    source = if (fromAi) "ai" else "human",
    modelVersion = modelVersion,
    confirmed = confirmed,
)

fun AnalysisTaskDto.toDomainPrediction(): AiPrediction {
    val resolvedVersion = modelVersion?.takeIf { it.isNotBlank() }
        ?: labels?.firstNotNullOfOrNull { it.modelVersion?.takeIf(String::isNotBlank) }
    val aiLabels = labels.orEmpty().map { dto ->
        val normalized = if (dto.source.isBlank()) dto.copy(source = "ai") else dto
        normalized.toDomain(fallbackModelVersion = resolvedVersion)
    }
    return AiPrediction(
        taskId = taskId,
        labels = aiLabels,
        modelVersion = resolvedVersion,
    )
}

/** Converte caminhos relativos da API (ex.: `/api/v1/photos/{id}/thumbnail`) em URL absoluto usando `baseUrl`. */
fun resolveApiUrl(url: String, baseUrl: String = BuildConfig.API_BASE_URL): String {
    if (url.isBlank() || "://" in url || url.startsWith("content:") || url.startsWith("file:")) {
        return url
    }
    val normalizedBase = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
    return normalizedBase.toHttpUrlOrNull()?.resolve(url)?.toString() ?: url
}

fun PhotoDto.toDomain(baseUrl: String = BuildConfig.API_BASE_URL): Photo {
    val resolvedFile = resolveApiUrl(fileUrl, baseUrl)
    val resolvedThumb = resolveApiUrl(thumbnailUrl.ifBlank { fileUrl }, baseUrl)
    return Photo(
        id = id,
        uri = resolvedFile,
        width = width,
        height = height,
        title = title.orEmpty(),
        description = description.orEmpty(),
        memory = memory.orEmpty(),
        labels = labels.map { it.toDomain() },
        exhibitionIds = exhibitionIds,
        thumbnailUri = resolvedThumb,
        position = position,
        location = location.orEmpty(),
    )
}

fun ExhibitionDto.toDomain() = Exhibition(id, name, description.orEmpty(), photos.sortedBy { it.position }.map { it.photoId })

fun CommandDto.toDomainStatus(): CommandStatus = when (status) {
    "confirmed" -> CommandStatus.CONFIRMED
    "failed" -> CommandStatus.FAILED
    "timeout" -> CommandStatus.TIMEOUT
    else -> CommandStatus.PENDING
}

fun DeviceDto.toDomain(): Device {
    val temp = (observedState?.get("temperature") as? Number)?.toDouble()
        ?: (observedState?.get("value") as? Number)?.toDouble()
    return Device(
        id = id,
        kind = kind,
        name = name,
        online = online,
        lastSeen = lastSeen,
        temperatureC = temp,
    ).withObserved(observedState)
}

/** Copia para o dispositivo o estado lido no próprio dispositivo (contracts/v1.md §3). */
fun Device.withObserved(state: Map<String, Any?>?): Device = copy(
    isOn = state?.get("on") as? Boolean,
    brightness = (state?.get("brightness") as? Number)?.toInt(),
    color = state?.get("color") as? String,
    colorTemperature = (state?.get("colorTemperature") as? Number)?.toInt(),
)
