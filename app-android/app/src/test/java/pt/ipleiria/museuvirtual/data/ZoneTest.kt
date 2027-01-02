package pt.ipleiria.museuvirtual.data

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import pt.ipleiria.museuvirtual.domain.CommandStatus
import pt.ipleiria.museuvirtual.ui.formatTimestamp
import java.io.File
import java.io.IOException
import java.time.ZoneOffset

/** Zona física (T113/T114) contra um servidor falso. */
class ZoneTest {
    private lateinit var server: MockWebServer
    private val cacheFile = File.createTempFile("museu_zone", ".json").also { it.delete() }
    private val baseUrl get() = server.url("/api/v1/").toString()

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
        cacheFile.delete()
    }

    private fun repo() = CachedPhotoRepository(
        cache = LocalCollectionCache(cacheFile),
        api = ApiClient.create(baseUrl, ApiClient.createOkHttpClient(isDebug = false)),
        baseUrl = baseUrl,
        pollIntervalMillis = 1L,
    )

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setBody(body)

    /** Luz desligada; o comando segue [statuses] a cada consulta. */
    private fun serve(vararg statuses: String, postCode: Int = 202) {
        val next = statuses.iterator()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path!!.removePrefix("/api/v1/")) {
                "devices" -> json(
                    """[{"id":"s","kind":"sensor","name":"Temp","online":true,"lastSeen":null,"observedState":{"readingIntervalSeconds":5}},
                        {"id":"l","kind":"light","name":"Luz","online":true,"lastSeen":null,"observedState":{"on":false}}]""",
                )
                "devices/s/readings/latest" -> json("""{"value":21.4,"unit":"C","measuredAt":"2026-12-23T18:00:00Z"}""")
                "devices/l/commands" -> json("""{"id":"c","status":"sent","observedState":null}""", postCode)
                "commands/c" -> next.next().let { json("""{"id":"c","status":"$it","observedState":{"on":${it == "confirmed"}}}""") }
                else -> json("{}", 404)
            }
        }
    }

    @Test
    fun `luz so muda depois de o dispositivo confirmar`() = runBlocking {
        serve("sent", "confirmed")
        val repo = repo()
        assertTrue(repo.devices.value.isEmpty()) // nada inventado antes de o servidor responder
        repo.refreshZone()
        val sensor = repo.devices.value.first { it.id == "s" }
        assertEquals(21.4, sensor.temperatureC!!, 0.001)
        assertEquals("2026-12-23T18:00:00Z", sensor.readingAt)

        assertEquals(CommandStatus.CONFIRMED, repo.setDevicePower("l", true))
        assertEquals(true, repo.devices.value.first { it.id == "l" }.isOn)
        val post = generateSequence { server.takeRequest() }.first { it.method == "POST" }
        val body = post.body.readUtf8()
        assertTrue(body, """"desiredState":{"on":true}""" in body && "commandId" in body)
    }

    @Test
    fun `comando falhado expirado ou proibido nao muda o estado`() = runBlocking {
        for (status in listOf("failed" to CommandStatus.FAILED, "timeout" to CommandStatus.TIMEOUT)) {
            serve(status.first)
            val repo = repo()
            repo.refreshZone()
            assertEquals(status.second, repo.setDevicePower("l", true))
            assertEquals(false, repo.devices.value.first { it.id == "l" }.isOn)
        }
        serve(postCode = 403)
        val error = runCatching { repo().setDevicePower("l", true) }.exceptionOrNull()
        assertTrue(error is IOException && "permissão" in error.message!!)
    }

    @Test
    fun `datas mostram-se na hora local`() {
        assertEquals("23/12 18:05:00", formatTimestamp("2026-12-23T18:05:00Z", ZoneOffset.UTC))
        assertEquals("ontem", formatTimestamp("ontem", ZoneOffset.UTC))
    }
}
