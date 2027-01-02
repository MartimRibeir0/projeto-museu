package pt.ipleiria.museuvirtual.domain

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.Normalizer
import java.util.Locale
import javax.net.ssl.SSLException

/** Categoria da fotografia. fromAi = sugerida pelo modelo (T044/T066/T067: distinguir candidata IA de categoria humana). */
data class Label(
    val name: String,
    val fromAi: Boolean = false,
    val score: Float? = null,
    val confirmed: Boolean = !fromAi,
    val modelVersion: String? = null,
) {
    /** Candidata pendente da IA: ainda aguarda aceitação/rejeição/edição da pessoa. */
    val isPendingAi: Boolean get() = fromAi && !confirmed

    /**
     * Descritor qualitativo de relevância da sugestão, sem nunca apresentar `score` como percentagem/certeza (T067 / contracts/v1.md §3).
     */
    fun suggestionRelevanceHint(): String = when {
        !fromAi -> ""
        score == null -> "sugestão IA"
        score >= 0.80f -> "sugestão IA · relevância alta"
        score >= 0.55f -> "sugestão IA · relevância moderada"
        else -> "sugestão IA · relevância baixa"
    }
}

/** Operações puras de revisão de etiquetas (aceitar, rejeitar, editar e adicionar), mantendo categorias humanas distintas das candidatas (T067). */
object LabelReview {
    /** Aceita uma sugestão da IA como categoria confirmada da ficha. */
    fun accept(labels: List<Label>, index: Int): List<Label> = labels.mapIndexed { i, lbl ->
        if (i == index && lbl.fromAi) lbl.copy(confirmed = true) else lbl
    }

    /** Rejeita (remove) uma sugestão ou categoria na posição indicada. */
    fun reject(labels: List<Label>, index: Int): List<Label> = labels.filterIndexed { i, _ -> i != index }

    /**
     * Edita o texto de uma etiqueta existente (sugestão IA ou humana):
     * ao editar uma sugestão da IA, passa a categoria humana confirmada (`fromAi = false`, `confirmed = true`, `score = null`),
     * evitando duplicados insensíveis a maiúsculas.
     */
    fun edit(labels: List<Label>, index: Int, rawNewName: String): List<Label> {
        if (index !in labels.indices) return labels
        val trimmed = rawNewName.trim().take(CardRules.LABEL_MAX)
        if (trimmed.isEmpty()) return labels
        val duplicateIdx = labels.indexOfFirst { it.name.equals(trimmed, ignoreCase = true) }
        val editedHuman = Label(name = trimmed, fromAi = false, score = null, confirmed = true, modelVersion = null)
        return if (duplicateIdx >= 0 && duplicateIdx != index) {
            // Se o novo nome coincidir com outra etiqueta existente, funde numa única categoria humana confirmada.
            labels.mapIndexedNotNull { i, existing ->
                when (i) {
                    index -> null
                    duplicateIdx -> editedHuman
                    else -> existing
                }
            }
        } else {
            labels.mapIndexed { i, existing ->
                if (i != index) {
                    existing
                } else if (existing.fromAi || !existing.name.equals(trimmed, ignoreCase = false)) {
                    editedHuman
                } else {
                    existing.copy(confirmed = true)
                }
            }
        }
    }

    /** Adiciona uma categoria escrita pela pessoa (ou promove uma candidata IA com o mesmo nome a categoria humana confirmada). */
    fun addHuman(labels: List<Label>, rawName: String): List<Label> {
        val trimmed = rawName.trim().take(CardRules.LABEL_MAX)
        if (trimmed.isEmpty()) return labels
        val existingIdx = labels.indexOfFirst { it.name.equals(trimmed, ignoreCase = true) }
        val human = Label(name = trimmed, fromAi = false, score = null, confirmed = true, modelVersion = null)
        return if (existingIdx < 0) {
            labels + human
        } else if (!labels[existingIdx].confirmed || labels[existingIdx].fromAi) {
            labels.mapIndexed { i, l -> if (i == existingIdx) human else l }
        } else {
            labels
        }
    }
}

/** Resultado final de uma análise de IA sobre uma fotografia (`POST /photos/{id}/analyze` + `GET /analysis/{taskId}`, T066). */
data class AiPrediction(
    val taskId: String,
    val labels: List<Label>,
    val modelVersion: String?,
)

