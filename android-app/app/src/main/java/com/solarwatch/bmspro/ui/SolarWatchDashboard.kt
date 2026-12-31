package com.solarwatch.bmspro.ui

import android.app.Activity
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.solarwatch.bmspro.alarm.AlarmPlaybackState
import com.solarwatch.bmspro.alarm.LowBatteryAlarmConfig
import com.solarwatch.bmspro.alarm.LowBatteryAlarmState
import com.solarwatch.bmspro.data.offline.DurableQueueStats
import com.solarwatch.bmspro.protocol.AndroidBmsParamSpec
import com.solarwatch.bmspro.protocol.AndroidBmsParameterCatalog
import com.solarwatch.bmspro.protocol.AndroidConfigCategory
import com.solarwatch.bmspro.protocol.AndroidParamDataType
import com.solarwatch.bmspro.protocol.JkProtocolVersion
import com.solarwatch.bmspro.safety.Chemistry
import com.solarwatch.bmspro.safety.SafetyCheckResult
import com.solarwatch.bmspro.safety.SafetyEngine
import com.solarwatch.bmspro.service.RemoteFirebaseMonitorService
import com.solarwatch.bmspro.sync.GoogleSignInHelper
import com.solarwatch.bmspro.sync.GoogleSignInResult
import com.solarwatch.bmspro.sync.RemoteCommandRecord
import com.solarwatch.bmspro.sync.RemoteDashboardSnapshot
import com.solarwatch.bmspro.sync.RemoteFirebaseDashboardRepository
import com.solarwatch.bmspro.sync.RemoteFreshnessEvaluator
import com.solarwatch.bmspro.sync.RemoteGatewayDevice
import com.solarwatch.bmspro.ui.components.BatteryHealthCard
import com.solarwatch.bmspro.ui.components.BatteryHealthEvaluator
import com.solarwatch.bmspro.ui.components.DigitalClockCard
import com.solarwatch.bmspro.ui.components.EnergyFlowSchematicCard
import com.solarwatch.bmspro.ui.components.FirebaseUsagePanel
import com.solarwatch.bmspro.ui.components.FuturisticVerticalBattery
import com.solarwatch.bmspro.ui.components.InteractiveTelemetryGraphsCard
import com.solarwatch.bmspro.ui.components.LiveDataHealthCard
import com.solarwatch.bmspro.ui.components.LiveDataHealthEvaluator
import com.solarwatch.bmspro.ui.components.PremiumSocGauge
import com.solarwatch.bmspro.ui.components.ThemeSettingsCard
import com.solarwatch.bmspro.ui.components.UpdateAvailableBanner
import com.solarwatch.bmspro.ui.components.UpdateCenterCard
import com.solarwatch.bmspro.update.AppUpdateCoordinator
import com.solarwatch.bmspro.ui.theme.ClockPreferences
import com.solarwatch.bmspro.ui.theme.GigaPowerThemeId
import com.solarwatch.bmspro.ui.theme.GigaPowerThemes
import com.solarwatch.bmspro.ui.theme.GraphPreferences
import com.solarwatch.bmspro.ui.theme.LocalGigaPowerPalette
import com.solarwatch.bmspro.ui.theme.UiPreferencesRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class RemoteDashboardTab(val label: String, val fullTitle: String, val group: String) {
    OVERVIEW("Overview", "Overview", "Monitor"),
    CELLS("Cells", "Cell Matrix", "Monitor"),
    HISTORY("History", "History & Exports", "Monitor"),
    CONTROLS("Controls", "Controls", "Control"),
    CONFIG("Config", "Configuration", "Control"),
    CONNECTION("Connect", "Connection", "System"),
    GATEWAY("Gateway", "Gateway & Cloud", "System"),
    USAGE("Usage", "Firebase Usage", "System"),
    ALARMS("Alarms", "Alarm Settings", "System")
}

private val PRIMARY_BOTTOM_TABS = listOf(
    RemoteDashboardTab.OVERVIEW,
    RemoteDashboardTab.CELLS,
    RemoteDashboardTab.HISTORY,
    RemoteDashboardTab.CONTROLS,
    RemoteDashboardTab.CONFIG
)

