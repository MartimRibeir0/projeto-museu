package pt.ipleiria.museuvirtual.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import pt.ipleiria.museuvirtual.BuildConfig
import pt.ipleiria.museuvirtual.data.SessionManager

data class LoginUiState(val busy: Boolean = false, val error: String? = null)

/** Regras do formulário, iguais às da API (`RegisterIn` / `LoginIn`). null = válido. */
object LoginRules {
    const val PASSWORD_MIN = 8
    const val PASSWORD_MAX = 128
    const val NAME_MAX = 100
    private val EMAIL = Regex("[^@\\s]+@[^@\\s]+")

    fun validate(registering: Boolean, name: String, email: String, password: String): String? = when {
        registering && name.isBlank() -> "Escreve o teu nome."
        registering && name.trim().length > NAME_MAX -> "O nome não pode exceder $NAME_MAX caracteres."
        !EMAIL.matches(email.trim()) -> "Escreve um email válido."
        password.isEmpty() -> "Escreve a palavra-passe."
        registering && password.length < PASSWORD_MIN -> "A palavra-passe precisa de pelo menos $PASSWORD_MIN caracteres."
        password.length > PASSWORD_MAX -> "A palavra-passe não pode exceder $PASSWORD_MAX caracteres."
        else -> null
    }
}

/** Servidor na rede local (desenvolvimento): no Android 17 só se chega lá com a permissão [LOCAL_NETWORK]. */
internal fun isLocalServer(url: String): Boolean {
    val host = url.substringAfter("://").substringBefore('/').substringBefore(':')
    return host.endsWith(".local") ||
        Regex("""(10|127|192\.168|172\.(1[6-9]|2\d|3[01]))\..*""").matches(host)
}

class LoginViewModel(private val session: SessionManager) : ViewModel() {
    private val _state = MutableStateFlow(LoginUiState())
    val state: StateFlow<LoginUiState> = _state.asStateFlow()

    fun submit(
        registering: Boolean,
        name: String,
        email: String,
        password: String,
        beforeSwitch: suspend () -> Unit,
        then: () -> Unit,
    ) {
        if (_state.value.busy) return
        LoginRules.validate(registering, name, email, password)?.let {
            _state.value = LoginUiState(error = it)
            return
        }
        _state.value = LoginUiState(busy = true)
        viewModelScope.launch {
            try {
                if (registering) {
                    session.register(name, email, password, beforeSwitch)
                } else {
                    session.login(email, password, beforeSwitch)
                }
                _state.value = LoginUiState()
                then()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = LoginUiState(error = e.message ?: "Não foi possível iniciar sessão.")
            }
        }
    }

    fun clearError() {
        _state.value = _state.value.copy(error = null)
    }
}

/** Entrada da app sem sessão: iniciar sessão ou criar conta (T076). */
@Composable
fun LoginScreen(
    state: LoginUiState,
    expired: Boolean,
    onSubmit: (registering: Boolean, name: String, email: String, password: String) -> Unit,
    onEdit: () -> Unit,
) {
    var registering by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") } // de propósito fora do estado guardado pelo sistema
    var showPassword by remember { mutableStateOf(false) }
    val submit = { onSubmit(registering, name, email, password) }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            Text("Museu Virtual", style = MaterialTheme.typography.headlineMedium)
            Text(
                if (registering) "Criar conta" else "Iniciar sessão",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            if (expired) Text("A tua sessão terminou. Entra de novo para continuar.")

            if (registering) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; onEdit() },
                    label = { Text("Nome") },
                    singleLine = true,
                    enabled = !state.busy,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.PersonFullName },
                )
            }
            OutlinedTextField(
                value = email,
                onValueChange = { email = it; onEdit() },
                label = { Text("Email") },
                singleLine = true,
                enabled = !state.busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.EmailAddress },
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it; onEdit() },
                label = { Text("Palavra-passe") },
                supportingText = if (registering) {
                    { Text("Pelo menos ${LoginRules.PASSWORD_MIN} caracteres") }
                } else {
                    null
                },
                singleLine = true,
                enabled = !state.busy,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    TextButton(onClick = { showPassword = !showPassword }) { Text(if (showPassword) "Ocultar" else "Mostrar") }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth().semantics {
                    contentType = if (registering) ContentType.NewPassword else ContentType.Password
                },
            )
            state.error?.let {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Button(onClick = submit, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                if (state.busy) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Text(if (registering) "Criar conta" else "Entrar")
                }
            }
            TextButton(
                onClick = { registering = !registering; onEdit() },
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (registering) "Já tenho conta" else "Criar uma conta nova")
            }
            if (BuildConfig.DEMO_PASSWORD.isNotBlank()) { // só existe no APK de debug
                OutlinedButton(
                    onClick = { onSubmit(false, "", BuildConfig.DEMO_EMAIL, BuildConfig.DEMO_PASSWORD) },
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Entrar com a conta de demonstração")
                }
            }
        }
    }
}
