package pt.ipleiria.museuvirtual.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import pt.ipleiria.museuvirtual.data.ApiClient
import pt.ipleiria.museuvirtual.data.CachedPhotoRepository
import pt.ipleiria.museuvirtual.data.FakePhotoRepository
import pt.ipleiria.museuvirtual.data.LocalCollectionCache
import pt.ipleiria.museuvirtual.data.MuseuApi
import pt.ipleiria.museuvirtual.data.PhotoRepository
import pt.ipleiria.museuvirtual.data.PickedPhoto
import pt.ipleiria.museuvirtual.domain.Label
import pt.ipleiria.museuvirtual.domain.Photo
import java.io.File

/** Estado de um ecrã que carrega dados: a carregar, erro, vazio ou com conteúdo (T042). */
sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Error(val message: String) : UiState<Nothing>
    data object Empty : UiState<Nothing>
    data class Content<T>(val data: T) : UiState<T>
}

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

    val httpClient: OkHttpClient by lazy {
        val cacheDir = appContext?.cacheDir?.let { File(it, "http_cache") }
        ApiClient.createOkHttpClient(cacheDir = cacheDir)
    }

    val api: MuseuApi by lazy { ApiClient.create(client = httpClient) }

    val photos: PhotoRepository by lazy {
        val ctx = appContext
        if (ctx != null) {
            CachedPhotoRepository(
                cache = LocalCollectionCache(File(ctx.filesDir, "collection_cache.json")),
                api = api,
            )
        } else {
            FakePhotoRepository()
        }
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

    val photos = repo.photos
    val exhibitions = repo.exhibitions

    init {
        refresh()
    }

    fun refresh(force: Boolean = false) = viewModelScope.launch { repo.refresh(force) }

    fun add(picked: List<PickedPhoto>, then: (List<String>) -> Unit) = viewModelScope.launch { then(repo.add(picked)) }

    fun createExhibition(name: String, then: (String) -> Unit) = viewModelScope.launch {
        val n = name.trim()
        if (n.isNotEmpty()) then(repo.createExhibition(n).id)
    }

    /** Grava a ficha e devolve (em then) a próxima fotografia ainda sem ficha, para preencher em sequência. */
    fun save(id: String, title: String, description: String, memory: String, labels: List<Label>, exhibitionIds: List<String>, then: (String?) -> Unit) =
        viewModelScope.launch {
            repo.saveCard(id, title, description, memory, labels, exhibitionIds)
            then(repo.photos.value.firstOrNull { !it.hasCard && it.id != id }?.id)
        }

    fun delete(id: String, then: () -> Unit) = viewModelScope.launch { repo.delete(id); then() }
}
