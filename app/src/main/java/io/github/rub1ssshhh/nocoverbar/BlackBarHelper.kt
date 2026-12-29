package io.github.rub1ssshhh.nocoverbar

import android.app.Activity
import android.graphics.Color
import android.graphics.Point
import android.graphics.Rect
import android.os.SystemClock
import android.view.Display
import android.view.DisplayCutout
import android.view.Gravity
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * Unified, display-agnostic AMOLED Black Bar helper:
 * - Filters strictly to internal cover displays (displayId != 0 && Display.TYPE_INTERNAL).
 * - Accounts for WMS clipping (targetSdk <= 34 with CUTOUT_MODE_NEVER) so padding is never doubled.
 * - Pads android.R.id.content dynamically for edge-to-edge apps (targetSdk >= 35, Unity/OpenGL).
 * - Paints only the cutout strip(s) pure #000000 via dedicated scrim view(s), preserving app background.
 * - Immediately cleans up all padding and scrims when unfolding to displayId == 0.
 */
internal object BlackBarHelper {

    private const val LOG_TAG = "[NoCoverBar-BlackBar]"
    private const val SCRIM_TAG = "nocoverbar_amole_scrim"
    private const val MAX_RELAYOUT_BURST = 5
    private const val RELAYOUT_BURST_WINDOW_MS = 500L

    private class DecorState {
        var packageName: String = ""
        var targetSdkVersion: Int = 0
        var lastDisplayId: Int = Display.DEFAULT_DISPLAY
        var lastRotation: Int = -1
        var lastRawInsets: WindowInsets? = null
        var targetViewRef: WeakReference<View>? = null
        var basePadding: Rect? = null
        var appliedPadding: Rect = Rect()
        var appliedCutoutInset: Rect = Rect()
        var layoutListener: View.OnLayoutChangeListener? = null
        var attachedViewRef: WeakReference<View>? = null
        var pendingRelayoutPost: Boolean = false
        var relayoutBurstCount: Int = 0
        var relayoutBurstStartMs: Long = 0L
        var lastLayoutLogKey: String? = null
        val scrimViews: MutableMap<Int, View> = HashMap(4)
    }

    private val decorStates = WeakHashMap<View, DecorState>()
    private val lastHookLogKeys = HashMap<String, String>()
    private val readingRawInsets = ThreadLocal<Boolean>()

    private val displayTypeInternal: Int by lazy {
        runCatching {
            XposedHelpers.getStaticIntField(Display::class.java, "TYPE_INTERNAL")
        }.getOrDefault(1)
    }

    fun resolveDisplayType(display: Display?): Int? {
        if (display == null) return null
        return runCatching {
            XposedHelpers.callMethod(display, "getType") as? Int
        }.getOrNull()
    }

    fun isInternalCoverDisplay(display: Display?): Boolean {
        if (display == null) return false
        if (display.displayId == Display.DEFAULT_DISPLAY) return false
        val type = resolveDisplayType(display)
        if (type != null) {
            return type == displayTypeInternal
        }
        return (display.flags and (Display.FLAG_PRESENTATION or Display.FLAG_PRIVATE)) == 0
    }

    fun isRegisteredDecorView(view: View): Boolean {
        return synchronized(decorStates) { decorStates.containsKey(view) }
    }

    fun isReadingRawInsets(): Boolean = readingRawInsets.get() == true

    fun readRawRootWindowInsets(view: View?): WindowInsets? {
        if (view == null) return null
        val prev = readingRawInsets.get()
        readingRawInsets.set(true)
        return try {
            runCatching { view.rootWindowInsets }.getOrNull()
        } finally {
            if (prev == null) {
                readingRawInsets.remove()
            } else {
                readingRawInsets.set(prev)
            }
        }
    }

    fun logPolicyChange(
        source: String,
        packageName: String,
        targetSdkVersion: Int,
        display: Display?,
        beforeMode: Int,
        afterMode: Int,
        beforeFlags: Int,
        afterFlags: Int,
        debugLogs: Boolean
    ) {
        if (!debugLogs) return
        val noLimitsRemoved =
            ((beforeFlags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) != 0) &&
                ((afterFlags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) == 0)
        val displayId = display?.displayId ?: Display.DEFAULT_DISPLAY
        val displayType = resolveDisplayType(display)
        val key = "$source|$packageName|$displayId|$displayType|$beforeMode->$afterMode|$noLimitsRemoved"
        synchronized(lastHookLogKeys) {
            if (lastHookLogKeys["$source:$packageName"] == key) return
            lastHookLogKeys["$source:$packageName"] = key
        }
        XposedBridge.log(
            "$LOG_TAG $source: pkg=$packageName, targetSdk=$targetSdkVersion, " +
                "displayId=$displayId, displayType=${formatDisplayType(displayType)}, " +
                "cutoutMode=$beforeMode->$afterMode, noLimitsRemoved=$noLimitsRemoved"
        )
    }