@Composable
fun SolarWatchDashboardRoot(
    remoteRepo: RemoteFirebaseDashboardRepository,
    updateCoordinator: AppUpdateCoordinator? = null,
    openUpdateCenterSignal: Int = 0,
    onShareDiagnosticReport: (String) -> Unit,
    onCopyDiagnosticReport: (String) -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onPickAlarmSound: () -> Unit,
    onOpenSoundSettings: () -> Unit,
    onRequestIgnoreBatteryOptimizations: () -> Unit = {},
    onOpenBatterySettings: () -> Unit = {},
    onRequestInstallPermission: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val resolvedUpdater = remember(context, updateCoordinator) {
        updateCoordinator ?: AppUpdateCoordinator.getInstance(context)
    }
    val updateState by resolvedUpdater.state.collectAsState()
    val snap by remoteRepo.snapshot.collectAsState()
    val alarmManager = remoteRepo.alarmManager
    val alarmConfig by alarmManager.config.collectAsState()
    val alarmState by alarmManager.state.collectAsState()
    val alarmPlayback by alarmManager.playbackState.collectAsState()
    val selectedSoundTitle by alarmManager.selectedSoundTitle.collectAsState()
    val alarmSyncMessage by alarmManager.lastSyncMessage.collectAsState()
    val monitorServiceRunning by RemoteFirebaseMonitorService.isRunning.collectAsState()

    val uiPrefs = remember(context) { UiPreferencesRepository(context) }
    var activeThemeId by remember { mutableStateOf(uiPrefs.loadThemeId()) }
    var clockConfig by remember { mutableStateOf(uiPrefs.loadClockPreferences()) }
    var graphConfig by remember { mutableStateOf(uiPrefs.loadGraphPreferences()) }
    var activeTab by remember {
        mutableStateOf(
            if (openUpdateCenterSignal > 0) RemoteDashboardTab.CONFIG else RemoteDashboardTab.OVERVIEW
        )
    }
    LaunchedEffect(openUpdateCenterSignal) {
        if (openUpdateCenterSignal > 0) {
            activeTab = RemoteDashboardTab.CONFIG
        }
    }
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    var nowWallMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var autoStartBoot by remember { mutableStateOf(alarmManager.isAutoStartOnBootEnabled()) }
    val batteryExempt = remember(nowWallMs / 5000L) {
        RemoteFirebaseMonitorService.isBatteryOptimizationExempt(context)
    }
    val oemGuidance = remember(batteryExempt) {
        RemoteFirebaseMonitorService.oemBackgroundGuidance(context)
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(1000L)
            nowWallMs = System.currentTimeMillis()
        }
    }

    // Close drawer first or navigate back to Overview before exiting.
    BackHandler(enabled = drawerState.isOpen || activeTab != RemoteDashboardTab.OVERVIEW) {
        if (drawerState.isOpen) {
            scope.launch { drawerState.close() }
        } else {
            activeTab = RemoteDashboardTab.OVERVIEW
        }
    }

    val palette = GigaPowerThemes.paletteFor(activeThemeId)
    val view = LocalView.current
    SideEffect {
        val window = generateSequence(view.context) { ctx ->
            if (ctx is ContextWrapper) ctx.baseContext else null
        }.filterIsInstance<Activity>().firstOrNull()?.window
        if (window != null) {
            window.statusBarColor = palette.surface.toArgb()
            window.navigationBarColor = palette.surface.toArgb()
            val insets = WindowCompat.getInsetsController(window, view)
            insets.isAppearanceLightStatusBars = !palette.isDark
            insets.isAppearanceLightNavigationBars = !palette.isDark
        }
    }

    val serverNowMs = nowWallMs + snap.rtdbServerOffsetMs
    val gatewayHealth = snap.gatewayHealth(serverNowMs)
    val freshness = snap.freshness(serverNowMs)

    CompositionLocalProvider(LocalGigaPowerPalette provides palette) {
        MaterialTheme(colorScheme = palette.toMaterialColorScheme()) {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ModalDrawerSheet(
                        drawerContainerColor = palette.surface,
                        drawerContentColor = palette.textPrimary
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "GIGAPOWERBMS",
                                color = palette.textPrimary,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 16.sp,
                                modifier = Modifier.padding(horizontal = 10.dp)
                            )
                            Text(
                                text = "Remote Firebase Client · No Direct BLE",
                                color = palette.accent,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
                            )
                            HorizontalDivider(color = palette.border, modifier = Modifier.padding(vertical = 6.dp))

                            listOf("Monitor", "Control", "System").forEach { groupName ->
                                Text(
                                    text = groupName.uppercase(Locale.US),
                                    color = palette.textMuted,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 10.sp,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                                )
                                RemoteDashboardTab.entries.filter { it.group == groupName }.forEach { tab ->
                                    val icon = when (tab) {
                                        RemoteDashboardTab.OVERVIEW -> Icons.Rounded.Dashboard
                                        RemoteDashboardTab.CELLS -> Icons.Rounded.GridView
                                        RemoteDashboardTab.HISTORY -> Icons.Rounded.History
                                        RemoteDashboardTab.CONTROLS -> Icons.Rounded.PowerSettingsNew
                                        RemoteDashboardTab.CONFIG -> Icons.Rounded.Settings
                                        RemoteDashboardTab.CONNECTION -> Icons.Rounded.Wifi
                                        RemoteDashboardTab.GATEWAY -> Icons.Rounded.Router
                                        RemoteDashboardTab.USAGE -> Icons.Rounded.Analytics
                                        RemoteDashboardTab.ALARMS -> Icons.Rounded.NotificationsActive
                                    }
                                    NavigationDrawerItem(
                                        label = { Text(tab.fullTitle, fontSize = 13.sp, maxLines = 1) },
                                        icon = { Icon(icon, contentDescription = tab.fullTitle, modifier = Modifier.size(18.dp)) },
                                        selected = activeTab == tab,
                                        onClick = {
                                            activeTab = tab
                                            scope.launch { drawerState.close() }
                                        }
                                    )
                                }
                            }

                            NavigationDrawerItem(
                                label = { Text("App Updates & About", fontSize = 13.sp, maxLines = 1) },
                                icon = {
                                    Icon(
                                        Icons.Rounded.SystemUpdate,
                                        contentDescription = "App Updates & About",
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                selected = false,
                                onClick = {
                                    activeTab = RemoteDashboardTab.CONFIG
                                    scope.launch { drawerState.close() }
                                }
                            )
                        }
                    }
                }
            ) {
                Scaffold(
                    containerColor = palette.canvas,
                    topBar = {
                        RemoteDashboardHeader(
                            snap = snap,
                            sectionTitle = activeTab.fullTitle,
                            gatewayOnline = gatewayHealth.isOnline,
                            gatewayLabel = gatewayHealth.label,
                            freshness = freshness,
                            alarmPlaying = alarmPlayback.isPlaying,
                            onOpenDrawer = { scope.launch { drawerState.open() } },
                            onStopAlarm = {
                                alarmManager.stopActiveAlarm(snap.selectedDeviceId, markAcknowledged = true)
                            }
                        )
                    },
                    bottomBar = {
                        NavigationBar(
                            containerColor = palette.surface,
                            contentColor = palette.textPrimary
                        ) {
                            PRIMARY_BOTTOM_TABS.forEach { tab ->
                                val icon = when (tab) {
                                    RemoteDashboardTab.OVERVIEW -> Icons.Rounded.Dashboard
                                    RemoteDashboardTab.CELLS -> Icons.Rounded.GridView
                                    RemoteDashboardTab.HISTORY -> Icons.Rounded.History
                                    RemoteDashboardTab.CONTROLS -> Icons.Rounded.PowerSettingsNew
                                    else -> Icons.Rounded.Settings
                                }
                                NavigationBarItem(
                                    selected = activeTab == tab,
                                    onClick = { activeTab = tab },
                                    icon = { Icon(icon, contentDescription = tab.fullTitle, modifier = Modifier.size(20.dp)) },
                                    label = { Text(tab.label, fontSize = 9.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                                )
                            }
                            val secondarySelected = activeTab !in PRIMARY_BOTTOM_TABS
                            NavigationBarItem(
                                selected = secondarySelected,
                                onClick = { scope.launch { drawerState.open() } },
                                icon = { Icon(Icons.Rounded.MoreHoriz, contentDescription = "More sections", modifier = Modifier.size(20.dp)) },
                                label = { Text("More", fontSize = 9.sp, maxLines = 1, softWrap = false) }
                            )
                        }
                    }
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(palette.canvas)
                            .padding(innerPadding)
                    ) {
                        val scrollState = rememberScrollState()
                        LaunchedEffect(activeTab) {
                            scrollState.scrollTo(0)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(scrollState)
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (alarmPlayback.isPlaying) {
                                ActiveAlarmBanner(
                                    playback = alarmPlayback,
                                    onStop = {
                                        alarmManager.stopActiveAlarm(snap.selectedDeviceId, markAcknowledged = true)
                                    }
                                )
                            }

                            if (updateState.shouldShowBanner && activeTab != RemoteDashboardTab.CONFIG) {
                                UpdateAvailableBanner(
                                    state = updateState,
                                    onUpdateNow = {
                                        resolvedUpdater.startDownloadAndInstall(onRequestInstallPermission)
                                    },
                                    onOpenDetails = { activeTab = RemoteDashboardTab.CONFIG },
                                    onDismiss = { resolvedUpdater.dismissBannerForCurrentRelease() }
                                )
                            }

                            when (activeTab) {
                                RemoteDashboardTab.OVERVIEW -> {
                                    DashboardTabContent(
                                        snap = snap,
                                        serverNowMs = serverNowMs,
                                        clockConfig = clockConfig,
                                        graphConfig = graphConfig,
                                        alarmConfig = alarmConfig,
                                        alarmState = alarmState,
                                        alarmPlayback = alarmPlayback,
                                        selectedSoundTitle = selectedSoundTitle,
                                        onUpdateGraph = { next ->
                                            graphConfig = next
                                            uiPrefs.saveGraphPreferences(next)
                                        },
                                        onSignIn = {
                                            scope.launch {
                                                remoteRepo.setAuthBusy(true)
                                                when (val res = GoogleSignInHelper.signInWithGoogle(context)) {
                                                    is GoogleSignInResult.Success -> remoteRepo.setAuthBusy(false)
                                                    is GoogleSignInResult.Cancelled -> remoteRepo.setAuthBusy(false)
                                                    is GoogleSignInResult.Error -> remoteRepo.setAuthBusy(false, res.message)
                                                }
                                            }
                                        },
                                        onSignOut = {
                                            scope.launch {
                                                remoteRepo.setAuthBusy(true)
                                                GoogleSignInHelper.signOut(context)
                                                remoteRepo.setAuthBusy(false)
                                            }
                                        },
                                        onRefreshAuth = { remoteRepo.refreshAuthVerification() },
                                        onRefreshDevices = { remoteRepo.refreshDiscoveryAndHistory() },
                                        onRefreshHistory = { remoteRepo.loadHistoryNow() },
                                        onSelectDevice = { id, name -> remoteRepo.selectGatewayDevice(id, name) },
                                        onOpenAlarmSettings = { activeTab = RemoteDashboardTab.ALARMS },
                                        onTestAlarm = {
                                            alarmManager.startTestAlarmSound(
                                                deviceId = snap.selectedDeviceId,
                                                currentSocPercent = snap.latestTelemetry?.socPercent?.roundToInt(),
                                                packVoltageV = snap.latestTelemetry?.packVoltageV
                                            )
                                        },
                                        onStopAlarm = {
                                            alarmManager.stopActiveAlarm(snap.selectedDeviceId, markAcknowledged = true)
                                        }
                                    )
                                }

                                RemoteDashboardTab.CELLS -> {
                                    CellMatrixTab(snap = snap, serverNowMs = serverNowMs)
                                }

                                RemoteDashboardTab.HISTORY -> {
                                    HistoryAndExportsTab(
                                        snap = snap,
                                        serverNowMs = serverNowMs,
                                        graphConfig = graphConfig,
                                        onUpdateGraph = { next ->
                                            graphConfig = next
                                            uiPrefs.saveGraphPreferences(next)
                                        },
                                        onRefreshHistory = { remoteRepo.loadHistoryNow() },
                                        onShareExport = onShareDiagnosticReport,
                                        onCopyExport = onCopyDiagnosticReport
                                    )
                                }

                                RemoteDashboardTab.CONTROLS -> {
                                    RemoteControlsTab(
                                        snap = snap,
                                        gatewayOnline = gatewayHealth.isOnline,
                                        onDispatchCommand = { paramId, targetName, prevVal, nextVal ->
                                            remoteRepo.submitRemoteCommand(paramId, targetName, prevVal, nextVal)
                                        }
                                    )
                                }

                                RemoteDashboardTab.CONFIG -> {
                                    UpdateCenterCard(
                                        state = updateState,
                                        onCheckNow = { resolvedUpdater.checkForUpdates(manual = true) },
                                        onUpdateNow = { resolvedUpdater.startDownloadAndInstall(onRequestInstallPermission) },
                                        onRetryInstall = { resolvedUpdater.retryInstallIfReady(onRequestInstallPermission) },
                                        onCancelDownload = { resolvedUpdater.cancelDownload() },
                                        onGrantInstallPermission = onRequestInstallPermission,
                                        onToggleAutoCheck = { enabled -> resolvedUpdater.setAutoCheckEnabled(enabled) },
                                        onRunBuild4Diagnostic = { resolvedUpdater.runBuild4Diagnostic() },
                                        onClearDiagnostic = { resolvedUpdater.clearDiagnosticReport() }
                                    )
                                    RemoteConfigControlTab(
                                        snap = snap,
                                        gatewayOnline = gatewayHealth.isOnline,
                                        onDispatchCommand = { paramId, targetName, prevVal, nextVal ->
                                            remoteRepo.submitRemoteCommand(paramId, targetName, prevVal, nextVal)
                                        }
                                    )
                                    ThemeSettingsCard(
                                        activeThemeId = activeThemeId,
                                        clockConfig = clockConfig,
                                        onSelectTheme = { next ->
                                            activeThemeId = next
                                            uiPrefs.saveThemeId(next)
                                        },
                                        onUpdateClock = { next ->
                                            clockConfig = next
                                            uiPrefs.saveClockPreferences(next)
                                        }
                                    )
                                }

                                RemoteDashboardTab.CONNECTION -> {
                                    ConnectionTab(
                                        snap = snap,
                                        serverNowMs = serverNowMs,
                                        onSignIn = {
                                            scope.launch {
                                                remoteRepo.setAuthBusy(true)
                                                when (val res = GoogleSignInHelper.signInWithGoogle(context)) {
                                                    is GoogleSignInResult.Success -> remoteRepo.setAuthBusy(false)
                                                    is GoogleSignInResult.Cancelled -> remoteRepo.setAuthBusy(false)
                                                    is GoogleSignInResult.Error -> remoteRepo.setAuthBusy(false, res.message)
                                                }
                                            }
                                        },
                                        onSignOut = {
                                            scope.launch {
                                                remoteRepo.setAuthBusy(true)
                                                GoogleSignInHelper.signOut(context)
                                                remoteRepo.setAuthBusy(false)
                                            }
                                        },
                                        onRefreshAuth = { remoteRepo.refreshAuthVerification() },
                                        onRefreshDevices = { remoteRepo.refreshDiscoveryAndHistory() },
                                        onSelectDevice = { id, name -> remoteRepo.selectGatewayDevice(id, name) }
                                    )
                                }

                                RemoteDashboardTab.GATEWAY -> {
                                    GatewayMonitorTab(
                                        snap = snap,
                                        serverNowMs = serverNowMs,
                                        activeThemeId = activeThemeId,
                                        clockConfig = clockConfig,
                                        onSelectTheme = { next ->
                                            activeThemeId = next
                                            uiPrefs.saveThemeId(next)
                                        },
                                        onUpdateClock = { next ->
                                            clockConfig = next
                                            uiPrefs.saveClockPreferences(next)
                                        },
                                        onRefreshGateway = { remoteRepo.refreshDiscoveryAndHistory() }
                                    )
                                    DiagnosticsTab(
                                        snap = snap,
                                        serverNowMs = serverNowMs,
                                        monitorServiceRunning = monitorServiceRunning,
                                        batteryExempt = batteryExempt,
                                        autoStartBoot = autoStartBoot,
                                        reportText = remember(snap, serverNowMs / 5000L, monitorServiceRunning, batteryExempt, autoStartBoot) {
                                            remoteRepo.buildDiagnosticReport()
                                        },
                                        onShare = onShareDiagnosticReport,
                                        onCopy = onCopyDiagnosticReport
                                    )
                                }

                                RemoteDashboardTab.USAGE -> {
                                    FirebaseUsagePanel(
                                        usageTracker = remoteRepo.usageTracker,
                                        queueStats = DurableQueueStats()
                                    )
                                }

                                RemoteDashboardTab.ALARMS -> {
                                    AlarmSettingsTab(
                                        alarmConfig = alarmConfig,
                                        alarmState = alarmState,
                                        alarmPlayback = alarmPlayback,
                                        selectedSoundTitle = selectedSoundTitle,
                                        alarmSyncMessage = alarmSyncMessage,
                                        volumeInfo = alarmManager.resolveAlarmVolumeInfo(),
                                        hasNotifPermission = alarmManager.hasNotificationPermission(),
                                        monitorServiceRunning = monitorServiceRunning,
                                        batteryExempt = batteryExempt,
                                        autoStartBoot = autoStartBoot,
                                        fcmStatusMessage = snap.fcmStatusMessage,
                                        oemBackgroundGuidance = oemGuidance,
                                        onSaveAlarmConfig = { next ->
                                            val saved = alarmManager.saveConfig(snap.selectedDeviceId, next)
                                            snap.selectedDeviceId?.let { id ->
                                                remoteRepo.syncLowBatteryAlarmConfig(id, saved)
                                            }
                                        },
                                        onPickAlarmSound = onPickAlarmSound,
                                        onTestAlarm = {
                                            alarmManager.startTestAlarmSound(
                                                deviceId = snap.selectedDeviceId,
                                                currentSocPercent = snap.latestTelemetry?.socPercent?.roundToInt(),
                                                packVoltageV = snap.latestTelemetry?.packVoltageV
                                            )
                                        },
                                        onStopAlarm = {
                                            alarmManager.stopActiveAlarm(snap.selectedDeviceId, markAcknowledged = true)
                                        },
                                        onOpenSoundSettings = onOpenSoundSettings,
                                        onRequestNotificationPermission = onRequestNotificationPermission,
                                        onOpenNotificationSettings = onOpenNotificationSettings,
                                        onOpenAppSettings = onOpenAppSettings,
                                        onToggleAutoStartOnBoot = { enabled ->
                                            alarmManager.setAutoStartOnBootEnabled(enabled)
                                            autoStartBoot = enabled
                                        },
                                        onEnsureMonitorService = {
                                            RemoteFirebaseMonitorService.ensureStarted(context)
                                        },
                                        onRequestIgnoreBatteryOptimizations = onRequestIgnoreBatteryOptimizations,
                                        onOpenBatterySettings = onOpenBatterySettings
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteDashboardHeader(
    snap: RemoteDashboardSnapshot,
    sectionTitle: String,
    gatewayOnline: Boolean,
    gatewayLabel: String,
    freshness: com.solarwatch.bmspro.sync.RemoteFreshnessInfo,
    alarmPlaying: Boolean,
    onOpenDrawer: () -> Unit,
    onStopAlarm: () -> Unit
) {
    val p = LocalGigaPowerPalette.current
    val cloudColor = when {
        !snap.auth.signedIn || !snap.auth.emailVerified -> p.warning
        snap.rtdbConnected -> p.positive
        snap.firestoreStatus == "Connected" || snap.firestoreStatus == "Fallback Active" -> p.accent
        else -> p.danger
    }
    val cloudLabel = when {
        !snap.auth.signedIn -> "AUTH REQUIRED"
        !snap.auth.emailVerified -> "VERIFY EMAIL"
        snap.rtdbConnected -> "FIREBASE LIVE"
        snap.firestoreStatus == "Fallback Active" -> "FIRESTORE"
        else -> "CLOUD OFFLINE"
    }
    val gwColor = if (gatewayOnline) p.positive else p.danger
    val freshColor = when (freshness.state) {
        TelemetryFreshnessState.LIVE_DATA -> p.positive
        TelemetryFreshnessState.STALE -> p.warning
        TelemetryFreshnessState.WAITING -> p.accent
        TelemetryFreshnessState.DISCONNECTED -> p.textMuted
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(p.surface)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onOpenDrawer) {
                Icon(Icons.Rounded.Menu, contentDescription = "Open navigation menu", tint = p.textPrimary)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = sectionTitle,
                    color = p.textPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append("GIGAPOWERBMS · Remote Cloud")
                        snap.selectedDeviceName?.takeIf { it.isNotBlank() }?.let {
                            append(" · ")
                            append(it)
                        }
                    },
                    color = p.textMuted,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (alarmPlaying) {
                Button(
                    onClick = onStopAlarm,
                    colors = ButtonDefaults.buttonColors(containerColor = p.danger, contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Rounded.NotificationsOff, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("STOP", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                }
            } else {
                Icon(
                    imageVector = if (snap.rtdbConnected) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                    contentDescription = cloudLabel,
                    tint = cloudColor,
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusChip(text = cloudLabel, color = cloudColor)
            StatusChip(text = gatewayLabel, color = gwColor)
            StatusChip(text = freshness.state.badgeLabel, color = freshColor)
        }
        HorizontalDivider(color = p.border)
    }
}

@Composable
private fun ActiveAlarmBanner(
    playback: AlarmPlaybackState,
    onStop: () -> Unit
) {
    val p = LocalGigaPowerPalette.current
    Card(
        colors = CardDefaults.cardColors(containerColor = p.danger.copy(alpha = 0.16f)),
        border = BorderStroke(1.5.dp, p.danger)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.NotificationsActive, contentDescription = null, tint = p.danger)
                Column {
                    Text(
                        text = if (playback.isTest) "TESTING ALARM SOUND" else "LOW BATTERY SOC ALARM",
                        color = p.danger,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp
                    )
                    Text(
                        text = playback.statusMessage,
                        color = p.textPrimary,
                        fontSize = 10.sp,
                        maxLines = 2
                    )
                }
            }
            Button(
                onClick = onStop,
                colors = ButtonDefaults.buttonColors(containerColor = p.danger, contentColor = Color.White),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text("Stop Alarm", fontWeight = FontWeight.Bold, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun DashboardTabContent(
    snap: RemoteDashboardSnapshot,
    serverNowMs: Long,
    clockConfig: ClockPreferences,
    graphConfig: GraphPreferences,
    alarmConfig: LowBatteryAlarmConfig,
    alarmState: LowBatteryAlarmState,
    alarmPlayback: AlarmPlaybackState,
    selectedSoundTitle: String,
    onUpdateGraph: (GraphPreferences) -> Unit,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onRefreshAuth: () -> Unit,
    onRefreshDevices: () -> Unit,
    onRefreshHistory: () -> Unit,
    onSelectDevice: (String, String?) -> Unit,
    onOpenAlarmSettings: () -> Unit,
    onTestAlarm: () -> Unit,
    onStopAlarm: () -> Unit
) {
    val p = LocalGigaPowerPalette.current
    val gw = snap.gatewayHealth(serverNowMs)
    val fresh = snap.freshness(serverNowMs)
    val telemetry = snap.latestTelemetry
    val socInt = telemetry?.socPercent?.roundToInt()?.coerceIn(0, 100)
    val currentA = telemetry?.packCurrentA
    val isCharging = (currentA ?: 0.0) > 0.15
    val isDischarging = (currentA ?: 0.0) < -0.15
    val hasFault = (telemetry?.alarmCount ?: 0) > 0
    val cycleDisplay = snap.cycleDisplay(serverNowMs)

    // 1. Account & Remote Gateway Selector (Zero Bluetooth controls)
    RemoteGatewayConnectionCard(
        snap = snap,
        serverNowMs = serverNowMs,
        onSignIn = onSignIn,
        onSignOut = onSignOut,
        onRefreshAuth = onRefreshAuth,
        onRefreshDevices = onRefreshDevices,
        onSelectDevice = onSelectDevice
    )

    // 2. Digital Clock Widget
    DigitalClockCard(config = clockConfig, nowWallMs = serverNowMs)

    // 3. Hero SOC Section — FuturisticVerticalBattery IMMEDIATELY LEFT of PremiumSocGauge
    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, if (hasFault) p.danger else p.border)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(p.surface, p.inset.copy(alpha = 0.85f))
                    )
                )
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "STATE OF CHARGE",
                        color = p.textPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        letterSpacing = 1.0.sp
                    )
                    Text(
                        text = "${fresh.label}${telemetry?.source?.let { " · $it" } ?: ""}",
                        color = when (fresh.state) {
                            TelemetryFreshnessState.LIVE_DATA -> p.positive
                            TelemetryFreshnessState.STALE -> p.warning
                            else -> p.textMuted
                        },
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp
                    )
                }
                StatusChip(
                    text = when {
                        hasFault -> "${telemetry?.alarmCount} FAULT"
                        isCharging -> "CHARGING"
                        isDischarging -> "DISCHARGING"
                        socInt != null -> "STANDBY"
                        else -> "WAITING"
                    },
                    color = when {
                        hasFault -> p.danger
                        isCharging -> p.positive
                        isDischarging -> p.accent
                        else -> p.textMuted
                    }
                )
            }

            // Side-by-side horizontal row: Vertical Battery LEFT, Circular SOC Gauge RIGHT
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                FuturisticVerticalBattery(
                    socPercent = socInt,
                    isCharging = isCharging,
                    isDischarging = isDischarging,
                    hasProtectionFault = hasFault
                )
                val gaugeOffline = !gw.isOnline ||
                    fresh.state == com.solarwatch.bmspro.ui.TelemetryFreshnessState.DISCONNECTED
                val gaugeStale = !gaugeOffline &&
                    fresh.state == com.solarwatch.bmspro.ui.TelemetryFreshnessState.STALE
                PremiumSocGauge(
                    socPercent = socInt,
                    socText = socInt?.let { "$it%" } ?: "--%",
                    litSegments = socInt?.let { ((it + 5) / 10).coerceIn(0, 10) } ?: 0,
                    statusLabel = when {
                        socInt == null -> "NO DATA"
                        gaugeOffline -> "OFFLINE"
                        gaugeStale -> "STALE"
                        hasFault -> "FAULT"
                        isCharging -> "CHARGING"
                        isDischarging -> "DISCHARGE"
                        else -> "IDLE"
                    },
                    hasProtectionFault = hasFault,
                    isCharging = isCharging,
                    isDischarging = isDischarging,
                    isOffline = gaugeOffline,
                    isStale = gaugeStale
                )
            }

            // Live Primary Telemetry KPI Grid
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "VOLTAGE",
                    value = telemetry?.let { String.format(Locale.US, "%.2f V", it.packVoltageV) } ?: "-- V",
                    accent = p.accent2
                )
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "CURRENT",
                    value = telemetry?.let {
                        val sign = if (it.packCurrentA > 0) "+" else ""
                        String.format(Locale.US, "%s%.2f A", sign, it.packCurrentA)
                    } ?: "-- A",
                    accent = if (isCharging) p.positive else if (isDischarging) p.accent else p.textPrimary
                )
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "POWER",
                    value = telemetry?.let { String.format(Locale.US, "%.0f W", abs(it.packPowerW)) } ?: "-- W",
                    accent = p.accent
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "REMAIN / CAP",
                    value = if (telemetry?.remainingCapacityAh != null) {
                        val nom = telemetry.nominalCapacityAh?.roundToInt()?.let { "/${it}Ah" } ?: "Ah"
                        String.format(Locale.US, "%.1f%s", telemetry.remainingCapacityAh, nom)
                    } else "--",
                    accent = p.textPrimary
                )
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "SOH",
                    value = telemetry?.sohPercent?.let { "${it.roundToInt()}%" } ?: "--%",
                    accent = p.positive
                )
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "CELL SPREAD",
                    value = telemetry?.cellDiffMv?.let { "${it.roundToInt()} mV" } ?: "-- mV",
                    accent = if ((telemetry?.cellDiffMv ?: 0.0) > 50.0) p.warning else p.positive
                )
            }
        }
    }

    // 4. Live Energy Flow Schematic + Physical Cycle Count
    EnergyFlowSchematicCard(
        socPercent = socInt,
        socText = socInt?.let { "$it%" } ?: "--%",
        packPowerText = telemetry?.let { String.format(Locale.US, "%.0f W", abs(it.packPowerW)) } ?: "-- W",
        packCurrentA = currentA,
        chargeMosfetOn = telemetry?.chargeMosfetOn,
        dischargeMosfetOn = telemetry?.dischargeMosfetOn,
        mosfetTempText = telemetry?.mosfetTempC?.let { String.format(Locale.US, "%.1f °C", it) } ?: "-- °C",
        cycleValueText = cycleDisplay.valueText,
        cycleStatusLabel = when (cycleDisplay.statusKind) {
            BatteryCycleStatusKind.ACTUAL_LIVE -> "Actual"
            BatteryCycleStatusKind.LAST_KNOWN -> "Last known"
            BatteryCycleStatusKind.COMMUNICATION_FAILURE -> "Comm fail"
            BatteryCycleStatusKind.UNAVAILABLE -> "Unavailable"
        }
    )

    // 5. Compact Audible SOC Alarm Strip
    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, if (alarmState.triggered && !alarmState.acknowledged) p.danger else p.border),
        modifier = Modifier.clickable { onOpenAlarmSettings() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (alarmConfig.enabled) {
                        "SOC Alarm Active · <= ${alarmConfig.thresholdSoc}% (re-arm > ${alarmConfig.rearmAboveSoc}%)"
                    } else {
                        "SOC Alarm Disabled"
                    },
                    color = if (alarmConfig.enabled) p.textPrimary else p.textMuted,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp
                )
                Text(
                    text = "Sound: $selectedSoundTitle · Tap to configure",
                    color = p.textMuted,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (alarmPlayback.isPlaying) {
                Button(
                    onClick = onStopAlarm,
                    colors = ButtonDefaults.buttonColors(containerColor = p.danger, contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) { Text("Stop", fontSize = 10.sp) }
            } else {
                OutlinedButton(
                    onClick = onTestAlarm,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) { Text("Test", fontSize = 10.sp) }
            }
        }
    }

    // 6. Temperatures & MOSFET Status Card
    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, p.border)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Thermal & Protection Status",
                color = p.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "MOSFET",
                    value = telemetry?.mosfetTempC?.let { String.format(Locale.US, "%.1f°C", it) } ?: "--",
                    accent = p.warning
                )
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "TEMP 1",
                    value = telemetry?.batteryTemp1C?.let { String.format(Locale.US, "%.1f°C", it) } ?: "--",
                    accent = p.positive
                )
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "TEMP 2",
                    value = telemetry?.batteryTemp2C?.let { String.format(Locale.US, "%.1f°C", it) } ?: "--",
                    accent = p.accent
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "CHG MOS",
                    value = when (telemetry?.chargeMosfetOn) { true -> "ON"; false -> "OFF"; null -> "--" },
                    accent = if (telemetry?.chargeMosfetOn == true) p.positive else p.danger
                )
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "DSG MOS",
                    value = when (telemetry?.dischargeMosfetOn) { true -> "ON"; false -> "OFF"; null -> "--" },
                    accent = if (telemetry?.dischargeMosfetOn == true) p.accent else p.danger
                )
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "BALANCER",
                    value = when (telemetry?.isBalancingActive) {
                        true -> telemetry.balancingCurrentA?.let { String.format(Locale.US, "%.2fA", it) } ?: "ACTIVE"
                        false -> if (telemetry.balancerEnabled == true) "ARMED" else "OFF"
                        null -> "--"
                    },
                    accent = if (telemetry?.isBalancingActive == true) p.warning else p.textMuted
                )
            }
            if (telemetry != null) {
                Text(
                    text = "Gateway BMS link: ${gw.bmsLinkLabel} · Cycle count source: ${cycleDisplay.sourceCaption} (${cycleDisplay.statusLabel})",
                    color = p.textMuted,
                    fontSize = 10.sp
                )
            }
        }
    }

    // 6a. Live Data Health Monitor (event-driven, genuine gateway/BMS/Firebase state)
    val recentTelemetryEvents = remember(snap.selectedDeviceId) {
        mutableStateListOf<Long>()
    }
    LaunchedEffect(snap.selectedDeviceId, snap.packetsReceivedSession, telemetry?.updatedAtMs) {
        val eventTs = telemetry?.updatedAtMs?.takeIf { it > 0L } ?: return@LaunchedEffect
        if (recentTelemetryEvents.lastOrNull() != eventTs) {
            recentTelemetryEvents.add(eventTs)
            val cutoff = serverNowMs - LiveDataHealthEvaluator.DEFAULT_FREQUENCY_WINDOW_MS
            recentTelemetryEvents.removeAll { it < cutoff }
            while (recentTelemetryEvents.size > 60) {
                recentTelemetryEvents.removeAt(0)
            }
        }
    }
    val liveHealth = remember(
        snap,
        serverNowMs,
        recentTelemetryEvents.size,
        recentTelemetryEvents.lastOrNull(),
        gw,
        fresh
    ) {
        LiveDataHealthEvaluator.evaluate(
            snap = snap,
            serverNowMs = serverNowMs,
            recentTelemetryEventTimestampsMs = recentTelemetryEvents.toList(),
            gatewayHealth = gw,
            freshness = fresh
        )
    }
    LiveDataHealthCard(assessment = liveHealth)

    // 6b. Battery Health & Cell Balance Monitor (genuine 8S telemetry & configured BMS thresholds)
    val healthAssessment = remember(
        telemetry,
        snap.activeConfig,
        gw.isOnline,
        fresh.state,
        isCharging,
        isDischarging
    ) {
        BatteryHealthEvaluator.evaluate(
            telemetry = telemetry,
            activeConfig = snap.activeConfig,
            gatewayOnline = gw.isOnline,
            freshnessState = fresh.state,
            isCharging = isCharging,
            isDischarging = isDischarging
        )
    }
    BatteryHealthCard(assessment = healthAssessment)

    // 7. Individual Cell Voltages Grid
    val cells = snap.cellCards(serverNowMs)
    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, p.border)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Cell Voltages (${telemetry?.cellVoltagesV?.size ?: 0}S)",
                    color = p.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
                Text(
                    text = "Min ${telemetry?.cellMinV?.let { String.format(Locale.US, "%.3fV", it) } ?: "--"} · Max ${telemetry?.cellMaxV?.let { String.format(Locale.US, "%.3fV", it) } ?: "--"}",
                    color = p.textMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp
                )
            }
            cells.chunked(2).forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pair.forEach { cell ->
                        val borderColor = when {
                            cell.isHighest -> p.positive
                            cell.isLowest -> p.warning
                            cell.isBalancing -> p.accent
                            else -> p.border
                        }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .background(p.inset, RoundedCornerShape(8.dp))
                                .border(1.dp, borderColor, RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "C${cell.cellNumber}",
                                color = p.textMuted,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            )
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = cell.voltageText,
                                    color = p.textPrimary,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp
                                )
                                Text(
                                    text = cell.deltaText,
                                    color = when {
                                        cell.isHighest -> p.positive
                                        cell.isLowest -> p.warning
                                        else -> p.textMuted
                                    },
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 9.sp
                                )
                            }
                        }
                    }
                    if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }

    // 8. Interactive Live Graphs (Firestore History + Live RTDB Stream)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (snap.isLoadingHistory) {
            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
            Spacer(modifier = Modifier.width(6.dp))
        }
        TextButton(onClick = onRefreshHistory) {
            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("Refresh Cloud History", fontSize = 11.sp)
        }
    }
    InteractiveTelemetryGraphsCard(
        samples = snap.historySamples,
        preferences = graphConfig,
        onUpdatePreferences = onUpdateGraph,
        nowWallMs = serverNowMs
    )
}

