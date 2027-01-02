package pt.ipleiria.museuvirtual.data

import com.google.gson.Gson
import com.google.gson.JsonParseException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import pt.ipleiria.museuvirtual.domain.NetworkErrors
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Sessão iniciada na API. `toString` não mostra o token, para nunca ir parar aos logs. */
data class Session(
    val token: String,
    val userId: String,
    val name: String,
    val email: String,
    val canControl: Boolean = false, // dispositivos e zona física; quem decide é sempre a API (403)
) {
    override fun toString(): String = "Session(userId=$userId, token=<redacted>)"
}

/** Onde a sessão sobrevive a reinícios da app. */
interface SessionStore {
    fun read(): Session?

    /** Última conta usada neste telemóvel, mesmo depois de a sessão acabar: diz de quem são os dados locais. */
    fun lastUserId(): String?
    fun save(session: Session)

    /** Acaba a sessão; os dados locais continuam a ser da mesma conta. */
    fun removeToken()
}

private data class LoginInDto(val email: String, val password: String)

private data class RegisterInDto(val name: String, val email: String, val password: String)

private data class SessionUserDto(val id: String?, val name: String?, val email: String?, val canControlDevices: Boolean = false)

private data class SessionDto(val token: String?, val user: SessionUserDto?)

/**
 * Contas e sessão da app na API (`contracts/v1.md` §3, T076). Como [Interceptor], junta o token aos pedidos à API
 * (e só a ela) e termina a sessão local quando a API a recusa (401), o que leva a UI de volta ao login.
 */
class SessionManager(
    baseUrl: String,
    private val store: SessionStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Interceptor {
    private val api: HttpUrl = (if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/").toHttpUrl()
    private val gson = Gson()

    /** Cliente próprio, sem logging: a palavra-passe nunca passa pelos logs de debug. */
    private val authClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(ApiClient.CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(ApiClient.READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    private val _current = MutableStateFlow(store.read())
    val current: StateFlow<Session?> = _current.asStateFlow()

    private val _expired = MutableStateFlow(false)

    /** A sessão terminou porque a API a recusou, e não porque a pessoa saiu. */
    val expired: StateFlow<Boolean> = _expired.asStateFlow()

    /** [beforeSwitch] corre antes de entrar numa conta diferente da última: é onde se apagam os dados da anterior. */
    suspend fun login(email: String, password: String, beforeSwitch: suspend () -> Unit = {}) =
        open("auth/login", LoginInDto(email.trim(), password), beforeSwitch)

    suspend fun register(name: String, email: String, password: String, beforeSwitch: suspend () -> Unit = {}) =
        open("auth/register", RegisterInDto(name.trim(), email.trim(), password), beforeSwitch)

    private suspend fun open(path: String, body: Any, beforeSwitch: suspend () -> Unit) {
        val session = withContext(ioDispatcher) { request(path, body) }
        if (store.lastUserId() != session.userId) beforeSwitch()
        store.save(session)
        _expired.value = false
        _current.value = session
    }

    private fun request(path: String, body: Any): Session {
        val post = Request.Builder().url(api.resolve(path)!!).post(gson.toJson(body).toRequestBody(JSON)).build()
        try {
            authClient.newCall(post).execute().use { r ->
                if (!r.isSuccessful) throw IOException(errorMessage(r.code))
                val dto = gson.fromJson(r.body?.string(), SessionDto::class.java)
                val token = dto?.token
                val user = dto?.user
                if (token.isNullOrBlank() || user?.id.isNullOrBlank()) throw IOException(INVALID)
                return Session(token, user!!.id!!, user.name.orEmpty(), user.email.orEmpty(), user.canControlDevices)
            }
        } catch (e: JsonParseException) {
            throw IOException(INVALID, e)
        } catch (e: IOException) {
            throw IOException(NetworkErrors.toUserMessage(e, "Verifica a ligação e tenta novamente."), e)
        }
    }

    /** Sai já neste telemóvel, sem apagar os dados locais, e depois tenta revogar o token no servidor (sem rede, expira lá por si). */
    suspend fun logout() {
        val token = _current.value?.token
        store.removeToken()
        _expired.value = false
        _current.value = null
        if (token == null) return
        withContext(ioDispatcher) {
            val post = Request.Builder().url(api.resolve("auth/logout")!!).post(ByteArray(0).toRequestBody()).withToken(token)
            try {
                authClient.newCall(post).execute().close()
            } catch (_: IOException) {
            }
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val token = _current.value?.token
        if (token == null || !isApi(request.url)) return chain.proceed(request)
        val response = chain.proceed(request.newBuilder().withToken(token))
        if (response.code == 401) expire(token)
        return response
    }

    @Synchronized
    private fun expire(token: String) {
        if (_current.value?.token != token) return // resposta atrasada de uma sessão anterior
        store.removeToken()
        _expired.value = true
        _current.value = null
    }

    private fun isApi(url: HttpUrl) = url.scheme == api.scheme && url.host == api.host && url.port == api.port

    private fun Request.Builder.withToken(token: String) = header("Authorization", "Bearer $token").build()

    private fun errorMessage(code: Int) = when (code) {
        401 -> "Email ou palavra-passe incorretos."
        409 -> "Já existe uma conta com este email."
        422 -> "Dados inválidos: verifica o email e a palavra-passe."
        else -> "Erro do servidor ao iniciar sessão (HTTP $code)."
    }

    private companion object {
        val JSON = "application/json".toMediaType()
        const val INVALID = "Resposta inválida do servidor."
    }
}
