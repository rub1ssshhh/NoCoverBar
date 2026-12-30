package io.github.rub1ssshhh.nocoverbar

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Region
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.util.TypedValue
import android.view.Display
import android.view.DisplayCutout
import android.view.RoundedCorner
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * Unified, display-agnostic AMOLED Black Bar helper:
 * - Filters strictly to internal cover displays (displayId != 0 && Display.TYPE_INTERNAL).
 * - Applies/clears padding synchronously inside ViewRootImpl.performMeasure (before first layout
 *   and SurfaceView creation) so Vulkan/OpenGL games like PPSSPP allocate their swapchain at the
 *   exact safe size from Frame 1 without in-place SurfaceView resize bugs.
 * - Supports full-cover Activity, Dialog (TYPE_APPLICATION), and raw overlay windows (e.g. ty=99),
 *   ignoring small floating windows (e.g. toolbars / compact alert dialogs).
 * - Separates content padding (uncovered - already) from overlay scrim height (uncovered) so apps
 *   that pre-inset content inside DecorView (e.g. WPS Office) still get a black bar and aligned corners.
 * - Excludes scrim and corner bounds from DecorView's transparentRegion so SurfaceFlinger composites
 *   rounded corners cleanly over SurfaceView games.
 * - Immediately restores padding and removes the overlay when unfolding to displayId == 0.
 */
internal object BlackBarHelper {

    private const val LOG_TAG = "[NoCoverBar-BlackBar]"
    private const val MAX_RELAYOUT_BURST = 5
    private const val RELAYOUT_BURST_WINDOW_MS = 500L
    private const val FALLBACK_CORNER_RADIUS_DP = 18f
    private const val FULL_COVER_WINDOW_RATIO = 0.85f

    private const val CORNER_TOP_LEFT = 0
    private const val CORNER_TOP_RIGHT = 1
    private const val CORNER_BOTTOM_RIGHT = 2
    private const val CORNER_BOTTOM_LEFT = 3

    private data class CutoutGeometry(
        val rawCutout: Rect,
        val uncoveredCutout: Rect,
        val maxBounds: Rect?
    )

    private data class CornerRadiusResult(
        val radiusPx: Int,
        val source: String
    )

