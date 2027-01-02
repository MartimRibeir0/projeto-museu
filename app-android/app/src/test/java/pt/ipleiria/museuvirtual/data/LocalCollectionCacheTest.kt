package pt.ipleiria.museuvirtual.data

import kotlinx.coroutines.runBlocking
import okhttp3.MultipartBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import pt.ipleiria.museuvirtual.domain.Label
import java.io.File
import java.io.IOException
import java.nio.file.Files

class LocalCollectionCacheTest {
    private lateinit var tempDir: File
    private lateinit var cacheFile: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("museu_local_cache").toFile()
        cacheFile = File(tempDir, "collection_cache.json")
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `cache local persiste fichas etiquetas e exposicoes entre sessoes`() = runBlocking {
        val cache = LocalCollectionCache(cacheFile)
        val repo1 = CachedPhotoRepository(cache = cache)

        val (photoId) = repo1.add(listOf(PickedPhoto("content://media/picker/42", 1920, 1080)))
        val ex = repo1.createExhibition("Batalha", "Visita de inverno")
        repo1.saveCard(
            id = photoId,
            title = "Capelas Imperfeitas",
            description = "Abóbada aberta",
            memory = "Tarde de sol",
            labels = listOf(Label("Arquitetura"), Label("Monumento", fromAi = true, score = 0.88f, confirmed = true)),
            exhibitionIds = listOf(ex.id),
        )

        // Simula fechar e voltar a abrir a app lendo do mesmo ficheiro de cache
        val repo2 = CachedPhotoRepository(cache = LocalCollectionCache(cacheFile))
        assertEquals(1, repo2.photos.value.size)
        val restored = repo2.photos.value.single()
        assertEquals("Capelas Imperfeitas", restored.title)
        assertEquals("content://media/picker/42", restored.thumbnailUri)
        assertEquals(2, restored.labels.size)
        assertEquals(listOf(photoId), repo2.exhibitions.value.first { it.id == ex.id }.photoIds)
    }

    @Test
    fun `refresh evita downloads repetidos dentro do TTL e preserva rascunhos locais`() = runBlocking {
        var nowMillis = 1_000L
        val fakeApi = CountingMuseuApi()
        val repo = CachedPhotoRepository(
            cache = LocalCollectionCache(cacheFile),
            api = fakeApi,
            baseUrl = "http://10.0.2.2:8000/api/v1/",
            ttlMillis = 60_000L,
            clock = { nowMillis },
        )

        val (localDraftId) = repo.add(listOf(PickedPhoto("content://media/picker/local1", 800, 600)))

        // 1.ª carga consulta o backend
        repo.refresh()
        assertEquals(1, fakeApi.listPhotosCalls)
        assertEquals(1, fakeApi.listExhibitionsCalls)
        assertEquals(listOf(localDraftId, "remote-1"), repo.photos.value.map { it.id })
        assertEquals(
            "http://10.0.2.2:8000/api/v1/photos/remote-1/thumbnail",
            repo.photos.value.first { it.id == "remote-1" }.thumbnailUri,
        )

        // Nova navegação para a coleção dentro do TTL não repete o download
        nowMillis += 15_000L
        repo.refresh()
        assertEquals(1, fakeApi.listPhotosCalls)
        assertEquals(1, fakeApi.listExhibitionsCalls)

        // Após expirar o TTL volta a sincronizar; se a rede falhar a seguir, mantém os dados em cache
        nowMillis += 60_000L
        repo.refresh()
        assertEquals(2, fakeApi.listPhotosCalls)

        fakeApi.shouldFail = true
        repo.refresh(force = true)
        assertEquals(listOf(localDraftId, "remote-1"), repo.photos.value.map { it.id })
    }

    private class CountingMuseuApi : MuseuApi {
        var listPhotosCalls = 0
        var listExhibitionsCalls = 0
        var shouldFail = false

        override suspend fun health() = HealthDto("ok")

        override suspend fun listPhotos(exhibitionId: String?, label: String?, titleQuery: String?): List<PhotoDto> {
            listPhotosCalls++
            if (shouldFail) throw IOException("Sem rede")
            return listOf(
                PhotoDto(
                    id = "remote-1",
                    title = "Castelo de Leiria",
                    description = "Vista da cidade",
                    memory = null,
                    takenAt = null,
                    location = "Leiria",
                    width = 2048,
                    height = 1536,
                    mimeType = "image/jpeg",
                    fileUrl = "/api/v1/photos/remote-1/file",
                    thumbnailUrl = "/api/v1/photos/remote-1/thumbnail",
                    labels = listOf(LabelDto("História", confirmed = true)),
                    exhibitionIds = listOf("ex-remota"),
                    position = 0,
                    version = 1,
                    createdAt = "2026-12-01T12:00:00Z",
                    updatedAt = "2026-12-01T12:00:00Z",
                ),
            )
        }

        override suspend fun reorderPhotos(body: PhotoOrderInDto): List<PhotoDto> = listPhotos()

        override suspend fun uploadPhoto(file: MultipartBody.Part): PhotoDto = listPhotos().first()

        override suspend fun analyzePhoto(id: String): AnalysisTaskDto = AnalysisTaskDto(taskId = "t-1", status = "done", labels = emptyList(), modelVersion = "m-1")

        override suspend fun getAnalysis(taskId: String): AnalysisTaskDto = AnalysisTaskDto(taskId = taskId, status = "done", labels = emptyList(), modelVersion = "m-1")

        override suspend fun getPhoto(id: String): PhotoDto = listPhotos().first()

        override suspend fun updatePhoto(id: String, body: PhotoUpdateDto): PhotoDto = listPhotos().first()

        override suspend fun deletePhoto(id: String) = Unit

        override suspend fun listExhibitions(): List<ExhibitionDto> {
            listExhibitionsCalls++
            if (shouldFail) throw IOException("Sem rede")
            return listOf(
                ExhibitionDto(
                    id = "ex-remota",
                    name = "Património",
                    description = "Monumentos",
                    photos = listOf(ExhibitionPhotoDto("remote-1", 0)),
                    createdAt = "2026-12-01T12:00:00Z",
                    updatedAt = "2026-12-01T12:00:00Z",
                ),
            )
        }

        override suspend fun createExhibition(body: ExhibitionInDto): ExhibitionDto = listExhibitions().first()

        override suspend fun updateExhibition(id: String, body: ExhibitionUpdateDto): ExhibitionDto = listExhibitions().first()

        override suspend fun deleteExhibition(id: String) = Unit

        override suspend fun putExhibitionPhoto(exhibitionId: String, photoId: String, body: PositionInDto): ExhibitionDto = listExhibitions().first()

        override suspend fun removeExhibitionPhoto(exhibitionId: String, photoId: String) = Unit

        override suspend fun listDevices(): List<DeviceDto> = emptyList()

        override suspend fun latestReading(deviceId: String): ReadingDto = error("não usado")

        override suspend fun sendCommand(deviceId: String, body: CommandInDto): CommandDto = error("não usado")

        override suspend fun getCommand(id: String): CommandDto = error("não usado")
    }
}
