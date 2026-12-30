# SPEC.md — Техническая спецификация NoCoverBar (v1.1.3)

## 1. Метаданные и стек
- **Название:** `NoCoverBar`
- **Application ID:** `io.github.rub1ssshhh.nocoverbar`
- **Версия:** `versionCode = 12`, `versionName = "1.1.3"`
- **Язык и сборка:** Kotlin + Gradle Kotlin DSL (`build.gradle.kts`, `settings.gradle.kts`)
- **SDK:** `compileSdk = 36`, `minSdk = 30`, `targetSdk = 36`, `JavaVersion.VERSION_17`
- **Gradle buildFeatures:** `buildConfig = true`
- **Зависимость Xposed:** `compileOnly("de.robv.android.xposed:api:82")` из `maven("https://api.xposed.info/")`
- **Ограничение зависимостей:** БЕЗ сторонних UI-библиотек (никаких AndroidX, AppCompat, Material, Jetpack Compose, RecyclerView, ConstraintLayout, Coroutines) — используется только нативный Android Framework (`android.app.*`, `android.widget.*`, `android.view.*`) и тема `@android:style/Theme.DeviceDefault.DayNight`.

## 2. Манифест, иконка и точка входа Xposed
- `app/src/main/AndroidManifest.xml`:
  - Разрешение `<uses-permission android:name="android.permission.QUERY_ALL_PACKAGES" />`.
  - `<application android:allowBackup="false" android:icon="@mipmap/ic_launcher" android:label="@string/app_name" android:roundIcon="@mipmap/ic_launcher_round">`:
    - `<meta-data android:name="xposedmodule" android:value="true" />`
    - `<meta-data android:name="xposeddescription" android:value="Removes bottom cover-screen bars or enforces AMOLED camera protection on foldable phones (no Immersive mode)." />`
    - `<meta-data android:name="xposedminversion" android:value="82" />`
    - `<meta-data android:name="xposedsharedprefs" android:value="true" />`
    - `<activity android:name=".SettingsActivity" android:exported="true" android:label="@string/app_name" android:theme="@android:style/Theme.DeviceDefault.DayNight">` с `<intent-filter>` для `de.robv.android.xposed.category.MODULE_SETTINGS` и `android.intent.category.LAUNCHER`.
  - Без принудительного `xposedscope` на системные процессы.
- Векторная адаптивная иконка (без растровых PNG):
  - `res/mipmap-anydpi-v26/ic_launcher.xml`, `ic_launcher_round.xml`
  - `res/drawable/ic_launcher_background.xml` (`#121418`), `res/drawable/ic_launcher_foreground.xml`
- `app/src/main/assets/xposed_init`:
  - Единственная строка: `io.github.rub1ssshhh.nocoverbar.HookEntry`

## 3. Контракт настроек (`PrefsContract.kt`)
- `const val PREFS_NAME = "nocoverbar_prefs"`
- `const val KEY_DEBUG_LOGS = "global_debug_logs"` (`DEFAULT_DEBUG_LOGS = false`)
- Приватные настройки интерфейса (`MODE_PRIVATE`, не читаются из хуков):
  - `const val UI_PREFS_NAME = "nocoverbar_ui_prefs"`
  - `const val KEY_LANGUAGE = "ui_language"` со значениями `LANG_SYSTEM = "system"`, `LANG_EN = "en"`, `LANG_RU = "ru"`, `LANG_ZH_CN = "zh-CN"`
- Режимы работы приложения:
  - `MODE_REMOVE_BAR = 0` (`DEFAULT_MODE`) — убрать нижнюю полосу на внешнем экране
  - `MODE_BLACK_BAR = 1` — ограничить экран по линии камер и залить вырез чёрным (`#000000`)
  - `MODE_PAUSED = 2` — модуль не модифицирует приложение
- Ключи для пакета `<pkg>`:
  - `modeKey(pkg)` = `"app_${pkg}_mode"` (при отсутствии читаются legacy-ключи `app_${pkg}_enabled` / `app_${pkg}_force_black_bar_mode` для миграции)
  - `dialogsKey(pkg)` = `"app_${pkg}_dialogs"` (`DEFAULT_DIALOGS = false`)
  - `preserveFullscreenKey(pkg)` = `"app_${pkg}_preserve_fullscreen"` (`DEFAULT_PRESERVE_FULLSCREEN = true`)
  - `blackBarRoundedCornersKey(pkg)` = `"app_${pkg}_black_bar_rounded_corners"` (`DEFAULT_BLACK_BAR_ROUNDED_CORNERS = true`)
  - `clearAppSettings(editor, pkg)` удаляет все текущие и legacy-ключи (`app_${pkg}_enabled`, `app_${pkg}_force_black_bar_mode`, `app_${pkg}_keep_cutout`).