    private class BlackBarOverlayDrawable : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.FILL
        }
        private val cornersPath = Path()

        private var scrimL = 0
        private var scrimT = 0
        private var scrimR = 0
        private var scrimB = 0
        private var radiusTL = 0
        private var radiusTR = 0
        private var radiusBR = 0
        private var radiusBL = 0

        fun updateGeometry(
            width: Int,
            height: Int,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
            rTL: Int,
            rTR: Int,
            rBR: Int,
            rBL: Int
        ): Boolean {
            val sameBounds = bounds.left == 0 &&
                bounds.top == 0 &&
                bounds.right == width &&
                bounds.bottom == height
            val sameParams = scrimL == left &&
                scrimT == top &&
                scrimR == right &&
                scrimB == bottom &&
                radiusTL == rTL &&
                radiusTR == rTR &&
                radiusBR == rBR &&
                radiusBL == rBL

            if (sameBounds && sameParams) {
                return false
            }

            scrimL = left
            scrimT = top
            scrimR = right
            scrimB = bottom
            radiusTL = rTL
            radiusTR = rTR
            radiusBR = rBR
            radiusBL = rBL

            setBounds(0, 0, width, height)
            rebuildPaths()
            invalidateSelf()
            return true
        }

        fun excludeFromTransparentRegion(region: Region) {
            if (region.isEmpty) return
            val w = bounds.width()
            val h = bounds.height()
            if (w <= 0 || h <= 0) return

            if (scrimL > 0) {
                region.op(0, 0, scrimL.coerceAtMost(w), h, Region.Op.DIFFERENCE)
            }
            if (scrimT > 0) {
                region.op(0, 0, w, scrimT.coerceAtMost(h), Region.Op.DIFFERENCE)
            }
            if (scrimR > 0) {
                region.op((w - scrimR).coerceAtLeast(0), 0, w, h, Region.Op.DIFFERENCE)
            }
            if (scrimB > 0) {
                region.op(0, (h - scrimB).coerceAtLeast(0), w, h, Region.Op.DIFFERENCE)
            }

            val innerL = scrimL.coerceIn(0, w)
            val innerT = scrimT.coerceIn(0, h)
            val innerR = (w - scrimR).coerceIn(innerL, w)
            val innerB = (h - scrimB).coerceIn(innerT, h)
            val maxR = minOf(innerR - innerL, innerB - innerT) / 2
            if (maxR <= 0) return

            val rTL = radiusTL.coerceIn(0, maxR)
            if (rTL > 0) {
                region.op(innerL, innerT, innerL + rTL, innerT + rTL, Region.Op.DIFFERENCE)
            }
            val rTR = radiusTR.coerceIn(0, maxR)
            if (rTR > 0) {
                region.op(innerR - rTR, innerT, innerR, innerT + rTR, Region.Op.DIFFERENCE)
            }
            val rBR = radiusBR.coerceIn(0, maxR)
            if (rBR > 0) {
                region.op(innerR - rBR, innerB - rBR, innerR, innerB, Region.Op.DIFFERENCE)
            }
            val rBL = radiusBL.coerceIn(0, maxR)
            if (rBL > 0) {
                region.op(innerL, innerB - rBL, innerL + rBL, innerB, Region.Op.DIFFERENCE)
            }
        }

        override fun onBoundsChange(bounds: Rect) {
            super.onBoundsChange(bounds)
            rebuildPaths()
        }

        private fun rebuildPaths() {
            cornersPath.reset()
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return

            val innerL = scrimL.toFloat().coerceIn(0f, w)
            val innerT = scrimT.toFloat().coerceIn(0f, h)
            val innerR = (w - scrimR).coerceIn(innerL, w)
            val innerB = (h - scrimB).coerceIn(innerT, h)
            val maxR = minOf(innerR - innerL, innerB - innerT) / 2f
            if (maxR <= 0f) return

            val rTL = radiusTL.toFloat().coerceIn(0f, maxR)
            if (rTL > 0f) {
                cornersPath.moveTo(innerL, innerT)
                cornersPath.lineTo(innerL + rTL, innerT)
                cornersPath.arcTo(
                    innerL,
                    innerT,
                    innerL + 2f * rTL,
                    innerT + 2f * rTL,
                    270f,
                    -90f,
                    false
                )
                cornersPath.close()
            }

            val rTR = radiusTR.toFloat().coerceIn(0f, maxR)
            if (rTR > 0f) {
                cornersPath.moveTo(innerR, innerT)
                cornersPath.lineTo(innerR, innerT + rTR)
                cornersPath.arcTo(
                    innerR - 2f * rTR,
                    innerT,
                    innerR,
                    innerT + 2f * rTR,
                    0f,
                    -90f,
                    false
                )
                cornersPath.close()
            }

            val rBR = radiusBR.toFloat().coerceIn(0f, maxR)
            if (rBR > 0f) {
                cornersPath.moveTo(innerR, innerB)
                cornersPath.lineTo(innerR - rBR, innerB)
                cornersPath.arcTo(
                    innerR - 2f * rBR,
                    innerB - 2f * rBR,
                    innerR,
                    innerB,
                    90f,
                    -90f,
                    false
                )
                cornersPath.close()
            }

            val rBL = radiusBL.toFloat().coerceIn(0f, maxR)
            if (rBL > 0f) {
                cornersPath.moveTo(innerL, innerB)
                cornersPath.lineTo(innerL, innerB - rBL)
                cornersPath.arcTo(
                    innerL,
                    innerB - 2f * rBL,
                    innerL + 2f * rBL,
                    innerB,
                    180f,
                    -90f,
                    false
                )
                cornersPath.close()
            }
        }

        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return

            if (scrimL > 0) {
                canvas.drawRect(0f, 0f, scrimL.toFloat().coerceAtMost(w), h, paint)
            }
            if (scrimT > 0) {
                canvas.drawRect(0f, 0f, w, scrimT.toFloat().coerceAtMost(h), paint)
            }
            if (scrimR > 0) {
                canvas.drawRect((w - scrimR).coerceAtLeast(0f), 0f, w, h, paint)
            }
            if (scrimB > 0) {
                canvas.drawRect(0f, (h - scrimB).coerceAtLeast(0f), w, h, paint)
            }
            if (!cornersPath.isEmpty) {
                canvas.drawPath(cornersPath, paint)
            }
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private class DecorState {
        var packageName: String = ""
        var targetSdkVersion: Int = 0
        var lastDisplayId: Int = Display.DEFAULT_DISPLAY
        var lastRotation: Int = -1
        var roundedCorners: Boolean = PrefsContract.DEFAULT_BLACK_BAR_ROUNDED_CORNERS
        var lastRawInsets: WindowInsets? = null
        var targetViewRef: WeakReference<View>? = null
        var basePadding: Rect? = null
        var appliedPadding: Rect = Rect()
        var appliedCutoutInset: Rect = Rect()
        var appliedScrim: Rect = Rect()
        var hasAppliedLayout: Boolean = false
        var lastCornerSummary: String = "off"
        var decorLayoutListener: View.OnLayoutChangeListener? = null
        var targetLayoutListener: View.OnLayoutChangeListener? = null
        var attachedTargetRef: WeakReference<View>? = null
        var pendingRelayoutPost: Boolean = false
        var relayoutBurstCount: Int = 0
        var relayoutBurstStartMs: Long = 0L
        var lastLayoutLogKey: String? = null
        var lastPreMeasureLogKey: String? = null
        var overlayDrawable: BlackBarOverlayDrawable? = null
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

    fun excludeOverlayFromTransparentRegion(rootView: View, region: Region) {
        if (region.isEmpty) return
        val state = synchronized(decorStates) { decorStates[rootView] } ?: return
        val drawable = state.overlayDrawable ?: return
        val display = runCatching { rootView.display }.getOrNull()
        if (!isInternalCoverDisplay(display)) return
        drawable.excludeFromTransparentRegion(region)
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
        roundedCorners: Boolean,
        debugLogs: Boolean
    ) {
        val pkgName = activity.packageName ?: decorView?.context?.packageName.orEmpty()
        val targetSdk = runCatching {
            activity.applicationInfo?.targetSdkVersion
                ?: decorView?.context?.applicationInfo?.targetSdkVersion
                ?: 0
        }.getOrDefault(0)
        attachRootView(
            rootView = decorView,
            display = display,
            packageName = pkgName,
            targetSdkVersion = targetSdk,
            roundedCorners = roundedCorners,
            debugLogs = debugLogs
        )
    }

    fun attachRootView(
        rootView: View?,
        display: Display?,
        packageName: String,
        targetSdkVersion: Int,
        roundedCorners: Boolean,
        debugLogs: Boolean
    ) {
        if (rootView == null) return
        if (!isInternalCoverDisplay(display)) {
            restoreForDecorView(rootView)
            return
        }
        val activeDisplay = display!!
        val state = synchronized(decorStates) {
            decorStates.getOrPut(rootView) { DecorState() }
        }
        val rotation = runCatching { activeDisplay.rotation }.getOrDefault(-1)
        if (state.lastDisplayId != activeDisplay.displayId || state.lastRotation != rotation) {
            state.lastRawInsets = null
            state.lastLayoutLogKey = null
            state.lastPreMeasureLogKey = null
        }
        if (packageName.isNotEmpty()) state.packageName = packageName
        if (targetSdkVersion > 0) state.targetSdkVersion = targetSdkVersion
        state.lastDisplayId = activeDisplay.displayId
        state.lastRotation = rotation
        state.roundedCorners = roundedCorners

        val targetView = findContentContainer(rootView)
        ensureLayoutListeners(rootView, targetView, state, debugLogs)

        val rawInsets = state.lastRawInsets ?: readRawRootWindowInsets(rootView)
        applyDynamicPaddingAndOverlay(
            decorView = rootView,
            targetView = targetView,
            display = activeDisplay,
            state = state,
            rawInsets = rawInsets,
            fromLayout = false,
            fromMeasure = false,
            effectiveW = rootView.width,
            effectiveH = rootView.height,
            debugLogs = debugLogs
        )
    }

    /**
     * Runs synchronously inside ViewRootImpl.performMeasure(wSpec, hSpec) AFTER relayoutWindow()
     * has finalized the window dimensions, but BEFORE child Views are measured or SurfaceView
     * allocates its initial BLAST/Vulkan swapchain.
     */
    fun onBeforePerformMeasure(
        rootView: View,
        display: Display?,
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
        roundedCorners: Boolean,
        debugLogs: Boolean,
        onLeftCoverDisplay: (() -> Unit)? = null
    ) {
        if (!isInternalCoverDisplay(display)) {
            if (isRegisteredDecorView(rootView)) {
                restoreForDecorView(rootView)
                onLeftCoverDisplay?.invoke()
            }
            return
        }

        // Only pre-measure exact full-window specs (MATCH_PARENT); skip WRAP_CONTENT popups/toolbars.
        val wMode = View.MeasureSpec.getMode(widthMeasureSpec)
        val hMode = View.MeasureSpec.getMode(heightMeasureSpec)
        if (wMode != View.MeasureSpec.EXACTLY || hMode != View.MeasureSpec.EXACTLY) {
            return
        }

        val measuredW = View.MeasureSpec.getSize(widthMeasureSpec)
        val measuredH = View.MeasureSpec.getSize(heightMeasureSpec)
        if (measuredW <= 0 || measuredH <= 0) return

        val activeDisplay = display!!
        val state = synchronized(decorStates) {
            decorStates.getOrPut(rootView) { DecorState() }
        }
        val pkgName = rootView.context?.packageName.orEmpty()
        val targetSdk = runCatching { rootView.context?.applicationInfo?.targetSdkVersion ?: 0 }
            .getOrDefault(0)
        val rotation = runCatching { activeDisplay.rotation }.getOrDefault(-1)
        if (state.lastDisplayId != activeDisplay.displayId || state.lastRotation != rotation) {
            state.lastLayoutLogKey = null
            state.lastPreMeasureLogKey = null
        }
        if (pkgName.isNotEmpty()) state.packageName = pkgName
        if (targetSdk > 0) state.targetSdkVersion = targetSdk
        state.lastDisplayId = activeDisplay.displayId
        state.lastRotation = rotation
        state.roundedCorners = roundedCorners

        val targetView = findContentContainer(rootView)
        ensureLayoutListeners(rootView, targetView, state, debugLogs)

        val rawInsets = state.lastRawInsets ?: readRawRootWindowInsets(rootView)
        applyDynamicPaddingAndOverlay(
            decorView = rootView,
            targetView = targetView,
            display = activeDisplay,
            state = state,
            rawInsets = rawInsets,
            fromLayout = false,
            fromMeasure = true,
            effectiveW = measuredW,
            effectiveH = measuredH,
            debugLogs = debugLogs
        )
    }

    fun onDecorDispatchApplyInsets(
        decorView: View,
        rawInsets: WindowInsets,
        roundedCorners: Boolean,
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
            state.lastPreMeasureLogKey = null
        }
        if (pkgName.isNotEmpty()) state.packageName = pkgName
        if (targetSdk > 0) state.targetSdkVersion = targetSdk
        state.lastDisplayId = display.displayId
        state.lastRotation = rotation
        state.roundedCorners = roundedCorners
        state.lastRawInsets = rawInsets

        val targetView = findContentContainer(decorView)
        ensureLayoutListeners(decorView, targetView, state, debugLogs)

        applyDynamicPaddingAndOverlay(
            decorView = decorView,
            targetView = targetView,
            display = display,
            state = state,
            rawInsets = rawInsets,
            fromLayout = false,
            fromMeasure = false,
            effectiveW = decorView.width,
            effectiveH = decorView.height,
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
        if (!state.hasAppliedLayout) return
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
        detachLayoutListeners(state, decorView)
        clearAppliedPadding(state)
        removeOverlayDrawable(state, decorView)
    }

    private fun findContentContainer(decorView: View): View {
        return decorView.findViewById<View>(android.R.id.content) ?: decorView
    }

    private fun ensureLayoutListeners(
        decorView: View,
        targetView: View,
        state: DecorState,
        debugLogs: Boolean
    ) {
        if (state.decorLayoutListener == null) {
            val decorListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                runCatching {
                    val activeTarget = findContentContainer(decorView)
                    handleLayoutChange(decorView, activeTarget, state, debugLogs)
                }
            }
            state.decorLayoutListener = decorListener
            decorView.addOnLayoutChangeListener(decorListener)
        }

        val prevTarget = state.attachedTargetRef?.get()
        if (prevTarget === targetView && state.targetLayoutListener != null) {
            return
        }
        if (prevTarget != null && prevTarget !== targetView) {
            clearAppliedPadding(state)
            state.basePadding = null
        }
        detachTargetListener(state)
        state.targetViewRef = WeakReference(targetView)
        if (state.basePadding == null) {
            state.basePadding = Rect(
                targetView.paddingLeft,
                targetView.paddingTop,
                targetView.paddingRight,
                targetView.paddingBottom
            )
        }
        if (targetView !== decorView) {
            val targetListener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                runCatching {
                    handleLayoutChange(decorView, v, state, debugLogs)
                }
            }
            state.targetLayoutListener = targetListener
            state.attachedTargetRef = WeakReference(targetView)
            targetView.addOnLayoutChangeListener(targetListener)
        }
    }

    private fun detachTargetListener(state: DecorState) {
        val prev = state.attachedTargetRef?.get()
        val listener = state.targetLayoutListener
        if (prev != null && listener != null) {
            runCatching { prev.removeOnLayoutChangeListener(listener) }
        }
        state.attachedTargetRef = null
        state.targetLayoutListener = null
    }

    private fun detachLayoutListeners(state: DecorState, decorView: View) {
        val decorListener = state.decorLayoutListener
        if (decorListener != null) {
            runCatching { decorView.removeOnLayoutChangeListener(decorListener) }
        }
        state.decorLayoutListener = null
        detachTargetListener(state)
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
        state.appliedScrim.setEmpty()
        state.hasAppliedLayout = false
    }

    private fun handleLayoutChange(
        decorView: View,
        targetView: View,
        state: DecorState,
        debugLogs: Boolean
    ) {
        val display = runCatching { decorView.display }.getOrNull() ?: return
        if (!isInternalCoverDisplay(display)) {
            restoreForDecorView(decorView)
            return
        }
        val rawInsets = state.lastRawInsets ?: readRawRootWindowInsets(decorView)
        applyDynamicPaddingAndOverlay(
            decorView = decorView,
            targetView = targetView,
            display = display,
            state = state,
            rawInsets = rawInsets,
            fromLayout = true,
            fromMeasure = false,
            effectiveW = decorView.width,
            effectiveH = decorView.height,
            debugLogs = debugLogs
        )
    }

    private fun applyDynamicPaddingAndOverlay(
        decorView: View,
        targetView: View,
        display: Display,
        state: DecorState,
        rawInsets: WindowInsets?,
        fromLayout: Boolean,
        fromMeasure: Boolean,
        effectiveW: Int,
        effectiveH: Int,
        debugLogs: Boolean
    ) {
        // Wait until we have real window dimensions (either from performMeasure or post-layout).
        if (effectiveW <= 0 || effectiveH <= 0) {
            return
        }

        val geometry = measureCutoutGeometry(decorView, display, rawInsets, effectiveW, effectiveH)
        val rawCut = geometry.rawCutout
        val uncovered = geometry.uncoveredCutout

        // Skip small floating windows / toolbars / centered compact dialogs (e.g. WPS 108x324).
        if (!isFullCoverWindow(effectiveW, effectiveH, rawCut, geometry.maxBounds)) {
            if (state.hasAppliedLayout || state.overlayDrawable != null) {
                clearAppliedPadding(state)
                removeOverlayDrawable(state, decorView)
            }
            return
        }

        val already = computeAlreadyInset(decorView, targetView, effectiveW, effectiveH)

        val padL = (uncovered.left - already.left).coerceAtLeast(0)
        val padT = (uncovered.top - already.top).coerceAtLeast(0)
        val padR = (uncovered.right - already.right).coerceAtLeast(0)
        val padB = (uncovered.bottom - already.bottom).coerceAtLeast(0)

        // Overlay scrim always covers the full uncovered cutout strip inside DecorView
        // (even when content was already pre-inset inside DecorView, as in WPS Office).
        val scrimL = uncovered.left
        val scrimT = uncovered.top
        val scrimR = uncovered.right
        val scrimB = uncovered.bottom

        val base = state.basePadding ?: Rect(
            targetView.paddingLeft,
            targetView.paddingTop,
            targetView.paddingRight,
            targetView.paddingBottom
        ).also { state.basePadding = it }

        val targetL = maxOf(base.left, padL)
        val targetT = maxOf(base.top, padT)
        val targetR = maxOf(base.right, padR)
        val targetB = maxOf(base.bottom, padB)

        val prevApplied = Rect(state.appliedCutoutInset)
        state.appliedPadding.set(targetL, targetT, targetR, targetB)
        state.appliedCutoutInset.set(padL, padT, padR, padB)
        state.appliedScrim.set(scrimL, scrimT, scrimR, scrimB)
        state.hasAppliedLayout = true

        updateOverlayDrawable(
            decorView = decorView,
            display = display,
            state = state,
            rawInsets = rawInsets,
            rawCutout = rawCut,
            effectiveW = effectiveW,
            effectiveH = effectiveH,
            scrimL = scrimL,
            scrimT = scrimT,
            scrimR = scrimR,
            scrimB = scrimB
        )

        val paddingMatches = targetView.paddingLeft == targetL &&
            targetView.paddingTop == targetT &&
            targetView.paddingRight == targetR &&
            targetView.paddingBottom == targetB

        if (paddingMatches) {
            state.relayoutBurstCount = 0
            if (prevApplied != state.appliedCutoutInset) {
                if (fromLayout || fromMeasure) {
                    decorView.post { runCatching { decorView.requestApplyInsets() } }
                } else {
                    decorView.requestApplyInsets()
                }
            }
            if (!fromMeasure) {
                maybeLogLayout(decorView, targetView, state, debugLogs)
            }
            return
        }

        if (!fromLayout) {
            targetView.setPadding(targetL, targetT, targetR, targetB)
            if (fromMeasure) {
                maybeLogPreMeasure(decorView, effectiveW, effectiveH, targetL, targetT, targetR, targetB, state, debugLogs)
                if (prevApplied != state.appliedCutoutInset) {
                    decorView.post { runCatching { decorView.requestApplyInsets() } }
                }
            } else {
                if (prevApplied != state.appliedCutoutInset) {
                    decorView.requestApplyInsets()
                }
                maybeLogLayout(decorView, targetView, state, debugLogs)
            }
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
                val activeDisplay = decorView.display ?: return@runCatching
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

    private fun isFullCoverWindow(
        effectiveW: Int,
        effectiveH: Int,
        rawCutout: Rect,
        maxBounds: Rect?
    ): Boolean {
        if (effectiveW <= 0 || effectiveH <= 0) return false
        if (maxBounds != null && maxBounds.width() > 0 && maxBounds.height() > 0) {
            val safeW = (maxBounds.width() - rawCutout.left - rawCutout.right).coerceAtLeast(1)
            val safeH = (maxBounds.height() - rawCutout.top - rawCutout.bottom).coerceAtLeast(1)
            val minW = (safeW * FULL_COVER_WINDOW_RATIO).roundToInt()
            val minH = (safeH * FULL_COVER_WINDOW_RATIO).roundToInt()
            return effectiveW >= minW && effectiveH >= minH
        }
        return effectiveW >= 300 && effectiveH >= 300
    }

    /**
     * Measures both the hardware DisplayCutout (rawCutout) and how much of it still overlaps
     * the window after subtracting any clipping already done by WMS.
     */
    @Suppress("DEPRECATION")
    private fun measureCutoutGeometry(
        decorView: View,
        display: Display,
        rawInsets: WindowInsets?,
        effectiveW: Int,
        effectiveH: Int
    ): CutoutGeometry {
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
            else -> return CutoutGeometry(Rect(), Rect(), maxBounds)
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

        if (maxBounds != null && effectiveW > 0 && effectiveH > 0) {
            val missingH = (maxBounds.height() - effectiveH).coerceAtLeast(0)
            val missingW = (maxBounds.width() - effectiveW).coerceAtLeast(0)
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

        val uncovered = Rect(
            (rawRect.left - winGapL).coerceAtLeast(0),
            (rawRect.top - winGapT).coerceAtLeast(0),
            (rawRect.right - winGapR).coerceAtLeast(0),
            (rawRect.bottom - winGapB).coerceAtLeast(0)
        )
        return CutoutGeometry(rawCutout = rawRect, uncoveredCutout = uncovered, maxBounds = maxBounds)
    }

    private fun updateOverlayDrawable(
        decorView: View,
        display: Display,
        state: DecorState,
        rawInsets: WindowInsets?,
        rawCutout: Rect,
        effectiveW: Int,
        effectiveH: Int,
        scrimL: Int,
        scrimT: Int,
        scrimR: Int,
        scrimB: Int
    ) {
        var rTL = 0
        var rTR = 0
        var rBR = 0
        var rBL = 0

        if (!state.roundedCorners) {
            state.lastCornerSummary = "off"
        } else {
            val needTL = rawCutout.top > 0 || rawCutout.left > 0
            val needTR = rawCutout.top > 0 || rawCutout.right > 0
            val needBR = rawCutout.bottom > 0 || rawCutout.right > 0
            val needBL = rawCutout.bottom > 0 || rawCutout.left > 0

            val logParts = ArrayList<String>(4)
            if (needTL) {
                val res = resolveCornerRadius(decorView, display, rawInsets, CORNER_TOP_LEFT, rawCutout, effectiveW, effectiveH)
                rTL = res.radiusPx
                if (rTL > 0) logParts.add("TL=${rTL}px(${res.source})")
            }
            if (needTR) {
                val res = resolveCornerRadius(decorView, display, rawInsets, CORNER_TOP_RIGHT, rawCutout, effectiveW, effectiveH)
                rTR = res.radiusPx
                if (rTR > 0) logParts.add("TR=${rTR}px(${res.source})")
            }
            if (needBR) {
                val res = resolveCornerRadius(decorView, display, rawInsets, CORNER_BOTTOM_RIGHT, rawCutout, effectiveW, effectiveH)
                rBR = res.radiusPx
                if (rBR > 0) logParts.add("BR=${rBR}px(${res.source})")
            }
            if (needBL) {
                val res = resolveCornerRadius(decorView, display, rawInsets, CORNER_BOTTOM_LEFT, rawCutout, effectiveW, effectiveH)
                rBL = res.radiusPx
                if (rBL > 0) logParts.add("BL=${rBL}px(${res.source})")
            }
            state.lastCornerSummary = if (logParts.isEmpty()) "none" else logParts.joinToString(",")
        }

        val hasVisual = scrimL > 0 || scrimT > 0 || scrimR > 0 || scrimB > 0 ||
            rTL > 0 || rTR > 0 || rBR > 0 || rBL > 0

        if (!hasVisual) {
            removeOverlayDrawable(state, decorView)
            return
        }

        var drawable = state.overlayDrawable
        var newlyAdded = false
        if (drawable == null) {
            drawable = BlackBarOverlayDrawable()
            state.overlayDrawable = drawable
            runCatching { decorView.overlay.add(drawable) }
            newlyAdded = true
        }

        val changed = drawable.updateGeometry(
            width = effectiveW,
            height = effectiveH,
            left = scrimL,
            top = scrimT,
            right = scrimR,
            bottom = scrimB,
            rTL = rTL,
            rTR = rTR,
            rBR = rBR,
            rBL = rBL
        )
        if (changed || newlyAdded) {
            decorView.invalidate()
            scheduleTransparentRegionRefresh(decorView)
        }
    }

    private fun removeOverlayDrawable(state: DecorState, decorView: View) {
        val existing = state.overlayDrawable ?: return
        state.overlayDrawable = null
        runCatching { decorView.overlay.remove(existing) }
        decorView.invalidate()
        scheduleTransparentRegionRefresh(decorView)
    }

    private fun scheduleTransparentRegionRefresh(decorView: View) {
        decorView.post {
            runCatching {
                decorView.parent?.requestTransparentRegion(decorView)
            }
        }
    }

    /**
     * Resolves a symmetrical physical corner radius in window pixels by mirroring the opposite
     * intact corner of the glass via Android 12+ RoundedCorner API (WindowInsets -> Display -> dp fallback).
     */
    @Suppress("DEPRECATION")
    private fun resolveCornerRadius(
        decorView: View,
        display: Display,
        rawInsets: WindowInsets?,
        targetCorner: Int,
        rawCutout: Rect,
        effectiveW: Int,
        effectiveH: Int
    ): CornerRadiusResult {
        var resolved = 0
        var source = "fallback"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val preferredPos = oppositeRoundedCornerPosition(targetCorner, rawCutout)
            val allPositions = intArrayOf(
                preferredPos,
                RoundedCorner.POSITION_TOP_LEFT,
                RoundedCorner.POSITION_TOP_RIGHT,
                RoundedCorner.POSITION_BOTTOM_LEFT,
                RoundedCorner.POSITION_BOTTOM_RIGHT
            )

            // 1. Prefer WindowInsets.getRoundedCorner (already scaled for CompatSandbox)
            if (rawInsets != null) {
                for (pos in allPositions) {
                    val r = runCatching { rawInsets.getRoundedCorner(pos)?.radius ?: 0 }.getOrDefault(0)
                    if (r > 0) {
                        resolved = r
                        source = "winInsets"
                        break
                    }
                }
            }

            // 2. Fallback to Display.getRoundedCorner scaled to window coordinates
            if (resolved <= 0) {
                val wm = runCatching { decorView.context.getSystemService(WindowManager::class.java) }.getOrNull()
                val maxBounds = runCatching { wm?.maximumWindowMetrics?.bounds }.getOrNull()
                val scale = computeWindowScale(display, maxBounds)
                for (pos in allPositions) {
                    val r = runCatching { display.getRoundedCorner(pos)?.radius ?: 0 }.getOrDefault(0)
                    if (r > 0) {
                        resolved = (r * scale).roundToInt()
                        source = "display"
                        break
                    }
                }
            }
        }

        // 3. Universal dp fallback for Android 11 (API 30) or ROMs reporting 0 for cover display
        if (resolved <= 0) {
            resolved = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                FALLBACK_CORNER_RADIUS_DP,
                decorView.resources.displayMetrics
            ).roundToInt()
            source = "fallback"
        }

        val maxLimit = if (effectiveW > 0 && effectiveH > 0) {
            minOf(effectiveW, effectiveH) / 4
        } else {
            resolved
        }
        val clamped = resolved.coerceIn(0, maxOf(maxLimit, 0))
        return CornerRadiusResult(clamped, source)
    }

    private fun oppositeRoundedCornerPosition(targetCorner: Int, rawCutout: Rect): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 0
        val verticalCutout = rawCutout.bottom > 0 || rawCutout.top > 0
        return when (targetCorner) {
            CORNER_BOTTOM_LEFT -> if (verticalCutout) {
                RoundedCorner.POSITION_TOP_LEFT
            } else {
                RoundedCorner.POSITION_BOTTOM_RIGHT
            }
            CORNER_BOTTOM_RIGHT -> if (verticalCutout) {
                RoundedCorner.POSITION_TOP_RIGHT
            } else {
                RoundedCorner.POSITION_BOTTOM_LEFT
            }
            CORNER_TOP_LEFT -> if (verticalCutout) {
                RoundedCorner.POSITION_BOTTOM_LEFT
            } else {
                RoundedCorner.POSITION_TOP_RIGHT
            }
            else -> if (verticalCutout) {
                RoundedCorner.POSITION_BOTTOM_RIGHT
            } else {
                RoundedCorner.POSITION_TOP_LEFT
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun computeWindowScale(display: Display, maxBounds: Rect?): Float {
        if (maxBounds == null || maxBounds.width() <= 0 || maxBounds.height() <= 0) return 1f
        val realSize = Point()
        runCatching { display.getRealSize(realSize) }
        if (realSize.x <= 0 || realSize.y <= 0) return 1f
        if (maxBounds.width() == realSize.x && maxBounds.height() == realSize.y) return 1f
        return maxBounds.width().toFloat() / realSize.x.toFloat()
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

    private fun computeAlreadyInset(
        decorView: View,
        targetView: View,
        effectiveW: Int,
        effectiveH: Int
    ): Rect {
        if (targetView === decorView) {
            return Rect()
        }
        if (decorView.width == effectiveW &&
            decorView.height == effectiveH &&
            decorView.width > 0 &&
            decorView.height > 0 &&
            targetView.width > 0 &&
            targetView.height > 0
        ) {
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

        // Before first layout (or while window size is changing in performMeasure),
        // sum ancestor margins/paddings up to DecorView (e.g. DecorView.updateColorViews bottomMargin in WPS).
        var insetL = 0
        var insetT = 0
        var insetR = 0
        var insetB = 0
        var current: View? = targetView
        var depth = 0
        while (current != null && current !== decorView && depth < 16) {
            val lp = current.layoutParams as? ViewGroup.MarginLayoutParams
            if (lp != null) {
                insetL += lp.leftMargin.coerceAtLeast(0)
                insetT += lp.topMargin.coerceAtLeast(0)
                insetR += lp.rightMargin.coerceAtLeast(0)
                insetB += lp.bottomMargin.coerceAtLeast(0)
            }
            val parent = current.parent as? View ?: break
            insetL += parent.paddingLeft.coerceAtLeast(0)
            insetT += parent.paddingTop.coerceAtLeast(0)
            insetR += parent.paddingRight.coerceAtLeast(0)
            insetB += parent.paddingBottom.coerceAtLeast(0)
            current = parent
            depth++
        }
        return Rect(insetL, insetT, insetR, insetB)
    }

    private fun hasPositiveInsets(cutout: DisplayCutout): Boolean {
        return cutout.safeInsetLeft > 0 ||
            cutout.safeInsetTop > 0 ||
            cutout.safeInsetRight > 0 ||
            cutout.safeInsetBottom > 0
    }

    private fun maybeLogPreMeasure(
        decorView: View,
        measuredW: Int,
        measuredH: Int,
        padL: Int,
        padT: Int,
        padR: Int,
        padB: Int,
        state: DecorState,
        debugLogs: Boolean
    ) {
        if (!debugLogs) return
        val winType = (decorView.layoutParams as? WindowManager.LayoutParams)?.type ?: 0
        val scrim = state.appliedScrim
        val key = "${state.packageName}|${state.lastDisplayId}|$winType|${measuredW}x$measuredH|" +
            "$padL,$padT,$padR,$padB|${scrim.left},${scrim.top},${scrim.right},${scrim.bottom}|${state.lastCornerSummary}"
        if (state.lastPreMeasureLogKey == key) return
        state.lastPreMeasureLogKey = key
        XposedBridge.log(
            "$LOG_TAG PreMeasure: pkg=${state.packageName}, targetSdk=${state.targetSdkVersion}, " +
                "displayId=${state.lastDisplayId}, ty=$winType, measured=${measuredW}x$measuredH, " +
                "pad=($padL,$padT,$padR,$padB), " +
                "scrim=(${scrim.left},${scrim.top},${scrim.right},${scrim.bottom}), " +
                "corners=[${state.lastCornerSummary}]"
        )
    }

    private fun maybeLogLayout(
        decorView: View,
        targetView: View,
        state: DecorState,
        debugLogs: Boolean
    ) {
        if (!debugLogs || decorView.width <= 0 || decorView.height <= 0) {
            return
        }
        val sv = findFirstSurfaceView(decorView)
        val svDesc = if (sv != null) "${sv.width}x${sv.height}" else "none"
        val applied = state.appliedCutoutInset
        val scrim = state.appliedScrim
        val winType = (decorView.layoutParams as? WindowManager.LayoutParams)?.type ?: 0
        val key = "${state.packageName}|${state.lastDisplayId}|$winType|" +
            "${decorView.width}x${decorView.height}|${targetView.width}x${targetView.height}|" +
            "${applied.left},${applied.top},${applied.right},${applied.bottom}|" +
            "${scrim.left},${scrim.top},${scrim.right},${scrim.bottom}|$svDesc|${state.lastCornerSummary}"
        if (state.lastLayoutLogKey == key) return
        state.lastLayoutLogKey = key
        XposedBridge.log(
            "$LOG_TAG Layout: pkg=${state.packageName}, targetSdk=${state.targetSdkVersion}, " +
                "displayId=${state.lastDisplayId}, ty=$winType, " +
                "decor=${decorView.width}x${decorView.height}, " +
                "content=${targetView.width}x${targetView.height} " +
                "pad=(${targetView.paddingLeft},${targetView.paddingTop},${targetView.paddingRight},${targetView.paddingBottom}), " +
                "applied=(${applied.left},${applied.top},${applied.right},${applied.bottom}), " +
                "scrim=(${scrim.left},${scrim.top},${scrim.right},${scrim.bottom}), " +
                "corners=[${state.lastCornerSummary}], surfaceView=$svDesc"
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