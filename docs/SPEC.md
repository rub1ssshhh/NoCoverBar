# SPEC.md — Техническая спецификация NoCoverBar (v1.2.0)

## 1. Метаданные и стек
- **Название:** `NoCoverBar`
- **Application ID:** `io.github.rub1ssshhh.nocoverbar`
- **Версия:** `versionCode = 19`, `versionName = "1.2.0"`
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
  - `enabledKey(pkg)` = `"app_${pkg}_enabled"` (`DEFAULT_ENABLED = true`) — главный тумблер активности модуля для приложения; при отсутствии читается legacy `mode != MODE_PAUSED`
  - `modeKey(pkg)` = `"app_${pkg}_mode"` (`MODE_REMOVE_BAR = 0`, `MODE_BLACK_BAR = 1` или `MODE_PAUSED = 2` — «Системный» при явном `enabledKey(pkg) == true`; при отсутствии `enabledKey` legacy `mode == MODE_PAUSED` интерпретируется как пауза с `DEFAULT_MODE`)
  - `dialogsKey(pkg)` = `"app_${pkg}_dialogs"` (`DEFAULT_DIALOGS = false`)
  - `preserveFullscreenKey(pkg)` = `"app_${pkg}_preserve_fullscreen"` (`DEFAULT_PRESERVE_FULLSCREEN = true`)
  - `blackBarRoundedCornersKey(pkg)` = `"app_${pkg}_black_bar_rounded_corners"` (`DEFAULT_BLACK_BAR_ROUNDED_CORNERS = isDefaultRoundedCornerDevice()`, автодефолт `true` для Samsung Galaxy Z Flip 5 / 6 / 7 FE: `SM-F731*`, `SM-F741*`, `SM-F761*`; для остальных устройств — `false`)
  - `autoRotateKey(pkg)` = `"app_${pkg}_auto_rotate"` (`DEFAULT_AUTO_ROTATE = false`; при отсутствии мигрируется из legacy `app_${pkg}_orientation == 1`)
  - `perOrientationModesKey(pkg)` = `"app_${pkg}_per_rotation_modes"` (`DEFAULT_PER_ORIENTATION_MODES = false`; имя XML-ключа сохранено для совместимости с v1.2.1)
  - `orientationModeKey(pkg, rotation)` = `"app_${pkg}_mode_rot_$rotation"` (`0..3`, допустимые значения `MODE_REMOVE_BAR..MODE_PAUSED`, по умолчанию наследуют основной `mode`)
  - `smallestWidthDpKey(pkg)` = `"app_${pkg}_smallest_width_dp"` (`DEFAULT_SMALLEST_WIDTH_DP = 0` — системное значение, допустимый пользовательский диапазон `200..960` dp)
  - `clearAppSettings(editor, pkg)` удаляет все текущие ключи (включая `enabled`, `mode`, `auto_rotate`, `smallest_width_dp`, `per_rotation_modes`, `mode_rot_0..3`) и legacy-ключи (`app_${pkg}_orientation`, `app_${pkg}_force_black_bar_mode`, `app_${pkg}_keep_cutout`).
- Модель конфигурации:
  - `data class AppConfig(val enabled: Boolean, val mode: Int, val allowDialogsInCutout: Boolean, val preserveFullscreenCutout: Boolean, val blackBarRoundedCorners: Boolean, val autoRotate: Boolean, val perOrientationModes: Boolean, val modeRot0: Int, val modeRot90: Int, val modeRot180: Int, val modeRot270: Int, val smallestWidthDp: Int, val debugLogs: Boolean)` со свойствами `hasCustomSmallestWidth`, `isPaused`, `isRemoveBarMode`, `isBlackBarMode` и методами `effectiveModeForRotation(rotation)`, `usesRemoveBarInAnyOrientation()`, `usesBlackBarInAnyOrientation()`.

