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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

class MultipartUploadTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("museu_upload_test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `upload multipart envia ficheiro em streaming reporta progresso e atualiza colecao`() = runBlocking {
        val imageBytes = ByteArray(40 * 1024) { (it % 251).toByte() }
        val uploadedId = "00000000-0000-4000-8000-000000000099"
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "id": "$uploadedId",
                      "title": null,
                      "description": null,
                      "memory": null,
                      "takenAt": null,
                      "location": null,
                      "width": 1600,
                      "height": 1200,
                      "mimeType": "image/jpeg",
                      "fileUrl": "/api/v1/photos/$uploadedId/file",
                      "thumbnailUrl": "/api/v1/photos/$uploadedId/thumbnail",
                      "labels": [],
                      "exhibitionIds": [],
                      "version": 1,
                      "createdAt": "2026-12-02T19:00:00Z",
                      "updatedAt": "2026-12-02T19:00:00Z"
                    }
                    """.trimIndent(),
                ),
        )

        val baseUrl = server.url("/api/v1/").toString()
        val client = ApiClient.createOkHttpClient(isDebug = true)
        val api = ApiClient.create(baseUrl = baseUrl, client = client)
        val opener = PhotoStreamOpener { uri ->
            assertEquals("content://media/picker/99", uri)
            UploadPayload(
                fileName = "praia 2026.jpg",
                mimeType = "image/jpeg",
                contentLength = imageBytes.size.toLong(),
                openStream = { ByteArrayInputStream(imageBytes) },
            )
        }
        val repo = CachedPhotoRepository(
            cache = LocalCollectionCache(File(tempDir, "cache.json")),
            api = api,
            streamOpener = opener,
            baseUrl = baseUrl,
        )

        val progressEvents = CopyOnWriteArrayList<UploadProgress>()
        val ids = repo.add(listOf(PickedPhoto("content://media/picker/99", 1600, 1200))) { p ->
            progressEvents += p
        }

        assertEquals(listOf(uploadedId), ids)
        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/api/v1/photos", recorded.path)
        assertTrue(recorded.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data"))
        val rawBody = recorded.body.readByteArray()
        val headerPreview = String(rawBody, 0, minOf(rawBody.size, 512), Charsets.ISO_8859_1)
        assertTrue(headerPreview.contains("""name="file""""))
        assertTrue(headerPreview.contains("""filename="praia 2026.jpg""""))
        assertTrue(rawBody.size > imageBytes.size)

        // Progresso monotónico de 0 até 100% em múltiplos chunks (8 KiB -> pelo menos 5 passos de escrita)
        assertTrue("Esperava eventos intermédios de progresso, obteve ${progressEvents.size}", progressEvents.size >= 5)
        assertEquals(0L, progressEvents.first().bytesSent)
        assertEquals(imageBytes.size.toLong(), progressEvents.last().bytesSent)
        assertEquals(1f, progressEvents.last().overallFraction, 0.0001f)
        for (i in 1 until progressEvents.size) {
            assertTrue(progressEvents[i].bytesSent >= progressEvents[i - 1].bytesSent)
        }

        val saved = repo.photos.value.single()
        assertEquals(uploadedId, saved.id)
        assertEquals("${baseUrl}photos/$uploadedId/file", saved.uri)
        assertEquals("${baseUrl}photos/$uploadedId/thumbnail", saved.thumbnailUri)
    }

    @Test
    fun `cancelar corrotina durante upload interrompe stream e nao adiciona fotografia`() = runBlocking {
        val totalBytes = 64 * 1024
        val halfSent = CompletableDeferred<Unit>()
        val closedDeferred = CompletableDeferred<Unit>()

        val slowStream = object : InputStream() {
            private var remaining = totalBytes

            override fun read(): Int {
                if (remaining <= 0) return -1
                remaining--
                return 1
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0) return -1
                val chunk = minOf(len, 4096, remaining)
                for (i in 0 until chunk) b[off + i] = 0x2A
                remaining -= chunk
                if (totalBytes - remaining >= 16 * 1024 && !halfSent.isCompleted) {
                    halfSent.complete(Unit)
                    Thread.sleep(200)
                } else {
                    Thread.sleep(30)
                }
                return chunk
            }

            override fun close() {
                closedDeferred.complete(Unit)
            }
        }

        val baseUrl = server.url("/api/v1/").toString()
        val api = ApiClient.create(baseUrl = baseUrl, client = ApiClient.createOkHttpClient(isDebug = false))
        val repo = CachedPhotoRepository(
            cache = LocalCollectionCache(File(tempDir, "cache_cancel.json")),
            api = api,
            streamOpener = PhotoStreamOpener {
                UploadPayload(
                    fileName = "lenta.jpg",
                    mimeType = "image/jpeg",
                    contentLength = totalBytes.toLong(),
                    openStream = { slowStream },
                )
            },
            baseUrl = baseUrl,
            ioDispatcher = Dispatchers.IO,
        )

        val job = async(Dispatchers.Default) {
            repo.add(listOf(PickedPhoto("content://media/picker/slow", 800, 600)))
        }

        halfSent.await()
        job.cancel()
        val result = runCatching { job.await() }
        assertTrue("Esperava CancellationException, obteve $result", result.exceptionOrNull() is CancellationException)
        kotlinx.coroutines.withTimeout(2_000L) { closedDeferred.await() }
        assertTrue(repo.photos.value.isEmpty())
    }

    @Test
    fun `sanitizeUploadFileName normaliza nomes e extensoes`() {
        assertEquals("foto_ferias.jpg", sanitizeUploadFileName("DCIM/foto ferias.jpg", "image/jpeg"))
        assertEquals("42.png", sanitizeUploadFileName("content://media/picker/42", "image/png"))
        assertEquals("photo.webp", sanitizeUploadFileName(null, "image/webp"))
    }
}
