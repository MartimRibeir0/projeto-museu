package pt.ipleiria.museuvirtual.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import pt.ipleiria.museuvirtual.BuildConfig
import pt.ipleiria.museuvirtual.domain.CardRules
import pt.ipleiria.museuvirtual.domain.Exhibition
import pt.ipleiria.museuvirtual.domain.Label
import pt.ipleiria.museuvirtual.domain.Photo
import java.util.UUID

/** Fonte das fotografias e exposições. A UI só conhece isto: trocar o fake pela API + cache (T046/T047) não mexe nos ecrãs. */
interface PhotoRepository {
    val photos: StateFlow<List<Photo>>
    val exhibitions: StateFlow<List<Exhibition>>

    /** Atualiza a coleção a partir da API apenas quando a cache expirou ou `force = true` (T047). */
    suspend fun refresh(force: Boolean = false) {}

    /** Fotografias escolhidas no telemóvel, ainda sem ficha. Devolve os ids novos. */
    suspend fun add(picked: List<PickedPhoto>): List<String>

    /** Cria uma nova exposição (ou devolve a existente se o nome já existir) para o utilizador associar fotografias. */
    suspend fun createExhibition(name: String, description: String = ""): Exhibition

    suspend fun saveCard(id: String, title: String, description: String, memory: String, labels: List<Label>, exhibitionIds: List<String>)

    suspend fun delete(id: String)
}

data class PickedPhoto(val uri: String, val width: Int, val height: Int)

internal val DEFAULT_EXHIBITIONS = listOf(
    Exhibition("ex-ferias", "Férias", "Viagens e passeios", emptyList()),
    Exhibition("ex-familia", "Família", "Momentos em família", emptyList()),
)

/** Implementação em memória usada em testes unitários rápidos e previews sem Context. */
class FakePhotoRepository : PhotoRepository {
    private val _photos = MutableStateFlow<List<Photo>>(emptyList())
    private val _exhibitions = MutableStateFlow(DEFAULT_EXHIBITIONS)
    override val photos = _photos.asStateFlow()
    override val exhibitions = _exhibitions.asStateFlow()

    override suspend fun add(picked: List<PickedPhoto>): List<String> {
        val new = picked.map { Photo(UUID.randomUUID().toString(), it.uri, it.width, it.height, "", "", "", emptyList(), emptyList()) }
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

    override suspend fun saveCard(
        id: String, title: String, description: String, memory: String, labels: List<Label>, exhibitionIds: List<String>,
    ) {
        _photos.update { list ->
            list.map { if (it.id == id) it.copy(title = title.trim(), description = description.trim(), memory = memory.trim(), labels = labels, exhibitionIds = exhibitionIds) else it }
        }
        _exhibitions.update { list -> updateExhibitionMembership(list, id, exhibitionIds) }
    }

    override suspend fun delete(id: String) {
        _photos.update { list -> list.filterNot { it.id == id } }
        _exhibitions.update { list -> list.map { it.copy(photoIds = it.photoIds - id) } }
    }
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
    private val baseUrl: String = BuildConfig.API_BASE_URL,
    private val ttlMillis: Long = DEFAULT_CACHE_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PhotoRepository {
    private val initial = cache.read()
    private var lastSyncedAtMillis: Long = initial?.syncedAtMillis ?: 0L
    private val _photos = MutableStateFlow(initial?.photos.orEmpty())
    private val _exhibitions = MutableStateFlow(
        initial?.exhibitions?.takeIf { it.isNotEmpty() } ?: DEFAULT_EXHIBITIONS,
    )
    private val mutex = Mutex()

    override val photos: StateFlow<List<Photo>> = _photos.asStateFlow()
    override val exhibitions: StateFlow<List<Exhibition>> = _exhibitions.asStateFlow()

    override suspend fun refresh(force: Boolean) {
        val remote = api ?: return
        mutex.withLock {
            val now = clock()
            if (!force && lastSyncedAtMillis > 0L && (now - lastSyncedAtMillis) < ttlMillis) {
                return
            }
            try {
                val (remotePhotos, remoteExhibitions) = withContext(ioDispatcher) {
                    val photosDto = remote.listPhotos()
                    val exhibitionsDto = remote.listExhibitions()
                    photosDto.map { it.toDomain(baseUrl) } to exhibitionsDto.map { it.toDomain() }
                }
                val remotePhotoIds = remotePhotos.mapTo(HashSet()) { it.id }
                val localDrafts = _photos.value.filter { it.id !in remotePhotoIds && it.uri.startsWith("content:") }
                val mergedPhotos = localDrafts + remotePhotos

                val remoteExhibitionIds = remoteExhibitions.mapTo(HashSet()) { it.id }
                val localExhibitions = _exhibitions.value.filter { it.id !in remoteExhibitionIds }
                val mergedExhibitions = (remoteExhibitions + localExhibitions).ifEmpty { DEFAULT_EXHIBITIONS }

                lastSyncedAtMillis = clock()
                _photos.value = mergedPhotos
                _exhibitions.value = mergedExhibitions
                persistSnapshot()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Sem backend acessível (ex.: modo local/emulador): mantém a cache existente sem repetir erros fatais.
            }
        }
    }

    override suspend fun add(picked: List<PickedPhoto>): List<String> = mutex.withLock {
        val created = picked.map {
            Photo(UUID.randomUUID().toString(), it.uri, it.width, it.height, "", "", "", emptyList(), emptyList())
        }
        _photos.update { created + it }
        persistSnapshot()
        created.map { it.id }
    }

    override suspend fun createExhibition(name: String, description: String): Exhibition = mutex.withLock {
        val trimmed = name.trim().take(CardRules.EXHIBITION_MAX)
        require(trimmed.isNotEmpty()) { "O nome da exposição é obrigatório." }
        _exhibitions.value.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }?.let { return@withLock it }
        val created = Exhibition(UUID.randomUUID().toString(), trimmed, description.trim(), emptyList())
        _exhibitions.update { it + created }
        persistSnapshot()
        created
    }

    override suspend fun saveCard(
        id: String, title: String, description: String, memory: String, labels: List<Label>, exhibitionIds: List<String>,
    ) = mutex.withLock {
        _photos.update { list ->
            list.map {
                if (it.id == id) {
                    it.copy(
                        title = title.trim(),
                        description = description.trim(),
                        memory = memory.trim(),
                        labels = labels,
                        exhibitionIds = exhibitionIds,
                    )
                } else {
                    it
                }
            }
        }
        _exhibitions.update { list -> updateExhibitionMembership(list, id, exhibitionIds) }
        persistSnapshot()
    }

    override suspend fun delete(id: String) = mutex.withLock {
        _photos.update { list -> list.filterNot { it.id == id } }
        _exhibitions.update { list -> list.map { it.copy(photoIds = it.photoIds - id) } }
        persistSnapshot()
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
    }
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
