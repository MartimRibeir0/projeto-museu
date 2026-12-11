package pt.ipleiria.museuvirtual.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pt.ipleiria.museuvirtual.domain.CollectionFilter
import pt.ipleiria.museuvirtual.domain.OrderUtils
import pt.ipleiria.museuvirtual.domain.Photo

/**
 * Grelha de coleção com Coil ligada ao backend (T042/T069):
 * - Carrega miniaturas reais (`thumbnailUri` da API ou `content://` local) via Coil (`UriImage`).
 * - Permite atualizar a coleção a partir do servidor, filtrar por exposição e por categoria confirmada,
 *   abrir o detalhe/ficha de cada fotografia e eliminar fotografias no servidor com confirmação.
 */
@Composable
fun CollectionScreen(vm: PhotosViewModel, onOpen: (String) -> Unit, onAdd: () -> Unit) {
    LaunchedEffect(Unit) { vm.refresh() }
    val state by vm.collection.collectAsStateWithLifecycle()
    val exhibitions by vm.exhibitions.collectAsStateWithLifecycle()
    val deleteState by vm.deleteState.collectAsStateWithLifecycle()

    val focusManager = LocalFocusManager.current
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedExhibitionId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedCategory by rememberSaveable { mutableStateOf<String?>(null) }
    var reorderMode by rememberSaveable { mutableStateOf(false) }
    var draftOrderIds by rememberSaveable { mutableStateOf(ArrayList<String>()) }
    var savingOrder by remember { mutableStateOf(false) }
    var orderError by remember { mutableStateOf<String?>(null) }
    var photoToDelete by remember { mutableStateOf<Photo?>(null) }

    when (val s = state) {
        UiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        is UiState.Error -> EmptyState("Não foi possível carregar", s.message, Modifier.fillMaxSize()) {
            OutlinedButton(onClick = { vm.refresh(force = true) }) { Text("Tentar novamente") }
        }
        UiState.Empty -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            EmptyState("A tua coleção está vazia", "Junta fotografias e conta a história de cada uma.") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.refresh(force = true) }) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Atualizar")
                    }
                    Button(onClick = onAdd) { Text("Adicionar fotografias") }
                }
            }
        }
        is UiState.Content -> {
            val allPhotos = s.data
            val categories = remember(allPhotos) { CollectionFilter.availableConfirmedCategories(allPhotos) }

            // Se a categoria ou exposição selecionada deixar de existir após apagar/sincronizar, repõe o filtro.
            LaunchedEffect(exhibitions, selectedExhibitionId) {
                if (selectedExhibitionId != null && exhibitions.none { it.id == selectedExhibitionId }) {
                    selectedExhibitionId = null
                }
            }
            LaunchedEffect(categories, selectedCategory) {
                if (selectedCategory != null && categories.none { it.equals(selectedCategory, ignoreCase = true) }) {
                    selectedCategory = null
                }
            }

            val filteredPhotos = remember(allPhotos, exhibitions, searchQuery, selectedExhibitionId, selectedCategory) {
                CollectionFilter.apply(
                    photos = allPhotos,
                    titleQuery = searchQuery,
                    exhibitionId = selectedExhibitionId,
                    confirmedCategory = selectedCategory,
                    exhibitions = exhibitions,
                )
            }
            val pending = allPhotos.count { !it.hasCard }
            val hasActiveFilter = searchQuery.isNotBlank() || selectedExhibitionId != null || selectedCategory != null
            val deletingId = (deleteState as? DeletePhotoUiState.Deleting)?.photoId

            // Mantém a lista de reordenação sincronizada caso entrem ou saiam fotos.
            LaunchedEffect(allPhotos, selectedExhibitionId, reorderMode) {
                if (reorderMode) {
                    val baseIds = if (selectedExhibitionId != null && selectedCategory == null && searchQuery.isBlank()) {
                        exhibitions.firstOrNull { it.id == selectedExhibitionId }?.photoIds.orEmpty()
                    } else {
                        allPhotos.map { it.id }
                    }
                    if (draftOrderIds.isEmpty() || draftOrderIds.toSet() != baseIds.toSet()) {
                        draftOrderIds = ArrayList(baseIds)
                    }
                }
            }

            val reorderingExhibition = if (selectedExhibitionId != null && selectedCategory == null && searchQuery.isBlank()) {
                exhibitions.firstOrNull { it.id == selectedExhibitionId }
            } else {
                null
            }
            val photoById = remember(allPhotos) { allPhotos.associateBy { it.id } }
            val reorderTargetPhotos = remember(reorderMode, draftOrderIds, photoById) {
                if (reorderMode) draftOrderIds.mapNotNull { photoById[it] } else emptyList()
            }

            LazyVerticalGrid(
                GridCells.Adaptive(ThumbnailSizes.COLLECTION_GRID_MIN_DP),
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Coleção",
                                    style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.semantics { heading() },
                                )
                                val totalLabel = if (hasActiveFilter) {
                                    "${filteredPhotos.size} de ${allPhotos.size} fotografias"
                                } else {
                                    "${allPhotos.size} fotografias"
                                }
                                Text(
                                    totalLabel + if (pending > 0) " · $pending por concluir" else "",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!reorderMode && allPhotos.size > 1 && selectedCategory == null && searchQuery.isBlank()) {
                                TextButton(
                                    onClick = {
                                        orderError = null
                                        val initialIds = reorderingExhibition?.photoIds ?: allPhotos.map { it.id }
                                        draftOrderIds = ArrayList(initialIds)
                                        reorderMode = true
                                    },
                                ) {
                                    Text(if (reorderingExhibition != null) "Slots" else "Ordenar")
                                }
                            }
                            IconButton(onClick = { vm.refresh(force = true) }, enabled = !savingOrder) {
                                Icon(Icons.Filled.Refresh, contentDescription = "Atualizar coleção do servidor")
                            }
                            Button(onClick = onAdd, enabled = !reorderMode && !savingOrder) {
                                Icon(Icons.Filled.Add, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Nova")
                            }
                        }

                        if (reorderMode) {
                            OutlinedCard(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        if (reorderingExhibition != null) {
                                            "Reorganizar slots de \"${reorderingExhibition.name}\""
                                        } else {
                                            "Reorganizar ordem da coleção"
                                        },
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        if (reorderingExhibition != null) {
                                            "Usa as setas para definir o slot de cada fotografia no Museu 3D (Slot 1, Slot 2…) e guarda no servidor."
                                        } else {
                                            "Usa as setas em cada cartão para definir a posição lógica (#1, #2…) e guarda no servidor."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    orderError?.let {
                                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                    }
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            onClick = {
                                                reorderMode = false
                                                orderError = null
                                            },
                                            enabled = !savingOrder,
                                            modifier = Modifier.weight(1f),
                                        ) { Text("Cancelar") }
                                        Button(
                                            onClick = {
                                                savingOrder = true
                                                orderError = null
                                                val targetIds = draftOrderIds.toList()
                                                if (reorderingExhibition != null) {
                                                    vm.reorderExhibitionPhotos(
                                                        exhibitionId = reorderingExhibition.id,
                                                        orderedPhotoIds = targetIds,
                                                        onError = {
                                                            savingOrder = false
                                                            orderError = it
                                                        },
                                                    ) {
                                                        savingOrder = false
                                                        reorderMode = false
                                                    }
                                                } else {
                                                    vm.reorderCollection(
                                                        orderedPhotoIds = targetIds,
                                                        onError = {
                                                            savingOrder = false
                                                            orderError = it
                                                        },
                                                    ) {
                                                        savingOrder = false
                                                        reorderMode = false
                                                    }
                                                }
                                            },
                                            enabled = !savingOrder && draftOrderIds.size > 1,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text(if (savingOrder) "A guardar…" else "Guardar ordem")
                                        }
                                    }
                                }
                            }
                        }

                        if (deleteState is DeletePhotoUiState.Error) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    (deleteState as DeletePhotoUiState.Error).message,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = { vm.clearDeleteError() }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Filled.Close, contentDescription = "Fechar erro", modifier = Modifier.size(16.dp))
                                }
                            }
                        }

                        if (!reorderMode) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("Pesquisar fotografia por título…") },
                                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                trailingIcon = if (searchQuery.isNotEmpty()) {
                                    {
                                        IconButton(onClick = { searchQuery = "" }) {
                                            Icon(Icons.Filled.Close, contentDescription = "Limpar pesquisa")
                                        }
                                    }
                                } else {
                                    null
                                },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        if (exhibitions.isNotEmpty() && !reorderMode) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "Exposição",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    FilterChip(
                                        selected = selectedExhibitionId == null,
                                        onClick = { selectedExhibitionId = null },
                                        label = { Text("Todas") },
                                    )
                                    exhibitions.forEach { ex ->
                                        val selected = selectedExhibitionId == ex.id
                                        FilterChip(
                                            selected = selected,
                                            onClick = { selectedExhibitionId = if (selected) null else ex.id },
                                            label = { Text(ex.name) },
                                            leadingIcon = if (selected) ({ Icon(Icons.Filled.Check, null, Modifier.size(16.dp)) }) else null,
                                        )
                                    }
                                }
                            }
                        }

                        if (categories.isNotEmpty() && !reorderMode) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "Categoria",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    FilterChip(
                                        selected = selectedCategory == null,
                                        onClick = { selectedCategory = null },
                                        label = { Text("Todas") },
                                    )
                                    categories.forEach { cat ->
                                        val selected = selectedCategory?.equals(cat, ignoreCase = true) == true
                                        FilterChip(
                                            selected = selected,
                                            onClick = { selectedCategory = if (selected) null else cat },
                                            label = { Text(cat) },
                                            leadingIcon = if (selected) ({ Icon(Icons.Filled.Check, null, Modifier.size(16.dp)) }) else null,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (reorderMode) {
                    itemsIndexed(reorderTargetPhotos, key = { _, p -> p.id }) { index, p ->
                        ReorderPhotoCard(
                            photo = p,
                            slotLabel = if (reorderingExhibition != null) "Slot ${index + 1}" else "#${index + 1}",
                            canMoveEarlier = index > 0 && !savingOrder,
                            canMoveLater = index < reorderTargetPhotos.lastIndex && !savingOrder,
                            onMoveEarlier = {
                                draftOrderIds = ArrayList(OrderUtils.shiftItem(draftOrderIds, index, -1))
                            },
                            onMoveLater = {
                                draftOrderIds = ArrayList(OrderUtils.shiftItem(draftOrderIds, index, +1))
                            },
                        )
                    }
                } else if (filteredPhotos.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        EmptyState(
                            title = "Nenhuma fotografia encontrada",
                            text = "Nenhuma fotografia corresponde à pesquisa por título ou aos filtros selecionados.",
                        ) {
                            OutlinedButton(
                                onClick = {
                                    searchQuery = ""
                                    selectedExhibitionId = null
                                    selectedCategory = null
                                },
                            ) { Text("Limpar pesquisa e filtros") }
                        }
                    }
                } else {
                    itemsIndexed(filteredPhotos, key = { _, p -> p.id }) { idx, p ->
                        val slotBadge = if (selectedExhibitionId != null && selectedCategory == null && searchQuery.isBlank()) {
                            "Slot ${idx + 1}"
                        } else {
                            null
                        }
                        PhotoCard(
                            photo = p,
                            slotBadge = slotBadge,
                            isDeleting = deletingId == p.id,
                            onClick = { onOpen(p.id) },
                            onDeleteClick = { photoToDelete = p },
                        )
                    }
                }
            }
        }
    }

    val targetDelete = photoToDelete
    if (targetDelete != null) {
        val deletingNow = (deleteState as? DeletePhotoUiState.Deleting)?.photoId == targetDelete.id
        AlertDialog(
            onDismissRequest = { if (!deletingNow) photoToDelete = null },
            title = { Text("Eliminar fotografia?") },
            text = {
                Text(
                    if (targetDelete.title.isNotBlank()) {
                        "\"${targetDelete.title}\" será apagada do servidor, da coleção e das exposições."
                    } else {
                        "Esta fotografia será apagada do servidor, da coleção e das exposições."
                    },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !deletingNow,
                    onClick = {
                        vm.delete(targetDelete.id) {
                            photoToDelete = null
                        }
                        photoToDelete = null
                    },
                ) { Text("Eliminar") }
            },
            dismissButton = {
                TextButton(enabled = !deletingNow, onClick = { photoToDelete = null }) { Text("Cancelar") }
            },
        )
    }
}