## 4. Интерфейс настроек (`SettingsActivity.kt` и локализация)
- **Локализация (3 языка) и ручной выбор языка:** `res/values/strings.xml` (EN), `res/values-ru/strings.xml` (RU), `res/values-zh-rCN/strings.xml` (简体中文). Выбранный язык хранится в `nocoverbar_ui_prefs` (`MODE_PRIVATE`) и применяется через `attachBaseContext` + `createConfigurationContext(config)` (`setLocale` + `setLayoutDirection`); сортировка списка использует `resources.configuration.locales[0] ?: Locale.getDefault()`.
- **Доступ к настройкам:** `getSharedPreferences(PrefsContract.PREFS_NAME, Context.MODE_WORLD_READABLE)` с обработкой `SecurityException` (баннер сверху + режим только чтения).
- **Edge-to-Edge окно:** `configureEdgeToEdgeWindow()` (`setDecorFitsSystemWindows(false)`, прозрачные системные бары, `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`), `rootLayout.setOnApplyWindowInsetsListener` с учётом `systemBars()`, `displayCutout()` и `ime()`, у `ListView` включено `clipToPadding = false`.
- **Главный экран:**
  - Верхняя панель (`NoCoverBar v1.2.0` + кнопка «Настройки»).
  - Краткая подсказка про Scope над строкой поиска.
  - Поиск (`EditText`) по названию / `packageName`, фильтр «Показать системные» (изменённые приложения отображаются всегда и закреплены сверху).
  - Список (`ListView` + `BaseAdapter` + `ViewHolder` + фоновая загрузка иконок в `LruCache`): у приложений со стандартными настройками строка статуса скрыта (`View.GONE`), бейдж показывается (`View.VISIBLE`) только у изменённых приложений (`Пауза` при `!enabled`, `По ориентациям` при `perOrientationModes`, `Системный` при `mode == MODE_PAUSED`, `Чёрная полоса` с опциональной меткой угла при отличии от дефолта устройства или `Убрать полосу`; при `autoRotate == true` добавляется ` • 360°`; при `enabled && hasCustomSmallestWidth` добавляется ` • <dp>dp`).
- **Единая плоская карточка настроек приложения (`showAppSettingsDialog`):**
  - Фиксированная компактная ширина окна после `dialog.show()`: `minOf(dp(320), (availWidth * 0.82f).toInt())`, статичная двухстрочная шапка (`setCustomTitle`: название `16sp` bold + пакет `11.5sp` вне скролла), постоянная полоса прокрутки `ScrollView` (`isScrollbarFadingEnabled = false`, `SCROLLBARS_INSIDE_OVERLAY`), единые шрифты `14sp` (основные подписи / `RadioButton` / `Switch` / `Spinner`) и `12sp` (описания и подсказки), кастомный компактный `ArrayAdapter<String>` для `Spinner`.
  - **Блок 1 — главный тумблер:** `Switch` «Активно для приложения» (`enabledKey(pkg)`). При выключении скрывает `activeBodyContainer` и показывает подсказку, что настройки сохранены.
  - **Блок 2 — режим работы:** вертикальный `LinearLayout` из 4 пунктов (`Убрать полосу`, `Чёрная полоса`, `Системный`, `Настройка по ориентациям`) с кнопками `(i)` (`res/drawable/ic_info_outline.xml`) у первых двух режимов, открывающими компактный `AlertDialog` с описанием (`showModeInfoDialog`). При выборе «Системный» (`mode = MODE_PAUSED`, с явной записью `enabledKey(pkg)`) секции `perOrientationContainer`, `blackBarOptionsContainer` и `removeBarOptionsContainer` скрываются — можно включить только автоповорот и/или масштаб `dp`. При выборе 4-го пункта прямо под ним раскрывается `perOrientationContainer` с 4 компактными строками (`0°`, `90°`, `180°`, `270°`) и `Spinner` (`Убрать полосу`, `Чёрная полоса`, `Системный`); при первом переключении отсутствующие ключи предзаполняются текущим `mode`.
  - **Блок 3 — контекстные настройки:** `blackBarOptionsContainer` (`black_bar_rounded_corners`, видна при `usesBlackBarInAnyOrientation()`) и `removeBarOptionsContainer` (`dialogs`, `preserve_fullscreen`, видна при `usesRemoveBarInAnyOrientation()`).
  - **Блок 4 — автоповорот:** `Switch` «Автоповорот (360°)» (`autoRotateKey(pkg)`).
  - **Блок 5 — минимальная ширина (dp):** числовое поле `EditText` (`200–960 dp`, пусто = авто) с кнопкой сброса `✕` и строкой-подсказкой / ошибкой диапазона (`smallestWidthDpKey(pkg)`). На корневом `LinearLayout` диалога выставлен `isFocusable`/`isFocusableInTouchMode`, после `dialog.show()` снимаются флаги `FLAG_NOT_FOCUSABLE | FLAG_ALT_FOCUSABLE_IM` и задаётся `SOFT_INPUT_ADJUST_RESIZE`.
  - Памятка про Force Stop, кнопки `Сбросить` (активна только при `isWritable && hasCustomSettings`) и `Готово`.
  - **Диалог подтверждения остановки (`showForceStopConfirmDialog`):** если при нажатии «Готово» или «Сбросить» настройки приложения реально изменились относительно исходного снимка `initialConfig`, предлагается остановить приложение («Позже» / «Да»). При подтверждении в `workerExecutor` проверяется валидность имени пакета (`^[a-zA-Z0-9._]+$`) и выполняется `su -c "am force-stop <pkg>"` с таймаутом 4 с; при успехе выводится `Toast`, при отсутствии root-прав или ошибке — `Toast` и переход на системный экран `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`.
