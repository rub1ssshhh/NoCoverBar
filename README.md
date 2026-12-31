<div align="center">

# NoCoverBar

**Unlock the full cover screen (Flex Window) on flip phones — camera cutout control, 360° auto-rotation, and per-app `dp` scaling with zero system modifications.**

[![Release](https://img.shields.io/github/v/release/rub1ssshhh/NoCoverBar?style=flat-square&label=Release)](https://github.com/rub1ssshhh/NoCoverBar/releases/latest)
[![Android](https://img.shields.io/badge/Android-11%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](#requirements)
[![Xposed](https://img.shields.io/badge/LSPosed-Per--App%20Only-6E5494?style=flat-square)](#installation)
[![Languages](https://img.shields.io/badge/UI-EN%20%7C%20RU%20%7C%20%E4%B8%AD%E6%96%87-blue?style=flat-square)](#)

**English** | [Русский](README_RU.md) | [简体中文](README_ZH.md)

<br>

<table>
  <tr>
    <td align="center" width="33%">
      <img src="docs/images/hero_stock.webp" width="255" alt="Stock Chrome on Galaxy Z Flip 5 cover screen"><br>
      <sub><b>Stock</b> — wasted bottom bar space</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/images/hero_remove_bar.webp" width="255" alt="Chrome in Remove bar mode"><br>
      <sub><b>Remove bar</b> — full edge-to-edge</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/images/hero_black_bar.webp" width="255" alt="Chrome in Black bar mode with rounded corners"><br>
      <sub><b>Black bar</b> — pure #000000 & rounded corners</sub>
    </td>
  </tr>
</table>

</div>

---

## Why NoCoverBar?

Flip cover screens are small enough already — default bottom bars, camera cutouts eating game HUDs, locked orientation, and oversized UI waste half the display. **NoCoverBar** fixes all of that per app without touching Android system components:

- **No Immersive Mode compromises:** In *Remove bar* mode, Back and Home gestures still trigger on the first swipe, and the soft keyboard stays properly aligned without covering input fields.
- **AMOLED-safe Black Bar with native-looking corners:** Fills the camera strip with pure `#000000` and optionally rounds the inner corners to match your physical display radius — works cleanly from the first frame even over `SurfaceView` / Vulkan games like `PPSSPP`.
- **Fine-grained Remove Bar controls:** Expand dropdown menus and popups into the freed area, or automatically keep toolbars clear of the lenses in fullscreen video players, games, and PDF viewers.
- **360° Auto-Rotate & Per-Orientation Modes:** Rotate any chosen app to all 4 orientations even with the hinge fully closed, and switch bar modes automatically per angle (`0° / 90° / 180° / 270°`). Unfolding to the main screen instantly restores normal behavior.
- **Per-App Smallest Width (`dp`):** Fit dramatically more content (even unlocking two-pane layouts) on the tiny outer display — or scale controls up for easier tapping. Automatically resets when you unfold.
- **Zero battery drain & zero bootloop risk:** Runs strictly inside the apps you choose. No background services, no `System Framework` or `SystemUI` patches, and no reboots needed.

---

## Modes & Features

### Bar & Cutout Control
Choose how each app handles the camera cutout area — globally or **independently for `0°`, `90°`, `180°`, and `270°`**:

| Mode | What it does | Best for |
| :--- | :--- | :--- |
| **Remove bar** | Extends app content into the camera cutout area and removes the bottom bar while keeping gestures and keyboard intact. | Browsers, messengers, file managers, feeds, maps, music players. |
| **Black bar** | Constrains UI strictly to the cutout-safe area, paints the camera strip pure black (`#000000`), and optionally adds symmetrical rounded inner corners. | Games (`PPSSPP`, `Magic Survival`) and apps with buttons pinned right against the cameras. |
| **System default** | Leaves the bar and cutout completely untouched. | Apps where you only want **Auto-rotate (360°)** or custom **`dp` scaling**. |
| **Per orientation** | Switches automatically between *Remove bar*, *Black bar*, and *System default* as you rotate the phone (`0° / 90° / 180° / 270°`). | Apps where you want full screen in `0°` / `180°` and a clean black bar in `90°` / `270°`. |

> **Smart defaults:** Symmetrical rounded corners in *Black bar* mode are enabled automatically on **Galaxy Z Flip 5 (`SM-F731*`)**, **Z Flip 6 (`SM-F741*`)**, and **Z Flip 7 FE (`SM-F761*`)**, and default to off on other devices (always toggleable manually).

#### Black Bar over Vulkan / `SurfaceView` Games
In games that render full-bleed graphics (`PPSSPP`, Unity, Vulkan/OpenGL), touch controls and HUD elements easily get swallowed by the physical lenses. **Black bar** shifts the entire viewport and touch input cleanly above the cameras with smooth rounded corners:

<div align="center">
  <table>
    <tr>
      <td align="center" width="50%">
        <img src="docs/images/ppsspp_before.webp" width="280" alt="PPSSPP before NoCoverBar — controls covered by cameras"><br>
        <sub><b>Before (`PPSSPP`)</b> — bottom buttons & boost gauge cut off by lenses</sub>
      </td>
      <td align="center" width="50%">
        <img src="docs/images/ppsspp_black_bar.webp" width="280" alt="PPSSPP with Black bar and rounded corners"><br>
        <sub><b>Black bar + rounded corners</b> — clean corners, full HUD & accurate touch</sub>
      </td>
    </tr>
  </table>
</div>

#### Fine-Tuning for *Remove bar* Mode
Two optional toggles let you tailor *Remove bar* to tricky apps without sacrificing edge-to-edge layout:

- **Expand popups and menus:** Removes the bottom gap under dropdown menus, dialogs, and context popups (`ZArchiver`).
- **Keep buttons clear in videos, games, and PDFs:** Automatically preserves camera clearance when an app enters fullscreen mode (`mpv`, `VLC`, PDF view in `WPS Office`) so bottom toolbars don't hide behind the lenses.

<div align="center">
  <table>
    <tr>
      <td align="center" width="50%">
        <img src="docs/images/popups_off.webp" width="270" alt="ZArchiver popup with Expand popups off"><br>
        <sub><b>Expand popups: Off (`ZArchiver`)</b> — bottom gap under menu</sub>
      </td>
      <td align="center" width="50%">
        <img src="docs/images/popups_on.webp" width="270" alt="ZArchiver popup with Expand popups on"><br>
        <sub><b>Expand popups: On (`ZArchiver`)</b> — menu extends to the bottom edge</sub>
      </td>
    </tr>
    <tr>
      <td align="center" width="50%">
        <img src="docs/images/fullscreen_off.webp" width="270" alt="WPS Office PDF toolbar hidden behind cameras"><br>
        <sub><b>Fullscreen protection: Off (`WPS Office`)</b> — toolbar hidden under cameras</sub>
      </td>
      <td align="center" width="50%">
        <img src="docs/images/fullscreen_on.webp" width="270" alt="WPS Office PDF toolbar clear above camera strip"><br>
        <sub><b>Fullscreen protection: On (`WPS Office`)</b> — toolbar kept clear of lenses</sub>
      </td>
    </tr>
  </table>
</div>

---

### 360° Auto-Rotate & Per-Orientation Modes
Enable **Auto-rotate (360°)** to rotate any chosen app to `0°`, `90°`, `180°`, and `270°` even while the phone is completely folded. Combine it with **Per orientation** to automatically apply *Black bar* on angles where the cameras block content and *Remove bar* where you want maximum screen area:

<div align="center">
  <table>
    <tr>
      <td align="center" width="50%">
        <img src="docs/images/rotate_90_black_bar.webp" width="310" alt="AIDA64 rotated 90 degrees with Black bar"><br>
        <sub><b>Rotated 90° — Black bar</b> — clean rounded frame away from side lenses</sub>
      </td>
      <td align="center" width="50%">
        <img src="docs/images/rotate_270_remove_bar.webp" width="310" alt="AIDA64 rotated 270 degrees with Remove bar"><br>
        <sub><b>Rotated 270° — Remove bar</b> — full 360° rotation while folded</sub>
      </td>
    </tr>
  </table>
</div>

---

### Per-App Smallest Width (`dp`)
Adjust the **Smallest width (`200–960 dp`)** individually for any app on the cover screen — just like Android's Developer Options, except strictly isolated to the outer display:
- **Lower value** = larger text and easier-to-tap controls.
- **Higher value** = smaller UI, fitting far more information (and even unlocking tablet-style two-pane layouts in apps like `AIDA64`).
- Works cleanly for both native apps (like Chrome) and scaled/sandboxed apps, and automatically resets to stock scaling the moment you unfold.

<div align="center">
  <table>
    <tr>
      <td align="center" width="33%">
        <img src="docs/images/scale_large_ui.webp" width="255" alt="AIDA64 with low dp scaling (larger UI)"><br>
        <sub><b>Lower `dp`</b> — oversized, easy-to-read UI</sub>
      </td>
      <td align="center" width="33%">
        <img src="docs/images/scale_stock.webp" width="255" alt="AIDA64 with stock cover screen scaling"><br>
        <sub><b>Stock scale</b> — default cover layout</sub>
      </td>
      <td align="center" width="33%">
        <img src="docs/images/scale_compact_ui.webp" width="255" alt="AIDA64 with high dp scaling (two-pane layout)"><br>
        <sub><b>Higher `dp`</b> — compact two-pane layout</sub>
      </td>
    </tr>
  </table>
</div>

---

### Native, Cover-Friendly UI
Built purely with the native Android Framework (zero heavy UI libraries). Configured apps appear pinned at the top with concise status badges, and every app gets one compact settings card with a master pause switch (preserving all settings), `(i)` mode explanations, a quick Force Stop prompt, and **English / Русский / 简体中文** localization:

<div align="center">
  <table>
    <tr>
      <td align="center" valign="bottom" width="40%">
        <img src="docs/images/ui_app_list.webp" width="250" alt="NoCoverBar app list on cover screen"><br>
        <sub><b>Cover-screen app list</b><br>Active badges at a glance</sub>
      </td>
      <td align="center" valign="bottom" width="30%">
        <img src="docs/images/ui_app_card.webp" width="175" alt="NoCoverBar per-app settings card"><br>
        <sub><b>Per-app card</b><br>All controls in one view</sub>
      </td>
      <td align="center" valign="bottom" width="30%">
        <img src="docs/images/ui_per_orientation.webp" width="175" alt="NoCoverBar per-orientation mode settings"><br>
        <sub><b>Per-orientation setup</b><br>0° / 90° / 180° / 270°</sub>
      </td>
    </tr>
  </table>
</div>

---

## Requirements

- **Android 11+** (Android 12+ recommended for native display corner radius detection; tested on **Samsung Galaxy Z Flip 5**, Android 16 / One UI 8.0)
- **LSPosed** (or any compatible Xposed manager such as Vector)

---

## Installation

1. Download the latest APK from [GitHub Releases](https://github.com/rub1ssshhh/NoCoverBar/releases/latest) and install it.
2. Open your **LSPosed** manager, enable **NoCoverBar**, and **check only the apps you want to customize**.
   > **Important:** Do **not** select *System Framework* (`android`) or *SystemUI* — NoCoverBar works entirely inside individual apps and requires no reboot. Also avoid selecting banking or anti-tamper apps.
3. Open **NoCoverBar**, tap an app, and pick your bar mode, auto-rotation, or `dp` width.
4. **Force-stop** the target app (NoCoverBar will prompt you automatically after changes — using root if available, or opening App Info as a fallback) and launch it on the cover screen.

---

## FAQ & Notes

<details>
<summary><b>Will NoCoverBar affect my inner (main) display, DeX, or external monitors?</b></summary>

No. Bar modes, 360° auto-rotation, and custom `dp` scaling apply strictly to built-in cover displays (`Display.TYPE_INTERNAL` with `displayId != 0`). When you unfold the phone or connect to DeX / HDMI, everything automatically uses stock behavior.
</details>

<details>
<summary><b>Why is there still a top black bar at 180° when the phone is half-open (~60° Tent mode) on One UI?</b></summary>

On Samsung One UI, the system itself enforces a top cutout crop (`66 px`) whenever the hinge is in **Tent mode (~60°)** and rotated to **180°** (cameras on top). Because NoCoverBar intentionally avoids patching `System Framework`, it cannot override that specific system restriction. When the phone is **fully folded**, all 4 orientations (including `180°`) work edge-to-edge cleanly.
</details>

<details>
<summary><b>What if an app has fixed bottom buttons that slide under the camera lenses?</b></summary>

Switch that app from *Remove bar* to **Black bar** mode (or use **Per orientation** to enable *Black bar* only on angles where the cameras interfere).
</details>

<details>
<summary><b>Building from source & technical specification</b></summary>

```bash
./gradlew assembleDebug
```

For developers, Xposed module authors, and AI coding agents, see [`docs/SPEC.md`](docs/SPEC.md) for the module specification and [`docs/COVER_SCREEN_INTERNALS.md`](docs/COVER_SCREEN_INTERNALS.md) for the empirical technical reference on Android 11–16 & One UI cover screen internals.
</details>

---

## License

Released under the [MIT License](LICENSE).

---
<sub>Built with AI coding assistance (Gemini Neon) and iteratively tested on a real Samsung Galaxy Z Flip 5.</sub>
