# Antigravity for Android v2.6.1

## Fixes & Enhancements (v2.6.1)

* **Powertools Settings Save Fix (`EACCES: link` on Android SELinux):** Updated `plugins/agy-powertools/lib/lifecycle.mjs` to add `EACCES` to `LINK_UNSUPPORTED_CODES` and bypass hard-link lock creation on Android (`AGY_ANDROID=1`), falling back directly to exclusive atomic `openSync(target, 'wx', 0o600)`. Fixes saving language (e.g., switching to Chinese) and all Powertools settings on Android 13.
* **Root (`uid=0`) + Shizuku (`uid=2000`) Highest-Privilege Support:**
  * Added `RootBridge.java` (Magisk, KernelSU, APatch, system `su` detection and clean-env execution) and `PrivilegeManager.java` (automatic launch-time bootstrap for `POST_NOTIFICATIONS`, `MANAGE_EXTERNAL_STORAGE`, Doze whitelist, and Android 12–13+ Phantom Process Killer relaxation when Root is granted, falling back to Shizuku `rish`).
  * Updated `ExecHandler.java` (`root`, `su`, `rish`, `elevated`, `privilege: "root"|"shizuku"|"auto"`), `GatewayDispatcher.java` (`privilege_status`), `DeviceHandler.java`, `EngineConfigJson.java`, and `MainActivity.java`.
  * Added `runtime/bin/su`, `runtime/bin/sudo`, and `runtime/bin/agy-elevated` shims in `ShellBridgeInstaller.java` (`BRIDGE_FORMAT = 3`) and documented them in `AGENTS.md`.

---

# Antigravity for Android v2.6.0

## Highlights (v2.6.0)

### 1. Antigravity Core `2.42.0` (`go1.28-20261211-RC00`) & Loopback HTTP Hub Mode
* Upgraded `modules/core/pristine/language_server.tar.gz` to upstream Antigravity Linux ARM64 `2.42.0` (`263,934,952` bytes, build `6194469217894400`).
* Removed stale `--web_bundle_path` so the core serves its matching `2.42.0` UI and ConnectRPC schema directly.
* Adopted authenticated UI bootstrap (`POST /auth/mint` with `x-codeium-csrf-token` and `AGY_REQUIRE_AUTHENTICATED_UI_BOOTSTRAP=1`).
* Switched loopback core transport to HTTP (`--http_server_port <port>` on `http://127.0.0.1:<port>`), matching upstream Hub 2.40–2.42 behavior and eliminating failures caused by `2.42.0`'s ephemeral per-launch self-signed TLS certificate (`generateEphemeralSelfSignedCert`).
* Added foreground stream recovery (`web/android-shims/resume_stream_recovery.js`) triggered on `agy:host-resume` and `visibilitychange`.
* Updated OS/hardware compatibility patches (`fchmodat.py`, `resolv_redirect.py`, `sigill_handler.py`, `crash_suppressor.py`) and added `.github/workflows/sync-core.yml`.

### 2. Built-in `agy-powertools` Plugin (`v2.20.10`) with Android WebView Bridge
* Bundled `plugins/agy-powertools/` (excluding desktop installer artifacts and `node_modules`) and staged it into `assets/plugins/agy-powertools`.
* Added `PowertoolsInstaller.java` to unpack the plugin non-destructively into `$HOME/.gemini/config/plugins/agy-powertools`, enable it in `config.json`, and seed Android-safe default settings without overwriting existing user data.
* Added `plugins/agy-powertools/lib/android-webview-bridge.mjs` + `PowertoolsBridgeProxy.java` + `AndroidBridge.powertoolsRpc()` + `web/android-shims/powertools_loader.js` + Closure IIFE scope bridge injection in `LocalAssetServer.java` so Powertools runs natively inside Android WebView without Electron CDP.
* Added `LoopbackSidecarProxy.java` to forward `X-Sidecar-Token` for loopback HTTP sidecar iframes (Powertools aux pane, Swarm board) despite WebView cross-site cookie restrictions.
* Added `env/seed-packages.txt` with `nodejs` so the Powertools sidecar runtime is seeded automatically via `pkg`.

