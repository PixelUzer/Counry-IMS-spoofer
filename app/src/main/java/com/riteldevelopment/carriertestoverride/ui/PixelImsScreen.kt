package com.riteldevelopment.carriertestoverride.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riteldevelopment.carriertestoverride.data.PixelImsConfig
import com.riteldevelopment.carriertestoverride.data.SimInfo
import com.riteldevelopment.carriertestoverride.ui.components.BlockGap
import com.riteldevelopment.carriertestoverride.ui.components.SimSelector

/**
 * Second main screen integrated from `https://github.com/ryfineZ/carrier-ims-for-pixel`
 * ("Carrier IMS for Pixel"), built in the exact Material 3 Expressive style of `SamsungRegionOverride`.
 *
 * Provides:
 * - Dual SIM selector (`SIM 1` / `SIM 2`) + explicit "Редактировать обе SIM одновременно" (`Sync SIMs`) toggle.
 * - Live IMS Registration status & 1-tap `Restart IMS` (`ITelephony.resetIms`).
 * - Full CarrierConfig IMS & 5G patch switches: VoLTE, VoWiFi, VoNR (5G Voice), VT (Video Calling),
 *   Cross-SIM Calling, UT Supplementary Services, 5G NR (NSA/SA), 5GA/5G+ Icon (110 MHz NR Advanced),
 *   5G Signal Strength Thresholds, Show 4G for LTE, and TikTok Network Fix.
 * - Extra Tools (`ApnModifier`, `CaptivePortalFixer`) executed via the unified [CommandExecutor] (`Root (su)` or `Shizuku`).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PixelImsScreen(
    contentPadding: PaddingValues,
    sims: List<SimInfo>,
    slotCount: Int = 2,
    selectedSubId: Int = -1,
    selectedSimIndex: Int,
    scanError: String? = null,
    imsConfig: PixelImsConfig,
    imsRegistered: Boolean,
    isBusy: Boolean,
    inflateSignalStrength: Boolean = false,
    forceLtePlusAggregation: Boolean = false,
    honestNetworkAndSignal: Boolean = false,
    customRatIconsEnabled: Boolean = false,
    usingRoot: Boolean = false,
    isSamsungOneUi: Boolean = false,
    onInflateSignalStrengthChange: (Boolean) -> Unit = {},
    onForceLtePlusAggregationChange: (Boolean) -> Unit = {},
    onHonestNetworkAndSignalChange: (Boolean) -> Unit = {},
    onCustomRatIconsChange: (Boolean) -> Unit = {},
    onSelectSim: (Int) -> Unit,
    onConfigChange: (PixelImsConfig) -> Unit,
    onApplyIms: () -> Unit,
    onResetIms: () -> Unit,
    onRestartImsRegistration: () -> Unit,
    onInjectDefaultApn: () -> Unit,
    onApplyCaptivePortalFix: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(BlockGap),
    ) {
        // 1. Dual SIM Selector + "Редактировать обе SIM одновременно" (Sync SIMs)
        item("ims-sims") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SimSelector(
                    sims = sims,
                    slotCount = slotCount,
                    selectedSubId = selectedSubId,
                    scanError = scanError,
                    enabled = !isBusy,
                    onSelect = onSelectSim,
                )

                Surface(
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Редактировать обе SIM одновременно (Sync SIMs)",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = if (imsConfig.syncBothSims) {
                                    "Настройки IMS, VoLTE, VoWiFi и 5G применяются сразу к SIM 1 и SIM 2"
                                } else {
                                    "Настройки применяются только к выбранному слоту SIM ${selectedSimIndex + 1}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = imsConfig.syncBothSims,
                            enabled = !isBusy,
                            onCheckedChange = { onConfigChange(imsConfig.copy(syncBothSims = it)) },
                        )
                    }
                }
            }
        }

        // 2. IMS Registration Status Card & Manual Restart IMS
        item("ims-status") {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Статус регистрации IMS (Pixel / AOSP)",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = if (imsRegistered) {
                                    "Зарегистрирован (VoLTE / VoWiFi / VoNR активны)"
                                } else {
                                    "Ожидание регистрации IMS"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        OutlinedButton(
                            onClick = onRestartImsRegistration,
                            enabled = !isBusy,
                            shapes = ButtonDefaults.shapes(),
                        ) {
                            Text("Перезапустить IMS", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        // 3. Voice & IMS Features Card (VoLTE, VoWiFi, VoNR, VT, Cross-SIM, UT)
        item("ims-voice-features") {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "ГОЛОСОВЫЕ ФУНКЦИИ IMS (CARRIER-IMS-FOR-PIXEL)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )

                    ImsToggleRow(
                        title = "VoLTE (4G HD Voice)",
                        subtitle = "Включает голосовые вызовы высокой чёткости в сети 4G LTE",
                        checked = imsConfig.enableVoLTE,
                        enabled = !isBusy,
                        onCheckedChange = { onConfigChange(imsConfig.copy(enableVoLTE = it)) },
                    )
                    ImsToggleRow(
                        title = "VoWiFi (Wi-Fi Calling / WFC)",
                        subtitle = "Разрешает звонки и SMS через Wi-Fi, включая режим «Только Wi-Fi»",
                        checked = imsConfig.enableVoWiFi,
                        enabled = !isBusy,
                        onCheckedChange = { onConfigChange(imsConfig.copy(enableVoWiFi = it)) },
                    )
                    ImsToggleRow(
                        title = "VoNR (5G Standalone Voice)",
                        subtitle = "Активирует передачу голоса напрямую через 5G SA без отката в 4G",
                        checked = imsConfig.enableVoNR,
                        enabled = !isBusy,
                        onCheckedChange = { onConfigChange(imsConfig.copy(enableVoNR = it)) },
                    )
                    ImsToggleRow(
                        title = "VT (Видеозвонки IMS)",
                        subtitle = "Нативные видеовызовы оператора через штатную звонилку",
                        checked = imsConfig.enableVT,
                        enabled = !isBusy,
                        onCheckedChange = { onConfigChange(imsConfig.copy(enableVT = it)) },
                    )
                    ImsToggleRow(
                        title = "Cross-SIM Calling (Dual SIM Backup Calling)",
                        subtitle = "Звонки одной SIM через мобильный интернет второй SIM-карты",
                        checked = imsConfig.enableCrossSIM,
                        enabled = !isBusy,
                        onCheckedChange = { onConfigChange(imsConfig.copy(enableCrossSIM = it)) },
                    )
                    ImsToggleRow(
                        title = "UT (Дополнительные услуги связи)",
                        subtitle = "Управление переадресацией и ожиданием вызова через IMS XCAP",
                        checked = imsConfig.enableUT,
                        enabled = !isBusy,
                        onCheckedChange = { onConfigChange(imsConfig.copy(enableUT = it)) },
                    )
                }
            }
        }

        // 4. 5G NR & Signal Bar Tweaks
        item("ims-5g-features") {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "СЕТЬ 5G NR, 5GA/5G+ И ИНДИКАЦИЯ СИГНАЛА",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )

                    ImsToggleRow(
                        title = "5G NR (NSA / SA)",
                        subtitle = "Разблокирует режимы 5G Non-Standalone и Standalone в CarrierConfig",
                        checked = imsConfig.enable5GNR,
                        enabled = !isBusy,
                        onCheckedChange = { onConfigChange(imsConfig.copy(enable5GNR = it)) },
                    )
                    ImsToggleRow(
                        title = "Иконка 5GA / 5G+ (NR Advanced 110 MHz)",
                        subtitle = "Включает отображение 5G+ на Sub-6 диапазонах (n1/n3/n8/n28/n41/n78/n79)",
                        checked = imsConfig.enable5GPlusIcon,
                        enabled = !isBusy,
                        onCheckedChange = { onConfigChange(imsConfig.copy(enable5GPlusIcon = it)) },
                    )
                    ImsToggleRow(
                        title = "Калибровка порогов сигнала 5G (-128..-98 dBm)",
                        subtitle = "Оптимизирует шкалу делений антенны 5G NR SSRSRP",
                        checked = imsConfig.enable5GThreshold,
                        enabled = !isBusy,
                        onCheckedChange = { onConfigChange(imsConfig.copy(enable5GThreshold = it)) },
                    )
                    ImsToggleRow(
                        title = "Показывать значок 4G вместо LTE",
                        subtitle = "Заменяет системный индикатор LTE в строке состояния на 4G / 4G+",
                        checked = imsConfig.enableShow4GForLTE,
                        enabled = !isBusy,
                        onCheckedChange = { onConfigChange(imsConfig.copy(enableShow4GForLTE = it)) },
                    )
                    ImsToggleRow(
                        title = "Честный индикатор сети и сигнала",
                        subtitle = "Отключает фейковый 4G вместо 3G/H+, при 4G и 4G+ с агрегацией отображает LTE и LTE+, отличает маркетинговый 5G от реального 5G+ (n79 в Москве) и возвращает честные пороги шкалы сигнала без завышения полосок",
                        checked = honestNetworkAndSignal,
                        enabled = !isBusy,
                        onCheckedChange = onHonestNetworkAndSignalChange,
                    )
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp),
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                            ImsToggleRow(
                                title = "Значки 2G / 2G+ / 3G / 3G+ в статус-баре (LSPosed)",
                                subtitle = if (usingRoot) {
                                    "G → 2G · E → 2G+ · UMTS/H → 3G · H+ → 3G+. Работает через встроенный модуль LSPosed (область com.android.systemui), можно выключить в любой момент"
                                } else {
                                    "Требуется Root (su) + встроенный модуль Country IMS в LSPosed (com.android.systemui)"
                                },
                                checked = customRatIconsEnabled && usingRoot,
                                enabled = !isBusy && usingRoot,
                                onCheckedChange = onCustomRatIconsChange,
                            )
                        }
                    }
                    ImsToggleRow(
                        title = "5 полосок сигнала (AOSP)",
                        subtitle = "Добавляет inflate_signal_strength_bool = true (при выключении удаляет ключ, возвращая стандартную шкалу оператора)",
                        checked = if (isSamsungOneUi) false else inflateSignalStrength,
                        enabled = !isSamsungOneUi && !isBusy,
                        onCheckedChange = onInflateSignalStrengthChange,
                    )
                    ImsToggleRow(
                        title = "Принудительный LTE+ при агрегации (от 2 каналов)",
                        subtitle = "hide_lte_plus_data_icon_bool = false · lte_plus_threshold_bandwidth_khz_int = 0 · show_4g_for_lte_data_icon_bool = false",
                        checked = if (isSamsungOneUi) false else forceLtePlusAggregation,
                        enabled = !isSamsungOneUi && !isBusy,
                        onCheckedChange = onForceLtePlusAggregationChange,
                    )
                    if (isSamsungOneUi) {
                        Text(
                            text = "Заблокировано: работает только на прошивках AOSP (не поддерживается в Samsung One UI)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }

        // 5. Extra Tools from carrier-ims-for-pixel (APN Injector & Captive Portal Fix)
        item("ims-extra-tools") {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "ДОПОЛНИТЕЛЬНЫЕ ИНСТРУМЕНТЫ PIXEL IMS",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onInjectDefaultApn,
                            enabled = !isBusy,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Восстановить APN", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = { onApplyCaptivePortalFix(false) },
                            enabled = !isBusy,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Captive Portal Fix", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    Spacer(Modifier.height(4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = onApplyIms,
                            enabled = !isBusy,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = if (imsConfig.syncBothSims) {
                                    "Применить IMS (Обе SIM)"
                                } else {
                                    "Применить IMS (SIM ${selectedSimIndex + 1})"
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        OutlinedButton(
                            onClick = onResetIms,
                            enabled = !isBusy,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Сбросить IMS", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    }
}
