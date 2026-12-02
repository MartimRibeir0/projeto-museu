package pt.ipleiria.museuvirtual.data

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import pt.ipleiria.museuvirtual.domain.CollectionFilter
import pt.ipleiria.museuvirtual.domain.Exhibition
import pt.ipleiria.museuvirtual.domain.Label
import pt.ipleiria.museuvirtual.domain.Photo
import java.io.File
import java.io.IOException
import java.nio.file.Files

class CollectionGridAndDeleteTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("museu_collection_delete_test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `filtros da colecao usam apenas categorias confirmadas e exposicoes`() {
        val exVerao = Exhibition("ex-1", "Verão", "", listOf("p1", "p2"))
        val exCidade = Exhibition("ex-2", "Cidade", "", listOf("p3"))

        val p1 = Photo(
            id = "p1",
            uri = "http://10.0.2.2:8000/api/v1/photos/p1/file",
            thumbnailUri = "http://10.0.2.2:8000/api/v1/photos/p1/thumbnail",
            width = 1600,
            height = 1200,
            title = "Praia do Norte",
            description = "",
            memory = "",
            labels = listOf(
                Label("Praia", fromAi = true, score = 0.90f, confirmed = true),
                Label("Surf", fromAi = true, score = 0.60f, confirmed = false), // candidata não confirmada
            ),
            exhibitionIds = listOf("ex-1"),
        )
        val p2 = Photo(
            id = "p2",
            uri = "http://10.0.2.2:8000/api/v1/photos/p2/file",
            thumbnailUri = "http://10.0.2.2:8000/api/v1/photos/p2/thumbnail",
            width = 1600,
            height = 1200,
            title = "Pinhal de Leiria",
            description = "",
            memory = "",
            labels = listOf(Label("Natureza", fromAi = false, confirmed = true)),
            exhibitionIds = listOf("ex-1"),
        )
        val p3 = Photo(
            id = "p3",
            uri = "http://10.0.2.2:8000/api/v1/photos/p3/file",
            thumbnailUri = "http://10.0.2.2:8000/api/v1/photos/p3/thumbnail",
            width = 1200,
            height = 1600,
            title = "Sé de Leiria",
            description = "",
            memory = "",
            labels = listOf(Label("praia", fromAi = false, confirmed = false), Label("Arquitetura", confirmed = true)),
            exhibitionIds = listOf("ex-2"),
        )

        val photos = listOf(p1, p2, p3)
        val exhibitions = listOf(exVerao, exCidade)

        // Só categorias confirmadas aparecem nos chips de filtro ("Surf" não aparece)
        assertEquals(listOf("Arquitetura", "Natureza", "Praia"), CollectionFilter.availableConfirmedCategories(photos))

        // Filtro por exposição
        assertEquals(listOf("p1", "p2"), CollectionFilter.apply(photos, exhibitionId = "ex-1", exhibitions = exhibitions).map { it.id })
        assertEquals(listOf("p3"), CollectionFilter.apply(photos, exhibitionId = "ex-2", exhibitions = exhibitions).map { it.id })

        // Filtro por categoria confirmada (insensível a maiúsculas; ignora não confirmadas)
        assertEquals(listOf("p1"), CollectionFilter.apply(photos, confirmedCategory = "praia").map { it.id })
        assertTrue(CollectionFilter.apply(photos, confirmedCategory = "surf").isEmpty())

        // Filtro combinado (exposição + categoria)
        assertEquals(
            listOf("p2"),
            CollectionFilter.apply(photos, exhibitionId = "ex-1", confirmedCategory = "Natureza", exhibitions = exhibitions).map { it.id },
        )

        // Pesquisa por título (insensível a maiúsculas e acentos) isolada e combinada com categoria/exposição
        assertEquals(listOf("p3"), CollectionFilter.apply(photos, titleQuery = "se de leiria").map { it.id })
        assertEquals(listOf("p2", "p3"), CollectionFilter.apply(photos, titleQuery = "LEIRIA").map { it.id })
        assertEquals(
            listOf("p2"),
            CollectionFilter.apply(
                photos,
                titleQuery = "leiria",
                exhibitionId = "ex-1",
                confirmedCategory = "natureza",
                exhibitions = exhibitions,
            ).map { it.id },
        )
        assertTrue(CollectionFilter.apply(photos, titleQuery = "montanha").isEmpty())
    }

    @Test
    fun `delete chama DELETE no servidor limpa exposicoes e persiste na cache`() = runBlocking {
        val photoId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        val exId = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
        val cacheFile = File(tempDir, "cache_del.json")

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    [
                      {
                        "id": "$photoId",
                        "title": "Farol",
                        "description": null,
                        "memory": null,
                        "takenAt": null,
                        "location": null,
                        "width": 1600,
                        "height": 1200,
                        "mimeType": "image/jpeg",
                        "fileUrl": "/api/v1/photos/$photoId/file",
                        "thumbnailUrl": "/api/v1/photos/$photoId/thumbnail",
                        "labels": [{"name": "Mar", "source": "human", "confirmed": true}],
                        "exhibitionIds": ["$exId"],
                        "version": 1,
                        "createdAt": "2026-12-02T21:00:00Z",
                        "updatedAt": "2026-12-02T21:00:00Z"
                      }
                    ]
                    """.trimIndent(),
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    [
                      {
                        "id": "$exId",
                        "name": "Costa",
                        "description": null,
                        "photos": [{"photoId": "$photoId", "position": 0}],
                        "createdAt": "2026-12-02T21:00:00Z",
                        "updatedAt": "2026-12-02T21:00:00Z"
                      }
                    ]
                    """.trimIndent(),
                ),
        )
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("[]"))
        server.enqueue(MockResponse().setResponseCode(204))

        val baseUrl = server.url("/api/v1/").toString()
        val api = ApiClient.create(baseUrl = baseUrl, client = ApiClient.createOkHttpClient(isDebug = false))
        val repo = CachedPhotoRepository(cache = LocalCollectionCache(cacheFile), api = api, baseUrl = baseUrl)

        repo.refresh(force = true)
        repeat(3) { server.takeRequest() }
        assertEquals("${baseUrl}photos/$photoId/thumbnail", repo.photos.value.single().thumbnailUri)

        repo.delete(photoId)

        val delReq = server.takeRequest()
        assertEquals("DELETE", delReq.method)
        assertEquals("/api/v1/photos/$photoId", delReq.path)
        assertTrue(repo.photos.value.isEmpty())
        assertTrue(repo.exhibitions.value.first { it.id == exId }.photoIds.isEmpty())

        // Reabrir da cache confirma que a eliminação foi persistida
        val reopened = CachedPhotoRepository(cache = LocalCollectionCache(cacheFile))
        assertTrue(reopened.photos.value.isEmpty())
        assertTrue(reopened.exhibitions.value.first { it.id == exId }.photoIds.isEmpty())
    }

    @Test
    fun `delete mantem fotografia local quando servidor recusa com 403`() = runBlocking {
        val photoId = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
        val cacheFile = File(tempDir, "cache_del_err.json")

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    [
                      {
                        "id": "$photoId",
                        "title": "Protegida",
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
                        "createdAt": "2026-12-02T21:00:00Z",
                        "updatedAt": "2026-12-02T21:00:00Z"
                      }
                    ]
                    """.trimIndent(),
                ),
        )
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("[]"))
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("[]"))
        server.enqueue(MockResponse().setResponseCode(403).setHeader("Content-Type", "application/json").setBody("""{"detail":"Sem permissão"}"""))

        val baseUrl = server.url("/api/v1/").toString()
        val api = ApiClient.create(baseUrl = baseUrl, client = ApiClient.createOkHttpClient(isDebug = false))
        val repo = CachedPhotoRepository(cache = LocalCollectionCache(cacheFile), api = api, baseUrl = baseUrl)
        repo.refresh(force = true)

        val err = runCatching { repo.delete(photoId) }.exceptionOrNull()
        assertTrue(err is IOException)
        assertTrue(err!!.message!!.contains("Sem autorização"))
        assertEquals(listOf(photoId), repo.photos.value.map { it.id })
    }
}