### 3. Android 13 (API 33 / Tiramisu) Adaptation
* Keeps `targetSdkVersion="28"` for SELinux W^X binary execution while compiling cleanly against API 33 `tools/android.jar`.
* Added `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`, `READ_MEDIA_AUDIO` permissions in `AndroidManifest.xml`.
* Added one-time runtime `POST_NOTIFICATIONS` request, `OnBackInvokedCallback` registration/cleanup, `FLAG_GRANT_READ_URI_PERMISSION` on file choosers, and `agy:host-resume` dispatch in `MainActivity.java`.
* Switched `FileDownloader.java` to `MediaStore.Downloads` on Android 10–13+ when `MANAGE_EXTERNAL_STORAGE` is not granted (with English user messages).
* Updated `ActivityPainter.java` to use `WindowInsetsController` on API 30+, `ForegroundNotification.java` to attach an immutable `PendingIntent`, `NotificationHandler.java` to check `areNotificationsEnabled()` and catch `SecurityException`, `WebSettingsFactory.java` to call `setAlgorithmicDarkeningAllowed(false)` on API 33+, `ClipboardHandler.java` to support `ClipDescription.EXTRA_IS_SENSITIVE` on API 33+, `CoreInstaller.java` to use `PackageInfoFlags.of(0)` on API 33+, and `DocumentsContractHelper.java` to handle `raw:`, `msf:`, `msd:`, and numeric Downloads tree URIs (Issue #41).
* **Known note (Issue #41):** If `run_command` fails with `fork/exec .../libloader.so: invalid argument`, disable **Enable Terminal Sandbox** in Antigravity settings.

---

# Antigravity for Android v2.4.1

## Спецификация пакетов релиза

| Файл пакета | Идентификатор приложения | Порт рантайма | Описание |
| :--- | :--- | :--- | :--- |
| **`antigravity.apk`** | `com.agy` | 45157 | Стандартная редакция с оригинальными проверками Google (чистая версия без модификаций кода аутентификации). |
| **`antigravity-region-bypass.apk`** | `com.agy` | 45157 | Редакция с обходом проверки учетных записей (позволяет авторизоваться под аккаунтами, блокируемыми со стороны Google; требует наличия сетевого туннеля/VPN). |
| **`SHA256SUMS.txt`** | — | — | Криптографические контрольные суммы бинарных файлов. |

---

## Изменения и исправления (v2.4.1)

### 1. Поддержка встроенного веб-терминала и спавнера PTY (PR #19)
* **Низкоуровневый бинарный патч PTY-шеллы:** Устранено аварийное завершение терминала из-за отсутствия `/bin/bash` на Android. Реализован модульный бинарный патч с сохранением длины строки (`/bin/bash` ➔ `/bin///sh`, ровно 9 байт), безопасно перенаправляющий запросы спавнера ядра в системный шелл Android без сдвига смещений ELF-секций.
* **Приоритетная иерархия `$SHELL` в супервизоре процесса (`CoreEnvironment`):** Вместо жестко заданного `runtime/bin/bash` выстроена отказоустойчивая цепочка разрешения шелла:
  1. `$PREFIX/bin/bash` (полноценный bash окружения пользователя со всей поддержкой `.bashrc`, автодополнения и истории);
  2. `runtime/bin/bash` (встроенный bridge-рантайм);
  3. `/system/bin/sh` (гарантированный системный шелл Android).
* **Эмуляция терминала и база `terminfo`:** В окружение процесса добавлен экспорт `TERM=xterm-256color` и автоматическое подключение каталога `TERMINFO` из `$PREFIX/share/terminfo`, что предотвращает артефакты и искажения цветов и управляющих последовательностей ANSI в интерактивных консольных программах (`nano`, `htop`, mc).

### 2. Повышение стабильности локальной сборки пакетов (AAPT)
* В этапы сборки ресурсов `modules/builder/02_r_java.sh` и `modules/builder/06_package.sh` добавлен экспорт `export ANDROID_DATA="${ANDROID_DATA:-/data}"`. Это устраняет сбои компилятора `aapt` с кодом `SIGABRT (134)` при сборке APK непосредственно внутри ARM64 Android userspace.

---

## Ранее реализованные ключевые возможности (v2.4.0)

### 1. Безопасность и изоляция данных (Issue #6)
* Из релизных сборок полностью удален атрибут `android:debuggable="true"`.
* Устранена уязвимость, позволявшая локальному пользователю или стороннему приложению через `run-as com.agy` считывать OAuth-токены сессий и внутренние файлы конфигурации.
* Флаг отладки изолирован исключительно в dev-сборке (`com.agy.dev`).

### 2. Системный диалог выбора файлов (Issue #8)
* Устаревший ограниченный интерфейс Storage Access Framework (SAF) заменен на нативный системный Intent-селектор Android.
* Обеспечен прямой доступ к файлам, изображениям, видео и архивам из Галереи, Google Фото и любых сторонних файловых менеджеров.
* Реализовано автоматическое сохранение постоянных разрешений на чтение (`Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION`).

### 3. Совместимость с процессорами архитектуры ARMv8.0-A
* Добавлена библиотека динамической эмуляции атомарных инструкций `liblse_compat.so` и низкоуровневый перехватчик `sigill_handler`.
* Устранены аварийные завершения с кодом `SIGILL: illegal instruction` на устройствах с чипсетами Qualcomm Snapdragon 680/685 (Cortex-A53 / Redmi Note 12).

### 4. Оптимизация авторизации OAuth
* Полностью устранен дисковый опрос (polling с интервалом 80 мс) и создание промежуточных файлов при входе в учетную запись.
* Захват URL авторизации переведен на прямой перехват стандартного потока вывода ядра (stdout) с мгновенной отправкой Intent в системный браузер.

### 5. Аппаратный интерфейс фонарика
* Добавлена консольная утилита управления вспышкой камеры: `torch on` / `torch off`.

### 6. Фоновый планировщик задач (`agy-daemon`)
* Реализован системный микро-демон (<10 МБ RAM, 0% CPU в режиме ожидания) для выполнения отложенных и периодических задач по расписанию (cron, интервалы).
* Добавлена поддержка отслеживания изменений файлов и отправка нативных уведомлений в панель Android через `agy-notify`.

### 7. Диагностика запуска ядра
* В интерфейс ошибки инициализации сервера добавлены действия «Copy Logs» и «Save Logs» для быстрого экспорта журнала сбоя в буфер обмена или файл.

### 8. Модульная структура конвейера сборки
* Исходный код разнесен по изолированным модулям: `modules/patches`, `modules/runner`, `modules/builder`.
* Внедрена аргументная передача параметров компиляторам `@java_sources.txt` и `@class_files.txt`, исключающая ошибку переполнения буфера командной строки ядра Linux (`ARG_MAX` / `E2BIG`).

---

## Обновление и совместимость

Все сборки подписаны постоянным ключом проекта. Обновление устанавливается поверх предыдущих версий 2.x без удаления приложения. Пользовательские проекты в каталоге `Documents`, рабочее окружение и сессии полностью сохраняются.
