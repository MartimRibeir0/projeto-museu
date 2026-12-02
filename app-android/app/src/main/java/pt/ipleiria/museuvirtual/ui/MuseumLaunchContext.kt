package pt.ipleiria.museuvirtual.ui

import android.content.Context
import android.content.Intent
import com.google.gson.Gson
import pt.ipleiria.museuvirtual.BuildConfig
import java.util.UUID

/**
 * Contexto bem definido transmitido da app Android para a Activity do Unity (`contracts/v1.md` §5, T070):
 * - Passa apenas identificadores e metadados de ligação (`exhibitionId`, `exhibitionIds`, `userId`, `sessionToken`, `apiBaseUrl`).
 * - NUNCA transmite fotografias/bitmaps/bytes em memória no `Intent`: o Unity resolve exposições e texturas pela API.
 * - `toRedactedLogSummary()` nunca expõe `sessionToken` em logs.
 */
data class MuseumLaunchContext(
    val exhibitionId: String,
    val exhibitionIds: List<String> = listOf(exhibitionId),
    val apiBaseUrl: String = normalizeApiBaseUrl(BuildConfig.API_BASE_URL),
    val userId: String = DEFAULT_DEMO_USER_ID,
    val sessionToken: String,
    val vr: Boolean = false,
    val remoteToken: String? = null,
    val legacyCollections: List<String> = emptyList(),
) {
    init {
        require(exhibitionId.isNotBlank()) { "exhibitionId é obrigatório para entrar no museu." }
        require(apiBaseUrl.isNotBlank()) { "apiBaseUrl é obrigatório." }
        require(userId.isNotBlank()) { "userId é obrigatório." }
        require(sessionToken.isNotBlank()) { "sessionToken é obrigatório." }
    }

    /** Payload JSON canónico de `contracts/v1.md` §5 (com `userId` e `exhibitionIds` adicionais retrocompatíveis). */
    fun toContractJson(gson: Gson = DEFAULT_GSON): String = gson.toJson(
        linkedMapOf(
            EXTRA_EXHIBITION_ID to exhibitionId,
            EXTRA_EXHIBITION_IDS to exhibitionIds.distinct(),
            EXTRA_USER_ID to userId,
            EXTRA_API_BASE_URL to apiBaseUrl,
            EXTRA_SESSION_TOKEN to sessionToken,
        ),
    )

    /** Resumo seguro para diagnóstico/UI sem expor `sessionToken` nem `remoteToken` (`contracts/v1.md` §5). */
    fun toRedactedLogSummary(): String =
        "MuseumLaunchContext(exhibitionId=$exhibitionId, exhibitions=${exhibitionIds.size}, userId=$userId, apiBaseUrl=$apiBaseUrl, vr=$vr, sessionToken=<redacted>)"

    override fun toString(): String = toRedactedLogSummary()

    companion object {
        const val UNITY_ACTIVITY_CLASS = "com.unity3d.player.UnityPlayerGameActivity"
        const val DEFAULT_DEMO_USER_ID = "00000000-0000-4000-8000-000000000001" // alinhado com backend/app/deps.py

        const val EXTRA_MUSEUM_CONTEXT_JSON = "museumContext"
        const val EXTRA_EXHIBITION_ID = "exhibitionId"
        const val EXTRA_EXHIBITION_IDS = "exhibitionIds"
        const val EXTRA_USER_ID = "userId"
        const val EXTRA_API_BASE_URL = "apiBaseUrl"
        const val EXTRA_SESSION_TOKEN = "sessionToken"
        const val EXTRA_VR = "vr"
        const val EXTRA_REMOTE_TOKEN = "remoteToken"
        const val EXTRA_LEGACY_COLLECTIONS = "collections"

        private val DEFAULT_GSON = Gson()

        /** Normaliza `http://.../api/v1/` para `http://.../api/v1` conforme `contracts/v1.md` §5. */
        fun normalizeApiBaseUrl(rawUrl: String): String = rawUrl.trim().trimEnd('/')

        /** Constrói os pares chave-valor de extras (testável em JVM sem depender de `android.content.Intent` real). */
        fun buildExtrasMap(ctx: MuseumLaunchContext): Map<String, Any> = buildMap {
            put(EXTRA_MUSEUM_CONTEXT_JSON, ctx.toContractJson())
            put(EXTRA_EXHIBITION_ID, ctx.exhibitionId)
            put(EXTRA_EXHIBITION_IDS, ctx.exhibitionIds.distinct().toTypedArray())
            put(EXTRA_USER_ID, ctx.userId)
            put(EXTRA_API_BASE_URL, ctx.apiBaseUrl)
            put(EXTRA_SESSION_TOKEN, ctx.sessionToken)
            put(EXTRA_VR, ctx.vr)
            ctx.remoteToken?.takeIf { it.isNotBlank() }?.let { put(EXTRA_REMOTE_TOKEN, it) }
            if (ctx.legacyCollections.isNotEmpty()) {
                put(EXTRA_LEGACY_COLLECTIONS, ctx.legacyCollections.distinct().toTypedArray())
            }
        }

        /** Cria o `Intent` explícito para `UnityPlayerGameActivity` com o contexto definido e sem imagens em memória. */
        fun buildUnityIntent(packageName: String, ctx: MuseumLaunchContext): Intent =
            Intent().setClassName(packageName, UNITY_ACTIVITY_CLASS).apply {
                putExtra(EXTRA_MUSEUM_CONTEXT_JSON, ctx.toContractJson())
                putExtra(EXTRA_EXHIBITION_ID, ctx.exhibitionId)
                putExtra(EXTRA_EXHIBITION_IDS, ctx.exhibitionIds.distinct().toTypedArray())
                putExtra(EXTRA_USER_ID, ctx.userId)
                putExtra(EXTRA_API_BASE_URL, ctx.apiBaseUrl)
                putExtra(EXTRA_SESSION_TOKEN, ctx.sessionToken)
                putExtra(EXTRA_VR, ctx.vr)
                ctx.remoteToken?.takeIf { it.isNotBlank() }?.let { putExtra(EXTRA_REMOTE_TOKEN, it) }
                if (ctx.legacyCollections.isNotEmpty()) {
                    putExtra(EXTRA_LEGACY_COLLECTIONS, ctx.legacyCollections.distinct().toTypedArray())
                }
            }
    }
}

/** Gere a identidade de utilizador e o token de sessão da app (persistidos localmente, sem escrever o token em logs). */
object MuseumSessionStore {
    private const val PREFS_NAME = "museu_session"
    private const val KEY_USER_ID = "userId"
    private const val KEY_SESSION_TOKEN = "sessionToken"

    fun userId(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_USER_ID, null)?.takeIf { it.isNotBlank() }
            ?: MuseumLaunchContext.DEFAULT_DEMO_USER_ID.also {
                prefs.edit().putString(KEY_USER_ID, it).apply()
            }
    }

    fun sessionToken(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_SESSION_TOKEN, null)?.takeIf { it.isNotBlank() }
            ?: "mvp-${UUID.randomUUID()}".also {
                prefs.edit().putString(KEY_SESSION_TOKEN, it).apply()
            }
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
