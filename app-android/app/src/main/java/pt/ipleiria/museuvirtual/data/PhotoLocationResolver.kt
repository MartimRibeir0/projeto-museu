package pt.ipleiria.museuvirtual.data

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import pt.ipleiria.museuvirtual.domain.CardRules
import pt.ipleiria.museuvirtual.domain.GpsCoordinates
import java.io.InputStream
import java.util.Locale
import kotlin.coroutines.resume

const val LOCATION_NOT_IDENTIFIED_PLACEHOLDER = "Localização não identificada"

/**
 * Extrai coordenadas GPS dos metadados EXIF originais de uma imagem, antes de qualquer compressão.
 * Trata ausência de metadados (ex.: fotografias recebidas pelo WhatsApp), erros de leitura e permissões.
 */
object ExifGpsExtractor {
    fun extractFromStream(inputStream: InputStream): GpsCoordinates? = try {
        val exif = ExifInterface(inputStream)
        val latLong = exif.latLong ?: return null
        if (latLong.size < 2) return null
        val coords = GpsCoordinates(latitude = latLong[0], longitude = latLong[1])
        coords.takeIf { it.isValid() }
    } catch (_: Exception) {
        null
    }

    fun extractFromUri(context: Context, uri: Uri): GpsCoordinates? {
        val cr = context.contentResolver
        val candidateUris = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching { MediaStore.setRequireOriginal(uri) }
                    .getOrNull()
                    ?.takeIf { it != uri }
                    ?.let { add(it) }
            }
            add(uri)
        }
        for (candidate in candidateUris) {
            val extracted = try {
                cr.openInputStream(candidate)?.use { stream -> extractFromStream(stream) }
            } catch (_: SecurityException) {
                null
            } catch (_: Exception) {
                null
            }
            if (extracted != null) return extracted
        }
        return null
    }
}

/**
 * Formata o resultado do Android Geocoder preferencialmente como "Localidade, País".
 */
object LocationFormatter {
    fun format(
        locality: String?,
        subAdminArea: String?,
        adminArea: String?,
        countryName: String?,
    ): String? {
        val place = listOf(locality, subAdminArea, adminArea)
            .mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }
            .firstOrNull()
        val country = countryName?.trim()?.takeIf(String::isNotEmpty)

        val formatted = when {
            place != null && country != null && !place.equals(country, ignoreCase = true) -> "$place, $country"
            place != null -> place
            country != null -> country
            else -> null
        }
        return formatted?.take(CardRules.LOCATION_MAX)
    }

    fun formatAddress(address: Address?): String? {
        if (address == null) return null
        return format(
            locality = address.locality,
            subAdminArea = address.subAdminArea,
            adminArea = address.adminArea,
            countryName = address.countryName,
        )
    }
}

/** Abstração simples para geocoding reverso assíncrono, permitindo testes unitários determinísticos. */
fun interface ReverseGeocoder {
    suspend fun reverseGeocode(coordinates: GpsCoordinates): String?
}

/**
 * Geocoding reverso nativo via Android Geocoder (sem APIs pagas, sem chaves e sem localização do dispositivo).
 * Compatível com API 28..32 (`getFromLocation` síncrono em IO) e API 33+ (`GeocodeListener` assíncrono).
 */
class AndroidReverseGeocoder(
    private val context: Context,
    private val locale: Locale = Locale.getDefault(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val timeoutMillis: Long = 5_000L,
) : ReverseGeocoder {
    override suspend fun reverseGeocode(coordinates: GpsCoordinates): String? {
        if (!coordinates.isValid()) return null
        if (!Geocoder.isPresent()) return null

        return withTimeoutOrNull(timeoutMillis) {
            val geocoder = Geocoder(context.applicationContext, locale)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                reverseGeocodeApi33(geocoder, coordinates)
            } else {
                withContext(ioDispatcher) {
                    reverseGeocodeLegacy(geocoder, coordinates)
                }
            }
        }
    }

    private suspend fun reverseGeocodeApi33(
        geocoder: Geocoder,
        coordinates: GpsCoordinates,
    ): String? = suspendCancellableCoroutine { cont ->
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                geocoder.getFromLocation(
                    coordinates.latitude,
                    coordinates.longitude,
                    1,
                    object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) {
                            if (cont.isActive) {
                                cont.resume(LocationFormatter.formatAddress(addresses.firstOrNull()))
                            }
                        }

                        override fun onError(errorMessage: String?) {
                            if (cont.isActive) cont.resume(null)
                        }
                    },
                )
            } else if (cont.isActive) {
                cont.resume(null)
            }
        } catch (_: Exception) {
            if (cont.isActive) cont.resume(null)
        }
    }

    @Suppress("DEPRECATION")
    private fun reverseGeocodeLegacy(geocoder: Geocoder, coordinates: GpsCoordinates): String? = try {
        val addresses = geocoder.getFromLocation(coordinates.latitude, coordinates.longitude, 1)
        LocationFormatter.formatAddress(addresses?.firstOrNull())
    } catch (_: Exception) {
        null
    }
}