@Composable
private fun RemoteGatewayConnectionCard(
    snap: RemoteDashboardSnapshot,
    serverNowMs: Long,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onRefreshAuth: () -> Unit,
    onRefreshDevices: () -> Unit,
    onSelectDevice: (String, String?) -> Unit
) {
    val p = LocalGigaPowerPalette.current
    val gw = snap.gatewayHealth(serverNowMs)
    var showManualId by remember { mutableStateOf(false) }
    var manualIdInput by remember { mutableStateOf(snap.selectedDeviceId.orEmpty()) }

    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, p.border)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!snap.auth.signedIn) {
                Text(
                    text = "Connect to Your Existing Gateway",
                    color = p.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                Text(
                    text = "This app is a remote cloud dashboard client. Sign in with the same verified Google account used on your Android Gateway phone to view live JK BMS telemetry from Firebase.",
                    color = p.textMuted,
                    fontSize = 11.sp
                )
                if (!snap.auth.error.isNullOrBlank()) {
                    Text(snap.auth.error, color = p.danger, fontSize = 11.sp)
                }
                Button(
                    onClick = onSignIn,
                    enabled = !snap.auth.isBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (snap.auth.isBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text("Sign In with Google")
                }
                return@Column
            }

            if (!snap.auth.emailVerified) {
                Text(
                    text = "Verified Account Required",
                    color = p.warning,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
                Text(
                    text = "Signed in as ${snap.auth.email ?: snap.auth.uid}, but Firebase security rules require a verified email address.",
                    color = p.textMuted,
                    fontSize = 11.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onRefreshAuth, modifier = Modifier.weight(1f)) { Text("Refresh") }
                    OutlinedButton(onClick = onSignOut, modifier = Modifier.weight(1f)) { Text("Sign Out") }
                }
                return@Column
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Remote Gateway Link",
                        color = p.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Text(
                        text = snap.auth.email ?: snap.auth.uid ?: "",
                        color = p.textMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onRefreshDevices) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh gateways", tint = p.accent)
                }
                TextButton(onClick = onSignOut) {
                    Text("Sign Out", fontSize = 11.sp, color = p.textMuted)
                }
            }

            // Discovered gateway BMS devices
            if (snap.isDiscoveringDevices) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Text("Discovering gateway BMS devices...", color = p.textMuted, fontSize = 11.sp)
                }
            } else if (snap.discoveredDevices.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    snap.discoveredDevices.forEach { dev: RemoteGatewayDevice ->
                        val selected = dev.deviceId == snap.selectedDeviceId
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectDevice(dev.deviceId, dev.deviceName) },
                            label = {
                                Text(
                                    text = "${dev.deviceName} (${dev.cellCount}S)",
                                    fontSize = 10.sp,
                                    maxLines = 1
                                )
                            }
                        )
                    }
                }
            } else {
                Text(
                    text = "No gateway devices discovered yet for this account. Ensure your gateway phone has uploaded at least once, or enter its device ID below.",
                    color = p.textMuted,
                    fontSize = 10.sp
                )
            }

            // Compact gateway status strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(p.inset, RoundedCornerShape(8.dp))
                    .border(1.dp, p.border, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = gw.bmsLinkLabel,
                        color = if (gw.isBmsConnected) p.positive else p.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp
                    )
                    Text(
                        text = "Last telemetry: ${formatCloudTime(snap.latestTelemetry?.updatedAtMs)} · Rate: ${String.format(Locale.US, "%.1f", snap.streamHz)} Hz",
                        color = p.textMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp
                    )
                }
                TextButton(onClick = { showManualId = !showManualId }) {
                    Text(if (showManualId) "Hide ID" else "Device ID", fontSize = 10.sp)
                }
            }

            if (showManualId) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = manualIdInput,
                        onValueChange = { manualIdInput = it },
                        label = { Text("Gateway Device ID", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            if (manualIdInput.isNotBlank()) {
                                onSelectDevice(manualIdInput.trim(), manualIdInput.trim())
                                showManualId = false
                            }
                        }
                    ) { Text("Load", fontSize = 11.sp) }
                }
            }

            if (!snap.lastError.isNullOrBlank()) {
                Text(snap.lastError, color = p.danger, fontSize = 10.sp)
            }
        }
    }
}