/** Coordenadas GPS extraídas dos metadados EXIF originais (usadas apenas em memória para geocoding reverso). */
data class GpsCoordinates(
    val latitude: Double,
    val longitude: Double,
) {
    fun isValid(): Boolean =
        latitude.isFinite() &&
            longitude.isFinite() &&
            latitude in -90.0..90.0 &&
            longitude in -180.0..180.0 &&
            !(latitude == 0.0 && longitude == 0.0)
}

data class Photo(
    val id: String,
    val uri: String,  // ficheiro (API) ou content:// (escolhida no telemóvel, ainda sem upload)
    val width: Int,
    val height: Int,
    val title: String,
    val description: String,
    val memory: String,
    val labels: List<Label>,
    val exhibitionIds: List<String>,
    val thumbnailUri: String = uri,  // miniatura da API (ou o próprio uri para fotografias locais)
    val position: Int = 0,          // posição/ordem lógica estável da coleção (T088)
    val location: String = "",      // nome final da localização (ex.: "Leiria, Portugal"), opcional
) {
    val confirmedLabels: List<Label> get() = labels.filter { it.confirmed }
    val hasPendingAiLabels: Boolean get() = labels.any { it.isPendingAi }
    val hasCard: Boolean get() = title.isNotBlank() && !hasPendingAiLabels  // ficha completa: título preenchido e sem sugestões pendentes da IA
    val isLocalDraft: Boolean get() = uri.startsWith("content:")
    val dimensionsLabel: String? get() = if (width > 0 && height > 0) "$width × $height px" else null
}

data class Exhibition(val id: String, val name: String, val description: String, val photoIds: List<String>)

/** Utilitários puros para reorganizar a ordem lógica de IDs / posições de slot (T088). */
object OrderUtils {
    /** Move o elemento em `fromIndex` para `toIndex` mantendo os restantes na sua ordem relativa. */
    fun <T> moveItem(list: List<T>, fromIndex: Int, toIndex: Int): List<T> {
        if (fromIndex !in list.indices || toIndex !in list.indices || fromIndex == toIndex) return list
        val mutable = list.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        return mutable
    }

    /** Move um elemento uma posição para trás (`delta = -1`) ou para a frente (`delta = +1`). */
    fun <T> shiftItem(list: List<T>, index: Int, delta: Int): List<T> =
        moveItem(list, index, (index + delta).coerceIn(0, (list.size - 1).coerceAtLeast(0)))
}

/** Pesquisa textual por título e filtros simples por exposição e/ou categoria confirmada, sem pesquisa semântica (T069/T088/T089). */
object CollectionFilter {
    fun apply(
        photos: List<Photo>,
        titleQuery: String = "",
        exhibitionId: String? = null,
        confirmedCategory: String? = null,
        exhibitions: List<Exhibition> = emptyList(),
    ): List<Photo> {
        val exOrderedIds = exhibitionId?.let { exId ->
            exhibitions.firstOrNull { it.id == exId }?.photoIds.orEmpty()
        }
        val exPhotoSet = exOrderedIds?.toSet()
        val normalizedQuery = normalizeSearchText(titleQuery)
        val normalizedCat = confirmedCategory?.trim()?.takeIf { it.isNotEmpty() }
        val filtered = photos.filter { photo ->
            val matchesTitle = normalizedQuery.isEmpty() ||
                normalizeSearchText(photo.title).contains(normalizedQuery)
            val matchesExhibition = exhibitionId == null ||
                exhibitionId in photo.exhibitionIds ||
                (exPhotoSet != null && photo.id in exPhotoSet)
            val matchesCategory = normalizedCat == null ||
                photo.confirmedLabels.any { it.name.equals(normalizedCat, ignoreCase = true) }
            matchesTitle && matchesExhibition && matchesCategory
        }
        if (exOrderedIds.isNullOrEmpty()) return filtered
        val slotIndex = exOrderedIds.withIndex().associate { (idx, id) -> id to idx }
        return filtered.sortedBy { slotIndex[it.id] ?: Int.MAX_VALUE }
    }

