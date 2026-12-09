package com.riteldevelopment.carriertestoverride.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.data.FirmwareProfile
import com.riteldevelopment.carriertestoverride.data.FirmwareType
import com.riteldevelopment.carriertestoverride.data.GitHubRelease
import com.riteldevelopment.carriertestoverride.data.LayerSelection
import com.riteldevelopment.carriertestoverride.data.OverrideRepository
import com.riteldevelopment.carriertestoverride.data.PrivilegeMode
import com.riteldevelopment.carriertestoverride.data.RootStatus
import com.riteldevelopment.carriertestoverride.data.ShizukuStatus
import com.riteldevelopment.carriertestoverride.data.SimInfo
import com.riteldevelopment.carriertestoverride.data.TargetApp
import com.riteldevelopment.carriertestoverride.data.WipeMode

/** How a result should read: this drives colour and iconography, never the copy itself. */
enum class ResultTone { IDLE, SUCCESS, PARTIAL, ERROR }

/**
 * The text shown in the result panel. [detail] is the multi-line report produced by the privileged
 * service; [probe] is the runtime capability dump, kept separate so it can be collapsed.
 */
data class ResultState(
    val headline: LocalizedText,
    val detail: String? = null,
    val probe: String? = null,
    val tone: ResultTone = ResultTone.IDLE,
    val diagnostic: DiagnosticReport? = null,
) {
    companion object {
        val Initial = ResultState(LocalizedText.Empty, tone = ResultTone.IDLE)
    }
}

/** Text that stays tied to a resource until Compose resolves it under the current app locale. */
sealed interface LocalizedText {
    @Composable
    fun resolve(): String

    @Composable
    fun ifBlank(defaultValue: @Composable () -> String): String {
        val resolved = resolve()
        return if (resolved.isBlank()) defaultValue() else resolved
    }

    fun resolveWith(resolver: (id: Int, args: List<Any>) -> String): String

    data class Resource(
        @param:StringRes val id: Int,
        val args: List<Any> = emptyList(),
    ) : LocalizedText {
        @Composable
        override fun resolve(): String {
            val resolvedArgs = ArrayList<Any>(args.size)
            for (arg in args) {
                resolvedArgs += if (arg is LocalizedText) arg.resolve() else arg
            }
            return stringResource(id, *resolvedArgs.toTypedArray())
        }

        override fun resolveWith(resolver: (id: Int, args: List<Any>) -> String): String {
            val resolvedArgs = args.map { arg ->
                if (arg is LocalizedText) arg.resolveWith(resolver) else arg
            }
            return resolver(id, resolvedArgs)
        }
    }

    data class Literal(val value: String) : LocalizedText {
        @Composable
        override fun resolve(): String = value

        override fun resolveWith(resolver: (id: Int, args: List<Any>) -> String): String = value
    }

    data object Empty : LocalizedText {
        @Composable
        override fun resolve(): String = ""

        override fun resolveWith(resolver: (id: Int, args: List<Any>) -> String): String = ""
    }

    companion object {
        fun resource(@StringRes id: Int, vararg args: Any): LocalizedText =
            Resource(id, args.toList())
    }
}

/** A modal request that needs an explicit user decision. */
sealed interface DialogRequest {
    /** This tool has no record of an override on this SIM, but the user asked to restore anyway. */
    data class RestoreWithoutMarkers(val sim: SimInfo) : DialogRequest

    /** Wipes persistent CarrierConfig overrides too, including other tools'. */
    data class ConfirmClearAll(val sim: SimInfo) : DialogRequest

    /** Erasing an app's data signs the user out of it, so it is never one tap away. */
    data class ConfirmWipeData(val apps: List<TargetApp>) : DialogRequest