@Composable
private fun RemoteConfigControlTab(
    snap: RemoteDashboardSnapshot,
    gatewayOnline: Boolean,
    onDispatchCommand: suspend (paramId: String, targetName: String, prevVal: String, nextVal: String) -> Result<String>
) {
    val p = LocalGigaPowerPalette.current
    val scope = rememberCoroutineScope()
    var selectedCategory by remember { mutableStateOf(AndroidConfigCategory.VOLTAGE) }
    var editingSpec by remember { mutableStateOf<AndroidBmsParamSpec?>(null) }
    var editInput by remember { mutableStateOf("") }
    var validationError by remember { mutableStateOf<String?>(null) }
    var warningBanner by remember { mutableStateOf<String?>(null) }
    var pendingMosfetToggle by remember { mutableStateOf<Triple<String, String, Boolean>?>(null) }
    var cutoffConfirmText by remember { mutableStateOf("") }

    val activeParams = snap.activeConfig?.parameters.orEmpty()
    val chemistry = when (snap.activeConfig?.chemistry?.uppercase(Locale.US)) {
        "NCM" -> Chemistry.NCM
        "LTO" -> Chemistry.LTO
        else -> Chemistry.LFP
    }
    val canSend = snap.auth.signedIn && snap.auth.emailVerified && !snap.selectedDeviceId.isNullOrBlank() && gatewayOnline && !snap.commandDispatchBusy

    // Remote Architecture Status Header
    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, if (gatewayOnline) p.accent else p.warning)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Remote Config & Control",
                    color = p.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                StatusChip(
                    text = if (gatewayOnline) "GATEWAY READY" else "GATEWAY OFFLINE",
                    color = if (gatewayOnline) p.positive else p.danger
                )
            }
            Text(
                text = "Commands are queued securely in Firebase for your existing Android Gateway phone to execute on the JK BMS and verify via physical read-back.",
                color = p.textMuted,
                fontSize = 11.sp
            )
            if (!snap.lastCommandMessage.isNullOrBlank()) {
                Text(
                    text = snap.lastCommandMessage,
                    color = p.accent,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                )
            }
        }
    }

    // Remote MOSFET Quick Controls
    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, p.border)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Remote MOSFET & Balancer Switches",
                color = p.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
            val t = snap.latestTelemetry
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RemoteSwitchTile(
                    modifier = Modifier.weight(1f),
                    label = "CHARGE",
                    isOn = t?.chargeMosfetOn,
                    enabled = canSend,
                    accent = p.positive,
                    onClick = {
                        val nextOn = !(t?.chargeMosfetOn ?: true)
                        pendingMosfetToggle = Triple("charge_mosfet", "Charge MOSFET", nextOn)
                        cutoffConfirmText = ""
                    }
                )
                RemoteSwitchTile(
                    modifier = Modifier.weight(1f),
                    label = "DISCHARGE",
                    isOn = t?.dischargeMosfetOn,
                    enabled = canSend,
                    accent = p.accent,
                    onClick = {
                        val nextOn = !(t?.dischargeMosfetOn ?: true)
                        pendingMosfetToggle = Triple("discharge_mosfet", "Discharge MOSFET", nextOn)
                        cutoffConfirmText = ""
                    }
                )
                RemoteSwitchTile(
                    modifier = Modifier.weight(1f),
                    label = "BALANCER",
                    isOn = t?.balancerEnabled,
                    enabled = canSend,
                    accent = p.warning,
                    onClick = {
                        val nextOn = !(t?.balancerEnabled ?: false)
                        scope.launch {
                            onDispatchCommand(
                                "balancer_enabled",
                                "Active Balancer",
                                (t?.balancerEnabled ?: false).toString(),
                                nextOn.toString()
                            )
                        }
                    }
                )
            }
        }
    }

    // Parameter Categories
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        AndroidConfigCategory.entries.forEach { cat ->
            FilterChip(
                selected = selectedCategory == cat,
                onClick = { selectedCategory = cat },
                label = { Text(cat.label, fontSize = 10.sp) }
            )
        }
    }

    val paramsInCat = AndroidBmsParameterCatalog.ALL_PARAMS.filter { it.category == selectedCategory }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        paramsInCat.forEach { spec ->
            val currentVal = activeParams[spec.id] ?: "--"
            Card(
                colors = CardDefaults.cardColors(containerColor = p.surface),
                border = BorderStroke(1.dp, if (spec.criticalSafety) p.warning.copy(alpha = 0.55f) else p.border)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(spec.name, color = p.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        Text(spec.description, color = p.textMuted, fontSize = 10.sp)
                        Text(
                            text = "Cloud value: $currentVal ${if (currentVal != "--") spec.unit else ""}".trim(),
                            color = p.accent,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp
                        )
                    }
                    if (!spec.readOnly) {
                        OutlinedButton(
                            onClick = {
                                editingSpec = spec
                                editInput = if (currentVal == "--") "" else currentVal
                                validationError = null
                                warningBanner = null
                            },
                            enabled = canSend,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("Edit", fontSize = 11.sp)
                        }
                    } else {
                        StatusChip("READ ONLY", p.textMuted)
                    }
                }
            }
        }
    }

    // Recent Remote Command Queue Status
    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, p.border)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Remote Command Queue (${snap.remoteCommands.size})",
                color = p.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
            if (snap.remoteCommands.isEmpty()) {
                Text(
                    text = "No remote commands queued yet. Changes are never marked successful until the gateway verifies physical JK BMS read-back.",
                    color = p.textMuted,
                    fontSize = 11.sp
                )
            } else {
                snap.remoteCommands.take(10).forEach { cmd: RemoteCommandRecord ->
                    val statusColor = when {
                        RemoteFreshnessEvaluator.isCommandConfirmedSuccess(cmd.status, cmd.verifiedValue) -> p.positive
                        cmd.status == "rejected" || cmd.status == "failed_offline" || cmd.status == "expired" -> p.danger
                        else -> p.warning
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(p.inset, RoundedCornerShape(8.dp))
                            .border(1.dp, p.border, RoundedCornerShape(8.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${cmd.paramId} → ${cmd.requestedValue}",
                                color = p.textPrimary,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp
                            )
                            StatusChip(RemoteFreshnessEvaluator.commandStatusLabel(cmd.status), statusColor)
                        }
                        Text(
                            text = buildString {
                                append(cmd.commandId)
                                cmd.verifiedValue?.let { append(" · Readback: $it") }
                                cmd.errorMessage?.let { append(" · $it") }
                            },
                            color = p.textMuted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp
                        )
                    }
                }
            }
        }
    }

    // Parameter Edit Dialog
    editingSpec?.let { spec ->
        AlertDialog(
            onDismissRequest = { editingSpec = null },
            title = { Text("Remote Edit: ${spec.name}", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(spec.description, fontSize = 11.sp)
                    if (spec.dataType == AndroidParamDataType.BOOLEAN) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = editInput == "true", onClick = { editInput = "true" }, label = { Text("ON") })
                            FilterChip(selected = editInput == "false", onClick = { editInput = "false" }, label = { Text("OFF") })
                        }
                    } else if (spec.dataType == AndroidParamDataType.ENUM) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            spec.enumOptions.forEach { opt ->
                                FilterChip(
                                    selected = editInput.equals(opt, ignoreCase = true),
                                    onClick = { editInput = opt },
                                    label = { Text(opt, fontSize = 10.sp) }
                                )
                            }
                        }
                    } else {
                        OutlinedTextField(
                            value = editInput,
                            onValueChange = {
                                editInput = it
                                validationError = null
                            },
                            label = { Text("Value (${spec.unit})") },
                            singleLine = true
                        )
                    }
                    validationError?.let { Text(it, color = p.danger, fontSize = 11.sp) }
                    warningBanner?.let { Text(it, color = p.warning, fontSize = 11.sp) }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val check = SafetyEngine.validateParameterWrite(
                            spec = spec,
                            rawNextValue = editInput,
                            currentValues = activeParams,
                            chemistry = chemistry,
                            protocolVersion = JkProtocolVersion.JK02_32S
                        )
                        when (check) {
                            is SafetyCheckResult.Blocked -> {
                                validationError = check.reason
                            }
                            is SafetyCheckResult.Warning, SafetyCheckResult.Valid -> {
                                if (check is SafetyCheckResult.Warning) warningBanner = check.message
                                val prev = activeParams[spec.id] ?: ""
                                val nextVal = editInput.trim()
                                editingSpec = null
                                scope.launch {
                                    onDispatchCommand(spec.id, spec.name, prev, nextVal)
                                }
                            }
                        }
                    }
                ) { Text("Queue Command") }
            },
            dismissButton = {
                TextButton(onClick = { editingSpec = null }) { Text("Cancel") }
            }
        )
    }

    // MOSFET Safety Confirmation Dialog
    pendingMosfetToggle?.let { (paramId, name, nextOn) ->
        val requiresTypedConfirm = !nextOn
        AlertDialog(
            onDismissRequest = { pendingMosfetToggle = null },
            title = { Text("Confirm Remote $name", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (nextOn) {
                            "Send an authenticated command to turn $name ON via your gateway phone?"
                        } else {
                            "Warning: Disabling $name interrupts battery current flow! Type CONFIRM OFF below to queue this remote command."
                        },
                        fontSize = 12.sp
                    )
                    if (requiresTypedConfirm) {
                        OutlinedTextField(
                            value = cutoffConfirmText,
                            onValueChange = { cutoffConfirmText = it },
                            label = { Text("Type CONFIRM OFF") },
                            singleLine = true
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingMosfetToggle = null
                        scope.launch {
                            onDispatchCommand(paramId, name, (!nextOn).toString(), nextOn.toString())
                        }
                    },
                    enabled = !requiresTypedConfirm || cutoffConfirmText.trim().equals("CONFIRM OFF", ignoreCase = true),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (nextOn) p.positive else p.danger,
                        contentColor = Color.White
                    )
                ) {
                    Text(if (nextOn) "Send ON" else "Send OFF")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingMosfetToggle = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun GatewayMonitorTab(
    snap: RemoteDashboardSnapshot,
    serverNowMs: Long,
    activeThemeId: GigaPowerThemeId,
    clockConfig: ClockPreferences,
    onSelectTheme: (GigaPowerThemeId) -> Unit,
    onUpdateClock: (ClockPreferences) -> Unit,
    onRefreshGateway: () -> Unit
) {
    val p = LocalGigaPowerPalette.current
    val gw = snap.gatewayHealth(serverNowMs)
    val fresh = snap.freshness(serverNowMs)

    // 1. Remote Gateway Monitor (Read-only telemetry monitor — no Start/Stop Gateway!)
    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, p.border)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Existing Gateway Monitor",
                    color = p.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                IconButton(onClick = onRefreshGateway) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = p.accent)
                }
            }
            Text(
                text = "Monitoring your separate Android Gateway mobile phone via Firebase. This dashboard never acts as a Bluetooth gateway.",
                color = p.textMuted,
                fontSize = 11.sp
            )
            DiagRow("Gateway Device ID", snap.selectedDeviceId ?: "None selected")
            DiagRow("Gateway Status", gw.label)
            DiagRow("Gateway-Reported BMS", gw.bmsLinkLabel)
            DiagRow("Last Heartbeat", formatCloudTime(snap.gatewayStatus?.updatedAtMs))
            DiagRow("Last Telemetry Packet", formatCloudTime(snap.latestTelemetry?.updatedAtMs))
            DiagRow("Telemetry Freshness", fresh.label)
            DiagRow("Stream Frequency", "${String.format(Locale.US, "%.2f", snap.streamHz)} Hz")
            DiagRow("Session Packets", snap.packetsReceivedSession.toString())
            DiagRow("Active Cloud Source", snap.latestTelemetry?.source ?: "Waiting")
            DiagRow("Sync / Cloud Error", snap.lastError ?: "None")
        }
    }

    // 2. All 4 Themes + Digital Clock Settings
    ThemeSettingsCard(
        activeThemeId = activeThemeId,
        clockConfig = clockConfig,
        onSelectTheme = onSelectTheme,
        onUpdateClock = onUpdateClock
    )
}