- Модель конфигурации:
  - `data class AppConfig(val mode: Int, val allowDialogsInCutout: Boolean, val preserveFullscreenCutout: Boolean, val blackBarRoundedCorners: Boolean, val debugLogs: Boolean)` со свойствами `isRemoveBarMode`, `isBlackBarMode`, `isPaused`.

## 4. Интерфейс настроек (`SettingsActivity.kt` и локализация)
- **Локализация (3 языка) и ручной выбор языка:** `res/values/strings.xml` (EN), `res/values-ru/strings.xml` (RU), `res/values-zh-rCN/strings.xml` (简体中文). Выбранный язык хранится в `nocoverbar_ui_prefs` (`MODE_PRIVATE`) и применяется через `attachBaseContext` + `createConfigurationContext(config)` (`setLocale` + `setLayoutDirection`); сортировка списка использует `resources.configuration.locales[0] ?: Locale.getDefault()`.
- **Доступ к настройкам:** `getSharedPreferences(PrefsContract.PREFS_NAME, Context.MODE_WORLD_READABLE)` с обработкой `SecurityException` (баннер сверху + режим только чтения).
- **Edge-to-Edge окно:** `configureEdgeToEdgeWindow()` (`setDecorFitsSystemWindows(false)`, прозрачные системные бары, `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`), `rootLayout.setOnApplyWindowInsetsListener` с учётом `systemBars()`, `displayCutout()` и `ime()`, у `ListView` включено `clipToPadding = false`.
- **Главный экран:**
  - Верхняя панель (`NoCoverBar v1.1.3` + кнопка «Настройки»).
  - Краткая подсказка про Scope над строкой поиска.
  - Поиск (`EditText`) по названию / `packageName`, фильтр «Показать системные» (изменённые приложения отображаются всегда и закреплены сверху).
  - Список (`ListView` + `BaseAdapter` + `ViewHolder` + фоновая загрузка иконок в `LruCache`): у приложений со стандартными настройками строка статуса скрыта (`View.GONE`), бейдж показывается (`View.VISIBLE`) только у изменённых приложений (в режиме `MODE_BLACK_BAR` при отключённом скруглении добавляется метка `Прямые углы`).
- **Карточка настроек приложения (`showAppSettingsDialog`):**
  - `RadioGroup` из 3 режимов с описаниями (`Убрать полосу`, `Чёрная полоса`, `Пауза`).
  - Две отдельные секции с разделителями под выбором режима:
    - `removeBarOptionsContainer` («Настройки режима „Убрать полосу“» с 2 `Switch`: `dialogs`, `preserve_fullscreen`) — видна (`View.VISIBLE`) только при `MODE_REMOVE_BAR`, иначе `View.GONE`.
    - `blackBarOptionsContainer` («Настройки режима „Чёрная полоса“» с 1 `Switch`: `black_bar_rounded_corners`, дефолт `true`) — видна (`View.VISIBLE`) только при `MODE_BLACK_BAR`, иначе `View.GONE`.
    - При `MODE_PAUSED` обе секции скрыты (`View.GONE`).
  - Памятка про Force Stop, кнопки `Сбросить` (активна только при `isWritable && hasCustomSettings`) и `Готово`.
  - **Диалог подтверждения остановки (`showForceStopConfirmDialog`):** если при нажатии «Готово» или «Сбросить» настройки приложения реально изменились относительно исходного снимка `initialConfig`, предлагается остановить приложение («Позже» / «Да»). При подтверждении в `workerExecutor` проверяется валидность имени пакета (`^[a-zA-Z0-9._]+$`) и выполняется `su -c "am force-stop <pkg>"` с таймаутом 4 с; при успехе выводится `Toast`, при отсутствии root-прав или ошибке — `Toast` и переход на системный экран `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`.
