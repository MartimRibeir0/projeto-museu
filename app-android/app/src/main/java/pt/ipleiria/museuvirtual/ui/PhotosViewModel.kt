package pt.ipleiria.museuvirtual.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import coil.disk.DiskCache
import coil.memory.MemoryCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import pt.ipleiria.museuvirtual.BuildConfig
import pt.ipleiria.museuvirtual.data.ApiClient
import pt.ipleiria.museuvirtual.data.CachedPhotoRepository
import pt.ipleiria.museuvirtual.data.ContentResolverPhotoStreamOpener
import pt.ipleiria.museuvirtual.data.FakePhotoRepository
import pt.ipleiria.museuvirtual.data.LocalCollectionCache
import pt.ipleiria.museuvirtual.data.MuseuApi
import pt.ipleiria.museuvirtual.data.PhotoRepository
import pt.ipleiria.museuvirtual.data.PickedPhoto
import pt.ipleiria.museuvirtual.data.SessionManager
import pt.ipleiria.museuvirtual.data.UploadProgress
import pt.ipleiria.museuvirtual.domain.AiPrediction
import pt.ipleiria.museuvirtual.domain.CommandStatus
import pt.ipleiria.museuvirtual.domain.Exhibition
import pt.ipleiria.museuvirtual.domain.GpsCoordinates
import pt.ipleiria.museuvirtual.domain.Label
import pt.ipleiria.museuvirtual.domain.NetworkErrors
import pt.ipleiria.museuvirtual.domain.Photo
import java.io.File
import java.io.IOException

/** Estado de um ecrã que carrega dados: a carregar, erro, vazio ou com conteúdo (T042). */
sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Error(val message: String) : UiState<Nothing>
    data object Empty : UiState<Nothing>
    data class Content<T>(val data: T) : UiState<T>
}

/** Estado da operação de upload multipart no ecrã Nova fotografia (T065). */
sealed interface UploadUiState {
    data object Idle : UploadUiState
    data class Uploading(val progress: UploadProgress) : UploadUiState
    data class Error(val message: String) : UploadUiState
}

/** Estado do ciclo de análise da IA por fotografia (`pending` / `running` -> `done` / `failed`, T066/T090). */
sealed interface AnalysisUiState {
    data object Idle : AnalysisUiState
    data class InProgress(val taskId: String?, val status: String) : AnalysisUiState
    data class Done(val prediction: AiPrediction) : AnalysisUiState
    data class Error(val message: String, val isOffline: Boolean = false) : AnalysisUiState
}

/** Estado da gravação remota/local da ficha no ecrã Editar Ficha (T068/T090). */
sealed interface SaveCardUiState {
    data object Idle : SaveCardUiState
    data object Saving : SaveCardUiState
    data class Saved(val photoId: String) : SaveCardUiState
    data class Error(val message: String, val isOffline: Boolean = false) : SaveCardUiState
}

/** Estado da eliminação remota/local de fotografia (T069). */
sealed interface DeletePhotoUiState {
    data object Idle : DeletePhotoUiState
    data class Deleting(val photoId: String) : DeletePhotoUiState
    data class Error(val photoId: String, val message: String) : DeletePhotoUiState
}

/** Ligação à zona física: [loaded] depois da 1.ª resposta; [error] se a última atualização falhou (T113). */
data class ZoneUiState(val loaded: Boolean = false, val error: String? = null)

/** Último comando enviado a um dispositivo e o que lhe aconteceu (T114). */
data class DeviceCommandUiState(val status: CommandStatus, val message: String)

