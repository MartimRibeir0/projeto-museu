package pt.ipleiria.museuvirtual.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import pt.ipleiria.museuvirtual.domain.Device
import java.util.Locale
import kotlin.math.roundToInt

private val HUES = List(7) { Color.hsv(it * 60f % 360f, 1f, 1f) }

/** Atalhos com nome: alternativa à paleta para quem usa leitor de ecrã. */
private val PRESETS = listOf(
    "Vermelho" to "#FF0000", "Laranja" to "#FF8000", "Amarelo" to "#FFFF00", "Verde" to "#00FF00",
    "Ciano" to "#00FFFF", "Azul" to "#0000FF", "Violeta" to "#8000FF", "Rosa" to "#FF00FF",
)

/** Ponto da paleta (0-1, a partir do canto superior esquerdo) -> "#RRGGBB": matiz na horizontal, saturação na vertical. */
internal fun paletteHex(x: Float, y: Float): String {
    val color = Color.hsv(x.coerceIn(0f, 1f) * 360f, y.coerceIn(0f, 1f), 1f)
    return String.format(Locale.ROOT, "#%06X", color.toArgb() and 0xFFFFFF)
}

/** Cor, branco e brilho da luz. Mostra o estado observado; os pedidos só ficam depois de a lâmpada confirmar. */
@Composable
internal fun LightControls(
    device: Device,
    command: DeviceCommandUiState?,
    enabled: Boolean,
    onLight: (look: Map<String, Any>, action: String) -> Unit,
) {
    val send by rememberUpdatedState(onLight)
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "Cor: ${device.color ?: device.colorTemperature?.let { "branco $it K" } ?: "desconhecida"}",
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            PRESETS.forEach { (name, hex) ->
                Box(
                    Modifier
                        .size(36.dp)
                        .alpha(if (enabled) 1f else 0.4f)
                        .clip(CircleShape)
                        .background(Color(0xFF000000L or hex.drop(1).toLong(16)))
                        .border(
                            if (device.color == hex) 3.dp else 1.dp,
                            if (device.color == hex) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                            CircleShape,
                        )
                        .clickable(enabled) { send(mapOf("color" to hex), name) }
                        .semantics { contentDescription = name },
                )
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(120.dp)
                .alpha(if (enabled) 1f else 0.4f)
                .clip(RoundedCornerShape(8.dp))
                .background(Brush.horizontalGradient(HUES))
                .background(Brush.verticalGradient(listOf(Color.White, Color.White.copy(alpha = 0f))))
                .pointerInput(enabled) {
                    if (enabled) {
                        detectTapGestures { p ->
                            val hex = paletteHex(p.x / size.width, p.y / size.height)
                            send(mapOf("color" to hex), "Cor $hex")
                        }
                    }
                }
                .semantics { contentDescription = "Paleta com todas as cores" },
        )
        // As chaves repõem o cursor no valor observado quando o comando acaba, tenha ou não resultado.
        LightSlider("Branco (quente a frio)", "K", device.colorTemperature ?: 4000, 1700..6500, enabled, command?.status) {
            send(mapOf("colorTemperature" to it), "Branco $it K")
        }
        LightSlider("Brilho", "%", device.brightness ?: 100, 1..100, enabled, command?.status) {
            send(mapOf("brightness" to it), "Brilho $it %")
        }
    }
}

@Composable
private fun LightSlider(
    label: String,
    unit: String,
    observed: Int,
    range: IntRange,
    enabled: Boolean,
    resetKey: Any?,
    onPick: (Int) -> Unit,
) {
    var value by remember(observed, resetKey) { mutableFloatStateOf(observed.toFloat()) }
    Column {
        Text("$label: ${value.roundToInt()} $unit", style = MaterialTheme.typography.bodySmall)
        Slider(
            value = value,
            onValueChange = { value = it },
            onValueChangeFinished = { onPick(value.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}