    /** Normaliza texto removendo diacríticos/acentos e espaços nas pontas para correspondência simples de título. */
    internal fun normalizeSearchText(input: String): String {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return ""
        val decomposed = Normalizer.normalize(trimmed, Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
    }

    /** Lista ordenada (sem duplicados por capitalização) das categorias confirmadas existentes na coleção. */
    fun availableConfirmedCategories(photos: List<Photo>): List<String> {
        val byLower = linkedMapOf<String, String>()
        for (p in photos) {
            for (lbl in p.confirmedLabels) {
                val trimmed = lbl.name.trim()
                if (trimmed.isNotEmpty()) {
                    byLower.putIfAbsent(trimmed.lowercase(Locale.ROOT), trimmed)
                }
            }
        }
        return byLower.values.sortedWith(String.CASE_INSENSITIVE_ORDER)
    }
}

/** Dispositivo físico ou simulado da zona de exposição (T016/T113). */
data class Device(
    val id: String,
    val kind: String, // "sensor" | "light" | "fan"
    val name: String,
    val online: Boolean,
    val lastSeen: String? = null,
    val temperatureC: Double? = null,
    val isOn: Boolean? = null, // último estado observado; null = desconhecido
    val readingAt: String? = null,
    val brightness: Int? = null, // 1-100; null = a luz só liga e desliga
    val color: String? = null, // "#RRGGBB"; null quando está em branco
    val colorTemperature: Int? = null, // K; null quando está a cores
)

/** Ciclo de um comando: só CONFIRMED quer dizer que o dispositivo atuou (contracts/v1.md §3). */
enum class CommandStatus { PENDING, CONFIRMED, FAILED, TIMEOUT }

/** Regras da ficha, iguais aos limites do backend (schemas.py) mais limites de texto para UX legível (T090). Devolve erro por campo; vazio = válida. */
object CardRules {
    const val TITLE_MAX = 200
    const val DESCRIPTION_MAX = 1_000
    const val MEMORY_MAX = 2_000
    const val LOCATION_MAX = 200
    const val LABEL_MAX = 50
    const val LABELS_MAX = 10
    const val EXHIBITION_MAX = 100

    fun validate(
        title: String,
        labels: List<Label>,
        analysisInProgress: Boolean = false,
        description: String = "",
        memory: String = "",
        location: String = "",
    ): Map<String, String> = buildMap {
        val trimmedTitle = title.trim()
        when {
            trimmedTitle.isEmpty() -> put("title", "O título é obrigatório.")
            trimmedTitle.length > TITLE_MAX -> put("title", "O título não pode exceder $TITLE_MAX caracteres.")
        }
        val trimmedDescription = description.trim()
        if (trimmedDescription.length > DESCRIPTION_MAX) {
            put("description", "A descrição não pode exceder $DESCRIPTION_MAX caracteres.")
        }
        val trimmedMemory = memory.trim()
        if (trimmedMemory.length > MEMORY_MAX) {
            put("memory", "A memória não pode exceder $MEMORY_MAX caracteres.")
        }
        val trimmedLocation = location.trim()
        if (trimmedLocation.length > LOCATION_MAX) {
            put("location", "A localização não pode exceder $LOCATION_MAX caracteres.")
        }
        val normalizedNames = labels.map { it.name.trim().lowercase(Locale.ROOT) }
        val pendingCount = labels.count { it.isPendingAi }
        when {
            analysisInProgress -> put("labels", "Aguarda ou cancela a análise da IA antes de guardar a ficha.")
            labels.size > LABELS_MAX -> put("labels", "Máximo de $LABELS_MAX categorias por ficha.")
            labels.any { it.name.isBlank() || it.name.trim().length > LABEL_MAX } -> put("labels", "Cada categoria deve ter entre 1 e $LABEL_MAX caracteres.")
            normalizedNames.size != normalizedNames.toSet().size -> put("labels", "Existem categorias repetidas.")
            pendingCount > 0 -> put(
                "labels",
                if (pendingCount == 1) {
                    "Aceita, edita ou rejeita a sugestão pendente da IA antes de guardar."
                } else {
                    "Aceita, edita ou rejeita as $pendingCount sugestões pendentes da IA antes de guardar."
                },
            )
        }
    }

