import React, { useState } from 'react';
import {
  Check,
  Radio,
  RefreshCw,
  Signal,
  Smartphone,
  Sparkles,
  Wifi,
  Wrench,
  FileText,
  ArrowLeft,
} from 'lucide-react';
import {
  PixelImsConfigState,
  ResolvedPrivilegeBackend,
  SimSlotState,
  getCountryFlag,
} from '../utils/overrideEngine';

interface PixelImsViewProps {
  lang: 'ru' | 'en';
  sims: SimSlotState[];
  selectedSimIndex: number;
  imsConfig: PixelImsConfigState;
  privilege: ResolvedPrivilegeBackend;
  isSamsungOneUi?: boolean;
  onSelectSim: (index: number) => void;
  onChangeConfig: (next: PixelImsConfigState) => void;
  onApplyIms: () => void;
  onResetIms: () => void;
  onRestartIms: () => void;
  onInjectApn: () => void;
  onCaptivePortalFix: (cnMode: boolean) => void;
  onBackToRegionTab: () => void;
}

export const PixelImsView: React.FC<PixelImsViewProps> = ({
  lang,
  sims,
  selectedSimIndex,
  imsConfig,
  privilege,
  isSamsungOneUi = false,
  onSelectSim,
  onChangeConfig,
  onApplyIms,
  onResetIms,
  onRestartIms,
  onInjectApn,
  onCaptivePortalFix,
  onBackToRegionTab,
}) => {
  const [showDumpModal, setShowDumpModal] = useState<boolean>(false);
  const selectedSim = sims[selectedSimIndex] || sims[0];

  const renderSwitch = (
    checked: boolean,
    onChange: (next: boolean) => void,
    ariaLabel: string,
    disabled: boolean = false
  ) => (
    <button
      type="button"
      role="switch"
      disabled={disabled}
      aria-label={ariaLabel}
      aria-checked={disabled ? false : checked}
      onClick={() => {
        if (!disabled) onChange(!checked);
      }}
      className={`relative inline-flex h-7 w-12 shrink-0 items-center rounded-full transition-colors ${
        disabled
          ? 'cursor-not-allowed bg-[#252B2C] opacity-50'
          : checked
          ? 'cursor-pointer bg-[#7FD1DE]'
          : 'cursor-pointer bg-[#303637]'
      }`}
    >
      <span
        className={`inline-block h-5 w-5 transform rounded-full transition-transform ${
          !disabled && checked
            ? 'translate-x-6 bg-[#00363D]'
            : 'translate-x-1 bg-[#BFC8CA]'
        }`}
      />
    </button>
  );

  return (
    <div className="space-y-3.5">
      {/* Top Banner: Merged carrier-ims-for-pixel header + Sync SIMs Master Toggle */}
      <div className="rounded-[24px] border border-[#2F3738] bg-[#171D1E] p-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-3">
            <button
              type="button"
              onClick={onBackToRegionTab}
              className="flex h-9 w-9 items-center justify-center rounded-xl bg-[#252B2C] text-[#BFC8CA] transition hover:bg-[#303637] hover:text-white"
              title={lang === 'ru' ? 'Назад к подмене региона' : 'Back to Region Override'}
            >
              <ArrowLeft className="h-4 w-4" />
            </button>
            <div>
              <div className="flex flex-wrap items-center gap-2">
                <h2 className="text-lg font-bold text-[#DEE3E5]">
                  {lang === 'ru'
                    ? 'Carrier IMS for Pixel (VoLTE · VoWiFi · VoNR · 5G+)'
                    : 'Carrier IMS for Pixel (VoLTE · VoWiFi · VoNR · 5G+)'}
                </h2>
                <span className="rounded-md bg-[#004F58] px-2 py-0.5 font-mono text-[10px] font-bold text-[#7FD1DE]">
                  {privilege.activeBackend === 'ROOT' ? 'ROOT (su)' : 'SHIZUKU'}
                </span>
              </div>
              <p className="text-xs text-[#899295]">
                {lang === 'ru'
                  ? `Интегрированный модуль ryfineZ/carrier-ims-for-pixel · Исполнитель: ${privilege.executorInterfaceName}`
                  : `Integrated ryfineZ/carrier-ims-for-pixel module · Executor: ${privilege.executorInterfaceName}`}
              </p>
            </div>
          </div>

          <div className="flex items-center gap-2">
            <button
              type="button"
              onClick={() => setShowDumpModal(true)}
              className="inline-flex items-center gap-1.5 rounded-xl border border-[#3F484A] bg-[#252B2C] px-3 py-1.5 text-xs font-semibold text-[#DEE3E5] transition hover:border-[#7FD1DE]"
            >
              <FileText className="h-3.5 w-3.5 text-[#7FD1DE]" />
              <span>{lang === 'ru' ? 'Дамп CarrierConfig' : 'CarrierConfig Dump'}</span>
            </button>
          </div>
        </div>
      </div>

      <div className="grid grid-cols-1 gap-3.5 lg:grid-cols-2 lg:items-start">
        {/* LEFT COLUMN: Dual SIM Selector + Sync SIMs + IMS Status + Voice IMS */}
        <div className="space-y-3.5">
          {/* Dual SIM Cards with IMS Status Badges */}
          <div className="grid grid-cols-2 gap-2.5">
            {sims.map((sim, idx) => {
              const selected = idx === selectedSimIndex;
              const syncedHighlight = imsConfig.syncBothSims;
              const flag = getCountryFlag(sim.visibleCountryIso);
              return (
                <button
                  key={sim.slotIndex}
                  type="button"
                  onClick={() => onSelectSim(idx)}
                  className={`flex flex-col justify-between rounded-[22px] p-3.5 text-left transition-all ${
                    selected || syncedHighlight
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
                        {syncedHighlight && (
                          <span className="rounded-md bg-[#004F58] px-1.5 py-0.5 font-mono text-[10px] font-bold text-[#7FD1DE]">
                            SYNC
                          </span>
                        )}
                      </div>
                      {(selected || syncedHighlight) && (
                        <span className="flex h-5 w-5 items-center justify-center rounded-full bg-[#7FD1DE] text-[#00363D]">
                          <Check className="h-3.5 w-3.5 stroke-[3]" />
                        </span>
                      )}
                    </div>

                    <div className="mt-2 flex items-baseline gap-2">
                      <span className="text-xl leading-none">{flag}</span>
                      <span className="text-lg font-bold text-[#DEE3E5] uppercase">
                        {sim.visibleCountryIso}
                      </span>
                      <span className="font-mono text-xs text-[#BFC8CA]">
                        {sim.visibleMccMnc}
                      </span>
                    </div>

                    <div className="mt-0.5 truncate text-xs text-[#899295]">
                      {sim.visibleCarrierName} · sub {sim.subId}
                    </div>
                  </div>

                  <div className="mt-2.5 flex flex-wrap items-center justify-between gap-1 border-t border-[#2B3335] pt-2 text-[10px]">
                    {sim.imsState.imsRegistered ? (
                      <>
                        <span className="font-mono font-bold text-[#7BD69B]">
                          IMS LIVE
                        </span>
                        <div className="flex flex-wrap gap-1">
                          {sim.imsState.volteActive && (
                            <span className="rounded bg-[#005228] px-1 py-0.5 font-mono font-bold text-[#7BD69B]">
                              VoLTE
                            </span>
                          )}
                          {sim.imsState.vowifiActive && (
                            <span className="rounded bg-[#005228] px-1 py-0.5 font-mono font-bold text-[#7BD69B]">
                              VoWiFi
                            </span>
                          )}
                          {sim.imsState.fiveGPlusIconActive && (
                            <span className="rounded bg-[#005228] px-1 py-0.5 font-mono font-bold text-[#7BD69B]">
                              5GA+
                            </span>
                          )}
                        </div>
                      </>
                    ) : (
                      <span className="text-[#899295]">
                        {lang === 'ru' ? 'IMS по умолчанию' : 'Default IMS'}
                      </span>
                    )}
                  </div>
                </button>
              );
            })}
          </div>

          {/* Dedicated "Редактировать обе SIM одновременно" (Sync SIMs) Card */}
          <div className="rounded-[24px] bg-[#171D1E] p-4 ring-1 ring-[#7FD1DE]/30">
            <div className="flex items-center justify-between gap-3">
              <div>
                <div className="flex items-center gap-2">
                  <Smartphone className="h-4 w-4 text-[#7FD1DE]" />
                  <h3 className="text-base font-semibold text-[#DEE3E5]">
                    {lang === 'ru'
                      ? 'Редактировать обе SIM одновременно (Sync SIMs)'
                      : 'Edit both SIMs simultaneously (Sync SIMs)'}
                  </h3>
                </div>
                <p className="mt-1 text-xs text-[#BFC8CA]">
                  {imsConfig.syncBothSims
                    ? lang === 'ru'
                      ? 'Включено: все настройки VoLTE, VoWiFi, VoNR и 5G применяются сразу к SIM 1 и SIM 2'
                      : 'Enabled: all VoLTE, VoWiFi, VoNR, and 5G settings apply to both SIM 1 and SIM 2 in batch'
                    : lang === 'ru'
                    ? `Выключено: изменения применяются только к выбранной SIM ${selectedSimIndex + 1} (subId ${selectedSim.subId})`
                    : `Disabled: changes apply only to selected SIM ${selectedSimIndex + 1} (subId ${selectedSim.subId})`}
                </p>
              </div>
              {renderSwitch(
                imsConfig.syncBothSims,
                (next) => onChangeConfig({ ...imsConfig, syncBothSims: next }),
                'Sync SIMs'
              )}
            </div>
          </div>

          {/* IMS Registration Status & Restart IMS Card */}
          <div className="rounded-[24px] bg-[#171D1E] p-4">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div className="flex items-center gap-3">
                <div
                  className={`flex h-10 w-10 items-center justify-center rounded-2xl ${
                    selectedSim.imsState.imsRegistered
                      ? 'bg-[#005228] text-[#7BD69B]'
                      : 'bg-[#252B2C] text-[#BFC8CA]'
                  }`}
                >
                  <Radio className="h-5 w-5" />
                </div>
                <div>
                  <div className="flex items-center gap-2">
                    <h3 className="text-sm font-semibold text-[#DEE3E5]">
                      {lang === 'ru' ? 'Статус регистрации IMS' : 'IMS Registration Status'}
                    </h3>
                    <span
                      className={`rounded-md px-1.5 py-0.5 font-mono text-[10px] font-bold uppercase ${
                        selectedSim.imsState.imsRegistered
                          ? 'bg-[#7BD69B] text-[#00391B]'
                          : 'bg-[#303637] text-[#BFC8CA]'
                      }`}
                    >
                      {selectedSim.imsState.imsRegistered ? 'REGISTERED' : 'STANDBY'}
                    </span>
                  </div>
                  <p className="mt-0.5 font-mono text-xs text-[#899295]">
                    ITelephony.isImsRegistered(subId={selectedSim.subId}) ={' '}
                    {String(selectedSim.imsState.imsRegistered)}
                  </p>
                </div>
              </div>

              <button
                type="button"
                onClick={onRestartIms}
                className="inline-flex items-center gap-1.5 rounded-xl border border-[#3F484A] bg-[#252B2C] px-3.5 py-2 text-xs font-semibold text-[#DEE3E5] transition hover:border-[#7FD1DE] hover:bg-[#303637]"
              >
                <RefreshCw className="h-3.5 w-3.5 text-[#7FD1DE]" />
                <span>{lang === 'ru' ? 'Перезапустить IMS' : 'Restart IMS'}</span>
              </button>
            </div>
          </div>

          {/* Voice & Calling IMS Features Card */}
          <div className="rounded-[24px] bg-[#171D1E] p-4 space-y-3.5">
            <div className="flex items-center gap-2 font-mono text-[11px] font-bold tracking-wider text-[#7FD1DE] uppercase">
              <Wifi className="h-4 w-4" />
              <span>
                {lang === 'ru'
                  ? 'Голосовые вызовы и IMS (VoLTE / VoWiFi / VoNR)'
                  : 'Voice & IMS Calling (VoLTE / VoWiFi / VoNR)'}
              </span>
            </div>

            {(
              [
                {
                  key: 'enableVoLTE' as const,
                  titleRu: 'VoLTE (4G HD Voice)',
                  titleEn: 'VoLTE (4G HD Voice)',
                  descRu:
                    'Активирует голосовые вызовы через LTE и разблокирует переключатель в настройках сети',
                  descEn: 'Enables 4G HD voice calls and unlocks the Enhanced 4G LTE toggle',
                },
                {
                  key: 'enableVoWiFi' as const,
                  titleRu: 'VoWiFi (Звонки по Wi-Fi / WFC)',
                  titleEn: 'VoWiFi (Wi-Fi Calling / WFC)',
                  descRu:
                    'Включает вызовы через Wi-Fi, выбор приоритета «Только Wi-Fi» и роуминг WFC',
                  descEn: 'Enables Wi-Fi calling, Wi-Fi Only mode, and WFC roaming preferences',
                },
                {
                  key: 'enableVoNR' as const,
                  titleRu: 'VoNR (Голос через 5G Standalone)',
                  titleEn: 'VoNR (5G Standalone Voice)',
                  descRu:
                    'Активирует передачу голоса в сети 5G SA (KEY_VONR_ENABLED_BOOL + видимость в меню)',
                  descEn: 'Enables 5G HD voice calls and reveals the VoNR toggle in system settings',
                },
                {
                  key: 'enableVT' as const,
                  titleRu: 'VT (Видеозвонки оператора IMS)',
                  titleEn: 'VT (Carrier Video Calling)',
                  descRu: 'Разрешает штатные видеовызовы по сотовой сети (KEY_CARRIER_VT_AVAILABLE_BOOL)',
                  descEn: 'Enables native carrier video calling over IMS',
                },
                {
                  key: 'enableCrossSIM' as const,
                  titleRu: 'Cross-SIM Calling (Межсим-вызовы Dual SIM)',
                  titleEn: 'Cross-SIM Calling (Backup Calling)',
                  descRu:
                    'Позволяет одной SIM совершать звонки по VoWiFi через мобильные данные второй SIM',
                  descEn: 'Allows one SIM to place VoWiFi calls over the cellular data of the other SIM',
                },
                {
                  key: 'enableUT' as const,
                  titleRu: 'UT Supplementary Services (Услуги связи)',
                  titleEn: 'UT Supplementary Services',
                  descRu:
                    'Управление переадресацией и ожиданием вызова по протоколу IMS XCAP / UT',
                  descEn: 'Call forwarding, call waiting, and supplementary services over IMS UT',
                },
              ] as const
            ).map((item) => (
              <div
                key={item.key}
                className="flex items-center justify-between gap-3 border-t border-[#252B2C] pt-3 first:border-t-0 first:pt-0"
              >
                <div className="min-w-0 flex-1">
                  <div className="text-sm font-semibold text-[#DEE3E5]">
                    {lang === 'ru' ? item.titleRu : item.titleEn}
                  </div>
                  <div className="text-xs text-[#899295]">
                    {lang === 'ru' ? item.descRu : item.descEn}
                  </div>
                </div>
                {renderSwitch(
                  imsConfig[item.key],
                  (next) => onChangeConfig({ ...imsConfig, [item.key]: next }),
                  item.titleEn
                )}
              </div>
            ))}
          </div>
        </div>

        {/* RIGHT COLUMN: 5G NR & Signal Bar Tweaks + Custom Carrier/ISO + Extra Tools */}
        <div className="space-y-3.5">
          {/* 5G NR & Signal Bar Tweaks Card */}
          <div className="rounded-[24px] bg-[#171D1E] p-4 space-y-3.5">
            <div className="flex items-center gap-2 font-mono text-[11px] font-bold tracking-wider text-[#7FD1DE] uppercase">
              <Signal className="h-4 w-4" />
              <span>
                {lang === 'ru'
                  ? 'Сеть 5G NR, 5GA/5G+ и индикация сигнала'
                  : '5G NR Network, 5GA/5G+ Icon & Signal Thresholds'}
              </span>
            </div>

            {(
              [
                {
                  key: 'enable5GNR' as const,
                  titleRu: '5G NR (Режимы NSA + SA)',
                  titleEn: '5G NR (NSA + SA Availability)',
                  descRu:
                    'Разблокирует подключение к 5G Non-Standalone и Standalone (CARRIER_NR_AVAILABILITY)',
                  descEn: 'Unlocks both 5G Non-Standalone (NSA) and Standalone (SA) in CarrierConfig',
                },
                {
                  key: 'enable5GPlusIcon' as const,
                  titleRu: 'Иконка 5GA / 5G+ (NR Advanced 110 MHz)',
                  titleEn: '5GA / 5G+ Icon (NR Advanced 110 MHz)',
                  descRu:
                    'Включает значок 5G+ при агрегации полосы ≥110 МГц на диапазонах n1/n3/n8/n28/n41/n78/n79',
                  descEn: 'Enables 5G+ status bar icon on Sub-6 bands (1, 3, 8, 28, 41, 78, 79)',
                },
                {
                  key: 'enable5GThreshold' as const,
                  titleRu: 'Калибровка порогов сигнала 5G (-128..-98 dBm)',
                  titleEn: '5G Signal Strength Threshold Calibration',
                  descRu:
                    'Настраивает пороги SSRSRP (-128, -118, -108, -98 dBm) для точного отображения делений 5G',
                  descEn: 'Calibrates 5G NR SSRSRP signal bars (-128, -118, -108, -98 dBm)',
                },
                {
                  key: 'enableShow4GForLTE' as const,
                  titleRu: 'Показывать значок 4G вместо LTE',
                  titleEn: 'Show 4G icon instead of LTE',
                  descRu: 'Заменяет системный индикатор LTE в строке состояния на 4G / 4G+',
                  descEn: 'Displays 4G / 4G+ instead of LTE in the status bar',
                },
              ] as const
            ).map((item) => (
              <div
                key={item.key}
                className="flex items-center justify-between gap-3 border-t border-[#252B2C] pt-3 first:border-t-0 first:pt-0"
              >
                <div className="min-w-0 flex-1">
                  <div className="text-sm font-semibold text-[#DEE3E5]">
                    {lang === 'ru' ? item.titleRu : item.titleEn}
                  </div>
                  <div className="text-xs text-[#899295]">
                    {lang === 'ru' ? item.descRu : item.descEn}
                  </div>
                </div>
                {renderSwitch(
                  imsConfig[item.key],
                  (next) => onChangeConfig({ ...imsConfig, [item.key]: next }),
                  item.titleEn
                )}
              </div>
            ))}

            {/* Switch 1: 5 полосок сигнала (AOSP) */}
            <div className="flex items-center justify-between gap-3 border-t border-[#252B2C] pt-3">
              <div className="min-w-0 flex-1">
                <div
                  className={`text-sm font-semibold ${
                    isSamsungOneUi ? 'text-[#899295]' : 'text-[#DEE3E5]'
                  }`}
                >
                  {lang === 'ru'
                    ? '5 полосок сигнала (AOSP)'
                    : '5 Signal Bars (AOSP)'}
                </div>
                <div className="text-xs text-[#899295]">
                  {lang === 'ru'
                    ? 'Добавляет в PersistableBundle ключ "inflate_signal_strength_bool" = true (при выключении удаляет ключ, возвращая стандартную шкалу оператора)'
                    : 'Adds "inflate_signal_strength_bool" = true to PersistableBundle (removes key when disabled)'}
                </div>
              </div>
              {renderSwitch(
                !isSamsungOneUi && Boolean(imsConfig.inflateSignalStrength),
                (next) =>
                  onChangeConfig({
                    ...imsConfig,
                    inflateSignalStrength: isSamsungOneUi ? false : next,
                  }),
                '5 полосок сигнала (AOSP)',
                isSamsungOneUi
              )}
            </div>

            {/* Switch 2: Принудительный LTE+ при агрегации (от 2 каналов) */}
            <div className="flex items-center justify-between gap-3 border-t border-[#252B2C] pt-3">
              <div className="min-w-0 flex-1">
                <div
                  className={`text-sm font-semibold ${
                    isSamsungOneUi ? 'text-[#899295]' : 'text-[#DEE3E5]'
                  }`}
                >
                  {lang === 'ru'
                    ? 'Принудительный LTE+ при агрегации (от 2 каналов)'
                    : 'Force LTE+ on Carrier Aggregation (2+ channels)'}
                </div>
                <div className="text-xs text-[#899295]">
                  {lang === 'ru'
                    ? 'Добавляет "hide_lte_plus_data_icon_bool" = false, "lte_plus_threshold_bandwidth_khz_int" = 0, "show_4g_for_lte_data_icon_bool" = false (при выключении удаляет эти три ключа)'
                    : 'Adds "hide_lte_plus_data_icon_bool" = false, "lte_plus_threshold_bandwidth_khz_int" = 0, "show_4g_for_lte_data_icon_bool" = false'}
                </div>
              </div>
              {renderSwitch(
                !isSamsungOneUi && Boolean(imsConfig.forceLtePlusAggregation),
                (next) =>
                  onChangeConfig({
                    ...imsConfig,
                    forceLtePlusAggregation: isSamsungOneUi ? false : next,
                  }),
                'Принудительный LTE+ при агрегации (от 2 каналов)',
                isSamsungOneUi
              )}
            </div>

            {/* Samsung One UI Auto-Lock Notice */}
            {isSamsungOneUi && (
              <div className="rounded-xl border border-[#FFB4AB]/40 bg-[#93000A]/25 px-3 py-2 text-xs font-medium text-[#FFB4AB]">
                Заблокировано: работает только на прошивках AOSP (не поддерживается в Samsung One UI)
              </div>
            )}

            {(
              [
                {
                  key: 'enableTikTokNetworkFix' as const,
                  titleRu: 'TikTok Network Fix (Синхронизация MCC с ISO)',
                  titleEn: 'TikTok Network Fix (Sync MCC with ISO)',
                  descRu:
                    'Записывает тестовый MCC вместе с Country ISO в ITelephony для обхода региональной блокировки',
                  descEn: 'Synchronizes test MCC override with CarrierConfig Country ISO',
                },
                {
                  key: 'preferPersistent' as const,
                  titleRu: 'Persistent CarrierConfig (Сохранять в системе)',
                  titleEn: 'Persistent CarrierConfig Override',
                  descRu:
                    'Вызывает overrideConfig(subId, bundle, persistent=true) с автоматическим откатом на transient',
                  descEn: 'Invokes overrideConfig(subId, bundle, persistent=true) with transient fallback',
                },
              ] as const
            ).map((item) => (
              <div
                key={item.key}
                className="flex items-center justify-between gap-3 border-t border-[#252B2C] pt-3"
              >
                <div className="min-w-0 flex-1">
                  <div className="text-sm font-semibold text-[#DEE3E5]">
                    {lang === 'ru' ? item.titleRu : item.titleEn}
                  </div>
                  <div className="text-xs text-[#899295]">
                    {lang === 'ru' ? item.descRu : item.descEn}
                  </div>
                </div>
                {renderSwitch(
                  imsConfig[item.key],
                  (next) => onChangeConfig({ ...imsConfig, [item.key]: next }),
                  item.titleEn
                )}
              </div>
            ))}
          </div>

          {/* Extra Tools Card from carrier-ims-for-pixel (ApnModifier + CaptivePortalFixer) */}
          <div className="rounded-[24px] bg-[#171D1E] p-4 space-y-3">
            <div className="flex items-center gap-2 font-mono text-[11px] font-bold tracking-wider text-[#7FD1DE] uppercase">
              <Wrench className="h-4 w-4" />
              <span>
                {lang === 'ru'
                  ? 'Инструменты Pixel IMS (APN и Captive Portal)'
                  : 'Pixel IMS Extra Tools (APN & Captive Portal)'}
              </span>
            </div>

            <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
              <button
                type="button"
                onClick={onInjectApn}
                className="flex items-center justify-center gap-2 rounded-2xl border border-[#3F484A] bg-[#1B2122] px-3.5 py-2.5 text-xs font-semibold text-[#DEE3E5] transition hover:border-[#7FD1DE] hover:bg-[#252B2C]"
              >
                <Sparkles className="h-4 w-4 text-[#7FD1DE]" />
                <span>
                  {lang === 'ru'
                    ? 'Восстановить APN (ApnModifier)'
                    : 'Restore Default APN'}
                </span>
              </button>

              <button
                type="button"
                onClick={() => onCaptivePortalFix(true)}
                className="flex items-center justify-center gap-2 rounded-2xl border border-[#3F484A] bg-[#1B2122] px-3.5 py-2.5 text-xs font-semibold text-[#DEE3E5] transition hover:border-[#7FD1DE] hover:bg-[#252B2C]"
              >
                <Wifi className="h-4 w-4 text-[#7BD69B]" />
                <span>
                  {lang === 'ru'
                    ? 'Captive Portal Fix (Gstatic)'
                    : 'Captive Portal Fix'}
                </span>
              </button>
            </div>

            {/* Primary Apply / Reset Buttons for Pixel IMS */}
            <div className="grid grid-cols-2 gap-2.5 pt-2">
              <button
                type="button"
                onClick={onApplyIms}
                className="flex items-center justify-center gap-2 rounded-[20px] bg-[#7FD1DE] px-4 py-3 text-sm font-semibold text-[#00363D] transition hover:bg-[#9BE0EC]"
              >
                <Check className="h-4 w-4 stroke-[3]" />
                <span>
                  {imsConfig.syncBothSims
                    ? lang === 'ru'
                      ? 'Применить IMS (Обе SIM)'
                      : 'Apply IMS (Both SIMs)'
                    : lang === 'ru'
                    ? `Применить IMS (SIM ${selectedSimIndex + 1})`
                    : `Apply IMS (SIM ${selectedSimIndex + 1})`}
                </span>
              </button>

              <button
                type="button"
                onClick={onResetIms}
                className="flex items-center justify-center gap-2 rounded-[20px] bg-[#303637] px-4 py-3 text-sm font-semibold text-[#DEE3E5] transition hover:bg-[#3B4244]"
              >
                <span>
                  {imsConfig.syncBothSims
                    ? lang === 'ru'
                      ? 'Сбросить IMS (Обе SIM)'
                      : 'Reset IMS (Both SIMs)'
                    : lang === 'ru'
                    ? `Сбросить IMS (SIM ${selectedSimIndex + 1})`
                    : `Reset IMS (SIM ${selectedSimIndex + 1})`}
                </span>
              </button>
            </div>
          </div>
        </div>
      </div>

      {/* CarrierConfig Dump Modal */}
      {showDumpModal && (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center bg-black/75 p-4 backdrop-blur-xs"
          role="dialog"
          aria-modal="true"
        >
          <div className="w-full max-w-2xl rounded-[24px] border border-[#3F484A] bg-[#1B2122] p-5 text-[#DEE3E5] shadow-2xl">
            <div className="flex items-center justify-between border-b border-[#2B3335] pb-3">
              <h3 className="text-base font-bold">
                CarrierConfig Dump — SIM {selectedSim.slotIndex + 1} (subId={selectedSim.subId})
              </h3>
              <button
                type="button"
                onClick={() => setShowDumpModal(false)}
                className="rounded-lg bg-[#252B2C] px-3 py-1 text-xs font-semibold text-[#BFC8CA] hover:text-white"
              >
                {lang === 'ru' ? 'Закрыть' : 'Close'}
              </button>
            </div>
            <pre className="mt-3 max-h-96 overflow-auto rounded-xl bg-[#0E1415] p-3.5 font-mono text-xs leading-relaxed text-[#7FD1DE]">
              {[
                `// PersistableBundle Dump (${privilege.executorInterfaceName})`,
                `subId = ${selectedSim.subId} (syncBothSims = ${imsConfig.syncBothSims})`,
                `carrier_volte_available_bool = ${imsConfig.enableVoLTE}`,
                `editable_enhanced_4g_lte_bool = ${imsConfig.enableVoLTE}`,
                `carrier_wfc_ims_available_bool = ${imsConfig.enableVoWiFi}`,
                `carrier_wfc_supports_wifi_only_bool = ${imsConfig.enableVoWiFi}`,
                `editable_wfc_mode_bool = ${imsConfig.enableVoWiFi}`,
                `vonr_enabled_bool = ${imsConfig.enableVoNR}`,
                `vonr_setting_visibility_bool = ${imsConfig.enableVoNR}`,
                `carrier_vt_available_bool = ${imsConfig.enableVT}`,
                `carrier_cross_sim_ims_available_bool = ${imsConfig.enableCrossSIM}`,
                `carrier_supports_ss_over_ut_bool = ${imsConfig.enableUT}`,
                `carrier_nr_availabilities_int_array = ${
                  imsConfig.enable5GNR ? '[1 (NSA), 2 (SA)]' : '[]'
                }`,
                `nr_advanced_threshold_bandwidth_khz_int = ${
                  imsConfig.enable5GPlusIcon ? 110000 : 0
                }`,
                `additional_nr_advanced_bands_int_array = ${
                  imsConfig.enable5GPlusIcon ? '[1, 3, 8, 28, 41, 78, 79]' : '[]'
                }`,
                `5g_nr_ssrsrp_thresholds_int_array = ${
                  imsConfig.enable5GThreshold ? '[-128, -118, -108, -98]' : 'default'
                }`,
                ...(
                  !isSamsungOneUi && imsConfig.inflateSignalStrength
                    ? ['inflate_signal_strength_bool = true']
                    : []
                ),
                ...(
                  !isSamsungOneUi && imsConfig.forceLtePlusAggregation
                    ? [
                        'hide_lte_plus_data_icon_bool = false',
                        'lte_plus_threshold_bandwidth_khz_int = 0',
                        'show_4g_for_lte_data_icon_bool = false',
                      ]
                    : [`show_4g_for_lte_data_icon_bool = ${imsConfig.enableShow4GForLTE}`]
                ),
                `sim_country_iso_override_string = "${selectedSim.visibleCountryIso}"`,
              ].join('\n')}
            </pre>
          </div>
        </div>
      )}
    </div>
  );
};
