export type FirmwareKind = 'SAMSUNG_ONEUI' | 'PIXEL_STOCK' | 'AOSP_CUSTOM';

export interface DeviceHardwareSpec {
  id: string;
  manufacturer: string;
  brand: string;
  model: string;
  device: string;
  apiLevel: number;
  androidRelease: string;
  oneUiVersion?: string;
  aospFlavor?: string;
  buildFingerprint: string;
}

export interface FirmwareProfileInfo {
  kind: FirmwareKind;
  romLabel: string;
  isStockRom: boolean;
  supportsSamsungCountryInstrumentation: boolean;
  supportsAospCarrierConfigOverride: boolean;
  supportsResetpropSystemProps: boolean;
  setCarrierTestOverrideParamCount: 8 | 9 | 10;
  summaryBadge: string;
}

/**
 * Manual command execution backend selected by the user (`Root (su)` or `Shizuku`).
 * Both remain fully operational via the unified CommandExecutor architecture.
 */
export type PrivilegeMode = 'ROOT' | 'SHIZUKU';
export type RootManagerType = 'MAGISK' | 'KERNELSU' | 'APATCH' | 'NONE';

export interface RootEnvironmentState {
  manager: RootManagerType;
  managerVersion: string;
  packageName: string;
  suAvailable: boolean;
  rootGranted: boolean;
}

export interface ShizukuEnvironmentState {
  installed: boolean;
  running: boolean;
  granted: boolean;
  version: string;
}

export interface ResolvedPrivilegeBackend {
  activeBackend: 'ROOT' | 'SHIZUKU' | 'UNAVAILABLE';
  bypassesShizuku: boolean;
  canProceed: boolean;
  statusLabelRu: string;
  statusLabelEn: string;
  executorInterfaceName: string;
  executorDescription: string;
}

export interface RegionPresetItem {
  id: string;
  countryNameRu: string;
  countryNameEn: string;
  carrierShort: string;
  carrierName: string;
  countryIso: string;
  mccMnc: string;
  flag: string;
  quickPick: boolean;
}

export interface SimImsFeaturesState {
  imsRegistered: boolean;
  volteActive: boolean;
  vowifiActive: boolean;
  vonrActive: boolean;
  vtActive: boolean;
  crossSimActive: boolean;
  utActive: boolean;
  fiveGNrActive: boolean;
  fiveGPlusIconActive: boolean;
  fiveGThresholdActive: boolean;
  show4GForLteActive: boolean;
  inflateSignalStrengthActive?: boolean;
  forceLtePlusAggregationActive?: boolean;
  tiktokFixActive: boolean;
}

export interface SimSlotState {
  slotIndex: number;
  subId: number;
  isDefaultData: boolean;
  isReady: boolean;
  // Hardware ("REAL") identity saved before override
  realMccMnc: string;
  realCountryIso: string;
  realCarrierName: string;
  // Currently reported ("VISIBLE") identity
  visibleMccMnc: string;
  visibleCountryIso: string;
  visibleCarrierName: string;
  // Active override layers
  simLayerLive: boolean;
  countryLayerLive: boolean;
  carrierNameLayerLive: boolean;
  hasSavedBackup: boolean;
  // Integrated carrier-ims-for-pixel state per SIM
  imsState: SimImsFeaturesState;
}

export interface LayerSelectionState {
  appCountry: boolean;
  renameSimCard: boolean;
  simOperator: boolean;
}

export type WipeMode = 'NONE' | 'CACHE' | 'DATA';

export interface TargetAppConfig {
  packageName: string;
  label: string;
  category: 'COUNTRY' | 'NETWORK' | 'BOTH';
  installed: boolean;
  selected: boolean;
}

export interface BootRestoreSettings {
  autoRestoreOnBoot: boolean;
  bootRadioHoldEnabled: boolean;
  bootRestoreDelaySeconds: number;
  autoRestartIntervalMinutes: number;
}

export interface PixelImsConfigState {
  syncBothSims: boolean;
  enableVoLTE: boolean;
  enableVoWiFi: boolean;
  enableVT: boolean;
  enableVoNR: boolean;
  enableCrossSIM: boolean;
  enableUT: boolean;
  enable5GNR: boolean;
  enable5GThreshold: boolean;
  enable5GPlusIcon: boolean;
  enableShow4GForLTE: boolean;
  inflateSignalStrength?: boolean;
  forceLtePlusAggregation?: boolean;
  enableTikTokNetworkFix: boolean;
  preferPersistent: boolean;
  customCarrierName: string;
  customCountryIso: string;
}