- **Глобальный диалог «Настройки» (`showGlobalSettingsDialog`):**
  - Кликабельная строка «Язык интерфейса» с текущим значением и диалогом выбора (`Как в системе`, `English`, `Русский`, `简体中文`), сохраняющим выбор в `nocoverbar_ui_prefs` и вызывающим `recreate()`.
  - Тумблер `Отладочные логи в Xposed` (по умолчанию выключен) и краткая справка (`Display.TYPE_INTERNAL`, Force Stop, ограничения Scope).

## 5. Архитектура хуков (`HookEntry.kt`, `ScaleHelper.kt`, `OrientationHelper.kt`, `InsetsSanitizer.kt`, `BlackBarHelper.kt`)

Точка входа `HookEntry : IXposedHookLoadPackage`:
- **Фильтрация процессов:** игнорирует `android`, `system_server`, `BuildConfig.APPLICATION_ID`, а также вторичную загрузку WebView-пакетов внутри других процессов (`isWebViewPackage(pkgName) && processName != pkgName`).
- **Строгая изоляция дисплея (`BlackBarHelper.isInternalCoverDisplay`):** модификации выполняются только при `displayId != Display.DEFAULT_DISPLAY` и `Display.getType() == Display.TYPE_INTERNAL` (с fallback по флагам без `FLAG_PRESENTATION` / `FLAG_PRIVATE`). Основной экран, DeX, HDMI и виртуальные дисплеи не затрагиваются.
- **Обновление конфигурации:** `XSharedPreferences` перезагружается в `handleLoadPackage`, `Activity.onCreate`, `Activity.onResume`, `Dialog.show`, `Dialog.onStart` и кэшируется в `@Volatile currentConfig`.
- **Масштабирование `smallestWidthDp` (`ScaleHelper.kt`, App Scope):**
  - Отслеживает связь `ResourcesImpl -> displayId` через перехват `ResourcesManager.createResourcesImpl` / `findOrCreateResourcesImplForKeyLocked` (`ResourcesKey.mDisplayId`), а также синхронизирует контекст уже на раннем этапе `Activity.attach` (через `hookAllMethods`, с fallback `activity.baseContext?.display`), в `Activity.onCreate`, `Activity.onConfigurationChanged`, `applyWindowPolicy` и `applyDialogPolicy`.
  - Масштабирует только внутренние внешние дисплеи (`displayId != 0 && TYPE_INTERNAL`); при переходе на основной экран (`displayId == 0`) или отключении/паузе восстанавливает сохранённый `BaselineSpec` (`origDpi`, `origSwDp`, `origWidthDp`, `origHeightDp`).
  - Динамически вычисляет целевой `densityDpi` строго от полных `windowConfiguration.getBounds()` (fallback — `getMaxBounds()`, `getAppBounds()` или `baseline`), благодаря чему DPI не плавает при поворотах на 90°/180°/270° и при переходе между «Чёрной полосой» и «Убрать полосу», а `appBounds` валидируется относительно той же `Configuration` (`70%..100%` от `fullBounds`), чтобы исключить смешанные промежуточные пары Samsung `CompatSandbox`/физических границ при расчёте `screenWidthDp`/`screenHeightDp`.
  - Зеркалирует активный `densityDpi` внешнего экрана на `Application.getResources()` (с сохранением отдельного `appBaselines`) и немедленно откатывает ресурсы `Application` на `displayId == 0` или при выключении/паузе масштабирования.
  - Запускает однократный `Activity.recreate()` строго при пересечении дисплеев `d1 ↔ d0` для `Activity` с кастомным `smallestWidthDp` (`onStart`, `onResume`, `onWindowFocusChanged(true)`, `onConfigurationChanged`; не срабатывает в `attach`/`onCreate` и при поворотах внутри одного дисплея), чтобы пересобрать кэшированные dp-макеты.
    - `shortPx = min(fullW, fullH)`
    - `newDpi = clamp(round(shortPx * 160 / targetSwDp), 120, 960)`
    - `newWidthDp = max(1, round(layoutW * 160 / newDpi))`, `newHeightDp = max(1, round(layoutH * 160 / newDpi))`, `newSwDp = max(1, round(shortPx * 160 / newDpi))`
  - Изолирует бакеты `Display.getMetrics` / `getRealMetrics` по длинной стороне окна (`DisplayScaleEntry(fullShortPx, fullLongPx, targetDpi)`), чтобы метрики Samsung `CompatSandbox` (~1282 px) и физического экрана (`748x720`) внутри одного процесса не перезаписывали друг друга.
  - Перехватывает `ResourcesImpl.updateConfiguration` (с выравниванием `mMetrics.density`, `densityDpi`, `scaledDensity`, `xdpi`, `ydpi` в `afterHookedMethod`) и `Display.getMetrics` / `Display.getRealMetrics`, не изменяя пиксельные границы окна, `DisplayCutout`, `RoundedCorner` и координаты касаний.
