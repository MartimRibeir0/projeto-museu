package pt.ipleiria.museuvirtual.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Endereço do backend (T046: URL de desenvolvimento configurável) e teste de ligação (GET /health). */
@Composable
fun ServerCard(onSaved: () -> Unit) {
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(AppGraph.server.url) }
    var status by remember { mutableStateOf<String?>(null) }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Servidor", style = MaterialTheme.typography.titleMedium)
            Text(
                "Endereço do PC com o backend, na mesma rede (ex.: 192.168.1.20:8000). " +
                    "Por cabo USB: 127.0.0.1:8000 com \"adb reverse tcp:8000 tcp:8000\".",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(url, { url = it }, Modifier.weight(1f), singleLine = true, label = { Text("Endereço") })
                Button(onClick = {
                    AppGraph.server.url = url
                    url = AppGraph.server.url
                    status = "A testar…"
                    scope.launch {
                        status = try {
                            AppGraph.api.get("/health")
                            "Ligado ✓"
                        } catch (e: Exception) {
                            e.message
                        }
                        onSaved()
                    }
                }) { Text("Ligar") }
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
