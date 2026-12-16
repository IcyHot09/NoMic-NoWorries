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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.audio.StreamSessionState
import com.example.model.StreamStatus
import com.example.ui.components.QrScannerOverlay
import com.example.ui.screens.ConsoleScreen
import com.example.ui.screens.HardwareSheetContent
import com.example.ui.screens.PcLinkSheetContent
import com.example.ui.theme.NoMicNoWorriesTheme
import com.example.ui.theme.ObsidianChassis
import com.example.ui.theme.RackPanelDark
import com.example.viewmodel.ConsoleViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class ActiveSheet {
    NONE,
    HARDWARE,
    PC_LINK
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            NoMicNoWorriesTheme {
                NoMicNoWorriesApp(onShutdownApp = { finishAndRemoveTask() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoMicNoWorriesApp(
    onShutdownApp: () -> Unit,
    viewModel: ConsoleViewModel = viewModel()
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val config by viewModel.config.collectAsStateWithLifecycle()
    val probe by viewModel.probe.collectAsStateWithLifecycle()
    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
    val discoveredPcs by viewModel.discoveredPcs.collectAsStateWithLifecycle()
    val pingResult by viewModel.pingResult.collectAsStateWithLifecycle()
    val userBanner by viewModel.userBanner.collectAsStateWithLifecycle()

    var activeSheet by rememberSaveable { mutableStateOf(ActiveSheet.NONE) }
    var showQrScanner by rememberSaveable { mutableStateOf(false) }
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
                snackbarHostState.showSnackbar("Mic permission required.")
            }
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            activeSheet = ActiveSheet.NONE
            showQrScanner = true
        } else {
            scope.launch {
                snackbarHostState.showSnackbar("Camera permission needed to scan PC QR code.")
            }
        }
    }

    fun openQrScanner() {
        val hasCam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (hasCam) {
            activeSheet = ActiveSheet.NONE
            showQrScanner = true
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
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

    // Automatically suspend live meter scanning when screen turns off or app backgrounds
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    StreamSessionState.setUiForegrounded(true)
                    viewModel.onUiForegroundChanged(true)
                    hasMicPermission = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                    viewModel.reprobeHardware()
                }
                Lifecycle.Event.ON_STOP -> {
                    StreamSessionState.setUiForegrounded(false)
                    viewModel.onUiForegroundChanged(false)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val autoShutdownEvent by StreamSessionState.autoShutdownEvents.collectAsStateWithLifecycle()
    val launchTimestamp = remember { System.currentTimeMillis() }

    LaunchedEffect(autoShutdownEvent) {
        if (autoShutdownEvent > launchTimestamp) {
            onShutdownApp()
        }
    }

    LaunchedEffect(telemetry.status, config.autoShutdownMinutes) {
        if (telemetry.status == StreamStatus.STANDBY && config.autoShutdownMinutes > 0) {
            delay(config.autoShutdownMinutes * 60_000L)
            onShutdownApp()
        }
    }

    LaunchedEffect(userBanner) {
        userBanner?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearUserBanner()
        }
    }

    fun copyToClipboard(text: String, confirmation: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("NoMic NoWorries", text))
        scope.launch { snackbarHostState.showSnackbar(confirmation) }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = ObsidianChassis,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        ConsoleScreen(
            config = config,
            probe = probe,
            telemetry = telemetry,
            discoveredPcCount = discoveredPcs.size,
            metersFlow = viewModel.meters,
            hasMicPermission = hasMicPermission,
            onRequestMicPermission = { requestRequiredPermissions(startImmediately = false) },
            onOpenAppSettings = {
                context.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null)
                    )
                )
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
            onResetClipLeds = viewModel::resetClipLeds,
            onCopyText = ::copyToClipboard,
            onOpenHardwareSheet = { activeSheet = ActiveSheet.HARDWARE },
            onOpenPcLinkSheet = {
                viewModel.refreshLanDiscovery()
                activeSheet = ActiveSheet.PC_LINK
            },
            modifier = Modifier.padding(innerPadding)
        )
    }

    if (activeSheet != ActiveSheet.NONE) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { activeSheet = ActiveSheet.NONE },
            sheetState = sheetState,
            containerColor = RackPanelDark
        ) {
            when (activeSheet) {
                ActiveSheet.HARDWARE -> HardwareSheetContent(
                    config = config,
                    probe = probe,
                    telemetry = telemetry,
                    onReprobe = viewModel::reprobeHardware,
                    onSelectAudioSource = viewModel::selectAudioSource,
                    onSelectChannelMode = viewModel::selectChannelMode,
                    onSelectPrimaryMic = viewModel::selectPrimaryMicChoice,
                    onSelectPreampGainDb = viewModel::selectPreampGainDb,
                    onToggleAutoLevel = viewModel::toggleAutoLevelBoost,
                    onSelectPhoneDspMode = viewModel::selectPhoneDspMode,
                    onSelectSampleRate = viewModel::selectSampleRate,
                    onSelectBitDepth = viewModel::selectBitDepth,
                    onSelectSamplesPerPacket = viewModel::selectSamplesPerPacket,
                    onSelectInputDevice = viewModel::selectPreferredInputDevice,
                    onSelectAutoShutdownMinutes = viewModel::selectAutoShutdownMinutes
                )
                ActiveSheet.PC_LINK -> {
                    PcLinkSheetContent(
                        config = config,
                        probe = probe,
                        discoveredPcs = discoveredPcs,
                        pingResult = pingResult,
                        onScanQrClick = ::openQrScanner,
                        onRefreshDiscovery = viewModel::refreshLanDiscovery,
                        onToggleAutoConnect = viewModel::toggleAutoConnectPaired,
                        onPairAndConnectPc = { pc ->
                            viewModel.pairAndConnectPc(pc, startIfPermitted = true)
                            activeSheet = ActiveSheet.NONE
                        },
                        onConnectPairedPc = { paired ->
                            viewModel.connectPairedPc(paired)
                            activeSheet = ActiveSheet.NONE
                        },
                        onRemovePairedPc = viewModel::removePairedPc,
                        onUpdateNetwork = viewModel::updateNetworkTarget,
                        onSavePreset = viewModel::saveHostPreset,
                        onApplyPreset = viewModel::applyHostPreset,
                        onDeletePreset = viewModel::deleteHostPreset,
                        onTestUdpPing = viewModel::sendUdpDiagnosticPing,
                        onCopyText = ::copyToClipboard
                    )
                }
                ActiveSheet.NONE -> Unit
            }
        }
    }

    if (showQrScanner) {
        QrScannerOverlay(
            onQrScanned = { raw ->
                showQrScanner = false
                viewModel.handleScannedQr(raw)
            },
            onDismiss = { showQrScanner = false }
        )
    }
}
