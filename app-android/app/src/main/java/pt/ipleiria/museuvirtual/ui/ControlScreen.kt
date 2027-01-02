package pt.ipleiria.museuvirtual.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import pt.ipleiria.museuvirtual.domain.CommandStatus
import pt.ipleiria.museuvirtual.domain.Device
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

private const val ZONE_POLL_MS = 3_000L

/** "2026-12-23T18:05:00Z" -> "23/12 18:05:00" na hora do telemóvel; texto estranho fica como veio. */
internal fun formatTimestamp(iso: String, zone: ZoneId = ZoneId.systemDefault()): String = try {
    DateTimeFormatter.ofPattern("dd/MM HH:mm:ss").withZone(zone).format(Instant.parse(iso))
} catch (_: DateTimeParseException) {
    iso
}

/** Ecrã Controlo (T113/T114): dispositivos da zona física, atualizados enquanto está aberto. */
@Composable
fun ControlScreen(vm: PhotosViewModel) {
    val devices by vm.devices.collectAsStateWithLifecycle()
    val zone by vm.zoneState.collectAsStateWithLifecycle()
    val commands by vm.commandStates.collectAsStateWithLifecycle()
    val session by AppGraph.session.current.collectAsStateWithLifecycle()
    val canControl = session?.canControl == true

    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                vm.refreshZone()
                delay(ZONE_POLL_MS)
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Spacer(Modifier.height(12.dp))
            Text(
                "Controlo",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                "Zona física do museu: leituras, luz e ventoinha.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        zone.error?.let { message ->
            item {
                Text(
                    message,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        if (session?.token != null && !canControl) {
            item {
                Text(
                    "A tua conta pode ver a zona física, mas não a pode controlar.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (devices.isEmpty()) {
            item {
                if (zone.loaded) {
                    EmptyState("Sem dispositivos configurados", "Liga o simulador MQTT ou o ESP32 da zona de exposição.")
                } else if (zone.error == null) {
                    EmptyState("A carregar dispositivos…", "A pedir o estado atual ao servidor.")
                }
            }
        }
        items(devices, key = { it.id }) { device ->
            DeviceCard(
                device = device,
                command = commands[device.id],
                // Sem servidor não se sabe o estado real: não deixa mandar.
                canControl = canControl && zone.error == null,
                onToggle = { on -> vm.setDevicePower(device.id, on) },
                onLight = { look, action -> vm.setDeviceState(device.id, mapOf("on" to true) + look, action) },
            )
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun DeviceCard(
    device: Device,
    command: DeviceCommandUiState?,
    canControl: Boolean,
    onToggle: (Boolean) -> Unit,
    onLight: (look: Map<String, Any>, action: String) -> Unit,
) {
    val enabled = canControl && device.online && command?.status != CommandStatus.PENDING
    OutlinedCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(device.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    (if (device.online) "Online" else "Offline (indisponível)") +
                        (device.lastSeen?.let { " · visto ${formatTimestamp(it)}" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (device.online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
                if (device.kind == "sensor") {
                    Text(
                        device.readingAt?.let { "Última leitura: ${formatTimestamp(it)}" } ?: "Ainda sem leituras",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (command != null) {
                    Text(
                        command.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = when (command.status) {
                            CommandStatus.FAILED, CommandStatus.TIMEOUT -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            if (device.kind == "sensor") {
                val temperature = device.temperatureC?.let { String.format(Locale.getDefault(), "%.1f °C", it) } ?: "-- °C"
                Text(temperature, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            } else {
                // Mostra sempre o estado observado: só muda quando o dispositivo confirma.
                Switch(
                    checked = device.isOn == true,
                    onCheckedChange = onToggle,
                    enabled = enabled,
                    modifier = Modifier.semantics { contentDescription = device.name },
                )
            }
        }
        if (device.brightness != null) LightControls(device, command, enabled, onLight)
    }
}