    /**
     * Valida em tempo real o rascunho de nova categoria humana (`null` quando vazio ou válido).
     * Permite promover uma sugestão pendente da IA com o mesmo nome mesmo quando já há `LABELS_MAX` etiquetas totais.
     */
    fun validateDraftLabel(currentLabels: List<Label>, rawName: String): String? {
        if (rawName.isEmpty()) return null
        val trimmed = rawName.trim()
        if (trimmed.isEmpty()) return "A categoria não pode conter apenas espaços."
        if (trimmed.length > LABEL_MAX) return "A categoria não pode exceder $LABEL_MAX caracteres."
        val matching = currentLabels.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
        if (matching != null && matching.confirmed && !matching.fromAi) {
            return "Esta categoria já está confirmada na ficha."
        }
        if (matching == null && currentLabels.size >= LABELS_MAX) {
            return "Limite máximo de $LABELS_MAX categorias atingido."
        }
        return null
    }

    /** Valida em tempo real o nome de uma nova exposição (`null` quando vazio ou válido). */
    fun validateDraftExhibition(rawName: String): String? {
        if (rawName.isEmpty()) return null
        val trimmed = rawName.trim()
        if (trimmed.isEmpty()) return "O nome da exposição não pode conter apenas espaços."
        if (trimmed.length > EXHIBITION_MAX) return "O nome da exposição não pode exceder $EXHIBITION_MAX caracteres."
        return null
    }
}

/** Classificação pura de falhas de rede/offline e formatação de mensagens compreensíveis em PT-PT (T090). */
object NetworkErrors {
    private val rawNetworkTokens = listOf(
        "failed to connect",
        "unable to resolve host",
        "connection refused",
        "network is unreachable",
        "no route to host",
        "software caused connection abort",
        "connection reset",
        "unexpected end of stream",
        "cleartext communication",
        "timed out",
    )

    fun isOffline(error: Throwable?): Boolean {
        var cur = error
        var depth = 0
        while (cur != null && depth < 6) {
            when (cur) {
                is UnknownHostException,
                is ConnectException,
                is NoRouteToHostException,
                is SocketTimeoutException,
                is SocketException,
                is SSLException,
                is EOFException,
                -> return true
                is InterruptedIOException -> return true
                is IOException -> {
                    val msg = cur.message?.lowercase(Locale.ROOT).orEmpty()
                    if (msg.startsWith("sem ligação") || msg.contains("demorou demasiado") || rawNetworkTokens.any { it in msg }) {
                        return true
                    }
                }
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    fun isTimeout(error: Throwable?): Boolean {
        var cur = error
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur is SocketTimeoutException) return true
            val msg = cur.message?.lowercase(Locale.ROOT).orEmpty()
            if (cur is InterruptedIOException || "timeout" in msg || "timed out" in msg) return true
            cur = cur.cause
            depth++
        }
        return false
    }

    /**
     * Converte exceções técnicas de socket/rede em mensagens legíveis em português,
     * preservando mensagens de domínio/servidor já formatadas (ex.: HTTP ou detalhe da IA).
     */
    fun toUserMessage(error: IOException, actionFallback: String): String {
        if (isTimeout(error)) {
            return "O servidor demorou demasiado a responder. $actionFallback"
        }
        val raw = error.message?.trim().orEmpty()
        val lower = raw.lowercase(Locale.ROOT)
        val hasRawSocketMessage = raw.isEmpty() ||
            error is UnknownHostException ||
            error is ConnectException ||
            error is NoRouteToHostException ||
            error is SocketException ||
            error is EOFException ||
            lower == "timeout" ||
            rawNetworkTokens.any { it in lower }
        return if (hasRawSocketMessage) {
            "Sem ligação ao servidor. $actionFallback"
        } else {
            raw
        }
    }
}

/** Ficheiros aceites no upload (mesma regra que o museu 3D: > 20 MB não se abre no telemóvel). */
object PhotoRules {
    const val MAX_BYTES = 20L shl 20
    const val MAX_PICK = 20
    val MIME = setOf("image/jpeg", "image/png", "image/webp", "image/heic", "image/heif")

    /** null = aceite; senão, o motivo. size < 0 = desconhecido (deixa passar: o servidor volta a validar). */
    fun reject(mime: String?, size: Long): String? = when {
        mime == null || mime !in MIME -> "formato não suportado (${mime ?: "desconhecido"})"
        size > MAX_BYTES -> "maior que 20 MB"
        else -> null
    }
}
