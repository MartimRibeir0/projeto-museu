package pt.ipleiria.museuvirtual.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonTest {
    // Igual ao exemplo de PhotoOut em contracts/v1.md.
    private val photo = """
        {"id":"6b1d","title":"Praia","description":null,"memory":"Verão","takenAt":null,"location":null,
         "width":4000,"height":3000,"mimeType":"image/jpeg",
         "fileUrl":"/api/v1/photos/6b1d/file","thumbnailUrl":"/api/v1/photos/6b1d/thumbnail",
         "labels":[{"name":"Mar","score":0.91,"source":"ai","modelVersion":"m1","confirmed":false}],
         "exhibitionIds":["a2c4"],"version":2,"createdAt":"2026-11-27T10:00:00Z","updatedAt":"2026-11-27T10:00:00Z"}
    """.trimIndent()

    @Test
    fun fotografiaParaDominioComUrlsCompletos() {
        val p = photoDto(JSONObject(photo)).toDomain { "http://pc:8000$it" }
        assertEquals("http://pc:8000/api/v1/photos/6b1d/thumbnail", p.uri)
        assertEquals("http://pc:8000/api/v1/photos/6b1d/file", p.fileUri)
        assertEquals("", p.description)  // null -> vazio
        assertEquals(listOf("a2c4"), p.exhibitionIds)
        val l = p.labels.single()
        assertTrue(l.fromAi)
        assertFalse(l.confirmed)
        assertEquals(0.91f, l.score!!, 1e-6f)
    }

    @Test
    fun exposicaoOrdenadaPorPosicao() {
        val e = exhibitionDtos(
            """[{"id":"a2c4","name":"Férias","description":null,"photos":[{"photoId":"b","position":1},{"photoId":"a","position":0}],
                "createdAt":"2026-11-27T10:00:00Z","updatedAt":"2026-11-27T10:00:00Z"}]"""
        ).single().toDomain()
        assertEquals(listOf("a", "b"), e.photoIds)
    }

    @Test
    fun patchSoLevaOsCamposDados() {
        val j = PhotoUpdateDto(title = "Praia", labels = listOf(LabelDto("Mar"))).toJson()
        assertEquals("Praia", j.getString("title"))
        assertFalse(j.has("description"))
        assertEquals("human", j.getJSONArray("labels").getJSONObject(0).getString("source"))
        assertTrue(j.getJSONArray("labels").getJSONObject(0).isNull("score"))
        assertNull(PhotoUpdateDto().toJson().optJSONArray("labels"))
    }

    @Test
    fun enderecoDoServidor() {
        assertEquals("http://192.168.1.20:8000", ServerSettings.normalize(" 192.168.1.20:8000/ "))
        assertEquals("https://museu.pt", ServerSettings.normalize("https://museu.pt"))
    }
}
