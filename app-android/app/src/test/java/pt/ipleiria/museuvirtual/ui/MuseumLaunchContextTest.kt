package pt.ipleiria.museuvirtual.ui

import com.google.gson.JsonParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MuseumLaunchContextTest {
    @Test
    fun `toContractJson e buildExtrasMap cumprem contrato v1 sem imagens em memoria`() {
        val ex1 = "a2c40000-0000-4000-8000-000000000001"
        val ex2 = "a2c40000-0000-4000-8000-000000000002"
        val secretToken = "mvp-secret-token-999"

        val ctx = MuseumLaunchContext(
            exhibitionId = ex1,
            exhibitionIds = listOf(ex1, ex2, ex1),
            apiBaseUrl = MuseumLaunchContext.normalizeApiBaseUrl("http://10.0.2.2:8000/api/v1/"),
            userId = MuseumLaunchContext.DEFAULT_DEMO_USER_ID,
            sessionToken = secretToken,
            vr = true,
            remoteToken = "pad1234567",
        )

        val json = JsonParser.parseString(ctx.toContractJson()).asJsonObject
        assertEquals(ex1, json.get("exhibitionId").asString)
        assertEquals("http://10.0.2.2:8000/api/v1", json.get("apiBaseUrl").asString)
        assertEquals(MuseumLaunchContext.DEFAULT_DEMO_USER_ID, json.get("userId").asString)
        assertEquals(secretToken, json.get("sessionToken").asString)
        assertEquals(2, json.getAsJsonArray("exhibitionIds").size())

        val extras = MuseumLaunchContext.buildExtrasMap(ctx)
        assertEquals(ex1, extras[MuseumLaunchContext.EXTRA_EXHIBITION_ID])
        assertArrayEquals(arrayOf(ex1, ex2), extras[MuseumLaunchContext.EXTRA_EXHIBITION_IDS] as Array<*>)
        assertEquals(MuseumLaunchContext.DEFAULT_DEMO_USER_ID, extras[MuseumLaunchContext.EXTRA_USER_ID])
        assertEquals("http://10.0.2.2:8000/api/v1", extras[MuseumLaunchContext.EXTRA_API_BASE_URL])
        assertEquals(secretToken, extras[MuseumLaunchContext.EXTRA_SESSION_TOKEN])
        assertEquals(true, extras[MuseumLaunchContext.EXTRA_VR])
        assertEquals("pad1234567", extras[MuseumLaunchContext.EXTRA_REMOTE_TOKEN])

        // Garante que nenhum ByteArray / Bitmap é passado no mapa de extras (só Strings, Boolean e Array<String>)
        extras.values.forEach { value ->
            assertFalse("Não pode transmitir ByteArray em memória no Intent", value is ByteArray)
            assertTrue(value is String || value is Boolean || value is Array<*>)
        }
    }

    @Test
    fun `toString e toRedactedLogSummary nunca expoem sessionToken nem remoteToken`() {
        val secretSession = "tok-super-secreto-xyz"
        val secretPad = "pad-secreto-abc"
        val ctx = MuseumLaunchContext(
            exhibitionId = "ex-1",
            apiBaseUrl = "http://10.0.2.2:8000/api/v1",
            userId = "user-1",
            sessionToken = secretSession,
            remoteToken = secretPad,
        )

        assertFalse(secretSession in ctx.toString())
        assertFalse(secretPad in ctx.toString())
        assertFalse(secretSession in ctx.toRedactedLogSummary())
        assertTrue("<redacted>" in ctx.toRedactedLogSummary())
    }

    @Test
    fun `valida campos obrigatorios do contexto`() {
        assertTrue(runCatching { MuseumLaunchContext(exhibitionId = "  ", sessionToken = "tok") }.isFailure)
        assertTrue(runCatching { MuseumLaunchContext(exhibitionId = "ex-1", sessionToken = "") }.isFailure)
    }
}
