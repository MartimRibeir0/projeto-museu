package pt.ipleiria.museuvirtual.data

import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ExhibitionsCrudTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    private val gson = Gson()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("museu_exhibitions_crud").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `CRUD completo de exposicoes e associacao desassociacao de fotos sem duplicar ficheiros`() = runBlocking {
        val photo1 = "11111111-1111-4111-8111-111111111111"
        val photo2 = "22222222-2222-4222-8222-222222222222"
        val exId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        val cacheFile = File(tempDir, "cache_ex.json")

        // 0) refresh inicial: 2 fotos existentes, 0 exposições no servidor
        server.enqueue(
            jsonResponse(
                200,
                """
                [
                  {
                    "id": "$photo1",
                    "title": "Mosteiro de Alcobaça",
                    "description": null,
                    "memory": null,
                    "takenAt": null,
                    "location": null,
                    "width": 1600,
                    "height": 1200,
                    "mimeType": "image/jpeg",
                    "fileUrl": "/api/v1/photos/$photo1/file",
                    "thumbnailUrl": "/api/v1/photos/$photo1/thumbnail",
                    "labels": [],
                    "exhibitionIds": [],
                    "version": 1,
                    "createdAt": "2026-12-02T22:00:00Z",
                    "updatedAt": "2026-12-02T22:00:00Z"
                  },
                  {
                    "id": "$photo2",
                    "title": "Convento de Cristo",
                    "description": null,
                    "memory": null,
                    "takenAt": null,
                    "location": null,
                    "width": 1600,
                    "height": 1200,
                    "mimeType": "image/jpeg",
                    "fileUrl": "/api/v1/photos/$photo2/file",
                    "thumbnailUrl": "/api/v1/photos/$photo2/thumbnail",
                    "labels": [],
                    "exhibitionIds": [],
                    "version": 1,
                    "createdAt": "2026-12-02T22:00:01Z",
                    "updatedAt": "2026-12-02T22:00:01Z"
                  }
                ]
                """.trimIndent(),
            ),
        )
        server.enqueue(jsonResponse(200, "[]"))
        server.enqueue(jsonResponse(200, "[]"))

        // 1) POST /exhibitions -> cria "Património"
        server.enqueue(
            jsonResponse(
                201,
                """
                {
                  "id": "$exId",
                  "name": "Património",
                  "description": "Monumentos da região",
                  "photos": [],
                  "createdAt": "2026-12-02T22:01:00Z",
                  "updatedAt": "2026-12-02T22:01:00Z"
                }
                """.trimIndent(),
            ),
        )

        // 2) PATCH /exhibitions/{exId} -> renomeia para "Património Mundial"
        server.enqueue(
            jsonResponse(
                200,
                """
                {
                  "id": "$exId",
                  "name": "Património Mundial",
                  "description": "UNESCO Centro",
                  "photos": [],
                  "createdAt": "2026-12-02T22:01:00Z",
                  "updatedAt": "2026-12-02T22:02:00Z"
                }
                """.trimIndent(),
            ),
        )

        // 3) PUT /exhibitions/{exId}/photos/{photo1} (position = 0) e PUT .../{photo2} (position = 1)
        server.enqueue(
            jsonResponse(
                200,
                """
                {
                  "id": "$exId",
                  "name": "Património Mundial",
                  "description": "UNESCO Centro",
                  "photos": [{"photoId": "$photo1", "position": 0}],
                  "createdAt": "2026-12-02T22:01:00Z",
                  "updatedAt": "2026-12-02T22:03:00Z"
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            jsonResponse(
                200,
                """
                {
                  "id": "$exId",
                  "name": "Património Mundial",
                  "description": "UNESCO Centro",
                  "photos": [
                    {"photoId": "$photo1", "position": 0},
                    {"photoId": "$photo2", "position": 1}
                  ],
                  "createdAt": "2026-12-02T22:01:00Z",
                  "updatedAt": "2026-12-02T22:03:01Z"
                }
                """.trimIndent(),
            ),
        )

        // 4) DELETE /exhibitions/{exId}/photos/{photo1} -> desassocia photo1
        server.enqueue(MockResponse().setResponseCode(204))

        // 5) DELETE /exhibitions/{exId} -> apaga a exposição mas mantém photo1 e photo2 na coleção
        server.enqueue(MockResponse().setResponseCode(204))

        val baseUrl = server.url("/api/v1/").toString()
        val api = ApiClient.create(baseUrl = baseUrl, client = ApiClient.createOkHttpClient(isDebug = false))
        val repo = CachedPhotoRepository(cache = LocalCollectionCache(cacheFile), api = api, baseUrl = baseUrl)

        repo.refresh(force = true)
        repeat(3) { server.takeRequest() }

        // Create
        val created = repo.createExhibition("  Património  ", "Monumentos da região")
        assertEquals(exId, created.id)
        assertEquals("Património", created.name)
        val postReq = server.takeRequest()
        assertEquals("POST", postReq.method)
        assertEquals("/api/v1/exhibitions", postReq.path)

        // Rename / Update
        val renamed = repo.updateExhibition(exId, "Património Mundial", "UNESCO Centro")
        assertEquals("Património Mundial", renamed.name)
        assertEquals("UNESCO Centro", renamed.description)
        val patchReq = server.takeRequest()
        assertEquals("PATCH", patchReq.method)
        assertEquals("/api/v1/exhibitions/$exId", patchReq.path)
        val patchBody = gson.fromJson(patchReq.body.readUtf8(), ExhibitionUpdateDto::class.java)
        assertEquals("Património Mundial", patchBody.name)

        // Associar fotos por ID (nenhum POST /photos de upload é feito!)
        repo.setExhibitionPhotoMembership(exId, photo1, included = true)
        repo.setExhibitionPhotoMembership(exId, photo2, included = true)
        val put1 = server.takeRequest()
        val put2 = server.takeRequest()
        assertEquals("PUT", put1.method)
        assertEquals("/api/v1/exhibitions/$exId/photos/$photo1", put1.path)
        assertEquals(0, gson.fromJson(put1.body.readUtf8(), PositionInDto::class.java).position)
        assertEquals("PUT", put2.method)
        assertEquals("/api/v1/exhibitions/$exId/photos/$photo2", put2.path)
        assertEquals(1, gson.fromJson(put2.body.readUtf8(), PositionInDto::class.java).position)

        assertEquals(listOf(photo1, photo2), repo.exhibitions.value.first { it.id == exId }.photoIds)
        assertTrue(exId in repo.photos.value.first { it.id == photo1 }.exhibitionIds)
        assertEquals(2, repo.photos.value.size) // sem duplicação de fotografias

        // Desassociar photo1
        repo.setExhibitionPhotoMembership(exId, photo1, included = false)
        val removeLinkReq = server.takeRequest()
        assertEquals("DELETE", removeLinkReq.method)
        assertEquals("/api/v1/exhibitions/$exId/photos/$photo1", removeLinkReq.path)
        assertEquals(listOf(photo2), repo.exhibitions.value.first { it.id == exId }.photoIds)
        assertTrue(exId !in repo.photos.value.first { it.id == photo1 }.exhibitionIds)

        // Apagar exposição -> fotos continuam intactas na coleção
        repo.deleteExhibition(exId)
        val delExReq = server.takeRequest()
        assertEquals("DELETE", delExReq.method)
        assertEquals("/api/v1/exhibitions/$exId", delExReq.path)
        assertTrue(repo.exhibitions.value.none { it.id == exId })
        assertEquals(listOf(photo1, photo2), repo.photos.value.map { it.id })
        assertTrue(repo.photos.value.all { it.exhibitionIds.isEmpty() })
    }

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
}
