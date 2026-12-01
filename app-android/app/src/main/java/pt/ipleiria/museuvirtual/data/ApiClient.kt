package pt.ipleiria.museuvirtual.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import pt.ipleiria.museuvirtual.BuildConfig
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Erro da API com mensagem para mostrar à pessoa (sem detalhes técnicos). */
class ApiException(message: String, val code: Int = 0) : IOException(message)

/** Endereço do servidor (ex.: http://192.168.1.20:8000), guardado no telemóvel; a API está em <servidor>/api/v1. */
class ServerSettings(context: Context) {
    private val prefs = context.getSharedPreferences("servidor", Context.MODE_PRIVATE)
    var url: String
        get() = prefs.getString("url", null) ?: BuildConfig.DEFAULT_SERVER
        set(v) = prefs.edit().putString("url", normalize(v)).apply()

    val apiBase get() = "$url/api/v1"

    companion object {
        /** "192.168.1.20:8000/" -> "http://192.168.1.20:8000". */
        fun normalize(v: String): String {
            val t = v.trim().trimEnd('/')
            return if (t.startsWith("http://") || t.startsWith("https://")) t else "http://$t"
        }
    }
}

/** Cliente HTTP da API (T046): timeouts, cache em disco das imagens (T047) e registo dos pedidos em debug. */
class ApiClient(private val server: ServerSettings, cacheDir: File) {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)  // upload de fotografias
        .cache(Cache(File(cacheDir, "http"), 50L shl 20))  // as imagens revalidam-se (ETag) em vez de vir outra vez
        .apply {
            if (BuildConfig.DEBUG) addInterceptor { chain ->
                val r = chain.proceed(chain.request())
                Log.d("Api", "${chain.request().method} ${chain.request().url.encodedPath} -> ${r.code}${if (r.cacheResponse != null) " (cache)" else ""}")
                r
            }
        }
        .build()

    /** Caminho da API ("/photos") ou já com /api/v1 (fileUrl do backend) -> URL completo. */
    fun url(path: String) = when {
        path.startsWith("http") -> path
        path.startsWith("/api/") -> server.url + path
        else -> server.apiBase + path
    }

    suspend fun get(path: String): String = call(Request.Builder().url(url(path)).build())!!

    suspend fun send(method: String, path: String, body: JSONObject? = null): String? =
        call(Request.Builder().url(url(path)).method(method, body?.toString()?.toRequestBody(JSON) ?: if (method == "DELETE") null else EMPTY).build())

    suspend fun upload(jpeg: ByteArray): String {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "foto.jpg", jpeg.toRequestBody("image/jpeg".toMediaType()))
            .build()
        return call(Request.Builder().url(url("/photos")).post(body).build())!!
    }

    suspend fun bytes(path: String): ByteArray = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url(path)).build()).execute().use {
            if (!it.isSuccessful) throw ApiException("Imagem indisponível (${it.code})", it.code)
            it.body!!.bytes()
        }
    }

    private suspend fun call(req: Request): String? = withContext(Dispatchers.IO) {
        val res = try {
            http.newCall(req).execute()
        } catch (e: IOException) {
            throw ApiException("Sem ligação ao servidor (${server.url}).")
        }
        res.use {
            val text = it.body?.string()
            if (!it.isSuccessful) throw ApiException(detail(text) ?: "Erro do servidor (${it.code}).", it.code)
            text
        }
    }

    private fun detail(text: String?): String? = try {
        JSONObject(text ?: "").optString("detail").takeIf { it.isNotBlank() && !it.startsWith("[") }
    } catch (_: Exception) {
        null
    }

    private companion object {
        val JSON = "application/json".toMediaType()
        val EMPTY: RequestBody = ByteArray(0).toRequestBody(null)
    }
}
