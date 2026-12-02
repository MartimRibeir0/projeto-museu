package pt.ipleiria.museuvirtual.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import pt.ipleiria.museuvirtual.domain.Label
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

class AiAnalysisTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("museu_ai_analysis_test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `analyzePhoto chama POST analyze faz polling ate done e recebe categorias scores e modelVersion`() = runBlocking {
        val photoId = "00000000-0000-4000-8000-000000000042"
        val taskId = "00000000-0000-4000-8000-000000000077"

        // 0) GET /photos e GET /exhibitions iniciais para ter a fotografia no repositório
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    [
                      {
                        "id": "$photoId",
                        "title": "Serra",
                        "description": null,
                        "memory": null,
                        "takenAt": null,
                        "location": null,
                        "width": 1600,
                        "height": 1200,
                        "mimeType": "image/jpeg",
                        "fileUrl": "/api/v1/photos/$photoId/file",
                        "thumbnailUrl": "/api/v1/photos/$photoId/thumbnail",
                        "labels": [{"name": "caminhada", "source": "human", "confirmed": true}],
                        "exhibitionIds": [],
                        "version": 1,
                        "createdAt": "2026-12-02T20:00:00Z",
                        "updatedAt": "2026-12-02T20:00:00Z"
                      }
                    ]
                    """.trimIndent(),
                ),
        )
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("[]"))
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("[]"))

        // 1) POST /photos/{id}/analyze -> pending
        server.enqueue(
            MockResponse()
                .setResponseCode(202)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"taskId":"$taskId","status":"pending"}"""),
        )
        // 2) GET /analysis/{taskId} -> running
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"taskId":"$taskId","status":"running"}"""),
        )
        // 3) GET /analysis/{taskId} -> done com categorias, scores e modelVersion
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "taskId": "$taskId",
                      "status": "done",
                      "modelVersion": "mobilenetv2-0.2",
                      "labels": [
                        {"name": "floresta", "score": 0.91, "source": "ai", "modelVersion": "mobilenetv2-0.2", "confirmed": false},
                        {"name": "paisagem", "score": 0.78, "source": "ai", "confirmed": false}
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val baseUrl = server.url("/api/v1/").toString()
        val api = ApiClient.create(baseUrl = baseUrl, client = ApiClient.createOkHttpClient(isDebug = false))
        val repo = CachedPhotoRepository(
            cache = LocalCollectionCache(File(tempDir, "cache.json")),
            api = api,
            baseUrl = baseUrl,
            pollIntervalMillis = 10L,
            maxPollAttempts = 10,
        )

        repo.refresh(force = true)
        repeat(3) { server.takeRequest() } // consome listPhotos, listExhibitions e listDevices

        val seenStatuses = CopyOnWriteArrayList<Pair<String, String>>()
        val prediction = repo.analyzePhoto(photoId) { tid, status ->
            seenStatuses += tid to status
        }

        val postReq = server.takeRequest()
        assertEquals("POST", postReq.method)
        assertEquals("/api/v1/photos/$photoId/analyze", postReq.path)

        val poll1 = server.takeRequest()
        assertEquals("GET", poll1.method)
        assertEquals("/api/v1/analysis/$taskId", poll1.path)

        val poll2 = server.takeRequest()
        assertEquals("GET", poll2.method)
        assertEquals("/api/v1/analysis/$taskId", poll2.path)

        assertEquals(
            listOf(taskId to "pending", taskId to "running", taskId to "done"),
            seenStatuses.toList(),
        )
        assertEquals(taskId, prediction.taskId)
        assertEquals("mobilenetv2-0.2", prediction.modelVersion)
        assertEquals(2, prediction.labels.size)
        assertEquals("floresta", prediction.labels[0].name)
        assertEquals(0.91f, prediction.labels[0].score!!, 0.001f)
        assertTrue(prediction.labels[0].fromAi)
        assertFalse(prediction.labels[0].confirmed)
        assertEquals("mobilenetv2-0.2", prediction.labels[0].modelVersion)
        assertEquals("mobilenetv2-0.2", prediction.labels[1].modelVersion) // herdado do topo quando ausente no item

        // A fotografia em cache preserva a etiqueta humana confirmada e junta as candidatas da IA
        val updatedPhoto = repo.photos.value.single { it.id == photoId }
        assertEquals(listOf("caminhada", "floresta", "paisagem"), updatedPhoto.labels.map { it.name })
        assertTrue(updatedPhoto.labels.first { it.name == "caminhada" }.confirmed)
        assertFalse(updatedPhoto.labels.first { it.name == "floresta" }.confirmed)
    }

    @Test
    fun `analyzePhoto propaga erro quando estado passa a failed`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(202)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"taskId":"t-fail","status":"pending"}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"taskId":"t-fail","status":"failed","detail":"Imagem ilegível para inferência"}"""),
        )

        val baseUrl = server.url("/api/v1/").toString()
        val api = ApiClient.create(baseUrl = baseUrl, client = ApiClient.createOkHttpClient(isDebug = false))
        val repo = CachedPhotoRepository(
            cache = LocalCollectionCache(File(tempDir, "cache_fail.json")),
            api = api,
            baseUrl = baseUrl,
            pollIntervalMillis = 5L,
        )

        val err = runCatching { repo.analyzePhoto("p-1") }.exceptionOrNull()
        assertTrue(err is IOException)
        assertEquals("Imagem ilegível para inferência", err?.message)
    }

    @Test
    fun `analyzePhoto respeita cancelamento durante o polling`() = runBlocking {
        val enteredPending = CompletableDeferred<Unit>()
        server.enqueue(
            MockResponse()
                .setResponseCode(202)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"taskId":"t-cancel","status":"pending"}"""),
        )

        val baseUrl = server.url("/api/v1/").toString()
        val api = ApiClient.create(baseUrl = baseUrl, client = ApiClient.createOkHttpClient(isDebug = false))
        val repo = CachedPhotoRepository(
            cache = LocalCollectionCache(File(tempDir, "cache_cancel.json")),
            api = api,
            baseUrl = baseUrl,
            pollIntervalMillis = 5_000L, // fica suspenso no delay até ser cancelado
        )

        val job = async(Dispatchers.Default) {
            repo.analyzePhoto("p-cancel") { _, status ->
                if (status == "pending") enteredPending.complete(Unit)
            }
        }

        enteredPending.await()
        job.cancel()
        val res = runCatching { job.await() }
        assertTrue(res.exceptionOrNull() is CancellationException)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `mergeLabelsPreservingConfirmed preserva humanas e confirmadas e atualiza apenas candidatas IA`() {
        val existing = listOf(
            Label("Praia", fromAi = false, confirmed = true),
            Label("Mar", fromAi = true, score = 0.65f, confirmed = true, modelVersion = "m1"),
            Label("Céu", fromAi = true, score = 0.52f, confirmed = false, modelVersion = "m1"),
        )
        val incoming = listOf(
            Label("praia", fromAi = true, score = 0.95f, confirmed = false, modelVersion = "m2"),
            Label("mar", fromAi = true, score = 0.80f, confirmed = false, modelVersion = "m2"),
            Label("céu", fromAi = true, score = 0.88f, confirmed = false, modelVersion = "m2"),
            Label("Barco", fromAi = true, score = 0.71f, confirmed = false, modelVersion = "m2"),
        )

        val merged = mergeLabelsPreservingConfirmed(existing, incoming)
        assertEquals(4, merged.size)
        assertFalse(merged.first { it.name == "Praia" }.fromAi)
        assertTrue(merged.first { it.name == "Mar" }.confirmed)
        assertEquals(0.88f, merged.first { it.name.equals("céu", ignoreCase = true) }.score!!, 0.001f)
        assertEquals("m2", merged.first { it.name == "Barco" }.modelVersion)
    }
}
