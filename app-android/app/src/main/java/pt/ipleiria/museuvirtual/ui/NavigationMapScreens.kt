package pt.ipleiria.museuvirtual.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pt.ipleiria.museuvirtual.BuildConfig
import pt.ipleiria.museuvirtual.data.Session
import pt.ipleiria.museuvirtual.domain.CardRules
import pt.ipleiria.museuvirtual.domain.Device
import pt.ipleiria.museuvirtual.domain.Exhibition
import pt.ipleiria.museuvirtual.domain.OrderUtils
import pt.ipleiria.museuvirtual.domain.Photo
import java.util.Locale

/**
 * Mapa de navegação da aplicação (T016):
 * 8 destinos com rotas estáveis e suporte a estados Loading / Error / Empty / Content:
 * Início, Coleção, Nova Fotografia, Editar Ficha, Exposições, Museu, Controlo e Definições.
 */
object AppRoutes {
    const val HOME = "inicio"
    const val COLLECTION = "colecao"
    const val NEW_PHOTO = "nova"
    const val EDIT_CARD = "ficha/{id}"
    const val EXHIBITIONS = "exposicoes"
    const val MUSEUM = "museu"
    const val CONTROL = "controlo"
    const val SETTINGS = "definicoes"

    fun card(id: String): String = "ficha/$id"

    val bottomTabs: Set<String> = setOf(HOME, COLLECTION, EXHIBITIONS, MUSEUM, CONTROL)
    val allPatterns: Set<String> = setOf(HOME, COLLECTION, NEW_PHOTO, EDIT_CARD, EXHIBITIONS, MUSEUM, CONTROL, SETTINGS)
}

/** Ecrã Início (T016): resumo da coleção, exposições, dispositivos e atalhos para todos os fluxos. */
@Composable
fun HomeScreen(
    vm: PhotosViewModel,
    onOpenCollection: () -> Unit,
    onAddPhoto: () -> Unit,
    onOpenExhibitions: () -> Unit,
    onOpenMuseum: () -> Unit,
    onOpenControl: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenCard: (String) -> Unit,
) {
    val collectionState by vm.collection.collectAsStateWithLifecycle()
    val exhibitions by vm.exhibitions.collectAsStateWithLifecycle()
    val devices by vm.devices.collectAsStateWithLifecycle()

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Museu Virtual Pessoal", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "Resumo da tua coleção, exposições e zona física.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Filled.Settings, contentDescription = "Definições")
            }
        }

        when (val s = collectionState) {
            UiState.Loading -> Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            is UiState.Error -> OutlinedCard(Modifier.fillMaxWidth()) {
                EmptyState("Erro ao carregar resumo", s.message) {
                    OutlinedButton(onClick = { vm.refresh(force = true) }) { Text("Tentar novamente") }
                }
            }
            UiState.Empty -> Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                EmptyState(
                    title = "Bem-vindo ao teu Museu",
                    text = "Começa por importar fotografias para criar fichas e organizar exposições.",
                ) {
                    Button(onClick = onAddPhoto) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Importar fotografias")
                    }
                }
            }
            is UiState.Content -> {
                val pending = s.data.filter { !it.hasCard }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatCard("Fotografias", "${s.data.size}", Modifier.weight(1f), onClick = onOpenCollection)
                    StatCard("Exposições", "${exhibitions.size}", Modifier.weight(1f), onClick = onOpenExhibitions)
                    val onlineCount = devices.count { it.online }
                    StatCard("Dispositivos", "$onlineCount/${devices.size}", Modifier.weight(1f), onClick = onOpenControl)
                }
                if (pending.isNotEmpty()) {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                        Row(
                            Modifier.fillMaxWidth().padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "${pending.size} ${if (pending.size == 1) "fotografia sem ficha" else "fotografias sem ficha"}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    "Completa o título, memória e categorias para exibir no museu.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            Button(onClick = { onOpenCard(pending.first().id) }) { Text("Preencher") }
                        }
                    }
                }
            }
        }

        Text("Atalhos rápidos", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onAddPhoto, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Nova foto")
            }
            OutlinedButton(onClick = onOpenMuseum, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Museu 3D")
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onOpenControl, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Build, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Controlo IoT")
            }
            OutlinedButton(onClick = onOpenSettings, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Settings, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Definições")
            }
        }
    }
}

