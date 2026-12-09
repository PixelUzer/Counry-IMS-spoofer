package com.riteldevelopment.carriertestoverride.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.Crossfade
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.data.GitHubRelease
import com.riteldevelopment.carriertestoverride.data.OverrideRepository
import com.riteldevelopment.carriertestoverride.data.PrivilegeMode
import com.riteldevelopment.carriertestoverride.data.RootStatus
import com.riteldevelopment.carriertestoverride.data.SimInfo
import com.riteldevelopment.carriertestoverride.data.ShizukuStatus
import com.riteldevelopment.carriertestoverride.data.TargetApp
import com.riteldevelopment.carriertestoverride.data.WipeMode
import com.riteldevelopment.carriertestoverride.ui.components.BlockGap
import com.riteldevelopment.carriertestoverride.ui.components.DisclosureChevron
import com.riteldevelopment.carriertestoverride.ui.components.ElasticTextButton
import com.riteldevelopment.carriertestoverride.ui.components.HazardNote
import com.riteldevelopment.carriertestoverride.ui.components.LayerSection
import com.riteldevelopment.carriertestoverride.ui.components.MicroLabel
import com.riteldevelopment.carriertestoverride.ui.components.OverrideDialogs
import com.riteldevelopment.carriertestoverride.ui.components.PresetField
import com.riteldevelopment.carriertestoverride.ui.components.QuickPickRow
import com.riteldevelopment.carriertestoverride.ui.components.RealVersusDisguise
import com.riteldevelopment.carriertestoverride.ui.components.ResultPanel
import com.riteldevelopment.carriertestoverride.ui.components.cardHeaderClick
import com.riteldevelopment.carriertestoverride.ui.components.cardRipple
import com.riteldevelopment.carriertestoverride.ui.components.SimSelector
import com.riteldevelopment.carriertestoverride.ui.components.TargetAppsPanel
import com.riteldevelopment.carriertestoverride.ui.components.rememberAppIcon
import com.riteldevelopment.carriertestoverride.ui.components.rememberCardInteractionSource
import com.riteldevelopment.carriertestoverride.ui.theme.LocalOverrideColors
import androidx.compose.foundation.shape.CircleShape

/** Everything the screen can do, hoisted so the screen itself stays previewable and stateless. */
data class OverrideActions(
    val onSelectSim: (Int) -> Unit,
    val onSelectPreset: (RegionPreset) -> Unit,
    val onMccMncChange: (String) -> Unit,
    val onCountryIsoChange: (String) -> Unit,
    val onCarrierNameChange: (String) -> Unit,
    val onSimIdentityLayerChange: (Boolean) -> Unit,
    val onAppCountryLayerChange: (Boolean) -> Unit,
    val onCarrierNameOverrideChange: (Boolean) -> Unit,
    val onWipeModeChange: (WipeMode) -> Unit,
    val onRelaunchChange: (Boolean) -> Unit,
    val onApply: () -> Unit,
    val onRestore: () -> Unit,
    val onClearAll: () -> Unit,
    val onRefreshApps: (TargetApp) -> Unit,
    val onRescan: () -> Unit,
    val onCancel: () -> Unit,
    val onOpenShizuku: () -> Unit,
    val onOpenGitHub: () -> Unit,
    val onReportIssue: () -> Unit,
    val onOpenLanguageSettings: () -> Unit,
    val onChooseTargetApps: () -> Unit,
    val onToggleTargetApp: (String) -> Unit,
    val onConfirmTargetApps: (DialogRequest.ChooseTargetApps) -> Unit,
    val onResetTargetApps: () -> Unit,
    val onDismissDialog: () -> Unit,
    val onConfirmRestoreWithoutMarkers: (SimInfo) -> Unit,
    val onConfirmClearAll: (SimInfo) -> Unit,
    val onConfirmWipeData: (List<TargetApp>) -> Unit,
    val onPrivilegeModeChange: (PrivilegeMode) -> Unit = {},
    val onAutoRestoreOnBootChange: (Boolean) -> Unit = {},
    val onBootRadioHoldChange: (Boolean) -> Unit = {},
    val onSpoofWatchdogChange: (Boolean) -> Unit = {},
    val onSpoofNetworkOperatorRootChange: (Boolean) -> Unit = {},
    val onBootRestoreDelayChange: (Int) -> Unit = {},
    val onAutoRestartIntervalChange: (Int) -> Unit = {},
    val onInflateSignalStrengthChange: (Boolean) -> Unit = {},
    val onForceLtePlusAggregationChange: (Boolean) -> Unit = {},
    val onHonestNetworkAndSignalChange: (Boolean) -> Unit = {},
    val onCustomRatIconsChange: (Boolean) -> Unit = {},
    val onOpenRootManager: () -> Unit = {},
    val onRequestRootInteractive: () -> Unit = {},
    val onRequestInitialRoot: () -> Unit = {},
    val onEmergencyRepairModem: () -> Unit = {},
    val onApplyBothSims: () -> Unit = {},
    val onSelectTab: (MainScreenTab) -> Unit = {},
    val onPixelImsConfigChange: (com.riteldevelopment.carriertestoverride.data.PixelImsConfig) -> Unit = {},
    val onApplyPixelIms: () -> Unit = {},
    val onResetPixelIms: () -> Unit = {},
    val onRestartIms: () -> Unit = {},
    val onInjectApn: () -> Unit = {},
    val onCaptivePortalFix: (Boolean) -> Unit = {},
    val onOpenOverlayPermission: () -> Unit = {},
    val onOpenLogs: () -> Unit = {},
    val onRefreshLogs: () -> Unit = {},
    val onCopyLogs: () -> Unit = {},
    val onShareLogs: () -> Unit = {},
    val onClearLogs: () -> Unit = {},
    val onCheckUpdates: () -> Unit = {},
    val onOpenUpdateDialog: () -> Unit = {},
    val onSaveUpdateRepo: (String) -> Unit = {},
    val onDownloadUpdate: (GitHubRelease) -> Unit = {},
    val onInstallDownloadedApk: (GitHubRelease, String) -> Unit = { _, _ -> },
    val onOpenReleasePage: (String) -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun OverrideScreen(
    state: OverrideUiState,
    actions: OverrideActions,
    modifier: Modifier = Modifier,
) {
    val windowSizeClass = currentWindowAdaptiveInfoV2().windowSizeClass
    val wide = windowSizeClass.isWidthAtLeastBreakpoint(
        androidx.window.core.layout.WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND
    )
    val listState = rememberLazyListState()
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (state.activeTab == MainScreenTab.REGION_OVERRIDE) {
                            stringResource(R.string.app_name)
                        } else {
                            "Country IMS settings · Pixel IMS"
                        },
                        style = MaterialTheme.typography.titleLargeEmphasized,
                    )
                },
                actions = {
                    ShizukuButton(
                        status = state.shizuku,
                        onClick = if (state.usingRoot) actions.onOpenRootManager else actions.onOpenShizuku,
                    )
                    OverflowMenu(state = state, actions = actions)
                },
            )
        },
        bottomBar = {
            Column {
                if (state.activeTab == MainScreenTab.REGION_OVERRIDE) {
                    ActionBar(state = state, actions = actions)
                }
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    NavigationBarItem(
                        selected = state.activeTab == MainScreenTab.REGION_OVERRIDE,
                        onClick = { actions.onSelectTab(MainScreenTab.REGION_OVERRIDE) },
                        icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                        label = { Text("Подмена региона") },
                    )
                    NavigationBarItem(
                        selected = state.activeTab == MainScreenTab.PIXEL_IMS,
                        onClick = { actions.onSelectTab(MainScreenTab.PIXEL_IMS) },
                        icon = { Icon(Icons.Filled.CheckCircle, contentDescription = null) },
                        label = { Text("Pixel IMS и 5G") },
                    )
                }
            }
        },
    ) { padding ->
        OverrideBody(
            padding = padding,
            state = state,
            actions = actions,
            wide = wide,
            listState = listState,
        )
    }

    OverrideDialogs(
        dialog = state.dialog,
        appUpdate = state.appUpdate,
        updateGithubRepo = state.updateGithubRepo,
        targetAppsAreDefault = state.targetAppsAreDefault,
        onDismiss = actions.onDismissDialog,
        onConfirmRestore = actions.onConfirmRestoreWithoutMarkers,
        onConfirmClearAll = actions.onConfirmClearAll,
        onConfirmWipeData = actions.onConfirmWipeData,
        onToggleTargetApp = actions.onToggleTargetApp,
        onConfirmTargetApps = actions.onConfirmTargetApps,
        onResetTargetApps = actions.onResetTargetApps,
        onRefreshLogs = actions.onRefreshLogs,
        onCopyLogs = actions.onCopyLogs,
        onShareLogs = actions.onShareLogs,
        onClearLogs = actions.onClearLogs,
        onCheckUpdates = actions.onCheckUpdates,
        onSaveUpdateRepo = actions.onSaveUpdateRepo,
        onDownloadUpdate = actions.onDownloadUpdate,
        onInstallDownloadedApk = actions.onInstallDownloadedApk,
        onOpenReleasePage = actions.onOpenReleasePage,
    )
}

