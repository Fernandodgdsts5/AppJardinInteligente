package com.example.appjardin.ui.screens

import android.app.Activity
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.DeviceThermostat
import androidx.compose.material.icons.filled.Eco
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import android.graphics.Paint
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.*
import com.example.appjardin.model.HumidifierOperation
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import com.example.appjardin.model.sensorReading
import com.example.appjardin.model.canRequestPump
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.appjardin.R
import com.example.appjardin.data.local.PlantEntity
import com.example.appjardin.model.AppTheme
import com.example.appjardin.model.MoistureState
import com.example.appjardin.model.Pet
import com.example.appjardin.model.PetMood
import com.example.appjardin.model.TemperatureBand
import com.example.appjardin.model.temperatureBand
import com.example.appjardin.model.toPetMood
import com.example.appjardin.ui.components.CircularGauge
import com.example.appjardin.ui.components.PetFrameAnimation
import com.example.appjardin.ui.theme.*
import com.example.appjardin.util.PetAssetUtils
import com.example.appjardin.util.PetFactUtils
import com.example.appjardin.util.PetVisualTarget
import com.example.appjardin.util.PlantImageStorage
import com.example.appjardin.util.parseFinalHumidity
import com.example.appjardin.viewmodel.ConnectionMode
import com.example.appjardin.viewmodel.GardenViewModel
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

private const val DATO_CURIOSO_DURACION_MS = 10_000L
private const val FixedHeaderAlpha = 0.52f
private val StatusNeutralGreen = ColorVerdeAlegre

@Composable
private fun MainScreenBackground(theme: AppTheme = AppTheme.SELVA) {
    val context = LocalContext.current
    val view = LocalView.current

    if (!view.isInEditMode) {
        DisposableEffect(view) {
            val activity = view.context as? Activity
            val window = activity?.window
            val insetsController = if (window != null) WindowCompat.getInsetsController(window, view) else null

            val previousLightStatus = insetsController?.isAppearanceLightStatusBars ?: true

            insetsController?.isAppearanceLightStatusBars = false

            onDispose {
                insetsController?.isAppearanceLightStatusBars = previousLightStatus
            }
        }
    }

    val assetPath = theme.assetPath ?: "img/fe2.png"
    val imageRequest = remember(context, assetPath) {
        ImageRequest.Builder(context)
            .data("file:///android_asset/$assetPath")
            .crossfade(false)
            .build()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CreamBackground)
    ) {
        if (theme.assetPath != null) {
            AsyncImage(
                model = imageRequest,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                alignment = Alignment.Center
            )

            val statusBarPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(statusBarPadding + 28.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color(0xFF1B3123).copy(alpha = 0.40f),
                                Color(0xFF1B3123).copy(alpha = 0.15f),
                                Color.Transparent
                            )
                        )
                    )
            )
        }
    }
}

fun Modifier.neumorphic(cornerRadius: Dp = 28.dp) = this.drawBehind {
    val paint = Paint().apply {
        isAntiAlias = true
    }
    val radius = cornerRadius.toPx()
    
    // Top-Light Highlight
    paint.color = android.graphics.Color.WHITE
    paint.setShadowLayer(
        10.dp.toPx(),
        -4.dp.toPx(),
        -4.dp.toPx(),
        android.graphics.Color.argb(160, 255, 255, 255)
    )
    drawContext.canvas.nativeCanvas.drawRoundRect(
        0f, 0f, size.width, size.height,
        radius, radius,
        paint
    )
    
    // Bottom-Dark Shadow
    paint.color = android.graphics.Color.TRANSPARENT
    paint.setShadowLayer(
        10.dp.toPx(),
        4.dp.toPx(),
        4.dp.toPx(),
        android.graphics.Color.argb(35, 0, 0, 0)
    )
    drawContext.canvas.nativeCanvas.drawRoundRect(
        0f, 0f, size.width, size.height,
        radius, radius,
        paint
    )
}

