import express from 'express';
import { createServer as createViteServer } from 'vite';
import fs from 'node:fs/promises';
import path from 'node:path';
import { spawn } from 'node:child_process';

const PORT = 3000;

interface AndroidSourceFileMeta {
  id: string;
  relativePath: string;
  category: 'new' | 'modified';
  titleRu: string;
  titleEn: string;
  summaryRu: string;
  summaryEn: string;
  language: 'kotlin' | 'java' | 'xml' | 'yaml' | 'groovy';
}

const TRACKED_ANDROID_FILES: AndroidSourceFileMeta[] = [
  {
    id: 'build_apk.yml',
    relativePath: '.github/workflows/build_apk.yml',
    category: 'new',
    titleRu: 'build_apk.yml — GitHub Actions: автосборка подписанного APK в облаке',
    titleEn: 'build_apk.yml — GitHub Actions: Cloud Signed APK Builder',
    summaryRu:
      'Автоматически устанавливает JDK 21 и Android SDK в GitHub Actions, генерирует ключ подписи и собирает готовые к установке файлы RegionOverride-PixelIMS-debug.apk и RegionOverride-PixelIMS-release-signed.apk без Android Studio.',
    summaryEn:
      'Automatically sets up JDK 21 and Android SDK on GitHub Actions, generates a signing keystore, and compiles ready-to-install debug and signed release APKs.',
    language: 'yaml',
  },
  {
    id: 'CommandExecutor.kt',
    relativePath: 'app/src/main/java/com/riteldevelopment/carriertestoverride/data/CommandExecutor.kt',
    category: 'new',
    titleRu: 'CommandExecutor.kt — Единый интерфейс команд: Root (su) и Shizuku',
    titleEn: 'CommandExecutor.kt — Unified Root (su) & Shizuku CommandExecutor',
    summaryRu:
      'Единый интерфейс CommandExecutor с двумя реализациями: RootSuCommandExecutor (прямая работа через su с Magisk/KernelSU/APatch, resetprop, cmd phone radio disable/enable) и ShizukuCommandExecutor (работа через Shizuku Binder).',
    summaryEn:
      'Unified CommandExecutor interface with RootSuCommandExecutor (direct su execution for Magisk/KernelSU/APatch, resetprop, cmd phone radio hold) and ShizukuCommandExecutor.',
    language: 'kotlin',
  },
  {
    id: 'PixelImsInstrumentationBridge.kt',
    relativePath: 'app/src/main/java/com/riteldevelopment/carriertestoverride/ims/PixelImsInstrumentationBridge.kt',
    category: 'new',
    titleRu: 'PixelImsInstrumentationBridge.kt — Интеграция движка carrier-ims-for-pixel',
    titleEn: 'PixelImsInstrumentationBridge.kt — Merged carrier-ims-for-pixel Engine',
    summaryRu:
      'Портированное ядро из репозитория ryfineZ/carrier-ims-for-pixel: формирует PersistableBundle для VoLTE, VoWiFi, VoNR, VT, Cross-SIM, UT, 5G NR (NSA/SA), 5GA/5G+ иконки, порогов сигнала 5G и пакетно применяет к одной или обеим SIM (Sync SIMs).',
    summaryEn:
      'Ported core from ryfineZ/carrier-ims-for-pixel: builds PersistableBundle for VoLTE, VoWiFi, VoNR, VT, Cross-SIM, UT, 5G NR (NSA/SA), 5GA/5G+ icon, and 5G thresholds across single or Dual SIMs.',
    language: 'kotlin',
  },
  {
    id: 'PixelImsScreen.kt',
    relativePath: 'app/src/main/java/com/riteldevelopment/carriertestoverride/ui/PixelImsScreen.kt',
    category: 'new',
    titleRu: 'PixelImsScreen.kt — Второй экран «Pixel IMS и 5G» с Dual SIM и Sync SIMs',
    titleEn: 'PixelImsScreen.kt — Dedicated Pixel IMS & 5G Screen with Sync SIMs',
    summaryRu:
      'Экран Jetpack Compose в стиле Material 3 Expressive: выбор SIM 1 / SIM 2, переключатель «Редактировать обе SIM одновременно» (Sync SIMs), статус IMS, тумблеры VoLTE/VoWiFi/VoNR/5G/5G+ и инструменты APN / Captive Portal.',
    summaryEn:
      'Material 3 Expressive Compose screen for carrier-ims-for-pixel with SIM 1 / SIM 2 selector, Sync SIMs toggle, IMS registration status, VoLTE/VoWiFi/VoNR/5G switches, and APN/Captive Portal tools.',
    language: 'kotlin',
  },
  {
    id: 'BootRestoreService.kt',
    relativePath: 'app/src/main/java/com/riteldevelopment/carriertestoverride/BootRestoreService.kt',
    category: 'new',
    titleRu: 'BootRestoreService.kt — Foreground Service (Android 14/15) и блокировка сети при старте',
    titleEn: 'BootRestoreService.kt — Android 14/15 Foreground Service & Boot Radio Hold',
    summaryRu:
      'При старте системы (LOCKED_BOOT_COMPLETED / BOOT_COMPLETED) и наличии Root принудительно удерживает радиомодуль оффлайн (cmd phone radio disable), применяет подмену региона и IMS-патчи по таймеру, и только затем разрешает модему регистрацию в сотовой сети.',
    summaryEn:
      'On LOCKED_BOOT_COMPLETED / BOOT_COMPLETED with Root, holds the cellular radio offline, applies Region Override and IMS patches during the configured delay timer, and then releases the modem to register.',
    language: 'kotlin',
  },
  {
    id: 'BootRestoreReceiver.kt',
    relativePath: 'app/src/main/java/com/riteldevelopment/carriertestoverride/BootRestoreReceiver.kt',
    category: 'new',
    titleRu: 'BootRestoreReceiver.kt — Перехват LOCKED_BOOT_COMPLETED и BOOT_COMPLETED',
    titleEn: 'BootRestoreReceiver.kt — Direct Boot & Startup BroadcastReceiver',
    summaryRu:
      'Принимает системные интенты загрузки до и после разблокировки экрана и запускает BootRestoreService, а также управляет периодическим расписанием AlarmManager.',
    summaryEn:
      'Receives LOCKED_BOOT_COMPLETED and BOOT_COMPLETED broadcasts and starts BootRestoreService.',
    language: 'kotlin',
  },
  {
    id: 'RootController.kt',
    relativePath: 'app/src/main/java/com/riteldevelopment/carriertestoverride/data/RootController.kt',
    category: 'new',
    titleRu: 'RootController.kt — Работа с Magisk / KernelSU / APatch через su',
    titleEn: 'RootController.kt — Direct Magisk / KernelSU / APatch Controller',
    summaryRu:
      'Определяет установленный Root-менеджер, проверяет права суперпользователя (uid=0) и связывает ICarrierOverrideService напрямую через su -c app_process.',
    summaryEn:
      'Detects Magisk, KernelSU, and APatch, verifies uid=0 via su, and bridges ICarrierOverrideService directly via app_process.',
    language: 'kotlin',
  },
  {
    id: 'FirmwareProfile.kt',
    relativePath: 'app/src/main/java/com/riteldevelopment/carriertestoverride/data/FirmwareProfile.kt',
    category: 'new',
    titleRu: 'FirmwareProfile.kt — Определение Google Pixel Stock, AOSP и Samsung One UI',
    titleEn: 'FirmwareProfile.kt — Google Pixel Stock, AOSP & One UI Detection',
    summaryRu:
      'Распознаёт стоковую прошивку Google Pixel (PIXEL_STOCK, isStockRom = true), кастомные прошивки на базе AOSP (LineageOS, crDroid, Evolution X) и Samsung One UI.',
    summaryEn:
      'Identifies Google Pixel Stock ROM (PIXEL_STOCK, isStockRom = true), custom AOSP ROMs, and Samsung One UI.',
    language: 'kotlin',
  },
  {
    id: 'OverrideScreen.kt',
    relativePath: 'app/src/main/java/com/riteldevelopment/carriertestoverride/ui/OverrideScreen.kt',
    category: 'modified',
    titleRu: 'OverrideScreen.kt — Нижняя панель навигации, ручной переключатель Root/Shizuku и Boot Radio Hold',
    titleEn: 'OverrideScreen.kt — BottomNavigationBar, Manual Root/Shizuku Selector & Boot Radio Hold',
    summaryRu:
      'Объединяет главный экран «Подмена региона» и экран «Pixel IMS и 5G» через нижнюю панель NavigationBar, добавляет ручной выбор Root (su) / Shizuku и настройку удержания радиомодуля при старте.',
    summaryEn:
      'Unifies Region Override and Pixel IMS screens via Material 3 NavigationBar, adds manual Root (su) / Shizuku segmented selector and Boot Radio Hold controls.',
    language: 'kotlin',
  },
  {
    id: 'TelephonyBridge.java',
    relativePath: 'app/src/main/java/com/riteldevelopment/carriertestoverride/TelephonyBridge.java',
    category: 'modified',
    titleRu: 'TelephonyBridge.java — Совместимость ITelephony с AOSP и Pixel Stock',
    titleEn: 'TelephonyBridge.java — AOSP & Pixel Stock ITelephony Compatibility',
    summaryRu:
      'Добавлена поддержка сигнатур setCarrierTestOverride(8..10 параметров) в AOSP/Pixel Android 13–16 и корректный сброс через null + refreshUiccProfile.',
    summaryEn:
      'Supports 8..10 parameter setCarrierTestOverride signatures on AOSP/Pixel Android 13–16 and null-clear + refreshUiccProfile.',
    language: 'java',
  },
  {
    id: 'CarrierConfigBridge.java',
    relativePath: 'app/src/main/java/com/riteldevelopment/carriertestoverride/CarrierConfigBridge.java',
    category: 'modified',
    titleRu: 'CarrierConfigBridge.java — Прямая запись PersistableBundle для Region Override и Pixel IMS',
    titleEn: 'CarrierConfigBridge.java — Direct PersistableBundle Override for Region & Pixel IMS',
    summaryRu:
      'Добавлены публичные методы overrideValues и clearOverride с поддержкой persistent/transient флагов для совместной работы Region Override и Pixel IMS.',
    summaryEn:
      'Added public overrideValues and clearOverride methods supporting persistent and transient CarrierConfig overrides.',
    language: 'java',
  },
  {
    id: 'RuntimeProbe.java',
    relativePath: 'app/src/main/java/com/riteldevelopment/carriertestoverride/RuntimeProbe.java',
    category: 'modified',
    titleRu: 'RuntimeProbe.java — CLI-точка входа для Root (su -c app_process)',
    titleEn: 'RuntimeProbe.java — Root CLI Entrypoint for Region & IMS Commands',
    summaryRu:
      'Расширен командами apply-full, restore-full, ims-apply, ims-reset, ims-status и apn-inject.',
    summaryEn:
      'Extended with apply-full, restore-full, ims-apply, ims-reset, ims-status, and apn-inject CLI commands.',
    language: 'java',
  },
  {
    id: 'AndroidManifest.xml',
    relativePath: 'app/src/main/AndroidManifest.xml',
    category: 'modified',
    titleRu: 'AndroidManifest.xml — Смердженный манифест (BootRestoreService, Root, Shizuku)',
    titleEn: 'AndroidManifest.xml — Merged Manifest with ForegroundService & Boot Receiver',
    summaryRu:
      'Объединяет разрешения FOREGROUND_SERVICE_SPECIAL_USE, RECEIVE_BOOT_COMPLETED, SCHEDULE_EXACT_ALARM, сервис BootRestoreService, ресивер BootRestoreReceiver и пакеты Magisk/KernelSU/APatch/Shizuku.',
    summaryEn:
      'Merges FOREGROUND_SERVICE_SPECIAL_USE, RECEIVE_BOOT_COMPLETED, BootRestoreService, BootRestoreReceiver, and Root/Shizuku package queries.',
    language: 'xml',
  },
  {
    id: 'app/build.gradle',
    relativePath: 'app/build.gradle',
    category: 'modified',
    titleRu: 'app/build.gradle — Конфигурация сборки и автоподписи APK',
    titleEn: 'app/build.gradle — Merged Build & Automatic APK Signing Config',
    summaryRu:
      'Настроена сборка объединенного проекта (v4.2.0-root-pixel-ims) с автоматической подписью release и debug сборок для мгновенной установки на телефон.',
    summaryEn:
      'Configured merged build (v4.2.0-root-pixel-ims) with automatic release/debug signing.',
    language: 'groovy',
  },
];