private val WideContentMaxWidth = 1200.dp

@Composable
private fun OverrideBody(
    padding: PaddingValues,
    state: OverrideUiState,
    actions: OverrideActions,
    wide: Boolean,
    listState: LazyListState,
) {
    val direction = LocalLayoutDirection.current
    val contentPadding = PaddingValues(
        start = 16.dp + padding.calculateStartPadding(direction),
        end = 16.dp + padding.calculateEndPadding(direction),
        top = padding.calculateTopPadding() + 8.dp,
        bottom = padding.calculateBottomPadding() + 24.dp,
    )

    if (state.activeTab == MainScreenTab.PIXEL_IMS) {
        PixelImsScreen(
            contentPadding = contentPadding,
            sims = state.sims,
            slotCount = state.slotCount,
            selectedSubId = state.selectedSubId,
            selectedSimIndex = state.selectedSimIndex,
            scanError = state.simScanError,
            imsConfig = state.pixelImsConfig,
            imsRegistered = state.imsRegistered,
            isBusy = state.isBusy,
            inflateSignalStrength = state.inflateSignalStrength,
            forceLtePlusAggregation = state.forceLtePlusAggregation,
            honestNetworkAndSignal = state.honestNetworkAndSignal,
            customRatIconsEnabled = state.customRatIconsEnabled,
            usingRoot = state.usingRoot,
            isSamsungOneUi = state.isSamsungOneUi,
            onInflateSignalStrengthChange = actions.onInflateSignalStrengthChange,
            onForceLtePlusAggregationChange = actions.onForceLtePlusAggregationChange,
            onHonestNetworkAndSignalChange = actions.onHonestNetworkAndSignalChange,
            onCustomRatIconsChange = actions.onCustomRatIconsChange,
            onSelectSim = actions.onSelectSim,
            onConfigChange = actions.onPixelImsConfigChange,
            onApplyIms = actions.onApplyPixelIms,
            onResetIms = actions.onResetPixelIms,
            onRestartImsRegistration = actions.onRestartIms,
            onInjectDefaultApn = actions.onInjectApn,
            onApplyCaptivePortalFix = actions.onCaptivePortalFix,
        )
    } else if (wide) {
        WideBody(
            contentPadding = contentPadding,
            state = state,
            actions = actions,
            listState = listState,
        )
    } else {
        CompactBody(
            contentPadding = contentPadding,
            state = state,
            actions = actions,
            listState = listState,
        )
    }
}