export interface SavedBootDisguiseConfig {
  subId: number;
  slotIndex: number;
  mccMnc: string;
  countryIso: string;
  carrierName: string;
  layers: LayerSelectionState;
  savedAtIso: string;
}

export const REGION_PRESETS: RegionPresetItem[] = [
  {
    id: 'kr-skt',
    countryNameRu: 'Южная Корея',
    countryNameEn: 'South Korea',
    carrierShort: 'SKT',
    carrierName: 'SKTelecom',
    countryIso: 'kr',
    mccMnc: '45005',
    flag: '🇰🇷',
    quickPick: true,
  },
  {
    id: 'gb-ee',
    countryNameRu: 'Великобритания',
    countryNameEn: 'United Kingdom',
    carrierShort: 'EE',
    carrierName: 'EE',
    countryIso: 'gb',
    mccMnc: '23430',
    flag: '🇬🇧',
    quickPick: true,
  },
  {
    id: 'jp-docomo',
    countryNameRu: 'Япония',
    countryNameEn: 'Japan',
    carrierShort: 'NTT Docomo',
    carrierName: 'NTT DOCOMO',
    countryIso: 'jp',
    mccMnc: '44010',
    flag: '🇯🇵',
    quickPick: true,
  },
  {
    id: 'de-telekom',
    countryNameRu: 'Германия',
    countryNameEn: 'Germany',
    carrierShort: 'Telekom',
    carrierName: 'Telekom.de',
    countryIso: 'de',
    mccMnc: '26201',
    flag: '🇩🇪',
    quickPick: true,
  },
  {
    id: 'hk-csl',
    countryNameRu: 'Гонконг',
    countryNameEn: 'Hong Kong',
    carrierShort: 'CSL',
    carrierName: 'CSL',
    countryIso: 'hk',
    mccMnc: '45400',
    flag: '🇭🇰',
    quickPick: true,
  },
  {
    id: 'sg-singtel',
    countryNameRu: 'Сингапур',
    countryNameEn: 'Singapore',
    carrierShort: 'Singtel',
    carrierName: 'Singtel',
    countryIso: 'sg',
    mccMnc: '52501',
    flag: '🇸🇬',
    quickPick: true,
  },
  {
    id: 'tw-chunghwa',
    countryNameRu: 'Тайвань',
    countryNameEn: 'Taiwan',
    carrierShort: 'Chunghwa',
    carrierName: 'Chunghwa Telecom',
    countryIso: 'tw',
    mccMnc: '46692',
    flag: '🇹🇼',
    quickPick: true,
  },
  {
    id: 'us-tmobile',
    countryNameRu: 'США',
    countryNameEn: 'United States',
    carrierShort: 'T-Mobile',
    carrierName: 'T-Mobile',
    countryIso: 'us',
    mccMnc: '310260',
    flag: '🇺🇸',
    quickPick: true,
  },
];

export const DEVICE_PROFILES: DeviceHardwareSpec[] = [
  {
    id: 'pixel-9-pro-stock',
    manufacturer: 'Google',
    brand: 'google',
    model: 'Pixel 9 Pro',
    device: 'caiman',
    apiLevel: 36,
    androidRelease: '16',
    buildFingerprint: 'google/caiman/caiman:16/BP2A.250605.031.A2/13579246:user/release-keys',
  },
  {
    id: 'samsung-s25-ultra-oneui',
    manufacturer: 'samsung',
    brand: 'samsung',
    model: 'SM-S9380',
    device: 'pa3q',
    apiLevel: 36,
    androidRelease: '16',
    oneUiVersion: '8.5',
    buildFingerprint: 'samsung/pa3qzcx/pa3q:16/BP2A.250605.031.A3/S9380ZCU1AYB9:user/release-keys',
  },
  {
    id: 'samsung-s24-lineageos-aosp',
    manufacturer: 'samsung',
    brand: 'samsung',
    model: 'SM-S928B',
    device: 'e3q',
    apiLevel: 35,
    androidRelease: '15',
    aospFlavor: 'LineageOS 22.2 (AOSP)',
    buildFingerprint: 'samsung/lineage_e3q/e3q:15/AP4A.250205.002/eng.root:userdebug/test-keys',
  },
  {
    id: 'aosp-lineageos-pixel8',
    manufacturer: 'Google',
    brand: 'google',
    model: 'Pixel 8 Pro',
    device: 'husky',
    apiLevel: 35,
    androidRelease: '15',
    aospFlavor: 'LineageOS 22.2 (AOSP)',
    buildFingerprint: 'google/lineage_husky/husky:15/AP4A.250205.002/eng.root:userdebug/test-keys',
  },
  {
    id: 'aosp-crdroid-oneplus12',
    manufacturer: 'OnePlus',
    brand: 'OnePlus',
    model: 'CPH2581',
    device: 'waffle',
    apiLevel: 35,
    androidRelease: '15',
    aospFlavor: 'crDroid 11.4 (AOSP)',
    buildFingerprint: 'OnePlus/lineage_waffle/waffle:15/AP4A.250205.002/17401122:userdebug/release-keys',
  },
];

