package pt.ipleiria.museuvirtual.ui

import android.content.Context
import android.content.Intent
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pt.ipleiria.museuvirtual.data.ExifGpsExtractor
import pt.ipleiria.museuvirtual.data.PickedPhoto
import pt.ipleiria.museuvirtual.domain.GpsCoordinates
import pt.ipleiria.museuvirtual.domain.PhotoRules

/**
 * Tamanhos normalizados de miniaturas e pré-visualizações (T090):
 * - `THUMB_MAX_PX = 400` coincide com a miniatura JPEG gerada pelo backend (`storage.py`), reutilizando a cache Coil.
 * - `PREVIEW_MAX_PX = 1200` limita a memória ao abrir a ficha sem carregar originais de alta resolução.
 * - Dimensões visuais em `Dp` garantem legibilidade e alvos de toque acessíveis (>= 48.dp).
 */
object ThumbnailSizes {
    const val THUMB_MAX_PX = 400
    const val PREVIEW_MAX_PX = 1200
    val MIN_TOUCH_TARGET_DP: Dp = 48.dp
    val LIST_THUMB_DP: Dp = 52.dp
    val STRIP_THUMB_DP: Dp = 56.dp
    val PICKER_GRID_MIN_DP: Dp = 112.dp
    val COLLECTION_GRID_MIN_DP: Dp = 156.dp
    val CARD_PREVIEW_HEIGHT_DP: Dp = 220.dp
}

const val THUMB_MAX_PX = ThumbnailSizes.THUMB_MAX_PX
const val PREVIEW_MAX_PX = ThumbnailSizes.PREVIEW_MAX_PX

/** Fator de amostragem (potência de 2) para o lado maior ficar <= maxPx sem carregar o original em memória. */
fun sampleSize(width: Int, height: Int, maxPx: Int): Int {
    if (width <= 0 || height <= 0 || maxPx <= 0) return 1
    var s = 1
    while (maxOf(width, height) / (s * 2) >= maxPx) s *= 2
    return s
}

/**
 * Imagem de um Uri reduzida (ImageDecoder aplica a rotação EXIF). Devolve também o tamanho original.
 * null se não abrir (ficheiro estragado ou permissão perdida).
 *
 * Usa setTargetSize em vez de setTargetSampleSize (que só faz potências de 2 e pode devolver
 * até 2× o maxPx pedido — ex: 2000px para maxPx=1200 numa imagem de 4000px).
 */
fun decodeUri(context: Context, uri: Uri, maxPx: Int): Triple<ImageBitmap, Int, Int>? = try {
    var w = 0
    var h = 0
    val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        w = info.size.width
        h = info.size.height
        val longer = maxOf(w, h)
        if (longer > maxPx) {
            val scale = maxPx.toFloat() / longer
            decoder.setTargetSize(
                (w * scale).toInt().coerceAtLeast(1),
                (h * scale).toInt().coerceAtLeast(1),
            )
        }
    }
    Triple(bmp.asImageBitmap(), w, h)
} catch (e: Exception) {
    null
}

/**
 * Miniatura ou imagem (`content://`, `file://` ou `http(s)://`) com cache em memória e disco via Coil,
 * descrição acessível e fallback opcional para a miniatura em cache quando offline (T047/T069/T090).
 */
@Composable
fun UriImage(
    uri: String,
    modifier: Modifier = Modifier,
    maxPx: Int = THUMB_MAX_PX,
    contentScale: ContentScale = ContentScale.Crop,
    contentDescription: String? = null,
    fallbackUri: String? = null,
) {
    val context = LocalContext.current
    val request = remember(context, uri, maxPx) {
        ImageRequest.Builder(context)
            .data(uri)
            .size(maxPx, maxPx)
            .crossfade(true)
            .build()
    }
    val fallbackRequest = remember(context, fallbackUri) {
        fallbackUri?.takeIf { it.isNotBlank() && it != uri }?.let { alt ->
            ImageRequest.Builder(context)
                .data(alt)
                .size(THUMB_MAX_PX, THUMB_MAX_PX)
                .crossfade(true)
                .build()
        }
    }
    val unavailableLabel = if (uri.startsWith("http://") || uri.startsWith("https://")) {
        "Imagem indisponível sem ligação"
    } else {
        "Imagem indisponível"
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
        SubcomposeAsyncImage(
            model = request,
            contentDescription = contentDescription,
            imageLoader = AppGraph.imageLoader(context),
            modifier = Modifier.fillMaxSize(),
            contentScale = contentScale,
            loading = {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(strokeWidth = 2.dp)
                }
            },
            error = {
                if (fallbackRequest != null) {
                    SubcomposeAsyncImage(
                        model = fallbackRequest,
                        contentDescription = contentDescription,
                        imageLoader = AppGraph.imageLoader(context),
                        modifier = Modifier.fillMaxSize(),
                        contentScale = contentScale,
                        error = {
                            UnavailableImageBox(unavailableLabel)
                        },
                    )
                } else {
                    UnavailableImageBox(unavailableLabel)
                }
            },
        )
    }
}