/** Dependências da app num só sítio: cliente HTTP com cache, Coil ImageLoader e repositório com cache local (T045–T047). */
object AppGraph {
    private const val IMAGE_DISK_CACHE_BYTES = 64L * 1024 * 1024 // 64 MiB para miniaturas e imagens

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cachedImageLoader: ImageLoader? = null

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
    }

    val session: SessionManager by lazy {
        val ctx = checkNotNull(appContext) { "AppGraph.init() tem de correr primeiro." }
        SessionManager(BuildConfig.API_BASE_URL, PrefsSessionStore(ctx))
    }

    val httpClient: OkHttpClient by lazy {
        val cacheDir = appContext?.cacheDir?.let { File(it, "http_cache") }
        ApiClient.createOkHttpClient(cacheDir = cacheDir, session = session)
    }

    val api: MuseuApi by lazy { ApiClient.create(client = httpClient) }

    val photos: PhotoRepository by lazy {
        val ctx = appContext
        if (ctx != null) {
            CachedPhotoRepository(
                cache = LocalCollectionCache(File(ctx.filesDir, "collection_cache.json")),
                api = api,
                streamOpener = ContentResolverPhotoStreamOpener(ctx.contentResolver),
            )
        } else {
            FakePhotoRepository()
        }
    }

    /** Apaga respostas e imagens em cache: são da conta que saiu. */
    @OptIn(ExperimentalCoilApi::class)
    suspend fun clearCaches() = withContext(Dispatchers.IO) {
        runCatching { httpClient.cache?.evictAll() }
        val images = appContext?.let { imageLoader(it) }
        images?.memoryCache?.clear()
        runCatching { images?.diskCache?.clear() }
        Unit
    }

    fun imageLoader(context: Context): ImageLoader {
        cachedImageLoader?.let { return it }
        return synchronized(this) {
            cachedImageLoader ?: run {
                val appCtx = context.applicationContext
                init(appCtx)
                ImageLoader.Builder(appCtx)
                    // Sem okhttp3.Cache duplicada: o Coil gere a sua própria DiskCache de imagens.
                    .okHttpClient { httpClient.newBuilder().cache(null).build() }
                    .memoryCache {
                        MemoryCache.Builder(appCtx)
                            .maxSizePercent(0.25)
                            .build()
                    }
                    .diskCache {
                        DiskCache.Builder()
                            .directory(File(appCtx.cacheDir, "image_cache"))
                            .maxSizeBytes(IMAGE_DISK_CACHE_BYTES)
                            .build()
                    }
                    .respectCacheHeaders(false)
                    .crossfade(true)
                    .build()
                    .also { cachedImageLoader = it }
            }
        }
    }
}

/** Estado da sessão partilhado pelos ecrãs (criado uma vez em MuseuApp, não por destino). */
class PhotosViewModel(private val repo: PhotoRepository) : ViewModel() {
    val collection: StateFlow<UiState<List<Photo>>> = repo.photos
        .map { if (it.isEmpty()) UiState.Empty else UiState.Content(it) }
        .catch { emit(UiState.Error(it.message ?: "Erro ao carregar a coleção")) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState.Loading)

    val exhibitionsState: StateFlow<UiState<List<Exhibition>>> = repo.exhibitions
        .map { if (it.isEmpty()) UiState.Empty else UiState.Content(it) }
        .catch { emit(UiState.Error(it.message ?: "Erro ao carregar exposições")) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState.Loading)

    val photos = repo.photos
    val exhibitions = repo.exhibitions
    val devices = repo.devices
    val isOffline: StateFlow<Boolean> = repo.isOffline

    private val _uploadState = MutableStateFlow<UploadUiState>(UploadUiState.Idle)
    val uploadState: StateFlow<UploadUiState> = _uploadState.asStateFlow()
    private var uploadJob: Job? = null

    private val _analysisStates = MutableStateFlow<Map<String, AnalysisUiState>>(emptyMap())
    val analysisStates: StateFlow<Map<String, AnalysisUiState>> = _analysisStates.asStateFlow()
    private val analysisJobs = mutableMapOf<String, Job>()

    private val _saveStates = MutableStateFlow<Map<String, SaveCardUiState>>(emptyMap())
    val saveStates: StateFlow<Map<String, SaveCardUiState>> = _saveStates.asStateFlow()

    private val _deleteState = MutableStateFlow<DeletePhotoUiState>(DeletePhotoUiState.Idle)
    val deleteState: StateFlow<DeletePhotoUiState> = _deleteState.asStateFlow()

    /** Coordenadas GPS extraídas antes do upload/compressão, mantidas apenas em memória até à ficha ser guardada. */
    private val pendingGpsByPhotoId = mutableMapOf<String, GpsCoordinates>()

    fun pendingGpsFor(photoId: String): GpsCoordinates? = pendingGpsByPhotoId[photoId]

    /** ID da exposição escolhida para abrir ao entrar no Museu 3D (T070). */
    private val _selectedMuseumExhibitionId = MutableStateFlow<String?>(null)
    val selectedMuseumExhibitionId: StateFlow<String?> = _selectedMuseumExhibitionId.asStateFlow()

    fun selectMuseumExhibition(exhibitionId: String?) {
        _selectedMuseumExhibitionId.value = exhibitionId
    }

    init {
        refresh()
    }

    fun refresh(force: Boolean = false) = viewModelScope.launch { repo.refresh(force) }

