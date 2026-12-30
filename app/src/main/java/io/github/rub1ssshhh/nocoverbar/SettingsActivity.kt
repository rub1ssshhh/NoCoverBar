package io.github.rub1ssshhh.nocoverbar

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.Collections
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Minimal native Framework settings UI for per-app NoCoverBar configuration.
 */
class SettingsActivity : Activity() {

    private data class AppEntry(
        val packageName: String,
        val label: String,
        val appInfo: ApplicationInfo,
        val isSystem: Boolean
    )

    private data class DisplayRow(
        val entry: AppEntry,
        val config: AppConfig,
        val hasCustom: Boolean
    )

    private class RowHolder(
        val iconView: ImageView,
        val labelView: TextView,
        val packageView: TextView,
        val statusView: TextView
    ) {
        var boundPackage: String = ""
    }

    private val workerExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val iconCache = LruCache<String, Drawable>(ICON_CACHE_CAPACITY)
    private val inFlightIcons: MutableSet<String> = Collections.synchronizedSet(HashSet())

    private var prefs: SharedPreferences? = null
    private var allApps: List<AppEntry> = emptyList()
    private var appsLoaded: Boolean = false

    private var primaryTextColor: Int = Color.BLACK
    private var secondaryTextColor: Int = Color.DKGRAY
    private var accentColor: Int = Color.BLUE
    private var disabledColor: Int = Color.RED
    private var dividerColor: Int = Color.GRAY