@Composable
private fun UnavailableImageBox(label: String) {
    Box(Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.Center) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** Uma fotografia escolhida: aceite (com tamanho e eventuais coordenadas GPS EXIF) ou rejeitada (com o motivo). */
private class Picked(
    val uri: Uri,
    val thumb: ImageBitmap?,
    val width: Int,
    val height: Int,
    val problem: String?,
    val gpsCoordinates: GpsCoordinates? = null,
)

private fun inspect(context: Context, uri: Uri): Picked {
    val cr = context.contentResolver
    val size = cr.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
        if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L
    } ?: -1L
    PhotoRules.reject(cr.getType(uri), size)?.let { return Picked(uri, null, 0, 0, it) }
    // Extrai coordenadas GPS dos metadados EXIF originais antes de qualquer descodificação/compressão.
    val gps = ExifGpsExtractor.extractFromUri(context, uri)
    val img = decodeUri(context, uri, THUMB_MAX_PX) ?: return Picked(uri, null, 0, 0, "não foi possível abrir")
    // O Photo Picker só dá leitura temporária: pedir permissão persistente para a miniatura continuar até ao upload.
    try { cr.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: SecurityException) {}
    return Picked(uri, img.first, img.second, img.third, null, gps)
}

/** Nova fotografia (T043/T065): escolher várias de uma vez, validar formato/tamanho, pré-visualizar e enviar por multipart com progresso e cancelamento. */
@Composable
fun NewPhotoScreen(vm: PhotosViewModel, onCreated: (List<String>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var picked by remember { mutableStateOf<List<Picked>>(emptyList()) }
    var inspecting by remember { mutableStateOf(false) }
    val uploadState by vm.uploadState.collectAsStateWithLifecycle()
    val uploading = uploadState is UploadUiState.Uploading
    val busy = inspecting || uploading

    DisposableEffect(vm) {
        onDispose {
            // Se o utilizador sair do ecrã a meio de um envio, cancela o stream em curso.
            vm.cancelUpload()
        }
    }

    val picker = rememberLauncherForActivityResult(PickMultipleVisualMedia(PhotoRules.MAX_PICK)) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        vm.clearUploadError()
        inspecting = true
        scope.launch {
            picked = withContext(Dispatchers.IO) { uris.map { inspect(context, it) } }
            inspecting = false
        }
    }
    val ok = picked.filter { it.problem == null }
    val bad = picked.filter { it.problem != null }

    LazyVerticalGrid(
        GridCells.Adaptive(ThumbnailSizes.PICKER_GRID_MIN_DP),
        Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Nova fotografia",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    "Escolhe até ${PhotoRules.MAX_PICK} fotografias (JPEG, PNG, WebP ou HEIC, até 20 MB). " +
                        "A seguir preenches a ficha de cada uma.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (picked.isEmpty()) "Escolher fotografias" else "Escolher outras")
                }
                when {
                    inspecting -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    picked.isEmpty() -> EmptyState("Nenhuma fotografia escolhida", "Sem permissões de galeria: o Android só dá acesso às que escolheres.")
                    else -> Text("${ok.size} prontas" + if (bad.isEmpty()) "" else " · ${bad.size} recusadas", style = MaterialTheme.typography.titleSmall)
                }
                bad.forEach {
                    Text("• ${it.uri.lastPathSegment}: ${it.problem}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (uploadState is UploadUiState.Error) {
                    Text(
                        (uploadState as UploadUiState.Error).message,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }
        items(ok, key = { it.uri.toString() }) { p ->
            val desc = "Fotografia selecionada (${p.width} por ${p.height} píxeis)"
            Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                p.thumb?.let { Image(it, contentDescription = desc, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
        }
        if (ok.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val activeUpload = uploadState as? UploadUiState.Uploading
                if (activeUpload != null) {
                    val prog = activeUpload.progress
                    val pct = (prog.overallFraction * 100f).toInt()
                    Text(
                        if (prog.totalFiles > 1) {
                            "A enviar fotografia ${prog.currentFileIndex} de ${prog.totalFiles} ($pct%)"
                        } else if (prog.fileFraction != null) {
                            "A enviar fotografia ($pct%)"
                        } else {
                            "A enviar fotografia…"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (prog.fileFraction != null || prog.totalFiles > 1) {
                        LinearProgressIndicator(
                            progress = { prog.overallFraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    OutlinedButton(
                        onClick = { vm.cancelUpload() },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Cancelar envio")
                    }
                } else {
                    Button(
                        onClick = {
                            vm.add(ok.map { PickedPhoto(it.uri.toString(), it.width, it.height, it.gpsCoordinates) }) { ids ->
                                picked = emptyList()
                                onCreated(ids)
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (uploadState is UploadUiState.Error) {
                                "Tentar novamente"
                            } else if (ok.size == 1) {
                                "Enviar e criar ficha"
                            } else {
                                "Enviar e criar ${ok.size} fichas"
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Ecrã vazio comum: título e explicação, centrados. */
@Composable
fun EmptyState(title: String, text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(
        modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        action?.invoke()
    }
}
