package pt.ipleiria.museuvirtual.data

import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import pt.ipleiria.museuvirtual.domain.CollectionFilter
import pt.ipleiria.museuvirtual.domain.OrderUtils
import java.io.File
import java.nio.file.Files

class CollectionReorderTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    private val gson = Gson()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("museu_reorder_test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `OrderUtils move e desloca itens sem perder elementos`() {
        val base = listOf("a", "b", "c", "d")
        assertEquals(listOf("b", "a", "c", "d"), OrderUtils.shiftItem(base, 0, +1))
        assertEquals(listOf("a", "c", "b", "d"), OrderUtils.shiftItem(base, 2, -1))
        assertEquals(listOf("a", "b", "c", "d"), OrderUtils.shiftItem(base, 0, -1))
        assertEquals(listOf("d", "a", "b", "c"), OrderUtils.moveItem(base, 3, 0))
    }

    @Test
    fun `reorderCollection grava ordem no backend via PUT photos_order e sobrevive a reinicio`() = runBlocking {
        val p1 = "11111111-1111-4111-8111-111111111111"
        val p2 = "22222222-2222-4222-8222-222222222222"
        val p3 = "33333333-3333-4333-8333-333333333333"
        val cacheFile = File(tempDir, "cache_order.json")

        // Carga inicial p1, p2, p3
        server.enqueue(
            jsonResponse(
                200,
                """
                [
                  ${photoJson(p1, "Primeira", 0)},
                  ${photoJson(p2, "Segunda", 1)},
                  ${photoJson(p3, "Terceira", 2)}
                ]
                """.trimIndent(),
            ),
        )
        server.enqueue(jsonResponse(200, "[]"))
        server.enqueue(jsonResponse(200, "[]"))

        // PUT /photos/order -> devolve [p3, p1, p2]
        server.enqueue(
            jsonResponse(
                200,
                """
                [
                  ${photoJson(p3, "Terceira", 0)},
                  ${photoJson(p1, "Primeira", 1)},
                  ${photoJson(p2, "Segunda", 2)}
                ]
                """.trimIndent(),
            ),
        )

        val baseUrl = server.url("/api/v1/").toString()
        val api = ApiClient.create(baseUrl = baseUrl, client = ApiClient.createOkHttpClient(isDebug = false))
        val repo = CachedPhotoRepository(cache = LocalCollectionCache(cacheFile), api = api, baseUrl = baseUrl)

        repo.refresh(force = true)
        repeat(3) { server.takeRequest() }
        assertEquals(listOf(p1, p2, p3), repo.photos.value.map { it.id })

        repo.reorderCollection(listOf(p3, p1, p2))

        val putReq = server.takeRequest()
        assertEquals("PUT", putReq.method)
        assertEquals("/api/v1/photos/order", putReq.path)
        val sentOrder = gson.fromJson(putReq.body.readUtf8(), PhotoOrderInDto::class.java)
        assertEquals(listOf(p3, p1, p2), sentOrder.photoIds)

        assertEquals(listOf(p3, p1, p2), repo.photos.value.map { it.id })
        assertEquals(listOf(0, 1, 2), repo.photos.value.map { it.position })

        // Reabrir da cache em disco confirma estabilidade após reinício
        val reopened = CachedPhotoRepository(cache = LocalCollectionCache(cacheFile))
        assertEquals(listOf(p3, p1, p2), reopened.photos.value.map { it.id })
        assertEquals(listOf(0, 1, 2), reopened.photos.value.map { it.position })
    }

    @Test
    fun `reorderExhibitionPhotos grava posicoes de slot sequenciais no backend e reflete na filtragem`() = runBlocking {
        val p1 = "11111111-1111-4111-8111-111111111111"
        val p2 = "22222222-2222-4222-8222-222222222222"
        val exId = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
        val cacheFile = File(tempDir, "cache_slots.json")

        server.enqueue(jsonResponse(200, "[${photoJson(p1, "A", 0, exId)}, ${photoJson(p2, "B", 1, exId)}]"))
        server.enqueue(
            jsonResponse(
                200,
                """
                [
                  {
                    "id": "$exId",
                    "name": "Sala Principal",
                    "description": null,
                    "photos": [
                      {"photoId": "$p1", "position": 0},
                      {"photoId": "$p2", "position": 1}
                    ],
                    "createdAt": "2026-12-02T22:30:00Z",
                    "updatedAt": "2026-12-02T22:30:00Z"
                  }
                ]
                """.trimIndent(),
            ),
        )
        server.enqueue(jsonResponse(200, "[]"))

        // PUT slot 0 = p2 e PUT slot 1 = p1
        server.enqueue(
            jsonResponse(
                200,
                """
                {
                  "id": "$exId",
                  "name": "Sala Principal",
                  "description": null,
                  "photos": [
                    {"photoId": "$p2", "position": 0},
                    {"photoId": "$p1", "position": 0}
                  ],
                  "createdAt": "2026-12-02T22:30:00Z",
                  "updatedAt": "2026-12-02T22:31:00Z"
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
                  "name": "Sala Principal",
                  "description": null,
                  "photos": [
                    {"photoId": "$p2", "position": 0},
                    {"photoId": "$p1", "position": 1}
                  ],
                  "createdAt": "2026-12-02T22:30:00Z",
                  "updatedAt": "2026-12-02T22:31:01Z"
                }
                """.trimIndent(),
            ),
        )

        val baseUrl = server.url("/api/v1/").toString()
        val api = ApiClient.create(baseUrl = baseUrl, client = ApiClient.createOkHttpClient(isDebug = false))
        val repo = CachedPhotoRepository(cache = LocalCollectionCache(cacheFile), api = api, baseUrl = baseUrl)

        repo.refresh(force = true)
        repeat(3) { server.takeRequest() }

        repo.reorderExhibitionPhotos(exId, listOf(p2, p1))

        val slot0Req = server.takeRequest()
        val slot1Req = server.takeRequest()
        assertEquals("PUT", slot0Req.method)
        assertEquals("/api/v1/exhibitions/$exId/photos/$p2", slot0Req.path)
        assertEquals(0, gson.fromJson(slot0Req.body.readUtf8(), PositionInDto::class.java).position)

        assertEquals("PUT", slot1Req.method)
        assertEquals("/api/v1/exhibitions/$exId/photos/$p1", slot1Req.path)
        assertEquals(1, gson.fromJson(slot1Req.body.readUtf8(), PositionInDto::class.java).position)

        // Ordem persistida na exposição e refletida quando a grelha filtra pela exposição
        val reopened = CachedPhotoRepository(cache = LocalCollectionCache(cacheFile))
        assertEquals(listOf(p2, p1), reopened.exhibitions.value.first { it.id == exId }.photoIds)
        val filteredBySlot = CollectionFilter.apply(reopened.photos.value, exhibitionId = exId, exhibitions = reopened.exhibitions.value)
        assertEquals(listOf(p2, p1), filteredBySlot.map { it.id })
    }

    private fun photoJson(id: String, title: String, pos: Int, exId: String? = null): String = """
        {
          "id": "$id",
          "title": "$title",
          "description": null,
          "memory": null,
          "takenAt": null,
          "location": null,
          "width": 1600,
          "height": 1200,
          "mimeType": "image/jpeg",
          "fileUrl": "/api/v1/photos/$id/file",
          "thumbnailUrl": "/api/v1/photos/$id/thumbnail",
          "labels": [],
          "exhibitionIds": [${if (exId != null) "\"$exId\"" else ""}],
          "position": $pos,
          "version": 1,
          "createdAt": "2026-12-02T22:30:00Z",
          "updatedAt": "2026-12-02T22:30:00Z"
        }
    """.trimIndent()

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
}
