package pt.ipleiria.museuvirtual.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import pt.ipleiria.museuvirtual.BuildConfig
import pt.ipleiria.museuvirtual.domain.AiPrediction
import pt.ipleiria.museuvirtual.domain.CardRules
import pt.ipleiria.museuvirtual.domain.CommandStatus
import pt.ipleiria.museuvirtual.domain.Device
import pt.ipleiria.museuvirtual.domain.Exhibition
import pt.ipleiria.museuvirtual.domain.GpsCoordinates
import pt.ipleiria.museuvirtual.domain.Label
import pt.ipleiria.museuvirtual.domain.NetworkErrors
import pt.ipleiria.museuvirtual.domain.Photo
import retrofit2.HttpException
import java.io.IOException
import java.util.Locale
import java.util.UUID

/** Fonte das fotografias e exposições. A UI só conhece isto: trocar o fake pela API + cache (T046/T047) não mexe nos ecrãs. */
interface PhotoRepository {
    val photos: StateFlow<List<Photo>>
    val exhibitions: StateFlow<List<Exhibition>>
    val devices: StateFlow<List<Device>>
    val isOffline: StateFlow<Boolean> get() = AlwaysOnlineFlow

    /** Atualiza a coleção a partir da API apenas quando a cache expirou ou `force = true` (T047). */
    suspend fun refresh(force: Boolean = false) {}

    /** Fotografias escolhidas no telemóvel, ainda sem ficha. Faz upload multipart real quando configurado e devolve os ids novos (T065). */
    suspend fun add(
        picked: List<PickedPhoto>,
        onProgress: (UploadProgress) -> Unit = {},
    ): List<String>

    /** Cria uma nova exposição (ou devolve a existente se o nome já existir) para o utilizador associar fotografias. */
    suspend fun createExhibition(name: String, description: String = ""): Exhibition

    /** Renomeia e/ou atualiza a descrição de uma exposição existente (`PATCH /exhibitions/{id}`, T087). */
    suspend fun updateExhibition(id: String, name: String, description: String? = null): Exhibition

    /** Apaga uma exposição (`DELETE /exhibitions/{id}`) mantendo todas as fotografias na coleção sem duplicar nem apagar ficheiros (T087). */
    suspend fun deleteExhibition(id: String)

    /** Associa ou desassocia uma fotografia existente a uma exposição por ID (`PUT`/`DELETE /exhibitions/{id}/photos/{photoId}`), sem duplicar ficheiros (T087). */
    suspend fun setExhibitionPhotoMembership(exhibitionId: String, photoId: String, included: Boolean)

    /** Reorganiza a ordem lógica da coleção (`PUT /photos/order`) mantendo-a estável após reinício (T088). */
    suspend fun reorderCollection(orderedPhotoIds: List<String>)

    /** Reorganiza a posição lógica dos slots (`position = 0..N-1`) das fotografias numa exposição (`PUT /exhibitions/{id}/photos/{photoId}`, T088). */
    suspend fun reorderExhibitionPhotos(exhibitionId: String, orderedPhotoIds: List<String>)

    suspend fun saveCard(
        id: String,
        title: String,
        description: String,
        memory: String,
        labels: List<Label>,
        exhibitionIds: List<String>,
        location: String = "",
    )

    suspend fun delete(id: String)

    /**
     * Inicia `POST /photos/{id}/analyze`, recebe `taskId` e consulta `GET /analysis/{taskId}` até concluir (`done`) ou falhar (`failed`) (T066).
     */
    suspend fun analyzePhoto(
        photoId: String,
        onStatus: (taskId: String, status: String) -> Unit = { _, _ -> },
    ): AiPrediction

    /** Pede ao servidor o estado atual dos dispositivos (T113). */
    suspend fun refreshZone() {}

    /** Envia o estado pretendido e espera pela confirmação do dispositivo; só aí `devices` muda (T114). */
    suspend fun setDeviceState(id: String, desired: Map<String, Any>): CommandStatus

    suspend fun setDevicePower(id: String, on: Boolean): CommandStatus = setDeviceState(id, mapOf("on" to on))

    /** Limpa fotografias locais e repõe exposições predefinidas (ecrã Definições, T016). */
    suspend fun clearLocalData() {}
}

data class PickedPhoto(
    val uri: String,
    val width: Int,
    val height: Int,
    val gpsCoordinates: GpsCoordinates? = null,
)

private val AlwaysOnlineFlow: StateFlow<Boolean> = MutableStateFlow(false)

internal val DEFAULT_EXHIBITIONS = listOf(
    Exhibition("ex-ferias", "Férias", "Viagens e passeios", emptyList()),
    Exhibition("ex-familia", "Família", "Momentos em família", emptyList()),
)

internal val DEFAULT_DEVICES = listOf(
    Device("dev-sensor-1", "sensor", "Sensor de temperatura (Sala 1)", online = true, lastSeen = "2026-12-02T14:30:00Z", temperatureC = 21.6),
    Device("dev-light-1", "light", "Iluminação da galeria", online = true, lastSeen = "2026-12-02T14:30:00Z", isOn = true, brightness = 80, colorTemperature = 4000),
    Device("dev-fan-1", "fan", "Ventoinha da zona física", online = false, lastSeen = "2026-12-02T14:10:00Z", isOn = false),
)

/** Implementação em memória usada em testes unitários rápidos e previews sem Context. */
class FakePhotoRepository : PhotoRepository {
    private val _photos = MutableStateFlow<List<Photo>>(emptyList())
    private val _exhibitions = MutableStateFlow(DEFAULT_EXHIBITIONS)
    private val _devices = MutableStateFlow(DEFAULT_DEVICES)
    override val photos = _photos.asStateFlow()
    override val exhibitions = _exhibitions.asStateFlow()
    override val devices = _devices.asStateFlow()

    override suspend fun add(
        picked: List<PickedPhoto>,
        onProgress: (UploadProgress) -> Unit,
    ): List<String> {
        val total = picked.size
        val new = picked.mapIndexed { idx, p ->
            currentCoroutineContext().ensureActive()
            onProgress(UploadProgress(idx + 1, total, 0L, 1L))
            val photo = Photo(UUID.randomUUID().toString(), p.uri, p.width, p.height, "", "", "", emptyList(), emptyList())
            onProgress(UploadProgress(idx + 1, total, 1L, 1L))
            photo
        }
        _photos.update { new + it }
        return new.map { it.id }
    }