@Composable
private fun AlarmSettingsTab(
    alarmConfig: LowBatteryAlarmConfig,
    alarmState: LowBatteryAlarmState,
    alarmPlayback: AlarmPlaybackState,
    selectedSoundTitle: String,
    alarmSyncMessage: String,
    volumeInfo: com.solarwatch.bmspro.alarm.AlarmVolumeInfo,
    hasNotifPermission: Boolean,
    monitorServiceRunning: Boolean,
    batteryExempt: Boolean,
    autoStartBoot: Boolean,
    fcmStatusMessage: String,
    oemBackgroundGuidance: String,
    onSaveAlarmConfig: (LowBatteryAlarmConfig) -> Unit,
    onPickAlarmSound: () -> Unit,
    onTestAlarm: () -> Unit,
    onStopAlarm: () -> Unit,
    onOpenSoundSettings: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onToggleAutoStartOnBoot: (Boolean) -> Unit,
    onEnsureMonitorService: () -> Unit,
    onRequestIgnoreBatteryOptimizations: () -> Unit,
    onOpenBatterySettings: () -> Unit
) {
    val p = LocalGigaPowerPalette.current

    // Dedicated Native Android Audible SOC Alarm Settings Tab
    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, if (alarmPlayback.isPlaying) p.danger else p.border)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Audible Low-Battery SOC Alarm",
                        color = p.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                    Text(
                        text = "Uses phone alarm stream (USAGE_ALARM) on fresh live gateway telemetry.",
                        color = p.textMuted,
                        fontSize = 10.sp
                    )
                }
                Switch(
                    checked = alarmConfig.enabled,
                    onCheckedChange = { onSaveAlarmConfig(alarmConfig.copy(enabled = it)) }
                )
            }

            // Threshold & Re-arm steppers
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Trigger SOC <= ${alarmConfig.thresholdSoc}%", color = p.textPrimary, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = {
                            val next = (alarmConfig.thresholdSoc - 1).coerceIn(1, 99)
                            onSaveAlarmConfig(alarmConfig.copy(thresholdSoc = next, rearmAboveSoc = maxOf(next, alarmConfig.rearmAboveSoc)))
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                    ) { Text("-") }
                    OutlinedButton(
                        onClick = {
                            val next = (alarmConfig.thresholdSoc + 1).coerceIn(1, 99)
                            onSaveAlarmConfig(alarmConfig.copy(thresholdSoc = next, rearmAboveSoc = maxOf(next, alarmConfig.rearmAboveSoc)))
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                    ) { Text("+") }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Re-arm SOC > ${alarmConfig.rearmAboveSoc}%", color = p.textPrimary, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = {
                            val next = (alarmConfig.rearmAboveSoc - 1).coerceIn(alarmConfig.thresholdSoc, 100)
                            onSaveAlarmConfig(alarmConfig.copy(rearmAboveSoc = next))
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                    ) { Text("-") }
                    OutlinedButton(
                        onClick = {
                            val next = (alarmConfig.rearmAboveSoc + 1).coerceIn(alarmConfig.thresholdSoc, 100)
                            onSaveAlarmConfig(alarmConfig.copy(rearmAboveSoc = next))
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                    ) { Text("+") }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Audible Sound", color = p.textPrimary, fontSize = 12.sp)
                Switch(checked = alarmConfig.soundEnabled, onCheckedChange = { onSaveAlarmConfig(alarmConfig.copy(soundEnabled = it)) })
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Vibration Alert", color = p.textPrimary, fontSize = 12.sp)
                Switch(checked = alarmConfig.vibrationEnabled, onCheckedChange = { onSaveAlarmConfig(alarmConfig.copy(vibrationEnabled = it)) })
            }

            // Native Android Alarm Sound Picker
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(p.inset, RoundedCornerShape(10.dp))
                    .border(1.dp, p.border, RoundedCornerShape(10.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Rounded.VolumeUp, contentDescription = null, tint = p.accent, modifier = Modifier.size(18.dp))
                    Text("Alarm Sound Selection", color = p.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                }
                Text(
                    text = "Selected: $selectedSoundTitle",
                    color = p.accent,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onPickAlarmSound, modifier = Modifier.weight(1f)) {
                        Text("Choose Sound", fontSize = 11.sp)
                    }
                    if (alarmPlayback.isPlaying) {
                        Button(
                            onClick = onStopAlarm,
                            colors = ButtonDefaults.buttonColors(containerColor = p.danger, contentColor = Color.White),
                            modifier = Modifier.weight(1f)
                        ) { Text("Stop Alarm", fontSize = 11.sp) }
                    } else {
                        OutlinedButton(onClick = onTestAlarm, modifier = Modifier.weight(1f)) {
                            Text("Test Alarm", fontSize = 11.sp)
                        }
                    }
                }
                Text(
                    text = volumeInfo.guidanceText,
                    color = if (volumeInfo.isMutedOrZero || volumeInfo.dndActive) p.warning else p.textMuted,
                    fontSize = 10.sp
                )
                Text(
                    text = "Status: ${alarmPlayback.statusMessage} · Threshold Sync: $alarmSyncMessage",
                    color = p.textMuted,
                    fontSize = 9.sp
                )
            }

            if (alarmState.lastTriggeredAtMs > 0L) {
                Text(
                    text = "Last triggered: ${formatCloudTime(alarmState.lastTriggeredAtMs)} at ${alarmState.lastTriggeredSoc ?: "--"}%${if (alarmState.acknowledged) " (acknowledged)" else ""}",
                    color = p.textMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                )
            }

            // Always-On Background Firebase & Push Alarm Continuity Controls
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(p.inset, RoundedCornerShape(10.dp))
                    .border(1.dp, if (monitorServiceRunning && batteryExempt) p.positive.copy(alpha = 0.5f) else p.border, RoundedCornerShape(10.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Background Alarm Continuity",
                            color = p.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp
                        )
                        Text(
                            text = if (monitorServiceRunning) "Foreground Monitor: ACTIVE" else "Foreground Monitor: INACTIVE",
                            color = if (monitorServiceRunning) p.positive else p.warning,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp
                        )
                    }
                    if (!monitorServiceRunning) {
                        OutlinedButton(
                            onClick = onEnsureMonitorService,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                        ) { Text("Start", fontSize = 10.sp) }
                    }
                }
                Text(
                    text = "FCM Cloud Wakeup: $fcmStatusMessage",
                    color = p.textMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Auto-Start Monitoring on Boot", color = p.textPrimary, fontSize = 11.sp)
                    Switch(checked = autoStartBoot, onCheckedChange = onToggleAutoStartOnBoot)
                }
                Text(
                    text = oemBackgroundGuidance,
                    color = if (batteryExempt) p.textMuted else p.warning,
                    fontSize = 10.sp
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onRequestIgnoreBatteryOptimizations,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = if (batteryExempt) "Battery: Unrestricted" else "Allow Unrestricted Battery",
                            fontSize = 10.sp,
                            maxLines = 1
                        )
                    }
                    OutlinedButton(onClick = onOpenBatterySettings, modifier = Modifier.weight(1f)) {
                        Text("Background & Autostart", fontSize = 10.sp, maxLines = 1)
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = onOpenSoundSettings, modifier = Modifier.weight(1f)) {
                    Text("Sound Settings", fontSize = 10.sp, maxLines = 1)
                }
                OutlinedButton(
                    onClick = if (hasNotifPermission) onOpenNotificationSettings else onRequestNotificationPermission,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (hasNotifPermission) "Notifications" else "Allow Alerts", fontSize = 10.sp, maxLines = 1)
                }
                OutlinedButton(onClick = onOpenAppSettings, modifier = Modifier.weight(1f)) {
                    Text("App Info", fontSize = 10.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsTab(
    snap: RemoteDashboardSnapshot,
    serverNowMs: Long,
    monitorServiceRunning: Boolean,
    batteryExempt: Boolean,
    autoStartBoot: Boolean,
    reportText: String,
    onShare: (String) -> Unit,
    onCopy: (String) -> Unit
) {
    val p = LocalGigaPowerPalette.current
    val gw = snap.gatewayHealth(serverNowMs)
    val fresh = snap.freshness(serverNowMs)
    val lastCmd = snap.remoteCommands.firstOrNull()

    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, p.border)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Remote Cloud Diagnostics",
                color = p.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
            DiagRow("Architecture", "Remote Firebase Client (No BLE)")
            DiagRow("Auth Signed In", if (snap.auth.signedIn) "Yes (${snap.auth.email ?: "user"})" else "No")
            DiagRow("Email Verified", if (snap.auth.emailVerified) "Verified" else "Unverified")
            DiagRow("Auth UID", snap.auth.uid ?: "None")
            DiagRow("Network Available", if (snap.networkAvailable) "Yes" else "No")
            DiagRow("RTDB Connected", if (snap.rtdbConnected) "Connected" else "Disconnected")
            DiagRow("RTDB Clock Offset", "${snap.rtdbServerOffsetMs} ms")
            DiagRow("Firestore Status", snap.firestoreStatus)
            DiagRow("Selected Gateway", snap.selectedDeviceId ?: "None")
            DiagRow("Gateway Health", gw.label)
            DiagRow("Gateway Heartbeat", formatCloudTime(snap.gatewayStatus?.updatedAtMs))
            DiagRow("Telemetry Sub", fresh.label)
            DiagRow("Last Packet", formatCloudTime(snap.latestTelemetry?.updatedAtMs))
            DiagRow("Packets (Session)", snap.packetsReceivedSession.toString())
            DiagRow(
                "Last Command Ack",
                lastCmd?.let { "${it.paramId}: ${RemoteFreshnessEvaluator.commandStatusLabel(it.status)}" } ?: "None"
            )
            DiagRow("Last Error", snap.lastError ?: "None")
            DiagRow("Last RTDB Error", snap.lastRtdbError ?: "None")
            DiagRow("Last Firestore Error", snap.lastFirestoreError ?: "None")
            DiagRow("Background Service", if (monitorServiceRunning) "Active (remoteMessaging)" else "Inactive")
            DiagRow("Battery Optimization", if (batteryExempt) "Unrestricted" else "Optimized (May Throttle)")
            DiagRow("Auto-Start Boot", if (autoStartBoot) "Enabled" else "Disabled")
            DiagRow("FCM Push Status", snap.fcmStatusMessage)

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onShare(reportText) }, modifier = Modifier.weight(1f)) {
                    Text("Share Report", fontSize = 11.sp)
                }
                OutlinedButton(onClick = { onCopy(reportText) }, modifier = Modifier.weight(1f)) {
                    Text("Copy Report", fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun CellMatrixTab(
    snap: RemoteDashboardSnapshot,
    serverNowMs: Long
) {
    val p = LocalGigaPowerPalette.current
    val telemetry = snap.latestTelemetry
    val cells = snap.cellCards(serverNowMs)

    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, p.border)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Cell Matrix (${telemetry?.cellVoltagesV?.size ?: 0}S)",
                    color = p.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                Text(
                    text = "Δ ${telemetry?.cellDiffMv?.let { "${it.roundToInt()} mV" } ?: "--"}",
                    color = p.accent,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "MIN CELL",
                    value = telemetry?.cellMinV?.let { String.format(Locale.US, "%.3fV", it) } ?: "--",
                    accent = p.warning
                )
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "MAX CELL",
                    value = telemetry?.cellMaxV?.let { String.format(Locale.US, "%.3fV", it) } ?: "--",
                    accent = p.positive
                )
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "BALANCER",
                    value = when (telemetry?.isBalancingActive) {
                        true -> telemetry.balancingCurrentA?.let { String.format(Locale.US, "%.2fA", it) } ?: "ACTIVE"
                        false -> if (telemetry.balancerEnabled == true) "ARMED" else "OFF"
                        null -> "--"
                    },
                    accent = p.accent
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "MOSFET",
                    value = telemetry?.mosfetTempC?.let { String.format(Locale.US, "%.1f°C", it) } ?: "--",
                    accent = p.warning
                )
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "TEMP 1",
                    value = telemetry?.batteryTemp1C?.let { String.format(Locale.US, "%.1f°C", it) } ?: "--",
                    accent = p.positive
                )
                KpiBox(
                    modifier = Modifier.weight(1f),
                    label = "TEMP 2",
                    value = telemetry?.batteryTemp2C?.let { String.format(Locale.US, "%.1f°C", it) } ?: "--",
                    accent = p.accent
                )
            }

            if (cells.isEmpty()) {
                Text(
                    text = "Waiting for live cell voltages from the Firebase gateway.",
                    color = p.textMuted,
                    fontSize = 12.sp
                )
            } else {
                cells.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        pair.forEach { cell ->
                            val borderColor = when {
                                cell.isHighest -> p.positive
                                cell.isLowest -> p.warning
                                cell.isBalancing -> p.accent
                                else -> p.border
                            }
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .background(p.inset, RoundedCornerShape(10.dp))
                                    .border(1.dp, borderColor, RoundedCornerShape(10.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Cell ${cell.cellNumber}${if (cell.isBalancing) " · BAL" else ""}",
                                        color = p.textMuted,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp
                                    )
                                    Text(
                                        text = cell.deltaText,
                                        color = borderColor,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 9.sp
                                    )
                                }
                                Text(
                                    text = cell.voltageText,
                                    color = p.textPrimary,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                            }
                        }
                        if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryAndExportsTab(
    snap: RemoteDashboardSnapshot,
    serverNowMs: Long,
    graphConfig: GraphPreferences,
    onUpdateGraph: (GraphPreferences) -> Unit,
    onRefreshHistory: () -> Unit,
    onShareExport: (String) -> Unit,
    onCopyExport: (String) -> Unit
) {
    val p = LocalGigaPowerPalette.current
    val samples = snap.historySamples

    val csvPayload = remember(samples) {
        buildString {
            appendLine("timestamp_ms,seq,soc_percent,pack_voltage_v,pack_current_a,pack_power_w,cell_diff_mv")
            samples.forEach { s ->
                appendLine("${s.timestampMs},${s.sequenceNumber},${s.socPercent},${s.packVoltageV},${s.packCurrentA},${s.packPowerW},${s.cellDiffMv}")
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, p.border)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "History & Exports (${samples.size} samples)",
                    color = p.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                IconButton(onClick = onRefreshHistory) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh history", tint = p.accent)
                }
            }
            Text(
                text = "Loaded from Firestore history & live RTDB stream via your existing gateway.",
                color = p.textMuted,
                fontSize = 11.sp
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onShareExport(csvPayload) },
                    enabled = samples.isNotEmpty(),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Export CSV", fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = { onCopyExport(csvPayload) },
                    enabled = samples.isNotEmpty(),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Copy CSV", fontSize = 11.sp)
                }
            }
        }
    }

    InteractiveTelemetryGraphsCard(
        samples = samples,
        preferences = graphConfig,
        onUpdatePreferences = onUpdateGraph,
        nowWallMs = serverNowMs
    )
}

