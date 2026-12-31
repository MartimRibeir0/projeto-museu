package pt.ipleiria.museuvirtual.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pt.ipleiria.museuvirtual.BuildConfig
import pt.ipleiria.museuvirtual.domain.Exhibition
import pt.ipleiria.museuvirtual.domain.Photo

/**
 * Abre a Activity do Unity (`UnityPlayerGameActivity`) passando apenas contexto de sessão e IDs de exposição (`contracts/v1.md` §5, T070):
 * - Envia `exhibitionId`, `exhibitionIds`, `userId`, `sessionToken` e `apiBaseUrl` (mais JSON `museumContext`).
 * - NUNCA transmite fotografias/bitmaps em memória no `Intent`; o Unity resolve exposições e texturas pela API.
 */
fun openMuseumWithExhibition(
    context: Context,
    exhibitionId: String,
    exhibitionIds: List<String> = listOf(exhibitionId),
    vr: Boolean = false,
    legacyCollections: List<String> = emptyList(),
) {
    val session = AppGraph.session.current.value ?: return  // sem sessão a app está no login
    val launchContext = MuseumLaunchContext(
        exhibitionId = exhibitionId,
        exhibitionIds = exhibitionIds.ifEmpty { listOf(exhibitionId) },
        apiBaseUrl = MuseumLaunchContext.normalizeApiBaseUrl(BuildConfig.API_BASE_URL),
        userId = session.userId,
        sessionToken = session.token,
        vr = vr,
        remoteToken = RemoteLink.token(context),
        legacyCollections = legacyCollections,
    )
    context.startActivity(MuseumLaunchContext.buildUnityIntent(context.packageName, launchContext))
}

/** Mantido por compatibilidade com chamadas legadas por coleções de assets. */
fun openMuseum3D(context: Context, collections: List<String>, vr: Boolean = false) {
    val primary = collections.firstOrNull() ?: return
    openMuseumWithExhibition(
        context = context,
        exhibitionId = primary,
        exhibitionIds = collections,
        vr = vr,
        legacyCollections = collections,
    )
}

internal const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"  // Android 17 (API 37)

/** Envia só o link (WhatsApp, etc.), para abrir direto no outro telemóvel. */
fun shareRemoteLink(context: Context, url: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
    context.startActivity(Intent.createChooser(send, "Enviar link do comando"))
}

