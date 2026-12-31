# Cover Screen Internals: Android 11–16 & Samsung One UI Flip Displays

> **Audience:** Android / AOSP / Xposed (`API 82`) module authors, foldable app engineers, and AI coding agents reading this repository as ground-truth context.
>
> **Purpose:** Consolidate verified system mechanics, window/compositor behavior, failed experiments, and diagnostic methods gathered during the development and real-device testing of `NoCoverBar` (`v0.1.0` through `v1.2.0`). Every class name, field name, flag, pixel figure, and failure mode in this guide comes directly from the repository source code and real-device `dumpsys` / `SurfaceFlinger` / `logcat` / LSPosed traces—not speculation.

### Reference Environment & Evidence Labels

Primary hardware/software verification platform:
- **Device:** Samsung Galaxy Z Flip 5 (`SM-F731B`, device `b5q`), folded (`displayId=1`) and unfolded (`displayId=0`).
- **OS / Firmware:** Android 16 (API 36), Samsung One UI 8.0 (`ro.build.version.oneui=80000`).
- **Hook runtime:** LSPosed / Vector (`VectorLegacyBridge`, LSPlant, Legacy Xposed API 82).
- **Compatibility floor:** Universal Android public APIs from Android 11 (API 30) upward (`RoundedCorner` API from Android 12 / API 31+), with zero hardcoded pixel constants and zero OEM-class dependencies in module code.

Evidence tags used throughout this document:
- **`[Verified]`** — Directly observed and proven via `dumpsys`, `SurfaceFlinger`, `logcat`, and/or controlled A/B tests on hardware.
- **`[Observed / Derived]`** — Empirically consistent pattern derived from multiple dumps, or behavior observed under specific conditions without AOSP/One UI source disassembly.

---

### Core Invariants (TL;DR for Developers & AI Agents)

Before writing or modifying any cover-screen hook or foldable UI code, treat these ten constraints as hard laws:

1. **Never gate on `displayId != 0` alone.** External monitors, DeX, HDMI, Wi-Fi displays, and virtual displays also have `displayId != 0`. Always require `displayId != Display.DEFAULT_DISPLAY` **and** `Display.getType() == Display.TYPE_INTERNAL` (falling back to `(flags & (FLAG_PRESENTATION | FLAG_PRIVATE)) == 0`).
2. **Never use Immersive Mode to remove cover bars.** Calling `WindowInsetsController.hide(...)` or `SYSTEM_UI_FLAG_HIDE_NAVIGATION` / `SYSTEM_UI_FLAG_IMMERSIVE*` forces double-swipe gestures.
3. **Never zero `ime()`, `statusBars()`, `systemGestures()`, or `mandatorySystemGestures()`.** Only strip `navigationBars`, `displayCutout`, and `tappableElement` on the bottom edge and any active hardware cutout edge.
4. **Never hardcode pixel values (`66 px`, `73 px`, `99 px`, `113 px`, `49 px`, `84 px`).** Samsung's `CompatSandbox` rescales logical window coordinates dynamically (`1.0x`, `1.1x`, `1.5x`, `1.714x`) depending on the main display's configured DPI and MultiStar enrollment.
5. **Never force `window.setDecorFitsSystemWindows(false)` globally.** On legacy `ActionBarOverlayLayout` apps (`targetSdk <= 35`), it collapses `android:id/content` behind `ActionBarContainer` (`y=0`) and cannot be cleanly reverted once toggled.
6. **Never rely solely on `LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER` for cutout protection.** On Android 15–16 (`targetSdk >= 35`, edge-to-edge `pfl=100088c0`), WMS silently retains `always` and full window frames; dynamic `android.R.id.content` padding + overlay scrim is mandatory.
7. **Never add or remove child `View`s inside `DecorView` from `OnLayoutChangeListener`.** Mutating `DecorView`'s child array during `DecorView.onLayout` → `FrameLayout.layoutChildren` crashes apps with `NullPointerException` at `FrameLayout.java:297`. Use `DecorView.overlay` (`ViewOverlay` + `Drawable`).
8. **Never draw over `SurfaceView` via `DecorView.overlay` without hooking `gatherTransparentRegion`.** `ViewGroup.gatherTransparentRegion()` ignores `mOverlay`, so `SurfaceFlinger` discards overlay pixels (such as rounded corners) inside `SurfaceView`'s `transparentRegionHint`.
9. **Never defer Black Bar padding until after first layout on `SurfaceView` / Vulkan games.** Applying padding even 13 ms late forces an in-place `surfaceChanged(isCreating=false)` that leaves Vulkan swapchains (e.g., `PPSSPP`) stuck at the initial buffer size, causing asymmetric SurfaceFlinger scaling, a double black bar, and shifted touch coordinates. Apply padding synchronously in `ViewRootImpl.performMeasure(int, int)`.
10. **Never compute custom `densityDpi` from `appBounds` or store a single DPI per `displayId`.** Compute strictly from full `windowConfiguration.getBounds()`, isolate `Display.getMetrics` buckets by window scale (`fullLongPx`), mirror onto `Application.getResources()`, and recreate `Activity` once when crossing `d1 ↔ d0`.

---

## Table of Contents