/**
 * Checks specifically for Samsung One UI via `ro.build.version.oneui` or
 * `com.samsung.android.feature.SemFloatingFeature` (and NOT just Build.MANUFACTURER),
 * so custom AOSP ROMs on Samsung devices remain unlocked.
 */
export function isSamsungOneUiDetected(spec: DeviceHardwareSpec): boolean {
  const fp = spec.buildFingerprint.toLowerCase();
  const hasCustomAospMarker =
    Boolean(spec.aospFlavor) ||
    fp.includes('lineage_') ||
    fp.includes('crdroid') ||
    fp.includes('evolution_') ||
    fp.includes('pixelexperience') ||
    fp.includes('grapheneos');
  if (hasCustomAospMarker) {
    return false;
  }
  return Boolean(spec.oneUiVersion && spec.oneUiVersion.trim().length > 0);
}

export function detectFirmwareProfile(spec: DeviceHardwareSpec): FirmwareProfileInfo {
  const mfr = spec.manufacturer.toLowerCase();
  const brand = spec.brand.toLowerCase();
  const model = spec.model.toLowerCase();
  const fp = spec.buildFingerprint.toLowerCase();
  const hasCustomAospMarker =
    Boolean(spec.aospFlavor) ||
    fp.includes('lineage_') ||
    fp.includes('crdroid') ||
    fp.includes('evolution_') ||
    fp.includes('pixelexperience') ||
    fp.includes('grapheneos');

  if (isSamsungOneUiDetected(spec) || ((mfr.includes('samsung') || brand.includes('samsung')) && !hasCustomAospMarker)) {
    const oneUiLabel = spec.oneUiVersion ? `One UI ${spec.oneUiVersion}` : 'One UI (Stock)';
    return {
      kind: 'SAMSUNG_ONEUI',
      romLabel: oneUiLabel,
      isStockRom: true,
      supportsSamsungCountryInstrumentation: true,
      supportsAospCarrierConfigOverride: true,
      supportsResetpropSystemProps: true,
      setCarrierTestOverrideParamCount: 9,
      summaryBadge: `${oneUiLabel} · Stock ROM`,
    };
  }

  const isGooglePixelHardware =
    mfr === 'google' || brand === 'google' || model.includes('pixel');

  if (isGooglePixelHardware && !hasCustomAospMarker) {
    return {
      kind: 'PIXEL_STOCK',
      romLabel: `Pixel Stock (Android ${spec.androidRelease})`,
      isStockRom: true,
      supportsSamsungCountryInstrumentation: false,
      supportsAospCarrierConfigOverride: true,
      supportsResetpropSystemProps: true,
      setCarrierTestOverrideParamCount: spec.apiLevel >= 35 ? 10 : 9,
      summaryBadge: `Pixel Stock (AOSP Android ${spec.androidRelease}) · Stock ROM`,
    };
  }

  const flavorName = spec.aospFlavor || `AOSP Android ${spec.androidRelease}`;
  return {
    kind: 'AOSP_CUSTOM',
    romLabel: flavorName,
    isStockRom: false,
    supportsSamsungCountryInstrumentation: false,
    supportsAospCarrierConfigOverride: true,
    supportsResetpropSystemProps: true,
    setCarrierTestOverrideParamCount: spec.apiLevel >= 35 ? 9 : 8,
    summaryBadge: `${flavorName} · AOSP Compatible`,
  };
}