@Composable
private fun PhotoCard(
    photo: Photo,
    slotBadge: String? = null,
    isDeleting: Boolean,
    onClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    val cardThumbDesc = when {
        photo.hasCard -> "Abrir ficha de ${photo.title}"
        photo.hasPendingAiLabels -> "Abrir ficha com sugestões da IA pendentes"
        else -> "Fotografia sem ficha, toca para preencher"
    }
    OutlinedCard(Modifier.fillMaxWidth().clickable(enabled = !isDeleting, onClickLabel = "Editar ficha", onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            UriImage(
                uri = photo.thumbnailUri,
                modifier = Modifier.fillMaxSize(),
                contentDescription = cardThumbDesc,
            )
            if (slotBadge != null) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.90f),
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                ) {
                    Text(
                        slotBadge,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            Box(
                modifier = Modifier.align(Alignment.TopEnd).size(ThumbnailSizes.MIN_TOUCH_TARGET_DP),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                    modifier = Modifier.size(36.dp),
                ) {
                    if (isDeleting) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        }
                    } else {
                        IconButton(
                            onClick = onDeleteClick,
                            modifier = Modifier.size(ThumbnailSizes.MIN_TOUCH_TARGET_DP),
                        ) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = "Eliminar ${photo.title.ifBlank { "fotografia" }}",
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (photo.hasCard) {
                Text(
                    photo.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    photo.confirmedLabels.joinToString(" · ") { it.name }.ifEmpty { "Sem categorias" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else if (photo.hasPendingAiLabels) {
                Text(
                    photo.title.ifBlank { "Revisão pendente" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text("Sugestões da IA por rever", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text("Sem ficha", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                Text("Toca para preencher", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ReorderPhotoCard(
    photo: Photo,
    slotLabel: String,
    canMoveEarlier: Boolean,
    canMoveLater: Boolean,
    onMoveEarlier: () -> Unit,
    onMoveLater: () -> Unit,
) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            UriImage(photo.thumbnailUri, Modifier.fillMaxSize())
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
            ) {
                Text(
                    slotLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                photo.title.ifBlank { "Sem título" },
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onMoveEarlier,
                    enabled = canMoveEarlier,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Subir posição", modifier = Modifier.size(18.dp))
                }
                OutlinedButton(
                    onClick = onMoveLater,
                    enabled = canMoveLater,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Descer posição", modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}