@Composable
fun ExhibitionsScreen(vm: PhotosViewModel? = null) {
    val context = LocalContext.current
    LaunchedEffect(vm) { vm?.refresh() }

    val exhibitions = if (vm != null) {
        val list by vm.exhibitions.collectAsStateWithLifecycle()
        list
    } else {
        emptyList()
    }
    val photos = if (vm != null) {
        val list by vm.photos.collectAsStateWithLifecycle()
        list
    } else {
        emptyList()
    }
    val preselectedExhibitionId = if (vm != null) {
        val sel by vm.selectedMuseumExhibitionId.collectAsStateWithLifecycle()
        sel
    } else {
        null
    }

    // Android 17+: pedir "rede local" antes de abrir o museu/partilhar, senão o comando nunca liga.
    // O museu abre na mesma se a pessoa recusar (só o telemóvel-comando deixa de funcionar).
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val askLocalNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        pending?.invoke()
        pending = null
    }
    fun withLocalNetwork(action: () -> Unit) {
        if (Build.VERSION.SDK_INT < 37 ||
            ContextCompat.checkSelfPermission(context, LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
        ) action() else {
            pending = action
            askLocalNetwork.launch(LOCAL_NETWORK)
        }
    }

    var link by remember { mutableStateOf(RemoteLink.url(context)) }
    var hotspot by remember { mutableStateOf(RemoteLink.isHotspotHost()) }

    val assetCollections = remember { loadCollections(context.assets) }
    var chosenExhibitions by rememberSaveable { mutableStateOf(ArrayList<String>()) }
    var chosenAssets by rememberSaveable { mutableStateOf(ArrayList<String>()) }

    // Pré-seleciona a exposição vinda do separador Exposições (ou a 1.ª disponível).
    LaunchedEffect(preselectedExhibitionId, exhibitions) {
        if (preselectedExhibitionId != null && exhibitions.any { it.id == preselectedExhibitionId }) {
            if (preselectedExhibitionId !in chosenExhibitions) {
                chosenExhibitions = arrayListOf(preselectedExhibitionId)
            }
        } else if (chosenExhibitions.isEmpty() && exhibitions.isNotEmpty()) {
            chosenExhibitions = arrayListOf(exhibitions.first().id)
        }
    }

    val selectedExhibitionIds = exhibitions.map { it.id }.filter { it in chosenExhibitions }
    val selectedAssetIds = assetCollections.map { it.id }.filter { it in chosenAssets }
    val photoById = remember(photos) { photos.associateBy { it.id } }

    val totalSelectedPhotos = selectedExhibitionIds.sumOf { exId ->
        exhibitions.firstOrNull { it.id == exId }?.photoIds?.size ?: 0
    } + assetCollections.filter { it.id in selectedAssetIds }.sumOf { it.photos.size }

    val primaryExhibitionId = selectedExhibitionIds.firstOrNull() ?: selectedAssetIds.firstOrNull()
    val allTargetIds = (selectedExhibitionIds + selectedAssetIds).distinct()
    val canOpen = BuildConfig.HAS_UNITY && primaryExhibitionId != null

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Museu 3D", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            Text(
                if (BuildConfig.HAS_UNITY) {
                    "Escolhe a exposição e toca em Entrar no Museu. A app envia apenas os IDs e o contexto de sessão ao Unity."
                } else {
                    "Esta build não inclui o museu 3D (exportar do Unity: museum-unity/README.md)."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // ---- Exposições da API / utilizador (T070) ----
        if (exhibitions.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("As tuas exposições", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                val allExSelected = selectedExhibitionIds.size == exhibitions.size
                TextButton(
                    onClick = {
                        chosenExhibitions = if (allExSelected) ArrayList() else ArrayList(exhibitions.map { it.id })
                    },
                ) {
                    Text(if (allExSelected) "Limpar" else "Selecionar todas")
                }
            }
            exhibitions.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    pair.forEach { ex ->
                        val coverPhoto = ex.photoIds.firstNotNullOfOrNull { photoById[it] }
                        ExhibitionLaunchCard(
                            exhibition = ex,
                            coverThumbnailUri = coverPhoto?.thumbnailUri,
                            checked = ex.id in chosenExhibitions,
                            modifier = Modifier.weight(1f),
                        ) { on ->
                            chosenExhibitions = ArrayList(if (on) chosenExhibitions + ex.id else chosenExhibitions - ex.id)
                            vm?.selectMuseumExhibition(chosenExhibitions.firstOrNull())
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }

        // ---- Coleções de demonstração incluídas nos assets ----
        if (assetCollections.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Coleções de demonstração", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                val allAssets = selectedAssetIds.size == assetCollections.size
                TextButton(
                    onClick = {
                        chosenAssets = if (allAssets) ArrayList() else ArrayList(assetCollections.map { it.id })
                    },
                ) {
                    Text(if (allAssets) "Limpar" else "Selecionar todas")
                }
            }
            assetCollections.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    pair.forEach { c ->
                        CollectionCard(c, checked = c.id in chosenAssets, Modifier.weight(1f)) { on ->
                            chosenAssets = ArrayList(if (on) chosenAssets + c.id else chosenAssets - c.id)
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }

        // ---- Entrar no Museu com contexto (T070) ----
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val primaryName = exhibitions.firstOrNull { it.id == primaryExhibitionId }?.name
                    ?: assetCollections.firstOrNull { it.id == primaryExhibitionId }?.title
                Text(
                    if (primaryExhibitionId == null) {
                        "Seleciona pelo menos uma exposição para entrar no museu."
                    } else {
                        "Exposição inicial: ${primaryName ?: primaryExhibitionId} · ${allTargetIds.size} ${if (allTargetIds.size == 1) "exposição" else "exposições"} ($totalSelectedPhotos fotografias por ID)"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Button(
                    onClick = {
                        val targetPrimary = primaryExhibitionId ?: return@Button
                        withLocalNetwork {
                            openMuseumWithExhibition(
                                context = context,
                                exhibitionId = targetPrimary,
                                exhibitionIds = allTargetIds,
                                vr = false,
                                legacyCollections = selectedAssetIds,
                            )
                        }
                    },
                    enabled = canOpen,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Entrar no Museu")
                }
                OutlinedButton(
                    onClick = {
                        val targetPrimary = primaryExhibitionId ?: return@OutlinedButton
                        withLocalNetwork {
                            openMuseumWithExhibition(
                                context = context,
                                exhibitionId = targetPrimary,
                                exhibitionIds = allTargetIds,
                                vr = true,
                                legacyCollections = selectedAssetIds,
                            )
                        }
                    },
                    enabled = canOpen,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Entrar no Museu em RV (Cardboard)") }
                // RA no Chrome (WebXR, não precisa do Unity): as fotografias das exposições/coleções escolhidas.
                val arCollections = exhibitions.filter { it.id in selectedExhibitionIds }.map { ex ->
                    ArCollection(ex.name, ex.photoIds.mapNotNull { photoById[it]?.uri })
                } + assetCollections.filter { it.id in selectedAssetIds }.map { c ->
                    ArCollection(c.title, c.photos.map { "file:///android_asset/$it" })
                }
                OutlinedButton(
                    onClick = { ArWeb.open(context, arCollections.filter { it.photos.isNotEmpty() }) },
                    enabled = arCollections.any { it.photos.isNotEmpty() },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Pendurar numa parede real (RA)") }
            }
        }

        // ---- comandos ----
        OutlinedCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Como andar no museu", style = MaterialTheme.typography.titleMedium)
                HelpLine("Ecrã", "dedo à esquerda anda, dedo à direita olha (os dois ao mesmo tempo). Toque curto num quadro abre-o.")
                HelpLine("RV", "olha à volta com a cabeça; toca no ecrã (ou A) para abrir o quadro para onde olhas.")
                HelpLine("RA", "abre no Chrome. Aponta para a parede até aparecer a mira azul e toca no ecrã. Toca num quadro para o mover, mudar o tamanho ou remover.")
                HelpLine("Comando Xbox", "stick esquerdo anda, direito vira, A abre o quadro, B volta.")
            }
        }

        // ---- telemóvel como comando ----
        OutlinedCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Outro telemóvel como comando", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Envia o link uma vez e abre-o no browser do outro telemóvel, na mesma rede Wi-Fi ou hotspot. " +
                        "O link é sempre o mesmo e liga-se sozinho quando entras no museu. " +
                        "Segura o telemóvel-comando na horizontal.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (hotspot) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        Text(
                            "Este telemóvel está a fazer hotspot e assim o Android bloqueia o comando. Liga o hotspot no " +
                                "telemóvel-comando (ou usa um Wi-Fi), liga este telemóvel a essa rede e toca em Atualizar.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                Text(
                    link ?: "Sem Wi-Fi/hotspot: liga a rede e toca em Atualizar.",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { link?.let { withLocalNetwork { shareRemoteLink(context, it) } } },
                        enabled = BuildConfig.HAS_UNITY && link != null,
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Partilhar link")
                    }
                    TextButton(onClick = { link = RemoteLink.url(context); hotspot = RemoteLink.isHotspotHost() }) {
                        Icon(Icons.Filled.Refresh, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Atualizar")
                    }
                }
            }
        }
    }
}

