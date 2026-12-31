package io.github.rub1ssshhh.nocoverbar

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Region
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.PopupWindow
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * LSPosed/Xposed module entry point for NoCoverBar.
 */
class HookEntry : IXposedHookLoadPackage {

    private data class SavedWindowState(
        val layoutInDisplayCutoutMode: Int,
        val hadNoLimitsFlag: Boolean,
        val navigationBarColor: Int,
        val isNavigationBarContrastEnforced: Boolean
    )

    private data class SavedDialogWindowState(
        val layoutInDisplayCutoutMode: Int,
        val hadNoLimitsFlag: Boolean,
        val fitInsetsTypes: Int,
        val navigationBarColor: Int,
        val isNavigationBarContrastEnforced: Boolean
    )

    private data class InsetsLogKey(
        val packageName: String,
        val action: String,
        val rotation: Int,
        val navBottom: Int,
        val cutoutSummary: String,
        val isFullscreen: Boolean
    )

    private data class PopupLogKey(
        val packageName: String,
        val fromRect: String,
        val toRect: String
    )

    override fun handleLoadPackage(lpparam: LoadPackageParam) {
        val pkgName = lpparam.packageName
        if (pkgName == "android" ||
            lpparam.processName == "system_server" ||
            pkgName == BuildConfig.APPLICATION_ID
        ) {
            return
        }

        // Ignore secondary WebView library loads inside another app's process
        if (isWebViewPackage(pkgName) && lpparam.processName != pkgName) {
            return
        }

        if (!hooksInstalled.compareAndSet(false, true)) {
            return
        }

        targetPackageName = pkgName
        val config = refreshConfig(pkgName)
        debugLog(
            "Loaded in $pkgName (process=${lpparam.processName}, " +
                "enabled=${config.enabled}, mode=${config.mode}, " +
                "perOrient=${config.perOrientationModes}, " +
                "rotModes=[${config.modeRot0},${config.modeRot90},${config.modeRot180},${config.modeRot270}], " +
                "autoRotate=${config.autoRotate}, dialogs=${config.allowDialogsInCutout}, " +
                "preserveFullscreen=${config.preserveFullscreenCutout}, " +
                "roundedCorners=${config.blackBarRoundedCorners}, " +
                "swDp=${config.smallestWidthDp})"
        )

        installScaleHooks(lpparam.classLoader)
        installOrientationHooks()
        installWindowPolicyHooks()
        installDialogHooks()
        installPopupWindowHooks()
        installFullscreenTrackerHooks(lpparam.classLoader)
        installAntiOverwriteHooks(lpparam.classLoader)
        installWindowManagerHooks(lpparam.classLoader)
        installInsetsHooks()
        installTransparentRegionHooks(lpparam.classLoader)
    }

    private fun installScaleHooks(classLoader: ClassLoader?) {
        runCatching {
            val resourcesManagerClass = XposedHelpers.findClass(
                "android.app.ResourcesManager",
                classLoader
            )
            val keyTrackerHook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    runCatching {
                        val key = param.args.firstOrNull {
                            it != null && it.javaClass.name.endsWith("ResourcesKey")
                        }
                        val prev = ScaleHelper.pushPendingResourcesKey(key)
                        param.setObjectExtra("ncb_prev_disp", prev)
                        param.setObjectExtra("ncb_res_key", key)
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    runCatching {
                        val prev = param.getObjectExtra("ncb_prev_disp") as? Int
                        val key = param.getObjectExtra("ncb_res_key")
                        ScaleHelper.popPendingResourcesKey(prev, key, param.result)
                    }
                }
            }
            XposedBridge.hookAllMethods(resourcesManagerClass, "createResourcesImpl", keyTrackerHook)
            XposedBridge.hookAllMethods(
                resourcesManagerClass,
                "findOrCreateResourcesImplForKeyLocked",
                keyTrackerHook
            )
        }