- **Глобальный диалог «Настройки» (`showGlobalSettingsDialog`):**
  - Кликабельная строка «Язык интерфейса» с текущим значением и диалогом выбора (`Как в системе`, `English`, `Русский`, `简体中文`), сохраняющим выбор в `nocoverbar_ui_prefs` и вызывающим `recreate()`.
  - Тумблер `Отладочные логи в Xposed` (по умолчанию выключен) и краткая справка (`Display.TYPE_INTERNAL`, Force Stop, ограничения Scope).

## 5. Архитектура хуков (`HookEntry.kt`, `InsetsSanitizer.kt`, `BlackBarHelper.kt`)

Точка входа `HookEntry : IXposedHookLoadPackage`:
- **Фильтрация процессов:** игнорирует `android`, `system_server`, `BuildConfig.APPLICATION_ID`, а также вторичную загрузку WebView-пакетов внутри других процессов (`isWebViewPackage(pkgName) && processName != pkgName`).
- **Строгая изоляция дисплея (`BlackBarHelper.isInternalCoverDisplay`):** модификации выполняются только при `displayId != Display.DEFAULT_DISPLAY` и `Display.getType() == Display.TYPE_INTERNAL` (с fallback по флагам без `FLAG_PRESENTATION` / `FLAG_PRIVATE`). Основной экран, DeX, HDMI и виртуальные дисплеи не затрагиваются.
- **Обновление конфигурации:** `XSharedPreferences` перезагружается в `handleLoadPackage`, `Activity.onCreate`, `Activity.onResume`, `Dialog.show`, `Dialog.onStart` и кэшируется в `@Volatile currentConfig`.
- **Режим `MODE_PAUSED`:** модификации не применяются; если окно или `DecorView` были изменены ранее в этом процессе, состояние восстанавливается.

### Режим `MODE_REMOVE_BAR` (по умолчанию)
1. **Политика окна и анти-перетирание:**
   - В `Activity` (`onCreate`, `onStart`, `onResume`, `onWindowFocusChanged`, `onConfigurationChanged`), `Window.setAttributes` и `PhoneWindow.setNavigationBarColor` выставляет `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`, `navigationBarColor = Color.TRANSPARENT`, `isNavigationBarContrastEnforced = false`, `requestApplyInsets()`. Исходные значения сохраняются в `SavedWindowState` и восстанавливаются при переходе на `displayId == 0` или переключении режима.
   - Для диалогов и всплывающих окон (при `allowDialogsInCutout == true`): хуки `Dialog.onStart`/`onWindowFocusChanged`, `WindowManagerImpl.addView`/`updateViewLayout`, а также расширение `getWindowVisibleDisplayFrame`/`getWindowDisplayFrame` во время измерения/показа `PopupWindow` (пропускается при открытой клавиатуре `imeBottom > 0`).
2. **Обнуление нижних отступов (`InsetsSanitizer.stripBottomCoverInsets`):**
   - Перехваты `View.dispatchApplyWindowInsets` (только корневой View `view.parent !is View`) и `View.getRootWindowInsets`.
   - Обнуляет только `bottom` у `navigationBars`, `displayCutout`, `tappableElement` (видимых и `ignoringVisibility`), не затрагивая `ime`, `statusBars`, `systemGestures`, `mandatorySystemGestures`.
   - **Защита полноэкранного режима (`preserveFullscreenCutout`):** по трекеру `InsetsController.hide` / `setRequestedVisibleTypes` и `windowSystemUiVisibility` (`isActiveFullscreenWindow`) сохраняет отступ выреза в полноэкранных плеерах и играх.

### Режим `MODE_BLACK_BAR` (`BlackBarHelper.kt` + `InsetsSanitizer.stripAppliedBlackBarInsets`)
1. **Политика окна, вторичные окна и `WindowManager`:**
   - Принудительно выставляет `LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER`, снимает `FLAG_LAYOUT_NO_LIMITS` и задаёт `navigationBarColor = Color.BLACK` в `Activity`, `Dialog` (`show`, `onStart`, `onWindowFocusChanged`), `Window.setAttributes`, `Window.setFlags`, `PhoneWindow.setNavigationBarColor`, `WindowManagerImpl`, `WindowManagerGlobal` и `ViewRootImpl.setView`.
   - Поддерживает не только базовые окна `Activity` (`TYPE_BASE_APPLICATION`), но и вторичные полноэкранные окна (`Dialog` / `TYPE_APPLICATION`, `TYPE_APPLICATION_PANEL`, `TYPE_APPLICATION_ATTACHED_DIALOG` и raw-оверлеи через `WindowManager.addView` вплоть до `LAST_APPLICATION_WINDOW`, включая `ty=99` вроде `Telegram PhotoViewer`): `applyDialogPolicy` и `WindowManagerImpl` (`afterHookedMethod`) подключают к их корневому `View` единый `BlackBarHelper.attachRootView(...)`, а `isBlackBarDecorView` / `isBlackBarOverlayWindowType` пропускают их в обработку `dispatchApplyWindowInsets`.
