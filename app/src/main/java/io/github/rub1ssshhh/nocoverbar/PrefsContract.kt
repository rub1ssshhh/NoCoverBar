package io.github.rub1ssshhh.nocoverbar

import android.content.SharedPreferences

/**
 * Shared preferences contract and configuration model shared between SettingsActivity and HookEntry.
 */
object PrefsContract {
    const val PREFS_NAME = "nocoverbar_prefs"
    const val KEY_DEBUG_LOGS = "global_debug_logs"

    const val UI_PREFS_NAME = "nocoverbar_ui_prefs"
    const val KEY_LANGUAGE = "ui_language"
    const val LANG_SYSTEM = "system"
    const val LANG_EN = "en"
    const val LANG_RU = "ru"
    const val LANG_ZH_CN = "zh-CN"

    const val MODE_REMOVE_BAR = 0
    const val MODE_BLACK_BAR = 1
    const val MODE_PAUSED = 2

    const val DEFAULT_ENABLED = true
    const val DEFAULT_MODE = MODE_REMOVE_BAR
    const val DEFAULT_DIALOGS = false
    const val DEFAULT_PRESERVE_FULLSCREEN = true
    val DEFAULT_BLACK_BAR_ROUNDED_CORNERS: Boolean = isDefaultRoundedCornerDevice()
    const val DEFAULT_AUTO_ROTATE = false
    const val DEFAULT_PER_ORIENTATION_MODES = false
    const val DEFAULT_SMALLEST_WIDTH_DP = 0 // 0 = system default
    const val MIN_SMALLEST_WIDTH_DP = 200
    const val MAX_SMALLEST_WIDTH_DP = 960
    const val DEFAULT_DEBUG_LOGS = false

    fun isDefaultRoundedCornerDevice(): Boolean {
        if (!android.os.Build.MANUFACTURER.equals("samsung", ignoreCase = true)) {
            return false
        }
        val model = android.os.Build.MODEL.orEmpty().uppercase(java.util.Locale.US)
        return model.startsWith("SM-F731") || // Galaxy Z Flip 5
            model.startsWith("SM-F741") ||    // Galaxy Z Flip 6
            model.startsWith("SM-F761")       // Galaxy Z Flip 7 FE
    }

    fun enabledKey(pkg: String): String = "app_${pkg}_enabled"

    fun modeKey(pkg: String): String = "app_${pkg}_mode"

    fun dialogsKey(pkg: String): String = "app_${pkg}_dialogs"

    fun preserveFullscreenKey(pkg: String): String = "app_${pkg}_preserve_fullscreen"

    fun blackBarRoundedCornersKey(pkg: String): String = "app_${pkg}_black_bar_rounded_corners"

    fun autoRotateKey(pkg: String): String = "app_${pkg}_auto_rotate"

    fun smallestWidthDpKey(pkg: String): String = "app_${pkg}_smallest_width_dp"

    // Preserve previous XML key name for seamless compatibility with v1.2.1:
    fun perOrientationModesKey(pkg: String): String = "app_${pkg}_per_rotation_modes"

    fun orientationModeKey(pkg: String, rotation: Int): String = "app_${pkg}_mode_rot_$rotation"

    private fun legacyOrientationKey(pkg: String): String = "app_${pkg}_orientation"

    // Legacy keys from v0.2.x kept for seamless migration and reset cleanup
    fun legacyBlackBarModeKey(pkg: String): String = "app_${pkg}_force_black_bar_mode"

    fun legacyKeepCutoutKey(pkg: String): String = "app_${pkg}_keep_cutout"

    fun defaultAppConfig(): AppConfig = AppConfig(
        enabled = DEFAULT_ENABLED,
        mode = DEFAULT_MODE,
        allowDialogsInCutout = DEFAULT_DIALOGS,
        preserveFullscreenCutout = DEFAULT_PRESERVE_FULLSCREEN,
        blackBarRoundedCorners = DEFAULT_BLACK_BAR_ROUNDED_CORNERS,
        autoRotate = DEFAULT_AUTO_ROTATE,
        perOrientationModes = DEFAULT_PER_ORIENTATION_MODES,
        modeRot0 = DEFAULT_MODE,
        modeRot90 = DEFAULT_MODE,
        modeRot180 = DEFAULT_MODE,
        modeRot270 = DEFAULT_MODE,
        smallestWidthDp = DEFAULT_SMALLEST_WIDTH_DP,
        debugLogs = DEFAULT_DEBUG_LOGS
    )