@Composable
private fun HelpLine(label: String, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(96.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ExhibitionLaunchCard(
    exhibition: Exhibition,
    coverThumbnailUri: String?,
    checked: Boolean,
    modifier: Modifier,
    onChange: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    OutlinedCard(
        modifier.toggleable(checked, role = Role.Checkbox, onValueChange = onChange),
        border = if (checked) BorderStroke(2.dp, colors.primary) else CardDefaults.outlinedCardBorder(),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f).background(colors.surfaceVariant)) {
            if (!coverThumbnailUri.isNullOrBlank()) {
                UriImage(coverThumbnailUri, Modifier.fillMaxSize())
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "${exhibition.photoIds.size} fotos",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            if (checked) {
                Icon(
                    Icons.Filled.CheckCircle, contentDescription = "Selecionada", tint = colors.primary,
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(28.dp)
                        .background(colors.surface, CircleShape),
                )
            }
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(exhibition.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${exhibition.photoIds.size} ${if (exhibition.photoIds.size == 1) "fotografia" else "fotografias"}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

/** Cartão da coleção de demonstração (assets): capa (1.ª fotografia), nome e n.º de fotografias; tocar marca/desmarca. */
@Composable
private fun CollectionCard(c: Collection, checked: Boolean, modifier: Modifier, onChange: (Boolean) -> Unit) {
    val assets = LocalContext.current.assets
    val thumb by produceState<ImageBitmap?>(null, c.id) {
        value = c.photos.firstOrNull()?.let { withContext(Dispatchers.IO) { loadThumbnail(assets, it, THUMB_MAX_PX) } }
    }
    val colors = MaterialTheme.colorScheme
    OutlinedCard(
        modifier.toggleable(checked, role = Role.Checkbox, onValueChange = onChange),
        border = if (checked) BorderStroke(2.dp, colors.primary) else CardDefaults.outlinedCardBorder(),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f).background(colors.surfaceVariant)) {
            thumb?.let { Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            if (checked) {
                Icon(
                    Icons.Filled.CheckCircle, contentDescription = "Selecionada", tint = colors.primary,
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(28.dp)
                        .background(colors.surface, CircleShape),
                )
            }
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(c.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${c.photos.size} fotografias", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}
