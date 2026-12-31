package io.github.rub1ssshhh.nocoverbar

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.Display
import de.robv.android.xposed.XposedBridge
import java.util.WeakHashMap

/**
 * Per-app cover-screen 360-degree auto-rotation helper (App Scope only, no system_server hooks):
 * - Enables SCREEN_ORIENTATION_FULL_SENSOR on internal cover displays when autoRotate is enabled.
 * - Preserves and restores the Activity's original requestedOrientation when disabled or unfolded to displayId == 0.
 */
internal object OrientationHelper {

    private const val LOG_TAG = "[NoCoverBar-Orient]"

    private val savedOrientations = WeakHashMap<Activity, Int>()
    private val lastLoggedKeys = WeakHashMap<Activity, String>()
    private val applyingOwnOrientation = ThreadLocal<Boolean>()

    fun isApplyingOwnOrientation(): Boolean = applyingOwnOrientation.get() == true

    /**
     * Intercepts Activity.setRequestedOrientation(int) so apps don't overwrite FULL_SENSOR
     * on the cover screen, while remembering what the app wanted for unfold restore.
     */
    fun interceptRequestedOrientation(
        activity: Activity,
        display: Display?,
        requestedOrientation: Int,
        config: AppConfig,
        debugLogs: Boolean
    ): Int? {
        if (isApplyingOwnOrientation()) return null
        if (!config.enabled || !config.autoRotate) return null
        if (!BlackBarHelper.isInternalCoverDisplay(display)) return null

        synchronized(savedOrientations) {
            savedOrientations[activity] = requestedOrientation
        }

        val target = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        if (target == requestedOrientation) return null

        maybeLog(
            activity = activity,
            message = "Intercepted setRequestedOrientation: pkg=${activity.packageName}, " +
                "activity=${activity.javaClass.simpleName}, displayId=${display?.displayId}, " +
                "$requestedOrientation->$target",
            debugLogs = debugLogs
        )
        return target
    }

    /**
     * Applies or restores SCREEN_ORIENTATION_FULL_SENSOR based on active display and config.
     */
    fun applyOrientationPolicy(
        activity: Activity,
        display: Display?,
        config: AppConfig,
        debugLogs: Boolean
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        if (!config.enabled ||
            !config.autoRotate ||
            !BlackBarHelper.isInternalCoverDisplay(display)
        ) {
            restoreOrientation(activity, display, debugLogs)
            return
        }

        val target = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        val current = runCatching { activity.requestedOrientation }.getOrNull() ?: return

        synchronized(savedOrientations) {
            if (!savedOrientations.containsKey(activity)) {
                savedOrientations[activity] = current
            }
        }

        if (current == target) return

        setOrientationSafely(activity, target)
        maybeLog(
            activity = activity,
            message = "Applied auto-rotate (360): pkg=${activity.packageName}, " +
                "activity=${activity.javaClass.simpleName}, displayId=${display?.displayId}, " +
                "$current->$target",
            debugLogs = debugLogs
        )
    }

    fun restoreOrientation(
        activity: Activity,
        display: Display?,
        debugLogs: Boolean
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            synchronized(savedOrientations) {
                savedOrientations.remove(activity)
                lastLoggedKeys.remove(activity)
            }
            return
        }

        val saved = synchronized(savedOrientations) {
            savedOrientations.remove(activity)
        } ?: return

        val current = runCatching { activity.requestedOrientation }.getOrNull()
        if (current != null && current != saved) {
            setOrientationSafely(activity, saved)
            maybeLog(
                activity = activity,
                message = "Restored orientation: pkg=${activity.packageName}, " +
                    "activity=${activity.javaClass.simpleName}, displayId=${display?.displayId}, " +
                    "$current->$saved",
                debugLogs = debugLogs
            )
        }
    }

    private fun setOrientationSafely(activity: Activity, orientation: Int) {
        val prev = applyingOwnOrientation.get()
        applyingOwnOrientation.set(true)
        try {
            runCatching { activity.requestedOrientation = orientation }
        } finally {
            if (prev == null) {
                applyingOwnOrientation.remove()
            } else {
                applyingOwnOrientation.set(prev)
            }
        }
    }

    private fun maybeLog(activity: Activity, message: String, debugLogs: Boolean) {
        if (!debugLogs) return
        synchronized(lastLoggedKeys) {
            if (lastLoggedKeys[activity] == message) return
            lastLoggedKeys[activity] = message
        }
        XposedBridge.log("$LOG_TAG $message")
    }
}
