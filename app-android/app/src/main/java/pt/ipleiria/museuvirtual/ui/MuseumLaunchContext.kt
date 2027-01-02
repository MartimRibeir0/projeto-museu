package pt.ipleiria.museuvirtual.ui

import android.content.Context
import android.content.Intent
import com.google.gson.Gson
import pt.ipleiria.museuvirtual.BuildConfig
import pt.ipleiria.museuvirtual.data.Session
import pt.ipleiria.museuvirtual.data.SessionStore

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
        const val DEFAULT_DEMO_USER_ID = "00000000-0000-4000-8000-000000000001" // alinhado com backend/app/auth.py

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

/** Sessão guardada nas preferências privadas da app (fora dos backups: `allowBackup="false"`). */
class PrefsSessionStore(context: Context) : SessionStore {
    private val prefs = context.getSharedPreferences("museu_session", Context.MODE_PRIVATE)

    override fun read(): Session? {
        val token = prefs.getString(KEY_TOKEN, null)?.takeIf { it.isNotBlank() } ?: return null
        val userId = lastUserId() ?: return null
        return Session(
            token,
            userId,
            prefs.getString(KEY_NAME, null).orEmpty(),
            prefs.getString(KEY_EMAIL, null).orEmpty(),
            prefs.getBoolean(KEY_CAN_CONTROL, false),
        )
    }

    override fun lastUserId(): String? = prefs.getString(KEY_USER_ID, null)?.takeIf { it.isNotBlank() }

    override fun save(session: Session) = prefs.edit()
        .putString(KEY_TOKEN, session.token)
        .putString(KEY_USER_ID, session.userId)
        .putString(KEY_NAME, session.name)
        .putString(KEY_EMAIL, session.email)
        .putBoolean(KEY_CAN_CONTROL, session.canControl)
        .apply()

    override fun removeToken() = prefs.edit().remove(KEY_TOKEN).apply()

    private companion object {
        const val KEY_USER_ID = "userId"
        const val KEY_TOKEN = "sessionToken"
        const val KEY_NAME = "name"
        const val KEY_EMAIL = "email"
        const val KEY_CAN_CONTROL = "canControl"
    }
}
