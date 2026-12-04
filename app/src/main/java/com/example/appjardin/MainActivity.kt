package com.example.appjardin

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.view.Window
import android.bluetooth.BluetoothProfile
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.*
import androidx.navigation.navArgument
import androidx.navigation.NavType
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.appjardin.data.local.DiagnosisEntity
import com.example.appjardin.model.AppTheme
import com.example.appjardin.model.MoistureState
import com.example.appjardin.model.computeBottomBarColors
import com.example.appjardin.ui.screens.*
import com.example.appjardin.ui.theme.*
import com.example.appjardin.viewmodel.DiagnosisViewModel
import com.example.appjardin.viewmodel.GardenViewModel

class MainActivity : ComponentActivity() {
    private val viewModel: GardenViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            AppJardinTheme {
                val rootNavController = rememberNavController()

                val enableBtLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) { _ ->
                    rootNavController.navigate("scan")
                }

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) { results ->
                    val allOk = results.all { it.value }
                    if (allOk) {
                        if (!viewModel.isBluetoothEnabled()) {
                            val enableBtIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
                            enableBtLauncher.launch(enableBtIntent)
                        } else {
                            rootNavController.navigate("scan")
                        }
                    }
                }

                fun requestPermissionsAndNavigate() {
                    val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        arrayOf(
                            Manifest.permission.BLUETOOTH_SCAN,
                            Manifest.permission.BLUETOOTH_CONNECT,
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    } else {
                        arrayOf(
                            Manifest.permission.BLUETOOTH,
                            Manifest.permission.BLUETOOTH_ADMIN,
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    }

                    if (viewModel.bleManager.hasBlePermissions()) {
                        if (!viewModel.isBluetoothEnabled()) {
                            val enableBtIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
                            enableBtLauncher.launch(enableBtIntent)
                        } else {
                            rootNavController.navigate("scan")
                        }
                    } else {
                        permissionLauncher.launch(permissions)
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = CreamBackground
                ) {
                    NavHost(
                        navController = rootNavController,
                        startDestination = "welcome"
                    ) {
                        composable("welcome") {
                            WelcomeScreen(
                                viewModel = viewModel,
                                onConnectClick = {
                                    requestPermissionsAndNavigate()
                                }
                            )
                        }

                        composable("scan") {
                            ScanScreen(
                                viewModel = viewModel,
                                onConnected = {
                                    rootNavController.navigate("main_app") {
                                        popUpTo("welcome") { inclusive = true }
                                    }
                                },
                                onSkipOffline = {
                                    viewModel.skipToOfflineMode()
                                    rootNavController.navigate("main_app") {
                                        popUpTo("welcome") { inclusive = true }
                                    }
                                },
                                onRequestEnableBluetooth = {
                                    val enableBtIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
                                    enableBtLauncher.launch(enableBtIntent)
                                }
                            )
                        }

                        composable("main_app") {
                            MainAppContent(
                                viewModel = viewModel,
                                onNavigateToScan = {
                                    rootNavController.navigate("scan")
                                },
                                onNavigateToDiagnosisDetail = { id ->
                                    rootNavController.navigate("diagnostico_detalle/$id")
                                },
                                onNavigateToDiagnosisScanner = {
                                    rootNavController.navigate("diagnostico_scanner")
                                }
                            )
                        }
                        composable("diagnostico_scanner") { backStackEntry ->
                            val diagnosisViewModel: DiagnosisViewModel = viewModel(backStackEntry)
                            val plant = viewModel.selectedPlant.collectAsStateWithLifecycle().value
                            diagnosisViewModel.currentPlantId = plant?.id
                            diagnosisViewModel.currentPlantName = plant?.name ?: "Planta"
                            
                            val activeColor = viewModel.getMoistureState(
                                viewModel.telemetry.collectAsStateWithLifecycle(null).value?.humedad ?: 0f, 
                                plant
                            ).let { state ->
                                when (state) {
                                    MoistureState.LOW_MOISTURE -> ColorLowMoisture
                                    MoistureState.MEDIUM_MOISTURE -> ColorMediumMoisture
                                    MoistureState.GOOD_MOISTURE -> ColorGoodMoisture
                                    MoistureState.EXCESS_MOISTURE -> ColorExcessMoisture
                                    else -> ColorVerdeAlegre
                                }
                            }
                            
                            DiagnosisScreen(
                                viewModel = diagnosisViewModel,
                                activeColor = activeColor,
                                onBack = { rootNavController.popBackStack() },
                                onNavigateToDetail = { id ->
                                    rootNavController.navigate("diagnostico_detalle/$id") {
                                        popUpTo("diagnostico_scanner") { inclusive = true }
                                    }
                                }
                            )
                        }
                        composable("diagnostico_detalle/{id}", arguments = listOf(navArgument("id") { type = NavType.IntType })) { backStackEntry ->
                            val id = backStackEntry.arguments?.getInt("id") ?: 0
                            var diagnosis by remember { mutableStateOf<DiagnosisEntity?>(null) }
                            LaunchedEffect(id) {
                                diagnosis = viewModel.getDiagnosisById(id)
                            }
                            
                            val plant = viewModel.selectedPlant.collectAsStateWithLifecycle().value
                            val activeColor = viewModel.getMoistureState(
                                viewModel.telemetry.collectAsStateWithLifecycle(null).value?.humedad ?: 0f, 
                                plant
                            ).let { state ->
                                when (state) {
                                    MoistureState.LOW_MOISTURE -> ColorLowMoisture
                                    MoistureState.MEDIUM_MOISTURE -> ColorMediumMoisture
                                    MoistureState.GOOD_MOISTURE -> ColorGoodMoisture
                                    MoistureState.EXCESS_MOISTURE -> ColorExcessMoisture
                                    else -> ColorVerdeAlegre
                                }
                            }
                            
                            DiagnosisDetailScreen(
                                diagnosis = diagnosis,
                                activeColor = activeColor,
                                onBack = { rootNavController.popBackStack() }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        viewModel.onAppMinimized()
    }

    override fun onDestroy() {
        super.onDestroy()
        viewModel.disconnectBle()
    }
}

@Composable
fun MainAppContent(
    viewModel: GardenViewModel,
    onNavigateToScan: () -> Unit,
    onNavigateToDiagnosisDetail: (Int) -> Unit,
    onNavigateToDiagnosisScanner: () -> Unit
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        DisposableEffect(view) {
            val activity = view.context as? Activity
            val window = activity?.window
            val insetsController = if (window != null) WindowCompat.getInsetsController(window, view) else null

            val previousLightStatus = insetsController?.isAppearanceLightStatusBars ?: true
            val previousLightNav = insetsController?.isAppearanceLightNavigationBars ?: true

            insetsController?.isAppearanceLightStatusBars = true
            insetsController?.isAppearanceLightNavigationBars = true

            onDispose {
                insetsController?.isAppearanceLightStatusBars = previousLightStatus
                insetsController?.isAppearanceLightNavigationBars = previousLightNav
            }
        }
    }

    val bottomNavController = rememberNavController()
    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle(initialValue = null)
    val plant by viewModel.selectedPlant.collectAsStateWithLifecycle()
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()

    var showDisconnectDialog by remember { mutableStateOf(false) }
    var wasConnected by remember { mutableStateOf(false) }

    LaunchedEffect(connectionState) {
        if (connectionState == BluetoothProfile.STATE_CONNECTED) {
            wasConnected = true
        } else if (connectionState == BluetoothProfile.STATE_DISCONNECTED) {
            if (wasConnected) {
                showDisconnectDialog = true
                wasConnected = false
            }
        }
    }

    if (showDisconnectDialog) {
        AlertDialog(
            onDismissRequest = { /* No hacer nada para forzar elección */ },
            title = { Text("Conexión perdida") },
            text = { Text("Se ha perdido la conexión con el jardín inteligente (puede haberse reiniciado, apagado o alejado del rango).") },
            confirmButton = {
                TextButton(onClick = {
                    showDisconnectDialog = false
                    onNavigateToScan()
                }) {
                    Text("Conectar Jardín Inteligente")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showDisconnectDialog = false
                }) {
                    Text("Quedarme")
                }
            }
        )
    }

    val humidity = telemetry?.humedad ?: 0f
    val state = viewModel.getMoistureState(humidity, plant)

    val activeColor = if (plant == null) {
        ColorVerdeAlegre
    } else {
        when (state) {
            MoistureState.NO_PLANT -> ColorVerdeAlegre
            MoistureState.LOW_MOISTURE -> ColorLowMoisture
            MoistureState.MEDIUM_MOISTURE -> ColorMediumMoisture
            MoistureState.GOOD_MOISTURE -> ColorGoodMoisture
            MoistureState.EXCESS_MOISTURE -> ColorExcessMoisture
        }
    }

    val selectedTheme by viewModel.selectedTheme.collectAsStateWithLifecycle()
    val navBackStackEntry by bottomNavController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: "main"

    val barColors = remember(selectedTheme, currentRoute, activeColor) {
        computeBottomBarColors(selectedTheme, currentRoute, if (currentRoute == "main") ColorVerdeAlegre else activeColor)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            NavigationBar(
                containerColor = barColors.containerColor,
                contentColor = barColors.otherSelectedTextColor
            ) {
                NavigationBarItem(
                    icon = {
                        Icon(
                            imageVector = Icons.Default.Home,
                            contentDescription = "Estado"
                        )
                    },
                    label = { Text("Estado", fontWeight = FontWeight.Bold) },
                    selected = currentRoute == "main",
                    onClick = {
                        bottomNavController.navigate("main") {
                            popUpTo("main") { inclusive = true }
                        }
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = barColors.estadoSelectedIconColor,
                        selectedTextColor = barColors.estadoSelectedTextColor,
                        indicatorColor = barColors.estadoIndicatorColor,
                        unselectedIconColor = barColors.estadoUnselectedIconColor,
                        unselectedTextColor = barColors.estadoUnselectedTextColor
                    )
                )

                NavigationBarItem(
                    icon = {
                        Icon(
                            imageVector = Icons.Default.EmojiEvents,
                            contentDescription = stringResource(R.string.nav_missions)
                        )
                    },
                    label = { Text(stringResource(R.string.nav_missions), fontWeight = FontWeight.Bold) },
                    selected = currentRoute == "missions",
                    onClick = {
                        bottomNavController.navigate("missions") {
                            launchSingleTop = true
                            restoreState = true
                            popUpTo("main")
                        }
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = barColors.otherSelectedIconColor,
                        selectedTextColor = barColors.otherSelectedTextColor,
                        indicatorColor = barColors.otherIndicatorColor,
                        unselectedIconColor = barColors.otherUnselectedIconColor,
                        unselectedTextColor = barColors.otherUnselectedTextColor
                    )
                )

                NavigationBarItem(
                    icon = {
                        Icon(
                            imageVector = Icons.Default.SportsEsports,
                            contentDescription = stringResource(R.string.nav_play)
                        )
                    },
                    label = { Text(stringResource(R.string.nav_play), fontWeight = FontWeight.Bold) },
                    selected = currentRoute == "play",
                    onClick = {
                        bottomNavController.navigate("play") {
                            launchSingleTop = true
                            restoreState = true
                            popUpTo("main")
                        }
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = barColors.otherSelectedIconColor,
                        selectedTextColor = barColors.otherSelectedTextColor,
                        indicatorColor = barColors.otherIndicatorColor,
                        unselectedIconColor = barColors.otherUnselectedIconColor,
                        unselectedTextColor = barColors.otherUnselectedTextColor
                    )
                )

                NavigationBarItem(
                    icon = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.List,
                            contentDescription = "Historial"
                        )
                    },
                    label = { Text("Historial", fontWeight = FontWeight.Bold) },
                    selected = currentRoute == "history",
                    onClick = {
                        bottomNavController.navigate("history") {
                            popUpTo("main")
                        }
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = barColors.otherSelectedIconColor,
                        selectedTextColor = barColors.otherSelectedTextColor,
                        indicatorColor = barColors.otherIndicatorColor,
                        unselectedIconColor = barColors.otherUnselectedIconColor,
                        unselectedTextColor = barColors.otherUnselectedTextColor
                    )
                )

                NavigationBarItem(
                    icon = {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Ajustes"
                        )
                    },
                    label = { Text("Ajustes", fontWeight = FontWeight.Bold) },
                    selected = currentRoute == "settings",
                    onClick = {
                        bottomNavController.navigate("settings") {
                            popUpTo("main")
                        }
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = barColors.otherSelectedIconColor,
                        selectedTextColor = barColors.otherSelectedTextColor,
                        indicatorColor = barColors.otherIndicatorColor,
                        unselectedIconColor = barColors.otherUnselectedIconColor,
                        unselectedTextColor = barColors.otherUnselectedTextColor
                    )
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = innerPadding.calculateBottomPadding())
                .background(CreamBackground)
        ) {
            NavHost(
                navController = bottomNavController,
                startDestination = "main"
            ) {
                composable("main") {
                    MainScreen(
                        viewModel = viewModel,
                        onNavigateToSettings = { bottomNavController.navigate("settings") },
                        onNavigateToDiagnosisScanner = onNavigateToDiagnosisScanner,
                        onNavigateToScan = onNavigateToScan
                    )
                }
                composable("missions") { 
                    MissionsScreen(
                        viewModel = viewModel,
                        onNavigateToSettingsPets = { bottomNavController.navigate("settings") }
                    ) 
                }
                composable("play") {
                    PlayScreen()
                }
                composable("history") { 
                    HistoryScreen(
                        viewModel = viewModel,
                        onNavigateToDiagnosisDetail = onNavigateToDiagnosisDetail
                    ) 
                }
                composable("settings") { 
                    SettingsScreen(
                        viewModel = viewModel,
                        onNavigateToMissions = {
                            bottomNavController.navigate("missions") {
                                launchSingleTop = true
                                restoreState = true
                                popUpTo("main")
                            }
                        },
                        onNavigateToScan = onNavigateToScan
                    ) 
                }
            }
        }
    }
}