    fun attachAndApply(
        activity: Activity,
        decorView: View?,
        display: Display,
        debugLogs: Boolean
    ) {
        if (decorView == null) return
        if (!isInternalCoverDisplay(display)) {
            restoreForDecorView(decorView)
            return
        }

        val pkgName = activity.packageName ?: decorView.context.packageName.orEmpty()
        val targetSdk = runCatching {
            activity.applicationInfo?.targetSdkVersion
                ?: decorView.context.applicationInfo?.targetSdkVersion
                ?: 0
        }.getOrDefault(0)

        val state = synchronized(decorStates) {
            decorStates.getOrPut(decorView) { DecorState() }
        }
        val rotation = runCatching { display.rotation }.getOrDefault(-1)
        if (state.lastDisplayId != display.displayId || state.lastRotation != rotation) {
            state.lastRawInsets = null
            state.lastLayoutLogKey = null
        }
        state.packageName = pkgName
        state.targetSdkVersion = targetSdk
        state.lastDisplayId = display.displayId
        state.lastRotation = rotation

        val targetView = findContentContainer(decorView)
        ensureLayoutListener(decorView, targetView, state, debugLogs)

        val rawInsets = state.lastRawInsets ?: readRawRootWindowInsets(decorView)
        applyDynamicPaddingAndScrim(
            decorView = decorView,
            targetView = targetView,
            display = display,
            state = state,
            rawInsets = rawInsets,
            fromLayout = false,
            debugLogs = debugLogs
        )
    }

    /**
     * Handles DecorView.dispatchApplyWindowInsets in Black Bar mode.
     * - If the window has moved off the internal cover display (e.g. unfolded to displayId=0),
     *   immediately restores padding and removes scrims, returning rawInsets unchanged.
     * - On internal cover display, computes needed padding (subtracting any WMS clipping),
     *   updates padding + #000000 edge scrim, and strips already-compensated sides from insets
     *   so child views (Chrome, AIDA64, etc.) do not apply a second bar.
     */
    fun onDecorDispatchApplyInsets(
        decorView: View,
        rawInsets: WindowInsets,
        debugLogs: Boolean,
        onLeftCoverDisplay: (() -> Unit)? = null
    ): WindowInsets {
        val display = runCatching { decorView.display }.getOrNull()
        if (!isInternalCoverDisplay(display)) {
            if (isRegisteredDecorView(decorView)) {
                restoreForDecorView(decorView)
                onLeftCoverDisplay?.invoke()
            }
            return rawInsets
        }

        val state = synchronized(decorStates) {
            decorStates.getOrPut(decorView) { DecorState() }
        }
        val pkgName = decorView.context?.packageName.orEmpty()
        val targetSdk = runCatching { decorView.context?.applicationInfo?.targetSdkVersion ?: 0 }
            .getOrDefault(0)
        val rotation = runCatching { display!!.rotation }.getOrDefault(-1)
        if (state.lastDisplayId != display!!.displayId || state.lastRotation != rotation) {
            state.lastLayoutLogKey = null
        }
        if (pkgName.isNotEmpty()) state.packageName = pkgName
        if (targetSdk > 0) state.targetSdkVersion = targetSdk
        state.lastDisplayId = display.displayId
        state.lastRotation = rotation
        state.lastRawInsets = rawInsets

        val targetView = findContentContainer(decorView)
        ensureLayoutListener(decorView, targetView, state, debugLogs)

        applyDynamicPaddingAndScrim(
            decorView = decorView,
            targetView = targetView,
            display = display,
            state = state,
            rawInsets = rawInsets,
            fromLayout = false,
            debugLogs = debugLogs
        )

        val applied = state.appliedCutoutInset
        if (applied.left == 0 && applied.top == 0 && applied.right == 0 && applied.bottom == 0) {
            return rawInsets
        }
        return InsetsSanitizer.stripAppliedBlackBarInsets(rawInsets, applied)
    }