async function startServer() {
  const app = express();
  app.use(express.json());

  app.get('/api/android-files', async (_req, res) => {
    try {
      const filesWithContent = await Promise.all(
        TRACKED_ANDROID_FILES.map(async (meta) => {
          const fullPath = path.resolve(process.cwd(), meta.relativePath);
          let content = '';
          let lineCount = 0;
          try {
            content = await fs.readFile(fullPath, 'utf-8');
            lineCount = content.split('\n').length;
          } catch {
            content = '// File not found';
          }
          return {
            ...meta,
            content,
            lineCount,
          };
        })
      );
      res.json({ files: filesWithContent });
    } catch (error) {
      res.status(500).json({ error: String(error) });
    }
  });

  app.get('/api/download-project', (_req, res) => {
    res.setHeader('Content-Type', 'application/gzip');
    res.setHeader(
      'Content-Disposition',
      'attachment; filename="RegionOverride-PixelIMS-Merged-Project.tar.gz"'
    );

    const tar = spawn(
      'tar',
      [
        '-czf',
        '-',
        '.github',
        'app',
        'gradle',
        'gradlew',
        'gradlew.bat',
        'build.gradle',
        'settings.gradle',
        'gradle.properties',
      ],
      { cwd: process.cwd() }
    );

    tar.stdout.pipe(res);
    tar.stderr.on('data', (d) => {
      console.error('tar stderr:', d.toString());
    });
    tar.on('error', (err) => {
      console.error('tar error:', err);
      if (!res.headersSent) {
        res.status(500).end('Archive error');
      }
    });
  });

  app.get('/api/download-workflow', async (_req, res) => {
    try {
      const workflowPath = path.resolve(process.cwd(), '.github/workflows/build_apk.yml');
      const content = await fs.readFile(workflowPath, 'utf-8');
      res.setHeader('Content-Type', 'text/yaml; charset=utf-8');
      res.setHeader('Content-Disposition', 'attachment; filename="build_apk.yml"');
      res.send(content);
    } catch (e) {
      res.status(500).send(String(e));
    }
  });

  if (process.env.NODE_ENV !== 'production') {
    const vite = await createViteServer({
      server: { middlewareMode: true },
      appType: 'spa',
    });
    app.use(vite.middlewares);
  } else {
    const distPath = path.join(process.cwd(), 'dist');
    app.use(express.static(distPath));
    app.get('*', (_req, res) => {
      res.sendFile(path.join(distPath, 'index.html'));
    });
  }

  app.listen(PORT, '0.0.0.0', () => {
    console.log(`Server running on http://localhost:${PORT}`);
  });
}

startServer();
