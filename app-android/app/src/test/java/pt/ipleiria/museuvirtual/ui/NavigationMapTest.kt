package pt.ipleiria.museuvirtual.ui

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pt.ipleiria.museuvirtual.data.DeviceDto
import pt.ipleiria.museuvirtual.data.FakePhotoRepository
import pt.ipleiria.museuvirtual.data.PickedPhoto
import pt.ipleiria.museuvirtual.data.toDomain

class NavigationMapTest {
    @Test
    fun mapaIncluiOsOitoEcrasECincoSeparadores() {
        assertEquals(
            setOf("inicio", "colecao", "nova", "ficha/{id}", "exposicoes", "museu", "controlo", "definicoes"),
            AppRoutes.allPatterns,
        )
        assertEquals(
            listOf("inicio", "colecao", "exposicoes", "museu", "controlo"),
            Tab.entries.map { it.route },
        )
        assertEquals("ficha/abc-123", AppRoutes.card("abc-123"))
        assertFalse(AppRoutes.NEW_PHOTO in AppRoutes.bottomTabs)
        assertFalse(AppRoutes.SETTINGS in AppRoutes.bottomTabs)
    }

    @Test
    fun dadosFicticiosSuportamControloEDefinicoes() = runBlocking {
        val repo = FakePhotoRepository()
        assertEquals(3, repo.devices.value.size)

        // Atuador online muda de estado; atuador offline mantém-se inalterado.
        repo.setDevicePower("dev-light-1", false)
        assertEquals(false, repo.devices.value.first { it.id == "dev-light-1" }.isOn)

        repo.setDevicePower("dev-fan-1", true)
        assertEquals(false, repo.devices.value.first { it.id == "dev-fan-1" }.isOn)

        // Limpar dados locais repõe coleção vazia e exposições predefinidas.
        repo.add(listOf(PickedPhoto("content://teste/1", 800, 600)))
        repo.createExhibition("Temporária")
        assertEquals(1, repo.photos.value.size)
        assertEquals(3, repo.exhibitions.value.size)

        repo.clearLocalData()
        assertTrue(repo.photos.value.isEmpty())
        assertEquals(listOf("Férias", "Família"), repo.exhibitions.value.map { it.name })
    }

    @Test
    fun mapeamentoDeviceDtoExtraiTemperaturaEEstado() {
        val sensor = DeviceDto(
            id = "s1",
            kind = "sensor",
            name = "Sensor",
            online = true,
            lastSeen = "2026-12-02T15:00:00Z",
            observedState = mapOf("temperature" to 22.4),
        ).toDomain()
        assertEquals(22.4, sensor.temperatureC!!, 0.001)

        val light = DeviceDto(
            id = "l1",
            kind = "light",
            name = "Luz",
            online = true,
            lastSeen = null,
            observedState = mapOf("on" to true),
        ).toDomain()
        assertEquals(true, light.isOn)
    }

    @Test
    fun corBrancoEBrilhoDaLuz() = runBlocking {
        // Números chegam do Gson como Double.
        val luz = DeviceDto("l1", "light", "Luz", true, null, mapOf("on" to true, "brightness" to 40.0, "color" to "#3366CC")).toDomain()
        assertEquals(40, luz.brightness)
        assertEquals("#3366CC", luz.color)

        assertEquals("#FF0000", paletteHex(0f, 1f))
        assertEquals("#00FF00", paletteHex(1 / 3f, 1f))
        assertEquals("#FFFFFF", paletteHex(0.5f, 0f))
        assertEquals("#FF0000", paletteHex(5f, 5f)) // fora da paleta não rebenta

        val repo = FakePhotoRepository()
        repo.setDeviceState("dev-light-1", mapOf("on" to true, "color" to "#FF8000"))
        val pintada = repo.devices.value.first { it.id == "dev-light-1" }
        assertEquals("#FF8000", pintada.color)
        assertEquals(null, pintada.colorTemperature)
    }
}
