package pt.ipleiria.museuvirtual.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Celebration
import androidx.compose.material.icons.filled.Museum
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

const val PREF_FILE = "museu_prefs"
const val PREF_ONBOARDING_DONE = "onboarding_done"

@Composable
fun OnboardingScreen(onDone: () -> Unit) {
    val pagerState = rememberPagerState(pageCount = { 3 })
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme

    Box(
        Modifier
            .fillMaxSize()
            .background(colors.background)
            .systemBarsPadding(),
    ) {
        // Botão saltar (páginas 1 e 2)
        if (pagerState.currentPage < 2) {
            TextButton(
                onClick = { onDone() },
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
            ) {
                Text("Saltar", color = colors.onSurfaceVariant)
            }
        }

        // Páginas
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            when (page) {
                0 -> PageIntro()
                1 -> PageHowItWorks()
                else -> PageReady()
            }
        }

        // Indicadores e botões no fundo
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 24.dp)
                .padding(bottom = 36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Dots animados
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(3) { i ->
                    val selected = i == pagerState.currentPage
                    val width by animateDpAsState(
                        targetValue = if (selected) 28.dp else 8.dp,
                        animationSpec = tween(300),
                        label = "dot_$i",
                    )
                    Box(
                        Modifier
                            .height(8.dp)
                            .width(width)
                            .clip(CircleShape)
                            .background(if (selected) colors.primary else colors.outlineVariant),
                    )
                }
            }

            // Botão principal
            if (pagerState.currentPage < 2) {
                Button(
                    onClick = {
                        scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text("Continuar", style = MaterialTheme.typography.labelLarge)
                }
            } else {
                Button(
                    onClick = { onDone() },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Importar primeira fotografia")
                }
                TextButton(
                    onClick = { onDone() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Explorar demonstração →", color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

// ─── Página 1: Conceito ───────────────────────────────────────────────────────

@Composable
private fun PageIntro() {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 36.dp)
            .padding(bottom = 180.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        IconBubble(Icons.Filled.Museum, size = 120.dp, iconSize = 56.dp)

        Spacer(Modifier.height(40.dp))

        Text(
            "O teu museu pessoal",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            color = colors.onBackground,
        )

        Spacer(Modifier.height(16.dp))

        Text(
            "As tuas fotografias merecem mais do que uma galeria. Transforma memórias em exposições que podes visitar em 3D, realidade virtual e aumentada.",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = colors.onSurfaceVariant,
            lineHeight = 26.sp,
        )
    }
}

// ─── Página 2: Como funciona ──────────────────────────────────────────────────

@Composable
private fun PageHowItWorks() {
    val steps = listOf(
        Triple(Icons.Filled.PhotoLibrary, "Importa as tuas fotos", "Escolhe da galeria, adiciona um título e uma memória pessoal."),
        Triple(Icons.Filled.AutoAwesome, "A IA organiza por ti", "Categorias automáticas sugeridas pela IA — tu confirmas ou editas."),
        Triple(Icons.Filled.ViewInAr, "Visita o teu museu", "Entra em 3D, modo RV com Cardboard, ou realidade aumentada."),
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp)
            .padding(bottom = 180.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            "Como funciona",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(32.dp))

        steps.forEachIndexed { i, (icon, title, body) ->
            if (i > 0) Spacer(Modifier.height(12.dp))
            StepCard(icon = icon, title = title, body = body)
        }
    }
}

@Composable
private fun StepCard(icon: ImageVector, title: String, body: String) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceVariant)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        IconBubble(icon, size = 52.dp, iconSize = 24.dp)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(body, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

// ─── Página 3: Pronto ─────────────────────────────────────────────────────────

@Composable
private fun PageReady() {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 36.dp)
            .padding(bottom = 200.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        IconBubble(Icons.Filled.Celebration, size = 120.dp, iconSize = 56.dp)

        Spacer(Modifier.height(40.dp))

        Text(
            "Pronto a explorar!",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(16.dp))

        Text(
            "Importa a tua primeira fotografia e cria a tua primeira exposição — ou explora o museu de demonstração incluído.",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = colors.onSurfaceVariant,
            lineHeight = 26.sp,
        )
    }
}

// ─── Utilitário ───────────────────────────────────────────────────────────────

@Composable
private fun IconBubble(icon: ImageVector, size: androidx.compose.ui.unit.Dp, iconSize: androidx.compose.ui.unit.Dp) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(colors.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.onPrimaryContainer,
            modifier = Modifier.size(iconSize),
        )
    }
}