@Composable
private fun CompactBody(
    contentPadding: PaddingValues,
    state: OverrideUiState,
    actions: OverrideActions,
    listState: LazyListState,
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        state = listState,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(BlockGap),
    ) {
        if (state.appUpdate is AppUpdateUiState.Available ||
            state.appUpdate is AppUpdateUiState.Downloading ||
            state.appUpdate is AppUpdateUiState.ReadyToInstall
        ) {
            item("github-update-banner") {
                UpdateAvailableBanner(
                    state = state.appUpdate,
                    onClick = actions.onOpenUpdateDialog,
                    modifier = Modifier.animateItem(),
                )
            }
        }
        if (state.shizukuBootAutoRestoreActive) {
            item("shizuku-boot-banner") {
                HazardNote(
                    text = "Автовосстановление Shizuku после перезагрузки: ожидание запуска Shizuku и применение подмены (после завершения приложение автоматически свернётся в фон)...",
                    modifier = Modifier.animateItem(),
                )
            }
        }
        item("sims") {
            SimBlock(state = state, actions = actions, modifier = Modifier.animateItem())
        }
        item("diff") {
            IdentityBlock(state = state, modifier = Modifier.animateItem())
        }
        if (state.selectedSim?.flags?.uncertain == true) {
            item("pending-state") {
                HazardNote(
                    text = stringResource(R.string.pending_state_warning),
                    modifier = Modifier.animateItem(),
                )
            }
        }
        item("target") {
            TargetBlock(state = state, actions = actions, modifier = Modifier.animateItem())
        }
        item("layer-country") {
            CountryLayer(state = state, actions = actions, modifier = Modifier.animateItem())
        }
        item("layer-sim") {
            NetworkLayer(state = state, actions = actions, modifier = Modifier.animateItem())
        }
        item("experimental-net-operator") {
            ExperimentalNetworkOperatorBlock(state = state, actions = actions, modifier = Modifier.animateItem())
        }
        item("watchdog") {
            WatchdogBlock(state = state, actions = actions, modifier = Modifier.animateItem())
        }
        item("boot-root") {
            BootAndRootBlock(state = state, actions = actions, modifier = Modifier.animateItem())
        }
        item("apps") {
            TargetAppsBlock(state = state, actions = actions, modifier = Modifier.animateItem())
        }
        item("result") {
            ResultPanel(
                result = state.result,
                busy = state.busy,
                onReportIssue = actions.onReportIssue,
                modifier = Modifier.animateItem(),
            )
        }
        item("device") {
            DeviceLine(state.device, modifier = Modifier.animateItem())
        }
    }
}

@Composable
private fun WideBody(
    contentPadding: PaddingValues,
    state: OverrideUiState,
    actions: OverrideActions,
    listState: LazyListState,
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        state = listState,
        contentPadding = contentPadding,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(BlockGap),
    ) {
        if (state.appUpdate is AppUpdateUiState.Available ||
            state.appUpdate is AppUpdateUiState.Downloading ||
            state.appUpdate is AppUpdateUiState.ReadyToInstall
        ) {
            item("wide-github-update-banner") {
                WideContainer(modifier = Modifier.animateItem()) {
                    UpdateAvailableBanner(
                        state = state.appUpdate,
                        onClick = actions.onOpenUpdateDialog,
                    )
                }
            }
        }
        if (state.shizukuBootAutoRestoreActive) {
            item("wide-shizuku-boot-banner") {
                WideContainer(modifier = Modifier.animateItem()) {
                    HazardNote(
                        text = "Автовосстановление Shizuku после перезагрузки: ожидание запуска Shizuku и применение подмены (после завершения приложение автоматически свернётся в фон)...",
                    )
                }
            }
        }
        item("wide-primary") {
            WideContainer(modifier = Modifier.animateItem()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(BlockGap),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(BlockGap),
                    ) {
                        SimBlock(state = state, actions = actions)
                        IdentityBlock(state = state)
                    }
                    TargetBlock(state = state, actions = actions, modifier = Modifier.weight(1f))
                }
            }
        }
        if (state.selectedSim?.flags?.uncertain == true) {
            item("wide-pending-state") {
                WideContainer(modifier = Modifier.animateItem()) {
                    HazardNote(text = stringResource(R.string.pending_state_warning))
                }
            }
        }
        item("wide-layers") {
            WideContainer(modifier = Modifier.animateItem()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(BlockGap),
                    verticalAlignment = Alignment.Top,
                ) {
                    CountryLayer(
                        state = state,
                        actions = actions,
                        modifier = Modifier.weight(1f),
                    )
                    NetworkLayer(
                        state = state,
                        actions = actions,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        item("wide-experimental-net-operator") {
            WideContainer(modifier = Modifier.animateItem()) {
                ExperimentalNetworkOperatorBlock(state = state, actions = actions)
            }
        }
        item("wide-watchdog") {
            WideContainer(modifier = Modifier.animateItem()) {
                WatchdogBlock(state = state, actions = actions)
            }
        }
        item("wide-boot-root") {
            WideContainer(modifier = Modifier.animateItem()) {
                BootAndRootBlock(state = state, actions = actions)
            }
        }
        item("wide-secondary") {
            WideContainer(modifier = Modifier.animateItem()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(BlockGap),
                    verticalAlignment = Alignment.Top,
                ) {
                    TargetAppsBlock(
                        state = state,
                        actions = actions,
                        modifier = Modifier.weight(1f),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(BlockGap),
                    ) {
                        ResultPanel(
                            result = state.result,
                            busy = state.busy,
                            onReportIssue = actions.onReportIssue,
                        )
                        DeviceLine(state.device)
                    }
                }
            }
        }
    }
}