    fun add(picked: List<PickedPhoto>, then: (List<String>) -> Unit) {
        if (picked.isEmpty() || uploadJob?.isActive == true) return
        _uploadState.value = UploadUiState.Uploading(
            UploadProgress(currentFileIndex = 1, totalFiles = picked.size, bytesSent = 0L, totalBytes = -1L),
        )
        uploadJob = viewModelScope.launch {
            try {
                val ids = repo.add(picked) { progress ->
                    _uploadState.value = UploadUiState.Uploading(progress)
                }
                ids.forEachIndexed { idx, photoId ->
                    picked.getOrNull(idx)?.gpsCoordinates?.let { coords ->
                        pendingGpsByPhotoId[photoId] = coords
                    }
                }
                _uploadState.value = UploadUiState.Idle
                if (ids.isNotEmpty()) then(ids)
            } catch (_: CancellationException) {
                _uploadState.value = UploadUiState.Idle
            } catch (e: Exception) {
                _uploadState.value = UploadUiState.Error(e.message ?: "Não foi possível enviar a fotografia.")
            } finally {
                uploadJob = null
            }
        }
    }

    fun cancelUpload() {
        uploadJob?.cancel()
        uploadJob = null
        _uploadState.value = UploadUiState.Idle
    }

    fun clearUploadError() {
        if (_uploadState.value is UploadUiState.Error) {
            _uploadState.value = UploadUiState.Idle
        }
    }

    /** Inicia `POST /photos/{id}/analyze` e faz polling a `GET /analysis/{taskId}` até concluir ou falhar (T066). */
    fun analyzePhoto(photoId: String, onResult: (AiPrediction) -> Unit = {}) {
        if (photoId.isBlank() || analysisJobs[photoId]?.isActive == true) return
        _analysisStates.value = _analysisStates.value + (photoId to AnalysisUiState.InProgress(taskId = null, status = "pending"))
        val job = viewModelScope.launch {
            try {
                val prediction = repo.analyzePhoto(photoId) { taskId, status ->
                    _analysisStates.value = _analysisStates.value + (
                        photoId to AnalysisUiState.InProgress(taskId = taskId, status = status)
                    )
                }
                _analysisStates.value = _analysisStates.value + (photoId to AnalysisUiState.Done(prediction))
                onResult(prediction)
            } catch (_: CancellationException) {
                _analysisStates.value = _analysisStates.value - photoId
            } catch (e: Exception) {
                _analysisStates.value = _analysisStates.value + (
                    photoId to AnalysisUiState.Error(
                        message = e.message ?: "Não foi possível obter sugestões da IA.",
                        isOffline = NetworkErrors.isOffline(e),
                    )
                )
            } finally {
                analysisJobs.remove(photoId)
            }
        }
        analysisJobs[photoId] = job
    }

    fun cancelAnalysis(photoId: String) {
        analysisJobs.remove(photoId)?.cancel()
        _analysisStates.value = _analysisStates.value - photoId
    }

    fun createExhibition(
        name: String,
        description: String = "",
        onError: (String) -> Unit = {},
        then: (String) -> Unit,
    ) = viewModelScope.launch {
        val n = name.trim()
        if (n.isEmpty()) return@launch
        try {
            then(repo.createExhibition(n, description).id)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            onError(e.message ?: "Não foi possível criar a exposição.")
        }
    }

    fun renameExhibition(
        id: String,
        name: String,
        description: String? = null,
        onError: (String) -> Unit = {},
        then: () -> Unit = {},
    ) = viewModelScope.launch {
        val n = name.trim()
        if (n.isEmpty()) return@launch
        try {
            repo.updateExhibition(id, n, description)
            then()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            onError(e.message ?: "Não foi possível renomear a exposição.")
        }
    }

    fun deleteExhibition(
        id: String,
        onError: (String) -> Unit = {},
        then: () -> Unit = {},
    ) = viewModelScope.launch {
        try {
            repo.deleteExhibition(id)
            if (_selectedMuseumExhibitionId.value == id) {
                _selectedMuseumExhibitionId.value = null
            }
            then()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            onError(e.message ?: "Não foi possível apagar a exposição.")
        }
    }

    fun setExhibitionPhotoMembership(
        exhibitionId: String,
        photoId: String,
        included: Boolean,
        onError: (String) -> Unit = {},
        then: () -> Unit = {},
    ) = viewModelScope.launch {
        try {
            repo.setExhibitionPhotoMembership(exhibitionId, photoId, included)
            then()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            onError(e.message ?: "Não foi possível atualizar as fotografias da exposição.")
        }
    }

    fun reorderCollection(
        orderedPhotoIds: List<String>,
        onError: (String) -> Unit = {},
        then: () -> Unit = {},
    ) = viewModelScope.launch {
        try {
            repo.reorderCollection(orderedPhotoIds)
            then()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            onError(e.message ?: "Não foi possível guardar a ordem da coleção.")
        }
    }

    fun reorderExhibitionPhotos(
        exhibitionId: String,
        orderedPhotoIds: List<String>,
        onError: (String) -> Unit = {},
        then: () -> Unit = {},
    ) = viewModelScope.launch {
        try {
            repo.reorderExhibitionPhotos(exhibitionId, orderedPhotoIds)
            then()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            onError(e.message ?: "Não foi possível guardar as posições dos slots.")
        }
    }