- **Автоповорот 360° (`OrientationHelper.kt`, App Scope):**
  - Перехват `Activity.setRequestedOrientation(int)` не позволяет приложению перезаписать `SCREEN_ORIENTATION_FULL_SENSOR` на внешнем экране при включённом `enabled && autoRotate`, сохраняя исходное значение для восстановления при выключении или разворачивании на `displayId == 0`.
  - Режим вычисляется динамически для текущего `display.rotation` через `resolveEffectiveMode(display, config)`.
- **Режим `MODE_PAUSED` (`!enabled` или `MODE_PAUSED` для текущей ориентации):** модификации окна не применяются; если окно или `DecorView` были изменены ранее в этом процессе, состояние восстанавливается.

### Режим `MODE_REMOVE_BAR` (по умолчанию)
1. **Политика окна и анти-перетирание:**
   - В `Activity` (`onCreate`, `onStart`, `onResume`, `onWindowFocusChanged`, `onConfigurationChanged`), `Window.setAttributes` и `PhoneWindow.setNavigationBarColor` выставляет `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`, `navigationBarColor = Color.TRANSPARENT`, `isNavigationBarContrastEnforced = false`, `requestApplyInsets()`. Исходные значения сохраняются в `SavedWindowState` и восстанавливаются при переходе на `displayId == 0` или переключении режима.
   - Для диалогов и всплывающих окон (при `allowDialogsInCutout == true`): хуки `Dialog.onStart`/`onWindowFocusChanged`, `WindowManagerImpl.addView`/`updateViewLayout`, а также расширение `getWindowVisibleDisplayFrame`/`getWindowDisplayFrame` во время измерения/показа `PopupWindow` (пропускается при открытой клавиатуре `imeBottom > 0`; поддерживает все 4 стороны).
2. **Обнуление отступов (`InsetsSanitizer.stripCoverInsets`):**
   - Перехваты `View.dispatchApplyWindowInsets` (только корневой View `view.parent !is View`) и `View.getRootWindowInsets`.
   - Обнуляет `displayCutout`, `navigationBars` и `tappableElement` (видимые и `ignoringVisibility`) на нижней стороне и на любой стороне с физическим вырезом (`0°/90°/180°/270°`), не затрагивая `ime`, `statusBars`, `systemGestures`, `mandatorySystemGestures` и `captionBar`.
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