@Composable
fun MainScreen(
    viewModel: GardenViewModel,
    onNavigateToSettings: () -> Unit = {},
    onNavigateToDiagnosisScanner: () -> Unit = {},
    onNavigateToScan: () -> Unit = {}
) {
    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
    val plant by viewModel.selectedPlant.collectAsStateWithLifecycle()
    val pet by viewModel.selectedPet.collectAsStateWithLifecycle()
    val theme by viewModel.selectedTheme.collectAsStateWithLifecycle()
    val mode by viewModel.connectionMode.collectAsStateWithLifecycle()
    val connection by viewModel.connectionState.collectAsStateWithLifecycle()
    val session by viewModel.lastSessionForSelectedPlant.collectAsStateWithLifecycle()
    val pumpPending by viewModel.pumpPending.collectAsStateWithLifecycle()
    val humidifierPending by viewModel.humidifierPending.collectAsStateWithLifecycle()
    val humidifierError by viewModel.humidifierError.collectAsStateWithLifecycle()
    val message by viewModel.actuatorMessage.collectAsStateWithLifecycle()
    val mtu by viewModel.negotiatedMtu.collectAsStateWithLifecycle()

    val connected = connection == android.bluetooth.BluetoothProfile.STATE_CONNECTED && mode != ConnectionMode.OFFLINE
    val live = telemetry.takeIf { connected }
    val history = remember(session) { parseFinalHumidity(session?.humidities)?.takeIf { it.isFinite() && it in 0f..100f } }
    val humidity = if (mode == ConnectionMode.OFFLINE) history else
        sensorReading(live?.humedad, live?.sensorSueloOk, 0f..100f).value
    val state = if (humidity == null) MoistureState.NO_PLANT else viewModel.getMoistureState(humidity, plant)
    val color = when (state) {
        MoistureState.LOW_MOISTURE -> ColorLowMoisture
        MoistureState.MEDIUM_MOISTURE -> ColorMediumMoisture
        MoistureState.GOOD_MOISTURE -> ColorGoodMoisture
        MoistureState.EXCESS_MOISTURE -> ColorExcessMoisture
        else -> ColorVerdeAlegre
    }
    val activeColor by animateColorAsState(color, label = "ColorAnimation")
    val label = when {
        plant == null -> "Sin planta"
        humidity == null -> "Sin lecturas"
        state == MoistureState.LOW_MOISTURE -> "Poca humedad"
        state == MoistureState.MEDIUM_MOISTURE -> "Humedad media"
        state == MoistureState.GOOD_MOISTURE -> "Humedad adecuada"
        state == MoistureState.EXCESS_MOISTURE -> "Exceso de humedad"
        else -> "Sin lecturas"
    }
    val subtitle = if (mode == ConnectionMode.OFFLINE && humidity != null && session != null)
        "Última lectura: ${SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(session!!.endTimeMs))}"
    else "Humedad del suelo"
    val image = when {
        !plant?.imagePath.isNullOrBlank() -> File(plant!!.imagePath!!)
        PlantImageStorage.getDefaultDrawableRes(plant?.defaultKey) != null ->
            PlantImageStorage.getDefaultDrawableRes(plant?.defaultKey)!!
        else -> R.drawable.planta
    }
    val temperature = sensorReading(live?.tempAmbiente, live?.sensorDhtOk, -40f..80f).value
    val ambientHumidity = sensorReading(live?.humAmbiente, live?.sensorDhtOk, 0f..100f).value
    val excess = live?.exceso == true || (humidity != null && plant != null && humidity > plant!!.humedadExceso)
    val pump = live?.bomba
    val humidifierState = live?.humidificadorState
    val pumpEnabled = pumpPending == null &&
        live?.canRequestPump(turnOn = pump == false, excessThreshold = plant?.humedadExceso) == true

    MainScreenContent(
        plantImage = image, plantName = plant?.name ?: "Planta",
        pet = pet, mood = state.toPetMood(), theme = theme, activeColor = activeColor,
        humidity = if (plant == null) null else humidity, stateText = label, subtitle = subtitle,
        temperature = temperature, ambientHumidity = ambientHumidity,
        offline = mode == ConnectionMode.OFFLINE,
        pump = pump, pumpEnabled = pumpEnabled, pumpPending = pumpPending,
        humidifierState = humidifierState, humidifierBusy = live?.humidificadorBusy,
        humidifierPending = humidifierPending, humidifierError = humidifierError,
        warning = when {
            !connected -> "Conecta el jardín para controlar los actuadores."
            live == null -> "Esperando telemetría. MTU negociado: $mtu; comprueba que admita el JSON completo."
            plant == null -> "Selecciona una planta para habilitar el riego."
            live.sensorSueloOk != true -> "Sensor de suelo no disponible."
            humidity == null -> "El dispositivo informó una lectura de suelo inválida o ausente."
            excess && live.configOk != true -> "Exceso de humedad reportado. La bomba tampoco está disponible."
            excess -> "Riego bloqueado por exceso de humedad."
            live.configOk != true -> "El dispositivo indica que la bomba no está disponible."
            live.exceso == null || pump == null -> "Faltan datos de seguridad o del estado de la bomba."
            else -> null
        },
        message = message, onScan = onNavigateToScan,
        onPump = viewModel::togglePump, onHumidifier = viewModel::toggleHumidifier,
        onSynchronizeHumidifier = viewModel::synchronizeHumidifier,
        onDiagnose = { if (plant == null) onNavigateToSettings() else onNavigateToDiagnosisScanner() }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreenContent(
    plantImage: Any, plantName: String, pet: Pet, mood: PetMood, theme: AppTheme,
    activeColor: Color, humidity: Float?, stateText: String, subtitle: String,
    temperature: Float?, ambientHumidity: Float?, offline: Boolean,
    pump: Boolean?, pumpEnabled: Boolean, pumpPending: Boolean?,
    humidifierState: Int?, humidifierBusy: Boolean?,
    humidifierPending: HumidifierOperation?, warning: String?, message: String?,
    humidifierError: Int? = null,
    onScan: () -> Unit, onPump: (Boolean) -> Unit,
    onHumidifier: (Boolean) -> Unit, onDiagnose: () -> Unit,
    onSynchronizeHumidifier: () -> Unit = {}
) {
    val context = LocalContext.current
    val themeAccent = theme.getButtonColor(ColorVerdeAlegre)
    val cardSurface = lerp(Color.White, themeAccent, 0.08f).copy(alpha = 0.96f)
    // Preserve the theme hue while keeping large white text legible on bright accents.
    val diagnosticColor = if (1.05f / (themeAccent.luminance() + 0.05f) >= 3f) {
        themeAccent
    } else {
        lerp(themeAccent, Color.Black, 0.25f)
    }
    Box(Modifier.fillMaxSize()) {
        MainScreenBackground(theme)
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Text("Jardín Inteligente", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp) } },
                    actions = {
                        if (offline) TextButton(onClick = onScan) {
                            Text(stringResource(R.string.offline_mode_chip), color = Color.White)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = theme.getHeaderColor(ColorVerdeAlegre))
                )
            }
        ) { padding ->
            StateContentLayout(Modifier.fillMaxSize().padding(padding)) {
                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
                    AsyncImage(model = plantImage, contentDescription = plantName,
                        modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(StateContentSpacing)
                ) {
                    EnvironmentCard("Temperatura", formatEnvironmentalValue(temperature, "°C"),
                        Icons.Default.DeviceThermostat,
                        when (temperatureBand(temperature)) { TemperatureBand.UNKNOWN -> Color.Gray; TemperatureBand.HOT -> Color(0xFFD32F2F); TemperatureBand.NORMAL -> Color(0xFF2E7D32); TemperatureBand.COLD -> Color(0xFFEF6C00) },
                        cardSurface, Modifier.weight(1f))
                    EnvironmentCard("Humedad ambiental", formatEnvironmentalValue(ambientHumidity, "%"),
                        Icons.Default.WaterDrop, Color(0xFF1976D2), cardSurface, Modifier.weight(1f))
                }
                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = cardSurface)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(0.64f), verticalAlignment = Alignment.CenterVertically) {
                            CircularGauge(percentage = humidity, stateColor = if (humidity == null) Color.Gray else activeColor,
                                modifier = Modifier.weight(0.46f).aspectRatio(1f))
                            Column(Modifier.weight(0.54f).padding(start = 10.dp)) {
                                Text(stateText, color = if (humidity == null) Color.DarkGray else activeColor,
                                    fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                Text(subtitle, color = Color.DarkGray, fontSize = 11.sp, lineHeight = 14.sp)
                            }
                        }
                        Box(Modifier.weight(0.36f).aspectRatio(1f), contentAlignment = Alignment.Center) {
                            when (val target = remember(pet.id, mood) { PetAssetUtils.resolvePetVisualTarget(pet.id, mood) }) {
                                is PetVisualTarget.FrameAnimation -> PetFrameAnimation(
                                    folderName = target.folderName, contentDescription = pet.speciesName,
                                    modifier = Modifier.fillMaxSize())
                                is PetVisualTarget.StaticAsset -> {
                                    val request = remember(context, target.assetPath) {
                                        ImageRequest.Builder(context).data("file:///android_asset/${target.assetPath}").crossfade(false).build()
                                    }
                                    AsyncImage(model = request, contentDescription = pet.speciesName,
                                        modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                                }
                            }
                        }
                    }
                }
                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = cardSurface)) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        HumidifierControl(
                            humidifierState, humidifierBusy, humidifierPending,
                            humidifierError, onHumidifier, onSynchronizeHumidifier
                        )
                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                        ActuatorRow(Icons.Default.WaterDrop, "Regar planta", pump, pumpEnabled, pumpPending, onPump)
                        warning?.let { Text(it, fontSize = 12.sp, color = Color.DarkGray) }
                        message?.let { Text(it, fontSize = 12.sp, color = Color(0xFFB3261E)) }
                    }
                }
                Button(onClick = onDiagnose, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    shape = RoundedCornerShape(28.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = diagnosticColor, contentColor = Color.White)) {
                    Icon(Icons.Default.Eco, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.diagnose_plant), fontSize = 19.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

internal fun formatEnvironmentalValue(value: Float?, unit: String): String {
    if (value == null) return "-- $unit"
    val number = java.text.NumberFormat.getNumberInstance().apply {
        maximumFractionDigits = 1
    }.format(value)
    return "$number $unit"
}

private val StateContentSpacing = 16.dp

@Composable
@Suppress("UnusedBoxWithConstraintsScope")
private fun StateContentLayout(modifier: Modifier, content: @Composable () -> Unit) {
    BoxWithConstraints(modifier) {
        val viewportHeight = maxHeight - StateContentSpacing * 2
        Layout(
            content = content,
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(StateContentSpacing)
        ) { measurables, constraints ->
            val gap = StateContentSpacing.roundToPx()
            val width = constraints.maxWidth
            val sections = measurables.drop(1).map { it.measure(Constraints.fixedWidth(width)) }
            val sectionsHeight = sections.sumOf { it.height + gap }
            val imageHeight = maxOf(140.dp.roundToPx(), viewportHeight.roundToPx() - sectionsHeight)
            val image = measurables.first().measure(Constraints.fixed(width, imageHeight))
            layout(width, image.height + sectionsHeight) {
                image.placeRelative(0, 0)
                var y = image.height
                sections.forEach { section ->
                    y += gap
                    section.placeRelative(0, y)
                    y += section.height
                }
            }
        }
    }
}

@Composable
private fun EnvironmentCard(title: String, value: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
                            iconColor: Color, cardSurface: Color, modifier: Modifier = Modifier) {
    Card(modifier = modifier.fillMaxHeight(), shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = cardSurface)) {
        Row(
            Modifier.fillMaxSize().heightIn(min = 88.dp).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(icon, contentDescription = null, tint = iconColor, modifier = Modifier.size(36.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                Text(title, color = Color.Black, fontSize = 12.sp, lineHeight = 14.sp)
                Text(value, color = Color.Black, fontSize = 24.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun HumidifierControl(
    state: Int?,
    busy: Boolean?,
    pending: HumidifierOperation?,
    error: Int?,
    onToggle: (Boolean) -> Unit,
    onSynchronize: () -> Unit
) {
    val canSync = pending == null && HumidifierOperation.SYNC.canStart(state, busy)
    val canToggle = pending == null && (HumidifierOperation.TURN_ON.canStart(state, busy) ||
        HumidifierOperation.TURN_OFF.canStart(state, busy))
    var showConfirmation by remember(canSync) { mutableStateOf(false) }
    val label = stringResource(R.string.humidifier_label)
    val status = when {
        pending == HumidifierOperation.SYNC -> R.string.humidifier_syncing
        busy == true || pending != null -> R.string.humidifier_adjusting
        state == -1 -> R.string.humidifier_unsynced
        state == 0 -> R.string.humidifier_off
        state == 1 -> R.string.humidifier_max
        state == 2 -> R.string.humidifier_medium
        state == 3 -> R.string.humidifier_low
        else -> R.string.humidifier_no_state
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.AcUnit, contentDescription = null, tint = Color(0xFF1976D2))
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(label, fontWeight = FontWeight.SemiBold)
            Text(stringResource(status), fontSize = 12.sp)
        }
        if (pending == HumidifierOperation.SYNC) {
            CircularProgressIndicator(Modifier.padding(end = 8.dp).size(16.dp), strokeWidth = 2.dp)
        }
        Switch(
            checked = state != null && state in 1..3,
            onCheckedChange = onToggle,
            enabled = canToggle,
            modifier = Modifier.semantics { contentDescription = label }
        )
    }
    if (canSync) {
        Text(stringResource(R.string.humidifier_sync_hint), fontSize = 12.sp, color = Color.DarkGray)
        TextButton(onClick = { showConfirmation = true }) {
            Text(stringResource(R.string.humidifier_sync_action))
        }
    } else if (pending == null && busy == false && state != null && state in 0..3) {
        Text(stringResource(R.string.humidifier_estimated), fontSize = 12.sp, color = Color.DarkGray)
    }
    if (error != null) {
        Text(stringResource(error), fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
    }

    if (canSync && showConfirmation) {
        AlertDialog(
            onDismissRequest = { showConfirmation = false },
            title = { Text(stringResource(R.string.humidifier_sync_title)) },
            text = { Text(stringResource(R.string.humidifier_sync_confirm_text)) },
            dismissButton = {
                TextButton(onClick = { showConfirmation = false }) { Text(stringResource(R.string.cancel)) }
            },
            confirmButton = {
                TextButton(onClick = {
                    showConfirmation = false
                    onSynchronize()
                }) { Text(stringResource(R.string.humidifier_confirm_off)) }
            }
        )
    }
}

@Composable
internal fun ActuatorRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, state: Boolean?,
                        enabled: Boolean, pending: Boolean?, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = Color(0xFF1976D2))
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(label, fontWeight = FontWeight.SemiBold)
            if (pending != null) Text("Solicitud pendiente", fontSize = 12.sp)
            else if (state == null) Text("Estado desconocido", fontSize = 12.sp)
        }
        Switch(checked = state == true, onCheckedChange = onChange, enabled = enabled,
            modifier = Modifier.semantics { contentDescription = label })
    }
}

@Preview(showBackground = true, widthDp = 320, heightDp = 640)
@Preview(showBackground = true, widthDp = 411, heightDp = 891)
@Composable
private fun MainScreenPreview() = PreviewState(available = true)

@Preview(showBackground = true, widthDp = 411, heightDp = 891)
@Composable
private fun MainScreenUnavailablePreview() = PreviewState(available = false)

@Preview(showBackground = true, widthDp = 411, heightDp = 950)
@Composable
private fun HumidifierUnsyncedPreview() = PreviewState(true, humidifierState = -1)

@Preview(showBackground = true, widthDp = 411, heightDp = 950)
@Composable
private fun HumidifierSyncingPreview() =
    PreviewState(true, humidifierState = -1, pending = HumidifierOperation.SYNC)

@Preview(showBackground = true, widthDp = 411, heightDp = 950)
@Composable
private fun HumidifierActivePreview() = PreviewState(true, humidifierState = 1)

@Preview(showBackground = true, widthDp = 411, heightDp = 891)
@Composable
private fun MainScreenAtardecerPreview() = PreviewState(available = true, theme = AppTheme.ATARDECER)

@Composable
private fun PreviewState(
    available: Boolean, theme: AppTheme = AppTheme.SELVA,
    humidifierState: Int? = 0.takeIf { available }, pending: HumidifierOperation? = null
) {
    MaterialTheme {
        MainScreenContent(
            plantImage = R.drawable.planta, plantName = "Planta",
            pet = Pet.GUSANO, mood = (if (available) MoistureState.GOOD_MOISTURE else MoistureState.NO_PLANT).toPetMood(),
            theme = theme, activeColor = if (available) ColorGoodMoisture else ColorVerdeAlegre,
            humidity = 65f.takeIf { available },
            stateText = if (available) "Humedad adecuada" else "Sin lecturas", subtitle = "Humedad del suelo",
            temperature = 26.4f.takeIf { available }, ambientHumidity = 55f.takeIf { available }, offline = false,
            pump = false, pumpEnabled = available, pumpPending = null,
            humidifierState = humidifierState, humidifierBusy = false,
            humidifierPending = pending, warning = if (available) null else "Sensor de suelo no disponible.", message = null,
            onScan = {}, onPump = {}, onHumidifier = {}, onDiagnose = {}
        )
    }
}
