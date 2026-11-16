import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  DEVICE_PROFILES,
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
  SimSlotState,
  PixelImsConfigState,
} from './overrideEngine.ts';

function createMockSim(slotIndex: number, subId: number): SimSlotState {
  return {
    slotIndex,
    subId,
    isDefaultData: slotIndex === 0,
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
      tiktokFixActive: false,
    },
  };
}

describe('Merged SamsungRegionOverride + carrier-ims-for-pixel unit tests', () => {
  it('treats Google Pixel firmware as a stock ROM (isStockRom = true) alongside Samsung One UI, and supports AOSP resetprop', () => {
    const pixel9 = DEVICE_PROFILES.find((d) => d.id === 'pixel-9-pro-stock')!;
    const samsungS25 = DEVICE_PROFILES.find((d) => d.id === 'samsung-s25-ultra-oneui')!;
    const lineagePixel8 = DEVICE_PROFILES.find((d) => d.id === 'aosp-lineageos-pixel8')!;

    const pixelProfile = detectFirmwareProfile(pixel9);
    assert.equal(pixelProfile.kind, 'PIXEL_STOCK');
    assert.equal(pixelProfile.isStockRom, true);
    assert.equal(pixelProfile.supportsResetpropSystemProps, true);

    const samsungProfile = detectFirmwareProfile(samsungS25);
    assert.equal(samsungProfile.kind, 'SAMSUNG_ONEUI');
    assert.equal(samsungProfile.isStockRom, true);

    const lineageProfile = detectFirmwareProfile(lineagePixel8);
    assert.equal(lineageProfile.kind, 'AOSP_CUSTOM');
    assert.equal(lineageProfile.isStockRom, false);
    assert.equal(lineageProfile.supportsAospCarrierConfigOverride, true);
  });

  it('supports manual selection between Root (su) and Shizuku via unified CommandExecutor and interactive libsu Shell.getShell()', () => {
    const rootReady = {
      manager: 'MAGISK' as const,
      managerVersion: '28.1 (28100)',
      packageName: 'com.topjohnwu.magisk',
      suAvailable: true,
      rootGranted: true,
    };
    const shizukuReady = {
      installed: true,
      running: true,
      granted: true,
      version: '13.5.4',
    };

    const rootExec = resolvePrivilegeBackend('ROOT', rootReady, shizukuReady);
    assert.equal(rootExec.activeBackend, 'ROOT');
    assert.equal(rootExec.bypassesShizuku, true);
    assert.equal(rootExec.executorInterfaceName, 'RootSuCommandExecutor (CommandExecutor)');

    const libsuProbe = requestRootViaLibsu(rootReady);
    assert.equal(libsuProbe.isRoot, true);
    assert.ok(libsuProbe.statusMessageRu.includes('isRoot=true'));

    const shizukuExec = resolvePrivilegeBackend('SHIZUKU', rootReady, shizukuReady);
    assert.equal(shizukuExec.activeBackend, 'SHIZUKU');
    assert.equal(shizukuExec.bypassesShizuku, false);
    assert.equal(shizukuExec.executorInterfaceName, 'ShizukuCommandExecutor (CommandExecutor)');
  });

  it('applies identical parameters (including custom operator name) to both SIMs simultaneously and saves both profiles for Direct Boot restore', () => {
    const sims = [createMockSim(0, 2), createMockSim(1, 1)];
    const pixelDevice = DEVICE_PROFILES[0];
    const firmware = detectFirmwareProfile(pixelDevice);
    const privilege = resolvePrivilegeBackend(
      'ROOT',
      {
        manager: 'MAGISK',
        managerVersion: '28.1',
        packageName: 'com.topjohnwu.magisk',
        suAvailable: true,
        rootGranted: true,
      },
      { installed: false, running: false, granted: false, version: '' }
    );

    const dualOutcome = applyDisguiseToBothSims({
      sims,
      mccMnc: '45005',
      countryIso: 'kr',
      carrierName: 'MyCustomSKT 5G',
      layers: { appCountry: true, renameSimCard: true, simOperator: true },
      device: pixelDevice,
      firmware,
      privilege,
      bootSettings: {
        autoRestoreOnBoot: true,
        bootRadioHoldEnabled: true,
        bootRestoreDelaySeconds: 15,
        autoRestartIntervalMinutes: 30,
      },
      triggerSource: 'MANUAL_BOTH_SIMS',
    });

    assert.equal(dualOutcome.updatedSims.length, 2);
    assert.equal(dualOutcome.updatedSims[0].visibleCarrierName, 'MyCustomSKT 5G');
    assert.equal(dualOutcome.updatedSims[1].visibleCarrierName, 'MyCustomSKT 5G');
    assert.equal(dualOutcome.updatedSims[0].visibleCountryIso, 'kr');
    assert.equal(dualOutcome.updatedSims[1].visibleCountryIso, 'kr');
    assert.equal(dualOutcome.savedBootConfigs.length, 2);
    assert.equal(dualOutcome.savedBootConfigs[0].carrierName, 'MyCustomSKT 5G');
    assert.equal(dualOutcome.savedBootConfigs[1].carrierName, 'MyCustomSKT 5G');
    assert.ok(dualOutcome.diagnosticLog.includes('DeviceProtectedStorageContext'));
  });

  it('activates Boot Radio Hold (cmd phone radio disable -> spoof -> enable) on boot auto-restore with Root', () => {
    const sim1 = createMockSim(0, 2);
    const pixelDevice = DEVICE_PROFILES[0];
    const firmware = detectFirmwareProfile(pixelDevice);
    const privilege = resolvePrivilegeBackend(
      'ROOT',
      {
        manager: 'KERNELSU',
        managerVersion: '1.0.3',
        packageName: 'me.weishu.kernelsu',
        suAvailable: true,
        rootGranted: true,
      },
      { installed: false, running: false, granted: false, version: '' }
    );

    const applied = applyDisguiseToSim({
      sim: sim1,
      mccMnc: '45005',
      countryIso: 'kr',
      carrierName: 'SKTelecom',
      layers: { appCountry: true, renameSimCard: true, simOperator: true },
      device: pixelDevice,
      firmware,
      privilege,
      bootSettings: {
        autoRestoreOnBoot: true,
        bootRadioHoldEnabled: true,
        bootRestoreDelaySeconds: 15,
        autoRestartIntervalMinutes: 30,
      },
      triggerSource: 'BOOT_AUTO_RESTORE',
    });

    assert.equal(applied.updatedSim.visibleCountryIso, 'kr');
    assert.ok(applied.diagnosticLog.includes('boot_radio_hold=ACTIVE'));
    assert.ok(applied.diagnosticLog.includes('resetprop gsm.sim.operator.numeric=45005'));
  });

  it('applies carrier-ims-for-pixel features to both SIMs simultaneously when syncBothSims is true, or single SIM when false', () => {
    const sims = [createMockSim(0, 2), createMockSim(1, 1)];
    const pixelDevice = DEVICE_PROFILES[0];
    const firmware = detectFirmwareProfile(pixelDevice);
    const privilege = resolvePrivilegeBackend(
      'ROOT',
      {
        manager: 'MAGISK',
        managerVersion: '28.1',
        packageName: 'com.topjohnwu.magisk',
        suAvailable: true,
        rootGranted: true,
      },
      { installed: true, running: true, granted: true, version: '13.5.4' }
    );

    const baseImsConfig: PixelImsConfigState = {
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
      enableShow4GForLTE: true,
      enableTikTokNetworkFix: false,
      preferPersistent: true,
      customCarrierName: '',
      customCountryIso: '',
    };

    // 1. Test Sync SIMs = true (both SIM 1 and SIM 2 updated)
    const syncedResult = applyPixelImsToSims({
      sims,
      selectedSimIndex: 0,
      config: baseImsConfig,
      device: pixelDevice,
      firmware,
      privilege,
    });

    assert.deepEqual(syncedResult.affectedSlots, [1, 2]);
    assert.equal(syncedResult.updatedSims[0].imsState.imsRegistered, true);
    assert.equal(syncedResult.updatedSims[1].imsState.imsRegistered, true);
    assert.equal(syncedResult.updatedSims[0].imsState.volteActive, true);
    assert.equal(syncedResult.updatedSims[1].imsState.vonrActive, true);
    assert.equal(syncedResult.updatedSims[1].imsState.fiveGPlusIconActive, true);

    // 2. Test Sync SIMs = false (only selected SIM 2 updated after reset)
    const resetAll = resetPixelImsOnSims({
      sims: syncedResult.updatedSims,
      selectedSimIndex: 0,
      syncBothSims: true,
      privilege,
    });
    assert.equal(resetAll.updatedSims[0].imsState.imsRegistered, false);
    assert.equal(resetAll.updatedSims[1].imsState.imsRegistered, false);

    const singleSimResult = applyPixelImsToSims({
      sims: resetAll.updatedSims,
      selectedSimIndex: 1,
      config: { ...baseImsConfig, syncBothSims: false },
      device: pixelDevice,
      firmware,
      privilege,
    });
    assert.deepEqual(singleSimResult.affectedSlots, [2]);
    assert.equal(singleSimResult.updatedSims[0].imsState.imsRegistered, false);
    assert.equal(singleSimResult.updatedSims[1].imsState.imsRegistered, true);
  });

  it('clamps timers and validates inputs', () => {
    assert.equal(clampBootDelaySeconds(1), 3);
    assert.equal(clampAutoRestartMinutes(30), 30);
    assert.equal(formatCountdownTimer(90), '01:30');
    assert.equal(
      validateDisguiseInputs('45005', 'kr', {
        appCountry: true,
        renameSimCard: true,
        simOperator: true,
      }).valid,
      true
    );
    const restored = restoreSimOriginal({
      sim: createMockSim(0, 2),
      device: DEVICE_PROFILES[0],
      firmware: detectFirmwareProfile(DEVICE_PROFILES[0]),
      privilege: resolvePrivilegeBackend(
        'ROOT',
        {
          manager: 'MAGISK',
          managerVersion: '28.1',
          packageName: 'com.topjohnwu.magisk',
          suAvailable: true,
          rootGranted: true,
        },
        { installed: false, running: false, granted: false, version: '' }
      ),
    });
    assert.equal(restored.updatedSim.simLayerLive, false);
  });

  it('applies AOSP 5-bars and Force LTE+ switches on AOSP ROMs (including Samsung custom AOSP) and locks/omits them on Samsung One UI', () => {
    const pixelDevice = DEVICE_PROFILES.find((d) => d.id === 'pixel-9-pro-stock')!;
    const samsungOneUi = DEVICE_PROFILES.find((d) => d.id === 'samsung-s25-ultra-oneui')!;
    const samsungLineage = DEVICE_PROFILES.find((d) => d.id === 'samsung-s24-lineageos-aosp')!;

    assert.equal(isSamsungOneUiDetected(pixelDevice), false);
    assert.equal(isSamsungOneUiDetected(samsungLineage), false);
    assert.equal(isSamsungOneUiDetected(samsungOneUi), true);

    const privilege = resolvePrivilegeBackend(
      'ROOT',
      {
        manager: 'MAGISK',
        managerVersion: '28.1',
        packageName: 'com.topjohnwu.magisk',
        suAvailable: true,
        rootGranted: true,
      },
      { installed: true, running: true, granted: true, version: '13.5.4' }
    );

    const configWithTweaks: PixelImsConfigState = {
      syncBothSims: false,
      enableVoLTE: true,
      enableVoWiFi: true,
      enableVT: true,
      enableVoNR: true,
      enableCrossSIM: true,
      enableUT: true,
      enable5GNR: true,
      enable5GThreshold: true,
      enable5GPlusIcon: true,
      enableShow4GForLTE: true,
      inflateSignalStrength: true,
      forceLtePlusAggregation: true,
      enableTikTokNetworkFix: false,
      preferPersistent: false,
      customCarrierName: '',
      customCountryIso: '',
    };

    const aospApplied = applyPixelImsToSims({
      sims: [createMockSim(0, 2)],
      selectedSimIndex: 0,
      config: configWithTweaks,
      device: samsungLineage,
      firmware: detectFirmwareProfile(samsungLineage),
      privilege,
    });
    assert.equal(aospApplied.updatedSims[0].imsState.inflateSignalStrengthActive, true);
    assert.equal(aospApplied.updatedSims[0].imsState.forceLtePlusAggregationActive, true);
    assert.equal(aospApplied.updatedSims[0].imsState.show4GForLteActive, false);
    assert.ok(aospApplied.diagnosticLog.includes('inflate_signal_strength_bool:true'));
    assert.ok(aospApplied.diagnosticLog.includes('lte_plus_threshold_bandwidth_khz_int:0'));

    const oneUiApplied = applyPixelImsToSims({
      sims: [createMockSim(0, 2)],
      selectedSimIndex: 0,
      config: configWithTweaks,
      device: samsungOneUi,
      firmware: detectFirmwareProfile(samsungOneUi),
      privilege,
    });
    assert.equal(oneUiApplied.updatedSims[0].imsState.inflateSignalStrengthActive, false);
    assert.equal(oneUiApplied.updatedSims[0].imsState.forceLtePlusAggregationActive, false);
    assert.ok(oneUiApplied.diagnosticLog.includes('aosp_carrier_tweaks=LOCKED'));
  });
});