export function resolvePrivilegeBackend(
  mode: PrivilegeMode,
  root: RootEnvironmentState,
  shizuku: ShizukuEnvironmentState
): ResolvedPrivilegeBackend {
  const rootReady = root.suAvailable && root.rootGranted;
  const shizukuReady = shizuku.installed && shizuku.running && shizuku.granted;
  const managerLabel =
    root.manager === 'MAGISK'
      ? `Magisk ${root.managerVersion}`
      : root.manager === 'KERNELSU'
      ? `KernelSU ${root.managerVersion}`
      : root.manager === 'APATCH'
      ? `APatch ${root.managerVersion}`
      : 'Root (su)';

  if (mode === 'ROOT') {
    if (rootReady) {
      return {
        activeBackend: 'ROOT',
        bypassesShizuku: true,
        canProceed: true,
        statusLabelRu: `${managerLabel} · Root (su) активен`,
        statusLabelEn: `${managerLabel} · Root (su) active`,
        executorInterfaceName: 'RootSuCommandExecutor (CommandExecutor)',
        executorDescription: `su -c CLASSPATH=$(pm path com.ritelt.regionoverride) app_process /system/bin RuntimeProbe`,
      };
    }
    return {
      activeBackend: 'UNAVAILABLE',
      bypassesShizuku: true,
      canProceed: false,
      statusLabelRu: root.suAvailable
        ? `${managerLabel} · Требуется доступ su`
        : 'Root (su) не обнаружен — включите Root или переключитесь на Shizuku',
      statusLabelEn: root.suAvailable
        ? `${managerLabel} · Superuser permission required`
        : 'Root (su) not found — grant Root or switch to Shizuku',
      executorInterfaceName: 'RootSuCommandExecutor (denied)',
      executorDescription: 'su -c id (denied)',
    };
  }

  // SHIZUKU mode
  if (shizukuReady) {
    return {
      activeBackend: 'SHIZUKU',
      bypassesShizuku: false,
      canProceed: true,
      statusLabelRu: `Shizuku ${shizuku.version} · Активен (Binder)`,
      statusLabelEn: `Shizuku ${shizuku.version} · Active (Binder)`,
      executorInterfaceName: 'ShizukuCommandExecutor (CommandExecutor)',
      executorDescription: 'Shizuku UserService + Instrumentation (UID 2000)',
    };
  }
  return {
    activeBackend: 'UNAVAILABLE',
    bypassesShizuku: false,
    canProceed: false,
    statusLabelRu: 'Shizuku не запущен — запустите Shizuku или выберите Root (su)',
    statusLabelEn: 'Shizuku not running — start Shizuku or switch to Root (su)',
    executorInterfaceName: 'ShizukuCommandExecutor (unavailable)',
    executorDescription: 'Shizuku UserService (unavailable)',
  };
}

export function validateDisguiseInputs(
  mccMnc: string,
  countryIso: string,
  layers: LayerSelectionState
): { valid: boolean; reasonRu?: string; reasonEn?: string } {
  if (!layers.appCountry && !layers.simOperator) {
    return {
      valid: false,
      reasonRu: 'Выберите хотя бы один уровень подмены (Страна для приложений или Оператор SIM)',
      reasonEn: 'Enable at least one layer (App country or SIM operator)',
    };
  }
  const cleanMccMnc = mccMnc.trim();
  const cleanIso = countryIso.trim().toLowerCase();

  if (layers.simOperator && !/^\d{5,6}$/.test(cleanMccMnc)) {
    return {
      valid: false,
      reasonRu: 'Код MCC/MNC должен состоять из 5 или 6 цифр',
      reasonEn: 'MCC/MNC must be 5 or 6 digits',
    };
  }
  if (layers.appCountry && !/^[a-z]{2}$/.test(cleanIso)) {
    return {
      valid: false,
      reasonRu: 'Код страны ISO должен состоять из 2 латинских букв',
      reasonEn: 'Country ISO must be 2 letters',
    };
  }
  return { valid: true };
}

export function clampBootDelaySeconds(seconds: number): number {
  if (!Number.isFinite(seconds)) return 15;
  return Math.max(3, Math.min(600, Math.round(seconds)));
}

export function clampAutoRestartMinutes(minutes: number): number {
  if (!Number.isFinite(minutes) || minutes <= 0) return 0;
  return Math.max(1, Math.min(1440, Math.round(minutes)));
}

