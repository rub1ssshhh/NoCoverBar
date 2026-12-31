package io.github.rub1ssshhh.nocoverbar

import android.graphics.Insets
import android.graphics.Rect
import android.view.WindowInsets

/**
 * Pure WindowInsets sanitization helpers for both Remove Bar and Black Bar modes across all 4 rotations.
 */
internal object InsetsSanitizer {

    /**
     * Backward-compatible entry point delegating to 4-sided cover inset stripping.
     */
    fun stripBottomCoverInsets(
        insets: WindowInsets,
        preserveFullscreenCutout: Boolean,
        isFullscreenWindow: Boolean
    ): WindowInsets = stripCoverInsets(insets, preserveFullscreenCutout, isFullscreenWindow)

    /**
     * Remove Bar mode:
     * - Strips displayCutout on whichever edge(s) have a hardware cutout (0/90/180/270 deg).
     * - Strips navigationBars and tappableElement on the bottom edge (gesture bar / cover bar)
     *   and on any active cutout edge.
     * - Preserves IME, statusBars, systemGestures, mandatorySystemGestures, and captionBar.
     * - When preserveFullscreenCutout && isFullscreenWindow, leaves insets untouched so fullscreen
     *   media players, games, and PDF viewers keep controls clear of the camera lenses.
     */
    fun stripCoverInsets(
        insets: WindowInsets,
        preserveFullscreenCutout: Boolean,
        isFullscreenWindow: Boolean
    ): WindowInsets {
        if (preserveFullscreenCutout && isFullscreenWindow) {
            return insets
        }

        val navType = WindowInsets.Type.navigationBars()
        val cutoutType = WindowInsets.Type.displayCutout()
        val tappableType = WindowInsets.Type.tappableElement()

        val nav = insets.getInsets(navType)
        val navIgn = insets.getInsetsIgnoringVisibility(navType)
        val cutout = insets.getInsets(cutoutType)
        val cutoutIgn = insets.getInsetsIgnoringVisibility(cutoutType)
        val tappable = insets.getInsets(tappableType)
        val tappableIgn = insets.getInsetsIgnoringVisibility(tappableType)
        val safeCutout = insets.displayCutout

        val cutL = maxOf(cutout.left, cutoutIgn.left, safeCutout?.safeInsetLeft ?: 0)
        val cutT = maxOf(cutout.top, cutoutIgn.top, safeCutout?.safeInsetTop ?: 0)
        val cutR = maxOf(cutout.right, cutoutIgn.right, safeCutout?.safeInsetRight ?: 0)
        val cutB = maxOf(cutout.bottom, cutoutIgn.bottom, safeCutout?.safeInsetBottom ?: 0)

        val stripL = cutL > 0
        val stripT = cutT > 0
        val stripR = cutR > 0
        val stripB = true // Always remove bottom gesture bar / cover bar in Remove Bar mode

        val newNav = zeroSides(nav, stripL, stripT, stripR, stripB)
        val newNavIgn = zeroSides(navIgn, stripL, stripT, stripR, stripB)
        val newCutout = zeroSides(cutout, stripL, stripT, stripR, stripB)
        val newCutoutIgn = zeroSides(cutoutIgn, stripL, stripT, stripR, stripB)
        val newTappable = zeroSides(tappable, stripL, stripT, stripR, stripB)
        val newTappableIgn = zeroSides(tappableIgn, stripL, stripT, stripR, stripB)

        val hasSafeCutout = safeCutout != null &&
            (safeCutout.safeInsetLeft > 0 || safeCutout.safeInsetTop > 0 ||
                safeCutout.safeInsetRight > 0 || safeCutout.safeInsetBottom > 0)

        val changed = newNav != nav ||
            newNavIgn != navIgn ||
            newCutout != cutout ||
            newCutoutIgn != cutoutIgn ||
            newTappable != tappable ||
            newTappableIgn != tappableIgn ||
            hasSafeCutout

        if (!changed) {
            return insets
        }

        val builder = WindowInsets.Builder(insets)
            .setInsets(navType, newNav)
            .setInsetsIgnoringVisibility(navType, newNavIgn)
            .setInsets(cutoutType, newCutout)
            .setInsetsIgnoringVisibility(cutoutType, newCutoutIgn)
            .setInsets(tappableType, newTappable)
            .setInsetsIgnoringVisibility(tappableType, newTappableIgn)

        if (hasSafeCutout) {
            builder.setDisplayCutout(null)
        }

        return builder.build()
    }

