import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Check,
  ChevronDown,
  ChevronUp,
  Code2,
  Download,
  Globe,
  MoreVertical,
  Play,
  Radio,
  RefreshCw,
  RotateCcw,
  Shield,
  ShieldAlert,
  ShieldCheck,
  Signal,
  Smartphone,
  Sparkles,
  Terminal,
  Timer,
  Zap,
} from 'lucide-react';
import {
  DEVICE_PROFILES,
  REGION_PRESETS,
  PrivilegeMode,
  RootManagerType,
  SimSlotState,
  WipeMode,
  TargetAppConfig,
  PixelImsConfigState,
  detectFirmwareProfile,
  isSamsungOneUiDetected,
  resolvePrivilegeBackend,
  validateDisguiseInputs,
  clampBootDelaySeconds,
  clampAutoRestartMinutes,
  formatCountdownTimer,
  applyDisguiseToSim,
  applyDisguiseToBothSims,
  requestRootViaLibsu,
  restoreSimOriginal,
  applyPixelImsToSims,
  resetPixelImsOnSims,
  getCountryFlag,
  SavedBootDisguiseConfig,
} from './utils/overrideEngine';
import { SourceCodeDrawer } from './components/SourceCodeDrawer';
import { PixelImsView } from './components/PixelImsView';

