package pt.ipleiria.museuvirtual.domain

import java.text.Normalizer
import java.util.Locale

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
) {
    val confirmedLabels: List<Label> get() = labels.filter { it.confirmed }
    val hasPendingAiLabels: Boolean get() = labels.any { it.isPendingAi }
    val hasCard: Boolean get() = title.isNotBlank() && !hasPendingAiLabels  // ficha completa: título preenchido e sem sugestões pendentes da IA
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
    val isOn: Boolean? = null,
)

/** Regras da ficha, iguais aos limites do backend (schemas.py). Devolve erro por campo; vazio = válida. */
object CardRules {
    const val TITLE_MAX = 200
    const val LABEL_MAX = 50
    const val LABELS_MAX = 10
    const val EXHIBITION_MAX = 100

    fun validate(title: String, labels: List<Label>, analysisInProgress: Boolean = false): Map<String, String> = buildMap {
        val trimmedTitle = title.trim()
        when {
            trimmedTitle.isEmpty() -> put("title", "O título é obrigatório.")
            trimmedTitle.length > TITLE_MAX -> put("title", "Máximo $TITLE_MAX caracteres.")
        }
        val normalizedNames = labels.map { it.name.trim().lowercase(Locale.ROOT) }
        when {
            analysisInProgress -> put("labels", "Aguarda ou cancela a análise da IA antes de guardar a ficha.")
            labels.size > LABELS_MAX -> put("labels", "Máximo $LABELS_MAX categorias.")
            labels.any { it.name.isBlank() || it.name.trim().length > LABEL_MAX } -> put("labels", "Cada categoria tem 1 a $LABEL_MAX caracteres.")
            normalizedNames.size != normalizedNames.toSet().size -> put("labels", "Existem categorias repetidas.")
            labels.any { it.isPendingAi } -> put("labels", "Aceita, edita ou rejeita todas as sugestões pendentes da IA antes de guardar.")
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
