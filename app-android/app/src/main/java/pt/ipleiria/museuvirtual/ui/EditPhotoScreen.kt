package pt.ipleiria.museuvirtual.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pt.ipleiria.museuvirtual.data.mergeLabelsPreservingConfirmed
import pt.ipleiria.museuvirtual.domain.CardRules
import pt.ipleiria.museuvirtual.domain.Label
import pt.ipleiria.museuvirtual.domain.LabelReview

/**
 * Ficha da fotografia (T044/T066/T067):
 * - Título, descrição, memória, revisão de sugestões reais da IA, categorias confirmadas e exposições.
 * - Distingue claramente sugestões candidatas da IA (`isPendingAi`) das categorias da ficha (`confirmed`),
 *   sem nunca apresentar `score` como percentagem/certeza.
 * - Permite aceitar, rejeitar ou editar cada sugestão e bloqueia a gravação enquanto a ficha estiver incompleta.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EditPhotoScreen(vm: PhotosViewModel, id: String, onBack: () -> Unit, onDone: (next: String?) -> Unit) {
    val photos by vm.photos.collectAsStateWithLifecycle()
    val exhibitions by vm.exhibitions.collectAsStateWithLifecycle()
    val analysisMap by vm.analysisStates.collectAsStateWithLifecycle()
    val analysisState = analysisMap[id] ?: AnalysisUiState.Idle
    val analysisInProgress = analysisState is AnalysisUiState.InProgress
    val saveMap by vm.saveStates.collectAsStateWithLifecycle()
    val saveState = saveMap[id] ?: SaveCardUiState.Idle
    val isSaving = saveState is SaveCardUiState.Saving
    val deleteState by vm.deleteState.collectAsStateWithLifecycle()
    val isDeleting = (deleteState as? DeletePhotoUiState.Deleting)?.photoId == id
    val photo = photos.firstOrNull { it.id == id }
    if (photo == null) {  // apagada entretanto ou id errado
        EmptyState("Fotografia não encontrada", "Pode ter sido apagada.", Modifier.fillMaxSize()) { Button(onClick = onBack) { Text("Voltar") } }
        return
    }

    var title by rememberSaveable(id) { mutableStateOf(photo.title) }
    var description by rememberSaveable(id) { mutableStateOf(photo.description) }
    var memory by rememberSaveable(id) { mutableStateOf(photo.memory) }
    var newLabel by rememberSaveable(id) { mutableStateOf("") }
    var newExhibition by rememberSaveable(id) { mutableStateOf("") }
    val labels = remember(id) { mutableStateListOf(*photo.labels.toTypedArray()) }
    val chosenEx = remember(id) { mutableStateListOf(*photo.exhibitionIds.toTypedArray()) }
    var errors by remember(id) { mutableStateOf(emptyMap<String, String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var editingLabelIndex by remember(id) { mutableStateOf<Int?>(null) }
    var editingLabelText by rememberSaveable(id) { mutableStateOf("") }
    var appliedTaskId by rememberSaveable(id) { mutableStateOf<String?>(null) }
    val canAnalyzeRemotely = !photo.uri.startsWith("content:")

    // Para fichas novas já no servidor e ainda sem etiquetas da IA, arranca a análise automaticamente uma vez.
    var autoTriggered by rememberSaveable(id) { mutableStateOf(false) }
    LaunchedEffect(id, canAnalyzeRemotely) {
        if (!autoTriggered && canAnalyzeRemotely && !photo.hasCard && photo.labels.none { it.fromAi } && analysisState is AnalysisUiState.Idle) {
            autoTriggered = true
            vm.analyzePhoto(id)
        }
    }

    // Quando a tarefa da IA termina (`done`), junta as categorias sugeridas preservando escolhas humanas/confirmadas.
    LaunchedEffect(analysisState) {
        val done = analysisState as? AnalysisUiState.Done ?: return@LaunchedEffect
        if (appliedTaskId != done.prediction.taskId) {
            appliedTaskId = done.prediction.taskId
            val merged = mergeLabelsPreservingConfirmed(labels.toList(), done.prediction.labels)
            labels.clear()
            labels.addAll(merged)
            errors = errors - "labels"
        }
    }

    DisposableEffect(id) {
        onDispose {
            if (vm.analysisStates.value[id] is AnalysisUiState.InProgress) {
                vm.cancelAnalysis(id)
            }
            vm.clearSaveState(id)
            vm.clearDeleteError()
        }
    }

    fun replaceLabels(updated: List<Label>) {
        labels.clear()
        labels.addAll(updated)
        errors = errors - "labels"
    }

    fun addHumanLabel(name: String) {
        val updated = LabelReview.addHuman(labels.toList(), name)
        replaceLabels(updated)
        newLabel = ""
    }

    fun openEditDialog(index: Int) {
        val current = labels.getOrNull(index) ?: return
        editingLabelIndex = index
        editingLabelText = current.name
    }

    fun addExhibition() {
        val n = newExhibition.trim()
        if (n.isEmpty()) return
        newExhibition = ""
        vm.createExhibition(
            name = n,
            onError = { msg -> errors = errors + ("exhibition" to msg) },
        ) { exId ->
            errors = errors - "exhibition"
            if (exId !in chosenEx) chosenEx += exId
        }
    }

    val pendingSuggestions = labels.mapIndexedNotNull { idx, lbl -> if (lbl.isPendingAi) idx to lbl else null }
    val confirmedCategories = labels.mapIndexedNotNull { idx, lbl -> if (lbl.confirmed) idx to lbl else null }
    val liveValidationErrors = CardRules.validate(title, labels, analysisInProgress = analysisInProgress)

    // Insets a zero: a barra de estado e a de navegação já vêm tratadas pelo Scaffold de MuseuApp.
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0),
                title = { Text(if (photo.hasCard) "Editar ficha" else "Nova ficha") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") } },
                actions = {
                    IconButton(onClick = { confirmDelete = true }, enabled = !isDeleting && !isSaving) {
                        Icon(Icons.Filled.Delete, "Apagar fotografia")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            UriImage(
                photo.uri,
                Modifier.fillMaxWidth().height(240.dp).clip(RoundedCornerShape(12.dp)),
                maxPx = 1200, contentScale = ContentScale.Fit,
            )
            OutlinedTextField(
                title,
                {
                    title = it
                    errors = errors - "title"
                },
                Modifier.fillMaxWidth(),
                label = { Text("Título *") }, singleLine = true,
                isError = "title" in errors,
                supportingText = { Text(errors["title"] ?: "${title.trim().length}/${CardRules.TITLE_MAX}") },
            )
            OutlinedTextField(description, { description = it }, Modifier.fillMaxWidth(), label = { Text("Descrição") }, minLines = 2)
            OutlinedTextField(
                memory, { memory = it }, Modifier.fillMaxWidth(),
                label = { Text("Memória") }, placeholder = { Text("O que aconteceu neste dia?") }, minLines = 3,
            )

            Text("Sugestões da IA para rever", style = MaterialTheme.typography.titleMedium)
            AiAnalysisSection(
                state = analysisState,
                canAnalyze = canAnalyzeRemotely,
                pendingCount = pendingSuggestions.size,
                detectedModelVersion = (analysisState as? AnalysisUiState.Done)?.prediction?.modelVersion
                    ?: labels.firstNotNullOfOrNull { it.modelVersion?.takeIf(String::isNotBlank) },
                onAnalyze = {
                    appliedTaskId = null
                    vm.analyzePhoto(id)
                },
                onCancel = { vm.cancelAnalysis(id) },
            )

            if (pendingSuggestions.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    pendingSuggestions.forEach { (idx, candidate) ->
                        PendingAiSuggestionRow(
                            label = candidate,
                            onAccept = { replaceLabels(LabelReview.accept(labels.toList(), idx)) },
                            onEdit = { openEditDialog(idx) },
                            onReject = { replaceLabels(LabelReview.reject(labels.toList(), idx)) },
                        )
                    }
                }
            }

            Text("Categorias da ficha", style = MaterialTheme.typography.titleMedium)
            if (confirmedCategories.isEmpty()) {
                Text(
                    "Ainda sem categorias confirmadas. Aceita ou edita uma sugestão da IA ou adiciona uma categoria própria.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    confirmedCategories.forEach { (idx, l) ->
                        val badge = if (l.fromAi) "${l.name} · aceite (IA)" else "${l.name} · humana"
                        InputChip(
                            selected = true,
                            onClick = { openEditDialog(idx) },
                            label = { Text(badge) },
                            leadingIcon = { Icon(Icons.Filled.Check, null, Modifier.size(18.dp)) },
                            trailingIcon = {
                                IconButton(onClick = { replaceLabels(LabelReview.reject(labels.toList(), idx)) }, Modifier.size(24.dp)) {
                                    Icon(Icons.Filled.Close, "Remover ${l.name}", Modifier.size(16.dp))
                                }
                            },
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    newLabel, { newLabel = it.take(CardRules.LABEL_MAX) }, Modifier.weight(1f),
                    label = { Text("Nova categoria humana") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { addHumanLabel(newLabel) }),
                )
                IconButton(onClick = { addHumanLabel(newLabel) }, enabled = newLabel.isNotBlank()) {
                    Icon(Icons.Filled.Add, "Adicionar categoria")
                }
            }
            errors["labels"]?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

            Text("Exposições", style = MaterialTheme.typography.titleMedium)
            if (exhibitions.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                exhibitions.forEach { e ->
                    val on = e.id in chosenEx
                    FilterChip(
                        selected = on,
                        onClick = { if (on) chosenEx -= e.id else chosenEx += e.id },
                        label = { Text(e.name) },
                        leadingIcon = if (on) ({ Icon(Icons.Filled.Check, null, Modifier.size(18.dp)) }) else null,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    newExhibition, { newExhibition = it.take(CardRules.EXHIBITION_MAX) }, Modifier.weight(1f),
                    label = { Text("Nova exposição") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { addExhibition() }),
                )
                IconButton(onClick = { addExhibition() }, enabled = newExhibition.isNotBlank() && !isSaving) { Icon(Icons.Filled.Add, "Criar exposição") }
            }
            errors["exhibition"]?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

            if (deleteState is DeletePhotoUiState.Error && (deleteState as DeletePhotoUiState.Error).photoId == id) {
                Text(
                    (deleteState as DeletePhotoUiState.Error).message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (saveState is SaveCardUiState.Error) {
                Text(
                    saveState.message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            } else if (saveState is SaveCardUiState.Saved) {
                Text(
                    "Ficha guardada com sucesso.",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            if (liveValidationErrors.isNotEmpty()) {
                Text(
                    liveValidationErrors.values.first(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Box(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Button(
                    onClick = {
                        vm.clearSaveState(id)
                        val currentErrors = CardRules.validate(title, labels, analysisInProgress = analysisInProgress)
                        errors = currentErrors
                        if (currentErrors.isEmpty()) {
                            vm.save(id, title, description, memory, labels.toList(), chosenEx.toList(), onDone)
                        }
                    },
                    enabled = liveValidationErrors.isEmpty() && !isSaving,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("A guardar ficha…")
                    } else {
                        Text(if (saveState is SaveCardUiState.Error) "Tentar guardar novamente" else "Guardar ficha")
                    }
                }
            }
        }
    }

    if (editingLabelIndex != null) {
        val idx = editingLabelIndex!!
        val original = labels.getOrNull(idx)
        AlertDialog(
            onDismissRequest = { editingLabelIndex = null },
            title = { Text(if (original?.fromAi == true) "Editar sugestão da IA" else "Editar categoria") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (original?.fromAi == true) {
                        Text(
                            "Ao editar o texto, esta sugestão passa a categoria humana confirmada.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedTextField(
                        value = editingLabelText,
                        onValueChange = { editingLabelText = it.take(CardRules.LABEL_MAX) },
                        label = { Text("Categoria") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = editingLabelText.trim().isNotEmpty(),
                    onClick = {
                        replaceLabels(LabelReview.edit(labels.toList(), idx, editingLabelText))
                        editingLabelIndex = null
                    },
                ) { Text("Guardar") }
            },
            dismissButton = {
                TextButton(onClick = { editingLabelIndex = null }) { Text("Cancelar") }
            },
        )
    }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { if (!isDeleting) confirmDelete = false },
        title = { Text("Apagar fotografia?") },
        text = { Text("É eliminada do servidor, da coleção e das exposições. A fotografia original na galeria do telemóvel não é apagada.") },
        confirmButton = {
            TextButton(
                enabled = !isDeleting,
                onClick = {
                    confirmDelete = false
                    vm.delete(id, then = onBack)
                },
            ) { Text("Apagar") }
        },
        dismissButton = {
            TextButton(enabled = !isDeleting, onClick = { confirmDelete = false }) { Text("Cancelar") }
        },
    )
}

@Composable
private fun PendingAiSuggestionRow(
    label: Label,
    onAccept: () -> Unit,
    onEdit: () -> Unit,
    onReject: () -> Unit,
) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(label.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(
                    label.suggestionRelevanceHint() + " (não confirmada)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onAccept) {
                Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Aceitar")
            }
            IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.Edit, contentDescription = "Editar sugestão ${label.name}", modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onReject, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.Close, contentDescription = "Rejeitar sugestão ${label.name}", modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun AiAnalysisSection(
    state: AnalysisUiState,
    canAnalyze: Boolean,
    pendingCount: Int,
    detectedModelVersion: String?,
    onAnalyze: () -> Unit,
    onCancel: () -> Unit,
) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (state) {
                is AnalysisUiState.InProgress -> {
                    val statusLabel = if (state.status == "running") "em execução" else "em fila"
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Column(Modifier.weight(1f)) {
                            Text("A analisar fotografia com IA ($statusLabel)…", style = MaterialTheme.typography.bodyMedium)
                            state.taskId?.let {
                                Text(
                                    "Tarefa: $it",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        TextButton(onClick = onCancel) { Text("Cancelar") }
                    }
                }
                is AnalysisUiState.Done -> {
                    val count = state.prediction.labels.size
                    val ver = state.prediction.modelVersion ?: detectedModelVersion
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                when {
                                    count == 0 -> "A IA não encontrou sugestões suficientemente relevantes. Adiciona categorias manualmente."
                                    pendingCount > 0 -> "Sugestões automáticas (podem conter erros): aceita, edita ou rejeita as $pendingCount pendentes."
                                    else -> "Sugestões da IA revistas."
                                },
                                style = MaterialTheme.typography.bodySmall,
                            )
                            ver?.let {
                                Text(
                                    "Modelo: $it",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        IconButton(onClick = onAnalyze, enabled = canAnalyze) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Repetir análise IA")
                        }
                    }
                }
                is AnalysisUiState.Error -> {
                    Text(
                        state.message,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = onAnalyze, enabled = canAnalyze, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("  Tentar análise novamente")
                    }
                }
                AnalysisUiState.Idle -> {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                when {
                                    !canAnalyze -> "Rascunho local: envia primeiro a fotografia ao servidor para usar a IA."
                                    pendingCount > 0 -> "Tens $pendingCount ${if (pendingCount == 1) "sugestão candidata da IA por rever" else "sugestões candidatas da IA por rever"}."
                                    else -> "Pedir sugestões automáticas de categorias ao modelo de IA (sujeitas a revisão humana)."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            detectedModelVersion?.let {
                                Text(
                                    "Modelo: $it",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        OutlinedButton(onClick = onAnalyze, enabled = canAnalyze) {
                            Text("Analisar IA")
                        }
                    }
                }
            }
        }
    }
}
