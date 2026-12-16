package pt.ipleiria.museuvirtual

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pt.ipleiria.museuvirtual.data.CollectionSnapshot
import pt.ipleiria.museuvirtual.data.ExifGpsExtractor
import pt.ipleiria.museuvirtual.data.FakePhotoRepository
import pt.ipleiria.museuvirtual.data.LOCATION_NOT_IDENTIFIED_PLACEHOLDER
import pt.ipleiria.museuvirtual.data.LocalCollectionCache
import pt.ipleiria.museuvirtual.data.LocationFormatter
import pt.ipleiria.museuvirtual.data.PickedPhoto
import pt.ipleiria.museuvirtual.domain.CardRules
import pt.ipleiria.museuvirtual.domain.GpsCoordinates
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

class PhotoLocationResolverTest {

    // JPEG 1x1 mínimo válido sem metadados EXIF (equivalente a imagem recebida pelo WhatsApp).
    private val minimalJpegWithoutExif: ByteArray = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
        0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
        0x01, 0x01, 0x00, 0x48, 0x00, 0x48, 0x00, 0x00,
        0xFF.toByte(), 0xDB.toByte(), 0x00, 0x43, 0x00,
        0x03, 0x02, 0x02, 0x03, 0x02, 0x02, 0x03, 0x03,
        0x03, 0x03, 0x04, 0x03, 0x03, 0x04, 0x05, 0x08,
        0x05, 0x05, 0x04, 0x04, 0x05, 0x0A, 0x07, 0x07,
        0x06, 0x08, 0x0C, 0x0A, 0x0C, 0x0C, 0x0B, 0x0A,
        0x0B, 0x0B, 0x0D, 0x0E, 0x12, 0x10, 0x0D, 0x0E,
        0x11, 0x0E, 0x0B, 0x0B, 0x10, 0x16, 0x10, 0x11,
        0x13, 0x14, 0x15, 0x15, 0x15, 0x0C, 0x0F, 0x17,
        0x18, 0x16, 0x14, 0x18, 0x12, 0x14, 0x15, 0x14,
        0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 0x08, 0x00,
        0x01, 0x00, 0x01, 0x01, 0x01, 0x11, 0x00,
        0xFF.toByte(), 0xC4.toByte(), 0x00, 0x14, 0x00, 0x01,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x09,
        0xFF.toByte(), 0xC4.toByte(), 0x00, 0x14, 0x10, 0x01,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01,
        0x00, 0x00, 0x3F, 0x00, 0xD2.toByte(), 0xCF.toByte(), 0x20,
        0xFF.toByte(), 0xD9.toByte(),
    )

    /** Constrói um JPEG válido com segmento APP1 EXIF GPS (big-endian TIFF) para testar ExifInterface na JVM. */
    private fun jpegWithExifGps(latitude: Double, longitude: Double): ByteArray {
        fun toDms(value: Double): Triple<Int, Int, Int> {
            val absVal = abs(value)
            val deg = floor(absVal).toInt()
            val minFloat = (absVal - deg) * 60.0
            val min = floor(minFloat).toInt()
            val secScaled = ((minFloat - min) * 60.0 * 1000.0).roundToInt()
            return Triple(deg, min, secScaled)
        }

        val (latD, latM, latS) = toDms(latitude)
        val (lonD, lonM, lonS) = toDms(longitude)
        val latRef = if (latitude >= 0) 'N' else 'S'
        val lonRef = if (longitude >= 0) 'E' else 'W'

        // TIFF layout (offsets relativos ao início do cabeçalho TIFF "MM"):
        // 0..7: TIFF header (MM, 42, IFD0 offset = 8)
        // 8..25: IFD0 (1 entry: GPSInfoIFDPointer tag 0x8825 -> offset 26; next IFD = 0)
        // 26..79: GPS IFD (4 entries: LatRef, Lat, LonRef, Lon; next IFD = 0)
        // 80..103: Lat rationals (3 * 8 bytes)
        // 104..127: Lon rationals (3 * 8 bytes)
        val tiff = ByteBuffer.allocate(128).order(ByteOrder.BIG_ENDIAN).apply {
            put('M'.code.toByte()); put('M'.code.toByte())
            putShort(42)
            putInt(8)

            // IFD0 at 8
            putShort(1) // count
            putShort(0x8825.toShort()) // GPSInfoIFDPointer
            putShort(4) // LONG
            putInt(1) // count
            putInt(26) // offset to GPS IFD
            putInt(0) // next IFD

            // GPS IFD at 26
            putShort(4) // count
            // 1) GPSLatitudeRef (0x0001, ASCII, 2 bytes inline)
            putShort(0x0001); putShort(2); putInt(2)
            put(latRef.code.toByte()); put(0); put(0); put(0)
            // 2) GPSLatitude (0x0002, RATIONAL, 3 values at offset 80)
            putShort(0x0002); putShort(5); putInt(3); putInt(80)
            // 3) GPSLongitudeRef (0x0003, ASCII, 2 bytes inline)
            putShort(0x0003); putShort(2); putInt(2)
            put(lonRef.code.toByte()); put(0); put(0); put(0)
            // 4) GPSLongitude (0x0004, RATIONAL, 3 values at offset 104)
            putShort(0x0004); putShort(5); putInt(3); putInt(104)
            putInt(0) // next IFD

            // Lat rationals at 80
            putInt(latD); putInt(1)
            putInt(latM); putInt(1)
            putInt(latS); putInt(1000)

            // Lon rationals at 104
            putInt(lonD); putInt(1)
            putInt(lonM); putInt(1)
            putInt(lonS); putInt(1000)
        }.array()

        val exifHeader = byteArrayOf('E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0)
        val app1Length = 2 + exifHeader.size + tiff.size
        val out = ByteArrayOutputStream()
        // SOI
        out.write(0xFF); out.write(0xD8)
        // APP1 EXIF
        out.write(0xFF); out.write(0xE1)
        out.write((app1Length shr 8) and 0xFF); out.write(app1Length and 0xFF)
        out.write(exifHeader)
        out.write(tiff)
        // Resto do JPEG mínimo (sem os 2 bytes iniciais SOI)
        out.write(minimalJpegWithoutExif, 2, minimalJpegWithoutExif.size - 2)
        return out.toByteArray()
    }

    @Test
    fun extractFromStream_readsGpsCoordinatesFromJpegWithExif() {
        val jpegBytes = jpegWithExifGps(39.74362, -8.80705)
        val coords = ExifGpsExtractor.extractFromStream(ByteArrayInputStream(jpegBytes))
        assertNotNull(coords)
        assertEquals(39.74362, coords!!.latitude, 0.001)
        assertEquals(-8.80705, coords.longitude, 0.001)
    }

    @Test
    fun extractFromStream_returnsNullForWhatsAppPhotoWithoutGpsMetadata() {
        val coords = ExifGpsExtractor.extractFromStream(ByteArrayInputStream(minimalJpegWithoutExif))
        assertNull(coords)
    }

    @Test
    fun extractFromStream_returnsNullForZeroCoordinates() {
        val jpegBytes = jpegWithExifGps(0.0, 0.0)
        val coords = ExifGpsExtractor.extractFromStream(ByteArrayInputStream(jpegBytes))
        assertNull(coords)
    }

    @Test
    fun extractFromStream_returnsNullOnCorruptedBytes() {
        val coords = ExifGpsExtractor.extractFromStream(ByteArrayInputStream("not-an-image".toByteArray()))
        assertNull(coords)
    }

    @Test
    fun locationFormatter_formatsLocalityAndCountry() {
        assertEquals(
            "Leiria, Portugal",
            LocationFormatter.format("Leiria", "Leiria", "Leiria", "Portugal"),
        )
        assertEquals(
            "Nazaré, Portugal",
            LocationFormatter.format(null, "Nazaré", "Leiria", "Portugal"),
        )
        assertEquals(
            "Portugal",
            LocationFormatter.format(null, null, null, "Portugal"),
        )
        assertNull(LocationFormatter.format(null, " ", "", null))
        assertEquals("Localização não identificada", LOCATION_NOT_IDENTIFIED_PLACEHOLDER)
    }

    @Test
    fun cardRules_treatsLocationAsOptionalAndEnforcesMaxLength() {
        assertTrue(CardRules.validate(title = "Pôr do sol", labels = emptyList(), location = "").isEmpty())
        assertTrue(CardRules.validate(title = "Pôr do sol", labels = emptyList(), location = "Leiria, Portugal").isEmpty())
        val tooLong = "a".repeat(CardRules.LOCATION_MAX + 1)
        val errors = CardRules.validate(title = "Pôr do sol", labels = emptyList(), location = tooLong)
        assertTrue(errors.containsKey("location"))
    }

    @Test
    fun gpsCoordinates_validationRejectsOutOfBoundsAndZeroOrigin() {
        assertTrue(GpsCoordinates(39.74, -8.80).isValid())
        assertFalse(GpsCoordinates(0.0, 0.0).isValid())
        assertFalse(GpsCoordinates(95.0, 0.0).isValid())
        assertFalse(GpsCoordinates(Double.NaN, -8.8).isValid())
    }

    @Test
    fun repositoryAndCache_persistAndClearManualLocation() = runBlocking {
        val repo = FakePhotoRepository()
        val ids = repo.add(listOf(PickedPhoto("content://photo/1", 1000, 800, GpsCoordinates(39.74, -8.80))))
        val id = ids.single()

        repo.saveCard(
            id = id,
            title = "Castelo",
            description = "Vista",
            memory = "",
            labels = emptyList(),
            exhibitionIds = emptyList(),
            location = "Leiria, Portugal",
        )
        assertEquals("Leiria, Portugal", repo.photos.value.single().location)

        val tmpCacheFile = File.createTempFile("collection-cache-", ".json")
        try {
            val cache = LocalCollectionCache(tmpCacheFile)
            cache.write(CollectionSnapshot(photos = repo.photos.value, exhibitions = repo.exhibitions.value, syncedAtMillis = 123L))
            val restored = cache.read()
            assertEquals("Leiria, Portugal", restored?.photos?.single()?.location)
        } finally {
            tmpCacheFile.delete()
        }

        // Remoção manual da localização
        repo.saveCard(
            id = id,
            title = "Castelo",
            description = "Vista",
            memory = "",
            labels = emptyList(),
            exhibitionIds = emptyList(),
            location = "",
        )
        assertEquals("", repo.photos.value.single().location)
    }
}