@Composable
private fun StatCard(label: String, value: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedCard(modifier.clickable(onClick = onClick)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

/**
 * Ecrã Exposições — CRUD completo em Compose (T016/T070/T087):
 * - Criar, listar, renomear/editar descrição e apagar exposições (sem apagar fotografias).
 * - Associar e desassociar fotografias existentes da coleção por ID, sem duplicar ficheiros.
 * - Entrar diretamente no Museu 3D na exposição selecionada.
 */
@Composable
fun ManageExhibitionsScreen(
    vm: PhotosViewModel,
    onOpenMuseum: (exhibitionId: String?) -> Unit,
    onOpenCollection: () -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { vm.refresh() }
    val state by vm.exhibitionsState.collectAsStateWithLifecycle()
    val allExhibitions by vm.exhibitions.collectAsStateWithLifecycle()
    val allPhotos by vm.photos.collectAsStateWithLifecycle()

    var newName by rememberSaveable { mutableStateOf("") }
    var newDescription by rememberSaveable { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var editingExhibitionId by rememberSaveable { mutableStateOf<String?>(null) }
    var editName by rememberSaveable { mutableStateOf("") }
    var editDescription by rememberSaveable { mutableStateOf("") }

    var deletingExhibitionId by rememberSaveable { mutableStateOf<String?>(null) }
    var managingPhotosExhibitionId by rememberSaveable { mutableStateOf<String?>(null) }

    fun submitNew() {
        val trimmed = newName.trim()
        if (trimmed.isNotEmpty()) {
            errorMessage = null
            vm.createExhibition(
                name = trimmed,
                description = newDescription.trim(),
                onError = { errorMessage = it },
            ) {
                newName = ""
                newDescription = ""
            }
        }
    }

    when (val s = state) {
        UiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        is UiState.Error -> EmptyState("Não foi possível carregar exposições", s.message, Modifier.fillMaxSize()) {
            Button(onClick = { vm.refresh(force = true) }) { Text("Tentar novamente") }
        }
        UiState.Empty -> Column(
            Modifier.fillMaxSize().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Exposições", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            CreateExhibitionForm(
                name = newName,
                description = newDescription,
                onNameChange = { newName = it.take(CardRules.EXHIBITION_MAX) },
                onDescriptionChange = { newDescription = it },
                onSubmit = ::submitNew,
            )
            errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            EmptyState("Sem exposições", "Cria uma exposição temática para agrupar fotografias sem duplicar ficheiros.")
        }
        is UiState.Content -> {
            val photoById = remember(allPhotos) { allPhotos.associateBy { it.id } }
            LazyColumn(
                Modifier.fillMaxSize().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Exposições", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${s.data.size} ${if (s.data.size == 1) "exposição" else "exposições"} · gere salas e fotografias associadas.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { vm.refresh(force = true) }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Atualizar exposições")
                        }
                    }
                }
                item {
                    CreateExhibitionForm(
                        name = newName,
                        description = newDescription,
                        onNameChange = { newName = it.take(CardRules.EXHIBITION_MAX) },
                        onDescriptionChange = { newDescription = it },
                        onSubmit = ::submitNew,
                    )
                    errorMessage?.let { msg ->
                        Row(
                            Modifier.fillMaxWidth().padding(top = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            IconButton(onClick = { errorMessage = null }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Filled.Close, contentDescription = "Fechar erro", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
                items(s.data, key = { it.id }) { ex ->
                    val exPhotos = ex.photoIds.mapNotNull { photoById[it] }
                    ExhibitionRow(
                        ex = ex,
                        previewPhotos = exPhotos.take(4),
                        onManagePhotos = { managingPhotosExhibitionId = ex.id },
                        onRename = {
                            editingExhibitionId = ex.id
                            editName = ex.name
                            editDescription = ex.description
                        },
                        onDelete = { deletingExhibitionId = ex.id },
                        onEnterMuseum = {
                            vm.selectMuseumExhibition(ex.id)
                            if (BuildConfig.HAS_UNITY) {
                                openMuseumWithExhibition(
                                    context = context,
                                    exhibitionId = ex.id,
                                    exhibitionIds = listOf(ex.id),
                                )
                            } else {
                                onOpenMuseum(ex.id)
                            }
                        },
                    )
                }
                item {
                    OutlinedButton(onClick = { onOpenMuseum(s.data.firstOrNull()?.id) }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Configurar salas e RV no Museu 3D")
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }

    val editingEx = editingExhibitionId?.let { id -> allExhibitions.firstOrNull { it.id == id } }
    if (editingEx != null) {
        AlertDialog(
            onDismissRequest = { editingExhibitionId = null },
            title = { Text("Editar exposição") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = editName,
                        onValueChange = { editName = it.take(CardRules.EXHIBITION_MAX) },
                        label = { Text("Nome *") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = editDescription,
                        onValueChange = { editDescription = it },
                        label = { Text("Descrição (opcional)") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = editName.trim().isNotEmpty(),
                    onClick = {
                        errorMessage = null
                        vm.renameExhibition(
                            id = editingEx.id,
                            name = editName,
                            description = editDescription,
                            onError = { errorMessage = it },
                        ) {
                            editingExhibitionId = null
                        }
                    },
                ) { Text("Guardar") }
            },
            dismissButton = {
                TextButton(onClick = { editingExhibitionId = null }) { Text("Cancelar") }
            },
        )
    }

    val deletingEx = deletingExhibitionId?.let { id -> allExhibitions.firstOrNull { it.id == id } }
    if (deletingEx != null) {
        AlertDialog(
            onDismissRequest = { deletingExhibitionId = null },
            title = { Text("Apagar exposição?") },
            text = {
                Text(
                    "\"${deletingEx.name}\" será removida do servidor, mas as ${deletingEx.photoIds.size} fotografias associadas permanecem intactas na tua coleção.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val targetId = deletingEx.id
                        deletingExhibitionId = null
                        errorMessage = null
                        vm.deleteExhibition(targetId, onError = { errorMessage = it })
                    },
                ) { Text("Apagar") }
            },
            dismissButton = {
                TextButton(onClick = { deletingExhibitionId = null }) { Text("Cancelar") }
            },
        )
    }

    val managingEx = managingPhotosExhibitionId?.let { id -> allExhibitions.firstOrNull { it.id == id } }
    if (managingEx != null) {
        AlertDialog(
            onDismissRequest = { managingPhotosExhibitionId = null },
            title = { Text("Fotografias em \"${managingEx.name}\"") },
            text = {
                if (allPhotos.isEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Ainda não tens fotografias na coleção para associar a esta exposição.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        OutlinedButton(
                            onClick = {
                                managingPhotosExhibitionId = null
                                onOpenCollection()
                            },
                        ) { Text("Ir para a Coleção") }
                    }
                } else {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val photoMap = allPhotos.associateBy { it.id }
                        val orderedIncluded = managingEx.photoIds.mapNotNull { photoMap[it] }
                        val unincluded = allPhotos.filter { it.id !in managingEx.photoIds }

                        if (orderedIncluded.isNotEmpty()) {
                            Text(
                                "Ordem dos slots no Museu 3D (${orderedIncluded.size} ${if (orderedIncluded.size == 1) "foto" else "fotos"}):",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            orderedIncluded.forEachIndexed { slotIdx, photo ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        "#${slotIdx + 1}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.width(26.dp),
                                    )
                                    UriImage(
                                        uri = photo.thumbnailUri,
                                        modifier = Modifier.size(ThumbnailSizes.LIST_THUMB_DP).clip(RoundedCornerShape(6.dp)),
                                        contentDescription = photo.title.ifBlank { "Miniatura sem título" },
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            photo.title.ifBlank { "Sem título" },
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            "Slot ${slotIdx + 1}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    IconButton(
                                        enabled = slotIdx > 0,
                                        onClick = {
                                            errorMessage = null
                                            val newOrder = OrderUtils.shiftItem(managingEx.photoIds, slotIdx, -1)
                                            vm.reorderExhibitionPhotos(managingEx.id, newOrder, onError = { errorMessage = it })
                                        },
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Subir slot", modifier = Modifier.size(18.dp))
                                    }
                                    IconButton(
                                        enabled = slotIdx < orderedIncluded.lastIndex,
                                        onClick = {
                                            errorMessage = null
                                            val newOrder = OrderUtils.shiftItem(managingEx.photoIds, slotIdx, +1)
                                            vm.reorderExhibitionPhotos(managingEx.id, newOrder, onError = { errorMessage = it })
                                        },
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Descer slot", modifier = Modifier.size(18.dp))
                                    }
                                    Checkbox(
                                        checked = true,
                                        onCheckedChange = {
                                            errorMessage = null
                                            vm.setExhibitionPhotoMembership(
                                                exhibitionId = managingEx.id,
                                                photoId = photo.id,
                                                included = false,
                                                onError = { errorMessage = it },
                                            )
                                        },
                                    )
                                }
                            }
                        }

                        if (unincluded.isNotEmpty()) {
                            Text(
                                "Outras fotografias da coleção (marca para adicionar ao fim):",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            unincluded.forEach { photo ->
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            errorMessage = null
                                            vm.setExhibitionPhotoMembership(
                                                exhibitionId = managingEx.id,
                                                photoId = photo.id,
                                                included = true,
                                                onError = { errorMessage = it },
                                            )
                                        }
                                        .padding(vertical = 4.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    UriImage(
                                        uri = photo.thumbnailUri,
                                        modifier = Modifier.size(ThumbnailSizes.LIST_THUMB_DP).clip(RoundedCornerShape(6.dp)),
                                        contentDescription = photo.title.ifBlank { "Miniatura sem título" },
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            photo.title.ifBlank { "Sem título" },
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            photo.confirmedLabels.joinToString(" · ") { it.name }.ifEmpty { "Sem categorias" },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Checkbox(
                                        checked = false,
                                        onCheckedChange = { wantIncluded ->
                                            errorMessage = null
                                            vm.setExhibitionPhotoMembership(
                                                exhibitionId = managingEx.id,
                                                photoId = photo.id,
                                                included = wantIncluded,
                                                onError = { errorMessage = it },
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { managingPhotosExhibitionId = null }) { Text("Concluir") }
            },
        )
    }
}

@Composable
private fun CreateExhibitionForm(
    name: String,
    description: String,
    onNameChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = onNameChange,
                    label = { Text("Nova exposição") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onSubmit() }),
                )
                Button(onClick = onSubmit, enabled = name.isNotBlank()) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Criar")
                }
            }
            if (name.isNotBlank() || description.isNotBlank()) {
                OutlinedTextField(
                    value = description,
                    onValueChange = onDescriptionChange,
                    label = { Text("Descrição (opcional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun ExhibitionRow(
    ex: Exhibition,
    previewPhotos: List<Photo>,
    onManagePhotos: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onEnterMuseum: () -> Unit,
) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(ex.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (ex.description.isNotBlank()) {
                        Text(ex.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        "${ex.photoIds.size} ${if (ex.photoIds.size == 1) "fotografia associada" else "fotografias associadas"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                IconButton(onClick = onRename) {
                    Icon(Icons.Filled.Edit, contentDescription = "Renomear exposição ${ex.name}")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = "Apagar exposição ${ex.name}")
                }
            }

            if (previewPhotos.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    previewPhotos.forEach { p ->
                        UriImage(
                            uri = p.thumbnailUri,
                            modifier = Modifier.size(ThumbnailSizes.STRIP_THUMB_DP).aspectRatio(1f).clip(RoundedCornerShape(6.dp)),
                            contentDescription = p.title.ifBlank { "Miniatura da exposição" },
                        )
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onManagePhotos,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Gerir fotos")
                }
                Button(
                    onClick = onEnterMuseum,
                    enabled = BuildConfig.HAS_UNITY,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Entrar no Museu")
                }
            }
        }
    }
}

/** Ecrã Controlo (T016): estado da zona física (temperatura, luz e ventoinha) com Loading / Error / Empty. */
@Composable
fun ControlScreen(vm: PhotosViewModel) {
    val state by vm.devicesState.collectAsStateWithLifecycle()

    when (val s = state) {
        UiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        is UiState.Error -> EmptyState("Erro ao carregar dispositivos", s.message, Modifier.fillMaxSize()) {
            Button(onClick = { vm.refresh(force = true) }) { Text("Atualizar") }
        }
        UiState.Empty -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            EmptyState("Sem dispositivos configurados", "Liga o simulador MQTT ou o ESP32 da zona de exposição.") {
                OutlinedButton(onClick = { vm.refresh(force = true) }) { Text("Procurar dispositivos") }
            }
        }
        is UiState.Content -> {
            LazyColumn(
                Modifier.fillMaxSize().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Controlo", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Zona física do museu (leituras e atuadores).",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { vm.refresh(force = true) }) {
                            Icon(Icons.Filled.Refresh, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Atualizar")
                        }
                    }
                }
                items(s.data, key = { it.id }) { dev ->
                    DeviceCard(dev, onToggle = { on -> vm.toggleDevice(dev.id, on) })
                }
                item { Spacer(Modifier.height(12.dp)) }
            }
        }
    }
}

@Composable
private fun DeviceCard(device: Device, onToggle: (Boolean) -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(device.name, style = MaterialTheme.typography.titleMedium)
                val statusLabel = if (device.online) "Online" else "Offline (indisponível)"
                val statusColor = if (device.online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                Text(
                    statusLabel + (device.lastSeen?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = statusColor,
                )
            }
            if (device.kind == "sensor") {
                val tempTxt = device.temperatureC?.let { String.format(Locale.US, "%.1f °C", it) } ?: "-- °C"
                Text(tempTxt, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            } else {
                Switch(
                    checked = device.isOn == true,
                    onCheckedChange = onToggle,
                    enabled = device.online,
                )
            }
        }
    }
}

/** Ecrã Definições (T016): conta e logout (T076), configuração de ambiente (API, build Unity) e gestão da cache local. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: PhotosViewModel, session: Session, onLogout: () -> Unit, onBack: () -> Unit) {
    var clearedMsg by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Definições") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            Modifier.fillMaxSize().padding(innerPadding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Conta", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    SettingLine("Nome", session.name)
                    SettingLine("Email", session.email)
                    OutlinedButton(onClick = onLogout, modifier = Modifier.fillMaxWidth()) {
                        Text("Logout")
                    }
                }
            }

            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Ligação e Ambiente", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    SettingLine("Servidor API", BuildConfig.API_BASE_URL)
                    SettingLine("Módulo Unity 3D", if (BuildConfig.HAS_UNITY) "Integrado" else "Não incluído nesta build")
                    SettingLine("Versão da App", BuildConfig.VERSION_NAME)
                }
            }

            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Dados Locais", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Repõe os dados de demonstração locais e limpa a cache de fichas guardada no dispositivo.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = { vm.clearLocalData { clearedMsg = true } },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.Delete, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Limpar cache local")
                    }
                    if (clearedMsg) {
                        Text(
                            "Cache local limpa com sucesso.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingLine(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