    /**
     * Choosing which apps apply, restore and the panel act on.
     *
     * [available] arrives asynchronously — enumerating and labelling every launchable app is too slow
     * for the main thread — so the dialog opens empty with [loading] set and fills in. Opening it
     * immediately and admitting it is still reading beats a button that appears dead for a second.
     *
     * [selected] is the working set, not the saved one: it changes as boxes are ticked and is only
     * written to storage when the user confirms, so dismissing the dialog changes nothing.
     */
    data class ChooseTargetApps(
        val available: List<TargetApp>,
        val selected: Set<String>,
        val loading: Boolean,
    ) : DialogRequest

    /** Shows persistent background event logs with copy, share, refresh and clear actions. */
    data class ViewLogs(
        val content: String,
        val summary: String,
    ) : DialogRequest

    /** Shows GitHub Releases update status, changelog, download progress and install actions. */
    data object AppUpdate : DialogRequest
}

/** State of the GitHub Releases in-app updater. */
sealed interface AppUpdateUiState {
    data object Idle : AppUpdateUiState
    data class Checking(val repoSlug: String) : AppUpdateUiState
    data class UpToDate(
        val currentVersion: String,
        val latestTag: String,
        val releaseUrl: String,
        val repoSlug: String,
        val latestRelease: GitHubRelease? = null,
    ) : AppUpdateUiState
    data class NoReleases(
        val releasesUrl: String,
        val repoSlug: String,
    ) : AppUpdateUiState
    data object RepoNotConfigured : AppUpdateUiState
    data class Available(
        val release: GitHubRelease,
        val currentVersion: String,
        val repoSlug: String,
    ) : AppUpdateUiState
    data class Downloading(
        val release: GitHubRelease,
        val progressPercent: Int,
        val repoSlug: String,
    ) : AppUpdateUiState
    data class ReadyToInstall(
        val release: GitHubRelease,
        val apkPath: String,
        val needsInstallPermission: Boolean,
        val repoSlug: String,
    ) : AppUpdateUiState
    data class Error(
        val message: String,
        val releasesUrl: String,
        val repoSlug: String,
    ) : AppUpdateUiState
}

/**
 * A one-tap region above the picker.
 *
 * [recent] separates "you applied this before" from "this is a common destination", which the chip row
 * shows differently — the first is the user's own history and earns the front of the row.
 */
data class QuickPick(val preset: RegionPreset, val recent: Boolean)

/** Progress narration while an operation walks through its preconditions. */
data class BusyState(val stage: OverrideRepository.Stage) {
    @get:StringRes
    val labelRes: Int
        get() = when (stage) {
            OverrideRepository.Stage.HOST -> R.string.busy_host
            OverrideRepository.Stage.SHIZUKU -> R.string.busy_shizuku
            OverrideRepository.Stage.PERMISSION -> R.string.busy_permission
            OverrideRepository.Stage.BINDING -> R.string.busy_binding
            OverrideRepository.Stage.RUNNING -> R.string.busy_running
        }

    /** Only the wait-for-Shizuku stage can last indefinitely, so only it offers a cancel affordance. */
    val cancellable: Boolean
        get() = stage == OverrideRepository.Stage.SHIZUKU ||
            stage == OverrideRepository.Stage.PERMISSION
}

/** Static facts about the phone and this build, shown once at the foot of the screen. */
data class DeviceInfo(
    val manufacturer: String,
    val model: String,
    val apiLevel: Int,
    val appVersion: String,
    val firmware: FirmwareProfile = FirmwareProfile(
        type = FirmwareType.SAMSUNG_ONEUI,
        displayName = "Samsung One UI (Stock)",
        isStockRom = true,
        isAospBased = false,
        romVersionLabel = "One UI",
    ),
)

enum class MainScreenTab {
    REGION_OVERRIDE,
    PIXEL_IMS,
}