    /** Grava a ficha no servidor/cache (T068) e devolve (em then) a próxima fotografia ainda sem ficha, para preencher em sequência. */
    fun save(
        id: String,
        title: String,
        description: String,
        memory: String,
        labels: List<Label>,
        exhibitionIds: List<String>,
        then: (String?) -> Unit,
        location: String = "",
    ) {
        if (_saveStates.value[id] is SaveCardUiState.Saving) return
        _saveStates.value = _saveStates.value + (id to SaveCardUiState.Saving)
        viewModelScope.launch {
            try {
                repo.saveCard(id, title, description, memory, labels, exhibitionIds, location)
                pendingGpsByPhotoId.remove(id)
                _saveStates.value = _saveStates.value + (id to SaveCardUiState.Saved(id))
                val nextId = repo.photos.value.firstOrNull { !it.hasCard && it.id != id }?.id
                then(nextId)
            } catch (ce: CancellationException) {
                _saveStates.value = _saveStates.value - id
                throw ce
            } catch (e: Exception) {
                _saveStates.value = _saveStates.value + (
                    id to SaveCardUiState.Error(
                        message = e.message ?: "Não foi possível guardar a ficha no servidor.",
                        isOffline = NetworkErrors.isOffline(e),
                    )
                )
            }
        }
    }

    fun clearSaveState(photoId: String) {
        _saveStates.value = _saveStates.value - photoId
    }

    fun delete(id: String, onError: (String) -> Unit = {}, then: () -> Unit = {}) {
        if ((_deleteState.value as? DeletePhotoUiState.Deleting)?.photoId == id) return
        _deleteState.value = DeletePhotoUiState.Deleting(id)
        viewModelScope.launch {
            cancelAnalysis(id)
            try {
                repo.delete(id)
                pendingGpsByPhotoId.remove(id)
                _deleteState.value = DeletePhotoUiState.Idle
                _saveStates.value = _saveStates.value - id
                then()
            } catch (ce: CancellationException) {
                _deleteState.value = DeletePhotoUiState.Idle
                throw ce
            } catch (e: Exception) {
                val msg = e.message ?: "Não foi possível eliminar a fotografia no servidor."
                _deleteState.value = DeletePhotoUiState.Error(id, msg)
                onError(msg)
            }
        }
    }

    fun clearDeleteError() {
        if (_deleteState.value is DeletePhotoUiState.Error) {
            _deleteState.value = DeletePhotoUiState.Idle
        }
    }

    private val _zoneState = MutableStateFlow(ZoneUiState())
    val zoneState: StateFlow<ZoneUiState> = _zoneState.asStateFlow()

    private val _commandStates = MutableStateFlow<Map<String, DeviceCommandUiState>>(emptyMap())
    val commandStates: StateFlow<Map<String, DeviceCommandUiState>> = _commandStates.asStateFlow()

    suspend fun refreshZone() {
        _zoneState.value = try {
            repo.refreshZone()
            ZoneUiState(loaded = true)
        } catch (e: IOException) {
            _zoneState.value.copy(error = e.message)
        }
    }

    fun setDevicePower(id: String, on: Boolean) =
        setDeviceState(id, mapOf("on" to on), if (on) "Ligar" else "Desligar")

    fun setDeviceState(id: String, desired: Map<String, Any>, action: String) {
        if (_commandStates.value[id]?.status == CommandStatus.PENDING) return
        fun show(status: CommandStatus, message: String) =
            _commandStates.update { it + (id to DeviceCommandUiState(status, "$action: $message")) }
        show(CommandStatus.PENDING, "enviado, a aguardar confirmação…")
        viewModelScope.launch {
            try {
                when (val status = repo.setDeviceState(id, desired)) {
                    CommandStatus.CONFIRMED -> show(status, "confirmado pelo dispositivo.")
                    CommandStatus.TIMEOUT -> show(status, "sem confirmação dentro do prazo.")
                    else -> show(CommandStatus.FAILED, "o dispositivo não aplicou o comando.")
                }
            } catch (e: IOException) {
                show(CommandStatus.FAILED, e.message ?: "não foi possível enviar.")
            }
        }
    }

    fun clearLocalData(then: () -> Unit = {}) = viewModelScope.launch {
        analysisJobs.values.forEach { it.cancel() }
        analysisJobs.clear()
        _analysisStates.value = emptyMap()
        _saveStates.value = emptyMap()
        _deleteState.value = DeletePhotoUiState.Idle
        pendingGpsByPhotoId.clear()
        _selectedMuseumExhibitionId.value = null
        repo.clearLocalData()
        then()
    }
}