    override suspend fun createExhibition(name: String, description: String): Exhibition {
        val trimmed = name.trim().take(CardRules.EXHIBITION_MAX)
        require(trimmed.isNotEmpty()) { "O nome da exposição é obrigatório." }
        _exhibitions.value.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }?.let { return it }
        val created = Exhibition(UUID.randomUUID().toString(), trimmed, description.trim(), emptyList())
        _exhibitions.update { it + created }
        return created
    }

    override suspend fun updateExhibition(id: String, name: String, description: String?): Exhibition {
        val trimmed = name.trim().take(CardRules.EXHIBITION_MAX)
        require(trimmed.isNotEmpty()) { "O nome da exposição é obrigatório." }
        val current = _exhibitions.value.firstOrNull { it.id == id }
            ?: throw IOException("Exposição não encontrada.")
        val updated = current.copy(
            name = trimmed,
            description = description?.trim() ?: current.description,
        )
        _exhibitions.update { list -> list.map { if (it.id == id) updated else it } }
        return updated
    }

    override suspend fun deleteExhibition(id: String) {
        _exhibitions.update { list -> list.filterNot { it.id == id } }
        _photos.update { list ->
            list.map { p -> if (id in p.exhibitionIds) p.copy(exhibitionIds = p.exhibitionIds - id) else p }
        }
    }

    override suspend fun setExhibitionPhotoMembership(exhibitionId: String, photoId: String, included: Boolean) {
        _exhibitions.update { list ->
            list.map { ex ->
                if (ex.id != exhibitionId) {
                    ex
                } else {
                    val nextIds = if (included) (ex.photoIds + photoId).distinct() else ex.photoIds - photoId
                    ex.copy(photoIds = nextIds)
                }
            }
        }
        _photos.update { list ->
            list.map { p ->
                if (p.id != photoId) {
                    p
                } else {
                    val nextExIds = if (included) (p.exhibitionIds + exhibitionId).distinct() else p.exhibitionIds - exhibitionId
                    p.copy(exhibitionIds = nextExIds)
                }
            }
        }
    }

    override suspend fun reorderCollection(orderedPhotoIds: List<String>) {
        _photos.update { current -> applyPhotoOrder(current, orderedPhotoIds) }
    }

    override suspend fun reorderExhibitionPhotos(exhibitionId: String, orderedPhotoIds: List<String>) {
        _exhibitions.update { list ->
            list.map { ex ->
                if (ex.id != exhibitionId) {
                    ex
                } else {
                    val existingSet = ex.photoIds.toSet()
                    val reordered = orderedPhotoIds.distinct().filter { it in existingSet } +
                        ex.photoIds.filter { it !in orderedPhotoIds }
                    ex.copy(photoIds = reordered)
                }
            }
        }
    }

    override suspend fun saveCard(
        id: String, title: String, description: String, memory: String, labels: List<Label>, exhibitionIds: List<String>, location: String,
    ) {
        val validationErrors = CardRules.validate(title, labels, description = description, memory = memory, location = location)
        require(validationErrors.isEmpty()) { validationErrors.values.first() }
        val confirmedLabels = labels.filter { it.confirmed }.map { it.copy(name = it.name.trim()) }
        val cleanExhibitionIds = exhibitionIds.distinct()
        _photos.update { list ->
            list.map {
                if (it.id == id) {
                    it.copy(
                        title = title.trim(),
                        description = description.trim(),
                        memory = memory.trim(),
                        location = location.trim(),
                        labels = confirmedLabels,
                        exhibitionIds = cleanExhibitionIds,
                    )
                } else {
                    it
                }
            }
        }
        _exhibitions.update { list -> updateExhibitionMembership(list, id, cleanExhibitionIds) }
    }

    override suspend fun delete(id: String) {
        _photos.update { list -> list.filterNot { it.id == id } }
        _exhibitions.update { list -> list.map { it.copy(photoIds = it.photoIds - id) } }
    }

    override suspend fun analyzePhoto(
        photoId: String,
        onStatus: (taskId: String, status: String) -> Unit,
    ): AiPrediction {
        val taskId = "fake-task-$photoId"
        onStatus(taskId, "pending")
        onStatus(taskId, "running")
        val modelVer = "mobilenetv2-fake"
        val suggested = listOf(
            Label("Paisagem", fromAi = true, score = 0.89f, confirmed = false, modelVersion = modelVer),
            Label("Natureza", fromAi = true, score = 0.74f, confirmed = false, modelVersion = modelVer),
        )
        onStatus(taskId, "done")
        return AiPrediction(taskId = taskId, labels = suggested, modelVersion = modelVer)
    }

    override suspend fun setDeviceState(id: String, desired: Map<String, Any>): CommandStatus {
        if (_devices.value.none { it.id == id && it.online && it.kind != "sensor" }) return CommandStatus.FAILED
        _devices.update { list -> list.map { if (it.id == id) it.withDesired(desired) else it } }
        return CommandStatus.CONFIRMED
    }

    override suspend fun clearLocalData() {
        _photos.value = emptyList()
        _exhibitions.value = DEFAULT_EXHIBITIONS
        _devices.value = DEFAULT_DEVICES
    }
}

/** Dados fictícios: aplica logo o pedido, com cor e branco a excluírem-se como na lâmpada. */
private fun Device.withDesired(desired: Map<String, Any>): Device {
    val color = desired["color"] as? String
    val white = desired["colorTemperature"] as? Int
    return copy(
        isOn = desired["on"] as? Boolean ?: isOn,
        brightness = desired["brightness"] as? Int ?: brightness,
        color = if (white != null) null else color ?: this.color,
        colorTemperature = if (color != null) null else white ?: colorTemperature,
    )
}

/**
 * Repositório com cache local simples em disco e deduplicação temporal de chamadas à API (T047).
 * - Arranca de imediato a partir de `LocalCollectionCache` (sem esperar pela rede).
 * - Evita repetir `GET /photos` e `GET /exhibitions` enquanto os dados em cache estiverem frescos (`ttlMillis`).
 * - Preserva rascunhos locais (`content://`) e fichas entre reinícios da app, sem fila offline complexa.
 */