2. **Динамический padding, разделение `pad`/`scrim`, фильтр окон, `SurfaceView` и скругление углов (`BlackBarHelper`):**
   - Дожидается реальных размеров окна (`effectiveW > 0 && effectiveH > 0`), при этом для устранения гонки первого кадра перехватывает `ViewRootImpl.performMeasure(int, int)` (`BlackBarHelper.onBeforePerformMeasure`) и применяет `padding` и `BlackBarOverlayDrawable` **синхронно до первой раскладки и создания `SurfaceView` / Vulkan swapchain** (например, в PPSSPP), после чего также отслеживает изменения через `dispatchApplyWindowInsets` и `OnLayoutChangeListener`; измеряет физический `DisplayCutout` (`rawCutout`) и его непокрытую часть (`uncoveredCutout`) за вычетом уже сделанной WMS обрезки (`measureCutoutGeometry`).
   - Фильтрует мелкие плавающие окна, тулбары и компактные диалоги (`isFullCoverWindow`, порог `>= 85%` безопасной области экрана, например мини-окно `108x324` в WPS Office), не применяя к ним `padding` и `BlackBarOverlayDrawable` (при уменьшении ранее обработанного окна состояние очищается).
   - Разделяет расчёт `padding` для контента (`pad = uncovered - already` с учётом `computeAlreadyInsetInDecor`, чтобы не удваивать полосу, если `android.R.id.content` уже сжат внутри `DecorView`, как в WPS Office) и высоту чёрного скрама в оверлее (`scrim = uncovered`), благодаря чему `BlackBarOverlayDrawable` (`rootView.overlay`) всегда заливает всю непокрытую зону выреза (`#000000`) и строит углы строго по реальной внутренней границе контента (без добавления/удаления дочерних `View` в `DecorView` во время `onLayout`, что исключает `NullPointerException` в `FrameLayout.layoutChildren`).
   - **Композиция поверх `SurfaceView` (`gatherTransparentRegion`):** перехват `ViewGroup.gatherTransparentRegion(Region)` и `com.android.internal.policy.DecorView.gatherTransparentRegion(Region)` (`installTransparentRegionHooks` → `BlackBarHelper.excludeOverlayFromTransparentRegion` + отложенный `requestTransparentRegion`) вычитает области скрама и ограничивающие квадраты скруглённых углов из `transparentRegion` корневого окна, чтобы `SurfaceFlinger` не отбрасывал вогнутые углы поверх `SurfaceView` в играх (PPSSPP, Unity, Smash Hit и др.).
   - При включённой опции `blackBarRoundedCorners` рисует в `BlackBarOverlayDrawable` вогнутые чёрные (`#000000`) углы вдоль внутренней границы выреза (работает поверх `SurfaceView`/Unity, в WMS-обрезанных и вторичных окнах `Dialog`/`ty=99`). Радиус вычисляется универсально без хардкода пикселей по противоположному углу стекла через Android 12+ `RoundedCorner` API (`WindowInsets.getRoundedCorner` с учётом `CompatSandbox` → `Display.getRoundedCorner` с масштабированием → универсальный `18dp` fallback на API 30 / при нулевом радиусе от прошивки).
   - Очищает уже скомпенсированные стороны у `displayCutout`/`navigationBars`/`tappableElement` и корректирует `ime.bottom` в `InsetsSanitizer.stripAppliedBlackBarInsets`, чтобы дочерние контейнеры не рисовали вторую полосу и не оставляли зазор над клавиатурой.
   - При разворачивании смартфона на `displayId == 0` мгновенно восстанавливает padding, удаляет `BlackBarOverlayDrawable` из `rootView.overlay` (с обновлением `transparentRegion`) и возвращает исходные атрибуты окна (включая диалоги).
