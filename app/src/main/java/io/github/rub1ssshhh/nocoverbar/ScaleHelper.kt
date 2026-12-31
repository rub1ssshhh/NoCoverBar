package io.github.rub1ssshhh.nocoverbar

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Per-app cover-screen smallestWidthDp / densityDpi scaling helper (App Scope only):
 * - Computes target densityDpi strictly from full windowConfiguration.bounds (invariant across
 *   all 4 rotations and Black Bar / Remove Bar transitions) and validates appBounds against the
 *   same Configuration to avoid intermediate CompatSandbox physical/sandboxed mismatches.
 * - Isolates Display.getMetrics buckets by window scale (e.g. Samsung CompatSandbox ~1282px vs
 *   physical 748px) so multiple ResourcesImpl instances inside one process never cross-contaminate.
 * - Mirrors the active cover densityDpi onto Application.getResources() while a scaled Activity
 *   is active on the cover screen and restores Application resources immediately on displayId == 0.
 * - Triggers a one-shot Activity.recreate() strictly when an Activity with custom smallestWidthDp
 *   crosses between cover and main displays (d1 <-> d0) so cached dp layouts rebuild cleanly,
 *   never firing on rotations within the same display.
 */
internal object ScaleHelper {

    private const val LOG_TAG = "[NoCoverBar-Scale]"
    private const val MIN_DPI = 120
    private const val MAX_DPI = 960

    private data class BaselineSpec(
        val origDpi: Int,
        val origSwDp: Int,
        val origWidthDp: Int,
        val origHeightDp: Int,
        val origScreenLayout: Int
    )

    private data class AppliedSpec(
        val targetSwDp: Int,
        val appliedDpi: Int,
        val appliedSwDp: Int,
        val appliedWidthDp: Int,
        val appliedHeightDp: Int
    )

    private data class DisplayScaleEntry(
        val fullShortPx: Int,
        val fullLongPx: Int,
        val targetDpi: Int
    )