@Composable
private fun RemoteControlsTab(
    snap: RemoteDashboardSnapshot,
    gatewayOnline: Boolean,
    onDispatchCommand: suspend (paramId: String, targetName: String, prevVal: String, nextVal: String) -> Result<String>
) {
    val p = LocalGigaPowerPalette.current
    val scope = rememberCoroutineScope()
    val t = snap.latestTelemetry
    val canSend = snap.auth.signedIn && snap.auth.emailVerified && !snap.selectedDeviceId.isNullOrBlank() && gatewayOnline && !snap.commandDispatchBusy
    var pendingToggle by remember { mutableStateOf<Triple<String, String, Boolean>?>(null) }
    var confirmPhrase by remember { mutableStateOf("") }
    var statusNote by remember { mutableStateOf<String?>(null) }

    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, if (gatewayOnline) p.accent else p.warning)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Remote Battery Controls", color = p.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                StatusChip(
                    text = if (gatewayOnline) "GATEWAY READY" else "OFFLINE",
                    color = if (gatewayOnline) p.positive else p.danger
                )
            }
            Text(
                text = "Commands route through Firebase → Existing Gateway → JK BMS and wait for verified readback.",
                color = p.textMuted,
                fontSize = 10.sp
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RemoteSwitchTile(
                    modifier = Modifier.weight(1f),
                    label = "CHARGE MOS",
                    isOn = t?.chargeMosfetOn,
                    enabled = canSend && t?.chargeMosfetOn != null,
                    accent = p.positive,
                    onClick = {
                        val cur = t?.chargeMosfetOn ?: return@RemoteSwitchTile
                        confirmPhrase = ""
                        pendingToggle = Triple("charge_mosfet", "Charge MOSFET", !cur)
                    }
                )
                RemoteSwitchTile(
                    modifier = Modifier.weight(1f),
                    label = "DISCHG MOS",
                    isOn = t?.dischargeMosfetOn,
                    enabled = canSend && t?.dischargeMosfetOn != null,
                    accent = p.accent,
                    onClick = {
                        val cur = t?.dischargeMosfetOn ?: return@RemoteSwitchTile
                        confirmPhrase = ""
                        pendingToggle = Triple("discharge_mosfet", "Discharge MOSFET", !cur)
                    }
                )
                RemoteSwitchTile(
                    modifier = Modifier.weight(1f),
                    label = "BALANCER",
                    isOn = t?.balancerEnabled,
                    enabled = canSend && t?.balancerEnabled != null,
                    accent = p.warning,
                    onClick = {
                        val cur = t?.balancerEnabled ?: return@RemoteSwitchTile
                        confirmPhrase = ""
                        pendingToggle = Triple("balancer_enabled", "Active Balancer", !cur)
                    }
                )
            }
            statusNote?.let {
                Text(it, color = p.accent, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, p.border)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Command Status & Acknowledgements", color = p.textPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            if (snap.remoteCommands.isEmpty()) {
                Text("No remote commands sent in this session.", color = p.textMuted, fontSize = 11.sp)
            } else {
                snap.remoteCommands.take(15).forEach { cmd ->
                    DiagRow(
                        label = "${cmd.targetName} (${cmd.previousValue} → ${cmd.requestedValue})",
                        value = "${RemoteFreshnessEvaluator.commandStatusLabel(cmd.status)}${cmd.verifiedValue?.let { " · $it" } ?: ""}"
                    )
                }
            }
        }
    }

    pendingToggle?.let { (paramId, label, targetOn) ->
        val needsPhrase = !targetOn && paramId != "balancer_enabled"
        AlertDialog(
            onDismissRequest = { pendingToggle = null },
            title = { Text(if (targetOn) "Enable $label?" else "Disable $label?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Dispatches a remote Firebase command to your existing gateway and awaits JK BMS readback verification.")
                    if (needsPhrase) {
                        OutlinedTextField(
                            value = confirmPhrase,
                            onValueChange = { confirmPhrase = it },
                            label = { Text("Type CONFIRM OFF") },
                            singleLine = true
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !needsPhrase || confirmPhrase.trim().uppercase(Locale.US) == "CONFIRM OFF",
                    onClick = {
                        pendingToggle = null
                        scope.launch {
                            val res = onDispatchCommand(paramId, label, (!targetOn).toString(), targetOn.toString())
                            statusNote = res.fold(
                                onSuccess = { "Queued command: $it" },
                                onFailure = { "Error: ${it.message}" }
                            )
                        }
                    }
                ) { Text("Send") }
            },
            dismissButton = {
                TextButton(onClick = { pendingToggle = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ConnectionTab(
    snap: RemoteDashboardSnapshot,
    serverNowMs: Long,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onRefreshAuth: () -> Unit,
    onRefreshDevices: () -> Unit,
    onSelectDevice: (String, String?) -> Unit
) {
    val p = LocalGigaPowerPalette.current
    val gw = snap.gatewayHealth(serverNowMs)
    val fresh = snap.freshness(serverNowMs)

    RemoteGatewayConnectionCard(
        snap = snap,
        serverNowMs = serverNowMs,
        onSignIn = onSignIn,
        onSignOut = onSignOut,
        onRefreshAuth = onRefreshAuth,
        onRefreshDevices = onRefreshDevices,
        onSelectDevice = onSelectDevice
    )

    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, p.border)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Connection Summary", color = p.textPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            DiagRow("Firebase RTDB", if (snap.rtdbConnected) "Connected" else "Disconnected")
            DiagRow("Firestore", snap.firestoreStatus)
            DiagRow("Existing Gateway", gw.label)
            DiagRow("Battery BMS Link", gw.bmsLinkLabel)
            DiagRow("Last Telemetry", formatCloudTime(snap.latestTelemetry?.updatedAtMs))
            DiagRow("Data Freshness", fresh.label)
        }
    }
}

@Composable
private fun RemoteSwitchTile(
    modifier: Modifier,
    label: String,
    isOn: Boolean?,
    enabled: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    val p = LocalGigaPowerPalette.current
    val stateColor = when (isOn) {
        true -> accent
        false -> p.danger
        null -> p.textMuted
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(p.inset)
            .border(1.dp, if (enabled) stateColor.copy(alpha = 0.7f) else p.border, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(stateColor)
        )
        Text(
            text = label,
            color = p.textMuted,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.sp,
            maxLines = 1
        )
        Text(
            text = when (isOn) { true -> "ON"; false -> "OFF"; null -> "--" },
            color = stateColor,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp
        )
    }
}

@Composable
private fun KpiBox(
    modifier: Modifier,
    label: String,
    value: String,
    accent: Color
) {
    val p = LocalGigaPowerPalette.current
    Column(
        modifier = modifier
            .background(p.inset, RoundedCornerShape(10.dp))
            .border(1.dp, p.border, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            color = p.textMuted,
            fontFamily = FontFamily.Monospace,
            fontSize = 8.sp,
            maxLines = 1
        )
        Text(
            text = value,
            color = accent,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun StatusChip(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            color = color,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 9.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun DiagRow(label: String, value: String) {
    val p = LocalGigaPowerPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(p.inset, RoundedCornerShape(7.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(label, color = p.textMuted, fontSize = 11.sp, modifier = Modifier.weight(0.45f))
        Text(
            value,
            color = p.textPrimary,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            fontSize = 10.sp,
            modifier = Modifier.weight(0.55f)
        )
    }
}

private fun formatCloudTime(timestampMs: Long?): String {
    if (timestampMs == null || timestampMs <= 0L) return "None"
    return SimpleDateFormat("MMM d, HH:mm:ss", Locale.US).format(Date(timestampMs))
}
