package com.riteldevelopment.carriertestoverride.ui.components

import android.icu.text.ListFormatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.data.GitHubRelease
import com.riteldevelopment.carriertestoverride.data.SimInfo
import com.riteldevelopment.carriertestoverride.data.TargetApp
import com.riteldevelopment.carriertestoverride.ui.AppUpdateUiState
import com.riteldevelopment.carriertestoverride.ui.DialogRequest
import java.util.Locale

/**
 * Every confirmation the screen can raise, in one place.
 *
 * Callers own dismissal: the view model's `confirm*` entry points already clear the dialog state, so the
 * confirm buttons deliberately do *not* also call [onDismiss] — doing both would clear it twice and, more
 * importantly, would let the dialog vanish even if a caller decided to keep it up.
 *
 * None of these repeat a warning already shown in the screen state. A dialog that re-states a warning the
 * user has already read trains them to dismiss dialogs without reading. Only the line specific to the
 * pending action is shown.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OverrideDialogs(
    dialog: DialogRequest?,
    appUpdate: AppUpdateUiState = AppUpdateUiState.Idle,
    updateGithubRepo: String = "",
    targetAppsAreDefault: Boolean,
    onDismiss: () -> Unit,
    onConfirmRestore: (SimInfo) -> Unit,
    onConfirmClearAll: (SimInfo) -> Unit,
    onConfirmWipeData: (List<TargetApp>) -> Unit,
    onToggleTargetApp: (String) -> Unit,
    onConfirmTargetApps: (DialogRequest.ChooseTargetApps) -> Unit,
    onResetTargetApps: () -> Unit,
    onRefreshLogs: () -> Unit = {},
    onCopyLogs: () -> Unit = {},
    onShareLogs: () -> Unit = {},
    onClearLogs: () -> Unit = {},
    onCheckUpdates: () -> Unit = {},
    onSaveUpdateRepo: (String) -> Unit = {},
    onDownloadUpdate: (GitHubRelease) -> Unit = {},
    onInstallDownloadedApk: (GitHubRelease, String) -> Unit = { _, _ -> },
    onOpenReleasePage: (String) -> Unit = {},
) {
    when (dialog) {
        null -> Unit

        is DialogRequest.ChooseTargetApps -> TargetAppPickerDialog(
            request = dialog,
            // Offered only once there is a custom list to revert, so the control is never a no-op.
            showReset = !targetAppsAreDefault,
            onToggle = onToggleTargetApp,
            onConfirm = onConfirmTargetApps,
            onReset = onResetTargetApps,
            onDismiss = onDismiss,
        )

        is DialogRequest.ViewLogs -> {
            val scrollState = rememberScrollState()
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Журнал событий (Логи)") },
                text = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = dialog.summary,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 160.dp, max = 360.dp),
                        ) {
                            SelectionContainer {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .verticalScroll(scrollState)
                                        .padding(10.dp),
                                ) {
                                    Text(
                                        text = dialog.content,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            ElasticTextButton(onClick = onRefreshLogs) {
                                Text("Обновить")
                            }
                            ElasticTextButton(onClick = onClearLogs) {
                                Text(
                                    text = "Очистить",
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ElasticTextButton(onClick = onCopyLogs) {
                            Text("Скопировать")
                        }
                        ElasticTextButton(onClick = onShareLogs) {
                            Text("Поделиться")
                        }
                    }
                },
                dismissButton = {
                    ElasticTextButton(onClick = onDismiss) {
                        Text("Закрыть")
                    }
                },
            )
        }

        is DialogRequest.AppUpdate -> {
            AppUpdateDialog(
                state = appUpdate,
                currentRepoSlug = updateGithubRepo,
                onDismiss = onDismiss,
                onCheckAgain = onCheckUpdates,
                onSaveRepo = onSaveUpdateRepo,
                onDownload = onDownloadUpdate,
                onInstall = onInstallDownloadedApk,
                onOpenReleasePage = onOpenReleasePage,
            )
        }

        is DialogRequest.RestoreWithoutMarkers -> {
            val sim = dialog.sim
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.dialog_restore_without_markers_title)) },
                text = {
                    Text(stringResource(R.string.dialog_restore_without_markers_body))
                },
                confirmButton = {
                    ElasticTextButton(onClick = { onConfirmRestore(sim) }) {
                        Text(stringResource(R.string.dialog_restore_anyway))
                    }
                },
                dismissButton = {
                    ElasticTextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_cancel))
                    }
                },
            )
        }

        is DialogRequest.ConfirmClearAll -> {
            val sim = dialog.sim
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.dialog_clear_all_title)) },
                text = { Text(clearAllDialogBody(sim)) },
                confirmButton = {
                    ElasticTextButton(onClick = { onConfirmClearAll(sim) }) {
                        // This wipes overrides this tool never wrote and cannot rebuild, so the confirm
                        // label is tinted error. The button stays a TextButton: a filled destructive
                        // button would out-weight "Cancel" and make the safe choice the harder one to hit.
                        Text(
                            text = stringResource(R.string.action_clear),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                },
                dismissButton = {
                    ElasticTextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_cancel))
                    }
                },
            )
        }

        is DialogRequest.ConfirmWipeData -> {
            val apps = dialog.apps
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.dialog_erase_data_title)) },
                text = {
                    Text(
                        stringResource(
                            R.string.dialog_erase_data_body,
                            ListFormatter.getInstance(LocalConfiguration.current.locales[0])
                                .format(apps.map { it.label }),
                        )
                    )
                },
                confirmButton = {
                    ElasticTextButton(onClick = { onConfirmWipeData(apps) }) {
                        Text(
                            text = stringResource(R.string.action_erase),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                },
                dismissButton = {
                    ElasticTextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_cancel))
                    }
                },
            )
        }
    }
}

@Composable
private fun clearAllDialogBody(sim: SimInfo): AnnotatedString =
    AnnotatedString(stringResource(R.string.dialog_clear_all_body, sim.subId))

@Composable
private fun AppUpdateDialog(
    state: AppUpdateUiState,
    currentRepoSlug: String,
    onDismiss: () -> Unit,
    onCheckAgain: () -> Unit,
    onSaveRepo: (String) -> Unit,
    onDownload: (GitHubRelease) -> Unit,
    onInstall: (GitHubRelease, String) -> Unit,
    onOpenReleasePage: (String) -> Unit,
) {
    val notesScroll = rememberScrollState()
    var editingRepo by remember(state) {
        mutableStateOf(state is AppUpdateUiState.RepoNotConfigured)
    }
    var repoInput by remember(currentRepoSlug, editingRepo) {
        mutableStateOf(currentRepoSlug)
    }
    val activeRepo = when (state) {
        is AppUpdateUiState.Checking -> state.repoSlug
        is AppUpdateUiState.UpToDate -> state.repoSlug
        is AppUpdateUiState.NoReleases -> state.repoSlug
        is AppUpdateUiState.Available -> state.repoSlug
        is AppUpdateUiState.Downloading -> state.repoSlug
        is AppUpdateUiState.ReadyToInstall -> state.repoSlug
        is AppUpdateUiState.Error -> state.repoSlug
        AppUpdateUiState.Idle, AppUpdateUiState.RepoNotConfigured -> currentRepoSlug
    }
    val title = when (state) {
        AppUpdateUiState.Idle, is AppUpdateUiState.Checking -> "Проверка обновлений"
        AppUpdateUiState.RepoNotConfigured -> "Укажите репозиторий GitHub"
        is AppUpdateUiState.UpToDate -> "Установлена актуальная версия"
        is AppUpdateUiState.NoReleases -> "Релизы не найдены"
        is AppUpdateUiState.Available -> "Доступно обновление ${state.release.tagName}"
        is AppUpdateUiState.Downloading -> "Скачивание ${state.release.tagName}..."
        is AppUpdateUiState.ReadyToInstall -> "Обновление готово к установке"
        is AppUpdateUiState.Error -> "Ошибка проверки обновлений"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                when (state) {
                    AppUpdateUiState.Idle, is AppUpdateUiState.Checking -> {
                        Text(
                            text = if (activeRepo.isNotBlank()) {
                                "Подключение к GitHub Releases ($activeRepo)..."
                            } else {
                                "Подключение к GitHub Releases..."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    AppUpdateUiState.RepoNotConfigured -> {
                        Text(
                            text = "Сборка выполнена без привязки к GitHub Actions. Введите репозиторий вашего проекта в формате владелец/репозиторий (или вставьте ссылку на GitHub) — выбор сохранится навсегда.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }

                    is AppUpdateUiState.UpToDate -> {
                        Text(
                            text = "Репозиторий: ${state.repoSlug}\nТекущая версия: ${state.currentVersion}\nПоследний релиз на GitHub: ${state.latestTag}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }

                    is AppUpdateUiState.NoReleases -> {
                        Text(
                            text = "Во вкладке Releases репозитория ${state.repoSlug} пока нет опубликованных релизов.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }

                    is AppUpdateUiState.Available -> {
                        val asset = state.release.apkAsset
                        val sizeMb = asset?.sizeBytes?.takeIf { it > 0L }?.let {
                            String.format(Locale.US, " (%.1f МБ)", it / (1024.0 * 1024.0))
                        }.orEmpty()
                        Text(
                            text = "Репозиторий: ${state.repoSlug}\nТекущая версия: ${state.currentVersion}\nНовая версия: ${state.release.tagName}" +
                                if (state.release.isPrerelease) " (pre-release)" else "",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (asset != null) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Файл APK: ${asset.name}$sizeMb",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "В этом релизе нет прикреплённого .apk файла — можно открыть страницу релиза в браузере.",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (state.release.body.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = "Список изменений:",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(4.dp))
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 220.dp),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .verticalScroll(notesScroll)
                                        .padding(10.dp),
                                ) {
                                    Text(
                                        text = state.release.body,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }

                    is AppUpdateUiState.Downloading -> {
                        val fileName = state.release.apkAsset?.name.orEmpty()
                        Text(
                            text = "Загрузка $fileName: ${state.progressPercent}%",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(12.dp))
                        if (state.progressPercent in 1..99) {
                            LinearProgressIndicator(
                                progress = { state.progressPercent / 100f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }

                    is AppUpdateUiState.ReadyToInstall -> {
                        Text(
                            text = if (state.needsInstallPermission) {
                                "APK ${state.release.tagName} скачан. Разрешите установку из неизвестных источников для этого приложения в открывшихся настройках, затем нажмите «Установить APK»."
                            } else {
                                "APK ${state.release.tagName} скачан и передан установщику Android. Если окно установки не открылось, нажмите «Установить APK»."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }

                    is AppUpdateUiState.Error -> {
                        if (state.repoSlug.isNotBlank()) {
                            Text(
                                text = "Репозиторий: ${state.repoSlug}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(4.dp))
                        }
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                if (editingRepo && state !is AppUpdateUiState.Downloading && state !is AppUpdateUiState.Checking) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = repoInput,
                        onValueChange = { repoInput = it },
                        singleLine = true,
                        label = { Text("GitHub репозиторий (owner/repo)") },
                        placeholder = { Text("username/my-repo") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        ElasticTextButton(onClick = {
                            editingRepo = false
                            onSaveRepo(repoInput)
                        }) {
                            Text("Сохранить и проверить")
                        }
                    }
                } else if (state !is AppUpdateUiState.Downloading && state !is AppUpdateUiState.Checking && state !is AppUpdateUiState.RepoNotConfigured) {
                    Spacer(Modifier.height(8.dp))
                    ElasticTextButton(onClick = { editingRepo = true }) {
                        Text("Изменить репозиторий GitHub")
                    }
                }
            }
        },
        confirmButton = {
            when (state) {
                is AppUpdateUiState.Available -> {
                    if (state.release.apkAsset != null) {
                        ElasticTextButton(onClick = { onDownload(state.release) }) {
                            Text("Скачать и установить")
                        }
                    } else {
                        ElasticTextButton(onClick = { onOpenReleasePage(state.release.htmlUrl) }) {
                            Text("Открыть релиз")
                        }
                    }
                }
                is AppUpdateUiState.ReadyToInstall -> {
                    ElasticTextButton(onClick = { onInstall(state.release, state.apkPath) }) {
                        Text("Установить APK")
                    }
                }
                is AppUpdateUiState.UpToDate -> {
                    val latestWithApk = state.latestRelease?.takeIf { it.apkAsset != null }
                    if (latestWithApk != null) {
                        ElasticTextButton(onClick = { onDownload(latestWithApk) }) {
                            Text("Скачать ${state.latestTag}")
                        }
                    } else if (state.releaseUrl.isNotBlank()) {
                        ElasticTextButton(onClick = { onOpenReleasePage(state.releaseUrl) }) {
                            Text("Открыть GitHub")
                        }
                    }
                }
                is AppUpdateUiState.NoReleases -> {
                    if (state.releasesUrl.isNotBlank()) {
                        ElasticTextButton(onClick = { onOpenReleasePage(state.releasesUrl) }) {
                            Text("Открыть Releases")
                        }
                    }
                }
                is AppUpdateUiState.Error -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ElasticTextButton(onClick = onCheckAgain) {
                            Text("Повторить")
                        }
                        if (state.releasesUrl.isNotBlank()) {
                            ElasticTextButton(onClick = { onOpenReleasePage(state.releasesUrl) }) {
                                Text("GitHub")
                            }
                        }
                    }
                }
                AppUpdateUiState.RepoNotConfigured,
                AppUpdateUiState.Idle,
                is AppUpdateUiState.Checking,
                is AppUpdateUiState.Downloading -> Unit
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (state is AppUpdateUiState.Available && state.release.apkAsset != null) {
                    ElasticTextButton(onClick = { onOpenReleasePage(state.release.htmlUrl) }) {
                        Text("GitHub")
                    }
                }
                ElasticTextButton(onClick = onDismiss) {
                    Text("Закрыть")
                }
            }
        },
    )
}