export default function App() {
  const [lang, setLang] = useState<'ru' | 'en'>('ru');
  const [activeTab, setActiveTab] = useState<'REGION_OVERRIDE' | 'PIXEL_IMS'>(
    'REGION_OVERRIDE'
  );

  // Device & Firmware state (Defaults to Google Pixel 9 Pro Stock ROM)
  const [selectedDeviceId, setSelectedDeviceId] = useState<string>('pixel-9-pro-stock');
  const currentDevice = useMemo(
    () => DEVICE_PROFILES.find((d) => d.id === selectedDeviceId) || DEVICE_PROFILES[0],
    [selectedDeviceId]
  );
  const firmware = useMemo(() => detectFirmwareProfile(currentDevice), [currentDevice]);
  const isSamsungOneUi = useMemo(
    () => isSamsungOneUiDetected(currentDevice) || firmware.kind === 'SAMSUNG_ONEUI',
    [currentDevice, firmware.kind]
  );

  // Manual Root (su) / Shizuku CommandExecutor state
  const [privilegeMode, setPrivilegeMode] = useState<PrivilegeMode>('ROOT');
  const [rootManager, setRootManager] = useState<RootManagerType>('MAGISK');
  const [rootGranted, setRootGranted] = useState<boolean>(true);
  const [shizukuRunning, setShizukuRunning] = useState<boolean>(true);

  const rootEnv = useMemo(
    () => ({
      manager: rootManager,
      managerVersion:
        rootManager === 'MAGISK'
          ? '28.1 (28100)'
          : rootManager === 'KERNELSU'
          ? '1.0.3 (11986)'
          : rootManager === 'APATCH'
          ? '10950'
          : '',
      packageName:
        rootManager === 'MAGISK'
          ? 'com.topjohnwu.magisk'
          : rootManager === 'KERNELSU'
          ? 'me.weishu.kernelsu'
          : rootManager === 'APATCH'
          ? 'me.bmax.apatch'
          : '',
      suAvailable: rootManager !== 'NONE',
      rootGranted: rootManager !== 'NONE' && rootGranted,
    }),
    [rootManager, rootGranted]
  );

  const shizukuEnv = useMemo(
    () => ({
      installed: true,
      running: shizukuRunning,
      granted: shizukuRunning,
      version: '13.5.4',
    }),
    [shizukuRunning]
  );

  const resolvedPrivilege = useMemo(
    () => resolvePrivilegeBackend(privilegeMode, rootEnv, shizukuEnv),
    [privilegeMode, rootEnv, shizukuEnv]
  );

  // Dual SIM Slots with integrated IMS state
  const [sims, setSims] = useState<SimSlotState[]>([
    {
      slotIndex: 0,
      subId: 2,
      isDefaultData: true,
      isReady: true,
      realMccMnc: '46001',
      realCountryIso: 'cn',
      realCarrierName: 'China Unicom',
      visibleMccMnc: '46001',
      visibleCountryIso: 'cn',
      visibleCarrierName: 'China Unicom',
      simLayerLive: false,
      countryLayerLive: false,
      carrierNameLayerLive: false,
      hasSavedBackup: false,
      imsState: {
        imsRegistered: true,
        volteActive: true,
        vowifiActive: true,
        vonrActive: true,
        vtActive: true,
        crossSimActive: true,
        utActive: true,
        fiveGNrActive: true,
        fiveGPlusIconActive: true,
        fiveGThresholdActive: true,
        show4GForLteActive: false,
        tiktokFixActive: false,
      },
    },
    {
      slotIndex: 1,
      subId: 1,
      isDefaultData: false,
      isReady: true,
      realMccMnc: '46001',
      realCountryIso: 'cn',
      realCarrierName: 'China Unicom',
      visibleMccMnc: '46001',
      visibleCountryIso: 'cn',
      visibleCarrierName: 'China Unicom',
      simLayerLive: false,
      countryLayerLive: false,
      carrierNameLayerLive: false,
      hasSavedBackup: false,
      imsState: {
        imsRegistered: true,
        volteActive: true,
        vowifiActive: true,
        vonrActive: true,
        vtActive: true,
        crossSimActive: true,
        utActive: true,
        fiveGNrActive: true,
        fiveGPlusIconActive: true,
        fiveGThresholdActive: true,
        show4GForLteActive: false,
        tiktokFixActive: false,
      },
    },
  ]);
  const [selectedSimIndex, setSelectedSimIndex] = useState<number>(0);
  const selectedSim = sims[selectedSimIndex] || sims[0];

  // Integrated carrier-ims-for-pixel configuration
  const [pixelImsConfig, setPixelImsConfig] = useState<PixelImsConfigState>(() => {
    let savedInflate = false;
    let savedForceLtePlus = false;
    try {
      savedInflate = window.localStorage.getItem('aosp_inflate_signal_strength') === 'true';
      savedForceLtePlus =
        window.localStorage.getItem('aosp_force_lte_plus_aggregation') === 'true';
    } catch {
      // ignore storage errors
    }
    return {
      syncBothSims: true,
      enableVoLTE: true,
      enableVoWiFi: true,
      enableVT: true,
      enableVoNR: true,
      enableCrossSIM: true,
      enableUT: true,
      enable5GNR: true,
      enable5GThreshold: true,
      enable5GPlusIcon: true,
      enableShow4GForLTE: false,
      inflateSignalStrength: savedInflate,
      forceLtePlusAggregation: savedForceLtePlus,
      enableTikTokNetworkFix: false,
      preferPersistent: false,
      customCarrierName: '',
      customCountryIso: '',
    };
  });

  // Auto-lock and uncheck both AOSP switches when Samsung One UI is detected
  useEffect(() => {
    if (isSamsungOneUi) {
      setPixelImsConfig((prev) =>
        prev.inflateSignalStrength || prev.forceLtePlusAggregation
          ? {
              ...prev,
              inflateSignalStrength: false,
              forceLtePlusAggregation: false,
            }
          : prev
      );
    } else {
      try {
        const savedInflate =
          window.localStorage.getItem('aosp_inflate_signal_strength') === 'true';
        const savedForceLtePlus =
          window.localStorage.getItem('aosp_force_lte_plus_aggregation') === 'true';
        setPixelImsConfig((prev) => ({
          ...prev,
          inflateSignalStrength: savedInflate,
          forceLtePlusAggregation: savedForceLtePlus,
        }));
      } catch {
        // ignore storage errors
      }
    }
  }, [isSamsungOneUi]);

  const handleChangePixelImsConfig = (next: PixelImsConfigState) => {
    const sanitized: PixelImsConfigState = isSamsungOneUi
      ? {
          ...next,
          inflateSignalStrength: false,
          forceLtePlusAggregation: false,
        }
      : next;

    setPixelImsConfig(sanitized);

    if (!isSamsungOneUi) {
      try {
        window.localStorage.setItem(
          'aosp_inflate_signal_strength',
          String(Boolean(sanitized.inflateSignalStrength))
        );
        window.localStorage.setItem(
          'aosp_force_lte_plus_aggregation',
          String(Boolean(sanitized.forceLtePlusAggregation))
        );
      } catch {
        // ignore storage errors
      }
    }
  };

  // Disguise target form state
  const [selectedPresetId, setSelectedPresetId] = useState<string>('kr-skt');
  const [mccMnc, setMccMnc] = useState<string>('45005');
  const [countryIso, setCountryIso] = useState<string>('kr');
  const [carrierName, setCarrierName] = useState<string>('SKTelecom');

  // Collapsible sections
  const [presetMenuOpen, setPresetMenuOpen] = useState<boolean>(false);
  const [customExpanded, setCustomExpanded] = useState<boolean>(false);
  const [targetAppsExpanded, setTargetAppsExpanded] = useState<boolean>(true);
  const [resultExpanded, setResultExpanded] = useState<boolean>(false);
  const [overflowMenuOpen, setOverflowMenuOpen] = useState<boolean>(false);
  const [privilegeDialogOpen, setPrivilegeDialogOpen] = useState<boolean>(false);
  const [sourceDrawerOpen, setSourceDrawerOpen] = useState<boolean>(false);

  // Override Layers
  const [appCountryLayer, setAppCountryLayer] = useState<boolean>(true);
  const [renameSimCard, setRenameSimCard] = useState<boolean>(true);
  const [simOperatorLayer, setSimOperatorLayer] = useState<boolean>(true);

  // Boot Auto-Restore, Boot Radio Hold & Periodic Auto-Restart Settings
  const [autoRestoreOnBoot, setAutoRestoreOnBoot] = useState<boolean>(true);
  const [bootRadioHoldEnabled, setBootRadioHoldEnabled] = useState<boolean>(true);
  const [spoofWatchdogEnabled, setSpoofWatchdogEnabled] = useState<boolean>(true);
  const [bootRestoreDelaySeconds, setBootRestoreDelaySeconds] = useState<number>(15);
  const [autoRestartIntervalMinutes, setAutoRestartIntervalMinutes] = useState<number>(30);
  const [savedBootConfig, setSavedBootConfig] = useState<SavedBootDisguiseConfig | null>({
    subId: 2,
    slotIndex: 0,
    mccMnc: '45005',
    countryIso: 'kr',
    carrierName: 'SKTelecom',
    layers: {
      appCountry: true,
      renameSimCard: true,
      simOperator: true,
    },
    savedAtIso: new Date().toISOString(),
  });
  const [savedBothSimsBootConfigs, setSavedBothSimsBootConfigs] = useState<
    SavedBootDisguiseConfig[]
  >([]);

  // Live Boot Auto-Restore Simulation Countdown & Periodic Auto-Restart Countdown
  const [bootCountdownRemaining, setBootCountdownRemaining] = useState<number | null>(null);
  const [periodicRestartRemainingSec, setPeriodicRestartRemainingSec] = useState<number | null>(
    null
  );

  // Target Apps & Wipe Mode
  const [wipeMode, setWipeMode] = useState<WipeMode>('NONE');
  const [relaunchAfterwards, setRelaunchAfterwards] = useState<boolean>(false);
  const [targetApps, setTargetApps] = useState<TargetAppConfig[]>([
    {
      packageName: 'com.zhiliaoapp.musically',
      label: 'TikTok',
      category: 'COUNTRY',
      installed: true,
      selected: true,
    },
    {
      packageName: 'com.android.vending',
      label: 'Google Play Store',
      category: 'BOTH',
      installed: true,
      selected: true,
    },
    {
      packageName: 'com.sec.android.app.samsungapps',
      label: 'Galaxy Store',
      category: 'NETWORK',
      installed: true,
      selected: true,
    },
    {
      packageName: 'com.samsung.android.voc',
      label: 'Samsung Members',
      category: 'NETWORK',
      installed: true,
      selected: true,
    },
  ]);

  // Busy stage & Result Panel state
  const [busyStage, setBusyStage] = useState<{
    step: number;
    total: number;
    label: string;
  } | null>(null);

  const [lastResult, setLastResult] = useState<{
    status: 'idle' | 'success' | 'restored' | 'error';
    headlineRu: string;
    headlineEn: string;
    sublineRu: string;
    sublineEn: string;
    diagnosticLog: string;
  }>({
    status: 'idle',
    headlineRu: 'Операции ещё не выполнялись.',
    headlineEn: 'Nothing has run yet.',
    sublineRu: 'Выберите пресет и нажмите «Включить подмену» или откройте «Pixel IMS и 5G»',
    sublineEn: 'Select a preset and tap Start disguise or open Pixel IMS & 5G',
    diagnosticLog: '',
  });

  const handleSelectPreset = (presetId: string) => {
    const found = REGION_PRESETS.find((p) => p.id === presetId);
    if (!found) return;
    setSelectedPresetId(found.id);
    setMccMnc(found.mccMnc);
    setCountryIso(found.countryIso);
    setCarrierName(found.carrierName);
    setPresetMenuOpen(false);
  };

  const currentPreset = useMemo(
    () =>
      REGION_PRESETS.find(
        (p) =>
          p.mccMnc === mccMnc.trim() &&
          p.countryIso.toLowerCase() === countryIso.trim().toLowerCase()
      ) || null,
    [mccMnc, countryIso]
  );

  const executeApplyDisguise = (
    triggerSource: 'MANUAL' | 'BOOT_AUTO_RESTORE' | 'SCHEDULED_AUTO_RESTART',
    overrideConfig?: SavedBootDisguiseConfig
  ) => {
    const targetMccMnc = overrideConfig ? overrideConfig.mccMnc : mccMnc;
    const targetIso = overrideConfig ? overrideConfig.countryIso : countryIso;
    const targetCarrier = overrideConfig ? overrideConfig.carrierName : carrierName;
    const targetLayers = overrideConfig
      ? overrideConfig.layers
      : {
          appCountry: appCountryLayer,
          renameSimCard,
          simOperator: simOperatorLayer,
        };

    const validation = validateDisguiseInputs(targetMccMnc, targetIso, targetLayers);
    if (!validation.valid) {
      setLastResult({
        status: 'error',
        headlineRu: validation.reasonRu || 'Ошибка параметров',
        headlineEn: validation.reasonEn || 'Invalid parameters',
        sublineRu: 'Проверьте настройки MCC/MNC и ISO',
        sublineEn: 'Check MCC/MNC and ISO settings',
        diagnosticLog: '',
      });
      return;
    }

    if (!resolvedPrivilege.canProceed) {
      setLastResult({
        status: 'error',
        headlineRu:
          lang === 'ru'
            ? 'Нет доступа к выбранному движку команд (Root / Shizuku)'
            : 'Selected CommandExecutor unavailable (Root / Shizuku)',
        headlineEn: 'Selected CommandExecutor unavailable (Root / Shizuku)',
        sublineRu: resolvedPrivilege.statusLabelRu,
        sublineEn: resolvedPrivilege.statusLabelEn,
        diagnosticLog: '',
      });
      setPrivilegeDialogOpen(true);
      return;
    }

    setBusyStage({
      step: 1,
      total: 3,
      label:
        resolvedPrivilege.activeBackend === 'ROOT'
          ? lang === 'ru'
            ? `Запуск RootSuCommandExecutor (${rootManager} su)...`
            : `Running RootSuCommandExecutor (${rootManager} su)...`
          : lang === 'ru'
          ? 'Запуск ShizukuCommandExecutor (Binder)...'
          : 'Running ShizukuCommandExecutor (Binder)...',
    });

    setTimeout(() => {
      setBusyStage({
        step: 2,
        total: 3,
        label:
          lang === 'ru'
            ? `Запись resetprop + ITelephony + CarrierConfig (${firmware.romLabel})...`
            : `Writing resetprop + ITelephony + CarrierConfig (${firmware.romLabel})...`,
      });
    }, 160);

    setTimeout(() => {
      const targetSlotIndex = overrideConfig ? overrideConfig.slotIndex : selectedSimIndex;
      const targetSim = sims[targetSlotIndex] || sims[0];

      const outcome = applyDisguiseToSim({
        sim: targetSim,
        mccMnc: targetMccMnc,
        countryIso: targetIso,
        carrierName: targetCarrier,
        layers: targetLayers,
        device: currentDevice,
        firmware,
        privilege: resolvedPrivilege,
        bootSettings: {
          autoRestoreOnBoot,
          bootRadioHoldEnabled,
          bootRestoreDelaySeconds,
          autoRestartIntervalMinutes,
        },
        triggerSource,
      });

      setSims((prev) =>
        prev.map((item, idx) => (idx === targetSlotIndex ? outcome.updatedSim : item))
      );
      setSavedBootConfig(outcome.savedBootConfig);
      setBusyStage(null);

      const triggerPrefixRu =
        triggerSource === 'BOOT_AUTO_RESTORE'
          ? bootRadioHoldEnabled && resolvedPrivilege.activeBackend === 'ROOT'
            ? `Восстановлено после рестарта с удержанием радиомодуля (+${bootRestoreDelaySeconds}с) · `
            : `Восстановлено после рестарта (+${bootRestoreDelaySeconds}с) · `
          : triggerSource === 'SCHEDULED_AUTO_RESTART'
          ? `Авторестарт спуфинга по таймеру (${autoRestartIntervalMinutes}м) · `
          : '';
      const triggerPrefixEn =
        triggerSource === 'BOOT_AUTO_RESTORE'
          ? bootRadioHoldEnabled && resolvedPrivilege.activeBackend === 'ROOT'
            ? `Restored after boot with Radio Hold (+${bootRestoreDelaySeconds}s) · `
            : `Restored after boot (+${bootRestoreDelaySeconds}s) · `
          : triggerSource === 'SCHEDULED_AUTO_RESTART'
          ? `Auto-restarted on schedule (${autoRestartIntervalMinutes}m) · `
          : '';

      setLastResult({
        status: 'success',
        headlineRu: `${triggerPrefixRu}Подмена активна (${outcome.updatedSim.visibleCountryIso.toUpperCase()} · ${outcome.updatedSim.visibleMccMnc})`,
        headlineEn: `${triggerPrefixEn}Temporary disguise active (${outcome.updatedSim.visibleCountryIso.toUpperCase()} · ${outcome.updatedSim.visibleMccMnc})`,
        sublineRu: `Исполнитель: ${resolvedPrivilege.executorInterfaceName} · ${firmware.summaryBadge}`,
        sublineEn: `Executor: ${resolvedPrivilege.executorInterfaceName} · ${firmware.summaryBadge}`,
        diagnosticLog: outcome.diagnosticLog,
      });

      if (autoRestartIntervalMinutes > 0) {
        setPeriodicRestartRemainingSec(autoRestartIntervalMinutes * 60);
      }
    }, 340);
  };

  const executeApplyBothSims = (
    triggerSource: 'MANUAL_BOTH_SIMS' | 'BOOT_AUTO_RESTORE' = 'MANUAL_BOTH_SIMS'
  ) => {
    const targetLayers = {
      appCountry: appCountryLayer,
      renameSimCard,
      simOperator: simOperatorLayer,
    };

    const validation = validateDisguiseInputs(mccMnc, countryIso, targetLayers);
    if (!validation.valid) {
      setLastResult({
        status: 'error',
        headlineRu: validation.reasonRu || 'Ошибка параметров',
        headlineEn: validation.reasonEn || 'Invalid parameters',
        sublineRu: 'Проверьте настройки MCC/MNC и ISO',
        sublineEn: 'Check MCC/MNC and ISO settings',
        diagnosticLog: '',
      });
      return;
    }

    if (!resolvedPrivilege.canProceed) {
      setPrivilegeDialogOpen(true);
      return;
    }

    setBusyStage({
      step: 1,
      total: 2,
      label:
        lang === 'ru'
          ? `Применение настроек на обе SIM (SIM 1 + SIM 2) через ${resolvedPrivilege.executorInterfaceName}...`
          : `Applying parameters to both SIMs (SIM 1 + SIM 2) via ${resolvedPrivilege.executorInterfaceName}...`,
    });

    setTimeout(() => {
      const outcome = applyDisguiseToBothSims({
        sims,
        mccMnc,
        countryIso,
        carrierName,
        layers: targetLayers,
        device: currentDevice,
        firmware,
        privilege: resolvedPrivilege,
        bootSettings: {
          autoRestoreOnBoot,
          bootRadioHoldEnabled,
          bootRestoreDelaySeconds,
          autoRestartIntervalMinutes,
        },
        triggerSource,
      });

      setSims(outcome.updatedSims);
      setSavedBootConfig(outcome.savedBootConfigs[0] || null);
      setSavedBothSimsBootConfigs(outcome.savedBootConfigs);
      setBusyStage(null);

      setLastResult({
        status: 'success',
        headlineRu: `Применено на обе SIM (SIM 1 + SIM 2): ${countryIso.toUpperCase()} · ${mccMnc} · ${carrierName || mccMnc}`,
        headlineEn: `Applied to both SIMs (SIM 1 + SIM 2): ${countryIso.toUpperCase()} · ${mccMnc} · ${carrierName || mccMnc}`,
        sublineRu: `Оба профиля сохранены в DeviceProtectedStorage (directBootAware) · Исполнитель: ${resolvedPrivilege.executorInterfaceName}`,
        sublineEn: `Both profiles saved in DeviceProtectedStorage (directBootAware) · Executor: ${resolvedPrivilege.executorInterfaceName}`,
        diagnosticLog: outcome.diagnosticLog,
      });
    }, 280);
  };

  const handleRequestRootInteractive = () => {
    setPrivilegeMode('ROOT');
    if (rootManager === 'NONE') {
      setRootManager('MAGISK');
    }
    setRootGranted(true);
    const probe = requestRootViaLibsu({
      ...rootEnv,
      manager: rootManager === 'NONE' ? 'MAGISK' : rootManager,
      suAvailable: true,
      rootGranted: true,
    });
    setLastResult({
      status: probe.isRoot ? 'success' : 'error',
      headlineRu: probe.statusMessageRu,
      headlineEn: probe.statusMessageEn,
      sublineRu: 'KsuWebUIStandalone · Shell.Builder.create().setFlags(Shell.FLAG_MOUNT_MASTER).build()',
      sublineEn: 'KsuWebUIStandalone · Shell.Builder.create().setFlags(Shell.FLAG_MOUNT_MASTER).build()',
      diagnosticLog: probe.diagnosticLog,
    });
  };

  const executeRestoreOriginal = () => {
    if (!resolvedPrivilege.canProceed) {
      setPrivilegeDialogOpen(true);
      return;
    }

    setBusyStage({
      step: 1,
      total: 2,
      label:
        lang === 'ru'
          ? 'Сброс тестового переопределения SIM, resetprop и CarrierConfig...'
          : 'Clearing SIM test override, resetprop, and CarrierConfig...',
    });

    setTimeout(() => {
      const outcome = restoreSimOriginal({
        sim: selectedSim,
        device: currentDevice,
        firmware,
        privilege: resolvedPrivilege,
      });

      setSims((prev) =>
        prev.map((item, idx) => (idx === selectedSimIndex ? outcome.updatedSim : item))
      );
      setBusyStage(null);
      setPeriodicRestartRemainingSec(null);

      setLastResult({
        status: 'restored',
        headlineRu: `Исходные данные SIM ${selectedSim.slotIndex + 1} восстановлены`,
        headlineEn: `Original SIM ${selectedSim.slotIndex + 1} values restored`,
        sublineRu: `${outcome.updatedSim.realCountryIso.toUpperCase()} · ${outcome.updatedSim.realMccMnc} · ${outcome.updatedSim.realCarrierName}`,
        sublineEn: `${outcome.updatedSim.realCountryIso.toUpperCase()} · ${outcome.updatedSim.realMccMnc} · ${outcome.updatedSim.realCarrierName}`,
        diagnosticLog: outcome.diagnosticLog,
      });
    }, 260);
  };

  // Emergency Network & Modem Repair (clears persistent carrierconfig-override*.xml, cell_on=1, radio enable)
  const handleEmergencyRepairModem = () => {
    setBusyStage({
      step: 1,
      total: 1,
      label:
        lang === 'ru'
          ? 'Экстренный сброс залипания модема, carrierconfig-override*.xml и перезапуск RIL...'
          : 'Emergency reset of stuck modem, carrierconfig-override*.xml, and RIL restart...',
    });

    setTimeout(() => {
      setSims((prev) =>
        prev.map((s) => ({
          ...s,
          visibleMccMnc: s.realMccMnc,
          visibleCountryIso: s.realCountryIso,
          visibleCarrierName: s.realCarrierName,
          simLayerLive: false,
          countryLayerLive: false,
          carrierNameLayerLive: false,
          hasSavedBackup: false,
        }))
      );
      setBusyStage(null);
      setPeriodicRestartRemainingSec(null);

      const repairScript = [
        'settings put global cell_on 1',
        'settings put global airplane_mode_on 0',
        'settings put global enable_cellular_on_boot 1',
        'cmd connectivity airplane-mode disable',
        'cmd phone radio enable',
        'svc data enable',
        'settings delete global sim_country_iso_override',
        'cmd phone clear-carrier-service-package-override -s 1',
        'cmd phone clear-carrier-service-package-override -s 2',
        'rm -f /data/user_de/0/com.android.phone/files/carrierconfig-override*.xml',
        'rm -f /data/user/0/com.android.phone/files/carrierconfig-override*.xml',
        'rm -f /data/vendor/radio/carrierconfig-override*.xml',
        'rm -f /data/user_de/0/com.android.providers.telephony/databases/telephony.db*',
        'rm -rf /data/user_de/0/com.android.phone/cache/*',
        'killall com.android.phone',
      ].join('\n');

      setLastResult({
        status: 'restored',
        headlineRu: 'Экстренное восстановление сети и модема выполнено',
        headlineEn: 'Emergency network & modem recovery completed',
        sublineRu:
          'Удалены файлы carrierconfig-override*.xml, включён радиомодуль (cell_on=1) и перезапущен com.android.phone',
        sublineEn:
          'Removed carrierconfig-override*.xml files, enabled cellular radio (cell_on=1), and restarted com.android.phone',
        diagnosticLog: `SRO-EMERGENCY-MODEM-REPAIR/1\nexecutor=RootCommandExecutor (su)\ncommands_executed:\n${repairScript}`,
      });
    }, 320);
  };

  // Integrated carrier-ims-for-pixel actions
  const handleApplyPixelIms = () => {
    if (!resolvedPrivilege.canProceed) {
      setPrivilegeDialogOpen(true);
      return;
    }
    const outcome = applyPixelImsToSims({
      sims,
      selectedSimIndex,
      config: pixelImsConfig,
      device: currentDevice,
      firmware,
      privilege: resolvedPrivilege,
    });
    setSims(outcome.updatedSims);
    setLastResult({
      status: 'success',
      headlineRu: pixelImsConfig.syncBothSims
        ? 'Настройки Pixel IMS и 5G применены сразу к обеим SIM (SIM 1 + SIM 2)'
        : `Настройки Pixel IMS и 5G применены к SIM ${selectedSimIndex + 1}`,
      headlineEn: pixelImsConfig.syncBothSims
        ? 'Pixel IMS & 5G applied to both SIMs (SIM 1 + SIM 2)'
        : `Pixel IMS & 5G applied to SIM ${selectedSimIndex + 1}`,
      sublineRu: `VoLTE · VoWiFi · VoNR · 5GA+ · Исполнитель: ${resolvedPrivilege.executorInterfaceName}`,
      sublineEn: `VoLTE · VoWiFi · VoNR · 5GA+ · Executor: ${resolvedPrivilege.executorInterfaceName}`,
      diagnosticLog: outcome.diagnosticLog,
    });
  };

  const handleResetPixelIms = () => {
    if (!resolvedPrivilege.canProceed) {
      setPrivilegeDialogOpen(true);
      return;
    }
    const outcome = resetPixelImsOnSims({
      sims,
      selectedSimIndex,
      syncBothSims: pixelImsConfig.syncBothSims,
      privilege: resolvedPrivilege,
    });
    setSims(outcome.updatedSims);
    setLastResult({
      status: 'restored',
      headlineRu: pixelImsConfig.syncBothSims
        ? 'Настройки Pixel IMS сброшены на обеих SIM-картах'
        : `Настройки Pixel IMS сброшены на SIM ${selectedSimIndex + 1}`,
      headlineEn: pixelImsConfig.syncBothSims
        ? 'Pixel IMS reset on both SIMs'
        : `Pixel IMS reset on SIM ${selectedSimIndex + 1}`,
      sublineRu: `Исполнитель: ${resolvedPrivilege.executorInterfaceName}`,
      sublineEn: `Executor: ${resolvedPrivilege.executorInterfaceName}`,
      diagnosticLog: outcome.diagnosticLog,
    });
  };

  const handleRestartImsRegistration = () => {
    if (!resolvedPrivilege.canProceed) {
      setPrivilegeDialogOpen(true);
      return;
    }
    setSims((prev) =>
      prev.map((sim, idx) =>
        pixelImsConfig.syncBothSims || idx === selectedSimIndex
          ? { ...sim, imsState: { ...sim.imsState, imsRegistered: true } }
          : sim
      )
    );
    setLastResult({
      status: 'success',
      headlineRu: 'Регистрация IMS перезапущена (ITelephony.resetIms)',
      headlineEn: 'IMS Registration restarted (ITelephony.resetIms)',
      sublineRu: `Статус IMS: REGISTERED (${
        pixelImsConfig.syncBothSims ? 'SIM 1 + SIM 2' : `SIM ${selectedSimIndex + 1}`
      })`,
      sublineEn: `IMS status: REGISTERED (${
        pixelImsConfig.syncBothSims ? 'SIM 1 + SIM 2' : `SIM ${selectedSimIndex + 1}`
      })`,
      diagnosticLog: `SRO-PIXEL-IMS-DIAGNOSTIC/2\naction=resetIms\nexecutor=${resolvedPrivilege.executorInterfaceName}\nstatus=IMS_REGISTERED`,
    });
  };

  // Simulate device reboot: demonstrates LOCKED_BOOT_COMPLETED + BootRestoreService (FGS) + Boot Radio Hold
  const handleSimulateDeviceReboot = () => {
    const configToRestore: SavedBootDisguiseConfig = savedBootConfig || {
      subId: selectedSim.subId,
      slotIndex: selectedSim.slotIndex,
      mccMnc,
      countryIso,
      carrierName,
      layers: {
        appCountry: appCountryLayer,
        renameSimCard,
        simOperator: simOperatorLayer,
      },
      savedAtIso: new Date().toISOString(),
    };
    setSavedBootConfig(configToRestore);

    setSims((prev) =>
      prev.map((s) => ({
        ...s,
        visibleMccMnc: s.realMccMnc,
        visibleCountryIso: s.realCountryIso,
        visibleCarrierName: s.realCarrierName,
        simLayerLive: false,
        countryLayerLive: false,
        carrierNameLayerLive: false,
      }))
    );

    if (!autoRestoreOnBoot) {
      setBootCountdownRemaining(null);
      setLastResult({
        status: 'restored',
        headlineRu: 'Устройство перезагружено (Автовосстановление выключено)',
        headlineEn: 'Device rebooted (Boot auto-restore is disabled)',
        sublineRu: 'Параметры SIM сброшены до заводских значений оператора',
        sublineEn: 'SIM parameters reset to hardware carrier values',
        diagnosticLog:
          'SRO-PIXEL-IMS-DIAGNOSTIC/2\ntrigger=LOCKED_BOOT_COMPLETED\nauto_restore_on_boot=false\nstatus=SKIPPED',
      });
      return;
    }

    const delaySec = clampBootDelaySeconds(bootRestoreDelaySeconds);
    setBootCountdownRemaining(delaySec);
    setLastResult({
      status: 'idle',
      headlineRu:
        bootRadioHoldEnabled && resolvedPrivilege.activeBackend === 'ROOT'
          ? `LOCKED_BOOT_COMPLETED · Радиомодуль удержан (cmd phone radio disable) на ${delaySec} сек...`
          : `BOOT_COMPLETED · Ожидание ${delaySec} сек перед автовосстановлением...`,
      headlineEn:
        bootRadioHoldEnabled && resolvedPrivilege.activeBackend === 'ROOT'
          ? `LOCKED_BOOT_COMPLETED · Radio held offline (cmd phone radio disable) for ${delaySec}s...`
          : `BOOT_COMPLETED · Waiting ${delaySec}s before auto-restore...`,
      sublineRu: `BootRestoreService (Foreground Service) применяет Region Override + Pixel IMS через ${resolvedPrivilege.executorInterfaceName}`,
      sublineEn: `BootRestoreService (Foreground Service) applying Region Override + Pixel IMS via ${resolvedPrivilege.executorInterfaceName}`,
      diagnosticLog: `SRO-PIXEL-IMS-DIAGNOSTIC/2\ntrigger=LOCKED_BOOT_COMPLETED\nservice=BootRestoreService (FOREGROUND_SERVICE_SPECIAL_USE)\nradio_hold=${bootRadioHoldEnabled}\ndelay_seconds=${delaySec}`,
    });
  };

  // Boot countdown effect
  const savedConfigRef = useRef(savedBootConfig);
  savedConfigRef.current = savedBootConfig;
  const savedBothConfigsRef = useRef(savedBothSimsBootConfigs);
  savedBothConfigsRef.current = savedBothSimsBootConfigs;

  useEffect(() => {
    if (bootCountdownRemaining === null) return;
    if (bootCountdownRemaining <= 0) {
      setBootCountdownRemaining(null);
      if (savedBothConfigsRef.current.length >= 2) {
        executeApplyBothSims('BOOT_AUTO_RESTORE');
      } else if (savedConfigRef.current) {
        executeApplyDisguise('BOOT_AUTO_RESTORE', savedConfigRef.current);
      } else {
        executeApplyDisguise('BOOT_AUTO_RESTORE');
      }
      return;
    }
    const timer = setTimeout(() => {
      setBootCountdownRemaining((prev) => (prev !== null ? prev - 1 : null));
    }, 1000);
    return () => clearTimeout(timer);
  }, [bootCountdownRemaining]);

  // Periodic Auto-Restart countdown effect
  useEffect(() => {
    if (
      autoRestartIntervalMinutes <= 0 ||
      !(selectedSim.simLayerLive || selectedSim.countryLayerLive)
    ) {
      setPeriodicRestartRemainingSec(null);
      return;
    }
    if (periodicRestartRemainingSec === null) {
      setPeriodicRestartRemainingSec(autoRestartIntervalMinutes * 60);
      return;
    }
    if (periodicRestartRemainingSec <= 0) {
      setPeriodicRestartRemainingSec(autoRestartIntervalMinutes * 60);
      executeApplyDisguise('SCHEDULED_AUTO_RESTART');
      return;
    }
    const interval = setTimeout(() => {
      setPeriodicRestartRemainingSec((prev) => (prev !== null ? prev - 1 : null));
    }, 1000);
    return () => clearTimeout(interval);
  }, [
    autoRestartIntervalMinutes,
    periodicRestartRemainingSec,
    selectedSim.simLayerLive,
    selectedSim.countryLayerLive,
  ]);

  const isSelectedSimDisguised =
    selectedSim.simLayerLive || selectedSim.countryLayerLive;

  const targetDisplayCountryIso = appCountryLayer
    ? countryIso.trim().toLowerCase() || selectedSim.realCountryIso
    : selectedSim.realCountryIso;
  const targetDisplayMccMnc = simOperatorLayer
    ? mccMnc.trim() || selectedSim.realMccMnc
    : selectedSim.realMccMnc;
  const targetDisplayCarrier =
    simOperatorLayer || (appCountryLayer && renameSimCard)
      ? carrierName.trim() || selectedSim.realCarrierName
      : selectedSim.realCarrierName;

  return (
    <div className="min-h-screen bg-[#0E1415] text-[#DEE3E5] font-['Roboto','Inter',sans-serif] selection:bg-[#7FD1DE] selection:text-[#00363D] pb-36">
      {/* Top Hardware, Firmware, CommandExecutor & APK Download Bar */}
      <div className="border-b border-[#252B2C] bg-[#13191A]/95 backdrop-blur-md">
        <div className="mx-auto flex max-w-[1200px] flex-wrap items-center justify-between gap-2 px-4 py-2 text-xs">
          <div className="flex flex-wrap items-center gap-2">
            {/* Firmware / ROM Selector */}
            <div className="flex items-center gap-1.5 rounded-xl border border-[#2F3738] bg-[#1B2122] px-2.5 py-1">
              <Smartphone className="h-3.5 w-3.5 text-[#7FD1DE]" />
              <span className="text-[11px] font-medium text-[#899295] hidden sm:inline">
                {lang === 'ru' ? 'Прошивка:' : 'ROM:'}
              </span>
              <select
                aria-label="Firmware profile"
                value={selectedDeviceId}
                onChange={(e) => setSelectedDeviceId(e.target.value)}
                className="bg-transparent font-medium text-[#DEE3E5] focus:outline-none cursor-pointer"
              >
                <option value="pixel-9-pro-stock" className="bg-[#1B2122] text-[#DEE3E5]">
                  Google Pixel 9 Pro · Stock Pixel ROM (Android 16)
                </option>
                <option value="samsung-s25-ultra-oneui" className="bg-[#1B2122] text-[#DEE3E5]">
                  Samsung S25 Ultra · One UI 8.5 (Android 16)
                </option>
                <option value="samsung-s24-lineageos-aosp" className="bg-[#1B2122] text-[#DEE3E5]">
                  Samsung S24 Ultra · LineageOS 22.2 (AOSP 15)
                </option>
                <option value="aosp-lineageos-pixel8" className="bg-[#1B2122] text-[#DEE3E5]">
                  Google Pixel 8 Pro · LineageOS 22.2 (AOSP 15)
                </option>
                <option value="aosp-crdroid-oneplus12" className="bg-[#1B2122] text-[#DEE3E5]">
                  OnePlus 12 · crDroid 11.4 (AOSP 15)
                </option>
              </select>
              <span
                className={`rounded-md px-1.5 py-0.5 text-[10px] font-bold tracking-wide uppercase ${
                  firmware.isStockRom
                    ? 'bg-[#005228] text-[#7BD69B]'
                    : 'bg-[#004F58] text-[#7FD1DE]'
                }`}
              >
                {firmware.isStockRom ? 'STOCK ROM' : 'AOSP ROM'}
              </span>
            </div>

            {/* Manual Segmented Switch: Root (su) vs Shizuku */}
            <div className="inline-flex items-center rounded-xl border border-[#2F3738] bg-[#1B2122] p-0.5">
              <button
                type="button"
                onClick={() => setPrivilegeMode('ROOT')}
                className={`rounded-lg px-2.5 py-1 text-xs font-semibold transition ${
                  privilegeMode === 'ROOT'
                    ? 'bg-[#7FD1DE] text-[#00363D]'
                    : 'text-[#BFC8CA] hover:text-white'
                }`}
              >
                Root (su)
              </button>
              <button
                type="button"
                onClick={() => setPrivilegeMode('SHIZUKU')}
                className={`rounded-lg px-2.5 py-1 text-xs font-semibold transition ${
                  privilegeMode === 'SHIZUKU'
                    ? 'bg-[#7FD1DE] text-[#00363D]'
                    : 'text-[#BFC8CA] hover:text-white'
                }`}
              >
                Shizuku
              </button>
            </div>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            {/* Simulate Reboot Button (with Boot Radio Hold) */}
            <button
              type="button"
              onClick={handleSimulateDeviceReboot}
              className="inline-flex items-center gap-1.5 rounded-xl border border-[#3F484A] bg-[#252B2C] px-2.5 py-1 text-xs font-medium text-[#DEE3E5] transition hover:border-[#7FD1DE] hover:bg-[#303637]"
              title={
                lang === 'ru'
                  ? 'Проверить удержание радиомодуля при старте и автовосстановление (LOCKED_BOOT_COMPLETED)'
                  : 'Test Boot Radio Hold and auto-restore (LOCKED_BOOT_COMPLETED)'
              }
            >
              <RotateCcw className="h-3.5 w-3.5 text-[#7FD1DE]" />
              <span>
                {lang === 'ru' ? 'Тест рестарта (Boot Hold)' : 'Simulate Reboot'}
              </span>
            </button>

            {/* Open Android Source Code & GitHub Actions APK Builder */}
            <button
              type="button"
              onClick={() => setSourceDrawerOpen(true)}
              className="inline-flex items-center gap-1.5 rounded-xl bg-[#004F58] px-3 py-1 text-xs font-semibold text-[#7FD1DE] ring-1 ring-[#7FD1DE]/30 transition hover:bg-[#006672]"
            >
              <Code2 className="h-3.5 w-3.5" />
              <span>
                {lang === 'ru'
                  ? 'Код + GitHub APK (14 файлов)'
                  : 'Code + GitHub APK (14 files)'}
              </span>
            </button>

            {/* Direct Download Merged Project Archive */}
            <a
              href="/api/download-project"
              download="RegionOverride-PixelIMS-Merged-Project.tar.gz"
              className="inline-flex items-center gap-1.5 rounded-xl bg-[#7FD1DE] px-2.5 py-1 text-xs font-semibold text-[#00363D] transition hover:bg-[#9BE0EC]"
            >
              <Download className="h-3.5 w-3.5" />
              <span>{lang === 'ru' ? 'Скачать проект (.tar.gz)' : 'Download (.tar.gz)'}</span>
            </a>

            {/* Language Switcher */}
            <button
              type="button"
              onClick={() => setLang((prev) => (prev === 'ru' ? 'en' : 'ru'))}
              className="inline-flex items-center gap-1 rounded-xl border border-[#2F3738] bg-[#1B2122] px-2.5 py-1 text-xs font-semibold text-[#BFC8CA] transition hover:text-white"
            >
              <Globe className="h-3.5 w-3.5 text-[#7FD1DE]" />
              <span>{lang.toUpperCase()}</span>
            </button>
          </div>
        </div>
      </div>

      {/* Live Boot Radio Hold & Auto-Restore Banner (shown when Simulate Reboot is triggered) */}
      {bootCountdownRemaining !== null && (
        <div className="border-b border-[#7FD1DE]/30 bg-[#00363D] px-4 py-2.5 text-[#DEE3E5]">
          <div className="mx-auto flex max-w-[1200px] flex-wrap items-center justify-between gap-3">
            <div className="flex items-center gap-2.5">
              <Timer className="h-5 w-5 animate-spin text-[#7FD1DE]" />
              <div className="text-xs sm:text-sm">
                <span className="font-semibold text-[#7FD1DE]">
                  {bootRadioHoldEnabled && resolvedPrivilege.activeBackend === 'ROOT'
                    ? lang === 'ru'
                      ? `BootRestoreService (FGS): Радиомодуль удержан оффлайн (cmd phone radio disable) · Применение Region + IMS · Пуск сети через ${bootCountdownRemaining} сек...`
                      : `BootRestoreService (FGS): Radio held offline (cmd phone radio disable) · Applying Region + IMS · Releasing network in ${bootCountdownRemaining}s...`
                    : lang === 'ru'
                    ? `BootRestoreService (FGS): автовосстановление спуфинга через ${bootCountdownRemaining} сек...`
                    : `BootRestoreService (FGS): restoring disguise in ${bootCountdownRemaining}s...`}
                </span>
              </div>
            </div>
            <div className="flex items-center gap-2">
              <button
                type="button"
                onClick={() => setBootCountdownRemaining(0)}
                className="rounded-lg bg-[#7FD1DE] px-3 py-1 text-xs font-semibold text-[#00363D] transition hover:bg-[#9BE0EC]"
              >
                {lang === 'ru' ? 'Применить и включить сеть сейчас' : 'Apply & release radio now'}
              </button>
              <button
                type="button"
                onClick={() => setBootCountdownRemaining(null)}
                className="rounded-lg bg-[#1B2122] px-2.5 py-1 text-xs text-[#BFC8CA] hover:text-white"
              >
                {lang === 'ru' ? 'Отмена' : 'Cancel'}
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Main Material 3 Expressive Screen Container */}
      <div className="mx-auto max-w-[1200px] px-4 pt-3">
        {/* TopAppBar */}
        <header className="mb-3 flex flex-wrap items-center justify-between gap-2 py-2">
          <div className="flex flex-wrap items-center gap-3">
            <h1 className="text-[24px] font-bold tracking-tight text-[#DEE3E5]">
              {activeTab === 'REGION_OVERRIDE'
                ? 'Country IMS settings'
                : 'Country IMS settings · Pixel IMS'}
            </h1>
            <span className="rounded-lg bg-[#1B2122] px-2.5 py-1 font-mono text-xs text-[#BFC8CA] inline-flex items-center gap-1.5 border border-[#2B3335]">
              <span
                className={`h-2 w-2 rounded-full ${
                  resolvedPrivilege.canProceed ? 'bg-[#7BD69B]' : 'bg-[#F2B8B2]'
                }`}
              />
              {lang === 'ru'
                ? resolvedPrivilege.statusLabelRu
                : resolvedPrivilege.statusLabelEn}
            </span>
          </div>

          <div className="relative flex items-center gap-2">
            {/* Prominent Quick Switch Button to open the integrated Carrier IMS for Pixel screen */}
            <button
              type="button"
              onClick={() =>
                setActiveTab((prev) =>
                  prev === 'REGION_OVERRIDE' ? 'PIXEL_IMS' : 'REGION_OVERRIDE'
                )
              }
              className={`inline-flex items-center gap-1.5 rounded-2xl px-3.5 py-2 text-xs font-semibold transition ${
                activeTab === 'PIXEL_IMS'
                  ? 'bg-[#7FD1DE] text-[#00363D]'
                  : 'border border-[#7FD1DE]/40 bg-[#004F58]/70 text-[#7FD1DE] hover:bg-[#004F58]'
              }`}
            >
              <Signal className="h-4 w-4" />
              <span>
                {activeTab === 'PIXEL_IMS'
                  ? lang === 'ru'
                    ? '← К подмене региона'
                    : '← Back to Region Override'
                  : lang === 'ru'
                  ? 'Pixel IMS и 5G (VoLTE / VoWiFi)'
                  : 'Pixel IMS & 5G (VoLTE / VoWiFi)'}
              </span>
            </button>

            {/* Privilege / Root / Shizuku Status Button */}
            <button
              type="button"
              onClick={() => setPrivilegeDialogOpen(true)}
              aria-label="Privilege status"
              className="relative flex h-10 w-10 items-center justify-center rounded-full text-[#DEE3E5] transition hover:bg-[#1B2122]"
              title={
                lang === 'ru'
                  ? resolvedPrivilege.statusLabelRu
                  : resolvedPrivilege.statusLabelEn
              }
            >
              {resolvedPrivilege.activeBackend === 'ROOT' ? (
                <ShieldCheck className="h-5 w-5 text-[#DEE3E5]" />
              ) : resolvedPrivilege.canProceed ? (
                <Shield className="h-5 w-5 text-[#DEE3E5]" />
              ) : (
                <ShieldAlert className="h-5 w-5 text-[#F2B8B2]" />
              )}
              <span
                className={`absolute right-1.5 bottom-1.5 flex h-3.5 w-3.5 items-center justify-center rounded-full border-2 border-[#0E1415] ${
                  resolvedPrivilege.canProceed ? 'bg-[#7BD69B]' : 'bg-[#F2B8B2]'
                }`}
              >
                <Check className="h-2 w-2 stroke-[3] text-[#00391B]" />
              </span>
            </button>

            {/* Overflow Menu Button (⋮) */}
            <button
              type="button"
              onClick={() => setOverflowMenuOpen((v) => !v)}
              aria-label="More options"
              className="flex h-10 w-10 items-center justify-center rounded-full text-[#DEE3E5] transition hover:bg-[#1B2122]"
            >
              <MoreVertical className="h-5 w-5" />
            </button>

            {overflowMenuOpen && (
              <div className="absolute top-12 right-0 z-40 w-64 rounded-2xl border border-[#3F484A] bg-[#252B2C] p-1.5 shadow-2xl">
                <button
                  type="button"
                  onClick={() => {
                    setOverflowMenuOpen(false);
                    setActiveTab(
                      activeTab === 'REGION_OVERRIDE' ? 'PIXEL_IMS' : 'REGION_OVERRIDE'
                    );
                  }}
                  className="flex w-full items-center gap-2.5 rounded-xl px-3 py-2.5 text-left text-sm text-[#DEE3E5] hover:bg-[#303637]"
                >
                  <Signal className="h-4 w-4 text-[#7FD1DE]" />
                  <span>
                    {activeTab === 'REGION_OVERRIDE'
                      ? lang === 'ru'
                        ? 'Открыть экран Pixel IMS и 5G'
                        : 'Open Pixel IMS & 5G screen'
                      : lang === 'ru'
                      ? 'Открыть подмену региона'
                      : 'Open Region Override'}
                  </span>
                </button>
                <button
                  type="button"
                  onClick={() => {
                    setOverflowMenuOpen(false);
                    handleSimulateDeviceReboot();
                  }}
                  className="flex w-full items-center gap-2.5 rounded-xl px-3 py-2.5 text-left text-sm text-[#DEE3E5] hover:bg-[#303637]"
                >
                  <RotateCcw className="h-4 w-4 text-[#7FD1DE]" />
                  <span>
                    {lang === 'ru'
                      ? 'Тест рестарта (Boot Radio Hold)'
                      : 'Simulate reboot (Boot Radio Hold)'}
                  </span>
                </button>
                <button
                  type="button"
                  onClick={() => {
                    setOverflowMenuOpen(false);
                    setSourceDrawerOpen(true);
                  }}
                  className="flex w-full items-center gap-2.5 rounded-xl px-3 py-2.5 text-left text-sm text-[#DEE3E5] hover:bg-[#303637]"
                >
                  <Code2 className="h-4 w-4 text-[#7FD1DE]" />
                  <span>
                    {lang === 'ru'
                      ? 'Исходный код и GitHub Actions APK'
                      : 'View Code & GitHub Actions APK'}
                  </span>
                </button>
              </div>
            )}
          </div>
        </header>

        {/* Conditional Screen Routing: Tab 1 (Region Override) vs Tab 2 (Carrier IMS for Pixel) */}
        {activeTab === 'PIXEL_IMS' ? (
          <PixelImsView
            lang={lang}
            sims={sims}
            selectedSimIndex={selectedSimIndex}
            imsConfig={pixelImsConfig}
            privilege={resolvedPrivilege}
            isSamsungOneUi={isSamsungOneUi}
            onSelectSim={setSelectedSimIndex}
            onChangeConfig={handleChangePixelImsConfig}
            onApplyIms={handleApplyPixelIms}
            onResetIms={handleResetPixelIms}
            onRestartIms={handleRestartImsRegistration}
            onInjectApn={() =>
              setLastResult({
                status: 'success',
                headlineRu: `Профиль APN восстановлен для SIM ${selectedSimIndex + 1}`,
                headlineEn: `Default APN injected for SIM ${selectedSimIndex + 1}`,
                sublineRu: `ApnModifier (${resolvedPrivilege.executorInterfaceName}) -> content://telephony/carriers`,
                sublineEn: `ApnModifier (${resolvedPrivilege.executorInterfaceName}) -> content://telephony/carriers`,
                diagnosticLog: `SRO-PIXEL-IMS-DIAGNOSTIC/2\nmodule=ApnModifier\nsubId=${selectedSim.subId}\nstatus=APN_INJECTED_OK`,
              })
            }
            onCaptivePortalFix={() =>
              setLastResult({
                status: 'success',
                headlineRu: 'Captive Portal URL обновлён (Settings.Global)',
                headlineEn: 'Captive Portal URLs updated (Settings.Global)',
                sublineRu: `CaptivePortalFixer (${resolvedPrivilege.executorInterfaceName})`,
                sublineEn: `CaptivePortalFixer (${resolvedPrivilege.executorInterfaceName})`,
                diagnosticLog: `SRO-PIXEL-IMS-DIAGNOSTIC/2\nmodule=CaptivePortalFixer\nhttp_url=http://connectivitycheck.gstatic.cn/generate_204\nstatus=OK`,
              })
            }
            onBackToRegionTab={() => setActiveTab('REGION_OVERRIDE')}
          />
        ) : (
          <div className="grid grid-cols-1 gap-3.5 lg:grid-cols-2 lg:items-start">
            {/* LEFT COLUMN: Dual SIM Selector + REAL vs DISGUISE Comparison + Layer Cards */}
            <div className="space-y-3.5">
              {/* 1. Dual SIM Selector Cards */}
              <div className="grid grid-cols-2 gap-2.5">
                {sims.map((sim, idx) => {
                  const selected = idx === selectedSimIndex;
                  const disguised = sim.simLayerLive || sim.countryLayerLive;
                  const flag = getCountryFlag(sim.visibleCountryIso);
                  return (
                    <button
                      key={sim.slotIndex}
                      type="button"
                      onClick={() => setSelectedSimIndex(idx)}
                      className={`flex flex-col justify-between rounded-[22px] p-3.5 text-left transition-all ${
                        selected
                          ? 'border-[1.5px] border-[#7FD1DE] bg-[#1B2122] shadow-md'
                          : 'border border-transparent bg-[#171D1E] opacity-85 hover:opacity-100'
                      }`}
                    >
                      <div>
                        <div className="flex items-center justify-between gap-1">
                          <div className="flex items-center gap-1.5">
                            <span className="font-mono text-xs font-bold tracking-wider text-[#BFC8CA] uppercase">
                              SIM {sim.slotIndex + 1}
                            </span>
                            {sim.isDefaultData && (
                              <span className="rounded-md bg-[#004F58] px-1.5 py-0.5 font-mono text-[10px] font-bold tracking-wider text-[#7FD1DE] uppercase">
                                DATA
                              </span>
                            )}
                          </div>
                          {selected && (
                            <span className="flex h-5 w-5 items-center justify-center rounded-full bg-[#7FD1DE] text-[#00363D]">
                              <Check className="h-3.5 w-3.5 stroke-[3]" />
                            </span>
                          )}
                        </div>

                        <div className="mt-2.5 flex items-baseline gap-2">
                          <span className="text-xl leading-none">{flag}</span>
                          <span className="text-xl font-bold tracking-tight text-[#DEE3E5] uppercase">
                            {sim.visibleCountryIso}
                          </span>
                        </div>

                        <div className="mt-1 truncate text-xs text-[#BFC8CA]">
                          <span className="font-mono">{sim.visibleMccMnc}</span>
                          <span> · {sim.visibleCarrierName}</span>
                        </div>

                        <div className="mt-2 flex items-center justify-between font-mono text-[11px] text-[#899295]">
                          <span>sub {sim.subId}</span>
                          <span className="uppercase">
                            {sim.isReady ? 'READY' : 'NOT READY'}
                          </span>
                        </div>
                      </div>

                      <div className="mt-2.5 flex items-center justify-between border-t border-[#2B3335] pt-2 text-[11px]">
                        {disguised ? (
                          <>
                            <span className="font-mono font-bold tracking-wider text-[#7BD69B] uppercase">
                              SET
                            </span>
                            <div className="flex items-center gap-1">
                              {sim.simLayerLive && (
                                <span className="rounded bg-[#005228] px-1.5 py-0.5 font-mono text-[10px] font-bold text-[#7BD69B]">
                                  ID
                                </span>
                              )}
                              {sim.countryLayerLive && (
                                <span className="rounded bg-[#005228] px-1.5 py-0.5 font-mono text-[10px] font-bold text-[#7BD69B]">
                                  CTY
                                </span>
                              )}
                            </div>
                          </>
                        ) : (
                          <span className="text-[#899295]">
                            {lang === 'ru' ? 'Оригинал' : 'Original'}
                          </span>
                        )}
                      </div>
                    </button>
                  );
                })}
              </div>

              {/* Prominent Single Button to Apply Identical Parameters to Both SIMs (SIM 1 + SIM 2) */}
              {sims.length >= 2 && (
                <button
                  type="button"
                  onClick={() => executeApplyBothSims('MANUAL_BOTH_SIMS')}
                  className="flex w-full items-center justify-center gap-2 rounded-[20px] bg-[#7FD1DE] px-4 py-3 text-xs sm:text-sm font-bold text-[#00363D] shadow-md transition hover:bg-[#9BE0EC]"
                >
                  <Zap className="h-4 w-4 fill-current" />
                  <span>
                    {lang === 'ru'
                      ? 'Применить на обе SIM (SIM 1 + SIM 2)'
                      : 'Apply to both SIMs (SIM 1 + SIM 2)'}
                  </span>
                </button>
              )}

              {/* 2. REAL vs DISGUISE Comparison Card */}
              <div className="rounded-[24px] bg-[#171D1E] p-1.5">
                <div className="grid grid-cols-[1fr_auto_1fr] items-stretch gap-1">
                  <div
                    className={`rounded-[20px] p-3.5 transition-colors ${
                      !isSelectedSimDisguised ? 'bg-[#252B2C]' : 'bg-transparent'
                    }`}
                  >
                    <div className="flex items-center justify-between">
                      <span className="font-mono text-[11px] font-bold tracking-wider text-[#BFC8CA] uppercase">
                        {lang === 'ru' ? 'РЕАЛЬНЫЕ' : 'REAL'}
                      </span>
                    </div>
                    <div className="mt-2 flex items-baseline gap-2">
                      <span className="text-xl leading-none">
                        {getCountryFlag(selectedSim.realCountryIso)}
                      </span>
                      <span className="text-xl font-bold text-[#DEE3E5] uppercase">
                        {selectedSim.realCountryIso}
                      </span>
                    </div>
                    <div className="mt-1 font-mono text-xs text-[#BFC8CA]">
                      {selectedSim.realMccMnc}
                    </div>
                    <div className="mt-0.5 truncate text-xs text-[#899295]">
                      {selectedSim.realCarrierName}
                    </div>
                  </div>

                  <div className="flex items-center justify-center px-1 text-[#899295]">
                    <span className="text-base font-semibold">→</span>
                  </div>

                  <div
                    className={`rounded-[20px] p-3.5 transition-colors ${
                      isSelectedSimDisguised
                        ? 'bg-[#005228]/55 ring-1 ring-[#7BD69B]/40'
                        : 'bg-transparent'
                    }`}
                  >
                    <div className="flex items-center justify-between gap-1">
                      <span className="font-mono text-[11px] font-bold tracking-wider text-[#7FD1DE] uppercase">
                        {lang === 'ru' ? 'ПОДМЕНА' : 'DISGUISE'}
                      </span>
                      {isSelectedSimDisguised && (
                        <span className="rounded-md bg-[#7BD69B] px-1.5 py-0.5 font-mono text-[10px] font-bold text-[#00391B] uppercase">
                          LIVE
                        </span>
                      )}
                    </div>
                    <div className="mt-2 flex items-baseline gap-2">
                      <span className="text-xl leading-none">
                        {getCountryFlag(targetDisplayCountryIso)}
                      </span>
                      <span className="text-xl font-bold text-[#DEE3E5] uppercase">
                        {targetDisplayCountryIso}
                      </span>
                    </div>
                    <div className="mt-1 font-mono text-xs text-[#BFC8CA]">
                      {targetDisplayMccMnc}
                    </div>
                    <div className="mt-0.5 truncate text-xs text-[#899295]">
                      {targetDisplayCarrier}
                    </div>
                  </div>
                </div>
              </div>

              {/* 3. App Country Layer Card */}
              <div className="rounded-[24px] bg-[#171D1E] p-4">
                <div className="flex items-start justify-between gap-3">
                  <div className="min-w-0 flex-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <h3 className="text-base font-semibold text-[#DEE3E5]">
                        {lang === 'ru' ? 'Страна для приложений' : 'App country'}
                      </h3>
                      {selectedSim.countryLayerLive && (
                        <span className="rounded-md bg-[#7BD69B] px-1.5 py-0.5 font-mono text-[10px] font-bold text-[#00391B] uppercase">
                          LIVE
                        </span>
                      )}
                    </div>
                    <p className="mt-0.5 font-mono text-xs text-[#BFC8CA]">
                      {lang === 'ru'
                        ? 'CarrierConfig + resetprop + Settings.Global'
                        : 'CarrierConfig + resetprop + Settings.Global'}{' '}
                      · {countryIso.toLowerCase()}
                    </p>
                  </div>

                  <div className="flex items-center gap-2.5">
                    <span
                      className="flex h-7 w-7 items-center justify-center rounded-lg bg-black text-xs font-bold text-white ring-1 ring-white/15"
                      title="TikTok"
                    >
                      ♪
                    </span>
                    <button
                      type="button"
                      role="switch"
                      aria-checked={appCountryLayer}
                      onClick={() => setAppCountryLayer((v) => !v)}
                      className={`relative inline-flex h-7 w-12 shrink-0 cursor-pointer items-center rounded-full transition-colors ${
                        appCountryLayer ? 'bg-[#7FD1DE]' : 'bg-[#303637]'
                      }`}
                    >
                      <span
                        className={`inline-block h-5 w-5 transform rounded-full transition-transform ${
                          appCountryLayer
                            ? 'translate-x-6 bg-[#00363D]'
                            : 'translate-x-1 bg-[#BFC8CA]'
                        }`}
                      />
                    </button>
                  </div>
                </div>

                {appCountryLayer && (
                  <div className="mt-3.5 space-y-2.5 border-t border-[#252B2C] pt-3">
                    <label className="flex cursor-pointer items-start gap-3">
                      <input
                        type="checkbox"
                        checked={renameSimCard}
                        onChange={(e) => setRenameSimCard(e.target.checked)}
                        className="mt-1 h-4 w-4 rounded border-[#3F484A] bg-[#252B2C] accent-[#7FD1DE]"
                      />
                      <div>
                        <div className="text-sm font-medium text-[#DEE3E5]">
                          {lang === 'ru'
                            ? 'Также переименовать SIM-карту'
                            : 'Rename the SIM too'}
                        </div>
                        <div className="text-xs text-[#899295]">
                          {lang === 'ru'
                            ? 'Заменяет отображаемое имя оператора в строке состояния и настройках SIM.'
                            : 'Replaces the SIM name in the status bar and SIM manager.'}
                        </div>
                      </div>
                    </label>
                  </div>
                )}
              </div>

              {/* 4. SIM Operator Layer Card */}
              <div className="rounded-[24px] bg-[#171D1E] p-4">
                <div className="flex items-start justify-between gap-3">
                  <div className="min-w-0 flex-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <h3 className="text-base font-semibold text-[#DEE3E5]">
                        {lang === 'ru' ? 'Оператор SIM' : 'SIM operator'}
                      </h3>
                      {selectedSim.simLayerLive && (
                        <span className="rounded-md bg-[#7BD69B] px-1.5 py-0.5 font-mono text-[10px] font-bold text-[#00391B] uppercase">
                          LIVE
                        </span>
                      )}
                    </div>
                    <p className="mt-0.5 font-mono text-xs text-[#BFC8CA]">
                      {lang === 'ru' ? 'Сеть MCC/MNC' : 'Network MCC/MNC'} · {mccMnc}
                    </p>
                  </div>

                  <div className="flex items-center gap-2">
                    <div className="flex items-center gap-1">
                      <span className="flex h-6 w-6 items-center justify-center rounded-md bg-[#E91E63]/20 text-[11px] font-bold text-[#F48FB1]">
                        G
                      </span>
                      <span className="flex h-6 w-6 items-center justify-center rounded-md bg-[#1E88E5]/20 text-[11px] font-bold text-[#90CAF9]">
                        M
                      </span>
                      <span className="flex h-6 w-6 items-center justify-center rounded-md bg-[#00C853]/20 text-[11px] font-bold text-[#69F0AE]">
                        ▶
                      </span>
                    </div>

                    <button
                      type="button"
                      role="switch"
                      aria-checked={simOperatorLayer}
                      onClick={() => setSimOperatorLayer((v) => !v)}
                      className={`relative inline-flex h-7 w-12 shrink-0 cursor-pointer items-center rounded-full transition-colors ${
                        simOperatorLayer ? 'bg-[#7FD1DE]' : 'bg-[#303637]'
                      }`}
                    >
                      <span
                        className={`inline-block h-5 w-5 transform rounded-full transition-transform ${
                          simOperatorLayer
                            ? 'translate-x-6 bg-[#00363D]'
                            : 'translate-x-1 bg-[#BFC8CA]'
                        }`}
                      />
                    </button>
                  </div>
                </div>
              </div>
            </div>

            {/* RIGHT COLUMN: PRETEND TO BE + Boot Radio Hold & CommandExecutor Block + Target Apps + Result Panel */}
            <div className="space-y-3.5">
              {/* 5. PRETEND TO BE */}
              <div className="space-y-2.5">
                <div className="px-1 font-mono text-[11px] font-bold tracking-widest text-[#BFC8CA] uppercase">
                  {lang === 'ru' ? 'ПОДМЕНИТЬ НА' : 'PRETEND TO BE'}
                </div>

                {/* Preset Selector Field */}
                <div className="relative">
                  <button
                    type="button"
                    onClick={() => setPresetMenuOpen((v) => !v)}
                    className="flex w-full items-center justify-between rounded-[22px] bg-[#171D1E] px-4 py-3.5 text-left transition hover:bg-[#1B2122]"
                  >
                    <div>
                      <div className="text-[11px] font-medium text-[#899295]">
                        {lang === 'ru' ? 'Пресет региона' : 'Preset'}
                      </div>
                      <div className="mt-0.5 flex items-center gap-2 text-base font-semibold text-[#DEE3E5]">
                        <span>{getCountryFlag(countryIso)}</span>
                        <span>
                          {currentPreset
                            ? `${
                                lang === 'ru'
                                  ? currentPreset.countryNameRu
                                  : currentPreset.countryNameEn
                              } · ${currentPreset.carrierShort}`
                            : `${countryIso.toUpperCase()} · ${carrierName || mccMnc}`}
                        </span>
                      </div>
                      <div className="mt-0.5 font-mono text-xs text-[#899295]">
                        {countryIso.toUpperCase()} · {mccMnc}
                      </div>
                    </div>
                    <ChevronDown
                      className={`h-5 w-5 text-[#BFC8CA] transition-transform ${
                        presetMenuOpen ? 'rotate-180' : ''
                      }`}
                    />
                  </button>

                  {presetMenuOpen && (
                    <div className="absolute right-0 left-0 z-30 mt-1.5 max-h-72 overflow-y-auto rounded-[20px] border border-[#3F484A] bg-[#252B2C] p-1.5 shadow-2xl">
                      {REGION_PRESETS.map((preset) => {
                        const active = preset.id === selectedPresetId;
                        return (
                          <button
                            key={preset.id}
                            type="button"
                            onClick={() => handleSelectPreset(preset.id)}
                            className={`flex w-full items-center justify-between rounded-xl px-3.5 py-2.5 text-left text-sm transition ${
                              active
                                ? 'bg-[#004F58] text-[#7FD1DE]'
                                : 'text-[#DEE3E5] hover:bg-[#303637]'
                            }`}
                          >
                            <div className="flex items-center gap-2.5">
                              <span className="text-lg">{preset.flag}</span>
                              <div>
                                <div className="font-medium">
                                  {lang === 'ru'
                                    ? preset.countryNameRu
                                    : preset.countryNameEn}{' '}
                                  · {preset.carrierShort}
                                </div>
                                <div className="font-mono text-xs text-[#899295]">
                                  {preset.countryIso.toUpperCase()} · {preset.mccMnc} ·{' '}
                                  {preset.carrierName}
                                </div>
                              </div>
                            </div>
                            {active && <Check className="h-4 w-4 text-[#7FD1DE]" />}
                          </button>
                        );
                      })}
                    </div>
                  )}
                </div>

                {/* 2x4 Quick Pick Grid */}
                <div className="grid grid-cols-4 gap-2">
                  {REGION_PRESETS.map((preset) => {
                    const active =
                      preset.mccMnc === mccMnc.trim() &&
                      preset.countryIso.toLowerCase() === countryIso.trim().toLowerCase();
                    return (
                      <button
                        key={preset.id}
                        type="button"
                        onClick={() => handleSelectPreset(preset.id)}
                        className={`flex items-center justify-center gap-1.5 rounded-[14px] px-2.5 py-2.5 text-xs font-semibold transition ${
                          active
                            ? 'bg-[#7FD1DE] text-[#00363D] shadow-xs'
                            : 'bg-[#1B2122] text-[#DEE3E5] hover:bg-[#252B2C]'
                        }`}
                      >
                        <span>{preset.flag}</span>
                        <span className="truncate">{preset.carrierShort}</span>
                      </button>
                    );
                  })}
                </div>

                {/* Expandable Custom Values Card */}
                <div className="rounded-[22px] bg-[#171D1E] p-4">
                  <button
                    type="button"
                    onClick={() => setCustomExpanded((v) => !v)}
                    className="flex w-full items-center justify-between text-left"
                  >
                    <div>
                      <div className="text-sm font-semibold text-[#DEE3E5]">
                        {lang === 'ru' ? 'Свои значения' : 'Custom'}
                      </div>
                      <div className="mt-0.5 font-mono text-xs text-[#899295]">
                        {mccMnc} · {countryIso.toLowerCase()} · {carrierName}
                      </div>
                    </div>
                    {customExpanded ? (
                      <ChevronUp className="h-5 w-5 text-[#BFC8CA]" />
                    ) : (
                      <ChevronDown className="h-5 w-5 text-[#BFC8CA]" />
                    )}
                  </button>

                  {customExpanded && (
                    <div className="mt-3.5 grid grid-cols-1 gap-3 border-t border-[#252B2C] pt-3.5 sm:grid-cols-3">
                      <div>
                        <label className="block text-[11px] font-medium text-[#BFC8CA]">
                          MCC/MNC (5–6 цифр)
                        </label>
                        <input
                          type="text"
                          value={mccMnc}
                          onChange={(e) =>
                            setMccMnc(e.target.value.replace(/\D/g, '').slice(0, 6))
                          }
                          className="mt-1 w-full rounded-xl border border-[#3F484A] bg-[#1B2122] px-3 py-2 font-mono text-sm text-[#DEE3E5] focus:border-[#7FD1DE] focus:outline-none"
                          placeholder="45005"
                        />
                      </div>
                      <div>
                        <label className="block text-[11px] font-medium text-[#BFC8CA]">
                          {lang === 'ru' ? 'Код страны ISO' : 'Country ISO'}
                        </label>
                        <input
                          type="text"
                          value={countryIso}
                          onChange={(e) =>
                            setCountryIso(
                              e.target.value
                                .replace(/[^a-zA-Z]/g, '')
                                .slice(0, 2)
                                .toLowerCase()
                            )
                          }
                          className="mt-1 w-full rounded-xl border border-[#3F484A] bg-[#1B2122] px-3 py-2 font-mono text-sm text-[#DEE3E5] focus:border-[#7FD1DE] focus:outline-none"
                          placeholder="kr"
                        />
                      </div>
                      <div>
                        <label className="block text-[11px] font-medium text-[#BFC8CA]">
                          {lang === 'ru' ? 'Имя оператора' : 'Carrier name'}
                        </label>
                        <input
                          type="text"
                          value={carrierName}
                          onChange={(e) => setCarrierName(e.target.value)}
                          className="mt-1 w-full rounded-xl border border-[#3F484A] bg-[#1B2122] px-3 py-2 text-sm text-[#DEE3E5] focus:border-[#7FD1DE] focus:outline-none"
                          placeholder="SKTelecom"
                        />
                      </div>
                    </div>
                  )}
                </div>
              </div>

              {/* 5.5. Spoof Watchdog (Auto-Check & Auto-Heal on Signal Drop) */}
              <div className="rounded-[24px] bg-[#171D1E] p-4 ring-1 ring-[#7BD69B]/25">
                <div className="flex items-start justify-between gap-3">
                  <div className="min-w-0 flex-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <h3 className="text-base font-semibold text-[#DEE3E5]">
                        {lang === 'ru'
                          ? 'Автоконтроль и защита от слёта подмены'
                          : 'Spoof Watchdog & Auto-Heal'}
                      </h3>
                      {spoofWatchdogEnabled && (
                        <span className="rounded-md bg-[#005228] px-1.5 py-0.5 font-mono text-[10px] font-bold text-[#7BD69B] uppercase">
                          WATCHDOG · 2m
                        </span>
                      )}
                    </div>
                    <p className="mt-0.5 text-xs text-[#BFC8CA]">
                      {spoofWatchdogEnabled
                        ? lang === 'ru'
                          ? 'Активно · проверка каждые 2 мин и при переподключении сети (Root / Shizuku)'
                          : 'Active · checks every 2 min & on network reconnect (Root / Shizuku)'
                        : lang === 'ru'
                        ? 'Выключено · фоновый контроль слёта отключён'
                        : 'Disabled · background spoof monitoring is off'}
                    </p>
                  </div>

                  <button
                    type="button"
                    role="switch"
                    aria-checked={spoofWatchdogEnabled}
                    onClick={() => setSpoofWatchdogEnabled((v) => !v)}
                    className={`relative inline-flex h-7 w-12 shrink-0 cursor-pointer items-center rounded-full transition-colors ${
                      spoofWatchdogEnabled ? 'bg-[#7BD69B]' : 'bg-[#303637]'
                    }`}
                  >
                    <span
                      className={`inline-block h-5 w-5 transform rounded-full transition-transform ${
                        spoofWatchdogEnabled
                          ? 'translate-x-6 bg-[#00391A]'
                          : 'translate-x-1 bg-[#BFC8CA]'
                      }`}
                    />
                  </button>
                </div>

                <p className="mt-3 border-t border-[#252B2C] pt-3 text-xs leading-relaxed text-[#BFC8CA]">
                  {lang === 'ru'
                    ? 'Автоматически проверяет каждые 2 минуты (а также сразу после потери и возврата сотовой связи, перерегистрации SIM-карты, смены вышки или выхода из авиарежима), действует ли подмена страны и оператора. Если подмена слетела — мгновенно восстанавливает её в фоне без открытия приложения как в режиме Root, так и в режиме Shizuku.'
                    : 'Automatically checks every 2 minutes (and immediately after cellular signal loss/recovery, SIM reload, or airplane mode exit) whether the SIM country and operator disguise is still active, restoring it in the background for both Root and Shizuku.'}
                </p>
              </div>

              {/* 6. Boot Auto-Restore, Boot Radio Hold & Manual Root (su) / Shizuku Card */}
              <div className="rounded-[24px] bg-[#171D1E] p-4 ring-1 ring-[#7FD1DE]/25">
                <div className="flex items-start justify-between gap-3">
                  <div className="min-w-0 flex-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <h3 className="text-base font-semibold text-[#DEE3E5]">
                        {lang === 'ru'
                          ? 'Автовосстановление и блокировка сети при старте'
                          : 'Boot Auto-Restore & Radio Hold'}
                      </h3>
                      {autoRestoreOnBoot && (
                        <span className="rounded-md bg-[#004F58] px-1.5 py-0.5 font-mono text-[10px] font-bold text-[#7FD1DE] uppercase">
                          +{bootRestoreDelaySeconds}s
                        </span>
                      )}
                      {bootRadioHoldEnabled && (
                        <span className="rounded-md bg-[#005228] px-1.5 py-0.5 font-mono text-[10px] font-bold text-[#7BD69B] uppercase">
                          RADIO HOLD
                        </span>
                      )}
                    </div>
                    <p className="mt-0.5 text-xs text-[#BFC8CA]">
                      {lang === 'ru'
                        ? 'LOCKED_BOOT_COMPLETED + BootRestoreService (Android 14/15 FGS)'
                        : 'LOCKED_BOOT_COMPLETED + BootRestoreService (Android 14/15 FGS)'}
                    </p>
                  </div>

                  <button
                    type="button"
                    role="switch"
                    aria-checked={autoRestoreOnBoot}
                    onClick={() => setAutoRestoreOnBoot((v) => !v)}
                    className={`relative inline-flex h-7 w-12 shrink-0 cursor-pointer items-center rounded-full transition-colors ${
                      autoRestoreOnBoot ? 'bg-[#7FD1DE]' : 'bg-[#303637]'
                    }`}
                  >
                    <span
                      className={`inline-block h-5 w-5 transform rounded-full transition-transform ${
                        autoRestoreOnBoot
                          ? 'translate-x-6 bg-[#00363D]'
                          : 'translate-x-1 bg-[#BFC8CA]'
                      }`}
                    />
                  </button>
                </div>

                <div className="mt-3.5 space-y-3.5 border-t border-[#252B2C] pt-3.5">
                  {/* Manual CommandExecutor Selector: Root (su) vs Shizuku */}
                  <div>
                    <div className="flex items-center justify-between text-xs text-[#BFC8CA]">
                      <span className="font-medium">
                        {lang === 'ru'
                          ? 'Ручной выбор режима работы (CommandExecutor)'
                          : 'Manual Execution Mode (CommandExecutor)'}
                      </span>
                      <span className="font-mono text-[11px] text-[#7FD1DE]">
                        {resolvedPrivilege.executorInterfaceName}
                      </span>
                    </div>
                    <div className="mt-1.5 grid grid-cols-2 gap-2">
                      <button
                        type="button"
                        onClick={() => setPrivilegeMode('ROOT')}
                        className={`flex items-center justify-center gap-1.5 rounded-xl px-3 py-2.5 text-xs font-semibold transition ${
                          privilegeMode === 'ROOT'
                            ? 'bg-[#7FD1DE] text-[#00363D]'
                            : 'border border-[#3F484A] bg-[#1B2122] text-[#DEE3E5] hover:bg-[#252B2C]'
                        }`}
                      >
                        <ShieldCheck className="h-4 w-4" />
                        <span>Root (su · Magisk / KSU / APatch)</span>
                      </button>
                      <button
                        type="button"
                        onClick={() => setPrivilegeMode('SHIZUKU')}
                        className={`flex items-center justify-center gap-1.5 rounded-xl px-3 py-2.5 text-xs font-semibold transition ${
                          privilegeMode === 'SHIZUKU'
                            ? 'bg-[#7FD1DE] text-[#00363D]'
                            : 'border border-[#3F484A] bg-[#1B2122] text-[#DEE3E5] hover:bg-[#252B2C]'
                        }`}
                      >
                        <Shield className="h-4 w-4" />
                        <span>Shizuku (Binder UID 2000)</span>
                      </button>
                    </div>

                    {/* Interactive libsu Shell.getShell() Root Request Row */}
                    <div className="mt-2.5 flex flex-wrap items-center justify-between gap-2 rounded-2xl border border-[#2F3738] bg-[#1B2122] p-2.5">
                      <div className="text-xs">
                        <div className="font-mono font-semibold text-[#7BD69B]">
                          {rootEnv.suAvailable && rootEnv.rootGranted
                            ? `Shell.getShell(): isRoot=true · UID=0 (${rootManager})`
                            : 'Shell.getShell(): isRoot=false · нажмите для запроса Magisk'}
                        </div>
                        <div className="text-[11px] text-[#899295]">
                          com.github.topjohnwu.libsu:core:6.0.0 · Shell.Builder.create() · LaunchedEffect(Unit)
                        </div>
                      </div>
                      <button
                        type="button"
                        onClick={handleRequestRootInteractive}
                        className="inline-flex items-center gap-1.5 rounded-xl bg-[#7FD1DE] px-3 py-2 text-xs font-bold text-[#00363D] transition hover:bg-[#9BE0EC]"
                      >
                        <ShieldCheck className="h-3.5 w-3.5" />
                        <span>
                          {lang === 'ru' ? 'Запросить Root (su)' : 'Request Root (su)'}
                        </span>
                      </button>
                    </div>
                  </div>

                  {/* Critical Boot Radio Hold Option */}
                  <label className="flex cursor-pointer items-start gap-3 rounded-2xl bg-[#1B2122] p-3">
                    <input
                      type="checkbox"
                      checked={bootRadioHoldEnabled}
                      onChange={(e) => setBootRadioHoldEnabled(e.target.checked)}
                      className="mt-1 h-4 w-4 rounded border-[#3F484A] bg-[#252B2C] accent-[#7FD1DE]"
                    />
                    <div className="min-w-0 flex-1">
                      <div className="flex items-center gap-2 text-xs font-semibold text-[#DEE3E5]">
                        <Radio className="h-3.5 w-3.5 text-[#7BD69B]" />
                        <span>
                          {lang === 'ru'
                            ? 'Блокировать регистрацию модема в сети при старте (Boot Radio Hold)'
                            : 'Hold cellular radio offline at boot before network registration'}
                        </span>
                      </div>
                      <p className="mt-1 text-[11px] leading-relaxed text-[#899295]">
                        {lang === 'ru'
                          ? 'При наличии Root (su) при старте системы принудительно задерживает инициализацию радиомодуля (cmd phone radio disable), применяет подмену региона и патчи IMS, и только после таймера разрешает модему регистрацию в сотовой сети.'
                          : 'With Root (su), suspends cellular modem initialization at boot (cmd phone radio disable), applies Region Override & IMS patches, and only then permits network registration.'}
                      </p>
                    </div>
                  </label>

                  {/* Boot Delay Seconds & Periodic Auto-Restart Interval */}
                  <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                    <div className="rounded-2xl bg-[#1B2122] p-3">
                      <div className="flex items-center justify-between">
                        <label className="text-xs font-medium text-[#DEE3E5]">
                          {lang === 'ru'
                            ? 'Таймер удержания при старте (сек)'
                            : 'Boot hold / delay timer (sec)'}
                        </label>
                        <input
                          type="number"
                          min={3}
                          max={600}
                          value={bootRestoreDelaySeconds}
                          onChange={(e) =>
                            setBootRestoreDelaySeconds(
                              clampBootDelaySeconds(Number(e.target.value))
                            )
                          }
                          className="w-16 rounded-lg border border-[#3F484A] bg-[#13191A] px-2 py-1 text-right font-mono text-xs font-bold text-[#7FD1DE] focus:border-[#7FD1DE] focus:outline-none"
                        />
                      </div>
                      <div className="mt-2 flex flex-wrap gap-1.5">
                        {[5, 10, 15, 30, 60, 120].map((sec) => (
                          <button
                            key={sec}
                            type="button"
                            onClick={() => setBootRestoreDelaySeconds(sec)}
                            className={`rounded-lg px-2 py-1 font-mono text-[11px] font-semibold transition ${
                              bootRestoreDelaySeconds === sec
                                ? 'bg-[#7FD1DE] text-[#00363D]'
                                : 'bg-[#252B2C] text-[#BFC8CA] hover:text-white'
                            }`}
                          >
                            {sec}
                            {lang === 'ru' ? 'с' : 's'}
                          </button>
                        ))}
                      </div>
                    </div>

                    <div className="rounded-2xl bg-[#1B2122] p-3">
                      <div className="flex items-center justify-between">
                        <label className="text-xs font-medium text-[#DEE3E5]">
                          {lang === 'ru'
                            ? 'Периодический авторестарт (мин)'
                            : 'Periodic auto-restart (min)'}
                        </label>
                        <input
                          type="number"
                          min={0}
                          max={1440}
                          value={autoRestartIntervalMinutes}
                          onChange={(e) => {
                            const next = clampAutoRestartMinutes(Number(e.target.value));
                            setAutoRestartIntervalMinutes(next);
                            setPeriodicRestartRemainingSec(next > 0 ? next * 60 : null);
                          }}
                          className="w-16 rounded-lg border border-[#3F484A] bg-[#13191A] px-2 py-1 text-right font-mono text-xs font-bold text-[#7BD69B] focus:border-[#7BD69B] focus:outline-none"
                        />
                      </div>
                      <div className="mt-2 flex flex-wrap gap-1.5">
                        {[0, 5, 15, 30, 60, 180].map((min) => (
                          <button
                            key={min}
                            type="button"
                            onClick={() => {
                              setAutoRestartIntervalMinutes(min);
                              setPeriodicRestartRemainingSec(min > 0 ? min * 60 : null);
                            }}
                            className={`rounded-lg px-2 py-1 font-mono text-[11px] font-semibold transition ${
                              autoRestartIntervalMinutes === min
                                ? 'bg-[#7BD69B] text-[#00391B]'
                                : 'bg-[#252B2C] text-[#BFC8CA] hover:text-white'
                            }`}
                          >
                            {min === 0
                              ? lang === 'ru'
                                ? 'Выкл'
                                : 'Off'
                              : `${min}${lang === 'ru' ? 'м' : 'm'}`}
                          </button>
                        ))}
                      </div>
                    </div>
                  </div>

                  {/* Emergency Network & Modem Repair Button */}
                  <button
                    type="button"
                    onClick={handleEmergencyRepairModem}
                    className="flex w-full items-center justify-center gap-2 rounded-2xl border border-[#FFB4AB]/50 bg-[#93000A]/25 px-4 py-2.5 text-xs font-bold text-[#FFB4AB] transition hover:bg-[#93000A]/40"
                  >
                    <ShieldAlert className="h-4 w-4 shrink-0" />
                    <span>
                      {lang === 'ru'
                        ? 'Экстренное восстановление сети и модема (Сброс залипаний)'
                        : 'Emergency Network & Modem Recovery (Clear Persistent Lockups)'}
                    </span>
                  </button>
                </div>
              </div>

              {/* 7. Target Apps Panel */}
              <div className="rounded-[24px] bg-[#171D1E] p-4">
                <button
                  type="button"
                  onClick={() => setTargetAppsExpanded((v) => !v)}
                  className="flex w-full items-center justify-between text-left"
                >
                  <div>
                    <h3 className="text-base font-semibold text-[#DEE3E5]">
                      {lang === 'ru' ? 'Целевые приложения' : 'Target apps'}
                    </h3>
                    <p className="mt-0.5 text-xs text-[#899295]">
                      {targetApps.filter((a) => a.selected).length}{' '}
                      {lang === 'ru' ? 'установлено' : 'installed'} ·{' '}
                      {wipeMode === 'NONE'
                        ? lang === 'ru'
                          ? 'Остановка при применении'
                          : 'Force-stop on apply'
                        : wipeMode === 'CACHE'
                        ? lang === 'ru'
                          ? 'Очистка кэша'
                          : 'Clear cache on apply'
                        : lang === 'ru'
                        ? 'Сброс данных'
                        : 'Clear data on apply'}
                    </p>
                  </div>

                  <div className="flex items-center gap-2">
                    <div className="flex -space-x-1.5">
                      <span className="flex h-6 w-6 items-center justify-center rounded-full bg-black text-[10px] font-bold text-white ring-2 ring-[#171D1E]">
                        ♪
                      </span>
                      <span className="flex h-6 w-6 items-center justify-center rounded-full bg-[#00C853] text-[10px] font-bold text-[#00391B] ring-2 ring-[#171D1E]">
                        ▶
                      </span>
                      <span className="flex h-6 w-6 items-center justify-center rounded-full bg-[#E91E63] text-[10px] font-bold text-white ring-2 ring-[#171D1E]">
                        G
                      </span>
                    </div>
                    {targetAppsExpanded ? (
                      <ChevronUp className="h-5 w-5 text-[#BFC8CA]" />
                    ) : (
                      <ChevronDown className="h-5 w-5 text-[#BFC8CA]" />
                    )}
                  </div>
                </button>

                {targetAppsExpanded && (
                  <div className="mt-3.5 space-y-3 border-t border-[#252B2C] pt-3.5">
                    <div className="grid grid-cols-3 gap-2">
                      {(
                        [
                          { mode: 'NONE' as WipeMode, ru: 'Не трогать', en: 'Keep' },
                          { mode: 'CACHE' as WipeMode, ru: 'Кэш', en: 'Cache' },
                          { mode: 'DATA' as WipeMode, ru: 'Данные', en: 'Data' },
                        ] as const
                      ).map((item) => {
                        const active = wipeMode === item.mode;
                        return (
                          <button
                            key={item.mode}
                            type="button"
                            onClick={() => setWipeMode(item.mode)}
                            className={`flex items-center justify-center gap-1.5 rounded-xl py-2 text-xs font-semibold transition ${
                              active
                                ? 'bg-[#7FD1DE] text-[#00363D]'
                                : 'bg-[#1B2122] text-[#DEE3E5] hover:bg-[#252B2C]'
                            }`}
                          >
                            {active && <Check className="h-3.5 w-3.5 stroke-[2.5]" />}
                            <span>{lang === 'ru' ? item.ru : item.en}</span>
                          </button>
                        );
                      })}
                    </div>

                    <div className="flex items-center justify-between pt-1">
                      <div>
                        <div className="text-sm font-medium text-[#DEE3E5]">
                          {lang === 'ru'
                            ? 'Открыть после применения'
                            : 'Open it afterwards'}
                        </div>
                        <div className="text-xs text-[#899295]">
                          {lang === 'ru'
                            ? 'Запускает выбранное приложение сразу после подмены'
                            : 'Launches the target app once the disguise is live'}
                        </div>
                      </div>
                      <button
                        type="button"
                        role="switch"
                        aria-checked={relaunchAfterwards}
                        onClick={() => setRelaunchAfterwards((v) => !v)}
                        className={`relative inline-flex h-7 w-12 shrink-0 cursor-pointer items-center rounded-full transition-colors ${
                          relaunchAfterwards ? 'bg-[#7FD1DE]' : 'bg-[#303637]'
                        }`}
                      >
                        <span
                          className={`inline-block h-5 w-5 transform rounded-full transition-transform ${
                            relaunchAfterwards
                              ? 'translate-x-6 bg-[#00363D]'
                              : 'translate-x-1 bg-[#BFC8CA]'
                          }`}
                        />
                      </button>
                    </div>
                  </div>
                )}
              </div>

              {/* 8. Result Panel */}
              <div
                className={`rounded-[22px] p-4 transition-colors ${
                  lastResult.status === 'success'
                    ? 'bg-[#005228]/40 ring-1 ring-[#7BD69B]/35'
                    : lastResult.status === 'error'
                    ? 'bg-[#8C1D18]/40 ring-1 ring-[#F2B8B2]/35'
                    : 'bg-[#171D1E]'
                }`}
              >
                <button
                  type="button"
                  onClick={() => setResultExpanded((v) => !v)}
                  className="flex w-full items-center justify-between text-left"
                >
                  <div className="flex items-center gap-2.5 min-w-0">
                    {lastResult.status === 'success' ? (
                      <span className="flex h-6 w-6 shrink-0 items-center justify-center rounded-full bg-[#7BD69B] text-[#00391B]">
                        <Check className="h-4 w-4 stroke-[3]" />
                      </span>
                    ) : (
                      <Terminal className="h-4 w-4 shrink-0 text-[#899295]" />
                    )}
                    <div className="min-w-0">
                      <div className="truncate text-sm font-semibold text-[#DEE3E5]">
                        {lang === 'ru' ? lastResult.headlineRu : lastResult.headlineEn}
                      </div>
                      <div className="truncate text-xs text-[#BFC8CA]">
                        {lang === 'ru' ? lastResult.sublineRu : lastResult.sublineEn}
                      </div>
                    </div>
                  </div>
                  {resultExpanded ? (
                    <ChevronUp className="h-5 w-5 shrink-0 text-[#BFC8CA]" />
                  ) : (
                    <ChevronDown className="h-5 w-5 shrink-0 text-[#BFC8CA]" />
                  )}
                </button>

                {resultExpanded && (
                  <div className="mt-3 border-t border-[#252B2C] pt-3">
                    <pre className="overflow-x-auto rounded-xl bg-[#0E1415] p-3 font-mono text-[11px] leading-relaxed text-[#7FD1DE]">
                      {lastResult.diagnosticLog ||
                        `SRO-PIXEL-IMS-DIAGNOSTIC/2\ndevice=${currentDevice.manufacturer} ${currentDevice.model}\nfirmware=${firmware.kind} (stockRom=${firmware.isStockRom})\ncommand_executor=${resolvedPrivilege.executorInterfaceName}\nstatus=READY`}
                    </pre>
                  </div>
                )}
              </div>

              {/* 9. Device Line Footer */}
              <div className="px-1 font-mono text-xs text-[#899295]">
                {currentDevice.manufacturer} {currentDevice.model} · API{' '}
                {currentDevice.apiLevel} · {firmware.summaryBadge} · v4.2.0-root-pixel-ims
              </div>
            </div>
          </div>
        )}
      </div>

      {/* Floating Action Bar + Material 3 BottomNavigationBar (switches between Region Override and Pixel IMS) */}
      <div className="fixed right-0 bottom-0 left-0 z-30 pointer-events-none">
        {activeTab === 'REGION_OVERRIDE' && (
          <div className="mx-auto max-w-[680px] px-3 pb-2 pointer-events-auto">
            <div className="rounded-[26px] border border-[#2F3738] bg-[#171D1E]/95 p-2 shadow-2xl backdrop-blur-md">
              {busyStage ? (
                <div className="px-4 py-2">
                  <div className="flex items-center justify-between text-xs text-[#DEE3E5]">
                    <div className="flex items-center gap-2.5">
                      <Sparkles className="h-4 w-4 animate-spin text-[#7FD1DE]" />
                      <span>
                        {lang === 'ru'
                          ? `Шаг ${busyStage.step} из ${busyStage.total} · ${busyStage.label}`
                          : `Step ${busyStage.step} of ${busyStage.total} · ${busyStage.label}`}
                      </span>
                    </div>
                  </div>
                  <div className="mt-2 h-1.5 w-full overflow-hidden rounded-full bg-[#303637]">
                    <div
                      className="h-full bg-[#7FD1DE] transition-all duration-200"
                      style={{ width: `${(busyStage.step / busyStage.total) * 100}%` }}
                    />
                  </div>
                </div>
              ) : (
                <div className="grid grid-cols-2 gap-2.5">
                  {isSelectedSimDisguised ? (
                    <>
                      <button
                        type="button"
                        onClick={() => executeApplyDisguise('MANUAL')}
                        className="flex items-center justify-center gap-2 rounded-[20px] bg-[#303637] px-4 py-2.5 text-sm font-semibold text-[#DEE3E5] transition hover:bg-[#3B4244]"
                      >
                        <span>{lang === 'ru' ? 'Обновить' : 'Update'}</span>
                      </button>
                      <button
                        type="button"
                        onClick={executeRestoreOriginal}
                        className="flex items-center justify-center gap-2 rounded-[20px] bg-[#7FD1DE] px-4 py-2.5 text-sm font-semibold text-[#00363D] transition hover:bg-[#9BE0EC]"
                      >
                        <span>
                          {lang === 'ru' ? 'Завершить и вернуть' : 'End & restore'}
                        </span>
                      </button>
                    </>
                  ) : (
                    <>
                      <button
                        type="button"
                        onClick={() => executeApplyDisguise('MANUAL')}
                        className="flex items-center justify-center gap-2 rounded-[20px] bg-[#7FD1DE] px-4 py-2.5 text-sm font-semibold text-[#00363D] transition hover:bg-[#9BE0EC]"
                      >
                        <Play className="h-4 w-4 fill-current" />
                        <span>
                          {lang === 'ru' ? 'Включить подмену' : 'Start disguise'}
                        </span>
                      </button>
                      <button
                        type="button"
                        onClick={executeRestoreOriginal}
                        className="flex items-center justify-center gap-2 rounded-[20px] bg-[#303637] px-4 py-2.5 text-sm font-semibold text-[#DEE3E5] transition hover:bg-[#3B4244]"
                      >
                        <span>
                          {lang === 'ru' ? 'Восстановить' : 'Restore saved'}
                        </span>
                      </button>
                    </>
                  )}
                </div>
              )}
            </div>
          </div>
        )}

        {/* Material 3 BottomNavigationBar */}
        <nav
          aria-label="Main navigation"
          className="pointer-events-auto border-t border-[#252B2C] bg-[#171D1E]/95 backdrop-blur-md"
        >
          <div className="mx-auto grid max-w-[680px] grid-cols-2 px-4 py-1.5">
            <button
              type="button"
              onClick={() => setActiveTab('REGION_OVERRIDE')}
              className={`flex flex-col items-center justify-center gap-0.5 rounded-2xl py-1.5 transition ${
                activeTab === 'REGION_OVERRIDE'
                  ? 'text-[#7FD1DE]'
                  : 'text-[#899295] hover:text-[#DEE3E5]'
              }`}
            >
              <div
                className={`flex h-7 w-14 items-center justify-center rounded-full transition ${
                  activeTab === 'REGION_OVERRIDE' ? 'bg-[#004F58]' : 'bg-transparent'
                }`}
              >
                <Globe className="h-4 w-4" />
              </div>
              <span className="text-[11px] font-semibold">
                {lang === 'ru' ? 'Подмена региона' : 'Region Override'}
              </span>
            </button>

            <button
              type="button"
              onClick={() => setActiveTab('PIXEL_IMS')}
              className={`flex flex-col items-center justify-center gap-0.5 rounded-2xl py-1.5 transition ${
                activeTab === 'PIXEL_IMS'
                  ? 'text-[#7FD1DE]'
                  : 'text-[#899295] hover:text-[#DEE3E5]'
              }`}
            >
              <div
                className={`flex h-7 w-14 items-center justify-center rounded-full transition ${
                  activeTab === 'PIXEL_IMS' ? 'bg-[#004F58]' : 'bg-transparent'
                }`}
              >
                <Signal className="h-4 w-4" />
              </div>
              <span className="text-[11px] font-semibold">
                {lang === 'ru'
                  ? 'Pixel IMS и 5G (VoLTE / VoWiFi)'
                  : 'Pixel IMS & 5G'}
              </span>
            </button>
          </div>
        </nav>
      </div>

      {/* Privilege / Root Manager Configuration Dialog */}
      {privilegeDialogOpen && (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center bg-black/70 p-4 backdrop-blur-xs"
          role="dialog"
          aria-modal="true"
        >
          <div className="w-full max-w-md rounded-[24px] border border-[#3F484A] bg-[#1B2122] p-5 text-[#DEE3E5] shadow-2xl">
            <h2 className="text-lg font-bold">
              {lang === 'ru'
                ? 'Настройка CommandExecutor: Root (su) и Shizuku'
                : 'CommandExecutor Setup: Root (su) & Shizuku'}
            </h2>
            <p className="mt-1 text-xs text-[#BFC8CA]">
              {lang === 'ru'
                ? 'Оба метода (Root и Shizuku) работают через единый интерфейс CommandExecutor.'
                : 'Both Root (su) and Shizuku remain operational through the unified CommandExecutor.'}
            </p>

            <div className="mt-4 space-y-3">
              <div>
                <label className="block text-xs font-medium text-[#BFC8CA]">
                  {lang === 'ru' ? 'Root-менеджер (su)' : 'Root Manager (su)'}
                </label>
                <div className="mt-1.5 grid grid-cols-2 gap-2">
                  {(
                    [
                      { id: 'MAGISK' as RootManagerType, label: 'Magisk 28.1' },
                      { id: 'KERNELSU' as RootManagerType, label: 'KernelSU 1.0.3' },
                      { id: 'APATCH' as RootManagerType, label: 'APatch 10950' },
                      { id: 'NONE' as RootManagerType, label: 'Нет Root' },
                    ] as const
                  ).map((rm) => (
                    <button
                      key={rm.id}
                      type="button"
                      onClick={() => {
                        setRootManager(rm.id);
                        if (rm.id !== 'NONE') setRootGranted(true);
                      }}
                      className={`rounded-xl px-3 py-2 text-xs font-semibold transition ${
                        rootManager === rm.id
                          ? 'bg-[#7FD1DE] text-[#00363D]'
                          : 'bg-[#252B2C] text-[#DEE3E5] hover:bg-[#303637]'
                      }`}
                    >
                      {rm.label}
                    </button>
                  ))}
                </div>
              </div>

              <label className="flex items-center justify-between rounded-xl bg-[#252B2C] px-3.5 py-2.5">
                <span className="text-xs font-medium">
                  {lang === 'ru'
                    ? 'Доступ суперпользователя (su granted)'
                    : 'Superuser permission granted'}
                </span>
                <input
                  type="checkbox"
                  checked={rootGranted}
                  onChange={(e) => setRootGranted(e.target.checked)}
                  className="h-4 w-4 accent-[#7FD1DE]"
                />
              </label>

              <label className="flex items-center justify-between rounded-xl bg-[#252B2C] px-3.5 py-2.5">
                <span className="text-xs font-medium">
                  {lang === 'ru'
                    ? 'Сервис Shizuku запущен и авторизован'
                    : 'Shizuku service running & authorized'}
                </span>
                <input
                  type="checkbox"
                  checked={shizukuRunning}
                  onChange={(e) => setShizukuRunning(e.target.checked)}
                  className="h-4 w-4 accent-[#7FD1DE]"
                />
              </label>
            </div>

            <div className="mt-5 flex justify-end">
              <button
                type="button"
                onClick={() => setPrivilegeDialogOpen(false)}
                className="rounded-xl bg-[#7FD1DE] px-4 py-2 text-xs font-semibold text-[#00363D]"
              >
                {lang === 'ru' ? 'Готово' : 'Done'}
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Source Code & GitHub Actions APK Builder Modal */}
      <SourceCodeDrawer
        open={sourceDrawerOpen}
        lang={lang}
        onClose={() => setSourceDrawerOpen(false)}
      />
    </div>
  );
}