class CachedPhotoRepository(
    private val cache: LocalCollectionCache,
    private val api: MuseuApi? = null,
    private val streamOpener: PhotoStreamOpener? = null,
    private val baseUrl: String = BuildConfig.API_BASE_URL,
    private val ttlMillis: Long = DEFAULT_CACHE_TTL_MS,
    private val pollIntervalMillis: Long = DEFAULT_ANALYSIS_POLL_MS,
    private val maxPollAttempts: Int = DEFAULT_ANALYSIS_MAX_POLLS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PhotoRepository {
    private val initial = cache.read()
    private var lastSyncedAtMillis: Long = initial?.syncedAtMillis ?: 0L
    private val _photos = MutableStateFlow(initial?.photos.orEmpty())
    private val _exhibitions = MutableStateFlow(
        initial?.exhibitions?.takeIf { it.isNotEmpty() } ?: DEFAULT_EXHIBITIONS,
    )
    private val _devices = MutableStateFlow(emptyList<Device>())
    private val _isOffline = MutableStateFlow(false)
    private val mutex = Mutex()

    override val photos: StateFlow<List<Photo>> = _photos.asStateFlow()
    override val exhibitions: StateFlow<List<Exhibition>> = _exhibitions.asStateFlow()
    override val devices: StateFlow<List<Device>> = _devices.asStateFlow()
    override val isOffline: StateFlow<Boolean> = _isOffline.asStateFlow()

    override suspend fun refresh(force: Boolean) {
        val remote = api ?: return
        mutex.withLock {
            val now = clock()
            if (!force && lastSyncedAtMillis > 0L && (now - lastSyncedAtMillis) < ttlMillis) {
                return
            }
            try {
                val (remotePhotos, remoteExhibitions, remoteDevices) = withContext(ioDispatcher) {
                    val photosDto = remote.listPhotos()
                    val exhibitionsDto = remote.listExhibitions()
                    val devicesDto = runCatching { fetchDevices(remote) }.getOrNull()
                    Triple(
                        photosDto.map { it.toDomain(baseUrl) },
                        exhibitionsDto.map { it.toDomain() },
                        devicesDto,
                    )
                }
                val remotePhotoIds = remotePhotos.mapTo(HashSet()) { it.id }
                val localDrafts = _photos.value.filter { it.id !in remotePhotoIds && it.uri.startsWith("content:") }
                val mergedPhotos = localDrafts + remotePhotos

                val remoteExhibitionIds = remoteExhibitions.mapTo(HashSet()) { it.id }
                val localOnlyExhibitions = _exhibitions.value.filter { it.id !in remoteExhibitionIds && !isValidUuid(it.id) }
                val mergedExhibitions = if (remoteExhibitions.isNotEmpty()) {
                    remoteExhibitions + localOnlyExhibitions.filter { local ->
                        remoteExhibitions.none { it.name.equals(local.name, ignoreCase = true) }
                    }
                } else {
                    localOnlyExhibitions
                }

                lastSyncedAtMillis = clock()
                _isOffline.value = false
                _photos.value = mergedPhotos
                _exhibitions.value = mergedExhibitions
                if (remoteDevices != null) _devices.value = remoteDevices
                persistSnapshot()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: HttpException) {
                _isOffline.value = false
            } catch (e: Exception) {
                // Sem backend acessível (ex.: modo offline/emulador): sinaliza estado sem rede e mantém a cache existente.
                if (NetworkErrors.isOffline(e) || e is IOException) {
                    _isOffline.value = true
                }
            }
        }
    }

    override suspend fun add(
        picked: List<PickedPhoto>,
        onProgress: (UploadProgress) -> Unit,
    ): List<String> {
        if (picked.isEmpty()) return emptyList()
        val remote = api
        val opener = streamOpener
        if (remote == null || opener == null) {
            return mutex.withLock {
                val created = picked.map {
                    Photo(UUID.randomUUID().toString(), it.uri, it.width, it.height, "", "", "", emptyList(), emptyList())
                }
                _photos.update { created + it }
                persistSnapshot()
                created.map { it.id }
            }
        }

        val totalFiles = picked.size
        val uploaded = mutableListOf<Photo>()
        for ((index, item) in picked.withIndex()) {
            val callerContext = currentCoroutineContext()
            callerContext.ensureActive()
            val fileIndex = index + 1
            val uploadedPhoto = try {
                withContext(ioDispatcher) {
                    val payload = opener.open(item.uri)
                    onProgress(UploadProgress(fileIndex, totalFiles, 0L, payload.contentLength))
                    val part = payload.toMultipartPart(
                        isCancelled = { !callerContext.isActive || !isActive || Thread.currentThread().isInterrupted },
                        onBytesSent = { sent, total ->
                            onProgress(UploadProgress(fileIndex, totalFiles, sent, total))
                        },
                    )
                    val dto = remote.uploadPhoto(part)
                    dto.toDomain(baseUrl)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (he: HttpException) {
                if (!callerContext.isActive) throw CancellationException("Upload cancelado", he)
                _isOffline.value = false
                throw IOException(httpUploadErrorMessage(he.code()), he)
            } catch (ioe: IOException) {
                if (!callerContext.isActive) throw CancellationException("Upload cancelado", ioe)
                _isOffline.value = true
                throw IOException(NetworkErrors.toUserMessage(ioe, "Não foi possível enviar a fotografia."), ioe)
            }

            _isOffline.value = false
            mutex.withLock {
                _photos.update { current ->
                    listOf(uploadedPhoto) + current.filterNot { it.id == uploadedPhoto.id }
                }
                persistSnapshot()
            }
            uploaded += uploadedPhoto
        }
        return uploaded.map { it.id }
    }

    override suspend fun createExhibition(name: String, description: String): Exhibition {
        val trimmed = name.trim().take(CardRules.EXHIBITION_MAX)
        require(trimmed.isNotEmpty()) { "O nome da exposição é obrigatório." }
        val trimmedDesc = description.trim()

        val existing = _exhibitions.value.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
        val remote = api
        if (existing != null && (remote == null || isValidUuid(existing.id))) {
            return existing
        }

        if (remote != null) {
            try {
                val createdRemote = withContext(ioDispatcher) {
                    remote.createExhibition(ExhibitionInDto(name = trimmed, description = trimmedDesc.ifEmpty { null }))
                        .toDomain()
                }
                mutex.withLock {
                    _exhibitions.update { list ->
                        if (existing != null) {
                            list.map { if (it.id == existing.id) createdRemote.copy(photoIds = (createdRemote.photoIds + existing.photoIds).distinct()) else it }
                        } else {
                            list.filterNot { it.id == createdRemote.id } + createdRemote
                        }
                    }
                    if (existing != null) {
                        _photos.update { photosList ->
                            photosList.map { p ->
                                if (existing.id in p.exhibitionIds) {
                                    p.copy(exhibitionIds = (p.exhibitionIds - existing.id + createdRemote.id).distinct())
                                } else {
                                    p
                                }
                            }
                        }
                    }
                    persistSnapshot()
                }
                _isOffline.value = false
                return createdRemote
            } catch (ce: CancellationException) {
                throw ce
            } catch (he: HttpException) {
                _isOffline.value = false
                if (existing != null) return existing
            } catch (e: Exception) {
                // Em modo sem rede, permite continuar localmente e sincronizar quando houver backend.
                if (NetworkErrors.isOffline(e) || e is IOException) _isOffline.value = true
                if (existing != null) return existing
            }
        }

        return mutex.withLock {
            _exhibitions.value.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }?.let { return@withLock it }
            val created = Exhibition(UUID.randomUUID().toString(), trimmed, trimmedDesc, emptyList())
            _exhibitions.update { it + created }
            persistSnapshot()
            created
        }
    }

    override suspend fun updateExhibition(id: String, name: String, description: String?): Exhibition {
        val trimmed = name.trim().take(CardRules.EXHIBITION_MAX)
        require(trimmed.isNotEmpty()) { "O nome da exposição é obrigatório." }
        val existing = _exhibitions.value.firstOrNull { it.id == id }
            ?: throw IOException("Exposição não encontrada.")
        val nextDescription = description?.trim() ?: existing.description
        val remote = api

        if (remote != null) {
            try {
                val updatedRemote = withContext(ioDispatcher) {
                    if (isValidUuid(id)) {
                        remote.updateExhibition(
                            id = id,
                            body = ExhibitionUpdateDto(name = trimmed, description = nextDescription.ifEmpty { null }),
                        ).toDomain()
                    } else {
                        // Exposição predefinida local ainda não materializada no servidor: cria-a com o novo nome e migra referências.
                        remote.createExhibition(
                            ExhibitionInDto(name = trimmed, description = nextDescription.ifEmpty { null }),
                        ).toDomain()
                    }
                }
                val finalEx = updatedRemote.copy(photoIds = (updatedRemote.photoIds + existing.photoIds).distinct())
                mutex.withLock {
                    _exhibitions.update { list ->
                        list.map { if (it.id == id) finalEx else it }.distinctBy { it.id }
                    }
                    if (finalEx.id != id) {
                        _photos.update { list ->
                            list.map { p ->
                                if (id in p.exhibitionIds) p.copy(exhibitionIds = (p.exhibitionIds - id + finalEx.id).distinct()) else p
                            }
                        }
                    }
                    lastSyncedAtMillis = clock()
                    _isOffline.value = false
                    persistSnapshot()
                }
                return finalEx
            } catch (ce: CancellationException) {
                throw ce
            } catch (he: HttpException) {
                _isOffline.value = false
                throw IOException(httpExhibitionErrorMessage(he.code()), he)
            } catch (ioe: IOException) {
                _isOffline.value = true
                throw IOException(NetworkErrors.toUserMessage(ioe, "Não foi possível renomear a exposição."), ioe)
            }
        }

        val updatedLocal = existing.copy(name = trimmed, description = nextDescription)
        mutex.withLock {
            _exhibitions.update { list -> list.map { if (it.id == id) updatedLocal else it } }
            persistSnapshot()
        }
        return updatedLocal
    }

    override suspend fun deleteExhibition(id: String) {
        val remote = api
        if (remote != null && isValidUuid(id)) {
            try {
                withContext(ioDispatcher) {
                    remote.deleteExhibition(id)
                }
                _isOffline.value = false
            } catch (ce: CancellationException) {
                throw ce
            } catch (he: HttpException) {
                _isOffline.value = false
                if (he.code() != 404) {
                    throw IOException(httpExhibitionErrorMessage(he.code()), he)
                }
            } catch (ioe: IOException) {
                _isOffline.value = true
                throw IOException(NetworkErrors.toUserMessage(ioe, "Não foi possível apagar a exposição."), ioe)
            }
        }

        mutex.withLock {
            _exhibitions.update { list -> list.filterNot { it.id == id } }
            _photos.update { list ->
                list.map { p -> if (id in p.exhibitionIds) p.copy(exhibitionIds = p.exhibitionIds - id) else p }
            }
            persistSnapshot()
        }
    }

    override suspend fun setExhibitionPhotoMembership(exhibitionId: String, photoId: String, included: Boolean) {
        val currentPhoto = _photos.value.firstOrNull { it.id == photoId }
            ?: throw IOException("Fotografia não encontrada.")
        val currentEx = _exhibitions.value.firstOrNull { it.id == exhibitionId }
            ?: throw IOException("Exposição não encontrada.")
        val remote = api
        val isLocalDraftPhoto = currentPhoto.uri.startsWith("content:")

        if (remote != null && !isLocalDraftPhoto) {
            try {
                val (targetExId, updatedExFromServer) = withContext(ioDispatcher) {
                    // Se a exposição for predefinida local (ex.: "ex-ferias"), garante primeiro o UUID remoto sem duplicar ficheiros.
                    val resolvedEx = if (isValidUuid(exhibitionId)) {
                        currentEx
                    } else {
                        remote.listExhibitions().map { it.toDomain() }
                            .firstOrNull { it.name.equals(currentEx.name, ignoreCase = true) }
                            ?: remote.createExhibition(
                                ExhibitionInDto(
                                    name = currentEx.name,
                                    description = currentEx.description.ifBlank { null },
                                ),
                            ).toDomain()
                    }
                    if (included) {
                        val existingPos = resolvedEx.photoIds.indexOf(photoId).takeIf { it >= 0 }
                        val pos = existingPos ?: resolvedEx.photoIds.size
                        val dto = remote.putExhibitionPhoto(
                            exhibitionId = resolvedEx.id,
                            photoId = photoId,
                            body = PositionInDto(position = pos),
                        )
                        resolvedEx.id to dto.toDomain()
                    } else {
                        try {
                            remote.removeExhibitionPhoto(exhibitionId = resolvedEx.id, photoId = photoId)
                        } catch (he: HttpException) {
                            if (he.code() != 404) throw he
                        }
                        resolvedEx.id to resolvedEx.copy(photoIds = resolvedEx.photoIds - photoId)
                    }
                }

                mutex.withLock {
                    _exhibitions.update { list ->
                        list.map { ex ->
                            when {
                                ex.id == exhibitionId || ex.id == targetExId -> updatedExFromServer
                                else -> ex
                            }
                        }.distinctBy { it.id }
                    }
                    _photos.update { list ->
                        list.map { p ->
                            val remapped = if (targetExId != exhibitionId && exhibitionId in p.exhibitionIds) {
                                (p.exhibitionIds - exhibitionId + targetExId).distinct()
                            } else {
                                p.exhibitionIds
                            }
                            if (p.id != photoId) {
                                if (remapped != p.exhibitionIds) p.copy(exhibitionIds = remapped) else p
                            } else {
                                val nextIds = if (included) (remapped + targetExId).distinct() else remapped - targetExId - exhibitionId
                                p.copy(exhibitionIds = nextIds)
                            }
                        }
                    }
                    lastSyncedAtMillis = clock()
                    _isOffline.value = false
                    persistSnapshot()
                }
                return
            } catch (ce: CancellationException) {
                throw ce
            } catch (he: HttpException) {
                _isOffline.value = false
                throw IOException(httpExhibitionErrorMessage(he.code()), he)
            } catch (ioe: IOException) {
                _isOffline.value = true
                throw IOException(NetworkErrors.toUserMessage(ioe, "Não foi possível atualizar as fotografias da exposição."), ioe)
            }
        }

        mutex.withLock {
            _exhibitions.update { list ->
                list.map { ex ->
                    if (ex.id != exhibitionId) {
                        ex
                    } else {
                        val nextIds = if (included) (ex.photoIds + photoId).distinct() else ex.photoIds - photoId
                        ex.copy(photoIds = nextIds)
                    }
                }
            }
            _photos.update { list ->
                list.map { p ->
                    if (p.id != photoId) {
                        p
                    } else {
                        val nextIds = if (included) (p.exhibitionIds + exhibitionId).distinct() else p.exhibitionIds - exhibitionId
                        p.copy(exhibitionIds = nextIds)
                    }
                }
            }
            persistSnapshot()
        }
    }

    override suspend fun reorderCollection(orderedPhotoIds: List<String>) {
        val currentPhotos = _photos.value
        if (currentPhotos.size <= 1) return

        val reorderedLocal = applyPhotoOrder(currentPhotos, orderedPhotoIds)
        val remoteIds = reorderedLocal
            .filter { !it.uri.startsWith("content:") && isValidUuid(it.id) }
            .map { it.id }

        val remote = api
        if (remote != null && remoteIds.isNotEmpty()) {
            try {
                val remoteOrderedDtos = withContext(ioDispatcher) {
                    remote.reorderPhotos(PhotoOrderInDto(photoIds = remoteIds))
                }
                val remoteById = remoteOrderedDtos.associate { dto -> dto.id to dto.toDomain(baseUrl) }
                val finalPhotos = reorderedLocal.mapIndexed { idx, p ->
                    (remoteById[p.id] ?: p).copy(position = idx)
                }
                mutex.withLock {
                    _photos.value = finalPhotos
                    lastSyncedAtMillis = clock()
                    _isOffline.value = false
                    persistSnapshot()
                }
                return
            } catch (ce: CancellationException) {
                throw ce
            } catch (he: HttpException) {
                _isOffline.value = false
                throw IOException("Erro do servidor ao gravar a ordem da coleção (HTTP ${he.code()}).", he)
            } catch (ioe: IOException) {
                _isOffline.value = true
                throw IOException(NetworkErrors.toUserMessage(ioe, "Não foi possível gravar a ordem da coleção."), ioe)
            }
        }

        mutex.withLock {
            _photos.value = reorderedLocal
            persistSnapshot()
        }
    }

    override suspend fun reorderExhibitionPhotos(exhibitionId: String, orderedPhotoIds: List<String>) {
        val currentEx = _exhibitions.value.firstOrNull { it.id == exhibitionId }
            ?: throw IOException("Exposição não encontrada.")
        val existingSet = currentEx.photoIds.toSet()
        val finalOrder = orderedPhotoIds.distinct().filter { it in existingSet } +
            currentEx.photoIds.filter { it !in orderedPhotoIds }
        if (finalOrder == currentEx.photoIds) return

        val remote = api
        val photosById = _photos.value.associateBy { it.id }
        val remoteEligibleIds = finalOrder.filter { pid ->
            val p = photosById[pid]
            isValidUuid(pid) && (p == null || !p.uri.startsWith("content:"))
        }

        if (remote != null && remoteEligibleIds.isNotEmpty()) {
            try {
                val (resolvedExId, latestDto) = withContext(ioDispatcher) {
                    val targetEx = if (isValidUuid(exhibitionId)) {
                        currentEx
                    } else {
                        remote.listExhibitions().map { it.toDomain() }
                            .firstOrNull { it.name.equals(currentEx.name, ignoreCase = true) }
                            ?: remote.createExhibition(
                                ExhibitionInDto(
                                    name = currentEx.name,
                                    description = currentEx.description.ifBlank { null },
                                ),
                            ).toDomain()
                    }
                    var lastUpdated: ExhibitionDto? = null
                    remoteEligibleIds.forEachIndexed { slotIndex, pid ->
                        lastUpdated = remote.putExhibitionPhoto(
                            exhibitionId = targetEx.id,
                            photoId = pid,
                            body = PositionInDto(position = slotIndex),
                        )
                    }
                    targetEx.id to lastUpdated
                }

                val updatedDomainEx = latestDto?.toDomain()?.let { serverEx ->
                    val localOnly = finalOrder.filter { it !in serverEx.photoIds }
                    serverEx.copy(photoIds = serverEx.photoIds + localOnly)
                } ?: currentEx.copy(id = resolvedExId, photoIds = finalOrder)

                mutex.withLock {
                    _exhibitions.update { list ->
                        list.map { if (it.id == exhibitionId || it.id == resolvedExId) updatedDomainEx else it }
                            .distinctBy { it.id }
                    }
                    if (resolvedExId != exhibitionId) {
                        _photos.update { list ->
                            list.map { p ->
                                if (exhibitionId in p.exhibitionIds) {
                                    p.copy(exhibitionIds = (p.exhibitionIds - exhibitionId + resolvedExId).distinct())
                                } else {
                                    p
                                }
                            }
                        }
                    }
                    lastSyncedAtMillis = clock()
                    _isOffline.value = false
                    persistSnapshot()
                }
                return
            } catch (ce: CancellationException) {
                throw ce
            } catch (he: HttpException) {
                _isOffline.value = false
                throw IOException(httpExhibitionErrorMessage(he.code()), he)
            } catch (ioe: IOException) {
                _isOffline.value = true
                throw IOException(NetworkErrors.toUserMessage(ioe, "Não foi possível gravar a ordem dos slots."), ioe)
            }
        }

        mutex.withLock {
            _exhibitions.update { list ->
                list.map { if (it.id == exhibitionId) it.copy(photoIds = finalOrder) else it }
            }
            persistSnapshot()
        }
    }

    override suspend fun saveCard(
        id: String, title: String, description: String, memory: String, labels: List<Label>, exhibitionIds: List<String>, location: String,
    ) {
        val validationErrors = CardRules.validate(title, labels, description = description, memory = memory, location = location)
        require(validationErrors.isEmpty()) { validationErrors.values.first() }

        val cleanTitle = title.trim()
        val cleanDescription = description.trim()
        val cleanMemory = memory.trim()
        val cleanLocation = location.trim()
        val confirmedLabels = labels.filter { it.confirmed }.map { it.copy(name = it.name.trim()) }
        val requestedExhibitionIds = exhibitionIds.distinct()

        val currentPhoto = _photos.value.firstOrNull { it.id == id }
        val remote = api
        val isLocalDraft = currentPhoto == null || currentPhoto.uri.startsWith("content:")

        if (remote == null || isLocalDraft) {
            mutex.withLock {
                _photos.update { list ->
                    list.map {
                        if (it.id == id) {
                            it.copy(
                                title = cleanTitle,
                                description = cleanDescription,
                                memory = cleanMemory,
                                location = cleanLocation,
                                labels = confirmedLabels,
                                exhibitionIds = requestedExhibitionIds,
                            )
                        } else {
                            it
                        }
                    }
                }
                _exhibitions.update { list -> updateExhibitionMembership(list, id, requestedExhibitionIds) }
                persistSnapshot()
            }
            return
        }

        try {
            val (savedDomainPhoto, syncedExhibitions, finalExhibitionIds) = withContext(ioDispatcher) {
                var exhibitionsSnapshot = _exhibitions.value
                val idRemapping = mutableMapOf<String, String>()

                // 1) Se alguma exposição escolhida for predefinida/local (ex.: "ex-ferias") ainda sem UUID no servidor, cria-a/resolve-a primeiro.
                val resolvedTargetIds = mutableListOf<String>()
                var remoteExCache: List<Exhibition>? = null
                for (exId in requestedExhibitionIds) {
                    val localEx = exhibitionsSnapshot.firstOrNull { it.id == exId }
                    if (isValidUuid(exId)) {
                        resolvedTargetIds += exId
                    } else if (localEx != null) {
                        val remoteList = remoteExCache ?: remote.listExhibitions().map { it.toDomain() }.also { remoteExCache = it }
                        val matched = remoteList.firstOrNull { it.name.equals(localEx.name, ignoreCase = true) }
                            ?: remote.createExhibition(
                                ExhibitionInDto(
                                    name = localEx.name,
                                    description = localEx.description.ifBlank { null },
                                ),
                            ).toDomain().also { created -> remoteExCache = remoteList + created }
                        idRemapping[exId] = matched.id
                        resolvedTargetIds += matched.id
                        exhibitionsSnapshot = exhibitionsSnapshot.map {
                            if (it.id == exId) matched.copy(photoIds = (matched.photoIds + it.photoIds).distinct()) else it
                        }
                    }
                }
                val distinctTargetIds = resolvedTargetIds.distinct()

                // 2) PATCH /photos/{id} com título, descrição, memória, localização e etiquetas confirmadas.
                val patchedDto = remote.updatePhoto(
                    id = id,
                    body = PhotoUpdateDto(
                        title = cleanTitle,
                        description = cleanDescription,
                        memory = cleanMemory,
                        location = cleanLocation,
                        labels = confirmedLabels.map { it.toDto() },
                    ),
                )

                val previousRemoteIds = patchedDto.exhibitionIds.toSet()
                val targetSet = distinctTargetIds.toSet()
                val toAdd = distinctTargetIds.filter { it !in previousRemoteIds }
                val toRemove = previousRemoteIds.filter { it !in targetSet }

                // 3) Associa novas exposições mantendo a posição existente ou acrescentando no fim (`position` determinístico).
                val updatedExById = mutableMapOf<String, Exhibition>()
                for (targetExId in toAdd) {
                    val currentEx = exhibitionsSnapshot.firstOrNull { it.id == targetExId }
                    val existingIdx = currentEx?.photoIds?.indexOf(id)?.takeIf { it >= 0 }
                    val nextPosition = existingIdx ?: (currentEx?.photoIds?.size ?: 0)
                    val updatedExDto = remote.putExhibitionPhoto(
                        exhibitionId = targetExId,
                        photoId = id,
                        body = PositionInDto(position = nextPosition),
                    )
                    updatedExById[targetExId] = updatedExDto.toDomain()
                }

                // 4) Desassocia exposições removidas (ignora 404 caso já não estivesse associada).
                for (removedExId in toRemove) {
                    try {
                        remote.removeExhibitionPhoto(exhibitionId = removedExId, photoId = id)
                    } catch (he: HttpException) {
                        if (he.code() != 404) throw he
                    }
                }

                val mergedExList = updateExhibitionMembership(
                    list = exhibitionsSnapshot.map { updatedExById[it.id] ?: it },
                    photoId = id,
                    exhibitionIds = distinctTargetIds,
                )

                val finalPhoto = patchedDto.toDomain(baseUrl).copy(exhibitionIds = distinctTargetIds)
                Triple(finalPhoto, mergedExList to idRemapping, distinctTargetIds)
            }

            val (updatedExhibitions, remappedIds) = syncedExhibitions
            mutex.withLock {
                _photos.update { list ->
                    list.map { p ->
                        when {
                            p.id == id -> savedDomainPhoto
                            remappedIds.isNotEmpty() && p.exhibitionIds.any { it in remappedIds } -> {
                                p.copy(exhibitionIds = p.exhibitionIds.map { remappedIds[it] ?: it }.distinct())
                            }
                            else -> p
                        }
                    }
                }
                _exhibitions.value = updatedExhibitions
                lastSyncedAtMillis = clock()
                _isOffline.value = false
                persistSnapshot()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (he: HttpException) {
            _isOffline.value = false
            throw IOException(httpSaveCardErrorMessage(he.code()), he)
        } catch (ioe: IOException) {
            _isOffline.value = true
            throw IOException(
                NetworkErrors.toUserMessage(
                    ioe,
                    "Não foi possível guardar a ficha. Os dados preenchidos mantêm-se neste ecrã para tentares novamente.",
                ),
                ioe,
            )
        }
    }

    override suspend fun delete(id: String) {
        val current = _photos.value.firstOrNull { it.id == id }
        val remote = api
        val isLocalDraft = current == null || current.uri.startsWith("content:")

        if (remote != null && !isLocalDraft) {
            try {
                withContext(ioDispatcher) {
                    remote.deletePhoto(id)
                }
                _isOffline.value = false
            } catch (ce: CancellationException) {
                throw ce
            } catch (he: HttpException) {
                _isOffline.value = false
                // 404 significa que já foi apagada no servidor; prossegue para limpar a cache local.
                if (he.code() != 404) {
                    throw IOException(httpDeletePhotoErrorMessage(he.code()), he)
                }
            } catch (ioe: IOException) {
                _isOffline.value = true
                throw IOException(NetworkErrors.toUserMessage(ioe, "Não foi possível eliminar a fotografia."), ioe)
            }
        }

        mutex.withLock {
            _photos.update { list -> list.filterNot { it.id == id } }
            _exhibitions.update { list -> list.map { it.copy(photoIds = it.photoIds - id) } }
            persistSnapshot()
        }
    }

    override suspend fun analyzePhoto(
        photoId: String,
        onStatus: (taskId: String, status: String) -> Unit,
    ): AiPrediction {
        val remote = api ?: throw IOException("Serviço de análise da IA indisponível (cliente API não configurado).")
        val existing = _photos.value.firstOrNull { it.id == photoId }
        if (existing != null && existing.uri.startsWith("content:")) {
            throw IOException("Envia primeiro a fotografia para o servidor antes de pedir análise da IA.")
        }

        val initial = try {
            withContext(ioDispatcher) { remote.analyzePhoto(photoId) }.also { _isOffline.value = false }
        } catch (ce: CancellationException) {
            throw ce
        } catch (he: HttpException) {
            _isOffline.value = false
            throw IOException(httpAnalysisErrorMessage(he.code()), he)
        } catch (ioe: IOException) {
            _isOffline.value = true
            throw IOException(
                NetworkErrors.toUserMessage(ioe, "Podes adicionar categorias manualmente ou tentar novamente quando houver rede."),
                ioe,
            )
        }

        val taskId = initial.taskId.trim()
        if (taskId.isEmpty()) {
            throw IOException("Resposta inválida do servidor: taskId em falta.")
        }

        var current = initial
        var attempts = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val status = current.status.lowercase(Locale.ROOT)
            onStatus(taskId, status)
            when (status) {
                "done" -> {
                    val prediction = current.toDomainPrediction()
                    mergePredictedLabelsIntoCache(photoId, prediction.labels)
                    return prediction
                }
                "failed" -> {
                    val reason = current.detail?.takeIf { it.isNotBlank() }
                        ?: "A análise da IA falhou no servidor."
                    throw IOException(reason)
                }
                "pending", "running" -> {
                    if (attempts >= maxPollAttempts) {
                        throw IOException("Tempo limite excedido a aguardar pela análise da IA.")
                    }
                    attempts++
                    delay(pollIntervalMillis)
                    current = try {
                        withContext(ioDispatcher) { remote.getAnalysis(taskId) }.also { _isOffline.value = false }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (he: HttpException) {
                        _isOffline.value = false
                        throw IOException(httpAnalysisErrorMessage(he.code()), he)
                    } catch (ioe: IOException) {
                        _isOffline.value = true
                        throw IOException(
                            NetworkErrors.toUserMessage(ioe, "Não foi possível consultar o estado da análise da IA."),
                            ioe,
                        )
                    }
                }
                else -> throw IOException("Estado de análise desconhecido: ${current.status}")
            }
        }
    }

    private suspend fun mergePredictedLabelsIntoCache(photoId: String, predicted: List<Label>) {
        if (predicted.isEmpty()) return
        mutex.withLock {
            var changed = false
            _photos.update { list ->
                list.map { photo ->
                    if (photo.id != photoId) {
                        photo
                    } else {
                        val merged = mergeLabelsPreservingConfirmed(photo.labels, predicted)
                        if (merged != photo.labels) {
                            changed = true
                            photo.copy(labels = merged)
                        } else {
                            photo
                        }
                    }
                }
            }
            if (changed) persistSnapshot()
        }
    }

    private suspend fun fetchDevices(remote: MuseuApi): List<Device> = remote.listDevices().map { dto ->
        val device = dto.toDomain()
        if (device.kind != "sensor") return@map device
        val reading = try {
            remote.latestReading(device.id)
        } catch (e: HttpException) {
            if (e.code() != 404) throw e
            null  // ainda sem leituras
        }
        device.copy(temperatureC = reading?.value ?: device.temperatureC, readingAt = reading?.measuredAt)
    }

    private suspend fun <T> zoneCall(fallback: String, call: suspend (MuseuApi) -> T): T {
        val remote = api ?: throw IOException("Sem servidor configurado.")
        return try {
            withContext(ioDispatcher) { call(remote) }
        } catch (e: HttpException) {
            throw IOException(httpZoneErrorMessage(e.code()), e)
        } catch (e: IOException) {
            throw IOException(NetworkErrors.toUserMessage(e, fallback), e)
        }
    }

    override suspend fun refreshZone() {
        _devices.value = zoneCall("Os estados mostrados podem estar desatualizados.") { fetchDevices(it) }
    }

    override suspend fun setDeviceState(id: String, desired: Map<String, Any>): CommandStatus {
        val body = CommandInDto(desired, UUID.randomUUID().toString())
        var command = zoneCall("O comando pode não ter chegado.") { it.sendCommand(id, body) }
        var polls = 0
        while (command.toDomainStatus() == CommandStatus.PENDING && polls++ < COMMAND_MAX_POLLS) {
            delay(pollIntervalMillis)
            command = zoneCall("Não foi possível confirmar o comando.") { it.getCommand(command.id) }
        }
        val status = command.toDomainStatus()
        val observed = command.observedState
        if (status == CommandStatus.CONFIRMED && observed?.get("on") is Boolean) {
            _devices.update { list -> list.map { if (it.id == id) it.withObserved(observed) else it } }
        }
        return if (status == CommandStatus.PENDING) CommandStatus.TIMEOUT else status
    }

    override suspend fun clearLocalData() = mutex.withLock {
        lastSyncedAtMillis = 0L
        _isOffline.value = false
        _photos.value = emptyList()
        _exhibitions.value = DEFAULT_EXHIBITIONS
        _devices.value = emptyList()
        withContext(ioDispatcher) { cache.clear() }
    }

    private suspend fun persistSnapshot() {
        val snapshot = CollectionSnapshot(
            photos = _photos.value,
            exhibitions = _exhibitions.value,
            syncedAtMillis = lastSyncedAtMillis,
        )
        withContext(ioDispatcher) {
            cache.write(snapshot)
        }
    }

    companion object {
        const val DEFAULT_CACHE_TTL_MS = 60_000L // 1 minuto sem repetir GET /photos desnecessariamente
        const val DEFAULT_ANALYSIS_POLL_MS = 1_000L
        const val DEFAULT_ANALYSIS_MAX_POLLS = 30
        private const val COMMAND_MAX_POLLS = 35 // o servidor dá o comando por expirado aos 30 s
    }
}

internal fun mergeLabelsPreservingConfirmed(existing: List<Label>, incomingAi: List<Label>): List<Label> {
    val result = existing.toMutableList()
    for (ai in incomingAi) {
        val idx = result.indexOfFirst { it.name.equals(ai.name, ignoreCase = true) }
        if (idx < 0) {
            result += ai
        } else {
            val cur = result[idx]
            // Preserva categorias humanas ou já confirmadas; atualiza apenas candidatas não confirmadas da IA.
            if (cur.fromAi && !cur.confirmed) {
                result[idx] = ai.copy(confirmed = false)
            }
        }
    }
    return result
}

private fun httpAnalysisErrorMessage(code: Int): String = when (code) {
    404 -> "Fotografia ou tarefa de análise não encontrada no servidor."
    503, 504 -> "Serviço de análise da IA temporariamente indisponível."
    else -> "Erro do servidor na análise da IA (HTTP $code)."
}

private fun httpSaveCardErrorMessage(code: Int): String = when (code) {
    404 -> "Fotografia ou exposição não encontrada no servidor."
    409 -> "Conflito de versão ao atualizar a ficha no servidor."
    422 -> "Dados inválidos na ficha (verifica limites de título e categorias)."
    else -> "Erro do servidor ao guardar a ficha (HTTP $code)."
}

private fun httpDeletePhotoErrorMessage(code: Int): String = when (code) {
    401, 403 -> "Sem autorização para eliminar esta fotografia."
    else -> "Erro do servidor ao eliminar a fotografia (HTTP $code)."
}

private fun httpExhibitionErrorMessage(code: Int): String = when (code) {
    401, 403 -> "Sem autorização para alterar esta exposição."
    404 -> "Exposição ou fotografia não encontrada no servidor."
    422 -> "Dados inválidos para a exposição (o nome é obrigatório, até ${CardRules.EXHIBITION_MAX} caracteres)."
    else -> "Erro do servidor ao gerir exposições (HTTP $code)."
}

private fun isValidUuid(value: String): Boolean = try {
    UUID.fromString(value)
    true
} catch (_: IllegalArgumentException) {
    false
}

private fun applyPhotoOrder(current: List<Photo>, orderedPhotoIds: List<String>): List<Photo> {
    val byId = current.associateBy { it.id }
    val seen = HashSet<String>()
    val ordered = mutableListOf<Photo>()
    for (id in orderedPhotoIds) {
        val photo = byId[id] ?: continue
        if (seen.add(id)) ordered += photo
    }
    for (remaining in current) {
        if (seen.add(remaining.id)) ordered += remaining
    }
    return ordered.mapIndexed { idx, p -> p.copy(position = idx) }
}

private fun httpZoneErrorMessage(code: Int): String = when (code) {
    401 -> "Inicia sessão para ver a zona física."
    403 -> "A tua conta não tem permissão para controlar a zona física."
    404 -> "Dispositivo não encontrado no servidor."
    else -> "Erro do servidor na zona física (HTTP $code)."
}

private fun httpUploadErrorMessage(code: Int): String = when (code) {
    413 -> "A imagem excede o tamanho máximo aceite pelo servidor."
    415 -> "Formato de imagem não suportado pelo servidor (usa JPEG, PNG ou WebP)."
    else -> "Erro do servidor ao enviar a fotografia (HTTP $code)."
}

private fun updateExhibitionMembership(
    list: List<Exhibition>,
    photoId: String,
    exhibitionIds: List<String>,
): List<Exhibition> = list.map { e ->
    val has = photoId in e.photoIds
    when {
        e.id in exhibitionIds && !has -> e.copy(photoIds = e.photoIds + photoId)
        e.id !in exhibitionIds && has -> e.copy(photoIds = e.photoIds - photoId)
        else -> e
    }
}
