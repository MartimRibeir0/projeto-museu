package pt.ipleiria.museuvirtual.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import pt.ipleiria.museuvirtual.data.ApiClient
import pt.ipleiria.museuvirtual.data.ApiPhotoRepository
import pt.ipleiria.museuvirtual.data.PhotoRepository
import pt.ipleiria.museuvirtual.data.PickedPhoto
import pt.ipleiria.museuvirtual.data.ServerSettings
import pt.ipleiria.museuvirtual.domain.Label
import pt.ipleiria.museuvirtual.domain.Photo

/** Estado de um ecrã que carrega dados: a carregar, erro, vazio ou com conteúdo (T042). */
sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Error(val message: String) : UiState<Nothing>
    data object Empty : UiState<Nothing>
    data class Content<T>(val data: T) : UiState<T>
}

/** Dependências da app num só sítio (T045/T046); init() no arranque da MainActivity. */
object AppGraph {
    lateinit var server: ServerSettings
    lateinit var api: ApiClient
    lateinit var photos: PhotoRepository

    fun init(context: Context) {
        if (::photos.isInitialized) return
        val app = context.applicationContext
        server = ServerSettings(app)
        api = ApiClient(server, app.cacheDir)
        photos = ApiPhotoRepository(app, api)
    }
}

/** Estado da sessão partilhado pelos ecrãs (criado uma vez em MuseuApp, não por destino). */
class PhotosViewModel(private val repo: PhotoRepository) : ViewModel() {
    private val loading = MutableStateFlow(true)
    private val loadError = MutableStateFlow<String?>(null)
    private val _message = MutableStateFlow<String?>(null)

    /** Aviso curto para a snackbar (falhas de gravar/enviar); null depois de mostrado. */
    val message = _message.asStateFlow()

    val collection: StateFlow<UiState<List<Photo>>> = combine(repo.photos, loading, loadError) { photos, busy, err ->
        when {
            photos.isNotEmpty() -> UiState.Content(photos)
            busy -> UiState.Loading
            err != null -> UiState.Error(err)
            else -> UiState.Empty
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState.Loading)

    val photos = repo.photos
    val exhibitions = repo.exhibitions

    init { refresh() }

    fun refresh() = viewModelScope.launch {
        loading.value = true
        loadError.value = try {
            repo.refresh()
            null
        } catch (e: Exception) {
            e.message ?: "Erro ao carregar a coleção"
        }
        loading.value = false
    }

    fun messageShown() { _message.value = null }

    /** Corre a ação e transforma falhas numa mensagem (o ecrã fica como estava). */
    private fun attempt(onError: () -> Unit = {}, block: suspend () -> Unit) = viewModelScope.launch {
        try {
            block()
        } catch (e: Exception) {
            _message.value = e.message ?: "Algo correu mal"
            onError()
        }
    }

    fun add(picked: List<PickedPhoto>, onFail: () -> Unit, then: (List<String>) -> Unit) = attempt(onFail) {
        val ids = repo.add(picked)
        if (ids.size < picked.size) _message.value = "${picked.size - ids.size} fotografias não foram enviadas"
        then(ids)
    }

    /** Grava a ficha e devolve (em then) a próxima fotografia ainda sem ficha, para preencher em sequência. */
    fun save(id: String, title: String, description: String, memory: String, labels: List<Label>, exhibitionIds: List<String>, then: (String?) -> Unit) =
        attempt {
            repo.saveCard(id, title, description, memory, labels, exhibitionIds)
            then(repo.photos.value.firstOrNull { !it.hasCard && it.id != id }?.id)
        }

    fun delete(id: String, then: () -> Unit) = attempt { repo.delete(id); then() }

    fun createExhibition(name: String, then: (String) -> Unit) = attempt { then(repo.createExhibition(name)) }
}
