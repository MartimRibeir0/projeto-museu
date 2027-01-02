package pt.ipleiria.museuvirtual.data

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import okhttp3.Cache
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import pt.ipleiria.museuvirtual.BuildConfig
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.create
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query
import java.io.File
import java.util.concurrent.TimeUnit

/** Contrato HTTP da API do Museu Virtual (`backend/app/routers/`). */
interface MuseuApi {
    @GET("health")
    suspend fun health(): HealthDto

    @GET("photos")
    suspend fun listPhotos(
        @Query("exhibition_id") exhibitionId: String? = null,
        @Query("label") label: String? = null,
        @Query("q") titleQuery: String? = null,
    ): List<PhotoDto>

    @PUT("photos/order")
    suspend fun reorderPhotos(@Body body: PhotoOrderInDto): List<PhotoDto>

    @Multipart
    @POST("photos")
    suspend fun uploadPhoto(@Part file: MultipartBody.Part): PhotoDto

    @POST("photos/{id}/analyze")
    suspend fun analyzePhoto(@Path("id") id: String): AnalysisTaskDto

    @GET("analysis/{taskId}")
    suspend fun getAnalysis(@Path("taskId") taskId: String): AnalysisTaskDto

    @GET("photos/{id}")
    suspend fun getPhoto(@Path("id") id: String): PhotoDto

    @PATCH("photos/{id}")
    suspend fun updatePhoto(@Path("id") id: String, @Body body: PhotoUpdateDto): PhotoDto

    @DELETE("photos/{id}")
    suspend fun deletePhoto(@Path("id") id: String)

    @GET("exhibitions")
    suspend fun listExhibitions(): List<ExhibitionDto>

    @POST("exhibitions")
    suspend fun createExhibition(@Body body: ExhibitionInDto): ExhibitionDto

    @PATCH("exhibitions/{id}")
    suspend fun updateExhibition(
        @Path("id") id: String,
        @Body body: ExhibitionUpdateDto,
    ): ExhibitionDto

    @DELETE("exhibitions/{id}")
    suspend fun deleteExhibition(@Path("id") id: String)

    @PUT("exhibitions/{exhibitionId}/photos/{photoId}")
    suspend fun putExhibitionPhoto(
        @Path("exhibitionId") exhibitionId: String,
        @Path("photoId") photoId: String,
        @Body body: PositionInDto,
    ): ExhibitionDto

    @DELETE("exhibitions/{exhibitionId}/photos/{photoId}")
    suspend fun removeExhibitionPhoto(
        @Path("exhibitionId") exhibitionId: String,
        @Path("photoId") photoId: String,
    )

    @GET("devices")
    suspend fun listDevices(): List<DeviceDto>

    @GET("devices/{id}/readings/latest")
    suspend fun latestReading(@Path("id") deviceId: String): ReadingDto

    @POST("devices/{id}/commands")
    suspend fun sendCommand(@Path("id") deviceId: String, @Body body: CommandInDto): CommandDto

    @GET("commands/{id}")
    suspend fun getCommand(@Path("id") id: String): CommandDto
}

/**
 * Cliente HTTP/HTTPS configurado com timeouts, serialização JSON (Gson) e logging apenas em debug (T046).
 * O URL base é configurável via `museu.apiBaseUrl` no Gradle (por omissão `http://10.0.2.2:8000/api/v1/`).
 */
object ApiClient {
    const val CONNECT_TIMEOUT_SECONDS = 15L
    const val READ_TIMEOUT_SECONDS = 30L
    const val WRITE_TIMEOUT_SECONDS = 30L
    const val DEFAULT_HTTP_CACHE_BYTES = 10L * 1024 * 1024 // 10 MiB

    private val defaultGson: Gson by lazy { GsonBuilder().create() }
    private val defaultOkHttpClient: OkHttpClient by lazy { createOkHttpClient() }
    private val defaultApi: MuseuApi by lazy { createApiInstance(BuildConfig.API_BASE_URL, defaultOkHttpClient) }

    fun createOkHttpClient(
        isDebug: Boolean = BuildConfig.DEBUG,
        cacheDir: File? = null,
        cacheMaxBytes: Long = DEFAULT_HTTP_CACHE_BYTES,
        session: SessionManager? = null,
    ): OkHttpClient {
        val logging = HttpLoggingInterceptor().apply {
            level = if (isDebug) HttpLoggingInterceptor.Level.BODY else HttpLoggingInterceptor.Level.NONE
            redactHeader("Authorization")
        }
        val selectiveLogging = okhttp3.Interceptor { chain ->
            val req = chain.request()
            // Não ler corpos multipart no logger para preservar o streaming e o progresso real de upload (T065).
            val isMultipart = req.body?.contentType()?.type.equals("multipart", ignoreCase = true)
            if (isMultipart && isDebug) {
                HttpLoggingInterceptor().apply {
                    level = HttpLoggingInterceptor.Level.HEADERS
                    redactHeader("Authorization")
                }.intercept(chain)
            } else {
                logging.intercept(chain)
            }
        }
        return OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .apply {
                if (cacheDir != null && cacheMaxBytes > 0L) {
                    cache(Cache(cacheDir, cacheMaxBytes))
                }
            }
            .apply {
                if (session != null) {
                    addInterceptor(session)
                }
            }
            .addInterceptor(selectiveLogging)
            .build()
    }

    fun create(
        baseUrl: String = BuildConfig.API_BASE_URL,
        client: OkHttpClient = defaultOkHttpClient,
    ): MuseuApi {
        return if (baseUrl == BuildConfig.API_BASE_URL && client == defaultOkHttpClient) {
            defaultApi
        } else {
            createApiInstance(baseUrl, client)
        }
    }

    private fun createApiInstance(baseUrl: String, client: OkHttpClient): MuseuApi {
        val normalizedUrl = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
        return Retrofit.Builder()
            .baseUrl(normalizedUrl)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create(defaultGson))
            .build()
            .create()
    }
}