export function formatCountdownTimer(totalSeconds: number): string {
  const clamped = Math.max(0, Math.floor(totalSeconds));
  const mins = Math.floor(clamped / 60);
  const secs = clamped % 60;
  return `${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}`;
}

export interface ApplyOperationResult {
  updatedSim: SimSlotState;
  savedBootConfig: SavedBootDisguiseConfig;
  diagnosticLog: string;
}

export function applyDisguiseToSim(params: {
  sim: SimSlotState;
  mccMnc: string;
  countryIso: string;
  carrierName: string;
  layers: LayerSelectionState;
  device: DeviceHardwareSpec;
  firmware: FirmwareProfileInfo;
  privilege: ResolvedPrivilegeBackend;
  bootSettings: BootRestoreSettings;
  triggerSource: 'MANUAL' | 'BOOT_AUTO_RESTORE' | 'SCHEDULED_AUTO_RESTART';
}): ApplyOperationResult {
  const {
    sim,
    mccMnc,
    countryIso,
    carrierName,
    layers,
    device,
    firmware,
    privilege,
    bootSettings,
    triggerSource,
  } = params;

  const normalizedIso = countryIso.trim().toLowerCase();
  const normalizedMccMnc = mccMnc.trim();
  const normalizedCarrier = carrierName.trim() || normalizedMccMnc;

  const updatedSim: SimSlotState = {
    ...sim,
    visibleMccMnc: layers.simOperator ? normalizedMccMnc : sim.realMccMnc,
    visibleCountryIso: layers.appCountry ? normalizedIso : sim.realCountryIso,
    visibleCarrierName:
      layers.simOperator || (layers.appCountry && layers.renameSimCard)
        ? normalizedCarrier
        : sim.realCarrierName,
    simLayerLive: layers.simOperator,
    countryLayerLive: layers.appCountry,
    carrierNameLayerLive:
      layers.simOperator || (layers.appCountry && layers.renameSimCard),
    hasSavedBackup: true,
  };

  const savedBootConfig: SavedBootDisguiseConfig = {
    subId: sim.subId,
    slotIndex: sim.slotIndex,
    mccMnc: normalizedMccMnc,
    countryIso: normalizedIso,
    carrierName: normalizedCarrier,
    layers: { ...layers },
    savedAtIso: new Date().toISOString(),
  };

  const aospPropsLine =
    privilege.activeBackend === 'ROOT'
      ? `aosp_pixel_props=resetprop gsm.sim.operator.numeric=${normalizedMccMnc}, gsm.sim.operator.iso-country=${normalizedIso} + Settings.Global(sim_country_iso_override=${normalizedIso}) -> OK`
      : `aosp_pixel_props=CarrierConfig + ITelephony (Shizuku mode)`;

  const bootRadioGuardLine =
    triggerSource === 'BOOT_AUTO_RESTORE' &&
    bootSettings.bootRadioHoldEnabled &&
    privilege.activeBackend === 'ROOT'
      ? `boot_radio_hold=ACTIVE (cmd phone radio disable -> held ${bootSettings.bootRestoreDelaySeconds}s -> spoof + IMS applied -> cmd phone radio enable)`
      : `boot_radio_hold=${bootSettings.bootRadioHoldEnabled ? 'ARMED_FOR_NEXT_BOOT' : 'DISABLED'}`;

  const diagnosticLines = [
    'SRO-PIXEL-IMS-DIAGNOSTIC/2',
    `trigger=${triggerSource}`,
    `device=${device.manufacturer} ${device.model} (${device.device}, API ${device.apiLevel})`,
    `firmware=${firmware.kind} (${firmware.romLabel}, stockRom=${firmware.isStockRom})`,
    `command_executor=${privilege.executorInterfaceName}`,
    `executor_cmd=${privilege.executorDescription}`,
    `slot=${sim.slotIndex + 1} subId=${sim.subId}`,
    `real_identity=${sim.realMccMnc}/${sim.realCountryIso}/${sim.realCarrierName}`,
    `disguise_identity=${updatedSim.visibleMccMnc}/${updatedSim.visibleCountryIso}/${updatedSim.visibleCarrierName}`,
    aospPropsLine,
    layers.simOperator
      ? `telephony=ITelephony.setCarrierTestOverride(${firmware.setCarrierTestOverrideParamCount} args) -> OK`
      : 'telephony=skipped (layer disabled)',
    layers.appCountry
      ? `carrier_config=ICarrierConfigLoader.overrideConfig(subId=${sim.subId}, iso=${normalizedIso}) -> OK`
      : 'carrier_config=skipped (layer disabled)',
    bootRadioGuardLine,
    `boot_fg_service=BootRestoreService (FOREGROUND_SERVICE_SPECIAL_USE, directBootAware=true, delay=${bootSettings.bootRestoreDelaySeconds}s, interval=${bootSettings.autoRestartIntervalMinutes}m)`,
  ];

  return {
    updatedSim,
    savedBootConfig,
    diagnosticLog: diagnosticLines.join('\n'),
  };
}