    private lateinit var bannerView: TextView
    private lateinit var searchInput: EditText
    private lateinit var clearSearchButton: Button
    private lateinit var showSystemCheckBox: CheckBox
    private lateinit var listView: ListView
    private lateinit var progressBar: ProgressBar
    private lateinit var emptyView: TextView
    private lateinit var adapter: AppListAdapter
    private var placeholderIcon: Drawable? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(wrapWithSelectedLanguage(newBase))
    }

    private fun wrapWithSelectedLanguage(base: Context): Context {
        val lang = readSelectedLanguage(base)
        if (lang == PrefsContract.LANG_SYSTEM) return base
        val locale = when (lang) {
            PrefsContract.LANG_EN -> Locale.ENGLISH
            PrefsContract.LANG_RU -> Locale.forLanguageTag("ru")
            PrefsContract.LANG_ZH_CN -> Locale.SIMPLIFIED_CHINESE
            else -> return base
        }
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }

    private fun readSelectedLanguage(context: Context): String {
        val stored = runCatching {
            context.getSharedPreferences(PrefsContract.UI_PREFS_NAME, Context.MODE_PRIVATE)
                .getString(PrefsContract.KEY_LANGUAGE, PrefsContract.LANG_SYSTEM)
        }.getOrNull()
        return when (stored) {
            PrefsContract.LANG_EN,
            PrefsContract.LANG_RU,
            PrefsContract.LANG_ZH_CN -> stored
            else -> PrefsContract.LANG_SYSTEM
        }
    }

    private fun languageDisplayName(langCode: String): String {
        return when (langCode) {
            PrefsContract.LANG_EN -> "English"
            PrefsContract.LANG_RU -> "Русский"
            PrefsContract.LANG_ZH_CN -> "简体中文"
            else -> getString(R.string.lang_system)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(savedInstanceState)

        resolveThemeColors()
        placeholderIcon = runCatching { getDrawable(android.R.drawable.sym_def_app_icon) }.getOrNull()
        prefs = openWorldReadablePrefs()

        val rootLayout = buildContentView()
        rootLayout.setOnApplyWindowInsetsListener { view, insets ->
            val systemSafe = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            val imeSafe = insets.getInsets(WindowInsets.Type.ime())
            view.setPadding(systemSafe.left, systemSafe.top, systemSafe.right, 0)
            val bottomInset = maxOf(systemSafe.bottom, imeSafe.bottom)
            listView.setPadding(0, dp(4), 0, dp(8) + bottomInset)
            emptyView.setPadding(dp(24), dp(24), dp(24), dp(24) + bottomInset)
            WindowInsets.CONSUMED
        }
        setContentView(rootLayout)
        configureEdgeToEdgeWindow()
        rootLayout.requestApplyInsets()
        updateBannerVisibility()
        loadInstalledApps()
    }

    @Suppress("DEPRECATION")
    private fun configureEdgeToEdgeWindow() {
        window.setDecorFitsSystemWindows(false)
        val attrs = window.attributes
        if (attrs.layoutInDisplayCutoutMode !=
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        ) {
            attrs.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            window.attributes = attrs
        }
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.isNavigationBarContrastEnforced = false
        window.isStatusBarContrastEnforced = false

        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val lightMask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(
            if (isNight) 0 else lightMask,
            lightMask
        )
    }

    override fun onDestroy() {
        workerExecutor.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun openWorldReadablePrefs(): SharedPreferences? {
        return try {
            getSharedPreferences(PrefsContract.PREFS_NAME, Context.MODE_WORLD_READABLE)
        } catch (_: SecurityException) {
            null
        }
    }

    private fun resolveThemeColors() {
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        primaryTextColor = resolveThemeColor(
            android.R.attr.textColorPrimary,
            if (isNight) Color.WHITE else Color.BLACK
        )
        secondaryTextColor = resolveThemeColor(
            android.R.attr.textColorSecondary,
            if (isNight) Color.LTGRAY else Color.DKGRAY
        )
        accentColor = resolveThemeColor(
            android.R.attr.colorAccent,
            if (isNight) Color.parseColor("#82B1FF") else Color.parseColor("#1976D2")
        )
        disabledColor = if (isNight) Color.parseColor("#FF8A80") else Color.parseColor("#C62828")
        dividerColor = Color.argb(
            32,
            Color.red(primaryTextColor),
            Color.green(primaryTextColor),
            Color.blue(primaryTextColor)
        )
    }

    private fun resolveThemeColor(attr: Int, fallback: Int): Int {
        val ta = obtainStyledAttributes(intArrayOf(attr))
        return try {
            ta.getColorStateList(0)?.defaultColor ?: ta.getColor(0, fallback)
        } catch (_: Throwable) {
            fallback
        } finally {
            ta.recycle()
        }
    }

    private fun buildContentView(): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Top bar
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(8), dp(4))
        }
        val titleView = TextView(this).apply {
            text = getString(R.string.header_title_format, BuildConfig.VERSION_NAME)
            setTextColor(primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val settingsButton = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = getString(R.string.settings_button)
            setTextColor(accentColor)
            isAllCaps = false
            setOnClickListener { showGlobalSettingsDialog() }
        }
        header.addView(titleView)
        header.addView(settingsButton)
        root.addView(header)

        // SecurityException / read-only warning banner
        bannerView = TextView(this).apply {
            text = getString(R.string.module_not_active_banner)
            setBackgroundColor(Color.parseColor("#C62828"))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            visibility = View.GONE
        }
        root.addView(
            bannerView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        // Scope hint above search row
        val scopeHintView = TextView(this).apply {
            text = getString(R.string.scope_hint)
            setTextColor(secondaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(16), dp(2), dp(16), dp(6))
        }
        root.addView(
            scopeHintView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        // Search row
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(2), dp(8), dp(0))
        }
        searchInput = EditText(this).apply {
            hint = getString(R.string.search_hint)
            isSingleLine = true
            maxLines = 1
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        clearSearchButton = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "\u2715"
            contentDescription = getString(R.string.clear_search)
            setTextColor(secondaryTextColor)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnClickListener { searchInput.setText("") }
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                clearSearchButton.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                applyFilterAndSort()
            }
        })
        searchRow.addView(searchInput)
        searchRow.addView(clearSearchButton)
        root.addView(searchRow)

        // System apps toggle
        showSystemCheckBox = CheckBox(this).apply {
            text = getString(R.string.show_system_apps)
            isChecked = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(primaryTextColor)
            setOnCheckedChangeListener { _, _ -> applyFilterAndSort() }
        }
        val checkWrapper = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(2), dp(16), dp(6))
            addView(showSystemCheckBox)
        }
        root.addView(checkWrapper)

        root.addView(createDividerView())

        // App list container
        val listContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        adapter = AppListAdapter()
        listView = ListView(this).apply {
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(8))
            this.adapter = this@SettingsActivity.adapter
            setOnItemClickListener { _, _, position, _ ->
                val row = this@SettingsActivity.adapter.getItem(position)
                showAppSettingsDialog(row.entry)
            }
        }
        listContainer.addView(
            listView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        emptyView = TextView(this).apply {
            text = getString(R.string.empty_app_list)
            setTextColor(secondaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = View.GONE
        }
        listContainer.addView(
            emptyView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        progressBar = ProgressBar(this).apply {
            isIndeterminate = true
        }
        listContainer.addView(
            progressBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        root.addView(listContainer)
        return root
    }

    private fun updateBannerVisibility() {
        bannerView.visibility = if (prefs == null) View.VISIBLE else View.GONE
    }

    private fun loadInstalledApps() {
        progressBar.visibility = View.VISIBLE
        emptyView.visibility = View.GONE
        workerExecutor.execute {
            val pm = packageManager
            val installed = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
            val entries = ArrayList<AppEntry>(installed.size)
            for (appInfo in installed) {
                val pkg = appInfo.packageName ?: continue
                if (pkg == BuildConfig.APPLICATION_ID) continue
                val label = runCatching { pm.getApplicationLabel(appInfo).toString() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: pkg
                val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                entries.add(AppEntry(pkg, label, appInfo, isSystem))
            }

            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                allApps = entries
                appsLoaded = true
                progressBar.visibility = View.GONE
                applyFilterAndSort()
            }
        }
    }

    private fun applyFilterAndSort() {
        if (!appsLoaded) return
        val query = searchInput.text?.toString()?.trim().orEmpty()
        val showSystem = showSystemCheckBox.isChecked
        val locale = resources.configuration.locales[0] ?: Locale.getDefault()

        val filtered = ArrayList<DisplayRow>()
        for (entry in allApps) {
            val hasCustom = PrefsContract.hasCustomSettings(prefs, entry.packageName)
            if (!showSystem && entry.isSystem && !hasCustom) {
                continue
            }
            if (query.isNotEmpty() &&
                !entry.label.contains(query, ignoreCase = true) &&
                !entry.packageName.contains(query, ignoreCase = true)
            ) {
                continue
            }
            val config = PrefsContract.readAppConfig(prefs, entry.packageName)
            filtered.add(DisplayRow(entry, config, hasCustom))
        }

        filtered.sortWith(
            compareByDescending<DisplayRow> { it.hasCustom }
                .thenBy { it.entry.label.lowercase(locale) }
                .thenBy { it.entry.packageName }
        )

        adapter.submitRows(filtered)
        emptyView.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showAppSettingsDialog(entry: AppEntry) {
        val currentPrefs = prefs
        val isWritable = currentPrefs != null
        val initialConfig = PrefsContract.readAppConfig(currentPrefs, entry.packageName)
        val config = initialConfig

        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        scroll.addView(container)

        val pkgView = TextView(this).apply {
            text = entry.packageName
            setTextColor(secondaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, 0, dp(10))
        }
        container.addView(pkgView)

        if (!isWritable) {
            val notice = TextView(this).apply {
                text = getString(R.string.read_only_notice)
                setTextColor(disabledColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, 0, 0, dp(10))
            }
            container.addView(notice)
        }

        // Mode selection block (RadioGroup + 3 RadioButtons with descriptions)
        val modeHeader = TextView(this).apply {
            text = getString(R.string.app_mode_section_title)
            setTextColor(primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(2), 0, dp(6))
        }
        container.addView(modeHeader)

        val radioGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
        }
        val removeBarId = View.generateViewId()
        val blackBarId = View.generateViewId()
        val pausedId = View.generateViewId()

        addModeRadioOption(
            group = radioGroup,
            id = removeBarId,
            title = getString(R.string.mode_remove_bar_title),
            description = getString(R.string.mode_remove_bar_desc),
            enabled = isWritable
        )
        addModeRadioOption(
            group = radioGroup,
            id = blackBarId,
            title = getString(R.string.mode_black_bar_title),
            description = getString(R.string.mode_black_bar_desc),
            enabled = isWritable
        )
        addModeRadioOption(
            group = radioGroup,
            id = pausedId,
            title = getString(R.string.mode_paused_title),
            description = getString(R.string.mode_paused_desc),
            enabled = isWritable
        )

        val initialCheckedId = when (config.mode) {
            PrefsContract.MODE_BLACK_BAR -> blackBarId
            PrefsContract.MODE_PAUSED -> pausedId
            else -> removeBarId
        }
        radioGroup.check(initialCheckedId)
        container.addView(
            radioGroup,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        var dialogRef: AlertDialog? = null
        fun updateResetButtonState() {
            dialogRef?.getButton(AlertDialog.BUTTON_NEUTRAL)?.isEnabled =
                isWritable && PrefsContract.hasCustomSettings(currentPrefs, entry.packageName)
        }

        // Section A: "Remove bar" options (visible only in MODE_REMOVE_BAR)
        val removeBarOptionsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        removeBarOptionsContainer.addView(createSpacedDividerView(topDp = 4, bottomDp = 10))
        val removeOptionsHeader = TextView(this).apply {
            text = getString(R.string.remove_bar_options_title)
            setTextColor(primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(6))
        }
        removeBarOptionsContainer.addView(removeOptionsHeader)

        val dialogsSwitch = addSwitchRow(
            container = removeBarOptionsContainer,
            title = getString(R.string.pref_dialogs_title),
            description = getString(R.string.pref_dialogs_desc),
            checked = config.allowDialogsInCutout,
            enabled = isWritable
        ) { isChecked ->
            currentPrefs?.edit()
                ?.putBoolean(PrefsContract.dialogsKey(entry.packageName), isChecked)
                ?.apply()
            applyFilterAndSort()
            updateResetButtonState()
        }

        val preserveFullscreenSwitch = addSwitchRow(
            container = removeBarOptionsContainer,
            title = getString(R.string.pref_preserve_fullscreen_title),
            description = getString(R.string.pref_preserve_fullscreen_desc),
            checked = config.preserveFullscreenCutout,
            enabled = isWritable
        ) { isChecked ->
            currentPrefs?.edit()
                ?.putBoolean(PrefsContract.preserveFullscreenKey(entry.packageName), isChecked)
                ?.apply()
            applyFilterAndSort()
            updateResetButtonState()
        }
        container.addView(removeBarOptionsContainer)

        // Section B: "Black bar" options (visible only in MODE_BLACK_BAR)
        val blackBarOptionsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        blackBarOptionsContainer.addView(createSpacedDividerView(topDp = 4, bottomDp = 10))
        val blackBarOptionsHeader = TextView(this).apply {
            text = getString(R.string.section_black_bar_options)
            setTextColor(primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(6))
        }
        blackBarOptionsContainer.addView(blackBarOptionsHeader)

        val roundedCornersSwitch = addSwitchRow(
            container = blackBarOptionsContainer,
            title = getString(R.string.pref_black_bar_rounded_corners_title),
            description = getString(R.string.pref_black_bar_rounded_corners_desc),
            checked = config.blackBarRoundedCorners,
            enabled = isWritable
        ) { isChecked ->
            currentPrefs?.edit()
                ?.putBoolean(PrefsContract.blackBarRoundedCornersKey(entry.packageName), isChecked)
                ?.apply()
            applyFilterAndSort()
            updateResetButtonState()
        }
        container.addView(blackBarOptionsContainer)

        fun syncModeOptionSections(mode: Int) {
            val isRemoveBar = mode == PrefsContract.MODE_REMOVE_BAR
            val isBlackBar = mode == PrefsContract.MODE_BLACK_BAR
            removeBarOptionsContainer.visibility = if (isRemoveBar) View.VISIBLE else View.GONE
            dialogsSwitch.isEnabled = isWritable && isRemoveBar
            preserveFullscreenSwitch.isEnabled = isWritable && isRemoveBar
            blackBarOptionsContainer.visibility = if (isBlackBar) View.VISIBLE else View.GONE
            roundedCornersSwitch.isEnabled = isWritable && isBlackBar
        }
        syncModeOptionSections(config.mode)

        radioGroup.setOnCheckedChangeListener { _, checkedId ->
            val newMode = when (checkedId) {
                blackBarId -> PrefsContract.MODE_BLACK_BAR
                pausedId -> PrefsContract.MODE_PAUSED
                else -> PrefsContract.MODE_REMOVE_BAR
            }
            currentPrefs?.edit()
                ?.putInt(PrefsContract.modeKey(entry.packageName), newMode)
                ?.remove(PrefsContract.legacyEnabledKey(entry.packageName))
                ?.remove(PrefsContract.legacyBlackBarModeKey(entry.packageName))
                ?.remove(PrefsContract.legacyKeepCutoutKey(entry.packageName))
                ?.apply()
            syncModeOptionSections(newMode)
            applyFilterAndSort()
            updateResetButtonState()
        }

        // Force Stop reminder above buttons
        container.addView(createSpacedDividerView(topDp = 2, bottomDp = 10))
        val forceStopNotice = TextView(this).apply {
            text = getString(R.string.force_stop_notice)
            setTextColor(secondaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(2), 0, dp(4))
        }
        container.addView(forceStopNotice)

        val dialog = AlertDialog.Builder(this)
            .setTitle(entry.label)
            .setView(scroll)
            .setPositiveButton(R.string.action_done) { _, _ ->
                if (isWritable) {
                    val updatedConfig = PrefsContract.readAppConfig(currentPrefs, entry.packageName)
                    if (updatedConfig != initialConfig) {
                        showForceStopConfirmDialog(entry)
                    }
                }
            }
            .setNeutralButton(R.string.action_reset_defaults) { _, _ ->
                if (currentPrefs != null) {
                    PrefsContract.clearAppSettings(currentPrefs.edit(), entry.packageName).apply()
                    applyFilterAndSort()
                    val updatedConfig = PrefsContract.readAppConfig(currentPrefs, entry.packageName)
                    if (updatedConfig != initialConfig) {
                        showForceStopConfirmDialog(entry)
                    }
                }
            }
            .create()

        dialogRef = dialog
        dialog.setOnShowListener {
            updateResetButtonState()
        }
        dialog.show()
    }

    private fun showForceStopConfirmDialog(entry: AppEntry) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.force_stop_dialog_title))
            .setMessage(getString(R.string.force_stop_dialog_message, entry.label))
            .setNegativeButton(R.string.action_later, null)
            .setPositiveButton(R.string.action_yes) { _, _ ->
                forceStopApp(entry)
            }
            .show()
    }

    private fun forceStopApp(entry: AppEntry) {
        if (!PACKAGE_NAME_REGEX.matches(entry.packageName)) {
            openAppDetailsSettings(entry.packageName)
            return
        }
        runCatching {
            workerExecutor.execute {
                val success = runCatching {
                    val process = ProcessBuilder("su", "-c", "am force-stop ${entry.packageName}")
                        .redirectErrorStream(true)
                        .start()
                    try {
                        val finished = process.waitFor(4, TimeUnit.SECONDS)
                        val ok = finished && process.exitValue() == 0
                        if (!finished) {
                            process.destroyForcibly()
                        }
                        ok
                    } finally {
                        runCatching { process.inputStream.close() }
                        runCatching { process.outputStream.close() }
                        runCatching { process.errorStream.close() }
                    }
                }.getOrDefault(false)

                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    if (success) {
                        Toast.makeText(
                            this,
                            getString(R.string.force_stop_success, entry.label),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(
                            this,
                            getString(R.string.force_stop_fallback_toast),
                            Toast.LENGTH_SHORT
                        ).show()
                        openAppDetailsSettings(entry.packageName)
                    }
                }
            }
        }
    }

    private fun openAppDetailsSettings(packageName: String) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null)
        )
        runCatching { startActivity(intent) }
    }

    private fun addModeRadioOption(
        group: RadioGroup,
        id: Int,
        title: String,
        description: String,
        enabled: Boolean
    ): RadioButton {
        val radioButton = RadioButton(this).apply {
            this.id = id
            text = title
            setTextColor(primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            isEnabled = enabled
            setPadding(dp(8), dp(4), 0, dp(2))
        }
        val descView = TextView(this).apply {
            text = description
            setTextColor(secondaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(34), 0, 0, dp(10))
            if (enabled) {
                setOnClickListener { group.check(id) }
            }
        }
        group.addView(
            radioButton,
            RadioGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        group.addView(
            descView,
            RadioGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        return radioButton
    }

    private fun showGlobalSettingsDialog() {
        val currentPrefs = prefs
        val isWritable = currentPrefs != null
        val debugEnabled = PrefsContract.readDebugLogs(currentPrefs)

        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        scroll.addView(container)

        if (!isWritable) {
            val notice = TextView(this).apply {
                text = getString(R.string.read_only_notice)
                setTextColor(disabledColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, 0, 0, dp(10))
            }
            container.addView(notice)
        }

        var globalDialogRef: AlertDialog? = null
        val currentLang = readSelectedLanguage(this)

        val languageRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(0, dp(6), 0, dp(10))
            runCatching {
                val outValue = TypedValue()
                if (theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)) {
                    setBackgroundResource(outValue.resourceId)
                }
            }
            setOnClickListener {
                showLanguagePickerDialog(currentLang, globalDialogRef)
            }
        }
        val languageTitle = TextView(this).apply {
            text = getString(R.string.pref_language_title)
            setTextColor(primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        val languageValue = TextView(this).apply {
            text = languageDisplayName(currentLang)
            setTextColor(secondaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(2), 0, 0)
        }
        languageRow.addView(languageTitle)
        languageRow.addView(languageValue)
        container.addView(
            languageRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        container.addView(createSpacedDividerView(topDp = 2, bottomDp = 8))

        addSwitchRow(
            container = container,
            title = getString(R.string.pref_debug_logs_title),
            description = getString(R.string.pref_debug_logs_desc),
            checked = debugEnabled,
            enabled = isWritable
        ) { isChecked ->
            currentPrefs?.edit()
                ?.putBoolean(PrefsContract.KEY_DEBUG_LOGS, isChecked)
                ?.apply()
        }

        container.addView(createSpacedDividerView(topDp = 4, bottomDp = 8))

        val helpTitle = TextView(this).apply {
            text = getString(R.string.help_title)
            setTextColor(primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(6))
        }
        container.addView(helpTitle)

        val helpBody = TextView(this).apply {
            text = getString(R.string.help_body)
            setTextColor(secondaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        container.addView(helpBody)

        val globalDialog = AlertDialog.Builder(this)
            .setTitle(R.string.global_settings_title)
            .setView(scroll)
            .setPositiveButton(R.string.action_done, null)
            .create()
        globalDialogRef = globalDialog
        globalDialog.show()
    }

    private fun showLanguagePickerDialog(currentLang: String, parentDialog: AlertDialog?) {
        val codes = arrayOf(
            PrefsContract.LANG_SYSTEM,
            PrefsContract.LANG_EN,
            PrefsContract.LANG_RU,
            PrefsContract.LANG_ZH_CN
        )
        val labels = arrayOf<CharSequence>(
            getString(R.string.lang_system),
            "English",
            "Русский",
            "简体中文"
        )
        val checkedIndex = codes.indexOf(currentLang).let { if (it >= 0) it else 0 }

        AlertDialog.Builder(this)
            .setTitle(R.string.pref_language_title)
            .setSingleChoiceItems(labels, checkedIndex) { langDialog, which ->
                val selectedCode = codes[which]
                if (selectedCode != currentLang) {
                    getSharedPreferences(PrefsContract.UI_PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putString(PrefsContract.KEY_LANGUAGE, selectedCode)
                        .apply()
                    langDialog.dismiss()
                    parentDialog?.dismiss()
                    recreate()
                } else {
                    langDialog.dismiss()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun addSwitchRow(
        container: LinearLayout,
        title: String,
        description: String,
        checked: Boolean,
        enabled: Boolean,
        onChanged: (Boolean) -> Unit
    ): Switch {
        val switchView = Switch(this).apply {
            text = title
            setTextColor(primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            switchPadding = dp(12)
            isChecked = checked
            isEnabled = enabled
            setPadding(0, dp(4), 0, dp(2))
            setOnCheckedChangeListener { _, isChecked -> onChanged(isChecked) }
        }
        val descView = TextView(this).apply {
            text = description
            setTextColor(secondaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, 0, dp(12))
        }
        container.addView(
            switchView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        container.addView(
            descView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        return switchView
    }

    private fun createDividerView(): View {
        return View(this).apply {
            setBackgroundColor(dividerColor)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                1
            )
        }
    }

    private fun createSpacedDividerView(topDp: Int, bottomDp: Int): View {
        return View(this).apply {
            setBackgroundColor(dividerColor)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                1
            ).apply {
                topMargin = dp(topDp)
                bottomMargin = dp(bottomDp)
            }
        }
    }

    private fun formatStatus(config: AppConfig): Pair<String, Int> {
        if (config.isBlackBarMode) {
            val text = if (config.blackBarRoundedCorners) {
                getString(R.string.status_black_bar)
            } else {
                "${getString(R.string.status_black_bar)} • ${getString(R.string.status_square_corners)}"
            }
            return text to accentColor
        }
        if (config.isPaused) {
            return getString(R.string.status_paused) to disabledColor
        }
        val parts = ArrayList<String>(2)
        if (config.allowDialogsInCutout) {
            parts.add(getString(R.string.status_dialogs_on))
        }
        if (!config.preserveFullscreenCutout) {
            parts.add(getString(R.string.status_fullscreen_off))
        }
        return parts.joinToString(" • ") to accentColor
    }

    private fun requestAppIcon(entry: AppEntry) {
        val pkg = entry.packageName
        if (!inFlightIcons.add(pkg)) return
        val appInfo = entry.appInfo
        workerExecutor.execute {
            try {
                if (isFinishing || isDestroyed) return@execute
                if (iconCache.get(pkg) == null) {
                    val loaded = runCatching { packageManager.getApplicationIcon(appInfo) }.getOrNull()
                    if (loaded != null) {
                        iconCache.put(pkg, loaded)
                        mainHandler.post {
                            if (isFinishing || isDestroyed) return@post
                            for (i in 0 until listView.childCount) {
                                val holder = listView.getChildAt(i)?.tag as? RowHolder ?: continue
                                if (holder.boundPackage == pkg) {
                                    holder.iconView.setImageDrawable(loaded)
                                    break
                                }
                            }
                        }
                    }
                }
            } finally {
                inFlightIcons.remove(pkg)
            }
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private inner class AppListAdapter : BaseAdapter() {

        private var rows: List<DisplayRow> = emptyList()

        fun submitRows(newRows: List<DisplayRow>) {
            rows = newRows
            notifyDataSetChanged()
        }

        override fun getCount(): Int = rows.size

        override fun getItem(position: Int): DisplayRow = rows[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view: View
            val holder: RowHolder
            if (convertView == null) {
                val rowLayout = LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    minimumHeight = dp(64)
                }
                val iconView = ImageView(this@SettingsActivity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                        marginEnd = dp(14)
                    }
                }
                val textColumn = LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    )
                }
                val labelView = TextView(this@SettingsActivity).apply {
                    setTextColor(primaryTextColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    setTypeface(typeface, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val packageView = TextView(this@SettingsActivity).apply {
                    setTextColor(secondaryTextColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val statusView = TextView(this@SettingsActivity).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(0, dp(2), 0, 0)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                textColumn.addView(labelView)
                textColumn.addView(packageView)
                textColumn.addView(statusView)
                rowLayout.addView(iconView)
                rowLayout.addView(textColumn)

                holder = RowHolder(iconView, labelView, packageView, statusView)
                rowLayout.tag = holder
                view = rowLayout
            } else {
                view = convertView
                holder = convertView.tag as RowHolder
            }

            val row = getItem(position)
            val entry = row.entry
            holder.boundPackage = entry.packageName
            holder.labelView.text = entry.label
            holder.packageView.text = entry.packageName

            if (row.hasCustom) {
                val (statusText, statusColor) = formatStatus(row.config)
                holder.statusView.text = statusText
                holder.statusView.setTextColor(statusColor)
                holder.statusView.visibility = View.VISIBLE
            } else {
                holder.statusView.text = ""
                holder.statusView.visibility = View.GONE
            }

            val cachedIcon = iconCache.get(entry.packageName)
            if (cachedIcon != null) {
                holder.iconView.setImageDrawable(cachedIcon)
            } else {
                holder.iconView.setImageDrawable(placeholderIcon)
                requestAppIcon(entry)
            }

            return view
        }
    }

    companion object {
        private const val ICON_CACHE_CAPACITY = 160
        private val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z0-9._]+$")
    }
}