    fun readAppConfig(prefs: SharedPreferences?, pkg: String): AppConfig {
        if (prefs == null) return defaultAppConfig()
        val rawMode = prefs.getInt(modeKey(pkg), DEFAULT_MODE)
        val hasExplicitEnabled = prefs.contains(enabledKey(pkg))
        val enabled = if (hasExplicitEnabled) {
            prefs.getBoolean(enabledKey(pkg), DEFAULT_ENABLED)
        } else {
            rawMode != MODE_PAUSED
        }
        val normalizedMode = when {
            !hasExplicitEnabled && rawMode == MODE_PAUSED -> DEFAULT_MODE
            rawMode in MODE_REMOVE_BAR..MODE_PAUSED -> rawMode
            else -> DEFAULT_MODE
        }
        val autoRotate = if (prefs.contains(autoRotateKey(pkg))) {
            prefs.getBoolean(autoRotateKey(pkg), DEFAULT_AUTO_ROTATE)
        } else {
            prefs.getInt(legacyOrientationKey(pkg), 0) == 1
        }
        val perOrientationModes = prefs.getBoolean(
            perOrientationModesKey(pkg),
            DEFAULT_PER_ORIENTATION_MODES
        )
        val modeRot0 = prefs.getInt(orientationModeKey(pkg, 0), normalizedMode)
            .takeIf { it in MODE_REMOVE_BAR..MODE_PAUSED } ?: normalizedMode
        val modeRot90 = prefs.getInt(orientationModeKey(pkg, 1), normalizedMode)
            .takeIf { it in MODE_REMOVE_BAR..MODE_PAUSED } ?: normalizedMode
        val modeRot180 = prefs.getInt(orientationModeKey(pkg, 2), normalizedMode)
            .takeIf { it in MODE_REMOVE_BAR..MODE_PAUSED } ?: normalizedMode
        val modeRot270 = prefs.getInt(orientationModeKey(pkg, 3), normalizedMode)
            .takeIf { it in MODE_REMOVE_BAR..MODE_PAUSED } ?: normalizedMode
        val rawSw = prefs.getInt(smallestWidthDpKey(pkg), DEFAULT_SMALLEST_WIDTH_DP)
        val smallestWidthDp = if (rawSw in MIN_SMALLEST_WIDTH_DP..MAX_SMALLEST_WIDTH_DP) {
            rawSw
        } else {
            DEFAULT_SMALLEST_WIDTH_DP
        }

        return AppConfig(
            enabled = enabled,
            mode = normalizedMode,
            allowDialogsInCutout = prefs.getBoolean(dialogsKey(pkg), DEFAULT_DIALOGS),
            preserveFullscreenCutout = prefs.getBoolean(
                preserveFullscreenKey(pkg),
                DEFAULT_PRESERVE_FULLSCREEN
            ),
            blackBarRoundedCorners = prefs.getBoolean(
                blackBarRoundedCornersKey(pkg),
                DEFAULT_BLACK_BAR_ROUNDED_CORNERS
            ),
            autoRotate = autoRotate,
            perOrientationModes = perOrientationModes,
            modeRot0 = modeRot0,
            modeRot90 = modeRot90,
            modeRot180 = modeRot180,
            modeRot270 = modeRot270,
            smallestWidthDp = smallestWidthDp,
            debugLogs = prefs.getBoolean(KEY_DEBUG_LOGS, DEFAULT_DEBUG_LOGS)
        )
    }

    fun hasCustomSettings(prefs: SharedPreferences?, pkg: String): Boolean {
        if (prefs == null) return false
        val config = readAppConfig(prefs, pkg)
        return config.enabled != DEFAULT_ENABLED ||
            config.mode != DEFAULT_MODE ||
            config.allowDialogsInCutout != DEFAULT_DIALOGS ||
            config.preserveFullscreenCutout != DEFAULT_PRESERVE_FULLSCREEN ||
            config.blackBarRoundedCorners != DEFAULT_BLACK_BAR_ROUNDED_CORNERS ||
            config.autoRotate != DEFAULT_AUTO_ROTATE ||
            config.perOrientationModes != DEFAULT_PER_ORIENTATION_MODES ||
            config.smallestWidthDp != DEFAULT_SMALLEST_WIDTH_DP
    }

