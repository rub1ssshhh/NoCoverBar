package io.github.rub1ssshhh.nocoverbar

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.res.ColorStateList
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
import android.text.InputFilter
import android.text.InputType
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
import android.widget.AdapterView
import android.widget.ArrayAdapter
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
import android.widget.Spinner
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
        val pkg = entry.packageName
        val currentPrefs = prefs
        val isWritable = currentPrefs != null
        val initialConfig = PrefsContract.readAppConfig(currentPrefs, pkg)

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            isFocusableInTouchMode = true
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        scroll.addView(container)

        val headerLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(6))
        }
        val headerTitleView = TextView(this).apply {
            text = entry.label
            setTextColor(primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val headerPkgView = TextView(this).apply {
            text = pkg
            setTextColor(secondaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, dp(2), 0, 0)
        }
        headerLayout.addView(headerTitleView)
        headerLayout.addView(headerPkgView)

        if (!isWritable) {
            val notice = TextView(this).apply {
                text = getString(R.string.read_only_notice)
                setTextColor(disabledColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, 0, 0, dp(8))
            }
            container.addView(notice)
        }

        var dialogRef: AlertDialog? = null
        fun updateResetButtonState() {
            dialogRef?.getButton(AlertDialog.BUTTON_NEUTRAL)?.isEnabled =
                isWritable && PrefsContract.hasCustomSettings(currentPrefs, pkg)
        }

        // Block 1: Main enabled switch (pause toggle)
        val enabledSwitch = Switch(this).apply {
            text = getString(R.string.pref_app_enabled_title)
            setTextColor(primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            switchPadding = dp(12)
            isChecked = initialConfig.enabled
            isEnabled = isWritable
            setPadding(0, dp(4), 0, dp(4))
        }
        container.addView(
            enabledSwitch,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val pausedHintView = TextView(this).apply {
            text = getString(R.string.hint_app_paused)
            setTextColor(secondaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(6), 0, dp(8))
        }
        container.addView(pausedHintView)

        val activeBodyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        container.addView(activeBodyContainer)

        // Block 2: Mode selection (4 flat options with info buttons for Remove bar & Black bar)
        activeBodyContainer.addView(createSpacedDividerView(topDp = 4, bottomDp = 8))

        val modesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun createModeRadio(title: String): RadioButton {
            return RadioButton(this).apply {
                text = title
                setTextColor(primaryTextColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                isEnabled = isWritable
                setPadding(dp(6), dp(5), 0, dp(5))
            }
        }

        fun createInfoIcon(titleRes: Int, descRes: Int): ImageView {
            return ImageView(this).apply {
                val pad = dp(8)
                setPadding(pad, pad, pad, pad)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setImageResource(R.drawable.ic_info_outline)
                imageTintList = ColorStateList.valueOf(secondaryTextColor)
                contentDescription = getString(R.string.cd_mode_info)
                isClickable = true
                isFocusable = true
                runCatching {
                    val outValue = TypedValue()
                    if (theme.resolveAttribute(
                            android.R.attr.selectableItemBackgroundBorderless,
                            outValue,
                            true
                        )
                    ) {
                        setBackgroundResource(outValue.resourceId)
                    }
                }
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                setOnClickListener { showModeInfoDialog(titleRes, descRes) }
            }
        }

        fun addRadioWithInfo(titleRes: Int, descRes: Int): RadioButton {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val radio = createModeRadio(getString(titleRes)).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(radio)
            row.addView(createInfoIcon(titleRes, descRes))
            modesContainer.addView(
                row,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            return radio
        }

        val removeBarRadio = addRadioWithInfo(R.string.mode_remove_bar, R.string.desc_mode_remove_bar)
        val blackBarRadio = addRadioWithInfo(R.string.mode_black_bar, R.string.desc_mode_black_bar)
        val systemDefaultRadio = createModeRadio(getString(R.string.mode_system_default))
        modesContainer.addView(
            systemDefaultRadio,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        val perOrientationRadio = createModeRadio(getString(R.string.mode_per_orientation))
        modesContainer.addView(
            perOrientationRadio,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        fun updateRadioChecks(selectedRadio: RadioButton) {
            removeBarRadio.isChecked = selectedRadio === removeBarRadio
            blackBarRadio.isChecked = selectedRadio === blackBarRadio
            systemDefaultRadio.isChecked = selectedRadio === systemDefaultRadio
            perOrientationRadio.isChecked = selectedRadio === perOrientationRadio
        }

        val initialSelectedRadio = when {
            initialConfig.perOrientationModes -> perOrientationRadio
            initialConfig.mode == PrefsContract.MODE_BLACK_BAR -> blackBarRadio
            initialConfig.mode == PrefsContract.MODE_PAUSED -> systemDefaultRadio
            else -> removeBarRadio
        }
        updateRadioChecks(initialSelectedRadio)

        activeBodyContainer.addView(
            modesContainer,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        // Per-orientation mode spinners directly under the 3rd RadioButton
        val perOrientationContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(2), 0, dp(4))
        }
        val spinnerLabels = arrayOf(
            getString(R.string.mode_remove_bar),
            getString(R.string.mode_black_bar),
            getString(R.string.mode_system_default)
        )
        val angleLabels = arrayOf("0°", "90°", "180°", "270°")
        val rotSpinners = ArrayList<Spinner>(4)
        var isSyncingSpinners = true

        // Block 3: Contextual mode options
        val blackBarOptionsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        blackBarOptionsContainer.addView(createSpacedDividerView(topDp = 4, bottomDp = 8))
        val roundedCornersSwitch = addSwitchRow(
            container = blackBarOptionsContainer,
            title = getString(R.string.pref_black_bar_rounded_corners_title),
            description = getString(R.string.pref_black_bar_rounded_corners_desc),
            checked = initialConfig.blackBarRoundedCorners,
            enabled = isWritable
        ) { isChecked ->
            currentPrefs?.edit()
                ?.putBoolean(PrefsContract.blackBarRoundedCornersKey(pkg), isChecked)
                ?.apply()
            applyFilterAndSort()
            updateResetButtonState()
        }

        val removeBarOptionsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        removeBarOptionsContainer.addView(createSpacedDividerView(topDp = 4, bottomDp = 8))
        val dialogsSwitch = addSwitchRow(
            container = removeBarOptionsContainer,
            title = getString(R.string.pref_dialogs_title),
            description = getString(R.string.pref_dialogs_desc),
            checked = initialConfig.allowDialogsInCutout,
            enabled = isWritable
        ) { isChecked ->
            currentPrefs?.edit()
                ?.putBoolean(PrefsContract.dialogsKey(pkg), isChecked)
                ?.apply()
            applyFilterAndSort()
            updateResetButtonState()
        }
        val preserveFullscreenSwitch = addSwitchRow(
            container = removeBarOptionsContainer,
            title = getString(R.string.pref_preserve_fullscreen_title),
            description = getString(R.string.pref_preserve_fullscreen_desc),
            checked = initialConfig.preserveFullscreenCutout,
            enabled = isWritable
        ) { isChecked ->
            currentPrefs?.edit()
                ?.putBoolean(PrefsContract.preserveFullscreenKey(pkg), isChecked)
                ?.apply()
            applyFilterAndSort()
            updateResetButtonState()
        }

        fun syncConfigUi(cfg: AppConfig) {
            enabledSwitch.isChecked = cfg.enabled
            activeBodyContainer.visibility = if (cfg.enabled) View.VISIBLE else View.GONE
            pausedHintView.visibility = if (cfg.enabled) View.GONE else View.VISIBLE
            perOrientationContainer.visibility =
                if (cfg.perOrientationModes) View.VISIBLE else View.GONE

            val showBlackBar = cfg.usesBlackBarInAnyOrientation()
            val showRemoveBar = cfg.usesRemoveBarInAnyOrientation()
            blackBarOptionsContainer.visibility = if (showBlackBar) View.VISIBLE else View.GONE
            roundedCornersSwitch.isEnabled = isWritable && showBlackBar
            removeBarOptionsContainer.visibility = if (showRemoveBar) View.VISIBLE else View.GONE
            dialogsSwitch.isEnabled = isWritable && showRemoveBar
            preserveFullscreenSwitch.isEnabled = isWritable && showRemoveBar
            scroll.post { scroll.invalidate() }
        }

        for (rot in 0..3) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(2), 0, dp(2))
            }
            val labelView = TextView(this).apply {
                text = angleLabels[rot]
                setTextColor(primaryTextColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(typeface, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val initialRotMode = when (rot) {
                1 -> initialConfig.modeRot90
                2 -> initialConfig.modeRot180
                3 -> initialConfig.modeRot270
                else -> initialConfig.modeRot0
            }
            val spinner = Spinner(this).apply {
                adapter = createCompactSpinnerAdapter(spinnerLabels)
                setSelection(initialRotMode.coerceIn(0, spinnerLabels.lastIndex))
                minimumHeight = dp(36)
                isEnabled = isWritable
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(
                        parent: AdapterView<*>?,
                        view: View?,
                        position: Int,
                        id: Long
                    ) {
                        if (isSyncingSpinners || !isWritable || currentPrefs == null) return
                        currentPrefs.edit()
                            .putInt(PrefsContract.orientationModeKey(pkg, rot), position)
                            .apply()
                        syncConfigUi(PrefsContract.readAppConfig(currentPrefs, pkg))
                        applyFilterAndSort()
                        updateResetButtonState()
                    }

                    override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                }
            }
            rotSpinners.add(spinner)
            row.addView(labelView)
            row.addView(spinner)
            perOrientationContainer.addView(row)
        }
        isSyncingSpinners = false
        activeBodyContainer.addView(perOrientationContainer)

        activeBodyContainer.addView(blackBarOptionsContainer)
        activeBodyContainer.addView(removeBarOptionsContainer)

        // Block 4: Auto-rotate (360)
        activeBodyContainer.addView(createSpacedDividerView(topDp = 4, bottomDp = 8))
        addSwitchRow(
            container = activeBodyContainer,
            title = getString(R.string.pref_auto_rotate_title),
            description = getString(R.string.pref_auto_rotate_desc),
            checked = initialConfig.autoRotate,
            enabled = isWritable
        ) { isChecked ->
            currentPrefs?.edit()
                ?.putBoolean(PrefsContract.autoRotateKey(pkg), isChecked)
                ?.apply()
            applyFilterAndSort()
            updateResetButtonState()
        }

        // Block 5: Smallest width (dp)
        activeBodyContainer.addView(createSpacedDividerView(topDp = 4, bottomDp = 8))
        val scaleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        val scaleTitleView = TextView(this).apply {
            text = getString(R.string.pref_smallest_width_title)
            setTextColor(primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val scaleEditText = EditText(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT)
            minHeight = dp(36)
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(3))
            isSingleLine = true
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(primaryTextColor)
            hint = getString(R.string.hint_smallest_width_auto)
            isEnabled = isWritable
            if (initialConfig.hasCustomSmallestWidth) {
                setText(initialConfig.smallestWidthDp.toString())
            }
        }
        val resetScaleButton = TextView(this).apply {
            text = "\u2715"
            contentDescription = getString(R.string.cd_reset_smallest_width)
            setTextColor(secondaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            isClickable = isWritable
            isFocusable = isWritable
            isEnabled = isWritable
            visibility = if (initialConfig.hasCustomSmallestWidth) View.VISIBLE else View.GONE
            runCatching {
                val outValue = TypedValue()
                if (theme.resolveAttribute(
                        android.R.attr.selectableItemBackgroundBorderless,
                        outValue,
                        true
                    )
                ) {
                    setBackgroundResource(outValue.resourceId)
                }
            }
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
        }
        scaleRow.addView(scaleTitleView)
        scaleRow.addView(scaleEditText)
        scaleRow.addView(resetScaleButton)
        activeBodyContainer.addView(
            scaleRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val scaleHintView = TextView(this).apply {
            text = getString(R.string.pref_smallest_width_desc)
            setTextColor(secondaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(2), 0, dp(4))
        }
        activeBodyContainer.addView(
            scaleHintView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        resetScaleButton.setOnClickListener {
            if (!isWritable) return@setOnClickListener
            scaleEditText.setText("")
        }

        scaleEditText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val raw = s?.toString()?.trim().orEmpty()
                if (raw.isEmpty()) {
                    resetScaleButton.visibility = View.GONE
                    scaleHintView.text = getString(R.string.pref_smallest_width_desc)
                    scaleHintView.setTextColor(secondaryTextColor)
                    if (isWritable) {
                        currentPrefs?.edit()
                            ?.remove(PrefsContract.smallestWidthDpKey(pkg))
                            ?.apply()
                        applyFilterAndSort()
                        updateResetButtonState()
                    }
                    return
                }
                resetScaleButton.visibility = View.VISIBLE
                val value = raw.toIntOrNull()
                if (value != null &&
                    value in PrefsContract.MIN_SMALLEST_WIDTH_DP..PrefsContract.MAX_SMALLEST_WIDTH_DP
                ) {
                    scaleHintView.text = getString(R.string.pref_smallest_width_desc)
                    scaleHintView.setTextColor(secondaryTextColor)
                    if (isWritable) {
                        currentPrefs?.edit()
                            ?.putInt(PrefsContract.smallestWidthDpKey(pkg), value)
                            ?.apply()
                        applyFilterAndSort()
                        updateResetButtonState()
                    }
                } else {
                    scaleHintView.text = getString(R.string.pref_smallest_width_range_error)
                    scaleHintView.setTextColor(disabledColor)
                }
            }
        })

        syncConfigUi(initialConfig)

        enabledSwitch.setOnCheckedChangeListener { _, isChecked ->
            currentPrefs?.edit()
                ?.putBoolean(PrefsContract.enabledKey(pkg), isChecked)
                ?.apply()
            syncConfigUi(PrefsContract.readAppConfig(currentPrefs, pkg))
            applyFilterAndSort()
            updateResetButtonState()
        }

        fun selectMode(selectedRadio: RadioButton) {
            updateRadioChecks(selectedRadio)
            if (!isWritable || currentPrefs == null) return
            val currentCfg = PrefsContract.readAppConfig(currentPrefs, pkg)
            val editor = currentPrefs.edit()
                .putBoolean(PrefsContract.enabledKey(pkg), enabledSwitch.isChecked)
            when {
                selectedRadio === perOrientationRadio -> {
                    editor.putBoolean(PrefsContract.perOrientationModesKey(pkg), true)
                    isSyncingSpinners = true
                    for (rot in 0..3) {
                        val key = PrefsContract.orientationModeKey(pkg, rot)
                        if (!currentPrefs.contains(key)) {
                            editor.putInt(key, currentCfg.mode)
                            rotSpinners[rot].setSelection(
                                currentCfg.mode.coerceIn(0, spinnerLabels.lastIndex)
                            )
                        }
                    }
                    isSyncingSpinners = false
                }
                selectedRadio === systemDefaultRadio -> {
                    editor
                        .putBoolean(PrefsContract.perOrientationModesKey(pkg), false)
                        .putInt(PrefsContract.modeKey(pkg), PrefsContract.MODE_PAUSED)
                }
                selectedRadio === blackBarRadio -> {
                    editor
                        .putBoolean(PrefsContract.perOrientationModesKey(pkg), false)
                        .putInt(PrefsContract.modeKey(pkg), PrefsContract.MODE_BLACK_BAR)
                }
                else -> {
                    editor
                        .putBoolean(PrefsContract.perOrientationModesKey(pkg), false)
                        .putInt(PrefsContract.modeKey(pkg), PrefsContract.MODE_REMOVE_BAR)
                }
            }
            editor
                .remove(PrefsContract.legacyBlackBarModeKey(pkg))
                .remove(PrefsContract.legacyKeepCutoutKey(pkg))
                .apply()
            syncConfigUi(PrefsContract.readAppConfig(currentPrefs, pkg))
            applyFilterAndSort()
            updateResetButtonState()
        }

        removeBarRadio.setOnClickListener { selectMode(removeBarRadio) }
        blackBarRadio.setOnClickListener { selectMode(blackBarRadio) }
        systemDefaultRadio.setOnClickListener { selectMode(systemDefaultRadio) }
        perOrientationRadio.setOnClickListener { selectMode(perOrientationRadio) }

        // Force Stop reminder above buttons
        container.addView(createSpacedDividerView(topDp = 2, bottomDp = 8))
        val forceStopNotice = TextView(this).apply {
            text = getString(R.string.force_stop_notice)
            setTextColor(secondaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(2), 0, dp(2))
        }
        container.addView(forceStopNotice)

        val dialog = AlertDialog.Builder(this)
            .setCustomTitle(headerLayout)
            .setView(scroll)
            .setPositiveButton(R.string.action_done) { _, _ ->
                if (isWritable) {
                    val updatedConfig = PrefsContract.readAppConfig(currentPrefs, pkg)
                    if (updatedConfig != initialConfig) {
                        showForceStopConfirmDialog(entry)
                    }
                }
            }
            .setNeutralButton(R.string.action_reset_defaults) { _, _ ->
                if (currentPrefs != null) {
                    PrefsContract.clearAppSettings(currentPrefs.edit(), pkg).apply()
                    applyFilterAndSort()
                    val updatedConfig = PrefsContract.readAppConfig(currentPrefs, pkg)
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
        dialog.window?.clearFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        )
        @Suppress("DEPRECATION")
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        val availWidth = runCatching {
            windowManager.currentWindowMetrics.bounds.width()
        }.getOrElse { resources.displayMetrics.widthPixels }
        val targetWidth = minOf(dp(320), (availWidth * 0.82f).toInt())
        dialog.window?.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun showModeInfoDialog(titleRes: Int, descRes: Int) {
        val messageView = TextView(this).apply {
            text = getString(descRes)
            setTextColor(primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(18), dp(12), dp(18), dp(8))
        }
        val infoDialog = AlertDialog.Builder(this)
            .setTitle(titleRes)
            .setView(messageView)
            .setPositiveButton(android.R.string.ok, null)
            .show()

        val availWidth = runCatching {
            windowManager.currentWindowMetrics.bounds.width()
        }.getOrElse { resources.displayMetrics.widthPixels }
        val targetWidth = minOf(dp(320), (availWidth * 0.82f).toInt())
        infoDialog.window?.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun createCompactSpinnerAdapter(items: Array<String>): ArrayAdapter<String> {
        return object : ArrayAdapter<String>(
            this,
            android.R.layout.simple_spinner_item,
            items
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = (convertView as? TextView) ?: TextView(this@SettingsActivity)
                tv.text = getItem(position)
                tv.setTextColor(primaryTextColor)
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                tv.setSingleLine(true)
                tv.ellipsize = TextUtils.TruncateAt.END
                tv.setPadding(dp(8), dp(6), dp(4), dp(6))
                return tv
            }

            override fun getDropDownView(
                position: Int,
                convertView: View?,
                parent: ViewGroup
            ): View {
                val tv = (convertView as? TextView) ?: TextView(this@SettingsActivity)
                tv.text = getItem(position)
                tv.setTextColor(primaryTextColor)
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                tv.setPadding(dp(14), dp(10), dp(14), dp(10))
                return tv
            }
        }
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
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
            setPadding(0, 0, 0, dp(10))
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
        if (!config.enabled) {
            return getString(R.string.status_paused) to disabledColor
        }
        val base = when {
            config.perOrientationModes -> getString(R.string.status_per_orientation)
            config.mode == PrefsContract.MODE_PAUSED -> getString(R.string.mode_system_default)
            config.mode == PrefsContract.MODE_BLACK_BAR -> {
                if (config.blackBarRoundedCorners != PrefsContract.DEFAULT_BLACK_BAR_ROUNDED_CORNERS) {
                    val cornerRes = if (config.blackBarRoundedCorners) {
                        R.string.status_rounded_corners
                    } else {
                        R.string.status_square_corners
                    }
                    "${getString(R.string.status_black_bar)} • ${getString(cornerRes)}"
                } else {
                    getString(R.string.status_black_bar)
                }
            }
            else -> getString(R.string.status_remove_bar)
        }
        var text = if (config.autoRotate) "$base • 360°" else base
        if (config.enabled && config.hasCustomSmallestWidth) {
            text = "$text • ${config.smallestWidthDp}dp"
        }
        return text to accentColor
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