1. [Cover Display Anatomy, Identification & Coordinate Geometry](#1-cover-display-anatomy-identification--coordinate-geometry)
2. [Windows, `WindowInsets`, `DecorView`, and the Rendering Pipeline](#2-windows-windowinsets-decorview-and-the-rendering-pipeline)
3. [Orientations, 360° Auto-Rotation, Hinge States & Cover System Map](#3-orientations-360-auto-rotation-hinge-states--cover-system-map)
4. [Per-App Scaling (`smallestWidthDp` / `densityDpi`) & Live Fold Transitions](#4-per-app-scaling-smallestwidthdp--densitydpi--live-fold-transitions)
5. [Capability Boundaries: App Scope vs `system_server` / `SystemUI`](#5-capability-boundaries-app-scope-vs-system_server--systemui)
6. [Anti-Patterns & Traps (What Does NOT Work & Why)](#6-anti-patterns--traps-what-does-not-work--why)
7. [Real-Device Diagnostics Playbook (ADB / `dumpsys` / `SurfaceFlinger`)](#7-real-device-diagnostics-playbook-adb--dumpsys--surfaceflinger)

---

## 1. Cover Display Anatomy, Identification & Coordinate Geometry

### 1.1 Reliable Cover Display Identification `[Verified]`

Flip phones expose two built-in internal displays:
- **`displayId = 0` (`Display.DEFAULT_DISPLAY`)**: Main folding inner panel (`1080x2640`, init `480dpi`, HWC display 0, port `131`, top punch-hole cutout `94 px`, corner radius `114 px`).
- **`displayId = 1`**: Built-in outer cover panel (`748x720`, physical `340dpi` / `density=2.125`, HWC display 3, port `132`, `installOrientation=ROTATION_90`).

Checking `displayId != 0` is insufficient because Samsung DeX, HDMI output, Miracast/Wi-Fi displays, and screen-recording virtual displays all allocate non-zero `displayId`s.

The verified isolation predicate (`BlackBarHelper.isInternalCoverDisplay`, `ScaleHelper.isInternalCoverDisplayId`):
1. Reject `display == null` or `displayId <= Display.DEFAULT_DISPLAY`.
2. Call hidden `Display.getType()` via reflection and require `type == Display.TYPE_INTERNAL` (`1`, vs `2=EXTERNAL`, `3=WIFI`, `4=OVERLAY`, `5=VIRTUAL`).
3. If `getType()` is unavailable, fall back to `(display.flags & (Display.FLAG_PRESENTATION | Display.FLAG_PRIVATE)) == 0`.
4. When only a `displayId: Int` is known (e.g., from `ResourcesKey.mDisplayId` inside `ResourcesManager`), query `android.hardware.display.DisplayManagerGlobal.getInstance().getDisplayInfo(displayId)` (checking `info.type == Display.TYPE_INTERNAL`, with fallback to `info.flags` or `getRealDisplay(displayId)`) and cache the boolean result in a `ConcurrentHashMap<Int, Boolean>`.

### 1.2 Physical Geometry, Cutout, Rounded Corners & `InsetsSource` Map `[Verified]`

Measured on `SM-F731B` (`displayId=1`, native `340dpi`, `scale=1.0`):

| Property | Value on `displayId=1` | Notes |
|---|---|---|
| Physical size / `init` | `748x720`, `340dpi` (`density=2.125`) | Physical panel `installOrientation=ROTATION_90` |
| `initCutout` (`ROTATION_0`) | `insets=Rect(0, 0 - 0, 66)` | Bottom-right camera folder notch: `boundingRect=Rect(379, 654 - 748, 720)` |
| `initRoundedCorners` | `radius=49 px` on all 4 corners | `TopLeft(49,49)`, `TopRight(699,49)`, `BottomRight(699,671)`, `BottomLeft(49,671)` |
| `statusBars` `InsetsSource` | **Absent** on `displayId=1` | Cover screen has no status bar |
| `displayCutout` (`id=67`) | `[0,654][748,720]`, `visible=true`, `BOTTOM` | Always `66 px` physical depth along the camera edge |
| `navigationBars` (`NavigationBar1`) | `[0,654][748,720]`, `visible=true`, `flags=SUPPRESS_SCRIM` | `66 px` in `ROTATION_0`, shrinks to `32 px` in `ROTATION_90/180/270` |
| `tappableElement` | `[0,0][0,0]`, `sideHint=NONE` (`0 px`) | In gesture nav mode |
| `mandatorySystemGestures` | `[0,672][748,720]` (`48 px` at `340dpi`) | Bottom Home/Recents swipe zone; must remain untouched |
| `systemGestures` | Left `[0,0][63,720]`, Right `[685,0][748,720]` | Back swipe zones; must remain untouched |

**All 4 rotations (`mDecorInsetsInfo` on `displayId=1`, physical pixels) `[Verified]`:**

| Rotation | Display Size | Cutout Edge (`66 px`) | `navigationBars` Bottom | `nonDecorInsets` (L,T,R,B) | `nonDecorFrame` |
|---|---|---|---|---|---|
| `ROTATION_0` (`0°`) | `748x720` | Bottom (`[379,654][748,720]`) | `66 px` (`[0,654][748,720]`) | `[0, 0, 0, 66]` | `[0,0][748,654]` |
| `ROTATION_90` (`90°`) | `720x748` | Right (`[654,0][720,369]`) | `32 px` (`[0,716][720,748]`) | `[0, 0, 66, 32]` | `[0,0][654,716]` |
| `ROTATION_180` (`180°`) | `748x720` | Top (`[0,0][369,66]`) | `32 px` (`[0,688][748,720]`) | `[0, 66, 0, 32]` | `[0,66][748,688]` |
| `ROTATION_270` (`270°`) | `720x748` | Left | `32 px` (`[0,716][720,748]`) | `[66, 0, 0, 32]` | `[66,0][720,716]` |

Key structural takeaway: in `ROTATION_0`, the bottom bar is backed by **two co-located `InsetsSource`s** (`displayCutout` + `navigationBars`, both `66 px`). In `ROTATION_90`, `180`, and `270`, the hardware camera cutout rotates to Right/Top/Left (`66 px`) while `NavigationBar1` stays on the bottom edge at `32 px`. Therefore, cover-bar removal must strip `displayCutout` on whichever edge carries a positive cutout **and** strip `navigationBars`/`tappableElement` on the bottom edge plus any active cutout edge (`InsetsSanitizer.stripCoverInsets`).

### 1.3 Native Rendering vs Samsung `CompatSandbox` / `FlipLargeCoverScreenSizeCompatMode`

On Samsung One UI foldables, apps launched on `displayId=1` run in one of two completely different coordinate spaces `[Verified]`:

1. **Native cover rendering** (e.g., `com.android.chrome`, or any app excluded from MultiStar's compat list):
   - No `mCompatSandboxFlags` / `SizeCompatPolicy`.
   - Window coordinates match physical pixels `1:1` (`748x720`, `340dpi`, `mGlobalScale=1.0`).
   - `mBounds=[0,0][748,720]`, `mAppBounds=[0,0][748,654]`, `cutout=66 px`, `RoundedCorner=49 px`.
   - Configuration: `sw308dp w352dp h308dp` (from `mAppBounds`, `654 * 160 / 340 ≈ 308dp`), while `mLastConfigurationFromResources` computes `sw339dp` from full `mBounds` (`720 * 160 / 340 ≈ 339dp`).

2. **Samsung `CompatSandbox` (`SizeCompatPolicy: Mode=FlipLargeCoverScreenSizeCompatMode`)** (most third-party apps launched via MultiStar Cover Launcher):
   - Window carries `mCompatSandboxFlags=0x28`, `mCompatSandboxScale` (`mGlobalScale` / `mSizeCompatScale`), and `mConfigScale = 1 / mCompatSandboxScale`.
   - The app lays out views, receives `WindowInsets`, and draws into a **larger logical buffer (`mCompatFrame`)**, which SurfaceFlinger downscales into physical `Frames=[0,0][748,720]` (or `[0,0][747,720]` at `0.909x`), while `InputDispatcher` upscales touch coordinates by `globalScale = mConfigScale`.

**Empirically observed `CompatSandbox` regimes on the same `748x720` display `[Verified]`:**

| Mode / Main Display DPI | `mCompatSandboxScale` (`mGlobalScale`) | Inverse Scale (`mConfigScale` / Input) | Logical `mBounds` (`mCompatFrame`) | Logical `mAppBounds` (`ROTATION_0`) | Cutout Inset (View px) | Corner Radius (View px) | Effective Physical Density |
|---|---|---|---|---|---|---|---|
| **Native** (no sandbox) | `1.0` | `1.0` | `748x720` | `748x654` | `66 px` | `49 px` | **`340 dpi`** |
| **CompatSandbox (`308dpi`)** | `0.9090909` | `1.1` | `822x792` | `822x719` | `73 px` | — | **`280 dpi`** |
| **CompatSandbox (`420dpi`)** | `0.6666667` | `1.5` | `1122x1080` | `1122x981` | `99 px` | — | **`280 dpi`** |
| **CompatSandbox (`480dpi`)** | `0.5833333` | `1.7142857` | `1282x1234` | `1282x1121` | `113 px` | `84 px` | **`280 dpi`** |

> **`[Observed / Derived]` Constant Effective Density Law:** Across all three observed main-display DPI configurations (`308`, `420`, `480`), `mCompatSandboxScale` equals `280 / mainDisplayDpi` to 7 decimal places (`280/308 = 0.9090909`, `280/420 = 0.6666667`, `280/480 = 0.5833333`). Samsung's `FlipLargeCoverScreenSizeCompatMode` intentionally targets a uniform effective cover density of `280 dpi` (`sw373dp w426dp h373dp`), making native `340 dpi` apps render **+21.4% larger** (`340 / 280 = 1.2143`).

**Coordinate space divergence traps `[Verified]`:**
- `display.cutout` and `display.getRoundedCorner(...)` often report **physical** coordinates (`66 px`, `49 px`), whereas `WindowInsets.displayCutout`, `WindowInsets.getRoundedCorner(...)`, `WindowManager.maximumWindowMetrics.bounds`, and `View` dimensions are in **logical sandbox** coordinates (`113 px`, `84 px`, `1282x1234`). Always prefer `WindowInsets` / `WindowMetrics` first, and if falling back to `Display` APIs, scale by `maxBounds.width() / displayRealSize.x`.
- **MultiStar `applicationId` enrollment desync `[Verified]`:** Samsung WMS decides whether to apply `FlipLargeCoverScreenSizeCompatMode` using `settings secure` keys `multistar_setting_repository` and `multistar_setting_json_repository → settings.coverWidgetListIncludedUserId` (entries like `<pkg>,0`), **not** just `coverWidgetList` / `multistar_cover_widget_backup_list`. After an `applicationId` rename and re-add in MultiStar, `coverWidgetList` can update while `coverWidgetListIncludedUserId` retains the old package ID—causing the app to launch from the MultiStar widget at native `340 dpi` (`+21.4%` larger) while all other apps stay at `280 dpi` effective. Toggling any app and saving inside MultiStar's Launcher Widget forces a resync.

---

## 2. Windows, `WindowInsets`, `DecorView`, and the Rendering Pipeline

### 2.1 Four Root Causes of the Cover Screen Bottom Bar `[Verified]`

In `ROTATION_0`, WMS already gives virtually all apps full-display `Frames=[0,0][748,720]` with `fitSides=0`. The visible bottom bar originates deeper inside `DecorView` or the app's own `View` tree, falling into four verified archetypes:

| Archetype | Example Apps (`targetSdk`) | `mAttrs` Signature | What Actually Creates the Bottom Bar |
|---|---|---|---|
| **1. Legacy `DecorView` clipping** | `ZArchiver` (`34`), `Ghost Commander` (`34`), `NewPipe` (`35`), `Editor` (`35`) | `cutoutMode=default`, `pfl=100080c0` (no `0x800` edge-to-edge bit), no `vsysui=700` | `DecorView` shrinks `decor_content_parent` / `LinearLayout` by the cutout height (`-66/-73/-99 px`) and inserts `android:id/navigationBarBackground` (`#1020030`) as an opaque bar. |
| **2. Edge-to-Edge app consuming `WindowInsets`** | `Chrome` (`36`), `AIDA64` (`36`), `Privacy Browser` (`36`), `Fennec` (`37`), `Total Commander` (`36`), `Pinterest` (`36`) | `cutoutMode=always`, `pfl=100088c0` or `10008840`, no `android:id/navigationBarBackground` | `DecorView` and `android:id/content` span full height, but internal app views apply bottom `navigationBars`/`displayCutout` insets (e.g., Chrome `EdgeToEdgeBaseLayout` → child `FrameLayout` stops at `654` + `edge_to_edge_bottom_chin`; AIDA64 `RelativeLayout` stops at `-99 px`; Pinterest toggles its own `app:id/navigation_bar_background` per fragment—`GONE` on home feed, `VISIBLE` `0,981-1122,1080` on board screen while `mAttrs`/`InsetsState` stay identical). |
| **3. Frame/Bounds-based legacy layout** | `Termux` (`28`) | `cutoutMode=default`, `vsysui=700`, `pfl=10008040` | `TermuxActivityRootView` sizes itself via `getWindowVisibleDisplayFrame` / `mAppBounds` (`[0,0][1122,981]`), **ignoring `WindowInsets`**. Stripping `WindowInsets` alone has zero visual effect. |
| **4. Cutout-aware edge-to-edge** | `Telegram` (`36`), `Material Files` (`36`), `Organic Maps` (`36`), `LibChecker` (`37`) | `cutoutMode=always`, `vsysui=700`, `mNavigationBarColor=0x0` | Scrollable content renders through `y=1080`/`1234` under the lenses while offsetting only floating controls. |

**Architectural consequence:** Patching only `layoutInDisplayCutoutMode` fixes Archetype 1 but does nothing for Archetype 2 (`targetSdk >= 35`). Removing bars universally without Immersive Mode requires **both** window attributes (`LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`, transparent navigation bar, contrast enforcement off) **and** `WindowInsets` sanitization (`View.dispatchApplyWindowInsets` + `View.getRootWindowInsets`).

### 2.2 Remove Bar Pipeline (Edge-to-Edge Without Immersive Mode) `[Verified]`

```text
Activity lifecycle (onCreate / onStart / onResume / onWindowFocusChanged / onConfigurationChanged)
  + Anti-overwrite hooks (Window.setAttributes, PhoneWindow.setNavigationBarColor)
        │
        ├─> layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        ├─> navigationBarColor = Color.TRANSPARENT, isNavigationBarContrastEnforced = false
        └─> decorView.requestApplyInsets()   [NO setDecorFitsSystemWindows(false), NO hide()]
                                             [Original values saved in WeakHashMap for d1->d0 restore]
        │
        ▼
View.dispatchApplyWindowInsets (root views only: view.parent !is View)
View.getRootWindowInsets (afterHookedMethod)
        │
        ├─> Fullscreen check: hasWindowHiddenNavBar(view) && (navBottom==0 || transientBehavior || legacyImmersive)
        │     └─> If preserveFullscreenCutout && isFullscreen -> RETURN UNTOUCHED
        └─> InsetsSanitizer.stripCoverInsets:
              ├─> Detect active cutout edges (L/T/R/B) across visible, ignoringVisibility, displayCutout
              ├─> Zero navigationBars, displayCutout, tappableElement (visible + ignoringVisibility)
              │   on BOTTOM + any active cutout edge; setDisplayCutout(null) if any safe inset > 0
              └─> PRESERVE ime, statusBars, systemGestures, mandatorySystemGestures, captionBar
```

#### Fullscreen Protection Mechanics (`preserveFullscreenCutout`) `[Verified]`

Video players (`mpv`, `VLC`), games (`Magic Survival`), and fullscreen PDF viewers (`WPS Office` `PDFReader1`) hide system bars while expecting `displayCutout` / `navigationBars` clearance for their bottom HUD controls. Three distinct edge cases broke earlier heuristics before the current mechanism converged:

1. **Paused player HUD (`mpv` `MPVActivity`):** When paused with controls visible, `mpv` has `bhv=2` (`BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`) and previously hid `navigationBars`, yet `InsetsState` temporarily reports `navigationBars` `visible=true` (`navBottom=99`). Checking `visibleNavBottom == 0` alone failed and dropped player controls behind the lenses.
2. **Status-bar-only fullscreen (`Pinterest` profile/board tabs):** Pinterest sets `FLAG_FULLSCREEN` (`fl=81810500`), `bhv=2`, and `Requested non-default-visibility types: statusBars captionBar`, while keeping **`navigationBars` visible**. Treating `FLAG_FULLSCREEN` or hidden `statusBars` as fullscreen caused `FloatingBottomNavBar` to jump up by `99 px` and oscillate between `y=901` and `y=802` across tab switches.
3. **Transient Home-swipe state (`Yandex Maps`, `Pinterest`, `VK`):** During a Home swipe gesture, `SubLauncherWindow` / `SubHomeActivity` briefly hides `navigationBars` globally (`navBottom=0`, `cutoutBottom=99`) even for non-fullscreen apps. Checking `navBottom == 0` without verifying that **this window's own `InsetsController`** hid `navigationBars` caused false `Preserved fullscreen` triggers.

**Working solution (`HookEntry.installFullscreenTrackerHooks`):**
- Hook `android.view.InsetsController.hide` and `setRequestedVisibleTypes` (both `(boolean, int)` and `(int, int)` overloads via `hookAllMethods`), marking the `InsetsController` instance in a `WeakHashMap` **only** when `WindowInsets.Type.navigationBars()` is explicitly hidden.
- Also accept legacy flags `SYSTEM_UI_FLAG_HIDE_NAVIGATION | SYSTEM_UI_FLAG_IMMERSIVE | SYSTEM_UI_FLAG_IMMERSIVE_STICKY` (deliberately excluding `FLAG_FULLSCREEN` and `SYSTEM_UI_FLAG_FULLSCREEN`).
- Classify as active fullscreen only when `hasWindowHiddenNavBar(view)` is true **and** (`visibleNavBottom == 0` || `systemBarsBehavior == BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE` || legacy immersive mask set).

#### Dialogs & `PopupWindow` Expansion `[Verified]`

In `Remove Bar` mode, clearing `fitInsetsTypes` (`navigationBars | displayCutout | tappableElement`) and setting `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS` inside `WindowManagerImpl.addView` / `updateViewLayout` is **necessary but not sufficient** for `PopupWindow`s (`Material Files`, `Privacy Browser`, `Ghost Commander`, `Total Commander`, `Fossify Notes`):
- Before calling `WindowManager.addView`, `PopupWindow` computes its maximum height and anchor coordinates in `getMaxAvailableHeight`, `findDropDownPosition`, `showAsDropDown`, `showAtLocation`, and `update` by querying `View.getWindowVisibleDisplayFrame(Rect)` and `View.getWindowDisplayFrame(Rect)`, which return `mAppBounds` (capped at `y=654` / `981`).
- **Fix:** Maintain a `ThreadLocal<Int>` depth counter (`popupMeasureDepth`) across those 5 `PopupWindow` methods, and in `afterHookedMethod` of `View.getWindowVisibleDisplayFrame` / `getWindowDisplayFrame`, expand `outRect` into cutout edges (and set `outRect.bottom = rootView.height` **only when `imeBottom == 0`** so soft keyboards are never overlapped).

### 2.3 Black Bar Mode: Window Policy, Dynamic Padding, `DecorView.overlay`, `SurfaceView`, and Vulkan

#### Why `LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER` Alone Fails `[Verified]`

Controlled A/B testing (`WM_NEVER` vs `PADDING` across `ZArchiver`, `Chrome`, `AIDA64`, and `Magic Survival`) revealed a hard split in how Android 15–16 / One UI WMS handles `LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER`:

| App Profile | `targetSdk` / `pfl` | Result of Setting `cutoutMode = NEVER (2)` |
|---|---|---|
| Legacy / non-edge-to-edge (`ZArchiver`, `Pinterest`, `Yandex Music`) | `34` or `36` with `pfl=100080c0` | **WMS honors `never`**: physically shrinks window `Frames` to `[0,0][748,654]` (`mCompatFrame=[0,0][1282,1121]`) and inserts `Letterbox` black fill. |
| Modern edge-to-edge (`Chrome`, `AIDA64`, `Magic Survival`, `PPSSPP`, `Maxi`, `AliExpress`) | `36`–`37` with `pfl=100088c0` / `10008840` | **WMS overrides/retains `always`**: window remains full `[0,0][748,720]` (`mCompatFrame=[0,0][1282,1234]`). Games continue rendering straight under the camera lenses. |

Conversely, blindly adding cutout `padding` to `android.R.id.content` caused **double insets** (`132 px` in `Chrome`, `198 px` in `AIDA64` and `ZArchiver`) because:
1. On `ZArchiver`, WMS had already cropped `99 px` off the window frame.
2. On `Chrome` and `AIDA64`, internal child layouts still received unstripped raw `WindowInsets` (`66 px` / `99 px`) and inset themselves a second time on top of `content`'s padding.

#### Unified Geometry & Decoupling `pad` vs `scrim` `[Verified]`

`BlackBarHelper` solves all archetypes with one display-agnostic calculation:
1. **Window-level policy** (across `Activity`, `Dialog`, `Window.setAttributes`, `Window.setFlags`, `PhoneWindow.setNavigationBarColor`, `WindowManagerImpl`, `WindowManagerGlobal`, `ViewRootImpl.setView`): set `LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER`, strip `FLAG_LAYOUT_NO_LIMITS`, set `navigationBarColor = Color.BLACK`.
2. **Measure `rawCutout` and `uncoveredCutout`** (`measureCutoutGeometry`):
   - Obtain `rawCutout` from `rawInsets.displayCutout` → `currentWindowMetrics` → `maximumWindowMetrics` → scaled `display.cutout`.
   - Compute WMS clipping gaps `winGap` from both `maxBounds - curBounds` and `maxBounds - effectiveWindowSize` (along whichever edge owns the cutout).
   - `uncoveredCutout = max(0, rawCutout - winGap)`.
3. **Full-cover window filter (`isFullCoverWindow`):** Compute `safeW = maxBounds.width - rawCutout.L - rawCutout.R`, `safeH = maxBounds.height - rawCutout.T - rawCutout.B`. Reject windows smaller than **`85%`** of `(safeW, safeH)` so floating toolbars, compact alert dialogs, and mini-windows (e.g., WPS Office's `108x324` auxiliary window) never receive padding or corner masks.
4. **Decouple content padding from overlay scrim `[Verified]`:**
   - Some apps (e.g., `WPS Office` `HomeRootActivity`, `targetSdk=35`) keep `DecorView` at `1282x1234` while shrinking `LinearLayout` / `android:id/content` internally to `1282x1121` (`already.bottom = 113`).
   - Compute `already` = inset of `android:id/content` inside `DecorView` (via `getLocationInWindow` after layout, or by summing ancestor margins/paddings up to `DecorView` prior to first layout).
   - **`pad = max(0, uncoveredCutout - already)`** → applied to `android:id/content` (never double-pads WPS or WMS-clipped windows).
   - **`scrim = uncoveredCutout`** → drawn in `BlackBarOverlayDrawable` (always fills `1121..1234` pure `#000000` and anchors rounded corners at the true inner content boundary `y=1121`, not `y=1234`).
5. **Subtract applied padding from downstream `WindowInsets`** (`InsetsSanitizer.stripAppliedBlackBarInsets`): subtract `appliedCutoutInset` (`pad`) from `navigationBars`, `displayCutout`, and `tappableElement` (visible + ignoringVisibility), clearing `displayCutout` if all safe insets reach `0`. `ime` is never zeroed or modified.
6. **Anti-overwrite & relayout burst protection:** in `View.dispatchApplyWindowInsets` (`afterHookedMethod`), `enforcePaddingAfterDispatch` restores `appliedPadding` if an app overwrote `android.R.id.content` padding during dispatch; during post-layout adjustments (`fromLayout == true`), padding updates are debounced via `targetView.post` and capped at `MAX_RELAYOUT_BURST = 5` within `500 ms` to prevent infinite relayout loops.

#### Secondary Full-Cover Windows `[Verified]`

Restricting Black Bar layout/overlays to `TYPE_BASE_APPLICATION` breaks three real-world window patterns observed on `displayId=1`:
- **Fullscreen `Dialog` windows (`ty=APPLICATION`)** — e.g., QR-card dialogs (`today.maxi.mobile`, `targetSdk=37`) and fullscreen promo popups (`ru.aliexpress.buyer`, `targetSdk=37`). On `targetSdk=37`, WMS keeps these `ty=APPLICATION` windows at `[0,0][748,720]` (`cutoutMode=always`) on top of the base Activity, painting right over the base Activity's black bar and corners.
- **Raw `WindowManager.addView` overlays (`ty=99`, `LAST_APPLICATION_WINDOW`)** — e.g., Telegram `PhotoViewer`. Here WMS honored `cutoutMode=never` and cropped `PhotoViewer` to `[0,0][748,654]`, keeping the black bar intact, **but** `PhotoViewer` covered the `84 px` concave rounded corners drawn inside the underlying base Activity's `DecorView.overlay`.

**Fix:** Attach `BlackBarHelper.attachRootView(...)` in `Dialog.show`/`onStart`/`onWindowFocusChanged` and in `WindowManagerImpl.addView`/`updateViewLayout` (`afterHookedMethod`) for `FIRST_APPLICATION_WINDOW..LAST_APPLICATION_WINDOW` (excluding `TYPE_APPLICATION_STARTING`), `TYPE_APPLICATION_PANEL`, and `TYPE_APPLICATION_ATTACHED_DIALOG`, letting `isFullCoverWindow` (`>= 85%`) filter out small popups.

#### Why `DecorView` Child Views Crash (`FrameLayout.java:297` NPE) & Why `DecorView.overlay` Works `[Verified]`

In `v1.1.0`, `BlackBarHelper` added black scrim `View`s and `CornerMaskView`s as direct children of `DecorView` (`FrameLayout`). This crashed **7 out of 10 test runs** (`ZArchiver`, `Pinterest`, `Yandex Music`, and `Magic Survival` after delayed `updateViewLayout`) with the exact same stack trace:

```text
java.lang.NullPointerException: Attempt to invoke virtual method 'int android.view.View.getVisibility()' on a null object reference
    at android.widget.FrameLayout.layoutChildren(FrameLayout.java:297)
    at android.widget.FrameLayout.onLayout(FrameLayout.java:283)
    at com.android.internal.policy.DecorView.onLayout(DecorView.java:1115)
```

**Exact crash chain:**
1. Before first layout (`onStart`/`onResume`, `isLaidOut == false`), `curBounds == maxBounds == 1282x1234`, so `uncovered.bottom = 113` and a scrim child `View` is added to `DecorView`.
2. WMS enforces `cutoutMode=never` and shrinks `DecorView` to `1282x1121`.
3. Inside `DecorView.onLayout` → `FrameLayout.layoutChildren`, `FrameLayout` caches `count = getChildCount()` before iterating `for (i in 0 until count)`.
4. Laying out child `android.R.id.content` fires `OnLayoutChangeListener` synchronously → `decorView.height` is now `1121` → `uncovered.bottom` drops `113 → 0` → `DecorView.removeView(scrim)` shrinks `mChildren` mid-loop → `getChildAt(count - 1)` returns `null` → crash on `child.getVisibility()`.

**Fix (`v1.1.1+`):** Draw both `#000000` edge scrims and concave rounded corners in a single custom `Drawable` (`BlackBarOverlayDrawable`) attached via **`decorView.overlay.add(drawable)`** (`ViewOverlay`). It never mutates `DecorView.mChildren`, never triggers extra child layout passes, and always renders on top of all window children.

#### `SurfaceView` + `SurfaceFlinger` `transparentRegionHint` Bug `[Verified]`

Switching to `DecorView.overlay` immediately exposed a second deep Android compositor quirk across all tested `SurfaceView` games (`PPSSPP` Vulkan, `Smash Hit` `GameActivity$InputEnabledSurfaceView`, `Rider` Unity `unitySurfaceView`): **the `#000000` bottom scrim appeared, but the concave rounded corners (`84 px`) were completely invisible over the game surface** (yet magically became visible whenever a regular `View` like a splash screen or ad banner sat on top of the `SurfaceView`).

`dumpsys SurfaceFlinger` proved the exact cause:

```text
# HWC Z-order (display_id: 3):
  z: 0  SurfaceView[...PpssppActivity]@0(BLAST)    (relativeParentId=VRI, z=-2)
  z: 1  VRI[PpssppActivity]                        (above SurfaceView!)
  z: 2  VRI[ScreenDecorOverlayCover]

# LayerFE for VRI[PpssppActivity] BEFORE fix:
  geomBufferSize=[0 0 1282 1234]
  Region transparentRegionHint (count=1): [0, 0, 1282, 1121]
  Output Layer:
    visibleRegion               = [0,   0, 748, 720]
    visibleNonTransparentRegion = [0, 654, 748, 720]   <-- corners at y=605..654 DROPPED!
    displayFrame=[0 0 66 748] sourceCrop=[0 0 113 1282]
```

**Mechanism:**
1. `SurfaceView` punches a hole `[0, 0, 1282, 1121]` into the host window's `transparentRegion` during `ViewRootImpl.performTraversals()` → `DecorView.gatherTransparentRegion(Region)` so SurfaceFlinger can display the underlying `SurfaceView` (`z=-2`) through the Activity window buffer (`z=1`).
2. **`ViewGroup.gatherTransparentRegion(Region)` only iterates `mChildren`; it completely ignores `mOverlay` (`ViewOverlay`).**
3. SurfaceFlinger receives `transparentRegionHint = [0, 0, 1282, 1121]` and optimizes composition by clipping `VRI[Activity]`'s `visibleNonTransparentRegion` strictly to `[0, 654, 748, 720]` (`113` logical px at bottom). The `84 px` concave corners drawn in `y=1037..1121` (`y=605..654` physical) fall inside `transparentRegionHint` and are discarded by HWC/SurfaceFlinger.

**Fix (`HookEntry.installTransparentRegionHooks` + `BlackBarOverlayDrawable.excludeFromTransparentRegion`):**
- Hook `ViewGroup.gatherTransparentRegion(Region)` and `com.android.internal.policy.DecorView.gatherTransparentRegion(Region)` (`afterHookedMethod`, root views only).
- Subtract the scrim rectangles and each active corner's `r × r` bounding square from `region` using `Region.Op.DIFFERENCE`.
- Post `decorView.parent?.requestTransparentRegion(decorView)` whenever overlay geometry changes or is removed.

**Verified `SurfaceFlinger` output AFTER fix (`PPSSPP`):**
```text
Region transparentRegionHint (count=2):
  [  0,    0, 1282, 1037]
  [ 84, 1037, 1198, 1121]
Region visibleNonTransparentRegion (count=3):
  [  0, 605,  49, 654]   <-- Bottom-Left rounded corner composited!
  [699, 605, 748, 654]   <-- Bottom-Right rounded corner composited!
  [  0, 654, 748, 720]   <-- Bottom AMOLED scrim composited!
```

#### First-Frame Vulkan / `SurfaceView` Swapchain Race (`ViewRootImpl.performMeasure`) `[Verified]`

Even with `gatherTransparentRegion` fixed, cold-starting `PPSSPP` (`v2.0.2`, Vulkan `AdrenoVK-0`, `targetSdk=37`) in `Black Bar` mode produced a severe visual + input bug that **vanished completely** after switching away to Chrome and pressing Back:

| Metric | Cold Start (Padding Applied 13 ms Post-Layout) | After Background → Resume (Padding Present Before `surfaceCreated`) |
|---|---|---|
| Visual black bar height | **`126 px`** (`y=594..719`, double bar!) | **`66 px`** (`y=654..719`, exact camera line) |
| Visible rounded corners | **None** (corners at `y=605..654` painted over black Vulkan tail `y=594..653`) | **Clean `49 px` physical (`84 px` logical)** |
| `View Hierarchy` (`NativeSurfaceView`) | `0,0-1282,1121` | `0,0-1282,1121` |
| `SF` `SurfaceView(BLAST)` `geomBufferSize` | **`[0 0 1282 1234]`** (stale!) | **`[0 0 1282 1121]`** (exact!) |
| `SF` `SurfaceView(BLAST)` `geomLayerTransform` | **`scaleX=0.5833, scaleY=0.5299`** (non-uniform!) | **`scaleX=0.5833, scaleY=0.5833`** (uniform 1:1) |
| `InputDispatcher` `PpssppActivity` transform | `SCALE(1.7143, 1.7143)` (uniform!) | `SCALE(1.7143, 1.7143)` (uniform!) |
| Touch accuracy | **Shifted down by `+10.1%` (up to `+60 px`)** (`1234/1121 = 1.1008`) | **Exact 1:1** |

**Millisecond root cause:**
- `t+0 ms`: First layout runs before `BlackBarHelper` sets `padBottom=113` → `NativeSurfaceView` lays out at `1282x1234` → `surfaceCreated` + `surfaceChanged(1282, 1234, isCreating=true)` → Vulkan render thread starts with a `1282x1234` swapchain.
- `t+13 ms`: `BlackBarHelper` sets `padBottom=113` → `t+28 ms`: `NativeSurfaceView` resizes to `1282x1121` → `surfaceChanged(1282, 1121, isCreating=false)` → `PPSSPP` logs `render loop already running, surface changed in place` and **never recreates its Vulkan swapchain**.
- PPSSPP renders UI into the top `1121` rows of the `1282x1234` buffer (leaving `113` black rows at the bottom). SurfaceFlinger squeezes the `1234`-tall buffer into the `654 px` physical `displayFrame` (`scaleY = 654/1234 = 0.5299`): UI occupies `1121 * 0.5299 = 594 px`, the dead Vulkan buffer tail occupies `113 * 0.5299 = 60 px` (`y=594..653`), and NoCoverBar's scrim occupies `66 px` (`y=654..719`) → `60 + 66 = 126 px` total black bar and `+10.1%` vertical touch mismatch.

**Fix (`v1.1.3+`, `HookEntry` → `BlackBarHelper.onBeforePerformMeasure`):**
- Hook **`ViewRootImpl.performMeasure(int widthMeasureSpec, int heightMeasureSpec)`** (`beforeHookedMethod`).
- `performMeasure` executes **after** `relayoutWindow()` has finalized exact window dimensions, but **before** any child `View` is measured/laid out and **before** `SurfaceView` allocates its initial BLAST/Vulkan swapchain.
- Filter strictly to `MeasureSpec.EXACTLY` on both axes (ignoring `WRAP_CONTENT` popups/toolbars), compute `already` via ancestor margin/padding traversal (since `getLocationInWindow` is still `0` pre-layout), and apply `targetView.setPadding(...)` + `BlackBarOverlayDrawable` synchronously before Frame 1.

**Residual engine-level edge case `[Verified]`:** Even with `performMeasure` fixing cold starts, a **rapid rotation reversal** (`180° → 270° → 180°` within `817 ms`) in Tent mode — where axis dimensions swap (`1282x1121 ↔ 1234x1282`) simultaneously with WMS toggling `cutout=never ↔ always` — can still leave `PPSSPP`'s running Vulkan BLAST buffer stuck at `1234x1282` inside a `1282x1121` window (`scaleX=0.6060, scaleY=0.5101`, `SurfaceView` input frame shifted to `[28,0][748,654]`). This is an internal `PPSSPP` in-place swapchain resize limitation whenever a running render loop misses rapid consecutive surface changes.

#### Symmetrical Corner Radius Resolution & Activity Transition Trade-Off `[Verified]`

- **Corner radius lookup (`BlackBarHelper.resolveCornerRadius`):** Never hardcode `49 px` or `84 px`. Mirror the **opposite intact glass corner** across the non-cutout side (e.g., for bottom-left corner with a bottom cutout, query `RoundedCorner.POSITION_TOP_LEFT`), checking:
  1. `WindowInsets.getRoundedCorner(pos)` (API 31+, already scaled for `CompatSandbox`: `84 px` at `480dpi`, `49 px` native).
  2. `Display.getRoundedCorner(pos)` multiplied by `maxBounds.width() / displayRealSize.x`.
  3. `18 dp` fallback (API 30 or ROMs reporting `0`).
  4. Clamped to `min(effectiveW, effectiveH) / 4`.
- **Activity OPEN transition animation artifact:** Because `BlackBarOverlayDrawable` lives inside each Activity's `DecorView`, during horizontal slide transitions (`DefaultTransitionHandler`, measured `458–467 ms` in `AIDA64` `HHMainActivity → HHPageDetailActivity`), the outgoing Activity's corners slide past `x < 0` while the incoming Activity's corners travel across the middle of the display, leaving both physical bottom corners visually square until transition end. Keeping corners statically pinned across Activity transitions is only possible from `SystemUI` (`ScreenDecorOverlayCover`).

---

## 3. Orientations, 360° Auto-Rotation, Hinge States & Cover System Map

### 3.1 How 360° Auto-Rotation Works While Fully Folded `[Verified]`

On Samsung Galaxy Z Flip 5 (`displayId=1`), `dumpsys window displays` exposes a surprising `DisplayRotation` configuration:

```text
DisplayRotation (mDisplayId=1):
  mUserRotationMode=USER_ROTATION_LOCKED   mUserRotation=ROTATION_0
  mSupportAutoRotation=true
  mFixedToUserRotation=false
  mLandscapeRotation=ROTATION_0  mSeascapeRotation=ROTATION_180
  mPortraitRotation=ROTATION_270 mUpsideDownRotation=ROTATION_90
  WindowOrientationListener:
    mSensor={Sensor name="auto_rotation Screen Orientation Sensor Non-wakeup", vendor="Samsung", type=27}
    mEnabled=false  (default)  -->  mEnabled=true  (when app requests SENSOR / FULL_SENSOR!)
```

- Normal apps leave `mCurrentAppOrientation=SCREEN_ORIENTATION_UNSPECIFIED` (`-1`), so `WindowOrientationListener.mEnabled` stays `false` and the cover screen stays locked at `mUserRotation=ROTATION_0`.
- Because `mSupportAutoRotation=true` and `mFixedToUserRotation=false`, **any focused `Activity` that sets `requestedOrientation = SCREEN_ORIENTATION_FULL_SENSOR` (`10`) or `SCREEN_ORIENTATION_SENSOR` (`4`) immediately wakes `WindowOrientationListener` (`mEnabled=true`) and rotates `displayId=1` across all 4 angles (`0°/90°/180°/270°`) even when the hinge is completely closed (`device_state=0 CLOSED`) and `mUserRotationMode=USER_ROTATION_LOCKED`!**
- **Implementation (`OrientationHelper.kt`):** Apply `ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR` on cover display, hook `Activity.setRequestedOrientation(int)` to save the app's desired orientation and substitute `FULL_SENSOR` (guarded by a `ThreadLocal<Boolean>` to prevent recursion), and restore the saved orientation immediately upon unfolding (`displayId == 0`) or disabling.

### 3.2 Folded (`CLOSED`) vs Half-Open (`TENT`) & The `180°` WMS Cutout Override `[Verified]`

Opening the hinge to `~60°` triggers a distinct firmware state transition:

| Subsystem / Field | Fully Folded (`0°` Hinge) | Half-Open Tent Mode (`~60°` Hinge) |
|---|---|---|
| `dumpsys device_state` (`mCommittedState`) | `0 (CLOSED)` | `1 (TENT)` (`app_accessible=false`) |
| `mLidOpen` / hinge fusion sensor | `false` / `lid_angle_fusion=0.0` | `true` / `lid_angle_fusion=1.0` + `com.samsung.sensor.folding_state` |
| Event chain (`logcat`) | — | `FlexibleDeviceStateProvider` → `DeviceStateManagerService (TENT)` → `FlipDisplayController.onDeviceStateChanged` → `DisplayRotation$OrientationListener` → `SubLauncherStateManager (setTentMode: 0 -> 1, setCoverScreenRotation: 0 -> 2)` |
| Default `displayId=1` rotation | `ROTATION_0` (cameras bottom) | `ROTATION_180` (cameras top) |
| `SubLauncherWidget` → MultiStar | Normal | Sends `hasDisplayCutout=false` to `AppsLauncherWidgetProvider` |

**Exact trigger condition of One UI's unbypassable top `66 px` black bar `[Verified]`:**

Testing `CLOSED + 180°`, `TENT + 180°`, `TENT + 0°`, and `TENT + 270°` proved the exact rule enforced inside `system_server` (WMS):

| Hinge `device_state` | `displayId=1` Rotation | WMS `layoutInDisplayCutoutMode` | `mOriginalLayoutInDisplayCutoutMode` | Window `Frames` | `Letterbox - top` | Top `66 px` Crop? |
|---|---|---|---|---|---|---|
| `0 (CLOSED)` | `0° / 90° / 180° / 270°` | Honors `always` (`3`) | — | `[0,0][748,720]` (or `720x748`) | Not visible | **No** (full edge-to-edge works even at `180°`!) |
| `1 (TENT)` | `0° / 90° / 270°` | Honors `always` (`3`) | — | `[0,0][748,720]` (or `720x748`) | Not visible | **No** (full edge-to-edge works!) |
| **`1 (TENT)`** | **`ROTATION_180 (2)`** | **Forced to `never` (`2`)** | **`3` (`ALWAYS`)** | **`[0,66][748,720]`** | **Visible `[0,0][748,67]`** | **YES — forced by `system_server`** |

- In `TENT + ROTATION_180`, `system_server` forcibly overrides `layoutInDisplayCutoutMode` to `never` for `SubHomeActivity`, `SubLauncherWindow`, `NavigationBar1`, `ImageWallpaper`, and focused user apps (`Chrome`, `Magic Survival`, `ZArchiver`, `PPSSPP`, `Yandex Music`), saving their original requested mode in `mOriginalLayoutInDisplayCutoutMode=3` and shifting physical `Frames` down to `[0,66][748,720]`.
- Because WMS itself crops the window frame before rendering, **no App Scope `WindowInsets` or `WindowManager.LayoutParams` hook can reclaim those top `66 px` in `TENT + 180°`**. (In `Chrome`, `Remove Bar` still removes the bottom `32 px` `edge_to_edge_bottom_chin`, leaving only the WMS-enforced top `66 px`.)
- `[Observed]` One early capture showed `PPSSPP` retaining `always` (`[0,0][748,720]`) in `ROTATION_180` while folded (`CLOSED`, rotated via `PPSSPP`'s own `SCREEN_ORIENTATION_SENSOR`), whereas in `TENT + ROTATION_180` `PPSSPP` was also cropped to `never (orig=3)` `[0,66][748,720]`, confirming `TENT` + `ROTATION_180` as the exact trigger pair.

### 3.3 Cover-Screen System Package & Window Architecture Map `[Verified]`

Empirically tested on `SM-F731B` by injecting orientation-only hooks cumulatively across all 5 cover-related system packages (with `android`/`system_server` excluded):

| Package | Actual Role on `displayId=1` | Owns Cover `Activity`? | Rotates on `Activity` Orientation Hook? | Risk Level |
|---|---|---|---|---|
| `com.samsung.android.multistar` | `AppsLauncherWidgetProvider` (`RemoteViews` hosted inside `SubHomeActivity`); manages `coverWidgetList*` settings | **No** | No | Low |
| `com.samsung.android.app.aodservice` | Cover clock & lock widgets (`MultipleWidget`, `LockContentProvider`) | **No** | No | Low–Medium |
| `com.samsung.android.wallpaper.live` | Interactive cover wallpapers (`SprWallpaper\|FoldInteractive`) | **No** | No | Medium |
| `com.sec.android.app.launcher` | `HoneySpace` (`ExtraDisplaySource`, `recents_animation_input_consumer`) | **No** (cover home is *not* HoneySpace) | No | Medium–High |
| **`com.android.systemui`** | Entire cover shell: `SubHomeActivity` (`BASE_APPLICATION`, `SCREEN_ORIENTATION_NOSENSOR`), `SubLauncherWindow` (`APPLICATION_PANEL`), `SubScreenQuickPanel` (`ty=2415 NOTIFICATION_SHADE_WIDGET`), `NavigationBar1`, `ScreenDecorOverlayCover` (`ty=NAVIGATION_BAR_PANEL`), `ImageWallpaper` | **Yes (`SubHomeActivity`)** | **Yes (`SubHomeActivity` rotates 360°: `5 → 10`)**, *but `SubScreenQuickPanel` does NOT* | **High** (crash restarts SystemUI) |

**Why `SubScreenQuickPanel` (cover notification shade) refuses to rotate even when `SystemUI` is hooked `[Verified]`:**
- There is no separate Quick Panel package; `SubScreenQuickPanel` (`ty=2415 NOTIFICATION_SHADE_WIDGET`) lives inside `com.android.systemui`.
- It is attached directly via `WindowManager.addView` (not an `Activity`) with hardcoded `or=SCREEN_ORIENTATION_PORTRAIT` in `WindowManager.LayoutParams`, plus custom touch-region checks (`QuickPanelTouchArea` / `SubLauncherPayNotifier`) inside `SystemUI`.

---

## 4. Per-App Scaling (`smallestWidthDp` / `densityDpi`) & Live Fold Transitions

Implementing per-app `smallestWidthDp` scaling strictly in App Scope (without global `wm density -d 1` or `system_server` hooks) requires solving four subtle Android + One UI mechanics.

### 4.1 Rotation-Invariant DPI Formula & `appBounds` Validation `[Verified]`

An early prototype computed `densityDpi` from `appBounds` instead of full `windowConfiguration.getBounds()`. During a single 10-second rotation sequence in Telegram (`targetSw=500dp`, per-orientation Remove/Black Bar), `ScaleHelper` recalculated DPI from **five different rectangles within the same millisecond**:
- `bounds=748x654` (physical display `ResourcesImpl`) → `340 → 209 dpi`
- `bounds=1282x1000` (`ROTATION_180` reduced `appBounds`) → `480 → 320 dpi`
- `bounds=1055x1227` (`ROTATION_270` reduced `appBounds`) → `480 → 338 dpi`
- `bounds=1121x1227` and `1282x1121` → `480 → 359 dpi`

This caused Telegram's chat list to shrink by exactly **`0.75x`** (`kc3`: `211 → 159 px`, `pb`: `66 → 50 px`, `kg3` top: `-144 → -108 px`) while its bottom bar (`nv0`: `228 px`) stayed at `1.0x`.

**Verified invariant calculation (`ScaleHelper.buildScaledConfigurationForImpl`):**
1. Extract `fullBounds` strictly from `windowConfiguration.getBounds()` (fallback: `getMaxBounds()`, then `getAppBounds()`).
2. Validate `appBounds` against the **same** `Configuration`: accept `appBounds` only if both width and height lie within **`70%..100%`** of `fullBounds` (preventing transient mixed physical/`CompatSandbox` pairs during transitions); otherwise use `fullBounds`.
3. Compute `densityDpi` strictly from `shortPx = min(fullBounds.width(), fullBounds.height())`:
   - `newDpi = clamp(round(shortPx * 160f / targetSwDp), 120, 960)`
   - `newWidthDp = max(1, round(layoutBounds.width() * 160f / newDpi))`
   - `newHeightDp = max(1, round(layoutBounds.height() * 160f / newDpi))`
   - `newSwDp = max(1, round(shortPx * 160f / newDpi))`
4. Update `Configuration.screenLayout` size mask (`>= 600 -> SCREENLAYOUT_SIZE_LARGE`, `>= 320 -> SCREENLAYOUT_SIZE_NORMAL`, else `SCREENLAYOUT_SIZE_SMALL`) so responsive/two-pane layouts (e.g., `AIDA64`) activate naturally.

### 4.2 Tracking `ResourcesImpl → displayId` & Multi-Bucket `Display.getMetrics` Isolation `[Verified]`

Inside a single app process on One UI, **multiple `ResourcesImpl` objects coexist for `displayId=1`**: one holding physical cover dimensions (`748x720`, `340dpi`) and another holding `CompatSandbox` dimensions (`1282x1234`, `480dpi`).

- **Mapping `ResourcesImpl → displayId`:** Hook `android.app.ResourcesManager.createResourcesImpl` and `findOrCreateResourcesImplForKeyLocked` (`hookAllMethods`) to push `ResourcesKey.mDisplayId` onto a `ThreadLocal<Int?>` stack and bind `implToDisplayId[resourcesImpl] = displayId` in `afterHookedMethod`. Also sync early in `Activity.attach` (via `hookAllMethods`, since its parameter list varies across Android/OEM builds, with fallback `activity.baseContext?.display`) and in `Activity.onCreate` `beforeHookedMethod` so dimensions read during `onCreate` already see the scaled density.
- **Two-phase `ResourcesImpl.updateConfiguration` hook:**
  - `beforeHookedMethod`: substitute the scaled `Configuration` (saving unscaled `BaselineSpec` on fresh system configs for `d1 → d0` restore).
  - `afterHookedMethod`: explicitly synchronize `ResourcesImpl.mMetrics` (`densityDpi`, `density = targetDpi / 160f`, `scaledDensity = density * fontScale`, `xdpi`, `ydpi`), because OEM ROMs can leave `mMetrics` out of sync with `mConfiguration.densityDpi`.
- **Multi-bucket `Display.getMetrics` / `getRealMetrics` isolation:** Apps like `Chrome` and `Telegram` read density straight from `Display.getMetrics`/`getRealMetrics`. Caching a single `targetDpi` per `displayId` causes the physical `748px` `ResourcesImpl` (`209 dpi`) and the sandboxed `1282px` `ResourcesImpl` (`395 dpi`) to overwrite each other! Instead, store `DisplayScaleEntry(fullShortPx, fullLongPx, targetDpi)` buckets per `displayId` (deduplicated within `±24 px` of `fullLongPx`), match `outMetrics`'s long side to the nearest bucket within `max(32 px, 25%)` tolerance (falling back to `round(min(w, h) * 160 / targetSwDp)` if no bucket exists yet), and preserve existing `fontScale` (`scaledDensity / density`, clamped to `0.5..3.0`). Pixel dimensions (`widthPixels`, `heightPixels`) and touch coordinates are never modified.

### 4.3 Live Fold/Unfold Transitions (`d1 ↔ d0`) & App-Side Density Caching `[Verified]`

Testing live `d1 → d0` and `d0 → d1` transitions in Telegram (same PID & `Activity` instance preserved across fold/unfold) exposed a critical limitation of `ResourcesImpl`-only scaling:

| State (`org.telegram.messenger`, `targetSw=500dp`) | `mLastConfigurationFromResources` | Bottom Bar `nv0` | Chat Row `kc3` | Badge `pb` | Actual Visual Density |
|---|---|---|---|---|---|
| `STATE_1` (Cold start on `d1`) | `395dpi`, `sw500dp` | `188 px` | `174 px` | `55x55` | Scaled (`395dpi`) |
| `STATE_2` (Unfolded `d1 → d0`, same PID) | `480dpi`, `sw360dp` (restored!) | **`188 px` (STALE!)** | `211 px` | `66x66` | Mixed (`nv0` stuck at `395dpi` = `0.8246x` of `228 px`) |
| `STATE_3` (Cold start on `d0`) | `480dpi`, `sw360dp` | `228 px` | `211 px` | `66x66` | Stock (`480dpi`) |
| `STATE_4` (Folded `d0 → d1`, same PID) | `395dpi`, `sw500dp` (applied!) | **`228 px` (STALE!)** | **`211 px` (STALE!)** | **`66x66` (STALE!)** | **Completely unscaled (`480dpi`)!** |

**Root cause:** Even when `ScaleHelper` cleanly updated `Activity`'s `ResourcesImpl` (`mLastConfigurationFromResources = 395dpi`) and mutated `newConfig` in `Activity.onConfigurationChanged`, Telegram caches `AndroidUtilities.density` (often initialized from `Application.getResources()`) and precomputed `dp()` view heights across live configuration changes without recreating its `Activity`.

**Dual mitigation (`ScaleHelper.kt`):**
1. **`Application.getResources()` mirroring:** Whenever a scaled `Activity` is active on an internal cover display, mirror its `AppliedSpec` onto `activity.application.resources` (tracked in separate `appBaselines` / `appMirroredSpec` maps), and immediately restore `Application` resources upon entering `displayId == 0` or disabling scaling.
2. **One-shot `Activity.recreate()` strictly on display crossing (`d1 ↔ d0`):** Record `activityInitialCoverState[activity]` at creation. Only when `initialIsCover != currentIsCover` **and** custom scaling is active on `d1` (or was previously applied before unfolding to `d0`), post a single `activity.recreate()` from `onStart`, `onResume`, `onWindowFocusChanged(true)`, or `onConfigurationChanged` (never from `attach`/`onCreate`, and never on rotations within the same display).

### 4.4 Process & Lifecycle Quirks Affecting Scaling & Prefs `[Verified]`

- **Secondary WebView package loads:** When an app using `WebView` (`Privacy Browser`, `Yandex Maps`, `VK`, `Pinterest`) initializes Chromium WebView, LSPosed invokes `handleLoadPackage` a **second time** inside the host process with `lpparam.packageName = "com.google.android.webview"` while `lpparam.processName == hostPkg`. If unfiltered, this overwrites process-wide `currentConfig` with WebView's default settings! Always skip `isWebViewPackage(pkgName) && processName != pkgName`.
- **Chromium `*_zygote` persistence:** `am force-stop com.android.chrome` kills the main browser and renderer processes, but `com.android.chrome_zygote` can remain alive across restarts. Verified harmless for `XSharedPreferences` reloads (`swDp=500 → 0` resets cleanly even with the old zygote PID alive).
- **Long-lived background processes after module update:** Processes that were never force-stopped after upgrading a module APK continue executing the **previous** module APK's classes in memory until killed. Always check the `Loading legacy module ...` APK path and PID in `modules_*.log` when verifying fixes.

---

## 5. Capability Boundaries: App Scope vs `system_server` / `SystemUI`

| Capability | Solvable in Pure App Scope? | Mechanism / Hard Boundary |
|---|---|---|
| Remove bottom/cutout bars without Immersive Mode (`0°/90°/180°/270°` folded) | **Yes** `[Verified]` | `Window` attributes + `View.dispatchApplyWindowInsets` / `getRootWindowInsets` sanitization. |
| Preserve 1-swipe Back/Home gestures & IME layout | **Yes** `[Verified]` | Keep `ime`, `statusBars`, `systemGestures`, `mandatorySystemGestures` untouched; never call `hide()`. |
| Expand `Dialog` / `PopupWindow` into freed cutout strip | **Yes** `[Verified]` | Clear `fitInsetsTypes` + guarded `getWindowVisibleDisplayFrame` / `getWindowDisplayFrame` expansion (`imeBottom == 0`). |
| Fullscreen HUD protection (`mpv`, `VLC`, `WPS PDF`) without breaking `Pinterest` | **Yes** `[Verified]` | Track `InsetsController.hide` / `setRequestedVisibleTypes` for `navigationBars` only. |
| AMOLED Black Bar + symmetrical rounded corners over Views, Dialogs, `ty=99`, `SurfaceView` / Vulkan | **Yes** `[Verified]` | `ViewRootImpl.performMeasure` pre-padding + `DecorView.overlay` + `gatherTransparentRegion` hook + `>= 85%` window filter. |
| Per-app 360° auto-rotation while folded (`CLOSED`) | **Yes** `[Verified]` | `SCREEN_ORIENTATION_FULL_SENSOR` + `setRequestedOrientation` hook (wakes `WindowOrientationListener`). |
| Per-app `smallestWidthDp` / `densityDpi` isolated to `displayId=1` | **Yes** `[Verified]` | `ResourcesManager` key tracking + `ResourcesImpl` + bucketed `Display.getMetrics` + `Application` mirroring + `d1 ↔ d0` `recreate()`. |
| Legacy `mAppBounds`-driven layouts (`Termux` `targetSdk=28`) | **Partial** `[Verified]` | `TermuxActivityRootView` ignores `WindowInsets` and reads `getWindowVisibleDisplayFrame` / `mAppBounds`; would require targeted display-frame expansion beyond `PopupWindow`. |
| Banking / anti-tamper apps (e.g., HCE SDK `ru.nspk.mir.hce.sdk.LibContentProvider`) | **No (Blocked by App)** `[Verified]` | Native anti-tamper library terminates process with `TerminateException` inside `ActivityThread.installContentProviders` solely upon Xposed/LSPlant injection, before `Activity.onCreate` ever runs. |
| Static rounded corners during `Activity` slide transitions | **No** `[Verified]` | App Scope overlays belong to each `DecorView` and slide with `DefaultTransitionHandler` (~460 ms); display-static masks require `SystemUI` (`ScreenDecorOverlayCover`). |
| Remove top `66 px` black bar in **`TENT (~60°) + ROTATION_180`** on One UI | **No (`system_server`)** `[Verified]` | `system_server` WMS forcibly overrides `cutoutMode` to `never` (`mOriginalLayoutInDisplayCutoutMode=3`) and shifts `Frames` to `[0,66][748,720]` + `Letterbox - top`. |
| Rotate cover notification shade (`SubScreenQuickPanel`) | **No (`SystemUI`)** `[Verified]` | Non-Activity window (`ty=2415`) inside `com.android.systemui` pinned to `or=SCREEN_ORIENTATION_PORTRAIT` with hardcoded gesture hit-test regions. |
| Rotate cover home screen (`SubHomeActivity`) | **Only in `SystemUI` Scope** `[Verified]` | Works technically (`5 → 10`), but requires hooking `com.android.systemui` (high instability risk; excluded by design in `NoCoverBar`). |
| Control `FlipLargeCoverScreenSizeCompatMode` enrollment | **No (`system_server` / MultiStar)** `[Verified]` | Driven by Samsung WMS reading MultiStar's `coverWidgetListIncludedUserId` / `multistar_setting_repository`. |

---

## 6. Anti-Patterns & Traps (What Does NOT Work & Why)

This catalogue documents every major trap encountered during development so neither human engineers nor AI agents repeat them:

1. **Calling `WindowInsetsController.hide(navigationBars())` or `SYSTEM_UI_FLAG_HIDE_NAVIGATION` / `IMMERSIVE*`**
   - *Why it fails:* Enters Immersive Mode; Back/Home gestures stop working on the first swipe (requiring an extra reveal swipe).
   - *Do instead:* Strip insets in `dispatchApplyWindowInsets` / `getRootWindowInsets` and keep system bars visible with `Color.TRANSPARENT`.

2. **Checking `displayId != 0` without verifying `Display.TYPE_INTERNAL`**
   - *Why it fails:* Breaks Samsung DeX, external HDMI monitors, Wi-Fi displays, and virtual displays.
   - *Do instead:* Always verify `Display.getType() == Display.TYPE_INTERNAL` (with `FLAG_PRESENTATION | FLAG_PRIVATE` fallback).

3. **Calling `window.setDecorFitsSystemWindows(false)` on third-party apps `[Verified]`**
   - *Why it fails:* On legacy `ActionBarOverlayLayout` apps (`org.billthefarmer.editor`), `android:id/content` jumps from `y=126` to `y=0` underneath `ActionBarContainer`, obscuring the UI. Even a conditional `skipDecorFits` heuristic flickered (`true → false → true`) and stuck permanently once `false` was called once.
   - *Do instead:* Never call or hook `setDecorFitsSystemWindows(false)`. Setting `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS` + `Color.TRANSPARENT` + stripping bottom `WindowInsets` handles both legacy and modern apps cleanly.

4. **Hardcoding `66 px`, `73 px`, `99 px`, `113 px`, `49 px`, or `84 px` `[Verified]`**
   - *Why it fails:* Every single one of those numbers occurred on the **exact same phone** (`SM-F731B`) depending on native mode vs `CompatSandbox` (`308`/`420`/`480 dpi`)! Other foldables (Razr, MIX Flip) have entirely different cutouts and corner radii.
   - *Do instead:* Measure dynamically from `WindowInsets.displayCutout` / `WindowMetrics` / `WindowInsets.getRoundedCorner` (falling back to scaled `Display` APIs).

5. **Relying on `LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER` alone for Black Bar mode `[Verified]`**
   - *Why it fails:* On Android 15–16 (`targetSdk >= 35`, `pfl=100088c0`), WMS ignores `NEVER` and keeps full-bleed `always` frames (`748x720`), leaving games (`PPSSPP`, `Magic Survival`) rendering under the cameras.
   - *Do instead:* Combine `NEVER` + clearing `FLAG_LAYOUT_NO_LIMITS` with dynamic `uncoveredCutout` measurement, `android.R.id.content` padding (`pad = uncovered - already`), and `BlackBarOverlayDrawable` (`scrim = uncovered`).

6. **Blindly padding `android.R.id.content` without subtracting WMS clipping, pre-inset content, or applied `WindowInsets` `[Verified]`**
   - *Why it fails:* Produces `132 px` (`Chrome`) and `198 px` (`AIDA64`, `ZArchiver`) double black bars, or misplaces rounded corners at `y=1234` instead of `y=1121` when `content` is pre-inset (`WPS Office`).
   - *Do instead:* Subtract `winGap` from `rawCutout`, decouple `pad = uncovered - already` from `scrim = uncovered`, and strip applied cutout amounts in `InsetsSanitizer.stripAppliedBlackBarInsets`.

7. **Adding/removing child `View`s inside `DecorView` during `OnLayoutChangeListener` `[Verified]`**
   - *Why it fails:* Causes a deterministic `NullPointerException` in `FrameLayout.layoutChildren(FrameLayout.java:297)` whenever WMS resizes the window mid-layout (crashed 7/10 test runs in `v1.1.0`).
   - *Do instead:* Render scrims and corner masks inside a `Drawable` added to `decorView.overlay` (`ViewOverlay`).

8. **Using `DecorView.overlay` over `SurfaceView` without hooking `gatherTransparentRegion` `[Verified]`**
   - *Why it fails:* `ViewGroup.gatherTransparentRegion()` skips `mOverlay`, so `SurfaceFlinger` discards overlay pixels falling inside `SurfaceView`'s `transparentRegionHint`.
   - *Do instead:* Hook `ViewGroup.gatherTransparentRegion` and `DecorView.gatherTransparentRegion`, subtract scrim + corner bounding rects with `Region.Op.DIFFERENCE`, and call `requestTransparentRegion()`.

9. **Applying Black Bar padding only after first layout / `dispatchApplyWindowInsets` `[Verified]`**
   - *Why it fails:* On Vulkan/`SurfaceView` apps (`PPSSPP`), `NativeSurfaceView` allocates its swapchain at full `1282x1234` before padding arrives 13 ms later; the subsequent in-place `surfaceChanged(1282, 1121)` fails to rebuild the swapchain, causing `scaleY=0.5299`, a `126 px` double bar, and `+10.1%` touch offset.
   - *Do instead:* Apply padding synchronously inside `ViewRootImpl.performMeasure(int, int)` for `EXACTLY` MeasureSpecs before child measurement.

10. **Detecting fullscreen via `FLAG_FULLSCREEN` / `statusBars` or `visibleNavBottom == 0` alone `[Verified]`**
    - *Why it fails:* `FLAG_FULLSCREEN` breaks `Pinterest` (hides only `statusBars` while `navigationBars` stays visible); `visibleNavBottom == 0` misses paused `mpv` HUD (`visible=true`, `bhv=2`) and false-fires during Home swipe transitions (`SubLauncherWindow` hides `navigationBars` globally).
    - *Do instead:* Hook `InsetsController.hide` & `setRequestedVisibleTypes` strictly for `WindowInsets.Type.navigationBars()` + check transient behavior / legacy nav-hide flags.

11. **Fixing `PopupWindow` clipping only in `WindowManagerImpl.addView` `[Verified]`**
    - *Why it fails:* `PopupWindow` computes its height and position via `View.getWindowVisibleDisplayFrame` *before* `addView`.
    - *Do instead:* Expand `getWindowVisibleDisplayFrame` / `getWindowDisplayFrame` inside a `ThreadLocal` scope wrapping `PopupWindow`'s measure/show methods, strictly when `imeBottom == 0`.

12. **Computing custom `densityDpi` from `appBounds` or caching one DPI per `displayId` `[Verified]`**
    - *Why it fails:* `appBounds` changes across rotations and bar modes, and physical (`748px`) vs `CompatSandbox` (`1282px`) `ResourcesImpl` instances fire in the same millisecond—corrupting `Display.getMetrics` and causing `0.75x` UI drift.
    - *Do instead:* Compute from full `windowConfiguration.getBounds()`, validate `appBounds` (`70%..100%` of `fullBounds`), and bucket `Display.getMetrics` by `(displayId, fullLongPx)`.

13. **Updating only `Activity`'s `ResourcesImpl` on `d1 ↔ d0` transitions `[Verified]`**
    - *Why it fails:* Apps like Telegram cache `AndroidUtilities.density` / `dp()` sizes across `onConfigurationChanged` without recreating `Activity`, leaving stale scale in both fold directions.
    - *Do instead:* Mirror active cover DPI onto `Application.getResources()` (restoring on `d0`) and trigger a one-shot `Activity.recreate()` strictly when crossing `d1 ↔ d0`.

14. **Not filtering secondary `com.google.android.webview` loads in `handleLoadPackage` `[Verified]`**
    - *Why it fails:* Loading WebView inside another app triggers `handleLoadPackage` with `packageName = com.google.android.webview` and `processName = hostApp`, clobbering the host app's `AppConfig`.
    - *Do instead:* Return early when `isWebViewPackage(pkgName) && processName != pkgName`.

15. **Hooking hidden framework methods with brittle exact signatures (`findAndHookMethod`)**
    - *Why it fails:* Methods like `Activity.attach`, `ResourcesManager.createResourcesImpl`, `ResourcesImpl.updateConfiguration`, `InsetsController.setRequestedVisibleTypes`, and `WindowManagerGlobal.addView` change parameter lists across Android 11–16 and OEM skins.
    - *Do instead:* Use `XposedBridge.hookAllMethods`, inspect `param.args` by runtime type, and wrap every hook/reflection call in `runCatching`.

16. **Blaming your hook code when a banking app crashes at startup `[Verified]`**
    - *Why it fails:* Banking/payment SDKs (e.g., `ru.nspk.mir.hce.sdk.LibContentProvider` + native integrity checks) abort inside `ActivityThread.installContentProviders` upon detecting Xposed/LSPlant injection before any `Activity` or UI hook executes.
    - *Do instead:* Document clearly that banking/anti-tamper apps must stay out of module scope.

---

## 7. Real-Device Diagnostics Playbook (ADB / `dumpsys` / `SurfaceFlinger`)

A compact field guide to the exact ADB commands that produce ground truth on flip cover screens—and the common ADB traps to avoid.

### 7.1 High-Signal Commands & What to Inspect

| Diagnostic Goal | Exact Command | High-Signal Fields to Check |
|---|---|---|
| **Map logical → physical display IDs** | `adb shell dumpsys SurfaceFlinger --display-id` | Physical display ID (64-bit integer), HWC display index (e.g., `0` vs `3`), port (`131` vs `132`). Required for cover `screencap -d`. |
| **Capture cover screen screenshot** | `adb shell screencap -d <physicalDisplayId> -p /sdcard/cover.png` | **Trap:** Plain `screencap -p` captures `displayId=0` (usually OFF/black when folded). Always pass `-d <physicalId>`. |
| **Display geometry, cutout, corners, rotation state** | `adb shell dumpsys window displays` | Under `Display: mDisplayId=1`: `init=`, `app=`, `initCutout`, `initRoundedCorners`, `mDecorInsetsInfo`, `DisplayRotation` (`mRotation`, `mCurrentAppOrientation`, `mUserRotationMode`, `mSupportAutoRotation`, `mFixedToUserRotation`, `WindowOrientationListener.mEnabled`), `RotationHistory`. |
| **All windows, Z-order, cutout mode, `CompatSandbox`** | `adb shell dumpsys window windows` | Filter `mDisplayId=1`: `ty=`, `layoutInDisplayCutoutMode`, `mOriginalLayoutInDisplayCutoutMode`, `fl`, `pfl` (`0x800` edge-to-edge bit), `vsysui`, `bhv`, `fitTypes`, `fitSides`, `mCompatSandboxFlags`, `mCompatSandboxScale`, `mCompatFrame`, `Frames`, `mGlobalScale`, `Requested non-default-visibility types`. |
| **View Hierarchy, `InsetsState`, live `Resources` config** | `adb shell dumpsys activity <pkg>/<activity>` | `PhoneWindow` (`mNavigationBarColor`, `forced`), `InsetsState` (`mDisplayFrame`, `mDisplayCutout`, `mRoundedCorners`, `InsetsSource` frames/visibility), `mCurrentConfig` (from `mAppBounds`) vs **`mLastConfigurationFromResources`** (proves hooked `ResourcesImpl` DPI!), `View Hierarchy` bounds. |
| **SurfaceFlinger layers, swapchain & transparent holes** | `adb shell dumpsys SurfaceFlinger` | `HWC layers` (Z-order, `Disp Frame`, `Source Crop`), `LayerFE` (`geomBufferSize`, `geomLayerBounds`, `geomLayerTransform`, `transparentRegionHint`), `Output Layer` (`visibleNonTransparentRegion`, `displayFrame`, `sourceCrop`). |
| **Touch coordinate mapping vs visual scaling** | `adb shell dumpsys input` | Under `Display: 1`: compare `PpssppActivity` / target window `frame`, `touchableRegion`, `globalScale`, `transform` against `SurfaceFlinger` `geomLayerTransform`. Any mismatch (`scaleX != scaleY` or `SF != 1/Input`) proves touch offset! |
| **Hinge / Tent state** | `adb shell dumpsys device_state` | `mCommittedState`, `mBaseState` (`0 (CLOSED)` vs `1 (TENT)`), `mLidOpen`. |
| **MultiStar `CompatSandbox` enrollment** | `adb shell settings get secure multistar_setting_json_repository` | Check `coverWidgetList` vs **`coverWidgetListIncludedUserId`** (and `settings get secure multistar_setting_repository`). Missing `<pkg>,0` explains native `340dpi` `+21.4%` scaling. |
| **Reproducible cold start on cover screen** | `adb shell am force-stop <pkg>` then `adb shell am start --display 1 -W -n <pkg>/<activity>` | Confirm `LaunchState: COLD` and verify new PID in module logs. |
| **Xposed/LSPosed module logs & crashes** | `adb shell su -c "ls -t /data/adb/lspd/log/modules_*.log"` & `adb shell logcat -b crash -d` | Check `Loading legacy module ... base.apk` + PID to ensure the target process is not running a stale pre-upgrade APK in memory. |

### 7.2 Diagnostic Traps That Waste Hours `[Verified]`

1. **`dumpsys activity top` frequently times out (10 s limit) on devices with many background tasks.**
   - Always resolve the focused component from `dumpsys window windows` (or `dumpsys activity activities`) first, then run targeted `adb shell dumpsys activity <pkg>/<activity>`.
2. **`mFullConfiguration` / `mCurrentConfig` do NOT show App-Scope `ResourcesImpl` DPI overrides.**
   - `dumpsys window windows` (`mFullConfiguration`) and `mCurrentConfig` report the system WMS config (`480dpi` / `340dpi`). To verify an App-Scope `densityDpi` / `smallestWidthDp` hook, inspect **`mLastConfigurationFromResources`** in `dumpsys activity <pkg>/<activity>` AND measure actual child `View` pixel heights in `View Hierarchy` (a hook can update `mLastConfigurationFromResources` while an app with cached density still renders at the old pixel heights!).
3. **A clean `View Hierarchy` does NOT guarantee clean on-screen rendering on `SurfaceView` apps.**
   - `NativeSurfaceView` can report `0,0-1282,1121` in `View Hierarchy` while its BLAST `SurfaceView` layer in `SurfaceFlinger` is stuck on a `1282x1234` or `1234x1282` buffer with skewed `geomLayerTransform`. Always verify `SurfaceView` fixes in `dumpsys SurfaceFlinger` (`LayerFE` + `Output Layer`) and pixel-check a `-d <physicalId>` `screencap`.
4. **HWC `displayFrame` / `sourceCrop` axes appear rotated 90° in `dumpsys SurfaceFlinger`.**
   - Because the Z Flip 5 cover panel's physical `installOrientation=ROTATION_90`, HWC scanout coordinates are `720x748` rather than `748x720`: the logical bottom `66 px` cutout strip appears at `displayFrame=[0 0 66 748]`, while the safe `748x654` viewport appears at `displayFrame=[66 0 720 748]`. Always compare against `visibleRegion` / `visibleNonTransparentRegion` (which are reported in logical display orientation).
5. **LSPosed `xposedsharedprefs` storage path.**
   - With `<meta-data android:name="xposedsharedprefs" android:value="true" />` and `MODE_WORLD_READABLE`, LSPosed/Vector stores module XML files under `/data/misc/<random-uuid>/prefs/<module_pkg>/` (SELinux context `u:object_r:xposed_data:s0`), **not** `/data/user/0/<module_pkg>/shared_prefs/`. Uninstalling an old package ID does not remove its directory under `/data/misc/<random-uuid>/prefs/`.
6. **PowerShell `logcat -T` timestamp quoting & ring-buffer eviction.**
   - Samsung devices emit heavy `logcat` chatter that rotates the main ring buffer within seconds. Capture `modules_*.log` line counts before and after each test (`wc -l`) to slice exact module traces without loss, and save `logcat -d` immediately after the triggering event.