    fun enforcePaddingAfterDispatch(
        view: View,
        onLeftCoverDisplay: ((View) -> Unit)? = null
    ) {
        val rootView = view.rootView ?: return
        val state = synchronized(decorStates) { decorStates[rootView] } ?: return
        val display = runCatching { rootView.display ?: view.display }.getOrNull()
        if (!isInternalCoverDisplay(display)) {
            restoreForDecorView(rootView)
            onLeftCoverDisplay?.invoke(rootView)
            return
        }
        val targetView = state.targetViewRef?.get() ?: return
        if (view !== targetView) return

        val target = state.appliedPadding
        if (targetView.paddingLeft != target.left ||
            targetView.paddingTop != target.top ||
            targetView.paddingRight != target.right ||
            targetView.paddingBottom != target.bottom
        ) {
            targetView.setPadding(target.left, target.top, target.right, target.bottom)
        }
    }

    fun maybeAdjustRootWindowInsets(
        view: View,
        insets: WindowInsets,
        onLeftCoverDisplay: ((View) -> Unit)? = null
    ): WindowInsets {
        if (isReadingRawInsets()) return insets
        val rootView = view.rootView ?: return insets
        val state = synchronized(decorStates) { decorStates[rootView] } ?: return insets
        val display = runCatching { rootView.display ?: view.display }.getOrNull()
        if (!isInternalCoverDisplay(display)) {
            restoreForDecorView(rootView)
            onLeftCoverDisplay?.invoke(rootView)
            return insets
        }
        val applied = state.appliedCutoutInset
        if (applied.left == 0 && applied.top == 0 && applied.right == 0 && applied.bottom == 0) {
            return insets
        }
        return InsetsSanitizer.stripAppliedBlackBarInsets(insets, applied)
    }

    fun restoreForDecorView(decorView: View?) {
        if (decorView == null) return
        val state = synchronized(decorStates) { decorStates.remove(decorView) } ?: return
        detachLayoutListener(state)
        clearAppliedPadding(state)
        removeAllScrims(state, decorView)
    }

    private fun findContentContainer(decorView: View): View {
        return decorView.findViewById<View>(android.R.id.content) ?: decorView
    }

