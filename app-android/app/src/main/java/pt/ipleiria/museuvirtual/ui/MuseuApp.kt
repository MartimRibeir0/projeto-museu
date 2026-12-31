package pt.ipleiria.museuvirtual.ui

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.launch
import pt.ipleiria.museuvirtual.BuildConfig
import pt.ipleiria.museuvirtual.data.Session

/** Separadores principais da barra inferior (T016/T041). */
enum class Tab(val route: String, val label: String, val icon: ImageVector) {
    HOME(AppRoutes.HOME, "Início", Icons.Filled.Home),
    COLLECTION(AppRoutes.COLLECTION, "Coleção", Icons.AutoMirrored.Filled.List),
    EXHIBITIONS(AppRoutes.EXHIBITIONS, "Exposições", Icons.Filled.Star),
    MUSEUM(AppRoutes.MUSEUM, "Museu", Icons.Filled.PlayArrow),
    CONTROL(AppRoutes.CONTROL, "Controlo", Icons.Filled.Build),
}

/** Troca de separador sem empilhar: cada separador guarda e repõe o seu estado (T041). */
private fun NavHostController.goTab(tab: Tab) = navigate(tab.route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

/** Raiz da app: sem sessão mostra o login; com sessão, a navegação (T076). */
@Composable
fun MuseuApp() {
    val manager = AppGraph.session
    val session by manager.current.collectAsStateWithLifecycle()
    val expired by manager.expired.collectAsStateWithLifecycle()
    val vm: PhotosViewModel = viewModel { PhotosViewModel(AppGraph.photos) } // um para a app toda (estado da sessão)
    val login: LoginViewModel = viewModel { LoginViewModel(manager) }
    val wipe: suspend () -> Unit = {
        vm.cancelUpload()
        vm.clearLocalData().join()
        AppGraph.clearCaches()
    }

    val active = session
    if (active != null) {
        MuseuNavigation(vm, active, onLogout = { vm.viewModelScope.launch { vm.cancelUpload(); manager.logout() } })
    } else {
        val context = LocalContext.current
        // Pedida só quando se tenta entrar; com ou sem ela o login segue (se falhar, mostra o erro de ligação).
        var afterPermission by remember { mutableStateOf<(() -> Unit)?>(null) }
        val askLocalNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            afterPermission?.invoke()
            afterPermission = null
        }
        MaterialTheme {
            LoginScreen(

                state = login.state.collectAsStateWithLifecycle().value,
                expired = expired,
                onSubmit = { registering, name, email, password ->
                    val submit = {
                        login.submit(registering, name, email, password, beforeSwitch = wipe, then = { vm.refresh(force = true) })
                    }
                    val needsPermission = Build.VERSION.SDK_INT >= 37 && isLocalServer(BuildConfig.API_BASE_URL) &&
                        ContextCompat.checkSelfPermission(context, LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
                    if (needsPermission) {
                        afterPermission = submit
                        askLocalNetwork.launch(LOCAL_NETWORK)
                    } else {
                        submit()
                    }
                },
                onEdit = login::clearError,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MuseuNavigation(vm: PhotosViewModel, session: Session, onLogout: () -> Unit) {
    val nav = rememberNavController()
    val route = nav.currentBackStackEntryAsState().value?.destination?.route

    MaterialTheme {
        Scaffold(
            topBar = {
                if (route == AppRoutes.NEW_PHOTO) {
                    TopAppBar(
                        title = { Text("Nova fotografia") },
                        navigationIcon = {
                            IconButton(onClick = { nav.popBackStack() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar")
                            }
                        },
                    )
                }
            },
            bottomBar = {
                if (route in AppRoutes.bottomTabs) {
                    NavigationBar {
                        Tab.entries.forEach {
                            NavigationBarItem(
                                selected = it.route == route,
                                onClick = { nav.goTab(it) },
                                icon = { Icon(it.icon, contentDescription = null) },
                                label = { Text(it.label, maxLines = 1) },
                            )
                        }
                    }
                }
            },
        ) { padding ->
            NavHost(
                navController = nav,
                startDestination = Tab.HOME.route,
                modifier = Modifier.fillMaxSize().padding(padding),
            ) {
                composable(AppRoutes.HOME) {
                    HomeScreen(
                        vm = vm,
                        onOpenCollection = { nav.goTab(Tab.COLLECTION) },
                        onAddPhoto = { nav.navigate(AppRoutes.NEW_PHOTO) { launchSingleTop = true } },
                        onOpenExhibitions = { nav.goTab(Tab.EXHIBITIONS) },
                        onOpenMuseum = { nav.goTab(Tab.MUSEUM) },
                        onOpenControl = { nav.goTab(Tab.CONTROL) },
                        onOpenSettings = { nav.navigate(AppRoutes.SETTINGS) { launchSingleTop = true } },
                        onOpenCard = { nav.navigate(AppRoutes.card(it)) },
                    )
                }
                composable(AppRoutes.COLLECTION) {
                    CollectionScreen(
                        vm = vm,
                        onOpen = { nav.navigate(AppRoutes.card(it)) },
                        onAdd = { nav.navigate(AppRoutes.NEW_PHOTO) { launchSingleTop = true } },
                    )
                }
                composable(AppRoutes.NEW_PHOTO) {
                    // Depois de criar: ficha da 1.ª; recuar volta ao destino anterior sem manter a escolha feita.
                    NewPhotoScreen(vm) { ids ->
                        nav.navigate(AppRoutes.card(ids.first())) {
                            popUpTo(AppRoutes.NEW_PHOTO) { inclusive = true }
                        }
                    }
                }
                composable(AppRoutes.EXHIBITIONS) {
                    ManageExhibitionsScreen(
                        vm = vm,
                        onOpenMuseum = { exId ->
                            if (exId != null) vm.selectMuseumExhibition(exId)
                            nav.goTab(Tab.MUSEUM)
                        },
                        onOpenCollection = { nav.goTab(Tab.COLLECTION) },
                    )
                }
                composable(AppRoutes.MUSEUM) {
                    ExhibitionsScreen(vm = vm)
                }
                composable(AppRoutes.CONTROL) {
                    ControlScreen(vm)
                }
                composable(AppRoutes.SETTINGS) {
                    SettingsScreen(vm, session, onLogout, onBack = { nav.popBackStack() })
                }
                composable(AppRoutes.EDIT_CARD) { entry ->
                    EditPhotoScreen(
                        vm = vm,
                        id = entry.arguments?.getString("id").orEmpty(),
                        onBack = { nav.popBackStack() },
                        onDone = { next ->
                            if (next != null) {
                                nav.navigate(AppRoutes.card(next)) { popUpTo(AppRoutes.EDIT_CARD) { inclusive = true } }
                            } else if (!nav.popBackStack(AppRoutes.COLLECTION, inclusive = false)) {
                                nav.popBackStack()
                            }
                        },
                    )
                }
            }
        }
    }
}