export interface ApplyBothSimsOperationResult {
  updatedSims: SimSlotState[];
  savedBootConfigs: SavedBootDisguiseConfig[];
  diagnosticLog: string;
}

/**
 * Applies the current active editor parameters (custom carrierName, MCC/MNC, Country ISO, and layers)
 * to BOTH SIM cards simultaneously (SIM 1 + SIM 2) and persists both profiles in Device-Protected OverrideStore.
 */
export function applyDisguiseToBothSims(params: {
  sims: SimSlotState[];
  mccMnc: string;
  countryIso: string;
  carrierName: string;
  layers: LayerSelectionState;
  device: DeviceHardwareSpec;
  firmware: FirmwareProfileInfo;
  privilege: ResolvedPrivilegeBackend;
  bootSettings: BootRestoreSettings;
  triggerSource: 'MANUAL_BOTH_SIMS' | 'BOOT_AUTO_RESTORE';
}): ApplyBothSimsOperationResult {
  const {
    sims,
    mccMnc,
    countryIso,
    carrierName,
    layers,
    device,
    firmware,
    privilege,
    bootSettings,
    triggerSource,
  } = params;

  const updatedSims: SimSlotState[] = [];
  const savedBootConfigs: SavedBootDisguiseConfig[] = [];
  const perSlotLogs: string[] = [];

  for (const sim of sims) {
    const res = applyDisguiseToSim({
      sim,
      mccMnc,
      countryIso,
      carrierName,
      layers,
      device,
      firmware,
      privilege,
      bootSettings,
      triggerSource: triggerSource === 'BOOT_AUTO_RESTORE' ? 'BOOT_AUTO_RESTORE' : 'MANUAL',
    });
    updatedSims.push(res.updatedSim);
    savedBootConfigs.push(res.savedBootConfig);
    perSlotLogs.push(
      `sim_${sim.slotIndex + 1}(subId=${sim.subId})=${res.updatedSim.visibleMccMnc}/${res.updatedSim.visibleCountryIso}/${res.updatedSim.visibleCarrierName} -> OK`
    );
  }

  const diagnosticLog = [
    'SRO-PIXEL-IMS-DIAGNOSTIC/2',
    `trigger=${triggerSource}`,
    'action=APPLY_BOTH_SIMS (SIM 1 + SIM 2)',
    'libsu=com.github.topjohnwu.libsu:core:6.0.0 (Shell.FLAG_MOUNT_MASTER)',
    'storage=DeviceProtectedStorageContext (directBootAware=true, commit=true)',
    `command_executor=${privilege.executorInterfaceName}`,
    ...perSlotLogs,
  ].join('\n');

  return {
    updatedSims,
    savedBootConfigs,
    diagnosticLog,
  };
}

export function requestRootViaLibsu(root: RootEnvironmentState): {
  isRoot: boolean;
  statusMessageRu: string;
  statusMessageEn: string;
  diagnosticLog: string;
} {
  if (!root.suAvailable) {
    return {
      isRoot: false,
      statusMessageRu: 'Shell.getShell: isRoot=false · su не найден. Установите Magisk / KernelSU / APatch.',
      statusMessageEn: 'Shell.getShell: isRoot=false · su binary not found.',
      diagnosticLog:
        'libsu=Shell.Builder.create().setFlags(Shell.FLAG_MOUNT_MASTER)\nShell.getShell() -> isRoot=false (su binary not found)',
    };
  }
  const managerName =
    root.manager === 'MAGISK'
      ? `Magisk ${root.managerVersion}`
      : root.manager === 'KERNELSU'
      ? `KernelSU ${root.managerVersion}`
      : root.manager === 'APATCH'
      ? `APatch ${root.managerVersion}`
      : 'su';
  return {
    isRoot: true,
    statusMessageRu: `Shell.getShell: isRoot=true · UID=0 (${managerName}, FLAG_MOUNT_MASTER)`,
    statusMessageEn: `Shell.getShell: isRoot=true · UID=0 (${managerName}, FLAG_MOUNT_MASTER)`,
    diagnosticLog: `libsu=com.github.topjohnwu.libsu:core:6.0.0\nShell.setDefaultBuilder(Shell.Builder.create().setFlags(Shell.FLAG_MOUNT_MASTER))\nShell.getShell() -> isRoot=true, uid=0, provider=${managerName}`,
  };
}