    private fun ensureLayoutListener(
        decorView: View,
        targetView: View,
        state: DecorState,
        debugLogs: Boolean
    ) {
        val prevAttached = state.attachedViewRef?.get()
        if (prevAttached === targetView && state.layoutListener != null) {
            return
        }
        if (prevAttached != null && prevAttached !== targetView) {
            clearAppliedPadding(state)
            state.basePadding = null
        }
        detachLayoutListener(state)
        state.targetViewRef = WeakReference(targetView)
        if (state.basePadding == null) {
            state.basePadding = Rect(
                targetView.paddingLeft,
                targetView.paddingTop,
                targetView.paddingRight,
                targetView.paddingBottom
            )
        }
        val listener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            runCatching {
                handleTargetLayoutChange(decorView, v, state, debugLogs)
            }
        }
        state.layoutListener = listener
        state.attachedViewRef = WeakReference(targetView)
        targetView.addOnLayoutChangeListener(listener)
    }

    private fun detachLayoutListener(state: DecorState) {
        val prev = state.attachedViewRef?.get()
        val listener = state.layoutListener
        if (prev != null && listener != null) {
            runCatching { prev.removeOnLayoutChangeListener(listener) }
        }
        state.attachedViewRef = null
        state.layoutListener = null
    }

    private fun clearAppliedPadding(state: DecorState) {
        val targetView = state.targetViewRef?.get()
        val base = state.basePadding
        if (targetView != null && base != null) {
            if (targetView.paddingLeft != base.left ||
                targetView.paddingTop != base.top ||
                targetView.paddingRight != base.right ||
                targetView.paddingBottom != base.bottom
            ) {
                targetView.setPadding(base.left, base.top, base.right, base.bottom)
            }
        }
        state.appliedPadding.set(base ?: Rect())
        state.appliedCutoutInset.setEmpty()
    }

    private fun handleTargetLayoutChange(
        decorView: View,
        targetView: View,
        state: DecorState,
        debugLogs: Boolean
    ) {
        val display = runCatching { decorView.display }.getOrNull()
        if (!isInternalCoverDisplay(display)) {
            restoreForDecorView(decorView)
            return
        }
        val rawInsets = state.lastRawInsets ?: readRawRootWindowInsets(decorView)
        applyDynamicPaddingAndScrim(
            decorView = decorView,
            targetView = targetView,
            display = display!!,
            state = state,
            rawInsets = rawInsets,
            fromLayout = true,
            debugLogs = debugLogs
        )
    }

    private fun applyDynamicPaddingAndScrim(
        decorView: View,
        targetView: View,
        display: Display,
        state: DecorState,
        rawInsets: WindowInsets?,
        fromLayout: Boolean,
        debugLogs: Boolean
    ) {
        val rawCut = measureUncoveredCutout(decorView, display, rawInsets)
        val already = computeAlreadyInsetInDecor(decorView, targetView)

        val neededL = (rawCut.left - already.left).coerceAtLeast(0)
        val neededT = (rawCut.top - already.top).coerceAtLeast(0)
        val neededR = (rawCut.right - already.right).coerceAtLeast(0)
        val neededB = (rawCut.bottom - already.bottom).coerceAtLeast(0)

        val base = state.basePadding ?: Rect(
            targetView.paddingLeft,
            targetView.paddingTop,
            targetView.paddingRight,
            targetView.paddingBottom
        ).also { state.basePadding = it }

        val targetL = maxOf(base.left, neededL)
        val targetT = maxOf(base.top, neededT)
        val targetR = maxOf(base.right, neededR)
        val targetB = maxOf(base.bottom, neededB)

        val prevApplied = Rect(state.appliedCutoutInset)
        state.appliedPadding.set(targetL, targetT, targetR, targetB)
        state.appliedCutoutInset.set(neededL, neededT, neededR, neededB)

        updateEdgeScrims(decorView, state, neededL, neededT, neededR, neededB)

        val paddingMatches = targetView.paddingLeft == targetL &&
            targetView.paddingTop == targetT &&
            targetView.paddingRight == targetR &&
            targetView.paddingBottom == targetB

        if (paddingMatches) {
            state.relayoutBurstCount = 0
            maybeLogLayout(decorView, targetView, state, debugLogs)
            return
        }

        if (!fromLayout) {
            targetView.setPadding(targetL, targetT, targetR, targetB)
            if (prevApplied != state.appliedCutoutInset) {
                decorView.requestApplyInsets()
            }
            maybeLogLayout(decorView, targetView, state, debugLogs)
            return
        }

        val now = SystemClock.uptimeMillis()
        if (now - state.relayoutBurstStartMs > RELAYOUT_BURST_WINDOW_MS) {
            state.relayoutBurstStartMs = now
            state.relayoutBurstCount = 0
        }
        if (state.relayoutBurstCount >= MAX_RELAYOUT_BURST || state.pendingRelayoutPost) {
            return
        }

        state.pendingRelayoutPost = true
        targetView.post {
            state.pendingRelayoutPost = false
            runCatching {
                val activeDisplay = decorView.display
                if (!isInternalCoverDisplay(activeDisplay)) {
                    restoreForDecorView(decorView)
                    return@runCatching
                }
                val wanted = state.appliedPadding
                if (targetView.paddingLeft != wanted.left ||
                    targetView.paddingTop != wanted.top ||
                    targetView.paddingRight != wanted.right ||
                    targetView.paddingBottom != wanted.bottom
                ) {
                    state.relayoutBurstCount++
                    targetView.setPadding(wanted.left, wanted.top, wanted.right, wanted.bottom)
                    decorView.requestApplyInsets()
                }
                maybeLogLayout(decorView, targetView, state, debugLogs)
            }
        }
    }

    /**
     * Measures how much of the hardware DisplayCutout still overlaps the DecorView,
     * ALWAYS subtracting any clipping already done by WMS (e.g. targetSdk <= 34 with CUTOUT_MODE_NEVER).
     */
    @Suppress("DEPRECATION")
    private fun measureUncoveredCutout(
        decorView: View,
        display: Display,
        rawInsets: WindowInsets?
    ): Rect {
        val wm = runCatching { decorView.context.getSystemService(WindowManager::class.java) }.getOrNull()
        val curMetrics = runCatching { wm?.currentWindowMetrics }.getOrNull()
        val maxMetrics = runCatching { wm?.maximumWindowMetrics }.getOrNull()
        val maxBounds = maxMetrics?.bounds
        val curBounds = curMetrics?.bounds

        val winCutout = rawInsets?.displayCutout ?: curMetrics?.windowInsets?.displayCutout
        val maxCutout = maxMetrics?.windowInsets?.displayCutout
        val displayCutout = runCatching { display.cutout }.getOrNull()

        val rawRect = when {
            winCutout != null && hasPositiveInsets(winCutout) -> Rect(
                winCutout.safeInsetLeft,
                winCutout.safeInsetTop,
                winCutout.safeInsetRight,
                winCutout.safeInsetBottom
            )
            maxCutout != null && hasPositiveInsets(maxCutout) -> Rect(
                maxCutout.safeInsetLeft,
                maxCutout.safeInsetTop,
                maxCutout.safeInsetRight,
                maxCutout.safeInsetBottom
            )
            displayCutout != null && hasPositiveInsets(displayCutout) ->
                scaleDisplayCutoutToWindow(displayCutout, display, maxBounds)
            else -> return Rect()
        }

        var winGapL = 0
        var winGapT = 0
        var winGapR = 0
        var winGapB = 0

        if (maxBounds != null && curBounds != null &&
            maxBounds.width() > 0 && maxBounds.height() > 0
        ) {
            winGapL = (curBounds.left - maxBounds.left).coerceAtLeast(0)
            winGapT = (curBounds.top - maxBounds.top).coerceAtLeast(0)
            winGapR = (maxBounds.right - curBounds.right).coerceAtLeast(0)
            winGapB = (maxBounds.bottom - curBounds.bottom).coerceAtLeast(0)
        }

        // Extra safety when WMS already shrunk DecorView (e.g. ZArchiver targetSdk=34)
        // even if currentWindowMetrics lagged or reported unclipped bounds.
        if (decorView.isLaidOut && maxBounds != null &&
            decorView.width > 0 && decorView.height > 0
        ) {
            val missingH = (maxBounds.height() - decorView.height).coerceAtLeast(0)
            val missingW = (maxBounds.width() - decorView.width).coerceAtLeast(0)
            if (missingH > 0) {
                if (rawRect.bottom > 0 && rawRect.top == 0) {
                    winGapB = maxOf(winGapB, missingH)
                } else if (rawRect.top > 0 && rawRect.bottom == 0) {
                    winGapT = maxOf(winGapT, missingH)
                }
            }
            if (missingW > 0) {
                if (rawRect.right > 0 && rawRect.left == 0) {
                    winGapR = maxOf(winGapR, missingW)
                } else if (rawRect.left > 0 && rawRect.right == 0) {
                    winGapL = maxOf(winGapL, missingW)
                }
            }
        }

        return Rect(
            (rawRect.left - winGapL).coerceAtLeast(0),
            (rawRect.top - winGapT).coerceAtLeast(0),
            (rawRect.right - winGapR).coerceAtLeast(0),
            (rawRect.bottom - winGapB).coerceAtLeast(0)
        )
    }

    private fun updateEdgeScrims(
        decorView: View,
        state: DecorState,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ) {
        val group = decorView as? ViewGroup ?: return
        syncSingleScrim(group, state, Gravity.LEFT, left, isHorizontal = false)
        syncSingleScrim(group, state, Gravity.TOP, top, isHorizontal = true)
        syncSingleScrim(group, state, Gravity.RIGHT, right, isHorizontal = false)
        syncSingleScrim(group, state, Gravity.BOTTOM, bottom, isHorizontal = true)
    }

    private fun syncSingleScrim(
        decorGroup: ViewGroup,
        state: DecorState,
        gravity: Int,
        sizePx: Int,
        isHorizontal: Boolean
    ) {
        val existing = state.scrimViews[gravity]
        if (sizePx <= 0) {
            if (existing != null) {
                (existing.parent as? ViewGroup)?.removeView(existing)
                state.scrimViews.remove(gravity)
            }
            return
        }

        val width = if (isHorizontal) ViewGroup.LayoutParams.MATCH_PARENT else sizePx
        val height = if (isHorizontal) sizePx else ViewGroup.LayoutParams.MATCH_PARENT

        if (existing != null) {
            val lp = existing.layoutParams as? FrameLayout.LayoutParams
            if (lp == null || lp.width != width || lp.height != height || lp.gravity != gravity) {
                existing.layoutParams = FrameLayout.LayoutParams(width, height, gravity)
            }
            if (existing.parent == null) {
                decorGroup.addView(existing)
            }
            return
        }

        val scrim = View(decorGroup.context).apply {
            tag = SCRIM_TAG
            setBackgroundColor(Color.BLACK)
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = FrameLayout.LayoutParams(width, height, gravity)
        }
        decorGroup.addView(scrim)
        state.scrimViews[gravity] = scrim
    }

    private fun removeAllScrims(state: DecorState, decorView: View) {
        for (scrim in state.scrimViews.values) {
            (scrim.parent as? ViewGroup)?.removeView(scrim)
        }
        state.scrimViews.clear()
        val group = decorView as? ViewGroup ?: return
        for (i in group.childCount - 1 downTo 0) {
            val child = group.getChildAt(i)
            if (child?.tag == SCRIM_TAG) {
                group.removeViewAt(i)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun scaleDisplayCutoutToWindow(
        cutout: DisplayCutout,
        display: Display,
        maxBounds: Rect?
    ): Rect {
        var scaleX = 1f
        var scaleY = 1f
        if (maxBounds != null && maxBounds.width() > 0 && maxBounds.height() > 0) {
            val realSize = Point()
            runCatching { display.getRealSize(realSize) }
            if (realSize.x > 0 && realSize.y > 0 &&
                (maxBounds.width() != realSize.x || maxBounds.height() != realSize.y)
            ) {
                val rects = runCatching { cutout.boundingRects }.getOrNull().orEmpty()
                val maxRectRight = rects.maxOfOrNull { it.right } ?: 0
                val maxRectBottom = rects.maxOfOrNull { it.bottom } ?: 0
                if (maxRectRight <= realSize.x && maxRectBottom <= realSize.y) {
                    scaleX = maxBounds.width().toFloat() / realSize.x.toFloat()
                    scaleY = maxBounds.height().toFloat() / realSize.y.toFloat()
                }
            }
        }
        return Rect(
            (cutout.safeInsetLeft * scaleX).roundToInt(),
            (cutout.safeInsetTop * scaleY).roundToInt(),
            (cutout.safeInsetRight * scaleX).roundToInt(),
            (cutout.safeInsetBottom * scaleY).roundToInt()
        )
    }

    private fun computeAlreadyInsetInDecor(decorView: View, targetView: View): Rect {
        if (targetView === decorView || !decorView.isLaidOut || !targetView.isLaidOut) {
            return Rect()
        }
        val decorLoc = IntArray(2)
        val targetLoc = IntArray(2)
        decorView.getLocationInWindow(decorLoc)
        targetView.getLocationInWindow(targetLoc)
        return Rect(
            (targetLoc[0] - decorLoc[0]).coerceAtLeast(0),
            (targetLoc[1] - decorLoc[1]).coerceAtLeast(0),
            ((decorLoc[0] + decorView.width) - (targetLoc[0] + targetView.width)).coerceAtLeast(0),
            ((decorLoc[1] + decorView.height) - (targetLoc[1] + targetView.height)).coerceAtLeast(0)
        )
    }

    private fun hasPositiveInsets(cutout: DisplayCutout): Boolean {
        return cutout.safeInsetLeft > 0 ||
            cutout.safeInsetTop > 0 ||
            cutout.safeInsetRight > 0 ||
            cutout.safeInsetBottom > 0
    }

    private fun maybeLogLayout(
        decorView: View,
        targetView: View,
        state: DecorState,
        debugLogs: Boolean
    ) {
        if (!debugLogs || !decorView.isLaidOut || decorView.width <= 0 || decorView.height <= 0) {
            return
        }
        val sv = findFirstSurfaceView(decorView)
        val svDesc = if (sv != null) "${sv.width}x${sv.height}" else "none"
        val applied = state.appliedCutoutInset
        val key = "${state.packageName}|${state.lastDisplayId}|${decorView.width}x${decorView.height}|" +
            "${targetView.width}x${targetView.height}|${applied.left},${applied.top},${applied.right},${applied.bottom}|$svDesc"
        if (state.lastLayoutLogKey == key) return
        state.lastLayoutLogKey = key
        XposedBridge.log(
            "$LOG_TAG Layout: pkg=${state.packageName}, targetSdk=${state.targetSdkVersion}, " +
                "displayId=${state.lastDisplayId}, decor=${decorView.width}x${decorView.height}, " +
                "content=${targetView.width}x${targetView.height} " +
                "pad=(${targetView.paddingLeft},${targetView.paddingTop},${targetView.paddingRight},${targetView.paddingBottom}), " +
                "applied=(${applied.left},${applied.top},${applied.right},${applied.bottom}), surfaceView=$svDesc"
        )
    }

    private fun findFirstSurfaceView(view: View): SurfaceView? {
        if (view is SurfaceView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findFirstSurfaceView(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun formatDisplayType(type: Int?): String = when (type) {
        null -> "unknown"
        1 -> "1(INTERNAL)"
        2 -> "2(EXTERNAL)"
        3 -> "3(WIFI)"
        4 -> "4(OVERLAY)"
        5 -> "5(VIRTUAL)"
        else -> type.toString()
    }
}