    fun clearAppSettings(editor: SharedPreferences.Editor, pkg: String): SharedPreferences.Editor {
        return editor
            .remove(enabledKey(pkg))
            .remove(modeKey(pkg))
            .remove(dialogsKey(pkg))
            .remove(preserveFullscreenKey(pkg))
            .remove(blackBarRoundedCornersKey(pkg))
            .remove(autoRotateKey(pkg))
            .remove(smallestWidthDpKey(pkg))
            .remove(legacyOrientationKey(pkg))
            .remove(perOrientationModesKey(pkg))
            .remove(orientationModeKey(pkg, 0))
            .remove(orientationModeKey(pkg, 1))
            .remove(orientationModeKey(pkg, 2))
            .remove(orientationModeKey(pkg, 3))
            .remove(legacyBlackBarModeKey(pkg))
            .remove(legacyKeepCutoutKey(pkg))
    }

    fun readDebugLogs(prefs: SharedPreferences?): Boolean {
        return prefs?.getBoolean(KEY_DEBUG_LOGS, DEFAULT_DEBUG_LOGS) ?: DEFAULT_DEBUG_LOGS
    }
}

data class AppConfig(
    val enabled: Boolean = PrefsContract.DEFAULT_ENABLED,
    val mode: Int = PrefsContract.DEFAULT_MODE, // MODE_REMOVE_BAR (0) или MODE_BLACK_BAR (1)
    val allowDialogsInCutout: Boolean = PrefsContract.DEFAULT_DIALOGS,
    val preserveFullscreenCutout: Boolean = PrefsContract.DEFAULT_PRESERVE_FULLSCREEN,
    val blackBarRoundedCorners: Boolean = PrefsContract.DEFAULT_BLACK_BAR_ROUNDED_CORNERS,
    val autoRotate: Boolean = PrefsContract.DEFAULT_AUTO_ROTATE,
    val perOrientationModes: Boolean = PrefsContract.DEFAULT_PER_ORIENTATION_MODES,
    val modeRot0: Int = mode,
    val modeRot90: Int = mode,
    val modeRot180: Int = mode,
    val modeRot270: Int = mode,
    val smallestWidthDp: Int = PrefsContract.DEFAULT_SMALLEST_WIDTH_DP,
    val debugLogs: Boolean = PrefsContract.DEFAULT_DEBUG_LOGS
) {
    val hasCustomSmallestWidth: Boolean
        get() = smallestWidthDp in PrefsContract.MIN_SMALLEST_WIDTH_DP..PrefsContract.MAX_SMALLEST_WIDTH_DP

    val isPaused: Boolean
        get() = !enabled

    val isRemoveBarMode: Boolean
        get() = enabled && !perOrientationModes && mode == PrefsContract.MODE_REMOVE_BAR

    val isBlackBarMode: Boolean
        get() = enabled && !perOrientationModes && mode == PrefsContract.MODE_BLACK_BAR

    fun effectiveModeForRotation(rotation: Int): Int {
        if (!enabled) return PrefsContract.MODE_PAUSED
        if (!perOrientationModes) return mode
        return when (rotation) {
            android.view.Surface.ROTATION_90 -> modeRot90
            android.view.Surface.ROTATION_180 -> modeRot180
            android.view.Surface.ROTATION_270 -> modeRot270
            else -> modeRot0
        }
    }

    fun usesRemoveBarInAnyOrientation(): Boolean {
        if (!perOrientationModes) return mode == PrefsContract.MODE_REMOVE_BAR
        return modeRot0 == PrefsContract.MODE_REMOVE_BAR ||
            modeRot90 == PrefsContract.MODE_REMOVE_BAR ||
            modeRot180 == PrefsContract.MODE_REMOVE_BAR ||
            modeRot270 == PrefsContract.MODE_REMOVE_BAR
    }

    fun usesBlackBarInAnyOrientation(): Boolean {
        if (!perOrientationModes) return mode == PrefsContract.MODE_BLACK_BAR
        return modeRot0 == PrefsContract.MODE_BLACK_BAR ||
            modeRot90 == PrefsContract.MODE_BLACK_BAR ||
            modeRot180 == PrefsContract.MODE_BLACK_BAR ||
            modeRot270 == PrefsContract.MODE_BLACK_BAR
    }
}