data class OverrideUiState(
    val activeTab: MainScreenTab = MainScreenTab.REGION_OVERRIDE,
    val shizuku: ShizukuStatus = ShizukuStatus.NotRunning,
    val root: RootStatus = RootStatus.NotAvailable,
    val privilegeMode: PrivilegeMode = PrivilegeMode.ROOT,
    val sims: List<SimInfo> = emptyList(),
    /** Hardware slots, not subscriptions found — an unused slot still gets a placeholder. */
    val slotCount: Int = 2,
    val selectedSubId: Int = -1,
    val simScanError: String? = null,
    /** The chosen catalog entry, or null once the user has typed a value of their own. */
    val presetId: String? = RegionPresets.DEFAULT.id,
    val mccMnc: String = RegionPresets.DEFAULT.mccMnc,
    val countryIso: String = RegionPresets.DEFAULT.countryIso,
    val carrierName: String = RegionPresets.DEFAULT.carrier,
    val layers: LayerSelection = LayerSelection(
        simIdentity = true,
        appCountry = true,
        carrierNameOverride = true,
    ),
    val autoRestoreOnBoot: Boolean = true,
    val bootRadioHoldEnabled: Boolean = true,
    val spoofWatchdogEnabled: Boolean = true,
    val spoofNetworkOperatorRoot: Boolean = false,
    val bootRestoreDelaySeconds: Int = 15,
    val autoRestartIntervalMinutes: Int = 0,
    val inflateSignalStrength: Boolean = false,
    val forceLtePlusAggregation: Boolean = false,
    val honestNetworkAndSignal: Boolean = false,
    val customRatIconsEnabled: Boolean = false,
    val isSamsungOneUi: Boolean = false,
    val pixelImsConfig: com.riteldevelopment.carriertestoverride.data.PixelImsConfig =
        com.riteldevelopment.carriertestoverride.data.PixelImsConfig(),
    val imsRegistered: Boolean = true,
    /** Preset ids applied before, newest first. Hand-typed targets have no id and are not recorded. */
    val recentPresetIds: List<String> = emptyList(),
    val targetApps: List<TargetApp> = emptyList(),
    /** False once the user has chosen their own target list, which is when "reset" starts meaning something. */
    val targetAppsAreDefault: Boolean = true,
    val wipeMode: WipeMode = WipeMode.NONE,
    val relaunchApps: Boolean = true,
    val notificationPromptDue: Boolean = false,
    val overlayPermissionGranted: Boolean = true,
    val shizukuBootAutoRestoreActive: Boolean = false,
    val shouldAutoMinimizeToBack: Boolean = false,
    val busy: BusyState? = null,
    val result: ResultState = ResultState.Initial,
    val updateGithubRepo: String = "",
    val appUpdate: AppUpdateUiState = AppUpdateUiState.Idle,
    val dialog: DialogRequest? = null,
    val device: DeviceInfo,
) {
    val selectedSim: SimInfo? get() = sims.firstOrNull { it.subId == selectedSubId }

    val selectedSimIndex: Int
        get() = sims.indexOfFirst { it.subId == selectedSubId }.coerceAtLeast(0)

    val usingRoot: Boolean
        get() = privilegeMode == PrivilegeMode.ROOT ||
            (privilegeMode == PrivilegeMode.AUTO && root is RootStatus.Available && root.granted)

    val preset: RegionPreset? get() = RegionPresets.byId(presetId)

    val quickPicks: List<QuickPick>
        get() {
            val recent = recentPresetIds.mapNotNull(RegionPresets::byId)
            val recentIds = recent.mapTo(HashSet()) { it.id }
            return recent.map { QuickPick(it, recent = true) } +
                RegionPresets.COMMON
                    .filterNot { it.id in recentIds }
                    .map { QuickPick(it, recent = false) }
        }

    val isBusy: Boolean get() = busy != null

    val canApply: Boolean
        get() = !isBusy && selectedSim != null &&
            selectedSim?.flags?.uncertain != true &&
            (!layers.simIdentity || selectedSim?.isReady == true)

    val canApplyBothSims: Boolean
        get() = !isBusy && sims.size >= 2 &&
            sims.none { it.flags.uncertain } &&
            (!layers.simIdentity || sims.all { it.isReady })

    val canRestore: Boolean get() = !isBusy && selectedSim != null

    val canClearAll: Boolean get() = !isBusy && selectedSim != null
}
