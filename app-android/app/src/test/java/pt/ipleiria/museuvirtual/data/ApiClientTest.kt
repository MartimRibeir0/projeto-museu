package pt.ipleiria.museuvirtual.data

import kotlinx.coroutines.runBlocking
import okhttp3.logging.HttpLoggingInterceptor
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import pt.ipleiria.museuvirtual.BuildConfig
import java.nio.file.Files

class ApiClientTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `chamada GET health desserializa estado ok`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"status":"ok"}"""),
        )

        val api = ApiClient.create(baseUrl = server.url("/api/v1/").toString())
        val response = api.health()

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/health", request.path)
        assertEquals("ok", response.status)
    }

    @Test
    fun `chamada GET photos desserializa lista PhotoDto em camelCase`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    [
                      {
                        "id": "00000000-0000-4000-8000-000000000010",
                        "title": "Nazaré",
                        "description": "Fim de tarde",
                        "memory": "Férias de verão",
                        "takenAt": null,
                        "location": "Nazaré",
                        "width": 1920,
                        "height": 1080,
                        "mimeType": "image/jpeg",
                        "fileUrl": "/api/v1/photos/00000000-0000-4000-8000-000000000010/file",
                        "thumbnailUrl": "/api/v1/photos/00000000-0000-4000-8000-000000000010/thumbnail",
                        "labels": [
                          {"name": "praia", "score": 0.91, "source": "ai", "modelVersion": "v1", "confirmed": true}
                        ],
                        "exhibitionIds": ["00000000-0000-4000-8000-000000000020"],
                        "version": 1,
                        "createdAt": "2026-11-27T12:00:00Z",
                        "updatedAt": "2026-11-27T12:00:00Z"
                      }
                    ]
                    """.trimIndent(),
                ),
        )

        val api = ApiClient.create(baseUrl = server.url("/api/v1/").toString())
        val photos = api.listPhotos()

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/photos", request.path)
        assertEquals(1, photos.size)
        assertEquals("Nazaré", photos[0].title)
        assertEquals(1920, photos[0].width)
        assertEquals("praia", photos[0].labels[0].name)
        assertTrue(photos[0].labels[0].confirmed)
    }

    @Test
    fun `cliente configura timeouts e logging apenas em debug`() {
        val debugClient = ApiClient.createOkHttpClient(isDebug = true)
        assertEquals(15_000, debugClient.connectTimeoutMillis)
        assertEquals(30_000, debugClient.readTimeoutMillis)
        assertEquals(30_000, debugClient.writeTimeoutMillis)
        val debugLogging = debugClient.interceptors.filterIsInstance<HttpLoggingInterceptor>().single()
        assertEquals(HttpLoggingInterceptor.Level.BODY, debugLogging.level)

        val releaseClient = ApiClient.createOkHttpClient(isDebug = false)
        val releaseLogging = releaseClient.interceptors.filterIsInstance<HttpLoggingInterceptor>().single()
        assertEquals(HttpLoggingInterceptor.Level.NONE, releaseLogging.level)
    }

    @Test
    fun `url base de desenvolvimento configurada em BuildConfig`() {
        assertEquals("http://10.0.2.2:8000/api/v1/", BuildConfig.API_BASE_URL)
    }

    @Test
    fun `cliente com cache HTTP evita novo download quando resposta tem Cache-Control`() = runBlocking {
        val cacheDir = Files.createTempDirectory("museu_http_cache").toFile()
        val client = ApiClient.createOkHttpClient(isDebug = false, cacheDir = cacheDir)
        try {
            assertNotNull(client.cache)
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setHeader("Cache-Control", "public, max-age=60")
                    .setBody("[]"),
            )

            val api = ApiClient.create(baseUrl = server.url("/api/v1/").toString(), client = client)
            assertEquals(0, api.listPhotos().size)
            assertEquals(0, api.listPhotos().size)

            assertEquals(1, server.requestCount)
        } finally {
            client.cache?.close()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun `toDomain resolve fileUrl e thumbnailUrl face ao baseUrl`() {
        val dto = PhotoDto(
            id = "p1",
            title = "Mosteiro",
            description = null,
            memory = null,
            takenAt = null,
            location = null,
            width = 1600,
            height = 1200,
            mimeType = "image/jpeg",
            fileUrl = "/api/v1/photos/p1/file",
            thumbnailUrl = "/api/v1/photos/p1/thumbnail",
            labels = emptyList(),
            exhibitionIds = emptyList(),
            version = 1,
            createdAt = "2026-12-01T10:00:00Z",
            updatedAt = "2026-12-01T10:00:00Z",
        )

        val domain = dto.toDomain(baseUrl = "http://10.0.2.2:8000/api/v1/")
        assertEquals("http://10.0.2.2:8000/api/v1/photos/p1/file", domain.uri)
        assertEquals("http://10.0.2.2:8000/api/v1/photos/p1/thumbnail", domain.thumbnailUri)
        assertEquals("content://media/picker/1", resolveApiUrl("content://media/picker/1", "http://10.0.2.2:8000/api/v1/"))
    }
}
