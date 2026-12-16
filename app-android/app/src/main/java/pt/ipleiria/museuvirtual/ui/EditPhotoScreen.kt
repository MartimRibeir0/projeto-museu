package pt.ipleiria.museuvirtual.ui

import android.net.Uri
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.material3.Surface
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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pt.ipleiria.museuvirtual.data.AndroidReverseGeocoder
import pt.ipleiria.museuvirtual.data.ExifGpsExtractor
import pt.ipleiria.museuvirtual.data.LOCATION_NOT_IDENTIFIED_PLACEHOLDER
import pt.ipleiria.museuvirtual.data.mergeLabelsPreservingConfirmed
import pt.ipleiria.museuvirtual.domain.CardRules
import pt.ipleiria.museuvirtual.domain.Label
import pt.ipleiria.museuvirtual.domain.LabelReview
import pt.ipleiria.museuvirtual.domain.NetworkErrors

/**
 * Ficha da fotografia (T044/T066/T067/T090):
 * - Título, descrição, memória, revisão de sugestões reais da IA, categorias confirmadas e exposições.
 * - Distingue claramente sugestões candidatas da IA (`isPendingAi`) das categorias da ficha (`confirmed`),
 *   sem nunca apresentar `score` como percentagem/certeza.
 * - Suporta estados sem rede (banner explicativo, fallback de miniatura em cache e preservação dos dados no ecrã),
 *   validações por campo em tempo real e navegação acessível com alvos >= 48.dp e semântica para leitor de ecrã.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EditPhotoScreen(vm: PhotosViewModel, id: String, onBack: () -> Unit, onDone: (next: String?) -> Unit) {
    val photos by vm.photos.collectAsStateWithLifecycle()
    val exhibitions by vm.exhibitions.collectAsStateWithLifecycle()
    val isOffline by vm.isOffline.collectAsStateWithLifecycle()
    val analysisMap by vm.analysisStates.collectAsStateWithLifecycle()
    val analysisState = analysisMap[id] ?: AnalysisUiState.Idle
    val analysisInProgress = analysisState is AnalysisUiState.InProgress
    val saveMap by vm.saveStates.collectAsStateWithLifecycle()
    val saveState = saveMap[id] ?: SaveCardUiState.Idle
    val isSaving = saveState is SaveCardUiState.Saving
    val deleteState by vm.deleteState.collectAsStateWithLifecycle()
    val isDeleting = (deleteState as? DeletePhotoUiState.Deleting)?.photoId == id
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current

    val photo = photos.firstOrNull { it.id == id }
    if (photo == null) { // apagada entretanto ou id errado
        EmptyState("Fotografia não encontrada", "Pode ter sido apagada.", Modifier.fillMaxSize()) {
            Button(onClick = onBack) { Text("Voltar à coleção") }
        }
        return
    }

    var title by rememberSaveable(id) { mutableStateOf(photo.title) }
    var titleTouched by rememberSaveable(id) { mutableStateOf(false) }
    var description by rememberSaveable(id) { mutableStateOf(photo.description) }
    var memory by rememberSaveable(id) { mutableStateOf(photo.memory) }
    var location by rememberSaveable(id) { mutableStateOf(photo.location) }
    var locationManuallyEdited by rememberSaveable(id) { mutableStateOf(false) }
    var locationLookupAttempted by rememberSaveable(id) { mutableStateOf(false) }
    var resolvingLocation by remember(id) { mutableStateOf(false) }
    var newLabel by rememberSaveable(id) { mutableStateOf("") }
    var newExhibition by rememberSaveable(id) { mutableStateOf("") }
    val labels = remember(id) { mutableStateListOf(*photo.labels.toTypedArray()) }
    val chosenEx = remember(id) { mutableStateListOf(*photo.exhibitionIds.toTypedArray()) }
    var errors by remember(id) { mutableStateOf(emptyMap<String, String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var editingLabelIndex by remember(id) { mutableStateOf<Int?>(null) }
    var editingLabelText by rememberSaveable(id) { mutableStateOf("") }
    var appliedTaskId by rememberSaveable(id) { mutableStateOf<String?>(null) }
    val canAnalyzeRemotely = !photo.isLocalDraft
    val otherPendingCount = remember(photos, id) { photos.count { !it.hasCard && it.id != id } }
    val deleteErrorForThis = (deleteState as? DeletePhotoUiState.Error)?.takeIf { it.photoId == id }
    val effectiveOffline = isOffline ||
        (analysisState as? AnalysisUiState.Error)?.isOffline == true ||
        (saveState as? SaveCardUiState.Error)?.isOffline == true ||
        (deleteErrorForThis != null && NetworkErrors.isOffline( java.io.IOException(deleteErrorForThis.message) ))

    // Preenchimento automático assíncrono da localização a partir de EXIF GPS + Android Geocoder, sem sobrescrever edição manual.
    LaunchedEffect(id) {
        if (location.isNotBlank() || locationManuallyEdited || locationLookupAttempted) return@LaunchedEffect
        locationLookupAttempted = true
        val preExtractedGps = vm.pendingGpsFor(id)
        if (preExtractedGps == null && !photo.isLocalDraft) return@LaunchedEffect

        resolvingLocation = true
        val resolved = try {
            val coords = preExtractedGps ?: withContext(Dispatchers.IO) {
                runCatching { ExifGpsExtractor.extractFromUri(context, Uri.parse(photo.uri)) }.getOrNull()
            }
            coords?.let { AndroidReverseGeocoder(context).reverseGeocode(it) }
        } catch (_: Exception) {
            null
        } finally {
            resolvingLocation = false
        }
        if (!locationManuallyEdited && location.isBlank() && !resolved.isNullOrBlank()) {
            location = resolved
        }
    }

    // Para fichas novas já no servidor, online e ainda sem etiquetas da IA, arranca a análise automaticamente uma vez.
    var autoTriggered by rememberSaveable(id) { mutableStateOf(false) }
    LaunchedEffect(id, canAnalyzeRemotely, isOffline) {
        if (!autoTriggered && canAnalyzeRemotely && !isOffline && !photo.hasCard && photo.labels.none { it.fromAi } && analysisState is AnalysisUiState.Idle) {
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

    val draftLabelError = CardRules.validateDraftLabel(labels, newLabel)
    val draftExhibitionError = CardRules.validateDraftExhibition(newExhibition)

    fun addHumanLabel(name: String) {
        val draftErr = CardRules.validateDraftLabel(labels, name)
        if (draftErr != null || name.isBlank()) return
        val updated = LabelReview.addHuman(labels.toList(), name)
        replaceLabels(updated)
        newLabel = ""
        focusManager.clearFocus()
    }

    fun openEditDialog(index: Int) {
        val current = labels.getOrNull(index) ?: return
        editingLabelIndex = index
        editingLabelText = current.name
    }

    fun addExhibition() {
        val draftErr = CardRules.validateDraftExhibition(newExhibition)
        val n = newExhibition.trim()
        if (n.isEmpty() || draftErr != null) return
        newExhibition = ""
        focusManager.clearFocus()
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
    val liveValidationErrors = CardRules.validate(
        title = title,
        labels = labels,
        analysisInProgress = analysisInProgress,
        description = description,
        memory = memory,
        location = location,
    )
    val titleFieldError = errors["title"] ?: liveValidationErrors["title"]?.takeIf {
        titleTouched || title.trim().length > CardRules.TITLE_MAX
    }
    val descriptionFieldError = errors["description"] ?: liveValidationErrors["description"]
    val memoryFieldError = errors["memory"] ?: liveValidationErrors["memory"]
    val locationFieldError = errors["location"] ?: liveValidationErrors["location"]
    val labelsSectionError = errors["labels"] ?: liveValidationErrors["labels"]?.takeIf {
        labels.size > CardRules.LABELS_MAX
    }

    // Insets a zero: a barra de estado e a de navegação já vêm tratadas pelo Scaffold de MuseuApp.
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0),
                title = {
                    Column {
                        Text(
                            if (photo.hasCard) "Editar ficha" else "Nova ficha",
                            style = MaterialTheme.typography.titleLarge,
                        )
                        if (!photo.hasCard && otherPendingCount > 0) {
                            Text(
                                "1 de ${otherPendingCount + 1} fichas por concluir",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar")
                    }
                },
                actions = {
                    IconButton(onClick = { confirmDelete = true }, enabled = !isDeleting && !isSaving) {
                        Icon(Icons.Filled.Delete, contentDescription = "Apagar fotografia")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (!photo.hasCard) {
                Text(
                    "Preenche o título obrigatório, revê eventuais sugestões da IA e associa categorias ou exposições.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (photo.isLocalDraft) {
                StatusBanner(
                    title = "Rascunho local",
                    body = "Esta fotografia ainda não foi enviada ao servidor. Podes preencher e guardar a ficha localmente; a análise da IA requer envio prévio.",
                    isWarning = false,
                )
            } else if (effectiveOffline) {
                StatusBanner(
                    title = "Sem ligação ao servidor",
                    body = "Estás a consultar dados em cache e o que escreveres mantém-se neste ecrã. Podes adicionar categorias humanas e voltar a tentar quando houver rede.",
                    isWarning = true,
                    actionLabel = "Verificar ligação",
                    onAction = { vm.refresh(force = true) },
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                UriImage(
                    uri = photo.uri,
                    fallbackUri = photo.thumbnailUri,
                    contentDescription = if (title.isNotBlank()) {
                        "Pré-visualização da fotografia ${title.trim()}"
                    } else {
                        "Pré-visualização da fotografia da ficha"
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(ThumbnailSizes.CARD_PREVIEW_HEIGHT_DP)
                        .clip(RoundedCornerShape(12.dp)),
                    maxPx = PREVIEW_MAX_PX,
                    contentScale = ContentScale.Fit,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (photo.hasCard) "Estado: ficha completa" else "Estado: ficha por concluir",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (photo.hasCard) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    photo.dimensionsLabel?.let { dims ->
                        Text(
                            dims,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            SectionHeading("Dados da ficha")

            OutlinedTextField(
                value = title,
                onValueChange = {
                    title = it
                    titleTouched = true
                    errors = errors - "title"
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Título (obrigatório)") },
                placeholder = { Text("Ex.: Pôr do sol na Nazaré") },
                singleLine = true,
                isError = titleFieldError != null,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Next,
                ),
                keyboardActions = KeyboardActions(
                    onNext = { focusManager.moveFocus(FocusDirection.Down) },
                ),
                supportingText = {
                    Text(titleFieldError ?: "Obrigatório · ${title.trim().length}/${CardRules.TITLE_MAX}")
                },
            )

            OutlinedTextField(
                value = description,
                onValueChange = {
                    description = it
                    errors = errors - "description"
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Descrição") },
                placeholder = { Text("Contexto breve da fotografia ou do local") },
                minLines = 2,
                isError = descriptionFieldError != null,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                ),
                supportingText = {
                    Text(descriptionFieldError ?: "Opcional · ${description.trim().length}/${CardRules.DESCRIPTION_MAX}")
                },
            )

            OutlinedTextField(
                value = memory,
                onValueChange = {
                    memory = it
                    errors = errors - "memory"
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Memória pessoal") },
                placeholder = { Text("O que aconteceu neste dia?") },
                minLines = 3,
                isError = memoryFieldError != null,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                ),
                supportingText = {
                    Text(memoryFieldError ?: "Opcional · ${memory.trim().length}/${CardRules.MEMORY_MAX}")
                },
            )

            OutlinedTextField(
                value = location,
                onValueChange = {
                    location = it
                    locationManuallyEdited = true
                    errors = errors - "location"
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Localização") },
                placeholder = { Text(LOCATION_NOT_IDENTIFIED_PLACEHOLDER) },
                singleLine = true,
                isError = locationFieldError != null,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Next,
                ),
                keyboardActions = KeyboardActions(
                    onNext = { focusManager.moveFocus(FocusDirection.Down) },
                ),
                trailingIcon = {
                    when {
                        resolvingLocation -> CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        location.isNotEmpty() -> IconButton(
                            onClick = {
                                location = ""
                                locationManuallyEdited = true
                                errors = errors - "location"
                            },
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Limpar localização")
                        }
                    }
                },
                supportingText = {
                    Text(locationFieldError ?: "Opcional · ${location.trim().length}/${CardRules.LOCATION_MAX}")
                },
            )

            SectionHeading("Sugestões da IA para rever")
            AiAnalysisSection(
                state = analysisState,
                canAnalyze = canAnalyzeRemotely,
                isOffline = effectiveOffline,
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

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionHeading("Categorias da ficha")
                Text(
                    "${confirmedCategories.size}/${CardRules.LABELS_MAX} confirmadas",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (confirmedCategories.isEmpty()) {
                Text(
                    "Ainda sem categorias confirmadas. Aceita ou edita uma sugestão da IA acima ou escreve uma categoria própria.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    "Toca numa categoria para a editar ou remover.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    confirmedCategories.forEach { (idx, l) ->
                        val badge = if (l.fromAi) "${l.name} · aceite (IA)" else "${l.name} · humana"
                        InputChip(
                            selected = true,
                            onClick = { openEditDialog(idx) },
                            modifier = Modifier.semantics {
                                contentDescription = "Categoria confirmada $badge. Toca para editar ou remover."
                            },
                            label = { Text(badge, style = MaterialTheme.typography.bodyMedium) },
                            leadingIcon = { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            trailingIcon = {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = "Remover ${l.name}",
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clickable(onClickLabel = "Remover categoria ${l.name}") {
                                            replaceLabels(LabelReview.reject(labels.toList(), idx))
                                        },
                                )
                            },
                        )
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedTextField(
                    value = newLabel,
                    onValueChange = { newLabel = it },
                    modifier = Modifier.weight(1f),
                    label = { Text("Nova categoria humana") },
                    placeholder = { Text("Ex.: Família, Praia, Retrato") },
                    singleLine = true,
                    isError = draftLabelError != null,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { addHumanLabel(newLabel) }),
                    supportingText = {
                        Text(
                            draftLabelError
                                ?: if (newLabel.isEmpty()) {
                                    "Até ${CardRules.LABEL_MAX} caracteres por categoria"
                                } else {
                                    "${newLabel.trim().length}/${CardRules.LABEL_MAX} caracteres"
                                },
                        )
                    },
                )
                IconButton(
                    onClick = { addHumanLabel(newLabel) },
                    enabled = newLabel.trim().isNotEmpty() && draftLabelError == null,
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "Adicionar categoria humana")
                }
            }
            labelsSectionError?.let {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            SectionHeading("Exposições")
            Text(
                "Seleciona as exposições onde esta fotografia deve aparecer no Museu 3D ou cria uma nova.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (exhibitions.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    exhibitions.forEach { e ->
                        val on = e.id in chosenEx
                        FilterChip(
                            selected = on,
                            onClick = { if (on) chosenEx -= e.id else chosenEx += e.id },
                            label = { Text(e.name, style = MaterialTheme.typography.bodyMedium) },
                            leadingIcon = if (on) ({ Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }) else null,
                        )
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val exhibitionError = draftExhibitionError ?: errors["exhibition"]
                OutlinedTextField(
                    value = newExhibition,
                    onValueChange = {
                        newExhibition = it
                        errors = errors - "exhibition"
                    },
                    modifier = Modifier.weight(1f),
                    label = { Text("Nova exposição") },
                    placeholder = { Text("Ex.: Verão 2026") },
                    singleLine = true,
                    isError = exhibitionError != null,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { addExhibition() }),
                    supportingText = {
                        Text(
                            exhibitionError
                                ?: if (newExhibition.isEmpty()) {
                                    "Opcional · até ${CardRules.EXHIBITION_MAX} caracteres"
                                } else {
                                    "${newExhibition.trim().length}/${CardRules.EXHIBITION_MAX} caracteres"
                                },
                        )
                    },
                )
                IconButton(
                    onClick = { addExhibition() },
                    enabled = newExhibition.trim().isNotEmpty() && draftExhibitionError == null && !isSaving,
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "Criar exposição")
                }
            }

            if (deleteErrorForThis != null) {
                ErrorBanner(deleteErrorForThis.message)
            }
            if (saveState is SaveCardUiState.Error) {
                ErrorBanner(saveState.message)
            } else if (saveState is SaveCardUiState.Saved) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Text(
                        "Ficha guardada com sucesso.",
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            if (liveValidationErrors.isNotEmpty()) {
                ValidationChecklistBanner(liveValidationErrors.values.toList())
            }

            Box(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                val saveButtonLabel = when {
                    saveState is SaveCardUiState.Error -> "Tentar guardar novamente"
                    otherPendingCount == 1 -> "Guardar e abrir próxima ficha (1 restante)"
                    otherPendingCount > 1 -> "Guardar e abrir próxima ficha ($otherPendingCount restantes)"
                    else -> "Guardar ficha"
                }
                Button(
                    onClick = {
                        titleTouched = true
                        vm.clearSaveState(id)
                        val currentErrors = CardRules.validate(
                            title = title,
                            labels = labels,
                            analysisInProgress = analysisInProgress,
                            description = description,
                            memory = memory,
                            location = location,
                        )
                        errors = currentErrors
                        if (currentErrors.isEmpty()) {
                            vm.save(id, title, description, memory, labels.toList(), chosenEx.toList(), onDone, location = location)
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
                        Text(saveButtonLabel)
                    }
                }
            }
        }
    }

    if (editingLabelIndex != null) {
        val idx = editingLabelIndex!!
        val original = labels.getOrNull(idx)
        val trimmedEdit = editingLabelText.trim()
        val editLengthError = when {
            editingLabelText.isNotEmpty() && trimmedEdit.isEmpty() -> "A categoria não pode conter apenas espaços."
            trimmedEdit.length > CardRules.LABEL_MAX -> "Máximo de ${CardRules.LABEL_MAX} caracteres."
            else -> null
        }
        AlertDialog(
            onDismissRequest = { editingLabelIndex = null },
            title = { Text(if (original?.fromAi == true) "Editar sugestão da IA" else "Editar categoria") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (original?.fromAi == true) {
                        Text(
                            "Ao editar o texto, esta sugestão passa a categoria humana confirmada.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedTextField(
                        value = editingLabelText,
                        onValueChange = { editingLabelText = it },
                        label = { Text("Categoria") },
                        singleLine = true,
                        isError = editLengthError != null,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            imeAction = ImeAction.Done,
                        ),
                        supportingText = {
                            Text(editLengthError ?: "${trimmedEdit.length}/${CardRules.LABEL_MAX} caracteres")
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = trimmedEdit.isNotEmpty() && editLengthError == null,
                    onClick = {
                        replaceLabels(LabelReview.edit(labels.toList(), idx, editingLabelText))
                        editingLabelIndex = null
                    },
                ) { Text("Guardar") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (original != null) {
                        TextButton(
                            onClick = {
                                replaceLabels(LabelReview.reject(labels.toList(), idx))
                                editingLabelIndex = null
                            },
                        ) {
                            Text("Remover", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    TextButton(onClick = { editingLabelIndex = null }) { Text("Cancelar") }
                }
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
private fun SectionHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
private fun StatusBanner(
    title: String,
    body: String,
    isWarning: Boolean,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val containerColor = if (isWarning) {
        MaterialTheme.colorScheme.tertiaryContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (isWarning) {
        MaterialTheme.colorScheme.onTertiaryContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (isWarning) Icons.Filled.Warning else Icons.Filled.Info,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor,
                )
            }
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = contentColor,
            )
            if (actionLabel != null && onAction != null) {
                TextButton(onClick = onAction, modifier = Modifier.align(Alignment.End)) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(actionLabel)
                }
            }
        }
    }
}

@Composable
private fun ErrorBanner(message: String) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(
            Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                Icons.Filled.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(20.dp),
            )
            Text(
                message,
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun ValidationChecklistBanner(items: List<String>) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "Para concluir e guardar a ficha:",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            items.forEach { msg ->
                Text(
                    "• $msg",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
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
            Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(
                    label.suggestionRelevanceHint() + " (por confirmar)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onAccept) {
                Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Aceitar")
            }
            IconButton(onClick = onEdit) {
                Icon(Icons.Filled.Edit, contentDescription = "Editar sugestão ${label.name}", modifier = Modifier.size(20.dp))
            }
            IconButton(onClick = onReject) {
                Icon(Icons.Filled.Close, contentDescription = "Rejeitar sugestão ${label.name}", modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun AiAnalysisSection(
    state: AnalysisUiState,
    canAnalyze: Boolean,
    isOffline: Boolean,
    pendingCount: Int,
    detectedModelVersion: String?,
    onAnalyze: () -> Unit,
    onCancel: () -> Unit,
) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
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
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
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
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                when {
                                    count == 0 -> "A IA não encontrou sugestões suficientemente relevantes. Adiciona categorias manualmente abaixo."
                                    pendingCount > 0 -> "Sugestões automáticas (podem conter erros): aceita, edita ou rejeita ${if (pendingCount == 1) "a sugestão pendente" else "as $pendingCount pendentes"}."
                                    else -> "Sugestões da IA revistas."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            ver?.let {
                                Text(
                                    "Modelo: $it",
                                    style = MaterialTheme.typography.bodySmall,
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
                        color = if (state.isOffline) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedButton(onClick = onAnalyze, enabled = canAnalyze, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (state.isOffline) "Tentar análise quando houver rede" else "Tentar análise novamente")
                    }
                }
                AnalysisUiState.Idle -> {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                when {
                                    !canAnalyze -> "Rascunho local: envia primeiro a fotografia ao servidor para pedir sugestões da IA."
                                    pendingCount > 0 -> "Tens $pendingCount ${if (pendingCount == 1) "sugestão candidata da IA por rever" else "sugestões candidatas da IA por rever"}."
                                    isOffline -> "Sem ligação ao servidor para pedir sugestões automáticas. Podes adicionar categorias humanas abaixo."
                                    else -> "Pedir sugestões automáticas de categorias ao modelo de IA (sujeitas a revisão humana)."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            detectedModelVersion?.let {
                                Text(
                                    "Modelo: $it",
                                    style = MaterialTheme.typography.bodySmall,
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