        runCatching {
            val resourcesImplClass = XposedHelpers.findClass(
                "android.content.res.ResourcesImpl",
                classLoader
            )
            XposedBridge.hookAllMethods(
                resourcesImplClass,
                "updateConfiguration",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val config = currentConfig
                            val configIdx = param.args.indexOfFirst { it is Configuration }
                            val incoming = if (configIdx >= 0) {
                                param.args[configIdx] as? Configuration
                            } else {
                                null
                            }
                            val scaled = ScaleHelper.onBeforeUpdateResourcesImpl(
                                resourcesImpl = param.thisObject,
                                incomingConfig = incoming,
                                config = config,
                                packageName = targetPackageName
                            )
                            if (scaled != null && configIdx >= 0) {
                                param.args[configIdx] = scaled
                            }
                        }
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        runCatching {
                            ScaleHelper.onAfterUpdateResourcesImpl(
                                resourcesImpl = param.thisObject,
                                config = currentConfig
                            )
                        }
                    }
                }
            )
        }

        runCatching {
            val metricsHook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    runCatching {
                        val display = param.thisObject as? Display ?: return
                        val outMetrics = param.args.firstOrNull() as? DisplayMetrics ?: return
                        ScaleHelper.onAfterDisplayGetMetrics(display, outMetrics, currentConfig)
                    }
                }
            }
            XposedHelpers.findAndHookMethod(
                Display::class.java,
                "getMetrics",
                DisplayMetrics::class.java,
                metricsHook
            )
            XposedHelpers.findAndHookMethod(
                Display::class.java,
                "getRealMetrics",
                DisplayMetrics::class.java,
                metricsHook
            )
        }
    }

    private fun installOrientationHooks() {
        runCatching {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "setRequestedOrientation",
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val activity = param.thisObject as? Activity ?: return
                            val requested = param.args.firstOrNull() as? Int ?: return
                            val config = currentConfig
                            val display = resolveActivityDisplay(activity)
                            val override = OrientationHelper.interceptRequestedOrientation(
                                activity = activity,
                                display = display,
                                requestedOrientation = requested,
                                config = config,
                                debugLogs = config.debugLogs
                            )
                            if (override != null) {
                                param.args[0] = override
                            }
                        }
                    }
                }
            )
        }
    }

    private fun installWindowPolicyHooks() {
        val refreshAndApplyHook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as? Activity ?: return
                runCatching {
                    refreshConfig(targetPackageName)
                    applyWindowPolicy(activity, allowRecreate = true)
                }
            }
        }

        val applyOnlyHook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as? Activity ?: return
                runCatching { applyWindowPolicy(activity, allowRecreate = true) }
            }
        }

        runCatching {
            XposedBridge.hookAllMethods(
                Activity::class.java,
                "attach",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        runCatching {
                            val cfg = refreshConfig(targetPackageName)
                            val display = resolveActivityDisplay(activity)
                            ScaleHelper.syncActivityResources(
                                activity,
                                display,
                                cfg,
                                targetPackageName,
                                allowRecreate = false
                            )
                        }
                    }
                }
            )
        }

        runCatching {
            XposedBridge.hookAllMethods(
                Activity::class.java,
                "onCreate",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        runCatching {
                            val cfg = refreshConfig(targetPackageName)
                            val display = resolveActivityDisplay(activity)
                            ScaleHelper.syncActivityResources(
                                activity,
                                display,
                                cfg,
                                targetPackageName,
                                allowRecreate = false
                            )
                        }
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        runCatching {
                            refreshConfig(targetPackageName)
                            applyWindowPolicy(activity, allowRecreate = false)
                        }
                    }
                }
            )
        }
        runCatching {
            XposedHelpers.findAndHookMethod(Activity::class.java, "onStart", applyOnlyHook)
        }
        runCatching {
            XposedHelpers.findAndHookMethod(Activity::class.java, "onResume", refreshAndApplyHook)
        }
        runCatching {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onWindowFocusChanged",
                Boolean::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        val hasFocus = param.args.firstOrNull() as? Boolean == true
                        runCatching { applyWindowPolicy(activity, allowRecreate = hasFocus) }
                    }
                }
            )
        }
        runCatching {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onConfigurationChanged",
                Configuration::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        val newConfig = param.args.firstOrNull() as? Configuration ?: return
                        runCatching {
                            val cfg = refreshConfig(targetPackageName)
                            val display = resolveActivityDisplay(activity)
                            ScaleHelper.onActivityConfigurationChanged(
                                activity = activity,
                                newConfig = newConfig,
                                display = display,
                                config = cfg,
                                packageName = targetPackageName
                            )
                        }
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        runCatching { applyWindowPolicy(activity, allowRecreate = true) }
                    }
                }
            )
        }
    }

    private fun installDialogHooks() {
        runCatching {
            XposedHelpers.findAndHookMethod(
                Dialog::class.java,
                "show",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val dialog = param.thisObject as? Dialog ?: return
                        runCatching {
                            refreshConfig(targetPackageName)
                            applyDialogPolicy(dialog)
                        }
                    }
                }
            )
        }

        runCatching {
            XposedHelpers.findAndHookMethod(
                Dialog::class.java,
                "onStart",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val dialog = param.thisObject as? Dialog ?: return
                        runCatching {
                            refreshConfig(targetPackageName)
                            applyDialogPolicy(dialog)
                        }
                    }
                }
            )
        }

        runCatching {
            XposedHelpers.findAndHookMethod(
                Dialog::class.java,
                "onWindowFocusChanged",
                Boolean::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val dialog = param.thisObject as? Dialog ?: return
                        runCatching { applyDialogPolicy(dialog) }
                    }
                }
            )
        }
    }

    private fun installPopupWindowHooks() {
        val enterExitPopupHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val depth = popupMeasureDepth.get() ?: 0
                popupMeasureDepth.set(depth + 1)
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val depth = popupMeasureDepth.get() ?: 0
                if (depth <= 1) {
                    popupMeasureDepth.remove()
                } else {
                    popupMeasureDepth.set(depth - 1)
                }
            }
        }

        val popupMethods = arrayOf(
            "getMaxAvailableHeight",
            "findDropDownPosition",
            "showAsDropDown",
            "showAtLocation",
            "update"
        )
        for (methodName in popupMethods) {
            runCatching {
                XposedBridge.hookAllMethods(PopupWindow::class.java, methodName, enterExitPopupHook)
            }
        }

        val expandDisplayFrameHook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                runCatching {
                    if ((popupMeasureDepth.get() ?: 0) <= 0) return
                    val config = currentConfig
                    if (!config.allowDialogsInCutout) return
                    val view = param.thisObject as? View ?: return
                    val display = resolveViewDisplay(view)
                    if (resolveEffectiveMode(display, config) != PrefsContract.MODE_REMOVE_BAR) {
                        return
                    }
                    val outRect = param.args.firstOrNull() as? Rect ?: return
                    expandRectForCoverPopup(view, display, outRect)
                }
            }
        }

        runCatching {
            XposedHelpers.findAndHookMethod(
                View::class.java,
                "getWindowVisibleDisplayFrame",
                Rect::class.java,
                expandDisplayFrameHook
            )
        }
        runCatching {
            XposedHelpers.findAndHookMethod(
                View::class.java,
                "getWindowDisplayFrame",
                Rect::class.java,
                expandDisplayFrameHook
            )
        }
    }

    private fun installFullscreenTrackerHooks(classLoader: ClassLoader?) {
        runCatching {
            val insetsControllerClass = XposedHelpers.findClass(
                "android.view.InsetsController",
                classLoader
            )
            val navBarType = WindowInsets.Type.navigationBars()

            XposedBridge.hookAllMethods(
                insetsControllerClass,
                "hide",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val types = param.args.firstOrNull() as? Int ?: return
                            if ((types and navBarType) != 0) {
                                markControllerHidNavBar(param.thisObject)
                            }
                        }
                    }
                }
            )

            XposedBridge.hookAllMethods(
                insetsControllerClass,
                "setRequestedVisibleTypes",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val args = param.args
                            if (args.size < 2) return
                            val first = args[0]
                            val second = args[1]
                            val hidesNavBar = when {
                                first is Boolean && second is Int ->
                                    !first && (second and navBarType) != 0
                                first is Int && second is Int ->
                                    (second and navBarType) != 0 && (first and navBarType) == 0
                                else -> false
                            }
                            if (hidesNavBar) {
                                markControllerHidNavBar(param.thisObject)
                            }
                        }
                    }
                }
            )
        }
    }

    private fun installAntiOverwriteHooks(classLoader: ClassLoader?) {
        runCatching {
            XposedHelpers.findAndHookMethod(
                Window::class.java,
                "setAttributes",
                WindowManager.LayoutParams::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val config = currentConfig
                            val window = param.thisObject as? Window ?: return
                            val attrs = param.args.firstOrNull() as? WindowManager.LayoutParams
                                ?: return
                            val display = resolveDisplay(window)
                            if (!BlackBarHelper.isInternalCoverDisplay(display)) return

                            val effectiveMode = resolveEffectiveMode(display, config)
                            if (effectiveMode == PrefsContract.MODE_PAUSED) return

                            if (effectiveMode == PrefsContract.MODE_BLACK_BAR) {
                                if (!isBlackBarTargetWindow(window, attrs)) return
                                val beforeMode = attrs.layoutInDisplayCutoutMode
                                val beforeFlags = attrs.flags
                                attrs.layoutInDisplayCutoutMode =
                                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
                                attrs.flags = attrs.flags and
                                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS.inv()
                                if (beforeMode != attrs.layoutInDisplayCutoutMode ||
                                    beforeFlags != attrs.flags
                                ) {
                                    BlackBarHelper.logPolicyChange(
                                        source = "Window.setAttributes",
                                        packageName = targetPackageName,
                                        targetSdkVersion = resolveTargetSdk(window.context),
                                        display = display,
                                        beforeMode = beforeMode,
                                        afterMode = attrs.layoutInDisplayCutoutMode,
                                        beforeFlags = beforeFlags,
                                        afterFlags = attrs.flags,
                                        debugLogs = config.debugLogs
                                    )
                                }
                                return
                            }

                            val isActivityWin = isActivityWindow(window, attrs)
                            if (!isActivityWin && !config.allowDialogsInCutout) return

                            attrs.layoutInDisplayCutoutMode =
                                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                            if (!isActivityWin) {
                                attrs.fitInsetsTypes =
                                    attrs.fitInsetsTypes and COVER_FIT_INSETS_MASK.inv()
                            }
                        }
                    }
                }
            )
        }

        runCatching {
            XposedHelpers.findAndHookMethod(
                Window::class.java,
                "setFlags",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val config = currentConfig
                            val window = param.thisObject as? Window ?: return
                            val display = resolveDisplay(window)
                            if (!BlackBarHelper.isInternalCoverDisplay(display)) return
                            if (resolveEffectiveMode(display, config) != PrefsContract.MODE_BLACK_BAR) {
                                return
                            }
                            if (!isBlackBarTargetWindow(window)) return
                            val flags = param.args.getOrNull(0) as? Int ?: return
                            if ((flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) != 0) {
                                param.args[0] =
                                    flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS.inv()
                            }
                        }
                    }
                }
            )
        }

        runCatching {
            val phoneWindowClass = XposedHelpers.findClass(
                "com.android.internal.policy.PhoneWindow",
                classLoader
            )

            XposedHelpers.findAndHookMethod(
                phoneWindowClass,
                "setNavigationBarColor",
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val config = currentConfig
                            val window = param.thisObject as? Window ?: return
                            val display = resolveDisplay(window)
                            if (!BlackBarHelper.isInternalCoverDisplay(display)) return

                            val effectiveMode = resolveEffectiveMode(display, config)
                            if (effectiveMode == PrefsContract.MODE_PAUSED) return

                            if (effectiveMode == PrefsContract.MODE_BLACK_BAR) {
                                if (!isBlackBarTargetWindow(window)) return
                                if (param.args.isNotEmpty()) {
                                    param.args[0] = Color.BLACK
                                }
                                return
                            }

                            if (!isActivityWindow(window) && !config.allowDialogsInCutout) return
                            if (param.args.isNotEmpty()) {
                                param.args[0] = Color.TRANSPARENT
                            }
                        }
                    }
                }
            )
        }
    }

    private fun installWindowManagerHooks(classLoader: ClassLoader?) {
        runCatching {
            val wmImplClass = XposedHelpers.findClass(
                "android.view.WindowManagerImpl",
                classLoader
            )
            val wmImplHook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    runCatching {
                        val config = currentConfig
                        val view = param.args.getOrNull(0) as? View ?: return
                        val params = param.args.getOrNull(1) as? WindowManager.LayoutParams
                            ?: return
                        val display = resolveWindowManagerDisplay(param.thisObject, view)
                        if (!BlackBarHelper.isInternalCoverDisplay(display)) return

                        val effectiveMode = resolveEffectiveMode(display, config)
                        if (effectiveMode == PrefsContract.MODE_PAUSED) return

                        if (effectiveMode == PrefsContract.MODE_BLACK_BAR) {
                            enforceBlackBarLayoutParams(
                                source = "WindowManagerImpl",
                                view = view,
                                attrs = params,
                                display = display,
                                config = config
                            )
                            return
                        }

                        if (!config.allowDialogsInCutout) return
                        if (!isSupportedDialogOrPopupType(params.type)) return

                        params.layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                        params.fitInsetsTypes =
                            params.fitInsetsTypes and COVER_FIT_INSETS_MASK.inv()
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    runCatching {
                        val config = currentConfig
                        val view = param.args.getOrNull(0) as? View ?: return
                        val params = param.args.getOrNull(1) as? WindowManager.LayoutParams
                            ?: return
                        if (!isBlackBarOverlayWindowType(params.type)) return
                        val display = resolveWindowManagerDisplay(param.thisObject, view)
                        if (!BlackBarHelper.isInternalCoverDisplay(display)) return
                        if (resolveEffectiveMode(display, config) != PrefsContract.MODE_BLACK_BAR) {
                            if (BlackBarHelper.isRegisteredDecorView(view)) {
                                BlackBarHelper.restoreForDecorView(view)
                            }
                            return
                        }

                        BlackBarHelper.attachRootView(
                            rootView = view,
                            display = display,
                            packageName = view.context?.packageName ?: targetPackageName,
                            targetSdkVersion = resolveTargetSdk(view.context),
                            roundedCorners = config.blackBarRoundedCorners,
                            debugLogs = config.debugLogs
                        )
                    }
                }
            }

            XposedHelpers.findAndHookMethod(
                wmImplClass,
                "addView",
                View::class.java,
                ViewGroup.LayoutParams::class.java,
                wmImplHook
            )
            XposedHelpers.findAndHookMethod(
                wmImplClass,
                "updateViewLayout",
                View::class.java,
                ViewGroup.LayoutParams::class.java,
                wmImplHook
            )
        }

        runCatching {
            val wmGlobalClass = XposedHelpers.findClass(
                "android.view.WindowManagerGlobal",
                classLoader
            )
            val addViewHook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    runCatching {
                        val config = currentConfig
                        val view = param.args.getOrNull(0) as? View ?: return
                        val params = param.args.getOrNull(1) as? WindowManager.LayoutParams
                            ?: return
                        val display = (param.args.getOrNull(2) as? Display)
                            ?: resolveViewDisplay(view)
                        if (resolveEffectiveMode(display, config) != PrefsContract.MODE_BLACK_BAR) {
                            return
                        }
                        enforceBlackBarLayoutParams(
                            source = "WindowManagerGlobal.addView",
                            view = view,
                            attrs = params,
                            display = display,
                            config = config
                        )
                    }
                }
            }
            val updateLayoutHook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    runCatching {
                        val config = currentConfig
                        val view = param.args.getOrNull(0) as? View ?: return
                        val params = param.args.getOrNull(1) as? WindowManager.LayoutParams
                            ?: return
                        val display = resolveViewDisplay(view)
                        if (resolveEffectiveMode(display, config) != PrefsContract.MODE_BLACK_BAR) {
                            return
                        }
                        enforceBlackBarLayoutParams(
                            source = "WindowManagerGlobal.updateViewLayout",
                            view = view,
                            attrs = params,
                            display = display,
                            config = config
                        )
                    }
                }
            }

            XposedBridge.hookAllMethods(wmGlobalClass, "addView", addViewHook)
            XposedBridge.hookAllMethods(wmGlobalClass, "updateViewLayout", updateLayoutHook)
        }

        runCatching {
            val viewRootImplClass = XposedHelpers.findClass(
                "android.view.ViewRootImpl",
                classLoader
            )
            XposedBridge.hookAllMethods(
                viewRootImplClass,
                "setView",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val config = currentConfig
                            val view = param.args.getOrNull(0) as? View ?: return
                            val attrs = param.args.getOrNull(1) as? WindowManager.LayoutParams
                                ?: return
                            val display = resolveViewRootDisplay(param.thisObject, view)
                            if (resolveEffectiveMode(display, config) != PrefsContract.MODE_BLACK_BAR) {
                                return
                            }
                            enforceBlackBarLayoutParams(
                                source = "ViewRootImpl.setView",
                                view = view,
                                attrs = attrs,
                                display = display,
                                config = config
                            )
                        }
                    }
                }
            )

            XposedHelpers.findAndHookMethod(
                viewRootImplClass,
                "performMeasure",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val config = currentConfig
                            val rootView =
                                XposedHelpers.getObjectField(param.thisObject, "mView") as? View
                                    ?: return
                            val display = resolveViewRootDisplay(param.thisObject, rootView)
                            val effectiveMode = resolveEffectiveMode(display, config)

                            if (effectiveMode != PrefsContract.MODE_BLACK_BAR) {
                                if (BlackBarHelper.isRegisteredDecorView(rootView)) {
                                    BlackBarHelper.restoreForDecorView(rootView)
                                    if (effectiveMode == PrefsContract.MODE_PAUSED ||
                                        !BlackBarHelper.isInternalCoverDisplay(display)
                                    ) {
                                        restoreWindowByDecorView(rootView)
                                    }
                                }
                                return
                            }

                            if (!isBlackBarDecorView(rootView)) return
                            val widthSpec = param.args.getOrNull(0) as? Int ?: return
                            val heightSpec = param.args.getOrNull(1) as? Int ?: return
                            BlackBarHelper.onBeforePerformMeasure(
                                rootView = rootView,
                                display = display,
                                widthMeasureSpec = widthSpec,
                                heightMeasureSpec = heightSpec,
                                roundedCorners = config.blackBarRoundedCorners,
                                debugLogs = config.debugLogs,
                                onLeftCoverDisplay = { restoreWindowByDecorView(rootView) }
                            )
                        }
                    }
                }
            )
        }
    }

    private fun installInsetsHooks() {
        runCatching {
            XposedHelpers.findAndHookMethod(
                View::class.java,
                "dispatchApplyWindowInsets",
                WindowInsets::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val view = param.thisObject as? View ?: return
                            if (view.parent is View) return
                            val config = currentConfig
                            val insets = param.args.firstOrNull() as? WindowInsets ?: return
                            val display = resolveViewDisplay(view)
                            val effectiveMode = resolveEffectiveMode(display, config)

                            if (effectiveMode == PrefsContract.MODE_PAUSED) {
                                if (BlackBarHelper.isRegisteredDecorView(view)) {
                                    BlackBarHelper.restoreForDecorView(view)
                                    restoreWindowByDecorView(view)
                                }
                                return
                            }

                            if (effectiveMode == PrefsContract.MODE_BLACK_BAR) {
                                if (isBlackBarDecorView(view)) {
                                    val adjusted = BlackBarHelper.onDecorDispatchApplyInsets(
                                        decorView = view,
                                        rawInsets = insets,
                                        roundedCorners = config.blackBarRoundedCorners,
                                        debugLogs = config.debugLogs,
                                        onLeftCoverDisplay = { restoreWindowByDecorView(view) }
                                    )
                                    if (adjusted !== insets) {
                                        param.args[0] = adjusted
                                    }
                                }
                                return
                            }

                            if (BlackBarHelper.isRegisteredDecorView(view)) {
                                BlackBarHelper.restoreForDecorView(view)
                            }
                            val sanitized = sanitizeIfCoverView(
                                view = view,
                                display = display,
                                insets = insets,
                                source = "dispatchApplyWindowInsets"
                            )
                            if (sanitized !== insets) {
                                param.args[0] = sanitized
                            }
                        }
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val view = param.thisObject as? View ?: return
                            val config = currentConfig
                            val display = resolveViewDisplay(view)
                            if (resolveEffectiveMode(display, config) == PrefsContract.MODE_BLACK_BAR) {
                                BlackBarHelper.enforcePaddingAfterDispatch(
                                    view = view,
                                    onLeftCoverDisplay = { decor -> restoreWindowByDecorView(decor) }
                                )
                            }
                        }
                    }
                }
            )
        }

        runCatching {
            XposedHelpers.findAndHookMethod(
                View::class.java,
                "getRootWindowInsets",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val view = param.thisObject as? View ?: return
                            val config = currentConfig
                            val result = param.result as? WindowInsets ?: return
                            val display = resolveViewDisplay(view)
                            val effectiveMode = resolveEffectiveMode(display, config)

                            if (effectiveMode == PrefsContract.MODE_PAUSED) return

                            if (effectiveMode == PrefsContract.MODE_BLACK_BAR) {
                                val adjusted = BlackBarHelper.maybeAdjustRootWindowInsets(
                                    view = view,
                                    insets = result,
                                    onLeftCoverDisplay = { decor -> restoreWindowByDecorView(decor) }
                                )
                                if (adjusted !== result) {
                                    param.result = adjusted
                                }
                                return
                            }

                            val sanitized = sanitizeIfCoverView(
                                view = view,
                                display = display,
                                insets = result,
                                source = "getRootWindowInsets"
                            )
                            if (sanitized !== result) {
                                param.result = sanitized
                            }
                        }
                    }
                }
            )
        }
    }

    private fun installTransparentRegionHooks(classLoader: ClassLoader?) {
        val hook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                runCatching {
                    val config = currentConfig
                    val view = param.thisObject as? View ?: return
                    if (view.parent is View) return
                    val display = resolveViewDisplay(view)
                    if (resolveEffectiveMode(display, config) != PrefsContract.MODE_BLACK_BAR) {
                        return
                    }
                    val region = param.args.firstOrNull() as? Region ?: return
                    BlackBarHelper.excludeOverlayFromTransparentRegion(view, region)
                }
            }
        }

        runCatching {
            XposedHelpers.findAndHookMethod(
                ViewGroup::class.java,
                "gatherTransparentRegion",
                Region::class.java,
                hook
            )
        }

        runCatching {
            val decorViewClass = XposedHelpers.findClass(
                "com.android.internal.policy.DecorView",
                classLoader
            )
            XposedHelpers.findAndHookMethod(
                decorViewClass,
                "gatherTransparentRegion",
                Region::class.java,
                hook
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun applyWindowPolicy(activity: Activity, allowRecreate: Boolean = true) {
        val window = activity.window ?: return
        val config = currentConfig
        val display = resolveActivityDisplay(activity)
        val displayId = display?.displayId ?: Display.DEFAULT_DISPLAY

        ScaleHelper.syncActivityResources(
            activity = activity,
            display = display,
            config = config,
            packageName = targetPackageName,
            allowRecreate = allowRecreate
        )

        if (!config.enabled || !BlackBarHelper.isInternalCoverDisplay(display)) {
            OrientationHelper.restoreOrientation(activity, display, config.debugLogs)
            restoreWindowState(activity, window, displayId)
            return
        }

        // Apply per-app cover orientation (kept active even if a specific rotation uses MODE_PAUSED)
        OrientationHelper.applyOrientationPolicy(activity, display, config, config.debugLogs)

        val effectiveMode = resolveEffectiveMode(display, config)
        if (effectiveMode == PrefsContract.MODE_PAUSED) {
            restoreWindowState(activity, window, displayId)
            return
        }

        val decorView = window.peekDecorView()
        if (decorView != null) {
            synchronized(decorToWindow) {
                decorToWindow[decorView] = WeakReference(window)
            }
        }

        if (effectiveMode == PrefsContract.MODE_BLACK_BAR) {
            applyBlackBarWindowPolicy(activity, window, display!!, config)
            return
        }

        // Remove Bar mode on cover screen
        BlackBarHelper.restoreForDecorView(decorView)
        restoreNoLimitsFlag(window)

        val rotation = runCatching { display!!.rotation }.getOrDefault(Surface.ROTATION_0)
        val logKey = (displayId shl 3) or (rotation and 0x7)
        val shouldLog = synchronized(savedWindowStates) {
            saveInitialWindowStateLocked(window)
            if (decorView != null) {
                val prevKey = lastLoggedWindowKey[window]
                lastLoggedWindowKey[window] = logKey
                prevKey != logKey
            } else {
                false
            }
        }

        val attrs = window.attributes
        if (attrs.layoutInDisplayCutoutMode !=
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        ) {
            attrs.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            window.attributes = attrs
        }

        if (window.navigationBarColor != Color.TRANSPARENT) {
            window.navigationBarColor = Color.TRANSPARENT
        }
        if (window.isNavigationBarContrastEnforced) {
            window.isNavigationBarContrastEnforced = false
        }
        decorView?.requestApplyInsets()

        if (shouldLog) {
            debugLog(
                "WindowPolicy applied: pkg=${activity.packageName}, " +
                    "activity=${activity.javaClass.simpleName}, displayId=$displayId, rot=$rotation"
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun applyBlackBarWindowPolicy(
        activity: Activity,
        window: Window,
        display: Display,
        config: AppConfig
    ) {
        val decorView = window.peekDecorView()
        val rotation = runCatching { display.rotation }.getOrDefault(Surface.ROTATION_0)
        synchronized(savedWindowStates) {
            saveInitialWindowStateLocked(window)
            if (decorView != null) {
                lastLoggedWindowKey[window] = (display.displayId shl 3) or (rotation and 0x7)
            }
        }

        val attrs = window.attributes
        val beforeMode = attrs.layoutInDisplayCutoutMode
        val beforeFlags = attrs.flags
        val targetFlags = beforeFlags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS.inv()

        if (beforeMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER ||
            beforeFlags != targetFlags
        ) {
            attrs.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
            attrs.flags = targetFlags
            window.attributes = attrs
        }

        BlackBarHelper.logPolicyChange(
            source = "ActivityPolicy",
            packageName = activity.packageName ?: targetPackageName,
            targetSdkVersion = resolveTargetSdk(activity),
            display = display,
            beforeMode = beforeMode,
            afterMode = attrs.layoutInDisplayCutoutMode,
            beforeFlags = beforeFlags,
            afterFlags = attrs.flags,
            debugLogs = config.debugLogs
        )

        if (window.navigationBarColor != Color.BLACK) {
            window.navigationBarColor = Color.BLACK
        }
        if (window.isNavigationBarContrastEnforced) {
            window.isNavigationBarContrastEnforced = false
        }

        BlackBarHelper.attachAndApply(
            activity = activity,
            decorView = decorView,
            display = display,
            roundedCorners = config.blackBarRoundedCorners,
            debugLogs = config.debugLogs
        )
        decorView?.requestApplyInsets()
    }

    @Suppress("DEPRECATION")
    private fun saveInitialWindowStateLocked(window: Window) {
        if (!savedWindowStates.containsKey(window)) {
            val attrs = window.attributes
            savedWindowStates[window] = SavedWindowState(
                layoutInDisplayCutoutMode = attrs.layoutInDisplayCutoutMode,
                hadNoLimitsFlag = (attrs.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) != 0,
                navigationBarColor = window.navigationBarColor,
                isNavigationBarContrastEnforced = window.isNavigationBarContrastEnforced
            )
        }
    }

    private fun restoreNoLimitsFlag(window: Window) {
        val saved = synchronized(savedWindowStates) { savedWindowStates[window] } ?: return
        val attrs = window.attributes
        val restoredFlags = if (saved.hadNoLimitsFlag) {
            attrs.flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        } else {
            attrs.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS.inv()
        }
        if (attrs.flags != restoredFlags) {
            attrs.flags = restoredFlags
            window.attributes = attrs
        }
    }

    private fun restoreWindowByDecorView(decorView: View) {
        val window = synchronized(decorToWindow) { decorToWindow[decorView]?.get() } ?: return
        val isDialog = synchronized(savedDialogWindowStates) {
            savedDialogWindowStates.containsKey(window)
        }
        if (isDialog) {
            restoreDialogWindowState(window)
        } else {
            restoreWindowOnly(window, decorView)
        }
    }

    @Suppress("DEPRECATION")
    private fun restoreWindowOnly(window: Window, decorView: View?) {
        val saved = synchronized(savedWindowStates) {
            lastLoggedWindowKey.remove(window)
            savedWindowStates.remove(window)
        } ?: return

        val attrs = window.attributes
        val restoredFlags = if (saved.hadNoLimitsFlag) {
            attrs.flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        } else {
            attrs.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS.inv()
        }
        if (attrs.layoutInDisplayCutoutMode != saved.layoutInDisplayCutoutMode ||
            attrs.flags != restoredFlags
        ) {
            attrs.layoutInDisplayCutoutMode = saved.layoutInDisplayCutoutMode
            attrs.flags = restoredFlags
            window.attributes = attrs
        }
        window.navigationBarColor = saved.navigationBarColor
        window.isNavigationBarContrastEnforced = saved.isNavigationBarContrastEnforced
        decorView?.requestApplyInsets()
    }

    private fun restoreWindowState(activity: Activity, window: Window, displayId: Int) {
        val decorView = window.peekDecorView()
        BlackBarHelper.restoreForDecorView(decorView)
        val hadSaved = synchronized(savedWindowStates) { savedWindowStates.containsKey(window) }
        if (!hadSaved) return
        restoreWindowOnly(window, decorView)
        debugLog(
            "WindowPolicy restored: pkg=${activity.packageName}, " +
                "activity=${activity.javaClass.simpleName}, displayId=$displayId"
        )
    }

    @Suppress("DEPRECATION")
    private fun applyDialogPolicy(dialog: Dialog) {
        val window = dialog.window ?: return
        val config = currentConfig
        val display = resolveDialogDisplay(dialog, window)

        ScaleHelper.syncContextResources(dialog.context, display, config, targetPackageName)

        if (!BlackBarHelper.isInternalCoverDisplay(display)) {
            restoreDialogWindowState(window)
            return
        }

        val effectiveMode = resolveEffectiveMode(display, config)
        if (effectiveMode == PrefsContract.MODE_PAUSED) {
            restoreDialogWindowState(window)
            return
        }

        val decorView = window.peekDecorView()

        if (effectiveMode == PrefsContract.MODE_BLACK_BAR) {
            if (decorView != null) {
                synchronized(decorToWindow) {
                    decorToWindow[decorView] = WeakReference(window)
                }
            }
            val attrs = window.attributes
            synchronized(savedDialogWindowStates) {
                if (!savedDialogWindowStates.containsKey(window)) {
                    savedDialogWindowStates[window] = SavedDialogWindowState(
                        layoutInDisplayCutoutMode = attrs.layoutInDisplayCutoutMode,
                        hadNoLimitsFlag =
                            (attrs.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) != 0,
                        fitInsetsTypes = attrs.fitInsetsTypes,
                        navigationBarColor = window.navigationBarColor,
                        isNavigationBarContrastEnforced = window.isNavigationBarContrastEnforced
                    )
                }
            }
            val beforeMode = attrs.layoutInDisplayCutoutMode
            val beforeFlags = attrs.flags
            val clearedFlags = beforeFlags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS.inv()
            if (beforeMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER ||
                beforeFlags != clearedFlags
            ) {
                attrs.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
                attrs.flags = clearedFlags
                window.attributes = attrs
                BlackBarHelper.logPolicyChange(
                    source = "DialogPolicy",
                    packageName = dialog.context?.packageName ?: targetPackageName,
                    targetSdkVersion = resolveTargetSdk(dialog.context),
                    display = display,
                    beforeMode = beforeMode,
                    afterMode = attrs.layoutInDisplayCutoutMode,
                    beforeFlags = beforeFlags,
                    afterFlags = attrs.flags,
                    debugLogs = config.debugLogs
                )
            }
            if (window.navigationBarColor != Color.BLACK) {
                window.navigationBarColor = Color.BLACK
            }
            if (window.isNavigationBarContrastEnforced) {
                window.isNavigationBarContrastEnforced = false
            }
            if (decorView != null) {
                BlackBarHelper.attachRootView(
                    rootView = decorView,
                    display = display,
                    packageName = dialog.context?.packageName ?: targetPackageName,
                    targetSdkVersion = resolveTargetSdk(dialog.context),
                    roundedCorners = config.blackBarRoundedCorners,
                    debugLogs = config.debugLogs
                )
                decorView.requestApplyInsets()
            }
            return
        }

        // Remove Bar mode for dialogs
        BlackBarHelper.restoreForDecorView(decorView)

        if (!config.allowDialogsInCutout) {
            restoreDialogWindowState(window)
            return
        }

        val attrs = window.attributes
        synchronized(savedDialogWindowStates) {
            if (!savedDialogWindowStates.containsKey(window)) {
                savedDialogWindowStates[window] = SavedDialogWindowState(
                    layoutInDisplayCutoutMode = attrs.layoutInDisplayCutoutMode,
                    hadNoLimitsFlag =
                        (attrs.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) != 0,
                    fitInsetsTypes = attrs.fitInsetsTypes,
                    navigationBarColor = window.navigationBarColor,
                    isNavigationBarContrastEnforced = window.isNavigationBarContrastEnforced
                )
            }
        }

        val updatedFitTypes = attrs.fitInsetsTypes and COVER_FIT_INSETS_MASK.inv()
        if (attrs.layoutInDisplayCutoutMode !=
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS ||
            attrs.fitInsetsTypes != updatedFitTypes
        ) {
            attrs.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            attrs.fitInsetsTypes = updatedFitTypes
            window.attributes = attrs
        }

        if (window.navigationBarColor != Color.TRANSPARENT) {
            window.navigationBarColor = Color.TRANSPARENT
        }
        if (window.isNavigationBarContrastEnforced) {
            window.isNavigationBarContrastEnforced = false
        }
        decorView?.requestApplyInsets()
    }

    @Suppress("DEPRECATION")
    private fun restoreDialogWindowState(window: Window) {
        val decorView = window.peekDecorView()
        BlackBarHelper.restoreForDecorView(decorView)
        val saved = synchronized(savedDialogWindowStates) {
            savedDialogWindowStates.remove(window)
        } ?: return

        val attrs = window.attributes
        val restoredFlags = if (saved.hadNoLimitsFlag) {
            attrs.flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        } else {
            attrs.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS.inv()
        }
        if (attrs.layoutInDisplayCutoutMode != saved.layoutInDisplayCutoutMode ||
            attrs.flags != restoredFlags ||
            attrs.fitInsetsTypes != saved.fitInsetsTypes
        ) {
            attrs.layoutInDisplayCutoutMode = saved.layoutInDisplayCutoutMode
            attrs.flags = restoredFlags
            attrs.fitInsetsTypes = saved.fitInsetsTypes
            window.attributes = attrs
        }
        window.navigationBarColor = saved.navigationBarColor
        window.isNavigationBarContrastEnforced = saved.isNavigationBarContrastEnforced
        decorView?.requestApplyInsets()
    }

    private fun enforceBlackBarLayoutParams(
        source: String,
        view: View?,
        attrs: WindowManager.LayoutParams,
        display: Display?,
        config: AppConfig
    ) {
        if (!isBlackBarTargetType(attrs.type)) return
        if (!BlackBarHelper.isInternalCoverDisplay(display)) return

        val beforeMode = attrs.layoutInDisplayCutoutMode
        val beforeFlags = attrs.flags
        attrs.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
        attrs.flags = attrs.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS.inv()

        if (beforeMode != attrs.layoutInDisplayCutoutMode || beforeFlags != attrs.flags) {
            val pkg = view?.context?.packageName ?: targetPackageName
            BlackBarHelper.logPolicyChange(
                source = source,
                packageName = pkg,
                targetSdkVersion = resolveTargetSdk(view?.context),
                display = display,
                beforeMode = beforeMode,
                afterMode = attrs.layoutInDisplayCutoutMode,
                beforeFlags = beforeFlags,
                afterFlags = attrs.flags,
                debugLogs = config.debugLogs
            )
        }
    }

    private fun expandRectForCoverPopup(view: View, display: Display?, outRect: Rect) {
        if (!BlackBarHelper.isInternalCoverDisplay(display)) return

        val rootView = view.rootView
        val rootWidth = rootView.width
        val rootHeight = rootView.height
        if (rootWidth <= 0 || rootHeight <= 0) return

        val rootInsets = runCatching { rootView.rootWindowInsets }.getOrNull()
        val imeBottom = rootInsets?.getInsets(WindowInsets.Type.ime())?.bottom ?: 0
        val cut = rootInsets?.displayCutout

        val prev = Rect(outRect)
        if (cut != null && cut.safeInsetLeft > 0 && outRect.left > 0) {
            outRect.left = (outRect.left - cut.safeInsetLeft).coerceAtLeast(0)
        }
        if (cut != null && cut.safeInsetTop > 0 && outRect.top > 0) {
            outRect.top = (outRect.top - cut.safeInsetTop).coerceAtLeast(0)
        }
        if (cut != null && cut.safeInsetRight > 0 && outRect.right < rootWidth) {
            outRect.right = (outRect.right + cut.safeInsetRight).coerceAtMost(rootWidth)
        }
        if (imeBottom == 0 && rootHeight > outRect.bottom) {
            outRect.bottom = rootHeight
        }

        if (outRect != prev) {
            logPopupExpandedIfChanged(targetPackageName, prev.toShortString(), outRect.toShortString())
        }
    }

    private fun resolveEffectiveMode(display: Display?, config: AppConfig): Int {
        if (!config.enabled) return PrefsContract.MODE_PAUSED
        if (!config.perOrientationModes) return config.mode
        val rotation = runCatching { display?.rotation ?: Surface.ROTATION_0 }
            .getOrDefault(Surface.ROTATION_0)
        return config.effectiveModeForRotation(rotation)
    }

    private fun markControllerHidNavBar(controller: Any?) {
        if (controller == null) return
        synchronized(navBarHiddenControllers) {
            navBarHiddenControllers[controller] = true
        }
    }

    @Suppress("DEPRECATION")
    private fun hasWindowHiddenNavBar(view: View): Boolean {
        val root = view.rootView
        val controller = runCatching {
            root.windowInsetsController ?: view.windowInsetsController
        }.getOrNull()
        if (controller != null) {
            val hidNav = synchronized(navBarHiddenControllers) {
                navBarHiddenControllers[controller] == true
            }
            if (hidNav) return true
        }

        val sysUiVis = root.windowSystemUiVisibility
        val legacyHideNavMask = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        return (sysUiVis and legacyHideNavMask) != 0
    }

    @Suppress("DEPRECATION")
    private fun isActiveFullscreenWindow(view: View, visibleNavBottom: Int): Boolean {
        if (!hasWindowHiddenNavBar(view)) return false
        if (visibleNavBottom == 0) return true

        val root = view.rootView
        val behavior = runCatching {
            root.windowInsetsController?.systemBarsBehavior
                ?: view.windowInsetsController?.systemBarsBehavior
        }.getOrNull()
        if (behavior == WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE) {
            return true
        }

        val sysUiVis = root.windowSystemUiVisibility
        val legacyImmersiveMask = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        return (sysUiVis and legacyImmersiveMask) != 0
    }

    private fun isWebViewPackage(packageName: String): Boolean {
        return packageName == "com.google.android.webview" ||
            packageName == "com.android.webview" ||
            packageName.startsWith("com.google.android.webview.")
    }

    private fun isActivityWindow(
        window: Window,
        attrs: WindowManager.LayoutParams? = null
    ): Boolean {
        val callback = window.callback
        if (callback is Dialog) return false
        if (callback is Activity) return true
        val effectiveType = attrs?.type ?: window.attributes.type
        if (effectiveType == WindowManager.LayoutParams.TYPE_BASE_APPLICATION) return true
        if (effectiveType != WindowManager.LayoutParams.TYPE_APPLICATION) return false
        return window.context is Activity
    }

    private fun isBlackBarTargetWindow(
        window: Window,
        attrs: WindowManager.LayoutParams? = null
    ): Boolean {
        if (isActivityWindow(window, attrs)) return true
        val effectiveType = attrs?.type ?: window.attributes.type
        return isBlackBarTargetType(effectiveType)
    }

    private fun isBlackBarTargetType(type: Int): Boolean {
        return (type in WindowManager.LayoutParams.FIRST_APPLICATION_WINDOW..
            WindowManager.LayoutParams.LAST_APPLICATION_WINDOW) ||
            isSupportedDialogOrPopupType(type)
    }

    private fun isBlackBarOverlayWindowType(type: Int): Boolean {
        if (type == WindowManager.LayoutParams.TYPE_APPLICATION_STARTING) return false
        return (type in WindowManager.LayoutParams.FIRST_APPLICATION_WINDOW..
            WindowManager.LayoutParams.LAST_APPLICATION_WINDOW) ||
            type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL ||
            type == WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
    }

    private fun isBlackBarDecorView(view: View): Boolean {
        if (BlackBarHelper.isRegisteredDecorView(view)) return true
        val lp = view.layoutParams as? WindowManager.LayoutParams
        val type = lp?.type ?: WindowManager.LayoutParams.TYPE_BASE_APPLICATION
        return isBlackBarOverlayWindowType(type)
    }

    private fun isSupportedDialogOrPopupType(type: Int): Boolean {
        return type == WindowManager.LayoutParams.TYPE_APPLICATION ||
            type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL ||
            type == WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL ||
            type == WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
    }

    private fun resolveActivityDisplay(activity: Activity): Display? = runCatching {
        activity.display ?: activity.baseContext?.display ?: activity.window?.peekDecorView()?.display
    }.getOrNull()

    private fun resolveDialogDisplay(dialog: Dialog, window: Window): Display? = runCatching {
        window.peekDecorView()?.display ?: dialog.context.display
    }.getOrNull()

    private fun resolveDisplay(window: Window): Display? = runCatching {
        window.peekDecorView()?.display ?: window.context.display
    }.getOrNull()

    private fun resolveViewDisplay(view: View): Display? = runCatching {
        view.display ?: view.rootView.display ?: view.context.display
    }.getOrNull()

    private fun resolveViewRootDisplay(viewRootImpl: Any?, view: View): Display? {
        return runCatching {
            view.display
                ?: (XposedHelpers.getObjectField(viewRootImpl, "mDisplay") as? Display)
                ?: view.context.display
        }.getOrNull()
    }

    private fun resolveWindowManagerDisplay(wmImpl: Any?, view: View): Display? {
        return runCatching {
            view.display
                ?: view.context.display
                ?: (XposedHelpers.getObjectField(wmImpl, "mContext") as? Context)?.display
        }.getOrNull()
    }

    private fun resolveTargetSdk(context: Context?): Int {
        return runCatching { context?.applicationInfo?.targetSdkVersion ?: 0 }.getOrDefault(0)
    }

    private fun sanitizeIfCoverView(
        view: View,
        display: Display?,
        insets: WindowInsets,
        source: String
    ): WindowInsets {
        val config = currentConfig
        if (!BlackBarHelper.isInternalCoverDisplay(display)) return insets
        if (resolveEffectiveMode(display, config) != PrefsContract.MODE_REMOVE_BAR) return insets

        val winType = runCatching {
            (view.rootView.layoutParams as? WindowManager.LayoutParams)?.type
        }.getOrNull() ?: WindowManager.LayoutParams.TYPE_BASE_APPLICATION

        if (winType != WindowManager.LayoutParams.TYPE_BASE_APPLICATION &&
            !config.allowDialogsInCutout
        ) {
            return insets
        }

        val navBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
        val cutInsets = insets.getInsets(WindowInsets.Type.displayCutout())
        val safeCut = insets.displayCutout
        val cutL = maxOf(cutInsets.left, safeCut?.safeInsetLeft ?: 0)
        val cutT = maxOf(cutInsets.top, safeCut?.safeInsetTop ?: 0)
        val cutR = maxOf(cutInsets.right, safeCut?.safeInsetRight ?: 0)
        val cutB = maxOf(cutInsets.bottom, safeCut?.safeInsetBottom ?: 0)
        val cutoutSummary = "$cutL,$cutT,$cutR,$cutB"
        val rotation = runCatching { display?.rotation ?: Surface.ROTATION_0 }
            .getOrDefault(Surface.ROTATION_0)
        val isFullscreen = isActiveFullscreenWindow(view, navBottom)

        val sanitized = InsetsSanitizer.stripCoverInsets(
            insets = insets,
            preserveFullscreenCutout = config.preserveFullscreenCutout,
            isFullscreenWindow = isFullscreen
        )
        if (sanitized !== insets) {
            logInsetsActionIfChanged(
                packageName = targetPackageName,
                action = "Stripped",
                source = source,
                rotation = rotation,
                navBottom = navBottom,
                cutoutSummary = cutoutSummary,
                isFullscreen = isFullscreen
            )
        } else if (config.preserveFullscreenCutout &&
            isFullscreen &&
            (navBottom > 0 || cutL > 0 || cutT > 0 || cutR > 0 || cutB > 0)
        ) {
            logInsetsActionIfChanged(
                packageName = targetPackageName,
                action = "Preserved fullscreen",
                source = source,
                rotation = rotation,
                navBottom = navBottom,
                cutoutSummary = cutoutSummary,
                isFullscreen = isFullscreen
            )
        }
        return sanitized
    }

    private fun ensurePrefs(): XSharedPreferences? {
        xSharedPrefs?.let { return it }
        return synchronized(prefsLock) {
            xSharedPrefs ?: runCatching {
                XSharedPreferences(BuildConfig.APPLICATION_ID, PrefsContract.PREFS_NAME)
            }.getOrNull()?.also { xSharedPrefs = it }
        }
    }

    private fun refreshConfig(packageName: String): AppConfig {
        if (packageName.isEmpty()) return currentConfig
        val prefs = ensurePrefs()
        val config = if (prefs != null) {
            runCatching {
                prefs.reload()
                PrefsContract.readAppConfig(prefs, packageName)
            }.getOrElse { PrefsContract.defaultAppConfig() }
        } else {
            PrefsContract.defaultAppConfig()
        }
        currentConfig = config
        return config
    }

    private fun logInsetsActionIfChanged(
        packageName: String,
        action: String,
        source: String,
        rotation: Int,
        navBottom: Int,
        cutoutSummary: String,
        isFullscreen: Boolean
    ) {
        if (!currentConfig.debugLogs) return
        val key = InsetsLogKey(
            packageName = packageName,
            action = action,
            rotation = rotation,
            navBottom = navBottom,
            cutoutSummary = cutoutSummary,
            isFullscreen = isFullscreen
        )
        if (lastInsetsLogKey == key) return
        lastInsetsLogKey = key
        debugLog(
            "$action ($source): pkg=$packageName, rot=$rotation, navBottom=$navBottom, " +
                "cutout=($cutoutSummary), fullscreen=$isFullscreen"
        )
    }

    private fun logPopupExpandedIfChanged(packageName: String, fromRect: String, toRect: String) {
        if (!currentConfig.debugLogs) return
        val key = PopupLogKey(packageName, fromRect, toRect)
        if (lastPopupLogKey == key) return
        lastPopupLogKey = key
        debugLog("Expanded popup displayFrame: pkg=$packageName, $fromRect->$toRect")
    }

    private fun debugLog(message: String) {
        if (currentConfig.debugLogs) {
            XposedBridge.log("$LOG_PREFIX $message")
        }
    }

    companion object {
        private const val LOG_PREFIX = "[NoCoverBar]"
        private val COVER_FIT_INSETS_MASK =
            WindowInsets.Type.navigationBars() or
                WindowInsets.Type.displayCutout() or
                WindowInsets.Type.tappableElement()

        private val hooksInstalled = AtomicBoolean(false)
        private val prefsLock = Any()
        private val popupMeasureDepth = ThreadLocal<Int>()
        private val navBarHiddenControllers = WeakHashMap<Any, Boolean>()
        private val savedWindowStates = WeakHashMap<Window, SavedWindowState>()
        private val savedDialogWindowStates = WeakHashMap<Window, SavedDialogWindowState>()
        private val lastLoggedWindowKey = WeakHashMap<Window, Int>()
        private val decorToWindow = WeakHashMap<View, WeakReference<Window>>()

        @Volatile
        private var targetPackageName: String = ""

        @Volatile
        private var xSharedPrefs: XSharedPreferences? = null

        @Volatile
        private var currentConfig: AppConfig = PrefsContract.defaultAppConfig()

        @Volatile
        private var lastInsetsLogKey: InsetsLogKey? = null

        @Volatile
        private var lastPopupLogKey: PopupLogKey? = null
    }
}
