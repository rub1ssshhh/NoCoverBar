# NoCoverBar

[Русская версия ниже / Russian version below](#русская-версия)

A lightweight, universal **LSPosed / Xposed module** (Legacy Xposed API 82, Android 11+ / `minSdk 30`) for flip-style foldable phones with a cover screen and bottom camera cutout. Built purely with the native Android Framework UI (zero third-party UI libraries).

Tested on **Samsung Galaxy Z Flip 5 (One UI 8 / Android 16)**, and designed to work universally across built-in cover screens (such as Galaxy Z Flip series, Motorola Razr, Xiaomi MIX Flip, etc.) by dynamically reading `DisplayCutout` geometry and strictly filtering to `Display.TYPE_INTERNAL` secondary displays (`displayId != 0`). The main inner display, Samsung DeX, HDMI, and virtual displays are never modified.

---

## Features & Per-App Modes

Configure each scoped app individually inside the **NoCoverBar** app (`v1.2.0`):

1. **Remove bar (default)**
   - Expands apps across the full cover screen around the camera cutout **without enabling Immersive mode**.
   - Full 4-orientation support (`0°` / `90°` / `180°` / `270°`): strips `displayCutout` on any active cutout edge alongside the bottom bar.
   - Single-swipe Back / Home navigation gestures and the soft keyboard (IME) keep working normally.
   - Optional toggles:
     - **Expand popups and menus** — removes the bottom gap under dropdown menus, popups, and dialogs.
     - **Keep buttons clear in videos, games, and PDFs** — preserves camera clearance when an app enters fullscreen mode (e.g., `mpv`, `VLC`, games, PDF view in `WPS Office`) across all orientations so playback controls do not slide under the lenses.
2. **Black bar (AMOLED camera protection)**
   - Designed for games and apps whose UI slides underneath the physical camera lenses.
   - Dynamically constrains the content area along the `DisplayCutout` boundary and fills only the cutout strip with pure `#000000` (AMOLED black) without breaking the app's background, restoring instantly when unfolding to the main screen.
   - Optional concave rounded corners using the system `RoundedCorner` API — enabled **by default on Galaxy Z Flip 5 / 6 / 7 FE** and **disabled by default on other devices** (toggleable manually).
   - Proper compositing over `SurfaceView`/Vulkan games from the first frame and support for full-cover secondary windows (`Dialog`, overlays).
3. **System default**
   - Leaves bar and cutout behavior untouched so you can use **Auto-rotate (360°)** and/or **Smallest width (dp)** alone.
4. **Per-orientation modes**
   - Optionally assign **Remove bar**, **Black bar**, or **System default** independently for `0°`, `90°`, `180°`, and `270°` with live switching on rotation.

### Per-App Display & Orientation Options
- **Auto-rotate (360°):** unlocks all 4 orientations on the cover screen strictly in App Scope (no `system_server` hooks or reboots), automatically restoring the app's original orientation when unfolded to the main display.
- **Smallest width (`dp`, `200–960`):** overrides display density per app for both native and `CompatSandbox` apps, invariant across all 4 rotations and bar modes, with clean reset when unfolding to the main display.

### Built-in Settings UI
- Redesigned compact, fixed-width per-app settings card with a master **Active for this app** switch (pauses the app while preserving all settings) and `(i)` info buttons for bar modes.
- Native Android Framework UI with **English**, **Russian**, and **Simplified Chinese (`zh-CN`)** localizations and an in-app language switcher.
- Quick **Force Stop** prompt after changing an app's settings (runs via root if available, or opens the system App Info page as a fallback).

---

## Screenshots

<!--
Add before/after screenshots or GIFs here once ready, for example:

| Before | Remove bar | Black bar (AMOLED) |
| :---: | :---: | :---: |
| ![Before](docs/screenshots/before.png) | ![Remove bar](docs/screenshots/remove_bar.png) | ![Black bar](docs/screenshots/black_bar.png) |
-->

---

## Installation & Setup

1. Install the **NoCoverBar** APK.
2. Enable **NoCoverBar** in **LSPosed / Vector** and select **only the target apps you want to modify** in Scope.
3. *(Optional)* Open **NoCoverBar** to choose a mode or per-app options, then **Force Stop** and reopen the target app so changes take effect.

## Important Warnings

- **Do NOT add banking apps or anti-tamper / integrity-sensitive apps to Scope** — Xposed injection may cause them to crash or refuse to launch.
- **Apps with fixed bottom buttons** (such as social networks, maps, or unadapted messengers): **Remove bar** mode will push bottom navigation bars underneath the physical camera lenses. Keep those apps out of Scope, or switch them to **Black bar** mode.

---

## Building from Source

```bash
./gradlew assembleDebug
```

> Release signing reads an optional local `keystore.properties` file in the repository root and is not required for building debug APKs.

---

## License

Released under the [MIT License](LICENSE).

---

## Русская версия

**NoCoverBar** — легковесный универсальный **LSPosed/Xposed-модуль** (Legacy API 82, `minSdk 30`, нативный Android UI без сторонних UI-библиотек) для внешнего экрана раскладушек формата Flip.

Протестирован на **Samsung Galaxy Z Flip 5 (One UI 8 / Android 16)** и совместим с любыми встроенными внешними экранами благодаря динамическому расчёту `DisplayCutout` и строгому фильтру `Display.TYPE_INTERNAL` (`displayId != 0`). Основной экран, DeX, HDMI и виртуальные дисплеи не затрагиваются.

### Режимы и возможности (`v1.2.0`)
1. **Убрать полосу (по умолчанию)** — растягивает приложение на весь внешний экран под зону камер **без Immersive-режима** (жесты «Назад» и «Домой» срабатывают с первого свайпа, клавиатура IME не ломается). Полная поддержка всех 4 ориентаций (`0°` / `90°` / `180°` / `270°`): вырез `displayCutout` убирается на любой активной стороне вместе с нижней полосой. Дополнительно можно включить растягивание всплывающих меню/диалогов и защиту кнопок в полноэкранном режиме (видеоплееры `mpv` / `VLC`, игры, PDF в `WPS Office`).
2. **Чёрная полоса (защита от камер / AMOLED)** — для игр и приложений, чей интерфейс уезжает под объективы: динамически ограничивает область контента по `DisplayCutout` и заливает вырез чистым `#000000` без поломки фона приложения, с мгновенным сбросом при раскрытии телефона. Скруглённые углы по системному `RoundedCorner` API **включены по умолчанию на Galaxy Z Flip 5 / 6 / 7 FE** и выключены на остальных устройствах (можно переключать вручную). Поддерживается корректный композитинг поверх `SurfaceView`/Vulkan-игр с первого кадра и полноэкранные вторичные окна (`Dialog`, оверлеи).
3. **Системный** — отключает изменение полосы и выреза, оставляя только автоповорот и/или масштаб `dp`.
4. **Настройка по ориентациям** — опциональный выбор режима (**Убрать полосу**, **Чёрная полоса**, **Системный**) отдельно для `0°`, `90°`, `180°` и `270°` с переключением на лету при повороте.

### Автоповорот и масштаб
- **Автоповорот (360°):** персональная разблокировка всех 4 ориентаций на внешнем экране на уровне App Scope (без системных хуков и перезагрузок), с автоматическим возвратом исходной ориентации при раскрытии на внутренний экран.
- **Минимальная ширина (`dp`, `200–960`):** персональный масштаб плотности для нативных приложений и `CompatSandbox` (стабилен во всех 4 поворотах и режимах полосы) с чистым сбросом при раскрытии на основной экран.

### Интерфейс и возможности
- Обновлённая компактная карточка настроек приложения с общим переключателем паузы (сохраняет настройки) и подсказками `(i)` для режимов полосы.
- Локализация **EN / RU / ZH-CN** с переключением языка прямо в настройках.
- Быстрый диалог **Force Stop** после изменения параметров приложения (через root или с переходом в системные настройки приложения).

### Установка и настройка
1. Установите APK **NoCoverBar**.
2. Активируйте модуль в **LSPosed / Vector** и отметьте в Scope **только нужные приложения**.
3. При необходимости выберите режим в приложении **NoCoverBar** и выполните **Force Stop** целевого приложения.

### Важные предупреждения
- **Не добавляйте в Scope банковские приложения и софт с антитампером** — при внедрении Xposed они могут падать или блокировать запуск.
- Для приложений с фиксированными нижними кнопками (соцсети, карты, мессенджеры без адаптации) режим **«Убрать полосу»** опустит кнопки под физические камеры — не добавляйте их в Scope или используйте режим **«Чёрная полоса»**.

### Сборка из исходников
```bash
./gradlew assembleDebug
```