export function restoreSimOriginal(params: {
  sim: SimSlotState;
  device: DeviceHardwareSpec;
  firmware: FirmwareProfileInfo;
  privilege: ResolvedPrivilegeBackend;
}): { updatedSim: SimSlotState; diagnosticLog: string } {
  const { sim, device, firmware, privilege } = params;
  const updatedSim: SimSlotState = {
    ...sim,
    visibleMccMnc: sim.realMccMnc,
    visibleCountryIso: sim.realCountryIso,
    visibleCarrierName: sim.realCarrierName,
    simLayerLive: false,
    countryLayerLive: false,
    carrierNameLayerLive: false,
    hasSavedBackup: false,
  };

  const clearStrategy =
    firmware.kind === 'SAMSUNG_ONEUI'
      ? 'setCarrierTestOverride("") + overrideConfig(null)'
      : 'setCarrierTestOverride(null) + refreshUiccProfile() + resetprop(original) + overrideConfig(null) [AOSP/Pixel Stock]';

  const diagnosticLog = [
    'SRO-PIXEL-IMS-DIAGNOSTIC/2',
    'trigger=RESTORE_ORIGINAL',
    `device=${device.manufacturer} ${device.model} (API ${device.apiLevel})`,
    `firmware=${firmware.kind} (stockRom=${firmware.isStockRom})`,
    `command_executor=${privilege.executorInterfaceName}`,
    `slot=${sim.slotIndex + 1} subId=${sim.subId}`,
    `restored_identity=${sim.realMccMnc}/${sim.realCountryIso}/${sim.realCarrierName}`,
    `strategy=${clearStrategy} -> OK`,
  ].join('\n');

  return { updatedSim, diagnosticLog };
}

/**
 * Applies the integrated `carrier-ims-for-pixel` configuration to either the selected SIM
 * or both SIM slots simultaneously when `config.syncBothSims` ("Редактировать обе SIM одновременно") is enabled.
 */