    private data class WindowBoundsPair(
        val fullBounds: Rect,
        val appBounds: Rect
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    private val implToDisplayId = WeakHashMap<Any, Int>()
    private val implBaselines = WeakHashMap<Any, BaselineSpec>()
    private val implApplied = WeakHashMap<Any, AppliedSpec>()

    private val appBaselines = WeakHashMap<Any, BaselineSpec>()
    private val appMirroredSpec = WeakHashMap<Any, AppliedSpec>()

    private val activityStateLock = Any()
    private val activityInitialCoverState = WeakHashMap<Activity, Boolean>()
    private val activityWasScaled = WeakHashMap<Activity, Boolean>()
    private val activityRecreateScheduled = WeakHashMap<Activity, Boolean>()

    private val displayScaleBuckets = HashMap<Int, MutableList<DisplayScaleEntry>>()
    private val coverDisplayIdCache = ConcurrentHashMap<Int, Boolean>()

    private val activeKeyDisplayId = ThreadLocal<Int?>()
    private val internalMetricsCall = ThreadLocal<Boolean>()
    private val internalConfigUpdate = ThreadLocal<Boolean>()

    @Volatile
    private var lastLogKey: String? = null

    private val displayTypeInternal: Int by lazy {
        runCatching {
            XposedHelpers.getStaticIntField(Display::class.java, "TYPE_INTERNAL")
        }.getOrDefault(1)
    }

    fun isInternalConfigUpdate(): Boolean = internalConfigUpdate.get() == true

    fun isInternalMetricsCall(): Boolean = internalMetricsCall.get() == true

    fun registerDisplay(display: Display?) {
        if (display == null) return
        val id = display.displayId
        if (id == Display.DEFAULT_DISPLAY) {
            coverDisplayIdCache[id] = false
            return
        }
        coverDisplayIdCache[id] = BlackBarHelper.isInternalCoverDisplay(display)
    }

    fun pushPendingResourcesKey(key: Any?): Int? {
        val prev = activeKeyDisplayId.get()
        val displayId = extractDisplayIdFromKey(key)
        if (displayId != null) {
            activeKeyDisplayId.set(displayId)
        }
        return prev
    }

    fun popPendingResourcesKey(prev: Int?, key: Any?, resourcesImpl: Any?) {
        if (prev == null) {
            activeKeyDisplayId.remove()
        } else {
            activeKeyDisplayId.set(prev)
        }
        if (resourcesImpl != null) {
            val displayId = extractDisplayIdFromKey(key)
            if (displayId != null) {
                synchronized(implToDisplayId) {
                    implToDisplayId[resourcesImpl] = displayId
                }
            }
        }
    }

    fun isInternalCoverDisplayId(displayId: Int?): Boolean {
        if (displayId == null || displayId <= Display.DEFAULT_DISPLAY) return false
        coverDisplayIdCache[displayId]?.let { return it }

        val resolved = runCatching {
            val dmgClass = XposedHelpers.findClass(
                "android.hardware.display.DisplayManagerGlobal",
                null
            )
            val dmg = XposedHelpers.callStaticMethod(dmgClass, "getInstance") ?: return@runCatching null
            val info = runCatching {
                XposedHelpers.callMethod(dmg, "getDisplayInfo", displayId)
            }.getOrNull()
            if (info != null) {
                val type = runCatching { XposedHelpers.getIntField(info, "type") }.getOrNull()
                if (type != null) {
                    return@runCatching type == displayTypeInternal
                }
                val flags = runCatching { XposedHelpers.getIntField(info, "flags") }.getOrDefault(0)
                return@runCatching (flags and (Display.FLAG_PRESENTATION or Display.FLAG_PRIVATE)) == 0
            }
            val display = runCatching {
                XposedHelpers.callMethod(dmg, "getRealDisplay", displayId) as? Display
            }.getOrNull()
            if (display != null) {
                return@runCatching BlackBarHelper.isInternalCoverDisplay(display)
            }
            null
        }.getOrNull()

        if (resolved != null) {
            coverDisplayIdCache[displayId] = resolved
            return resolved
        }
        return false
    }

    /**
     * Called from ResourcesImpl.updateConfiguration(...) beforeHookedMethod.
     * Handles both mirrored Application ResourcesImpl and cover-display ResourcesImpl.
     */
    fun onBeforeUpdateResourcesImpl(
        resourcesImpl: Any,
        incomingConfig: Configuration?,
        config: AppConfig,
        packageName: String
    ): Configuration? {
        if (isInternalConfigUpdate()) return null

        val mirrored = synchronized(appMirroredSpec) { appMirroredSpec[resourcesImpl] }
        if (mirrored != null) {
            if (!config.enabled || !config.hasCustomSmallestWidth) {
                synchronized(appMirroredSpec) { appMirroredSpec.remove(resourcesImpl) }
                return null
            }
            val currentImplConfig = readImplConfiguration(resourcesImpl)
            val sourceConfig = incomingConfig ?: currentImplConfig ?: return null
            if (incomingConfig != null &&
                incomingConfig.densityDpi > 0 &&
                incomingConfig.densityDpi != mirrored.appliedDpi
            ) {
                synchronized(appBaselines) {
                    appBaselines[resourcesImpl] = captureBaseline(incomingConfig, currentImplConfig)
                }
            }
            return buildMirroredConfiguration(sourceConfig, currentImplConfig, mirrored)
        }

        val displayId = resolveDisplayIdForImpl(resourcesImpl)
        if (!isInternalCoverDisplayId(displayId)) return null
        if (!config.enabled || !config.hasCustomSmallestWidth) {
            clearDisplayScaleBuckets(displayId!!)
            synchronized(implApplied) { implApplied.remove(resourcesImpl) }
            return null
        }

        val currentImplConfig = readImplConfiguration(resourcesImpl)
        val sourceConfig = incomingConfig ?: currentImplConfig ?: return null

        return buildScaledConfigurationForImpl(
            resourcesImpl = resourcesImpl,
            displayId = displayId!!,
            sourceConfig = sourceConfig,
            fallbackConfig = currentImplConfig,
            targetSwDp = config.smallestWidthDp,
            packageName = packageName,
            debugLogs = config.debugLogs
        )
    }

    /**
     * Called from ResourcesImpl.updateConfiguration(...) afterHookedMethod to guarantee
     * mMetrics.density / densityDpi / scaledDensity match the scaled Configuration even on OEM ROMs.
     */
    fun onAfterUpdateResourcesImpl(
        resourcesImpl: Any,
        config: AppConfig
    ) {
        if (isInternalConfigUpdate()) return
        if (!config.enabled || !config.hasCustomSmallestWidth) return

        val mirrored = synchronized(appMirroredSpec) { appMirroredSpec[resourcesImpl] }
        if (mirrored != null) {
            syncImplMetrics(resourcesImpl, mirrored.appliedDpi)
            return
        }

        val displayId = resolveDisplayIdForImpl(resourcesImpl)
        if (!isInternalCoverDisplayId(displayId)) return

        val applied = synchronized(implApplied) { implApplied[resourcesImpl] } ?: return
        syncImplMetrics(resourcesImpl, applied.appliedDpi)
    }

    /**
     * Synchronizes Activity and Application resources for the active display and triggers a
     * one-shot Activity.recreate() strictly when crossing d1 <-> d0 with custom scaling involved.
     */
    fun syncActivityResources(
        activity: Activity,
        display: Display?,
        config: AppConfig,
        packageName: String,
        allowRecreate: Boolean = false
    ) {
        registerDisplay(display)
        val isCover = BlackBarHelper.isInternalCoverDisplay(display)
        val displayId = display?.displayId ?: Display.DEFAULT_DISPLAY

        val (initialIsCover, wasScaledBefore) = synchronized(activityStateLock) {
            val initial = activityInitialCoverState.getOrPut(activity) { isCover }
            val scaled = activityWasScaled[activity] == true
            initial to scaled
        }

        val activityImpl = runCatching { activity.resources }.getOrNull()?.let { readResourcesImpl(it) }
        val appliedSpec = syncContextResourcesInternal(
            context = activity,
            display = display,
            config = config,
            packageName = packageName
        )

        val scaleActiveOnCover = isCover && config.enabled && config.hasCustomSmallestWidth
        if (scaleActiveOnCover && appliedSpec != null) {
            synchronized(activityStateLock) {
                activityWasScaled[activity] = true
            }
            mirrorApplicationResources(
                application = activity.application,
                excludeImpl = activityImpl,
                spec = appliedSpec,
                displayId = displayId,
                packageName = packageName,
                debugLogs = config.debugLogs
            )
        } else {
            restoreApplicationResources(
                application = activity.application,
                excludeImpl = activityImpl,
                displayId = displayId,
                packageName = packageName,
                debugLogs = config.debugLogs
            )
        }

        if (allowRecreate) {
            maybeScheduleRecreateOnDisplayCross(
                activity = activity,
                initialIsCover = initialIsCover,
                currentIsCover = isCover,
                scaleActiveOnCover = scaleActiveOnCover,
                wasScaledBefore = wasScaledBefore,
                displayId = displayId,
                packageName = packageName,
                debugLogs = config.debugLogs
            )
        }
    }

    fun syncContextResources(
        context: Context?,
        display: Display?,
        config: AppConfig,
        packageName: String
    ) {
        syncContextResourcesInternal(context, display, config, packageName)
    }

    /**
     * Scales the Configuration passed into Activity.onConfigurationChanged(newConfig) in-place
     * before app code inspects newConfig.screenWidthDp / densityDpi, keeps Application resources
     * synchronized, and schedules a one-shot recreate if the Activity crossed d1 <-> d0.
     */
    fun onActivityConfigurationChanged(
        activity: Activity,
        newConfig: Configuration,
        display: Display?,
        config: AppConfig,
        packageName: String
    ) {
        registerDisplay(display)
        val isCover = BlackBarHelper.isInternalCoverDisplay(display)
        val displayId = display?.displayId ?: Display.DEFAULT_DISPLAY

        if (!isCover || !config.enabled || !config.hasCustomSmallestWidth) {
            syncActivityResources(
                activity = activity,
                display = display,
                config = config,
                packageName = packageName,
                allowRecreate = true
            )
            return
        }

        val (initialIsCover, wasScaledBefore) = synchronized(activityStateLock) {
            val initial = activityInitialCoverState.getOrPut(activity) { isCover }
            val scaled = activityWasScaled[activity] == true
            initial to scaled
        }

        val resources = runCatching { activity.resources }.getOrNull()
        val impl = if (resources != null) readResourcesImpl(resources) else null
        var appliedSpec: AppliedSpec? = null

        if (impl != null) {
            synchronized(implToDisplayId) { implToDisplayId[impl] = displayId }
            val scaled = buildScaledConfigurationForImpl(
                resourcesImpl = impl,
                displayId = displayId,
                sourceConfig = newConfig,
                fallbackConfig = readImplConfiguration(impl),
                targetSwDp = config.smallestWidthDp,
                packageName = packageName,
                debugLogs = config.debugLogs
            )
            if (scaled != null) {
                newConfig.densityDpi = scaled.densityDpi
                newConfig.screenWidthDp = scaled.screenWidthDp
                newConfig.screenHeightDp = scaled.screenHeightDp
                newConfig.smallestScreenWidthDp = scaled.smallestScreenWidthDp
                newConfig.screenLayout = scaled.screenLayout
                applyConfigurationToImpl(impl, scaled)
                appliedSpec = synchronized(implApplied) { implApplied[impl] }
            }
        }

        if (appliedSpec != null) {
            synchronized(activityStateLock) {
                activityWasScaled[activity] = true
            }
            mirrorApplicationResources(
                application = activity.application,
                excludeImpl = impl,
                spec = appliedSpec,
                displayId = displayId,
                packageName = packageName,
                debugLogs = config.debugLogs
            )
        }

        maybeScheduleRecreateOnDisplayCross(
            activity = activity,
            initialIsCover = initialIsCover,
            currentIsCover = true,
            scaleActiveOnCover = true,
            wasScaledBefore = wasScaledBefore,
            displayId = displayId,
            packageName = packageName,
            debugLogs = config.debugLogs
        )
    }

    /**
     * Keeps Display.getMetrics / getRealMetrics aligned with the overridden densityDpi
     * for apps that read density directly from Display (e.g. Chrome, Telegram), matching
     * by window scale bucket so CompatSandbox (~1282px) and physical (748px) metrics stay isolated.
     */
    fun onAfterDisplayGetMetrics(
        display: Display,
        outMetrics: DisplayMetrics,
        config: AppConfig
    ) {
        if (isInternalMetricsCall()) return
        if (!config.enabled || !config.hasCustomSmallestWidth) return
        if (!BlackBarHelper.isInternalCoverDisplay(display)) return
        registerDisplay(display)

        val displayId = display.displayId
        val mLong = maxOf(outMetrics.widthPixels, outMetrics.heightPixels)
        val mShort = minOf(outMetrics.widthPixels, outMetrics.heightPixels)

        var targetDpi = findBucketTargetDpi(displayId, mLong)
        if (targetDpi == null || targetDpi <= 0) {
            if (mShort > 0) {
                targetDpi = (mShort * 160f / config.smallestWidthDp.toFloat())
                    .roundToInt()
                    .coerceIn(MIN_DPI, MAX_DPI)
            }
        }
        if (targetDpi == null || targetDpi <= 0 || outMetrics.densityDpi == targetDpi) return

        val prevDensity = outMetrics.density
        val fontScale = if (prevDensity > 0f && outMetrics.scaledDensity > 0f) {
            (outMetrics.scaledDensity / prevDensity).coerceIn(0.5f, 3.0f)
        } else {
            1.0f
        }
        val newDensity = targetDpi / 160f
        outMetrics.densityDpi = targetDpi
        outMetrics.density = newDensity
        outMetrics.scaledDensity = newDensity * fontScale
        outMetrics.xdpi = targetDpi.toFloat()
        outMetrics.ydpi = targetDpi.toFloat()
    }

    private fun syncContextResourcesInternal(
        context: Context?,
        display: Display?,
        config: AppConfig,
        packageName: String
    ): AppliedSpec? {
        if (context == null) return null
        registerDisplay(display)
        val resources = runCatching { context.resources }.getOrNull() ?: return null
        val impl = readResourcesImpl(resources) ?: return null

        val displayId = display?.displayId ?: Display.DEFAULT_DISPLAY
        synchronized(implToDisplayId) {
            implToDisplayId[impl] = displayId
        }

        if (!BlackBarHelper.isInternalCoverDisplay(display)) {
            restoreImplIfNeeded(impl, displayId, packageName, config.debugLogs)
            return null
        }

        if (!config.enabled || !config.hasCustomSmallestWidth) {
            clearDisplayScaleBuckets(displayId)
            restoreImplIfNeeded(impl, displayId, packageName, config.debugLogs)
            return null
        }

        val currentCfg = readImplConfiguration(impl) ?: resources.configuration ?: return null
        val existingApplied = synchronized(implApplied) { implApplied[impl] }
        if (existingApplied != null &&
            existingApplied.targetSwDp == config.smallestWidthDp &&
            currentCfg.densityDpi == existingApplied.appliedDpi &&
            currentCfg.smallestScreenWidthDp == existingApplied.appliedSwDp
        ) {
            syncImplMetrics(impl, existingApplied.appliedDpi)
            return existingApplied
        }

        val scaled = buildScaledConfigurationForImpl(
            resourcesImpl = impl,
            displayId = displayId,
            sourceConfig = currentCfg,
            fallbackConfig = currentCfg,
            targetSwDp = config.smallestWidthDp,
            packageName = packageName,
            debugLogs = config.debugLogs
        ) ?: return null

        applyConfigurationToImpl(impl, scaled)
        return synchronized(implApplied) { implApplied[impl] }
    }

    private fun mirrorApplicationResources(
        application: Application?,
        excludeImpl: Any?,
        spec: AppliedSpec,
        displayId: Int,
        packageName: String,
        debugLogs: Boolean
    ) {
        if (application == null) return
        val appResources = runCatching { application.resources }.getOrNull() ?: return
        val appImpl = readResourcesImpl(appResources) ?: return
        if (appImpl === excludeImpl) return

        val currentCfg = readImplConfiguration(appImpl) ?: appResources.configuration ?: return
        val existingMirrored = synchronized(appMirroredSpec) { appMirroredSpec[appImpl] }
        if (existingMirrored == spec && currentCfg.densityDpi == spec.appliedDpi) {
            syncImplMetrics(appImpl, spec.appliedDpi)
            return
        }

        synchronized(appBaselines) {
            if (!appBaselines.containsKey(appImpl) &&
                (existingMirrored == null || currentCfg.densityDpi != existingMirrored.appliedDpi)
            ) {
                appBaselines[appImpl] = captureBaseline(currentCfg, currentCfg)
            }
        }
        synchronized(appMirroredSpec) {
            appMirroredSpec[appImpl] = spec
        }

        val mirroredConfig = buildMirroredConfiguration(currentCfg, currentCfg, spec)
        applyConfigurationToImpl(appImpl, mirroredConfig)

        if (debugLogs) {
            val origDpi = synchronized(appBaselines) { appBaselines[appImpl]?.origDpi } ?: currentCfg.densityDpi
            logOnce(
                "app_mirror|$packageName|$displayId|$origDpi->${spec.appliedDpi}|sw${spec.appliedSwDp}",
                "Mirrored app resources: pkg=$packageName, displayId=$displayId, " +
                    "dpi=$origDpi->${spec.appliedDpi}, sw${spec.appliedSwDp}dp"
            )
        }
    }

    private fun restoreApplicationResources(
        application: Application?,
        excludeImpl: Any?,
        displayId: Int,
        packageName: String,
        debugLogs: Boolean
    ) {
        if (application == null) return
        val appResources = runCatching { application.resources }.getOrNull() ?: return
        val appImpl = readResourcesImpl(appResources) ?: return
        if (appImpl === excludeImpl) return

        val hadMirrored = synchronized(appMirroredSpec) { appMirroredSpec.remove(appImpl) }
        if (hadMirrored != null) {
            val baseline = synchronized(appBaselines) { appBaselines.remove(appImpl) }
            val currentCfg = readImplConfiguration(appImpl) ?: appResources.configuration
            if (baseline != null && currentCfg != null) {
                if (currentCfg.densityDpi == hadMirrored.appliedDpi) {
                    val restored = buildRestoredConfiguration(currentCfg, baseline)
                    applyConfigurationToImpl(appImpl, restored)
                    if (debugLogs) {
                        logOnce(
                            "app_restore|$packageName|$displayId|${hadMirrored.appliedDpi}->${baseline.origDpi}",
                            "Restored app resources: pkg=$packageName, displayId=$displayId, " +
                                "dpi=${hadMirrored.appliedDpi}->${baseline.origDpi}"
                        )
                    }
                } else {
                    syncImplMetrics(appImpl, currentCfg.densityDpi)
                }
            }
            return
        }

        restoreImplIfNeeded(appImpl, displayId, packageName, debugLogs)
    }

    private fun maybeScheduleRecreateOnDisplayCross(
        activity: Activity,
        initialIsCover: Boolean,
        currentIsCover: Boolean,
        scaleActiveOnCover: Boolean,
        wasScaledBefore: Boolean,
        displayId: Int,
        packageName: String,
        debugLogs: Boolean
    ) {
        if (initialIsCover == currentIsCover) return
        val needsRecreate = (currentIsCover && scaleActiveOnCover) ||
            (!currentIsCover && wasScaledBefore)
        if (!needsRecreate) return
        if (activity.isFinishing || activity.isDestroyed) return

        val shouldSchedule = synchronized(activityStateLock) {
            if (activityRecreateScheduled[activity] == true) {
                false
            } else {
                activityRecreateScheduled[activity] = true
                true
            }
        }
        if (!shouldSchedule) return

        if (debugLogs) {
            val direction = if (currentIsCover) "d0->d1" else "d1->d0"
            XposedBridge.log(
                "$LOG_TAG Scheduling recreate ($direction): pkg=$packageName, " +
                    "activity=${activity.javaClass.simpleName}, displayId=$displayId"
            )
        }

        val actRef = WeakReference(activity)
        mainHandler.post {
            val act = actRef.get() ?: return@post
            if (act.isFinishing || act.isDestroyed) return@post
            runCatching { act.recreate() }
        }
    }

    private fun buildScaledConfigurationForImpl(
        resourcesImpl: Any,
        displayId: Int,
        sourceConfig: Configuration,
        fallbackConfig: Configuration?,
        targetSwDp: Int,
        packageName: String,
        debugLogs: Boolean
    ): Configuration? {
        val boundsPair = extractWindowBoundsPair(sourceConfig)
            ?: extractWindowBoundsPair(fallbackConfig)
        val fullBounds = boundsPair?.fullBounds
        val appBounds = boundsPair?.appBounds

        val srcDpi = if (sourceConfig.densityDpi > 0) {
            sourceConfig.densityDpi
        } else {
            fallbackConfig?.densityDpi ?: 0
        }
        val srcSw = if (sourceConfig.smallestScreenWidthDp > 0) {
            sourceConfig.smallestScreenWidthDp
        } else {
            fallbackConfig?.smallestScreenWidthDp ?: 0
        }

        val prevApplied = synchronized(implApplied) { implApplied[resourcesImpl] }
        val isFreshSystemConfig = srcDpi > 0 &&
            srcSw > 0 &&
            (prevApplied == null || srcDpi != prevApplied.appliedDpi)

        val baseline = synchronized(implBaselines) {
            if (isFreshSystemConfig) {
                captureBaseline(sourceConfig, fallbackConfig).also {
                    implBaselines[resourcesImpl] = it
                }
            } else {
                implBaselines[resourcesImpl]
            }
        }

        val newDpi: Int
        val newWidthDp: Int
        val newHeightDp: Int
        val newSwDp: Int

        if (fullBounds != null && fullBounds.width() > 0 && fullBounds.height() > 0) {
            val fullW = fullBounds.width()
            val fullH = fullBounds.height()
            val shortPx = minOf(fullW, fullH)
            val longPx = maxOf(fullW, fullH)

            newDpi = (shortPx * 160f / targetSwDp.toFloat())
                .roundToInt()
                .coerceIn(MIN_DPI, MAX_DPI)

            val layoutBounds = appBounds ?: fullBounds
            newWidthDp = (layoutBounds.width() * 160f / newDpi.toFloat()).roundToInt().coerceAtLeast(1)
            newHeightDp = (layoutBounds.height() * 160f / newDpi.toFloat()).roundToInt().coerceAtLeast(1)
            newSwDp = (shortPx * 160f / newDpi.toFloat()).roundToInt().coerceAtLeast(1)

            recordDisplayScaleBucket(displayId, shortPx, longPx, newDpi)
        } else if (baseline != null && baseline.origDpi > 0 && baseline.origSwDp > 0) {
            val shortPx = baseline.origSwDp * baseline.origDpi / 160f
            newDpi = (shortPx * 160f / targetSwDp.toFloat())
                .roundToInt()
                .coerceIn(MIN_DPI, MAX_DPI)
            val ratio = baseline.origDpi.toFloat() / newDpi.toFloat()
            newWidthDp = if (baseline.origWidthDp > 0) {
                (baseline.origWidthDp * ratio).roundToInt().coerceAtLeast(1)
            } else {
                targetSwDp
            }
            newHeightDp = if (baseline.origHeightDp > 0) {
                (baseline.origHeightDp * ratio).roundToInt().coerceAtLeast(1)
            } else {
                targetSwDp
            }
            newSwDp = targetSwDp
        } else {
            return null
        }

        val spec = AppliedSpec(
            targetSwDp = targetSwDp,
            appliedDpi = newDpi,
            appliedSwDp = newSwDp,
            appliedWidthDp = newWidthDp,
            appliedHeightDp = newHeightDp
        )
        val scaled = buildMirroredConfiguration(sourceConfig, fallbackConfig, spec)

        synchronized(implApplied) {
            implApplied[resourcesImpl] = spec
        }

        if (debugLogs) {
            val boundsStr = if (fullBounds != null) "${fullBounds.width()}x${fullBounds.height()}" else "none"
            val origDpi = baseline?.origDpi ?: srcDpi
            logOnce(
                "apply|$packageName|$displayId|$targetSwDp|$origDpi->$newDpi|${newWidthDp}x$newHeightDp|sw$newSwDp|$boundsStr",
                "Applied: pkg=$packageName, displayId=$displayId, " +
                    "targetSw=${targetSwDp}dp, dpi=$origDpi->$newDpi, " +
                    "size=${newWidthDp}x${newHeightDp}dp (sw${newSwDp}dp), fullBounds=$boundsStr"
            )
        }
        return scaled
    }

    private fun buildMirroredConfiguration(
        sourceConfig: Configuration,
        fallbackConfig: Configuration?,
        spec: AppliedSpec
    ): Configuration {
        val scaled = Configuration(sourceConfig)
        scaled.densityDpi = spec.appliedDpi
        scaled.screenWidthDp = spec.appliedWidthDp
        scaled.screenHeightDp = spec.appliedHeightDp
        scaled.smallestScreenWidthDp = spec.appliedSwDp

        val sizeBits = when {
            spec.appliedSwDp >= 600 -> Configuration.SCREENLAYOUT_SIZE_LARGE
            spec.appliedSwDp >= 320 -> Configuration.SCREENLAYOUT_SIZE_NORMAL
            else -> Configuration.SCREENLAYOUT_SIZE_SMALL
        }
        val baseLayout = if (scaled.screenLayout != Configuration.SCREENLAYOUT_UNDEFINED) {
            scaled.screenLayout
        } else {
            fallbackConfig?.screenLayout ?: 0
        }
        scaled.screenLayout =
            (baseLayout and Configuration.SCREENLAYOUT_SIZE_MASK.inv()) or sizeBits
        return scaled
    }

    private fun captureBaseline(
        sourceConfig: Configuration,
        fallbackConfig: Configuration?
    ): BaselineSpec {
        return BaselineSpec(
            origDpi = if (sourceConfig.densityDpi > 0) sourceConfig.densityDpi else (fallbackConfig?.densityDpi ?: 0),
            origSwDp = if (sourceConfig.smallestScreenWidthDp > 0) sourceConfig.smallestScreenWidthDp else (fallbackConfig?.smallestScreenWidthDp ?: 0),
            origWidthDp = if (sourceConfig.screenWidthDp > 0) sourceConfig.screenWidthDp else (fallbackConfig?.screenWidthDp ?: 0),
            origHeightDp = if (sourceConfig.screenHeightDp > 0) sourceConfig.screenHeightDp else (fallbackConfig?.screenHeightDp ?: 0),
            origScreenLayout = if (sourceConfig.screenLayout != Configuration.SCREENLAYOUT_UNDEFINED) {
                sourceConfig.screenLayout
            } else {
                fallbackConfig?.screenLayout ?: Configuration.SCREENLAYOUT_UNDEFINED
            }
        )
    }

    private fun buildRestoredConfiguration(
        currentCfg: Configuration,
        baseline: BaselineSpec
    ): Configuration {
        val restored = Configuration(currentCfg)
        if (baseline.origDpi > 0) restored.densityDpi = baseline.origDpi
        if (baseline.origSwDp > 0) restored.smallestScreenWidthDp = baseline.origSwDp
        if (baseline.origWidthDp > 0) restored.screenWidthDp = baseline.origWidthDp
        if (baseline.origHeightDp > 0) restored.screenHeightDp = baseline.origHeightDp
        if (baseline.origScreenLayout != Configuration.SCREENLAYOUT_UNDEFINED) {
            restored.screenLayout = baseline.origScreenLayout
        }
        return restored
    }

    private fun recordDisplayScaleBucket(
        displayId: Int,
        fullShortPx: Int,
        fullLongPx: Int,
        targetDpi: Int
    ) {
        synchronized(displayScaleBuckets) {
            val list = displayScaleBuckets.getOrPut(displayId) { ArrayList(2) }
            val idx = list.indexOfFirst { abs(it.fullLongPx - fullLongPx) <= 24 }
            val entry = DisplayScaleEntry(fullShortPx, fullLongPx, targetDpi)
            if (idx >= 0) {
                list[idx] = entry
            } else {
                list.add(entry)
            }
        }
    }

    private fun findBucketTargetDpi(displayId: Int, metricsLongPx: Int): Int? {
        if (metricsLongPx <= 0) return null
        synchronized(displayScaleBuckets) {
            val list = displayScaleBuckets[displayId] ?: return null
            var bestEntry: DisplayScaleEntry? = null
            var bestDiff = Int.MAX_VALUE
            for (entry in list) {
                val diff = abs(entry.fullLongPx - metricsLongPx)
                val maxAllowedDiff = (entry.fullLongPx * 0.25f).roundToInt().coerceAtLeast(32)
                if (diff <= maxAllowedDiff && diff < bestDiff) {
                    bestDiff = diff
                    bestEntry = entry
                }
            }
            return bestEntry?.targetDpi
        }
    }

    private fun clearDisplayScaleBuckets(displayId: Int) {
        synchronized(displayScaleBuckets) {
            displayScaleBuckets.remove(displayId)
        }
    }

    private fun restoreImplIfNeeded(
        resourcesImpl: Any,
        displayId: Int,
        packageName: String,
        debugLogs: Boolean
    ) {
        val hadApplied = synchronized(implApplied) { implApplied.remove(resourcesImpl) } ?: return
        val baseline = synchronized(implBaselines) { implBaselines[resourcesImpl] } ?: return
        val currentCfg = readImplConfiguration(resourcesImpl) ?: return
        if (currentCfg.densityDpi != hadApplied.appliedDpi) {
            syncImplMetrics(resourcesImpl, currentCfg.densityDpi)
            return
        }

        val restored = buildRestoredConfiguration(currentCfg, baseline)
        applyConfigurationToImpl(resourcesImpl, restored)
        if (debugLogs) {
            logOnce(
                "restore|$packageName|$displayId|${hadApplied.appliedDpi}->${baseline.origDpi}",
                "Restored impl: pkg=$packageName, displayId=$displayId, " +
                    "dpi=${hadApplied.appliedDpi}->${baseline.origDpi}"
            )
        }
    }

    private fun applyConfigurationToImpl(resourcesImpl: Any, newConfig: Configuration) {
        val prev = internalConfigUpdate.get()
        internalConfigUpdate.set(true)
        try {
            val metrics = runCatching {
                XposedHelpers.getObjectField(resourcesImpl, "mMetrics") as? DisplayMetrics
            }.getOrNull()
            val compat = runCatching {
                val adj = XposedHelpers.getObjectField(resourcesImpl, "mDisplayAdjustments")
                if (adj != null) XposedHelpers.callMethod(adj, "getCompatibilityInfo") else null
            }.getOrNull()
            runCatching {
                XposedHelpers.callMethod(resourcesImpl, "updateConfiguration", newConfig, metrics, compat)
            }
            syncImplMetrics(resourcesImpl, newConfig.densityDpi)
        } finally {
            if (prev == null) {
                internalConfigUpdate.remove()
            } else {
                internalConfigUpdate.set(prev)
            }
        }
    }

    private fun syncImplMetrics(resourcesImpl: Any, targetDpi: Int) {
        if (targetDpi <= 0) return
        val metrics = runCatching {
            XposedHelpers.getObjectField(resourcesImpl, "mMetrics") as? DisplayMetrics
        }.getOrNull() ?: return
        val cfg = readImplConfiguration(resourcesImpl)
        val fontScale = (cfg?.fontScale ?: 1.0f).takeIf { it > 0f } ?: 1.0f
        val newDensity = targetDpi / 160f

        if (metrics.densityDpi != targetDpi || metrics.density != newDensity) {
            metrics.densityDpi = targetDpi
            metrics.density = newDensity
            metrics.scaledDensity = newDensity * fontScale
            metrics.xdpi = targetDpi.toFloat()
            metrics.ydpi = targetDpi.toFloat()
        }
    }

    private fun resolveDisplayIdForImpl(resourcesImpl: Any): Int? {
        synchronized(implToDisplayId) {
            implToDisplayId[resourcesImpl]?.let { return it }
        }
        val pending = activeKeyDisplayId.get()
        if (pending != null) {
            synchronized(implToDisplayId) {
                implToDisplayId[resourcesImpl] = pending
            }
            return pending
        }
        return null
    }

    private fun extractDisplayIdFromKey(key: Any?): Int? {
        if (key == null) return null
        return runCatching { XposedHelpers.getIntField(key, "mDisplayId") }.getOrNull()
    }

    private fun readResourcesImpl(resources: Resources): Any? {
        return runCatching { XposedHelpers.getObjectField(resources, "mResourcesImpl") }.getOrNull()
    }

    private fun readImplConfiguration(resourcesImpl: Any): Configuration? {
        return runCatching {
            XposedHelpers.getObjectField(resourcesImpl, "mConfiguration") as? Configuration
        }.getOrNull()
    }

    private fun extractWindowBoundsPair(config: Configuration?): WindowBoundsPair? {
        if (config == null) return null
        return runCatching {
            val winCfg = XposedHelpers.getObjectField(config, "windowConfiguration")
                ?: return@runCatching null
            val bounds = runCatching {
                XposedHelpers.callMethod(winCfg, "getBounds") as? Rect
            }.getOrNull()?.takeIf { it.width() > 0 && it.height() > 0 }
            val maxBounds = runCatching {
                XposedHelpers.callMethod(winCfg, "getMaxBounds") as? Rect
            }.getOrNull()?.takeIf { it.width() > 0 && it.height() > 0 }
            val appBounds = runCatching {
                XposedHelpers.callMethod(winCfg, "getAppBounds") as? Rect
            }.getOrNull()?.takeIf { it.width() > 0 && it.height() > 0 }

            val full = bounds ?: maxBounds ?: appBounds ?: return@runCatching null
            val fullW = full.width()
            val fullH = full.height()
            val validApp = if (appBounds != null &&
                appBounds.width() in ((fullW * 7) / 10)..fullW &&
                appBounds.height() in ((fullH * 7) / 10)..fullH
            ) {
                appBounds
            } else {
                full
            }
            WindowBoundsPair(fullBounds = full, appBounds = validApp)
        }.getOrNull()
    }

    private fun logOnce(key: String, message: String) {
        if (lastLogKey == key) return
        lastLogKey = key
        XposedBridge.log("$LOG_TAG $message")
    }
}
