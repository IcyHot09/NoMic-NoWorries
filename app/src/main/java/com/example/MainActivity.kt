package com.example

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.audio.StreamSessionState
import com.example.model.StreamStatus
import com.example.ui.screens.ConsoleScreen
import com.example.ui.screens.MicArrayScreen
import com.example.ui.screens.PcLinkScreen
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.ObsidianChassis
import com.example.ui.theme.RackPanelDark
import com.example.ui.theme.RawMicLinkTheme
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SignalEmeraldDark
import com.example.viewmodel.ConsoleViewModel
import kotlinx.coroutines.launch

private enum class ConsoleTab(
    val routeId: String,
    val labelRes: Int,
    val filledIcon: ImageVector,
    val outlinedIcon: ImageVector
) {
    CONSOLE("console", R.string.nav_console, Icons.Filled.GraphicEq, Icons.Outlined.GraphicEq),
    MIC_ARRAY("mic_array", R.string.nav_mic_array, Icons.Filled.Tune, Icons.Outlined.Tune),
    PC_LINK("pc_link", R.string.nav_pc_link, Icons.Filled.Computer, Icons.Outlined.Computer)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RawMicLinkTheme {
                RawMicLinkApp()
            }
        }
    }
}

@Composable
private fun RawMicLinkApp(
    viewModel: ConsoleViewModel = viewModel()
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val config by viewModel.config.collectAsStateWithLifecycle()
    val probe by viewModel.probe.collectAsStateWithLifecycle()
    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
    val pingResult by viewModel.pingResult.collectAsStateWithLifecycle()
    val userBanner by viewModel.userBanner.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(ConsoleTab.CONSOLE) }
    var startAfterPermission by remember { mutableStateOf(false) }

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        hasMicPermission = micGranted
        if (micGranted) {
            viewModel.reprobeHardware()
            if (startAfterPermission) {
                startAfterPermission = false
                viewModel.startStream()
            }
        } else {
            startAfterPermission = false
            scope.launch {
                snackbarHostState.showSnackbar("Microphone permission is required to stream audio.")
            }
        }
    }

    fun requestRequiredPermissions(startImmediately: Boolean) {
        startAfterPermission = startImmediately
        val needed = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permissionLauncher.launch(needed.toTypedArray())
    }

    // Automatically suspend UI meter scanning when screen turns off or app backgrounds
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    StreamSessionState.setUiForegrounded(true)
                    hasMicPermission = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                    viewModel.reprobeHardware()
                }
                Lifecycle.Event.ON_STOP -> {
                    StreamSessionState.setUiForegrounded(false)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Return to Console tab on system back from secondary tabs
    BackHandler(enabled = currentTab != ConsoleTab.CONSOLE) {
        currentTab = ConsoleTab.CONSOLE
    }

    LaunchedEffect(userBanner) {
        userBanner?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearUserBanner()
        }
    }

    fun copyToClipboard(text: String, confirmation: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("RawMic Link", text))
        scope.launch { snackbarHostState.showSnackbar(confirmation) }
    }

    fun shareScriptFile() {
        val uri = viewModel.createExportScriptUri()
        if (uri == null) {
            scope.launch { snackbarHostState.showSnackbar("Could not prepare rawmic_pc_studio.py for export.") }
            return
        }
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/x-python"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "rawmic_pc_studio.py — RawMic Link PC DSP Receiver")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(shareIntent, "Export rawmic_pc_studio.py to PC"))
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 680.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = ObsidianChassis,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useNavRail) {
                    NavigationBar(containerColor = RackPanelDark) {
                        ConsoleTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.filledIcon else tab.outlinedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(tab.labelRes),
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = SignalEmerald,
                                    selectedTextColor = SignalEmerald,
                                    indicatorColor = SignalEmeraldDark,
                                    unselectedIconColor = InkSecondary,
                                    unselectedTextColor = InkSecondary
                                ),
                                modifier = Modifier.testTag("nav_${tab.routeId}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail) {
                    NavigationRail(containerColor = RackPanelDark) {
                        ConsoleTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.filledIcon else tab.outlinedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(tab.labelRes),
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = SignalEmerald,
                                    selectedTextColor = SignalEmerald,
                                    indicatorColor = SignalEmeraldDark,
                                    unselectedIconColor = InkSecondary,
                                    unselectedTextColor = InkSecondary
                                ),
                                modifier = Modifier.testTag("rail_${tab.routeId}")
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    when (currentTab) {
                        ConsoleTab.CONSOLE -> ConsoleScreen(
                            config = config,
                            probe = probe,
                            telemetry = telemetry,
                            hasMicPermission = hasMicPermission,
                            onRequestMicPermission = { requestRequiredPermissions(startImmediately = false) },
                            onOpenAppSettings = {
                                val settingsIntent = Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", context.packageName, null)
                                )
                                context.startActivity(settingsIntent)
                            },
                            onToggleStream = {
                                if (telemetry.status == StreamStatus.STREAMING ||
                                    telemetry.status == StreamStatus.STARTING
                                ) {
                                    viewModel.stopStream()
                                } else if (!hasMicPermission) {
                                    requestRequiredPermissions(startImmediately = true)
                                } else {
                                    viewModel.startStream()
                                }
                            },
                            onSelectOutputMode = viewModel::selectOutputMode,
                            onApplyPreset = viewModel::applyHostPreset,
                            onResetClipLeds = viewModel::resetClipLeds,
                            onCopyText = ::copyToClipboard,
                            onNavigateToPcLink = { currentTab = ConsoleTab.PC_LINK }
                        )

                        ConsoleTab.MIC_ARRAY -> MicArrayScreen(
                            config = config,
                            probe = probe,
                            onReprobe = viewModel::reprobeHardware,
                            onSelectAudioSource = viewModel::selectAudioSource,
                            onSelectChannelMode = viewModel::selectChannelMode,
                            onSelectSampleRate = viewModel::selectSampleRate,
                            onSelectBitDepth = viewModel::selectBitDepth,
                            onSelectSamplesPerPacket = viewModel::selectSamplesPerPacket,
                            onSelectInputDevice = viewModel::selectPreferredInputDevice
                        )

                        ConsoleTab.PC_LINK -> {
                            val script = remember(config) { viewModel.generatePcScript() }
                            PcLinkScreen(
                                config = config,
                                probe = probe,
                                pingResult = pingResult,
                                pythonScript = script,
                                onUpdateNetwork = viewModel::updateNetworkTarget,
                                onSavePreset = viewModel::saveHostPreset,
                                onApplyPreset = viewModel::applyHostPreset,
                                onDeletePreset = viewModel::deleteHostPreset,
                                onTestUdpPing = viewModel::sendUdpDiagnosticPing,
                                onCopyText = ::copyToClipboard,
                                onExportScriptFile = ::shareScriptFile
                            )
                        }
                    }
                }
            }
        }
    }
}