export function applyPixelImsToSims(params: {
  sims: SimSlotState[];
  selectedSimIndex: number;
  config: PixelImsConfigState;
  device: DeviceHardwareSpec;
  firmware: FirmwareProfileInfo;
  privilege: ResolvedPrivilegeBackend;
}): { updatedSims: SimSlotState[]; affectedSlots: number[]; diagnosticLog: string } {
  const { sims, selectedSimIndex, config, device, firmware, privilege } = params;
  const oneUiLocked =
    isSamsungOneUiDetected(device) || firmware.kind === 'SAMSUNG_ONEUI';
  const effectiveInflateSignal = !oneUiLocked && Boolean(config.inflateSignalStrength);
  const effectiveForceLtePlus = !oneUiLocked && Boolean(config.forceLtePlusAggregation);

  const targetIndices = config.syncBothSims
    ? sims.map((_, i) => i)
    : [selectedSimIndex];

  const updatedSims = sims.map((sim, idx) => {
    if (!targetIndices.includes(idx)) return sim;
    const nextIso = config.customCountryIso.trim().toLowerCase() || sim.visibleCountryIso;
    const nextCarrier = config.customCarrierName.trim() || sim.visibleCarrierName;
    return {
      ...sim,
      visibleCountryIso: nextIso,
      visibleCarrierName: nextCarrier,
      countryLayerLive: Boolean(config.customCountryIso.trim()) || sim.countryLayerLive,
      imsState: {
        imsRegistered: true,
        volteActive: config.enableVoLTE,
        vowifiActive: config.enableVoWiFi,
        vonrActive: config.enableVoNR,
        vtActive: config.enableVT,
        crossSimActive: config.enableCrossSIM,
        utActive: config.enableUT,
        fiveGNrActive: config.enable5GNR,
        fiveGPlusIconActive: config.enable5GNR && config.enable5GPlusIcon,
        fiveGThresholdActive: config.enable5GNR && config.enable5GThreshold,
        show4GForLteActive: effectiveForceLtePlus ? false : config.enableShow4GForLTE,
        inflateSignalStrengthActive: effectiveInflateSignal,
        forceLtePlusAggregationActive: effectiveForceLtePlus,
        tiktokFixActive: config.enableTikTokNetworkFix,
      },
    };
  });

  const targetSubIds = targetIndices.map((idx) => sims[idx]?.subId ?? idx + 1);
  const aospTweakLines: string[] = [];
  if (oneUiLocked) {
    aospTweakLines.push(
      'aosp_carrier_tweaks=LOCKED (Samsung One UI detected via ro.build.version.oneui / SemFloatingFeature; keys omitted from PersistableBundle)'
    );
  } else {
    aospTweakLines.push(
      effectiveInflateSignal
        ? 'aosp_inflate_signal=inflate_signal_strength_bool:true'
        : 'aosp_inflate_signal=removed (standard carrier scale)',
      effectiveForceLtePlus
        ? 'aosp_force_lte_plus=hide_lte_plus_data_icon_bool:false, lte_plus_threshold_bandwidth_khz_int:0, show_4g_for_lte_data_icon_bool:false'
        : 'aosp_force_lte_plus=removed'
    );
  }

  const diagnosticLog = [
    'SRO-PIXEL-IMS-DIAGNOSTIC/2',
    'module=carrier-ims-for-pixel (PixelImsInstrumentationBridge)',
    `command_executor=${privilege.executorInterfaceName}`,
    `device=${device.manufacturer} ${device.model} (${firmware.romLabel})`,
    `sync_both_sims=${config.syncBothSims} (applied_subIds=${targetSubIds.join(',')})`,
    `keys_applied=VoLTE:${config.enableVoLTE}, VoWiFi:${config.enableVoWiFi}, VoNR:${config.enableVoNR}, VT:${config.enableVT}, CrossSIM:${config.enableCrossSIM}, UT:${config.enableUT}`,
    `5g_keys=5G_NR_NSA_SA:${config.enable5GNR}, 5GA_Plus_110MHz:${config.enable5GPlusIcon}, 5G_Thresholds:${config.enable5GThreshold}, Show4G:${effectiveForceLtePlus ? false : config.enableShow4GForLTE}`,
    ...aospTweakLines,
    `carrier_config_loader=overrideConfig(persistent=${config.preferPersistent}) -> IMS_REGISTERED=true`,
  ].join('\n');

  return {
    updatedSims,
    affectedSlots: targetIndices.map((i) => i + 1),
    diagnosticLog,
  };
}

export function resetPixelImsOnSims(params: {
  sims: SimSlotState[];
  selectedSimIndex: number;
  syncBothSims: boolean;
  privilege: ResolvedPrivilegeBackend;
}): { updatedSims: SimSlotState[]; diagnosticLog: string } {
  const { sims, selectedSimIndex, syncBothSims, privilege } = params;
  const targetIndices = syncBothSims ? sims.map((_, i) => i) : [selectedSimIndex];

  const updatedSims = sims.map((sim, idx) => {
    if (!targetIndices.includes(idx)) return sim;
    return {
      ...sim,
      imsState: {
        imsRegistered: false,
        volteActive: false,
        vowifiActive: false,
        vonrActive: false,
        vtActive: false,
        crossSimActive: false,
        utActive: false,
        fiveGNrActive: false,
        fiveGPlusIconActive: false,
        fiveGThresholdActive: false,
        show4GForLteActive: false,
        inflateSignalStrengthActive: false,
        forceLtePlusAggregationActive: false,
        tiktokFixActive: false,
      },
    };
  });

  return {
    updatedSims,
    diagnosticLog: `SRO-PIXEL-IMS-DIAGNOSTIC/2\nmodule=carrier-ims-for-pixel\naction=IMS_RESET\nexecutor=${privilege.executorInterfaceName}\nsync_both_sims=${syncBothSims} -> OK`,
  };
}

export function getCountryFlag(isoCode: string): string {
  const clean = isoCode.trim().toUpperCase();
  if (!/^[A-Z]{2}$/.test(clean)) return '🌐';
  const first = 0x1f1e6 + (clean.charCodeAt(0) - 65);
  const second = 0x1f1e6 + (clean.charCodeAt(1) - 65);
  return String.fromCodePoint(first, second);
}
