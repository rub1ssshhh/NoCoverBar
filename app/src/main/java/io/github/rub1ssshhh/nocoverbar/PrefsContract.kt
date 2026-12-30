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

    const val DEFAULT_MODE = MODE_REMOVE_BAR
    const val DEFAULT_DIALOGS = false
    const val DEFAULT_PRESERVE_FULLSCREEN = true
    const val DEFAULT_BLACK_BAR_ROUNDED_CORNERS = true
    const val DEFAULT_DEBUG_LOGS = false

    fun modeKey(pkg: String): String = "app_${pkg}_mode"

    fun dialogsKey(pkg: String): String = "app_${pkg}_dialogs"

    fun preserveFullscreenKey(pkg: String): String = "app_${pkg}_preserve_fullscreen"

    fun blackBarRoundedCornersKey(pkg: String): String = "app_${pkg}_black_bar_rounded_corners"

    // Legacy keys from v0.2.x kept for seamless migration and reset cleanup
    fun legacyEnabledKey(pkg: String): String = "app_${pkg}_enabled"

    fun legacyBlackBarModeKey(pkg: String): String = "app_${pkg}_force_black_bar_mode"

    fun legacyKeepCutoutKey(pkg: String): String = "app_${pkg}_keep_cutout"

    fun defaultAppConfig(): AppConfig = AppConfig(
        mode = DEFAULT_MODE,
        allowDialogsInCutout = DEFAULT_DIALOGS,
        preserveFullscreenCutout = DEFAULT_PRESERVE_FULLSCREEN,
        blackBarRoundedCorners = DEFAULT_BLACK_BAR_ROUNDED_CORNERS,
        debugLogs = DEFAULT_DEBUG_LOGS
    )

    fun readAppConfig(prefs: SharedPreferences?, pkg: String): AppConfig {
        if (prefs == null) return defaultAppConfig()
        val mode = if (prefs.contains(modeKey(pkg))) {
            when (prefs.getInt(modeKey(pkg), DEFAULT_MODE)) {
                MODE_REMOVE_BAR, MODE_BLACK_BAR, MODE_PAUSED ->
                    prefs.getInt(modeKey(pkg), DEFAULT_MODE)
                else -> DEFAULT_MODE
            }
        } else {
            val legacyEnabled = prefs.getBoolean(legacyEnabledKey(pkg), true)
            val legacyBlackBar = prefs.getInt(legacyBlackBarModeKey(pkg), 0)
            when {
                !legacyEnabled -> MODE_PAUSED
                legacyBlackBar != 0 -> MODE_BLACK_BAR
                else -> DEFAULT_MODE
            }
        }

        return AppConfig(
            mode = mode,
            allowDialogsInCutout = prefs.getBoolean(dialogsKey(pkg), DEFAULT_DIALOGS),
            preserveFullscreenCutout = prefs.getBoolean(
                preserveFullscreenKey(pkg),
                DEFAULT_PRESERVE_FULLSCREEN
            ),
            blackBarRoundedCorners = prefs.getBoolean(
                blackBarRoundedCornersKey(pkg),
                DEFAULT_BLACK_BAR_ROUNDED_CORNERS
            ),
            debugLogs = prefs.getBoolean(KEY_DEBUG_LOGS, DEFAULT_DEBUG_LOGS)
        )
    }

    fun hasCustomSettings(prefs: SharedPreferences?, pkg: String): Boolean {
        if (prefs == null) return false
        val config = readAppConfig(prefs, pkg)
        if (config.mode != DEFAULT_MODE) return true
        return config.allowDialogsInCutout != DEFAULT_DIALOGS ||
            config.preserveFullscreenCutout != DEFAULT_PRESERVE_FULLSCREEN
    }

    fun clearAppSettings(editor: SharedPreferences.Editor, pkg: String): SharedPreferences.Editor {
        return editor
            .remove(modeKey(pkg))
            .remove(dialogsKey(pkg))
            .remove(preserveFullscreenKey(pkg))
            .remove(blackBarRoundedCornersKey(pkg))
            .remove(legacyEnabledKey(pkg))
            .remove(legacyBlackBarModeKey(pkg))
            .remove(legacyKeepCutoutKey(pkg))
    }

    fun readDebugLogs(prefs: SharedPreferences?): Boolean {
        return prefs?.getBoolean(KEY_DEBUG_LOGS, DEFAULT_DEBUG_LOGS) ?: DEFAULT_DEBUG_LOGS
    }
}

data class AppConfig(
    val mode: Int = PrefsContract.DEFAULT_MODE,
    val allowDialogsInCutout: Boolean = PrefsContract.DEFAULT_DIALOGS,
    val preserveFullscreenCutout: Boolean = PrefsContract.DEFAULT_PRESERVE_FULLSCREEN,
    val blackBarRoundedCorners: Boolean = PrefsContract.DEFAULT_BLACK_BAR_ROUNDED_CORNERS,
    val debugLogs: Boolean = PrefsContract.DEFAULT_DEBUG_LOGS
) {
    val isRemoveBarMode: Boolean
        get() = mode == PrefsContract.MODE_REMOVE_BAR

    val isBlackBarMode: Boolean
        get() = mode == PrefsContract.MODE_BLACK_BAR

    val isPaused: Boolean
        get() = mode == PrefsContract.MODE_PAUSED
}