    /**
     * Black Bar mode:
     * Subtracts the cutout padding already applied to android.R.id.content so apps do not
     * double-inset their own views on top of the black bar.
     */
    fun stripAppliedBlackBarInsets(insets: WindowInsets, applied: Rect): WindowInsets {
        if (applied.left <= 0 && applied.top <= 0 && applied.right <= 0 && applied.bottom <= 0) {
            return insets
        }

        val navType = WindowInsets.Type.navigationBars()
        val cutoutType = WindowInsets.Type.displayCutout()
        val tappableType = WindowInsets.Type.tappableElement()

        val nav = insets.getInsets(navType)
        val navIgn = insets.getInsetsIgnoringVisibility(navType)
        val cutout = insets.getInsets(cutoutType)
        val cutoutIgn = insets.getInsetsIgnoringVisibility(cutoutType)
        val tappable = insets.getInsets(tappableType)
        val tappableIgn = insets.getInsetsIgnoringVisibility(tappableType)

        val newNav = subtractInsets(nav, applied)
        val newNavIgn = subtractInsets(navIgn, applied)
        val newCutout = subtractInsets(cutout, applied)
        val newCutoutIgn = subtractInsets(cutoutIgn, applied)
        val newTappable = subtractInsets(tappable, applied)
        val newTappableIgn = subtractInsets(tappableIgn, applied)

        val safeCutout = insets.displayCutout
        val shouldClearSafeCutout = safeCutout != null &&
            (safeCutout.safeInsetLeft - applied.left).coerceAtLeast(0) == 0 &&
            (safeCutout.safeInsetTop - applied.top).coerceAtLeast(0) == 0 &&
            (safeCutout.safeInsetRight - applied.right).coerceAtLeast(0) == 0 &&
            (safeCutout.safeInsetBottom - applied.bottom).coerceAtLeast(0) == 0 &&
            (safeCutout.safeInsetLeft > 0 || safeCutout.safeInsetTop > 0 ||
                safeCutout.safeInsetRight > 0 || safeCutout.safeInsetBottom > 0)

        val changed = newNav != nav ||
            newNavIgn != navIgn ||
            newCutout != cutout ||
            newCutoutIgn != cutoutIgn ||
            newTappable != tappable ||
            newTappableIgn != tappableIgn ||
            shouldClearSafeCutout

        if (!changed) {
            return insets
        }

        val builder = WindowInsets.Builder(insets)
            .setInsets(navType, newNav)
            .setInsetsIgnoringVisibility(navType, newNavIgn)
            .setInsets(cutoutType, newCutout)
            .setInsetsIgnoringVisibility(cutoutType, newCutoutIgn)
            .setInsets(tappableType, newTappable)
            .setInsetsIgnoringVisibility(tappableType, newTappableIgn)

        if (shouldClearSafeCutout) {
            builder.setDisplayCutout(null)
        }

        return builder.build()
    }

    private fun zeroSides(
        src: Insets,
        left: Boolean,
        top: Boolean,
        right: Boolean,
        bottom: Boolean
    ): Insets {
        val l = if (left) 0 else src.left
        val t = if (top) 0 else src.top
        val r = if (right) 0 else src.right
        val b = if (bottom) 0 else src.bottom
        if (l == src.left && t == src.top && r == src.right && b == src.bottom) return src
        return Insets.of(l, t, r, b)
    }

    private fun subtractInsets(src: Insets, applied: Rect): Insets {
        val l = (src.left - applied.left).coerceAtLeast(0)
        val t = (src.top - applied.top).coerceAtLeast(0)
        val r = (src.right - applied.right).coerceAtLeast(0)
        val b = (src.bottom - applied.bottom).coerceAtLeast(0)
        if (l == src.left && t == src.top && r == src.right && b == src.bottom) return src
        return Insets.of(l, t, r, b)
    }
}
