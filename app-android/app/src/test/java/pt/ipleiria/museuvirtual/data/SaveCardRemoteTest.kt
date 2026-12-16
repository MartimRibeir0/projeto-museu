package pt.ipleiria.museuvirtual.data

import com.google.gson.Gson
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

class SaveCardRemoteTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    private val gson = Gson()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("museu_save_card_test").toFile()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
        tempDir.deleteRecursively()
    }

    @Test
    fun `saveCard envia PATCH da foto sincroniza exposicoes via PUT e DELETE e persiste entre reinicios`() = runBlocking {
        val photoId = "11111111-1111-4111-8111-111111111111"
        val oldExId = "22222222-2222-4222-8222-222222222222"
        val newExId = "33333333-3333-4333-8333-333333333333"
        val presetRemoteExId = "44444444-4444-4444-8444-444444444444"
        val cacheFile = File(tempDir, "collection_cache.json")

        // 0) Carga inicial GET /photos, GET /exhibitions, GET /devices
        server.enqueue(
            jsonResponse(
                200,
                """
                [
                  {
                    "id": "$photoId",
                    "title": null,
                    "description": null,
                    "memory": null,
                    "takenAt": null,
                    "location": null,
                    "width": 1920,
                    "height": 1080,
                    "mimeType": "image/jpeg",
                    "fileUrl": "/api/v1/photos/$photoId/file",
                    "thumbnailUrl": "/api/v1/photos/$photoId/thumbnail",
                    "labels": [],
                    "exhibitionIds": ["$oldExId"],
                    "version": 1,
                    "createdAt": "2026-12-02T20:00:00Z",
                    "updatedAt": "2026-12-02T20:00:00Z"
                  }
                ]
                """.trimIndent(),
            ),
        )
        server.enqueue(
            jsonResponse(
                200,
                """
                [
                  {
                    "id": "$oldExId",
                    "name": "Antiga",
                    "description": null,
                    "photos": [{"photoId": "$photoId", "position": 0}],
                    "createdAt": "2026-12-02T20:00:00Z",
                    "updatedAt": "2026-12-02T20:00:00Z"
                  },
                  {
                    "id": "$newExId",
                    "name": "Verão 2026",
                    "description": "Praias",
                    "photos": [],
                    "createdAt": "2026-12-02T20:00:00Z",
                    "updatedAt": "2026-12-02T20:00:00Z"
                  }
                ]
                """.trimIndent(),
            ),
        )
        server.enqueue(jsonResponse(200, "[]"))

        // 1) Resolução da exposição predefinida local ("ex-ferias" -> "Férias") no servidor: GET /exhibitions + POST /exhibitions
        server.enqueue(jsonResponse(200, "[]"))
        server.enqueue(
            jsonResponse(
                201,
                """
                {
                  "id": "$presetRemoteExId",
                  "name": "Férias",
                  "description": "Viagens e passeios",
                  "photos": [],
                  "createdAt": "2026-12-02T20:05:00Z",
                  "updatedAt": "2026-12-02T20:05:00Z"
                }
                """.trimIndent(),
            ),
        )

        // 2) PATCH /photos/{id} -> devolve version = 2 e exhibitionIds atuais antes dos PUT/DELETE
        server.enqueue(
            jsonResponse(
                200,
                """
                {
                  "id": "$photoId",
                  "title": "Nazaré ao Pôr do Sol",
                  "description": "Canhão da Nazaré",
                  "memory": "Fim de tarde com amigos",
                  "takenAt": null,
                  "location": null,
                  "width": 1920,
                  "height": 1080,
                  "mimeType": "image/jpeg",
                  "fileUrl": "/api/v1/photos/$photoId/file",
                  "thumbnailUrl": "/api/v1/photos/$photoId/thumbnail",
                  "labels": [
                    {"name": "praia", "score": 0.91, "source": "ai", "modelVersion": "mobilenetv2-0.2", "confirmed": true},
                    {"name": "Atlântico", "score": null, "source": "human", "modelVersion": null, "confirmed": true}
                  ],
                  "exhibitionIds": ["$oldExId"],
                  "version": 2,
                  "createdAt": "2026-12-02T20:00:00Z",
                  "updatedAt": "2026-12-02T20:05:01Z"
                }
                """.trimIndent(),
            ),
        )

        // 3) PUT /exhibitions/{newExId}/photos/{photoId} e PUT /exhibitions/{presetRemoteExId}/photos/{photoId}
        server.enqueue(
            jsonResponse(
                200,
                """
                {
                  "id": "$newExId",
                  "name": "Verão 2026",
                  "description": "Praias",
                  "photos": [{"photoId": "$photoId", "position": 0}],
                  "createdAt": "2026-12-02T20:00:00Z",
                  "updatedAt": "2026-12-02T20:05:02Z"
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            jsonResponse(
                200,
                """
                {
                  "id": "$presetRemoteExId",
                  "name": "Férias",
                  "description": "Viagens e passeios",
                  "photos": [{"photoId": "$photoId", "position": 0}],
                  "createdAt": "2026-12-02T20:05:00Z",
                  "updatedAt": "2026-12-02T20:05:03Z"
                }
                """.trimIndent(),
            ),
        )

        // 4) DELETE /exhibitions/{oldExId}/photos/{photoId}
        server.enqueue(MockResponse().setResponseCode(204))

        val baseUrl = server.url("/api/v1/").toString()
        val api = ApiClient.create(baseUrl = baseUrl, client = ApiClient.createOkHttpClient(isDebug = false))
        val repo = CachedPhotoRepository(
            cache = LocalCollectionCache(cacheFile),
            api = api,
            baseUrl = baseUrl,
        )

        repo.refresh(force = true)
        repeat(3) { server.takeRequest() } // GET /photos, GET /exhibitions, GET /devices

        repo.saveCard(
            id = photoId,
            title = "  Nazaré ao Pôr do Sol  ",
            description = " Canhão da Nazaré ",
            memory = " Fim de tarde com amigos ",
            labels = listOf(
                Label("praia", fromAi = true, score = 0.91f, confirmed = true, modelVersion = "mobilenetv2-0.2"),
                Label("Atlântico", fromAi = false, confirmed = true),
            ),
            exhibitionIds = listOf(newExId, "ex-ferias"),
        )

        // Verifica sequência exata de chamadas HTTP ao backend
        val listExReq = server.takeRequest()
        assertEquals("GET", listExReq.method)
        assertEquals("/api/v1/exhibitions", listExReq.path)

        val createExReq = server.takeRequest()
        assertEquals("POST", createExReq.method)
        assertEquals("/api/v1/exhibitions", createExReq.path)
        assertTrue(createExReq.body.readUtf8().contains("Férias"))

        val patchReq = server.takeRequest()
        assertEquals("PATCH", patchReq.method)
        assertEquals("/api/v1/photos/$photoId", patchReq.path)
        val patchBody = gson.fromJson(patchReq.body.readUtf8(), PhotoUpdateDto::class.java)
        assertEquals("Nazaré ao Pôr do Sol", patchBody.title)
        assertEquals("Canhão da Nazaré", patchBody.description)
        assertEquals("Fim de tarde com amigos", patchBody.memory)
        assertEquals(2, patchBody.labels?.size)
        assertTrue(patchBody.labels!!.all { it.confirmed })

        val putNewReq = server.takeRequest()
        assertEquals("PUT", putNewReq.method)
        assertEquals("/api/v1/exhibitions/$newExId/photos/$photoId", putNewReq.path)
        assertEquals(0, gson.fromJson(putNewReq.body.readUtf8(), PositionInDto::class.java).position)

        val putPresetReq = server.takeRequest()
        assertEquals("PUT", putPresetReq.method)
        assertEquals("/api/v1/exhibitions/$presetRemoteExId/photos/$photoId", putPresetReq.path)

        val delOldReq = server.takeRequest()
        assertEquals("DELETE", delOldReq.method)
        assertEquals("/api/v1/exhibitions/$oldExId/photos/$photoId", delOldReq.path)

        // Verifica consistência após simular reinício da app a partir da cache em disco
        val reopenedRepo = CachedPhotoRepository(cache = LocalCollectionCache(cacheFile))
        val restored = reopenedRepo.photos.value.single { it.id == photoId }
        assertEquals("Nazaré ao Pôr do Sol", restored.title)
        assertEquals("Fim de tarde com amigos", restored.memory)
        assertEquals(listOf("praia", "Atlântico"), restored.confirmedLabels.map { it.name })
        assertEquals(listOf(newExId, presetRemoteExId), restored.exhibitionIds)
        assertEquals(listOf(photoId), reopenedRepo.exhibitions.value.first { it.id == newExId }.photoIds)
        assertEquals(listOf(photoId), reopenedRepo.exhibitions.value.first { it.id == presetRemoteExId }.photoIds)
        assertTrue(reopenedRepo.exhibitions.value.first { it.id == oldExId }.photoIds.isEmpty())
    }

    @Test
    fun `saveCard propaga erro HTTP sem corromper ficha local quando servidor falha`() = runBlocking {
        val photoId = "11111111-1111-4111-8111-111111111111"
        val cacheFile = File(tempDir, "cache_err.json")

        server.enqueue(
            jsonResponse(
                200,
                """
                [
                  {
                    "id": "$photoId",
                    "title": "Original",
                    "description": null,
                    "memory": null,
                    "takenAt": null,
                    "location": null,
                    "width": 800,
                    "height": 600,
                    "mimeType": "image/jpeg",
                    "fileUrl": "/api/v1/photos/$photoId/file",
                    "thumbnailUrl": "/api/v1/photos/$photoId/thumbnail",
                    "labels": [],
                    "exhibitionIds": [],
                    "version": 1,
                    "createdAt": "2026-12-02T20:00:00Z",
                    "updatedAt": "2026-12-02T20:00:00Z"
                  }
                ]
                """.trimIndent(),
            ),
        )
        server.enqueue(jsonResponse(200, "[]"))
        server.enqueue(jsonResponse(200, "[]"))
        server.enqueue(jsonResponse(500, """{"detail":"Erro interno"}"""))

        val baseUrl = server.url("/api/v1/").toString()
        val api = ApiClient.create(baseUrl = baseUrl, client = ApiClient.createOkHttpClient(isDebug = false))
        val repo = CachedPhotoRepository(cache = LocalCollectionCache(cacheFile), api = api, baseUrl = baseUrl)
        repo.refresh(force = true)

        val err = runCatching {
            repo.saveCard(photoId, "Alterado", "", "", emptyList(), emptyList())
        }.exceptionOrNull()

        assertTrue(err is IOException)
        assertEquals("Original", repo.photos.value.single().title)
    }

    @Test
    fun `modo sem rede assinala isOffline devolve mensagem legivel em PT e preserva cache ate reconectar`() = runBlocking {
        val photoId = "11111111-1111-4111-8111-111111111111"
        val cacheFile = File(tempDir, "cache_offline.json")

        server.enqueue(
            jsonResponse(
                200,
                """
                [
                  {
                    "id": "$photoId",
                    "title": "Em Cache",
                    "description": "Descrição inicial",
                    "memory": null,
                    "takenAt": null,
                    "location": null,
                    "width": 800,
                    "height": 600,
                    "mimeType": "image/jpeg",
                    "fileUrl": "/api/v1/photos/$photoId/file",
                    "thumbnailUrl": "/api/v1/photos/$photoId/thumbnail",
                    "labels": [],
                    "exhibitionIds": [],
                    "version": 1,
                    "createdAt": "2026-12-02T20:00:00Z",
                    "updatedAt": "2026-12-02T20:00:00Z"
                  }
                ]
                """.trimIndent(),
            ),
        )
        server.enqueue(jsonResponse(200, "[]"))
        server.enqueue(jsonResponse(200, "[]"))

        val baseUrl = server.url("/api/v1/").toString()
        val api = ApiClient.create(baseUrl = baseUrl, client = ApiClient.createOkHttpClient(isDebug = false))
        val repo = CachedPhotoRepository(cache = LocalCollectionCache(cacheFile), api = api, baseUrl = baseUrl)

        repo.refresh(force = true)
        assertFalse(repo.isOffline.value)

        // Simula perda total de ligação ao servidor
        server.shutdown()

        val saveErr = runCatching {
            repo.saveCard(photoId, "Novo Título", "Nova descrição", "", emptyList(), emptyList())
        }.exceptionOrNull()
        assertTrue(saveErr is IOException)
        assertTrue(repo.isOffline.value)
        assertTrue("Esperava mensagem em PT-PT, obteve: ${saveErr?.message}", saveErr?.message.orEmpty().startsWith("Sem ligação ao servidor."))
        assertEquals("Em Cache", repo.photos.value.single().title)

        val aiErr = runCatching { repo.analyzePhoto(photoId) }.exceptionOrNull()
        assertTrue(aiErr is IOException)
        assertTrue(aiErr?.message.orEmpty().startsWith("Sem ligação ao servidor."))
    }

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
}
