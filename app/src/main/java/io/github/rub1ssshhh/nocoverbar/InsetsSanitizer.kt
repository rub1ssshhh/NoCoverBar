package io.github.rub1ssshhh.nocoverbar

import android.graphics.Insets
import android.graphics.Rect
import android.view.DisplayCutout
import android.view.WindowInsets

/**
 * Sanitizes cover-screen WindowInsets for both "Remove bar" mode and "Black bar" mode
 * while keeping status bars, gesture zones, and IME usable.
 */
internal object InsetsSanitizer {

    private val STRIPPED_TYPES = intArrayOf(
        WindowInsets.Type.navigationBars(),
        WindowInsets.Type.displayCutout(),
        WindowInsets.Type.tappableElement()
    )

    fun stripBottomCoverInsets(
        insets: WindowInsets,
        preserveFullscreenCutout: Boolean,
        isFullscreenWindow: Boolean = false
    ): WindowInsets {
        if (preserveFullscreenCutout && isFullscreenWindow) {
            return insets
        }

        val navType = WindowInsets.Type.navigationBars()
        val cutoutType = WindowInsets.Type.displayCutout()
        val tappableType = WindowInsets.Type.tappableElement()

        val visibleNavBottom = insets.getInsets(navType).bottom
        val navIgnBottom = insets.getInsetsIgnoringVisibility(navType).bottom
        val cutoutBottom = insets.getInsets(cutoutType).bottom
        val cutoutIgnBottom = insets.getInsetsIgnoringVisibility(cutoutType).bottom
        val tappableBottom = insets.getInsets(tappableType).bottom
        val tappableIgnBottom = insets.getInsetsIgnoringVisibility(tappableType).bottom
        val safeCutoutBottom = insets.displayCutout?.safeInsetBottom ?: 0

        if (visibleNavBottom == 0 &&
            navIgnBottom == 0 &&
            cutoutBottom == 0 &&
            cutoutIgnBottom == 0 &&
            tappableBottom == 0 &&
            tappableIgnBottom == 0 &&
            safeCutoutBottom == 0
        ) {
            return insets
        }

        val builder = WindowInsets.Builder(insets)

        val cutout = insets.displayCutout
        if (cutout != null && cutout.safeInsetBottom > 0) {
            if (cutout.safeInsetLeft == 0 &&
                cutout.safeInsetTop == 0 &&
                cutout.safeInsetRight == 0
            ) {
                builder.setDisplayCutout(null)
            } else {
                val strippedCutout = DisplayCutout(
                    Insets.of(
                        cutout.safeInsetLeft,
                        cutout.safeInsetTop,
                        cutout.safeInsetRight,
                        0
                    ),
                    cutout.boundingRectLeft,
                    cutout.boundingRectTop,
                    cutout.boundingRectRight,
                    Rect()
                )
                builder.setDisplayCutout(strippedCutout)
            }
        }

        for (type in STRIPPED_TYPES) {
            val cur = insets.getInsets(type)
            if (cur.bottom != 0) {
                builder.setInsets(type, Insets.of(cur.left, cur.top, cur.right, 0))
            }
            val ign = insets.getInsetsIgnoringVisibility(type)
            if (ign.bottom != 0) {
                builder.setInsetsIgnoringVisibility(type, Insets.of(ign.left, ign.top, ign.right, 0))
            }
        }

        return builder.build()
    }

    /**
     * Strips cutout/navigation insets on sides already physically padded by BlackBarHelper
     * so edge-to-edge apps (Chrome, AIDA64, etc.) do not add a second duplicate bar.
     * Also trims IME bottom by the already-applied bottom padding to avoid a gap above keyboard.
     */
    fun stripAppliedBlackBarInsets(insets: WindowInsets, applied: Rect): WindowInsets {
        if (applied.left == 0 && applied.top == 0 && applied.right == 0 && applied.bottom == 0) {
            return insets
        }

        var changed = false
        val builder = WindowInsets.Builder(insets)

        val cutout = insets.displayCutout
        if (cutout != null) {
            val newL = if (applied.left > 0) 0 else cutout.safeInsetLeft
            val newT = if (applied.top > 0) 0 else cutout.safeInsetTop
            val newR = if (applied.right > 0) 0 else cutout.safeInsetRight
            val newB = if (applied.bottom > 0) 0 else cutout.safeInsetBottom
            if (newL != cutout.safeInsetLeft ||
                newT != cutout.safeInsetTop ||
                newR != cutout.safeInsetRight ||
                newB != cutout.safeInsetBottom
            ) {
                changed = true
                if (newL == 0 && newT == 0 && newR == 0 && newB == 0) {
                    builder.setDisplayCutout(null)
                } else {
                    builder.setDisplayCutout(
                        DisplayCutout(
                            Insets.of(newL, newT, newR, newB),
                            if (applied.left > 0) Rect() else cutout.boundingRectLeft,
                            if (applied.top > 0) Rect() else cutout.boundingRectTop,
                            if (applied.right > 0) Rect() else cutout.boundingRectRight,
                            if (applied.bottom > 0) Rect() else cutout.boundingRectBottom
                        )
                    )
                }
            }
        }

        for (type in STRIPPED_TYPES) {
            val cur = insets.getInsets(type)
            val newCur = zeroAppliedSides(cur, applied)
            if (newCur != cur) {
                changed = true
                builder.setInsets(type, newCur)
            }
            val ign = insets.getInsetsIgnoringVisibility(type)
            val newIgn = zeroAppliedSides(ign, applied)
            if (newIgn != ign) {
                changed = true
                builder.setInsetsIgnoringVisibility(type, newIgn)
            }
        }

        if (applied.bottom > 0) {
            val imeType = WindowInsets.Type.ime()
            val ime = insets.getInsets(imeType)
            if (ime.bottom > 0) {
                val trimmedBottom = (ime.bottom - applied.bottom).coerceAtLeast(0)
                if (trimmedBottom != ime.bottom) {
                    changed = true
                    builder.setInsets(
                        imeType,
                        Insets.of(ime.left, ime.top, ime.right, trimmedBottom)
                    )
                }
            }
        }

        return if (changed) builder.build() else insets
    }

    private fun zeroAppliedSides(src: Insets, applied: Rect): Insets {
        val l = if (applied.left > 0) 0 else src.left
        val t = if (applied.top > 0) 0 else src.top
        val r = if (applied.right > 0) 0 else src.right
        val b = if (applied.bottom > 0) 0 else src.bottom
        return if (l == src.left && t == src.top && r == src.right && b == src.bottom) {
            src
        } else {
            Insets.of(l, t, r, b)
        }
    }
}