@Composable
private fun WideContainer(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier = modifier
            .widthIn(max = WideContentMaxWidth)
            .fillMaxWidth(),
    ) {
        content()
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SimBlock(
    state: OverrideUiState,
    actions: OverrideActions,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        SimSelector(
            sims = state.sims,
            slotCount = state.slotCount,
            selectedSubId = state.selectedSubId,
            scanError = state.simScanError,
            enabled = !state.isBusy,
            onSelect = actions.onSelectSim,
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = actions.onApplyBothSims,
            enabled = state.canApplyBothSims,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Применить на обе SIM (SIM 1 + SIM 2)",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun IdentityBlock(state: OverrideUiState, modifier: Modifier = Modifier) {
    RealVersusDisguise(
        sim = state.selectedSim,
        targetMccMnc = state.mccMnc,
        targetCountryIso = state.countryIso,
        targetCarrierName = state.carrierName,
        countryLayerArmed = state.layers.appCountry,
        networkLayerArmed = state.layers.simIdentity,
        modifier = modifier,
    )
}

@Composable
private fun TargetAppsBlock(
    state: OverrideUiState,
    actions: OverrideActions,
    modifier: Modifier = Modifier,
) {
    TargetAppsPanel(
        apps = state.targetApps,
        wipeMode = state.wipeMode,
        relaunch = state.relaunchApps,
        enabled = !state.isBusy,
        onWipeModeChange = actions.onWipeModeChange,
        onRelaunchChange = actions.onRelaunchChange,
        onRun = actions.onRefreshApps,
        onChoose = actions.onChooseTargetApps,
        modifier = modifier,
    )
}

/** Shizuku's launcher icon with one small status glyph; the state is visible without another status row. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShizukuButton(
    status: ShizukuStatus,
    onClick: () -> Unit,
) {
    val icon = rememberAppIcon(KnownPackages.SHIZUKU)
    val openLabel = stringResource(R.string.open_shizuku)
    val statusLabel = when (status) {
        ShizukuStatus.NotRunning -> stringResource(R.string.shizuku_not_running)
        is ShizukuStatus.Connected -> stringResource(
            R.string.shizuku_connected,
            status.uid,
            stringResource(
                if (status.granted) R.string.shizuku_granted else R.string.shizuku_not_granted
            ),
        )
        is ShizukuStatus.Unavailable -> stringResource(
            R.string.shizuku_unavailable,
            status.reason,
        )
    }
    val visual = when (status) {
        is ShizukuStatus.Connected -> when {
            !status.privileged -> ShizukuStatusVisual(Icons.Filled.Warning, MaterialTheme.colorScheme.error)
            !status.granted -> ShizukuStatusVisual(Icons.Filled.Lock, MaterialTheme.colorScheme.tertiary)
            else -> ShizukuStatusVisual(Icons.Filled.CheckCircle, LocalOverrideColors.current.success)
        }
        else -> ShizukuStatusVisual(Icons.Filled.Warning, MaterialTheme.colorScheme.error)
    }
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
            TooltipAnchorPosition.Below
        ),
        tooltip = { PlainTooltip { Text("$openLabel · $statusLabel") } },
        state = rememberTooltipState(),
    ) {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .size(48.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = "$openLabel - $statusLabel"
                },
        ) {
            Box(
                modifier = Modifier.size(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (icon != null) {
                    Image(
                        bitmap = icon,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                } else {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(15.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(1.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = visual.icon,
                        contentDescription = null,
                        tint = visual.tint,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

private data class ShizukuStatusVisual(val icon: ImageVector, val tint: Color)

/**
 * The destructive action lives here rather than as a third button: it is rare, and it wipes persistent
 * CarrierConfig overrides written by *other* tools, so it should not sit a thumb-width from Apply.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OverflowMenu(state: OverrideUiState, actions: OverrideActions) {
    var expanded by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val itemModifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
    val itemShape = MaterialTheme.shapes.medium
    IconButton(onClick = { expanded = true }) {
        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.more_options))
    }
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = { expanded = false },
        modifier = Modifier.widthIn(min = 240.dp, max = 360.dp),
        shape = MaterialTheme.shapes.large,
        containerColor = scheme.surfaceContainer,
        tonalElevation = 2.dp,
        shadowElevation = 4.dp,
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.35f)),
    ) {
        DropdownMenuItem(
            onClick = {
                expanded = false
                actions.onRescan()
            },
            text = { Text(stringResource(R.string.menu_rescan_sims)) },
            shape = itemShape,
            modifier = itemModifier,
            leadingIcon = { Icon(Icons.Filled.Refresh, contentDescription = null) },
            enabled = !state.isBusy,
            colors = MenuDefaults.itemColors(),
        )
        DropdownMenuItem(
            onClick = {
                expanded = false
                actions.onOpenLogs()
            },
            text = { Text("Журнал событий (Логи)") },
            shape = itemShape,
            modifier = itemModifier,
            leadingIcon = { Icon(Icons.Filled.Settings, contentDescription = null) },
            colors = MenuDefaults.itemColors(),
        )
        DropdownMenuItem(
            onClick = {
                expanded = false
                actions.onOpenLanguageSettings()
            },
            text = { Text(stringResource(R.string.menu_app_language)) },
            shape = itemShape,
            modifier = itemModifier,
            leadingIcon = { Icon(Icons.Filled.Settings, contentDescription = null) },
            enabled = !state.isBusy,
            colors = MenuDefaults.itemColors(),
        )
        DropdownMenuItem(
            onClick = {
                expanded = false
                actions.onCheckUpdates()
            },
            text = { Text("Проверить обновления (GitHub)") },
            shape = itemShape,
            modifier = itemModifier,
            leadingIcon = { Icon(Icons.Filled.Refresh, contentDescription = null) },
            colors = MenuDefaults.itemColors(),
        )
        DropdownMenuItem(
            onClick = {
                expanded = false
                actions.onOpenGitHub()
            },
            text = { Text(stringResource(R.string.menu_github_project)) },
            shape = itemShape,
            modifier = itemModifier,
            leadingIcon = {
                Icon(
                    painter = painterResource(R.drawable.ic_github),
                    contentDescription = null,
                )
            },
            enabled = !state.isBusy,
            colors = MenuDefaults.itemColors(),
        )
        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            color = scheme.outlineVariant.copy(alpha = 0.45f),
        )
        DropdownMenuItem(
            onClick = {
                expanded = false
                actions.onEmergencyRepairModem()
            },
            text = {
                Text(
                    text = "Экстренный сброс залипания модема и SIM (Root)",
                    color = MaterialTheme.colorScheme.error,
                )
            },
            shape = itemShape,
            modifier = itemModifier,
            leadingIcon = {
                Icon(
                    Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            },
            enabled = !state.isBusy,
            colors = MenuDefaults.itemColors(),
        )
        DropdownMenuItem(
            onClick = {
                expanded = false
                actions.onClearAll()
            },
            text = {
                Text(
                    text = stringResource(R.string.menu_clear_all),
                    color = if (state.canClearAll) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    },
                )
            },
            shape = itemShape,
            modifier = itemModifier,
            leadingIcon = {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = null,
                    tint = if (state.canClearAll) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    },
                )
            },
            enabled = state.canClearAll,
            colors = MenuDefaults.itemColors(),
        )
    }
}

/**
 * The preset picker and the carrier name.
 *
 * The name lives here rather than inside a layer because *both* layers consume it — the network layer
 * writes it as PNN/SPN, and the country layer can write it as the subscription's display name.
 * Everything that belongs to exactly one layer lives inside that layer instead.
 */
@Composable
private fun TargetBlock(
    state: OverrideUiState,
    actions: OverrideActions,
    modifier: Modifier = Modifier,
) {
    val motion = MaterialTheme.motionScheme
    var customExpanded by rememberSaveable { mutableStateOf(state.preset == null) }
    val interactionSource = rememberCardInteractionSource()
    val surfaceShape = MaterialTheme.shapes.large
    Column(modifier = modifier) {
        MicroLabel(stringResource(R.string.label_pretend_to_be))
        Spacer(Modifier.height(8.dp))
        PresetField(
            preset = state.preset,
            enabled = !state.isBusy,
            onSelect = {
                customExpanded = false
                actions.onSelectPreset(it)
            },
        )
        // Under the field they fill, so tapping one shows its effect in the line directly above.
        Spacer(Modifier.height(8.dp))
        QuickPickRow(
            quickPicks = state.quickPicks,
            selectedId = state.presetId,
            enabled = !state.isBusy,
            onSelect = {
                customExpanded = false
                actions.onSelectPreset(it)
            },
        )
        Spacer(Modifier.height(10.dp))
        Surface(
            modifier = Modifier
                .clip(surfaceShape)
                .cardRipple(interactionSource),
            shape = surfaceShape,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column {
                ListItem(
                    modifier = Modifier.cardHeaderClick(interactionSource) {
                        customExpanded = !customExpanded
                    },
                    trailingContent = {
                        DisclosureChevron(
                            expanded = customExpanded,
                            onToggle = { customExpanded = !customExpanded },
                        )
                    },
                    supportingContent = {
                        Text(
                            listOf(
                                stringResource(R.string.mcc_mnc),
                                stringResource(R.string.country_iso),
                                stringResource(R.string.carrier_name),
                            ).joinToString(" · ")
                        )
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                ) {
                    Text(
                        text = stringResource(R.string.preset_custom),
                        style = MaterialTheme.typography.titleMediumEmphasized,
                    )
                }
                AnimatedVisibility(
                    visible = customExpanded,
                    enter = fadeIn(animationSpec = motion.fastEffectsSpec()) +
                        expandVertically(animationSpec = motion.defaultSpatialSpec()),
                    exit = fadeOut(animationSpec = motion.fastEffectsSpec()) +
                        shrinkVertically(animationSpec = motion.defaultSpatialSpec()),
                ) {
                    Column(
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = state.countryIso,
                            onValueChange = actions.onCountryIsoChange,
                            enabled = !state.isBusy,
                            singleLine = true,
                            label = { Text(stringResource(R.string.country_iso)) },
                            supportingText = { Text(stringResource(R.string.country_iso_hint)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = state.mccMnc,
                            onValueChange = actions.onMccMncChange,
                            enabled = !state.isBusy,
                            singleLine = true,
                            label = { Text(stringResource(R.string.mcc_mnc)) },
                            supportingText = { Text(stringResource(R.string.mcc_mnc_hint)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = state.carrierName,
                            onValueChange = actions.onCarrierNameChange,
                            enabled = !state.isBusy,
                            singleLine = true,
                            label = { Text(stringResource(R.string.carrier_name)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

/**
 * The everyday switch: what country the phone reports to apps.
 *
 * Named for the signal rather than the mechanism. "App country" described where the value is written;
 * "Country" describes what the user is setting, and the icons beside it say who will believe it.
 */
@Composable
private fun CountryLayer(
    state: OverrideUiState,
    actions: OverrideActions,
    modifier: Modifier = Modifier,
) {
    val sim = state.selectedSim
    val motion = MaterialTheme.motionScheme
    LayerSection(
        title = stringResource(R.string.country_layer_title),
        subtitle = listOf(
            stringResource(R.string.country_layer_subtitle),
            state.countryIso.uppercase(),
        ).filter { it.isNotBlank() }.joinToString(" · "),
        enabled = state.layers.appCountry,
        applied = sim?.countryLayerLive == true,
        accent = MaterialTheme.colorScheme.secondary,
        controlsEnabled = !state.isBusy,
        onEnabledChange = actions.onAppCountryLayerChange,
        modifier = modifier,
        readerPackages = KnownPackages.COUNTRY_READERS,
        liveButDisarmedText = stringResource(R.string.layer_still_live),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = state.layers.carrierNameOverride,
                    enabled = !state.isBusy,
                    role = Role.Checkbox,
                    onValueChange = actions.onCarrierNameOverrideChange,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = state.layers.carrierNameOverride,
                onCheckedChange = null,
                enabled = !state.isBusy,
            )
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    text = stringResource(R.string.rename_sim_title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                // The old label said "Also override the display name", which named a field rather than
                // an effect and left people unable to guess what ticking it would do.
                Text(
                    text = stringResource(R.string.rename_sim_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // This changes with the Network switch while the Country section is already expanded. Animate
        // both visibility and height so the card does not jump when the warning enters or leaves.
        AnimatedVisibility(
            visible = state.layers.simIdentity || sim?.simLayerLive == true,
            enter = fadeIn(animationSpec = motion.fastEffectsSpec()) +
                expandVertically(animationSpec = motion.defaultSpatialSpec()),
            exit = fadeOut(animationSpec = motion.fastEffectsSpec()) +
                shrinkVertically(animationSpec = motion.defaultSpatialSpec()),
        ) {
            Column {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.country_network_trigger_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/** The specialist switch: the network code the SIM claims to be on. */
@Composable
private fun NetworkLayer(
    state: OverrideUiState,
    actions: OverrideActions,
    modifier: Modifier = Modifier,
) {
    val sim = state.selectedSim
    val motion = MaterialTheme.motionScheme
    LayerSection(
        title = stringResource(R.string.network_layer_title),
        subtitle = listOf(
            stringResource(R.string.network_layer_subtitle),
            state.mccMnc,
        ).filter { it.isNotBlank() }.joinToString(" · "),
        enabled = state.layers.simIdentity,
        applied = sim?.simLayerLive == true,
        accent = MaterialTheme.colorScheme.primary,
        controlsEnabled = !state.isBusy,
        onEnabledChange = actions.onSimIdentityLayerChange,
        modifier = modifier,
        readerPackages = KnownPackages.NETWORK_READERS,
        liveButDisarmedText = stringResource(R.string.layer_still_live),
    ) {
        // The card is open while this changes — selecting the other SIM, or a PIN being entered
        // elsewhere and the state settling to READY — so the line arrives and leaves under animation
        // rather than resizing the section in one frame.
        val notReady = sim != null && !sim.isReady
        var lastNotReady by remember { mutableStateOf<Pair<Int, Int>?>(null) }
        if (notReady) lastNotReady = sim.slotIndex to sim.simState
        AnimatedVisibility(
            visible = notReady,
            enter = fadeIn(animationSpec = motion.fastEffectsSpec()) +
                expandVertically(animationSpec = motion.defaultSpatialSpec()),
            exit = fadeOut(animationSpec = motion.fastEffectsSpec()) +
                shrinkVertically(animationSpec = motion.defaultSpatialSpec()),
        ) {
            lastNotReady?.let { (slotIndex, simState) ->
                Column {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(
                            R.string.network_not_ready,
                            stringResource(R.string.sim_number, slotIndex + 1),
                            stringResource(SimInfo.simStateNameRes(simState)),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.network_reconnect_warning),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

/**
 * The primary action, and the place the busy narration replaces it in.
 *
 * A floating toolbar rather than a flat bar welded to the bottom edge: the form above it is long, and a
 * bar that lifts off the content reads as a control rather than as the end of the page. It remains
 * visible while the form scrolls, so the primary action never requires a reverse swipe to reach.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ActionBar(
    state: OverrideUiState,
    actions: OverrideActions,
) {
    val motion = MaterialTheme.motionScheme
    val scheme = MaterialTheme.colorScheme
    val toolbarColors = FloatingToolbarDefaults.standardFloatingToolbarColors().copy(
        toolbarContainerColor = scheme.surfaceContainerLow,
        toolbarContentColor = scheme.onSurfaceVariant,
    )
    val secondaryButtonColors = ButtonDefaults.outlinedButtonColors(
        containerColor = scheme.surfaceContainerHighest,
        contentColor = scheme.onSurface,
        disabledContainerColor = scheme.surfaceContainerHigh,
        disabledContentColor = scheme.onSurface.copy(alpha = 0.38f),
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        HorizontalFloatingToolbar(
            expanded = true,
            modifier = Modifier.fillMaxWidth(),
            colors = toolbarColors,
        ) {
            // Crossfaded on whether an operation is running, not on the operation's own state.
            // `Crossfade` keys its content on the value it is given, so handing it the BusyState
            // itself would tear the narration down and rebuild it at every stage change — five times
            // per run. The step counter would jump-cut, the progress bar's animation would restart at
            // its new target instead of travelling to it, and the loading indicator would begin its
            // morph again from the top, all while cross-dissolving with a near-identical copy.
            //
            // The stage is therefore read *inside* the running branch, where it recomposes the bar in
            // place. It is held past the end of the run so the copy fading out keeps saying what it
            // said, rather than emptying while still on screen.
            val busy = state.busy
            var lastBusy by remember { mutableStateOf<BusyState?>(null) }
            if (busy != null) lastBusy = busy
            Crossfade(
                targetState = busy == null,
                animationSpec = motion.fastEffectsSpec(),
                label = "actionBar",
            ) { idle ->
                if (idle) {
                    val live = state.selectedSim?.disguised == true
                    // A ButtonGroup rather than a Row: pressing one button widens it and lets the other
                    // yield, so the pair reacts as a unit. The primary action swaps sides once a disguise is
                    // live, and that swap is exactly the moment the extra feedback earns its place — the
                    // button under the thumb should visibly answer when the label beneath it has changed.
                    //
                    // Both items are weighted, which is what makes the empty overflow indicator safe:
                    // Apply and Restore are the screen's two reasons to exist and neither may end up
                    // behind a menu, so they share the row and a long label ellipsizes in place.
                    ButtonGroup(
                        overflowIndicator = {},
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        customItem(
                            buttonGroupContent = {
                                val interaction = remember { MutableInteractionSource() }
                                val modifier = Modifier
                                    .weight(1f)
                                    .animateWidth(interaction)
                                val label = stringResource(
                                    if (live) R.string.action_update_disguise
                                    else R.string.action_start_disguise
                                )
                                if (live) {
                                    OutlinedButton(
                                        onClick = actions.onApply,
                                        shapes = ButtonDefaults.shapes(),
                                        enabled = state.canApply,
                                        colors = secondaryButtonColors,
                                        interactionSource = interaction,
                                        modifier = modifier,
                                    ) {
                                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                } else {
                                    Button(
                                        onClick = actions.onApply,
                                        shapes = ButtonDefaults.shapes(),
                                        enabled = state.canApply,
                                        interactionSource = interaction,
                                        modifier = modifier,
                                    ) {
                                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            },
                            menuContent = {},
                        )
                        customItem(
                            buttonGroupContent = {
                                val interaction = remember { MutableInteractionSource() }
                                val modifier = Modifier
                                    .weight(1f)
                                    .animateWidth(interaction)
                                val label = stringResource(
                                    if (live) R.string.action_end_restore
                                    else R.string.action_restore_saved
                                )
                                if (live) {
                                    Button(
                                        onClick = actions.onRestore,
                                        shapes = ButtonDefaults.shapes(),
                                        enabled = state.canRestore,
                                        interactionSource = interaction,
                                        modifier = modifier,
                                    ) {
                                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = actions.onRestore,
                                        shapes = ButtonDefaults.shapes(),
                                        enabled = state.canRestore,
                                        colors = secondaryButtonColors,
                                        interactionSource = interaction,
                                        modifier = modifier,
                                    ) {
                                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            },
                            menuContent = {},
                        )
                    }
                } else {
                    lastBusy?.let { BusyBar(busy = it, onCancel = actions.onCancel) }
                }
            }
        }
    }
}

/**
 * Named stages rather than a nameless spinner: waiting on Shizuku and waiting on the user's permission
 * grant are indistinguishable from a hang otherwise, and both can last indefinitely.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BusyBar(busy: BusyState, onCancel: () -> Unit) {
    val stages = OverrideRepository.Stage.entries
    val step = stages.indexOf(busy.stage) + 1
    val motion = MaterialTheme.motionScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The morphing indicator, not a spinner: it reads as "working" at a glance and pairs with
            // the stage text rather than competing with it.
            //
            // Keep the content colour tied to the quiet toolbar surface so dynamic palettes do not
            // weaken the stage text or progress indicator.
            LoadingIndicator(
                modifier = Modifier.size(28.dp),
                color = LocalContentColor.current,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(
                    R.string.busy_step,
                    step,
                    stages.size,
                    stringResource(busy.labelRes),
                ),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            if (busy.cancellable) {
                ElasticTextButton(onClick = onCancel) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        // Determinate, and honestly so: the stage list is fixed and the current stage is known, so the
        // bar states step N of M rather than miming activity. That is also why the wave is the right
        // treatment here and was the wrong one on the notification, where nothing was in progress —
        // the amplitude drops to flat as the run completes, so the motion stops when the work does.
        val progress by animateFloatAsState(
            targetValue = step.toFloat() / stages.size,
            animationSpec = motion.defaultSpatialSpec(),
            label = "busyProgress",
        )
        LinearWavyProgressIndicator(
            progress = { progress },
            modifier = Modifier.fillMaxWidth(),
            color = LocalContentColor.current,
            trackColor = LocalContentColor.current.copy(alpha = 0.24f),
        )
    }
}

@Composable
private fun ExperimentalNetworkOperatorBlock(
    state: OverrideUiState,
    actions: OverrideActions,
    modifier: Modifier = Modifier,
) {
    LayerSection(
        title = "Экспериментально · Код и страна сети (Root)",
        subtitle = when {
            !state.usingRoot -> "Требуется Root (su) · недоступно в режиме Shizuku"
            state.spoofNetworkOperatorRoot -> "Активно · тихая подмена gsm.operator.* (resetprop -n)"
            else -> "Выключено · подменяет код и страну сетевого оператора под SIM"
        },
        enabled = state.spoofNetworkOperatorRoot && state.usingRoot,
        applied = state.spoofNetworkOperatorRoot && state.usingRoot && state.selectedSim?.disguised == true,
        accent = MaterialTheme.colorScheme.secondary,
        controlsEnabled = !state.isBusy && state.usingRoot,
        onEnabledChange = actions.onSpoofNetworkOperatorRootChange,
        modifier = modifier,
    ) {
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Тихо подменяет gsm.operator.numeric, gsm.operator.alpha и gsm.operator.iso-country через resetprop -n под активную SIM-подмену без перезагрузки модема и IMS (LTE, 5G, VoLTE и VoWiFi не рвутся) и мгновенно возвращает MCC/MNC при смене вышки. Чтобы на стоковом Android 12+ также менялась «Страна сетевого оператора» (getNetworkCountryIso), включи встроенный модуль Country IMS в LSPosed только для «Служб телефона» (com.android.phone) и перезагрузи телефон — Google Wallet и остальные приложения трогать не нужно.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!state.usingRoot) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Переключите движок ниже на Root (su), чтобы включить эту экспериментальную функцию.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun WatchdogBlock(
    state: OverrideUiState,
    actions: OverrideActions,
    modifier: Modifier = Modifier,
) {
    LayerSection(
        title = "Автоконтроль и защита от слёта подмены",
        subtitle = if (state.spoofWatchdogEnabled) {
            "Активно · проверка каждые 10 мин и при смене состояния сети (Root / Shizuku)"
        } else {
            "Выключено · фоновый контроль слёта отключён"
        },
        enabled = state.spoofWatchdogEnabled,
        applied = state.spoofWatchdogEnabled && state.selectedSim?.disguised == true,
        accent = MaterialTheme.colorScheme.tertiary,
        controlsEnabled = !state.isBusy,
        onEnabledChange = actions.onSpoofWatchdogChange,
        modifier = modifier,
    ) {
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Автоматически проверяет каждые 10 минут (а также после потери/возврата сети, перерегистрации SIM или выхода из авиарежима), активна ли подмена. Использует постоянную root-сессию и защиту от зацикливания, чтобы не дёргать Root-права повторно.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BootAndRootBlock(
    state: OverrideUiState,
    actions: OverrideActions,
    modifier: Modifier = Modifier,
) {
    LayerSection(
        title = stringResource(R.string.boot_restore_title),
        subtitle = buildString {
            append(stringResource(R.string.boot_restore_subtitle))
            if (state.autoRestoreOnBoot) {
                append(" · +")
                append(state.bootRestoreDelaySeconds)
                append("s")
            }
            if (state.bootRadioHoldEnabled) {
                append(" · RadioHold")
            }
            if (state.autoRestartIntervalMinutes > 0) {
                append(" · ↻")
                append(state.autoRestartIntervalMinutes)
                append("m")
            }
        },
        enabled = state.autoRestoreOnBoot,
        applied = state.autoRestoreOnBoot && state.selectedSim?.disguised == true,
        accent = MaterialTheme.colorScheme.primary,
        controlsEnabled = !state.isBusy,
        onEnabledChange = actions.onAutoRestoreOnBootChange,
        modifier = modifier,
    ) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Ручной выбор движка команд (CommandExecutor): Root (su) или Shizuku",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                PrivilegeMode.ROOT to "Root (su · Magisk/KSU/APatch)",
                PrivilegeMode.SHIZUKU to "Shizuku (Binder)",
            ).forEach { (mode, label) ->
                val selected = (mode == PrivilegeMode.ROOT && state.privilegeMode != PrivilegeMode.SHIZUKU) ||
                    (mode == PrivilegeMode.SHIZUKU && state.privilegeMode == PrivilegeMode.SHIZUKU)
                if (selected) {
                    Button(
                        onClick = { actions.onPrivilegeModeChange(mode) },
                        enabled = !state.isBusy,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    OutlinedButton(
                        onClick = { actions.onPrivilegeModeChange(mode) },
                        enabled = !state.isBusy,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (state.privilegeMode == PrivilegeMode.SHIZUKU && state.autoRestoreOnBoot) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = if (state.overlayPermissionGranted) {
                    "Автооткрытие и сворачивание после ребута (Shizuku): активно (приложение само откроется после перезагрузки, дождётся Shizuku, применит подмену и свернётся в фон)"
                } else {
                    "Для автооткрытия приложения после перезагрузки в режиме Shizuku разрешите «Поверх других окон» (или подключите Shizuku — право выдастся автоматически):"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (state.overlayPermissionGranted) {
                    LocalOverrideColors.current.success
                } else {
                    MaterialTheme.colorScheme.tertiary
                },
            )
            if (!state.overlayPermissionGranted) {
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = actions.onOpenOverlayPermission,
                    enabled = !state.isBusy,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Разрешить «Поверх других окон» (автостарт Shizuku)",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        val rootStatusSummary = when (val root = state.root) {
            is RootStatus.Available -> "Статус Root: isRoot=${root.granted} · UID=0 (${root.manager.label} ${root.version})".trim()
            is RootStatus.Denied -> "Статус Root: isRoot=false · доступ отклонён (${root.manager.label})"
            RootStatus.NotAvailable -> "Статус Root: su не найден или доступ ещё не запрошен"
        }
        Text(
            text = rootStatusSummary,
            style = MaterialTheme.typography.bodySmall,
            color = if ((state.root as? RootStatus.Available)?.granted == true) {
                LocalOverrideColors.current.success
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = actions.onRequestRootInteractive,
                enabled = !state.isBusy,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = "Запросить Root (su)",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = actions.onOpenRootManager,
                enabled = !state.isBusy,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = "Открыть Magisk / KSU",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = state.bootRadioHoldEnabled,
                    enabled = !state.isBusy,
                    role = Role.Checkbox,
                    onValueChange = actions.onBootRadioHoldChange,
                )
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = state.bootRadioHoldEnabled,
                onCheckedChange = null,
                enabled = !state.isBusy,
            )
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    text = "Режим полёта до 30 сек после ребута (Root)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "При наличии Root (su) после перезагрузки включает стандартный авиарежим (максимум на 30 секунд без отключения модема) и выключает его сразу после готовности подмены или по истечении 30 секунд.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = state.bootRestoreDelaySeconds.toString(),
                onValueChange = { raw ->
                    raw.filter(Char::isDigit).toIntOrNull()?.let(actions.onBootRestoreDelayChange)
                },
                label = { Text(stringResource(R.string.boot_restore_delay_title)) },
                singleLine = true,
                enabled = !state.isBusy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = state.autoRestartIntervalMinutes.toString(),
                onValueChange = { raw ->
                    raw.filter(Char::isDigit).toIntOrNull()?.let(actions.onAutoRestartIntervalChange)
                },
                label = { Text(stringResource(R.string.auto_restart_interval_title)) },
                singleLine = true,
                enabled = !state.isBusy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = actions.onCheckUpdates,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                imageVector = Icons.Filled.Refresh,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Проверить обновления (GitHub Releases)",
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = actions.onOpenLogs,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                imageVector = Icons.Filled.Settings,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Журнал фоновых событий (Открыть / Отправить логи)",
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = actions.onEmergencyRepairModem,
            enabled = !state.isBusy,
            shapes = ButtonDefaults.shapes(),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.error,
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Экстренное восстановление сети и модема (Сброс залипаний)",
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun UpdateAvailableBanner(
    state: AppUpdateUiState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val headline = when (state) {
        is AppUpdateUiState.Available -> "Доступно обновление ${state.release.tagName}"
        is AppUpdateUiState.Downloading -> "Скачивание ${state.release.tagName} (${state.progressPercent}%)"
        is AppUpdateUiState.ReadyToInstall -> "Обновление ${state.release.tagName} готово к установке"
        else -> return
    }
    val subline = when (state) {
        is AppUpdateUiState.Available -> "GitHub Releases · нажмите, чтобы посмотреть изменения и установить"
        is AppUpdateUiState.Downloading -> "Нажмите, чтобы открыть ход загрузки"
        is AppUpdateUiState.ReadyToInstall -> "Нажмите, чтобы установить скачанный APK"
        else -> ""
    }
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Refresh,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = headline,
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = subline,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                )
            }
        }
    }
}

@Composable
private fun DeviceLine(device: DeviceInfo, modifier: Modifier = Modifier) {
    Text(
        modifier = modifier,
        text = stringResource(
            R.string.device_line,
            device.manufacturer,
            device.model,
            device.apiLevel,
            device.appVersion,
        ) + " · " + device.firmware.summaryLabel(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

