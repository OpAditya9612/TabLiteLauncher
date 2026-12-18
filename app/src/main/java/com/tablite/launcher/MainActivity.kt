package com.tablite.launcher

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.*
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.util.TypedValue
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class MainActivity : Activity() {

    private lateinit var store: LauncherStore
    private lateinit var springs: SpringEngine
    private lateinit var iconRenderer: IconRenderer

    private lateinit var rootFrame: FrameLayout
    private lateinit var statusTelemetry: TextView
    private lateinit var homePager: SpringPager
    private lateinit var pageDotsContainer: LinearLayout
    private lateinit var dockPinnedRow: LinearLayout
    private lateinit var dockRecentsRow: LinearLayout
    private lateinit var dockDivider: View

    private var widgetsRowCache: LinearLayout? = null
    private var batteryRingView: RingGaugeView? = null
    private var ramRingView: RingGaugeView? = null
    private var ramDetailText: TextView? = null

    // Lazy overlays (0 bytes allocated until opened)
    private var spotlightOverlay: FrameLayout? = null; private var spotlightCard: LinearLayout? = null
    private var spotlightInput: EditText? = null; private var spotlightGrid: GridView? = null
    private var spotlightAdapter: OverlayGridAdapter? = null; private var spotlightWebBtn: TextView? = null
    private var spotlightCalcBtn: TextView? = null; private var lastSpotlightCalc: String? = null

    private var ccOverlay: FrameLayout? = null; private var ccCard: LinearLayout? = null
    private var brightnessSlider: VerticalGlassSlider? = null; private var volumeSlider: VerticalGlassSlider? = null
    private var ccGlassReadout: TextView? = null; private var ccRamBtn: TextView? = null; private var ccBrightHint: TextView? = null

    private var drawerOverlay: FrameLayout? = null; private var drawerCard: LinearLayout? = null
    private var drawerInput: EditText? = null; private var drawerGrid: GridView? = null
    private var drawerAdapter: OverlayGridAdapter? = null; private var drawerIndexRail: LinearLayout? = null
    private var drawerWebBtn: TextView? = null; private var drawerCalcBtn: TextView? = null
    private var drawerSortBtn: TextView? = null; private var lastDrawerCalc: String? = null

    private var folderOverlay: FrameLayout? = null; private var folderCard: LinearLayout? = null
    private var folderTitleText: TextView? = null; private var folderGrid: GridView? = null
    private var folderAdapter: OverlayGridAdapter? = null; private var activeFolderId: String? = null

    private var customizeOverlay: FrameLayout? = null; private var customizeSheet: LinearLayout? = null
    private var modalOverlay: FrameLayout? = null; private var modalCard: LinearLayout? = null; private var modalBody: LinearLayout? = null
    private var focusDimOverlay: FrameLayout? = null; private var focusDimBattery: TextView? = null

    private val allApps = mutableListOf<AppEntry>()
    private val appByPkg = HashMap<String, AppEntry>()
    private val pages = mutableListOf<List<HomeItem>>()
    private val spotlightResults = mutableListOf<AppEntry>()
    private val drawerResults = mutableListOf<AppEntry>()
    private val folderResults = mutableListOf<AppEntry>()
    private val glassDrawables = mutableListOf<WeakReference<LiquidGlassDrawable>>()
    private val placeholderCache = HashMap<Int, ColorDrawable>()
    private val closingOverlays = HashSet<View>()

    private var batteryPct = 100; private var freeRamPct = 50; private var availRamMb = 0L; private var totalRamMb = 2048L
    private var downX = 0f; private var downY = 0f; private var swipeHandled = false
    private var lastTapMs = 0L; private var lastRailLetter = ' '; private var dockSignature = ""
    private var lastBrightWriteMs = 0L; private var lastVolStep = -1

    private val mainHandler = Handler(Looper.getMainLooper())
    private val iconExecutor = ThreadPoolExecutor(1, 1, 8L, TimeUnit.SECONDS, LinkedBlockingQueue()).apply { allowCoreThreadTimeOut(true) }
    private val iconCache = object : LruCache<String, Bitmap>(1536) { override fun sizeOf(k: String, v: Bitmap) = v.allocationByteCount / 1024 }

    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            intent?.data?.schemeSpecificPart?.takeIf { it.isNotEmpty() }?.let { evictPackageIcons(it) }
            loadAppsAsync()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        store = LauncherStore(getSharedPreferences("tablite_ios27_prefs", MODE_PRIVATE)).apply { load() }
        setTheme(if (store.wallpaperMode == 3) android.R.style.Theme_DeviceDefault_Wallpaper_NoTitleBar else android.R.style.Theme_Material_NoActionBar)
        super.onCreate(savedInstanceState)

        val d = resources.displayMetrics.density
        springs = SpringEngine(d)
        iconRenderer = IconRenderer(d)

        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN

        if (store.wallpaperMode == 3) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER); window.setFormat(PixelFormat.TRANSLUCENT)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER); window.setFormat(PixelFormat.OPAQUE)
        }

        setContentView(buildRootHierarchy())
        applyWallpaperBackdrop()
        refreshTelemetry()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED); addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerReceiver(pkgReceiver, filter, Context.RECEIVER_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(pkgReceiver, filter)

        loadAppsAsync()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        hideKeyboard()
        if (focusDimOverlay?.visibility == View.VISIBLE) closeFocusDim()
        modalOverlay?.takeIf { it.visibility == View.VISIBLE }?.let { closeOverlay(it, modalCard!!, false) }
        customizeOverlay?.takeIf { it.visibility == View.VISIBLE }?.let { closeOverlay(it, customizeSheet!!, true) }
        folderOverlay?.takeIf { it.visibility == View.VISIBLE }?.let { closeOverlay(it, folderCard!!, false) }
        ccOverlay?.takeIf { it.visibility == View.VISIBLE }?.let { closeOverlay(it, ccCard!!, false) }
        spotlightOverlay?.takeIf { it.visibility == View.VISIBLE }?.let { closeOverlay(it, spotlightCard!!, false) }
        drawerOverlay?.takeIf { it.visibility == View.VISIBLE }?.let { closeOverlay(it, drawerCard!!, true) }
        if (homePager.currentPage > 0) homePager.setPage(0, smooth = true)
    }

    override fun onResume() { super.onResume(); refreshTelemetry(); renderDock() }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            iconCache.evictAll(); iconRenderer.clearScratch(); clearClosedLists()
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            iconCache.trimToSize(512); iconRenderer.clearScratch(); clearClosedLists()
        }
    }

    private fun clearClosedLists() {
        if (spotlightOverlay?.visibility != View.VISIBLE && spotlightResults.isNotEmpty()) { spotlightResults.clear(); spotlightAdapter?.notifyDataSetChanged() }
        if (drawerOverlay?.visibility != View.VISIBLE && drawerResults.isNotEmpty()) { drawerResults.clear(); drawerAdapter?.notifyDataSetChanged() }
        if (folderOverlay?.visibility != View.VISIBLE && folderResults.isNotEmpty()) { folderResults.clear(); folderAdapter?.notifyDataSetChanged() }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebuildPages(); renderDock(force = true)
        drawerGrid?.numColumns = calculateGridCols()
        spotlightGrid?.numColumns = calculateGridCols().coerceAtMost(5)
        if (store.wallpaperMode < 3) applyWallpaperBackdrop()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (swipeHandled) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) swipeHandled = false
            return true
        }
        if (!hasOpenOverlay()) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX; val dy = ev.rawY - downY
                    if (abs(dy) > dp(52) && abs(dy) > abs(dx) * 1.65f) {
                        swipeHandled = true
                        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                        super.dispatchTouchEvent(cancel); cancel.recycle()
                        if (dy > 0f) {
                            if (downX > rootFrame.width * 0.65f && downY < rootFrame.height * 0.35f) openControlCenter() else openSpotlight()
                        } else openAppDrawer()
                        return true
                    }
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            focusDimOverlay?.visibility == View.VISIBLE -> closeFocusDim()
            modalOverlay?.visibility == View.VISIBLE -> { hideKeyboard(); closeOverlay(modalOverlay!!, modalCard!!, false) }
            customizeOverlay?.visibility == View.VISIBLE -> closeOverlay(customizeOverlay!!, customizeSheet!!, true)
            folderOverlay?.visibility == View.VISIBLE -> closeOverlay(folderOverlay!!, folderCard!!, false)
            ccOverlay?.visibility == View.VISIBLE -> { hideKeyboard(); closeOverlay(ccOverlay!!, ccCard!!, false) }
            spotlightOverlay?.visibility == View.VISIBLE -> { hideKeyboard(); closeOverlay(spotlightOverlay!!, spotlightCard!!, false) }
            drawerOverlay?.visibility == View.VISIBLE -> { hideKeyboard(); closeOverlay(drawerOverlay!!, drawerCard!!, true) }
            homePager.currentPage > 0 -> homePager.setPage(0, smooth = true)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { unregisterReceiver(pkgReceiver) }
        mainHandler.removeCallbacksAndMessages(null)
        springs.cancelAll(); glassDrawables.clear(); placeholderCache.clear(); iconCache.evictAll()
        iconRenderer.clearScratch(); iconExecutor.shutdownNow()
    }

    private fun hasOpenOverlay() = focusDimOverlay?.visibility == View.VISIBLE || spotlightOverlay?.visibility == View.VISIBLE ||
        ccOverlay?.visibility == View.VISIBLE || drawerOverlay?.visibility == View.VISIBLE ||
        folderOverlay?.visibility == View.VISIBLE || customizeOverlay?.visibility == View.VISIBLE || modalOverlay?.visibility == View.VISIBLE

    // -------------------------------------------------------------------------
    // Root Home Screen & StandBy Desk Clock
    // -------------------------------------------------------------------------
    private fun buildRootHierarchy(): View {
        rootFrame = FrameLayout(this)
        val main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setPadding(0, dp(6), 0, dp(10))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        val topBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), dp(4), dp(20), dp(4)) }
        topBar.addView(TextClock(this).apply {
            format12Hour = "EEE, d MMM"; format24Hour = "EEE, d MMM"; setTextColor(Color.parseColor("#F1F5F9"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val now = SystemClock.uptimeMillis()
                if (now - lastTapMs < 320L) { lastTapMs = 0L; triggerDoubleTapAction() }
                else { lastTapMs = now; if (homePager.currentPage > 0) homePager.setPage(0, smooth = true) }
            }
            setOnLongClickListener { openCustomizeSheet(); true }
        })
        statusTelemetry = TextView(this).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            text = "100%  |  CC"; background = createGlass(16); setPadding(dp(12), dp(5), dp(12), dp(5))
            springs.attachPress(this)
            setOnClickListener { openControlCenter() }; setOnLongClickListener { openCustomizeSheet(); true }
        }
        topBar.addView(statusTelemetry)
        main.addView(topBar)

        homePager = SpringPager(this, springs).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            onPageChanged = { updatePageDots() }
        }
        main.addView(homePager)

        val searchPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; background = createGlass(16); setPadding(dp(14), dp(5), dp(14), dp(5))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(4); bottomMargin = dp(8)
            }
            springs.attachPress(this); setOnClickListener { openSpotlight() }; setOnLongClickListener { openCustomizeSheet(); true }
        }
        pageDotsContainer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        searchPill.addView(pageDotsContainer)
        searchPill.addView(TextView(this).apply {
            text = "Search"; setTextColor(Color.parseColor("#F1F5F9")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) }
        })
        main.addView(searchPill)

        val dockCapsule = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = createGlass(30); setPadding(dp(14), dp(9), dp(14), dp(9))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL }
        }
        dockPinnedRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        dockDivider = View(this).apply {
            setBackgroundColor(Color.argb(90, 255, 255, 255))
            layoutParams = LinearLayout.LayoutParams(dp(1), dp(36)).apply { leftMargin = dp(8); rightMargin = dp(8) }
        }
        dockRecentsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        dockCapsule.addView(dockPinnedRow); dockCapsule.addView(dockDivider); dockCapsule.addView(dockRecentsRow)
        main.addView(dockCapsule)

        rootFrame.addView(main)
        return rootFrame
    }

    private fun triggerDoubleTapAction() = when (store.doubleTapAction) {
        1 -> openSpotlight(); 2 -> openAppDrawer(); 3 -> openControlCenter(); else -> openFocusDim()
    }

    private fun openFocusDim() {
        if (focusDimOverlay == null) {
            val dim = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE; alpha = 0f; isClickable = true; setOnClickListener { closeFocusDim() } }
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER) }
            box.addView(TextClock(this).apply { format12Hour = "h:mm"; format24Hour = "HH:mm"; setTextColor(Color.argb(185, 255, 255, 255)); setTextSize(TypedValue.COMPLEX_UNIT_SP, 62f); typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL) })
            box.addView(TextClock(this).apply { format12Hour = "EEEE, d MMMM"; format24Hour = "EEEE, d MMMM"; setTextColor(Color.argb(120, 210, 225, 245)); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f) })
            focusDimBattery = TextView(this).apply { setTextColor(Color.argb(120, 148, 240, 185)); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(0, dp(8), 0, 0) }
            box.addView(focusDimBattery); dim.addView(box); rootFrame.addView(dim); focusDimOverlay = dim
        }
        refreshTelemetry()
        focusDimBattery?.text = "Battery $batteryPct%  (tap anywhere to wake)"
        window.attributes = window.attributes.apply { screenBrightness = 0.01f }
        val dim = focusDimOverlay!!
        dim.visibility = View.VISIBLE; dim.alpha = 0f
        springs.springTo(dim, alpha = 1f, stiffness = 260f, damping = 28f)
    }

    private fun closeFocusDim() {
        val dim = focusDimOverlay ?: return
        window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        springs.springTo(dim, alpha = 0f, stiffness = 360f, damping = 32f) { dim.visibility = View.GONE }
    }

    // -------------------------------------------------------------------------
    // Lazy Overlays (Using Built-in Framework GridView = 0 Extra Dependencies)
    // -------------------------------------------------------------------------
    private fun ensureSpotlight() {
        if (spotlightOverlay != null) return
        val overlay = makeBackdrop(145) { hideKeyboard(); closeOverlay(spotlightOverlay!!, spotlightCard!!, false) }
        val card = makeGlassCard(28, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply { topMargin = dp(20) })

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = createGlass(20); setPadding(dp(16), dp(4), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
        }
        val input = EditText(this).apply {
            hint = "Search apps, math (e.g. 200*15%), or web..."; setHintTextColor(Color.parseColor("#B8C7E0")); setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); background = null; setSingleLine(true); imeOptions = EditorInfo.IME_ACTION_GO
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f)
            addTextChangedListener(simpleWatcher { filterSpotlight(it) })
            setOnEditorActionListener { _, id, ev ->
                if (id == EditorInfo.IME_ACTION_GO || (ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)) {
                    val calc = lastSpotlightCalc; val top = spotlightResults.firstOrNull(); val q = text?.toString()?.trim().orEmpty()
                    hideKeyboard(); closeOverlay(overlay, card, false)
                    when { calc != null -> copyToClipboard("Calc", calc, "Copied = $calc"); top != null -> launchApp(top, card); q.isNotEmpty() -> searchWeb(q) }
                    true
                } else false
            }
        }
        bar.addView(input); bar.addView(pillBtn("Done") { hideKeyboard(); closeOverlay(overlay, card, false) })

        val calcBtn = actionBanner { lastSpotlightCalc?.let { copyToClipboard("Calc", it, "Copied = $it"); hideKeyboard(); closeOverlay(overlay, card, false) } }
        val webBtn = actionBanner { input.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { q -> hideKeyboard(); closeOverlay(overlay, card, false); searchWeb(q) } }

        val adapter = OverlayGridAdapter(spotlightResults) { app, v -> hideKeyboard(); closeOverlay(overlay, card, false); launchApp(app, v) }
        val grid = makeOverlayGrid(calculateGridCols().coerceAtMost(5), adapter, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(244)))

        card.addView(bar); card.addView(calcBtn); card.addView(webBtn); card.addView(grid)
        overlay.addView(card); rootFrame.addView(overlay)
        spotlightOverlay = overlay; spotlightCard = card; spotlightInput = input; spotlightGrid = grid
        spotlightAdapter = adapter; spotlightWebBtn = webBtn; spotlightCalcBtn = calcBtn
    }

    private fun ensureControlCenter() {
        if (ccOverlay != null) return
        val overlay = makeBackdrop(135) { hideKeyboard(); closeOverlay(ccOverlay!!, ccCard!!, false) }
        val card = makeGlassCard(30, FrameLayout.LayoutParams(dp(348), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { topMargin = dp(16) })
        card.addView(titleText("Control Center", 16f, 12))

        val mainRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(164)).apply { bottomMargin = dp(12) } }
        val leftGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.35f).apply { rightMargin = dp(12) } }
        val r1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(10) } }
        val r2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }

        r1.addView(controlTile("Wi-Fi", "#3B82F6", 10) {
            closeOverlay(overlay, card, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) safeStart(Intent(Settings.Panel.ACTION_WIFI)) { safeStart(Intent(Settings.ACTION_WIFI_SETTINGS)) }
            else safeStart(Intent(Settings.ACTION_WIFI_SETTINGS))
        })
        r1.addView(controlTile("Bluetooth", "#6366F1", 0) { closeOverlay(overlay, card, false); safeStart(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) })
        r2.addView(controlTile("Customize", "#14B8A6", 10) { closeOverlay(overlay, card, false); openCustomizeSheet() })
        r2.addView(controlTile("Settings", "#64748B", 0) { closeOverlay(overlay, card, false); safeStart(Intent(Settings.ACTION_SETTINGS)) })
        leftGrid.addView(r1); leftGrid.addView(r2)

        val bri = VerticalGlassSlider(this, "BRI").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.5f).apply { rightMargin = dp(10) }
            onValueChanged = { f, force -> applyBrightness(f, force) }
        }
        val vol = VerticalGlassSlider(this, "VOL").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.5f)
            onValueChanged = { f, _ ->
                val am = getSystemService(AUDIO_SERVICE) as AudioManager
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val step = (f * max).toInt().coerceIn(0, max)
                if (step != lastVolStep) { lastVolStep = step; am.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0) }
            }
        }
        mainRow.addView(leftGrid); mainRow.addView(bri); mainRow.addView(vol)

        val brightHint = TextView(this).apply {
            text = "Tap to allow System Brightness control"; setTextColor(Color.parseColor("#93C5FD")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); background = createGlass(18); setPadding(dp(14), dp(9), dp(14), dp(9))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
            setOnClickListener { closeOverlay(overlay, card, false); safeStart(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))) }
        }
        val ramBtn = TextView(this).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = createGlass(18); setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
            springs.attachPress(this)
            setOnClickListener {
                iconCache.trimToSize(512); iconRenderer.clearScratch(); clearClosedLists()
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                refreshTelemetry(); text = "RAM: ${availRamMb} MB | Disk: %.1f GB (trimmed)".format(readFreeStorageGb())
            }
        }
        val glassBtn = TextView(this).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = createGlass(18); setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
            springs.attachPress(this)
            setOnClickListener {
                val next = when { store.glassTint < 30 -> 45; store.glassTint < 70 -> 85; else -> 15 }
                updateAllGlass(next); store.saveInt("glass_tint", store.glassTint)
            }
        }
        val noteInput = EditText(this).apply {
            hint = "Quick Note (auto-saves)..."; setHintTextColor(Color.parseColor("#94A3B8")); setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); background = createGlass(16); setPadding(dp(12), dp(9), dp(12), dp(9))
            maxLines = 3; setText(store.quickNote)
            addTextChangedListener(simpleWatcher { store.saveNote(it) })
        }

        card.addView(mainRow); card.addView(brightHint); card.addView(ramBtn); card.addView(glassBtn); card.addView(noteInput)
        overlay.addView(card); rootFrame.addView(overlay)
        ccOverlay = overlay; ccCard = card; brightnessSlider = bri; volumeSlider = vol; ccGlassReadout = glassBtn; ccRamBtn = ramBtn; ccBrightHint = brightHint
    }

    private fun ensureAppDrawer() {
        if (drawerOverlay != null) return
        val overlay = makeBackdrop(155) { hideKeyboard(); closeOverlay(drawerOverlay!!, drawerCard!!, true) }
        val card = makeGlassCard(30, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
        }
        header.addView(TextView(this).apply { text = "App Drawer"; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        val sortBtn = pillBtn(sortLabel(store.drawerSortMode), 6) {
            store.drawerSortMode = (store.drawerSortMode + 1) % 3; store.saveInt("drawer_sort_mode", store.drawerSortMode)
            drawerSortBtn?.text = sortLabel(store.drawerSortMode); filterDrawer(drawerInput?.text?.toString().orEmpty())
        }
        header.addView(sortBtn); header.addView(pillBtn("Vault", 6) { openHiddenVaultWithPinCheck() })
        header.addView(pillBtn("Done") { hideKeyboard(); closeOverlay(overlay, card, true) })

        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = createGlass(18); setPadding(dp(14), dp(2), dp(8), dp(2))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
        }
        val clearBtn = TextView(this).apply { text = "X"; setTextColor(Color.parseColor("#CBD5E1")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(dp(10), dp(6), dp(10), dp(6)); visibility = View.GONE }
        val input = EditText(this).apply {
            hint = "Search apps, math, or web..."; setHintTextColor(Color.parseColor("#B8C7E0")); setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); background = null; setSingleLine(true); imeOptions = EditorInfo.IME_ACTION_GO
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
            addTextChangedListener(simpleWatcher { q -> clearBtn.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE; filterDrawer(q) })
            setOnEditorActionListener { _, id, ev ->
                if (id == EditorInfo.IME_ACTION_GO || (ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)) {
                    val calc = lastDrawerCalc; val top = drawerResults.firstOrNull(); val q = text?.toString()?.trim().orEmpty()
                    hideKeyboard(); closeOverlay(overlay, card, true)
                    when { calc != null -> copyToClipboard("Calc", calc, "Copied = $calc"); top != null -> launchApp(top, card); q.isNotEmpty() -> searchWeb(q) }
                    true
                } else false
            }
        }
        clearBtn.setOnClickListener { input.setText(""); hideKeyboard() }
        searchRow.addView(input); searchRow.addView(clearBtn)

        val calcBtn = actionBanner { lastDrawerCalc?.let { copyToClipboard("Calc", it, "Copied = $it") } }
        val webBtn = actionBanner { input.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { q -> hideKeyboard(); closeOverlay(overlay, card, true); searchWeb(q) } }

        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }
        val adapter = OverlayGridAdapter(drawerResults) { app, v -> hideKeyboard(); closeOverlay(overlay, card, true); launchApp(app, v) }
        val grid = makeOverlayGrid(calculateGridCols(), adapter, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        val rail = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(dp(22), ViewGroup.LayoutParams.MATCH_PARENT).apply { leftMargin = dp(4) } }
        body.addView(grid); body.addView(rail)
        card.addView(header); card.addView(searchRow); card.addView(calcBtn); card.addView(webBtn); card.addView(body)
        overlay.addView(card); rootFrame.addView(overlay)
        drawerOverlay = overlay; drawerCard = card; drawerInput = input; drawerGrid = grid
        drawerAdapter = adapter; drawerIndexRail = rail; drawerWebBtn = webBtn; drawerCalcBtn = calcBtn; drawerSortBtn = sortBtn
    }

    private fun ensureFolderOverlay() {
        if (folderOverlay != null) return
        val overlay = makeBackdrop(145) { closeOverlay(folderOverlay!!, folderCard!!, false) }
        val card = makeGlassCard(32, FrameLayout.LayoutParams(dp(360), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
        }
        val title = TextView(this).apply { text = "Folder"; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        header.addView(title)
        header.addView(pillBtn("Rename", 6) { store.folders.find { it.id == activeFolderId }?.let { showRenameFolderModal(it) } })
        header.addView(pillBtn("Ungroup", 6) { store.folders.removeAll { it.id == activeFolderId }; store.saveFolders(); rebuildPages(); closeOverlay(overlay, card, false) })
        header.addView(pillBtn("Done") { closeOverlay(overlay, card, false) })

        val adapter = OverlayGridAdapter(folderResults) { app, v -> closeOverlay(overlay, card, false); launchApp(app, v) }
        val grid = makeOverlayGrid(4, adapter, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(230)))
        card.addView(header); card.addView(grid); overlay.addView(card); rootFrame.addView(overlay)
        folderOverlay = overlay; folderCard = card; folderTitleText = title; folderGrid = grid; folderAdapter = adapter
    }

    private fun ensureCustomize() {
        if (customizeOverlay != null) return
        val overlay = makeBackdrop(120) { closeOverlay(customizeOverlay!!, customizeSheet!!, true) }
        val sheet = makeGlassCard(30, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        val scroll = ScrollView(this).apply { overScrollMode = View.OVER_SCROLL_NEVER }
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) } }
        top.addView(TextView(this).apply { text = "Customize TabLite v8"; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        top.addView(pillBtn("Done") { closeOverlay(overlay, sheet, true) })
        panel.addView(top)

        val glassLbl = TextView(this).apply { text = "Liquid Glass Tint: ${store.glassTint}% (${glassLabel(store.glassTint)})"; setTextColor(Color.parseColor("#E2E8F0")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }
        panel.addView(glassLbl)
        panel.addView(SeekBar(this).apply {
            max = 100; progress = store.glassTint
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(12) }
            setOnSeekBarChangeListener(seekListener({ p -> glassLbl.text = "Liquid Glass Tint: $p% (${glassLabel(p)})"; updateAllGlass(p) }, { store.saveInt("glass_tint", store.glassTint) }))
        })

        panel.addView(sectionLabel("App Icon Style"))
        val hueBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = if (store.iconStyle == 3) View.VISIBLE else View.GONE; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) } }
        panel.addView(chipRow(arrayOf("Default", "Dark", "Clear", "Tinted"), store.iconStyle) { i ->
            store.iconStyle = i; store.saveInt("icon_style", i); hueBox.visibility = if (i == 3) View.VISIBLE else View.GONE; reloadAllIcons()
        })
        hueBox.addView(sectionLabel("Tinted Icon Hue"))
        hueBox.addView(SeekBar(this).apply { max = 359; progress = store.tintHue; setOnSeekBarChangeListener(seekListener({ store.tintHue = it }, { store.saveInt("tint_hue", store.tintHue); reloadAllIcons() })) })
        panel.addView(hueBox)

        panel.addView(sectionLabel("Wallpaper"))
        panel.addView(chipRow(arrayOf("Ocean", "Iris", "Obsidian", "System"), store.wallpaperMode) { i ->
            val switchType = (store.wallpaperMode == 3) != (i == 3)
            store.wallpaperMode = i; store.saveInt("wallpaper_mode", i)
            if (switchType) recreate() else applyWallpaperBackdrop()
        })

        panel.addView(sectionLabel("Grid Density"))
        panel.addView(chipRow(arrayOf("Compact", "Balanced", "Spacious"), store.gridDensity) { i ->
            store.gridDensity = i; store.saveInt("grid_density", i); rebuildPages(); drawerGrid?.numColumns = calculateGridCols()
        })

        panel.addView(sectionLabel("Double-Tap Top Date Action"))
        panel.addView(chipRow(arrayOf("StandBy", "Search", "Drawer", "CC"), store.doubleTapAction) { i ->
            store.doubleTapAction = i; store.saveInt("double_tap_action", i)
        })

        panel.addView(optSwitch("Large Icons (Hide Labels)", store.largeNoLabels) { store.largeNoLabels = it; store.saveBool("large_no_labels", it); rebuildPages(); renderDock(force = true) })
        panel.addView(optSwitch("Show Page 1 Glass Widgets", store.showWidgets) { store.showWidgets = it; store.saveBool("show_widgets", it); rebuildPages() })
        panel.addView(optSwitch("Show Recent Apps in Dock", store.showDockRecents) { store.showDockRecents = it; store.saveBool("show_dock_recents", it); renderDock(force = true) })

        val utilRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) } }
        utilRow.addView(fullBtn("Hidden Vault", 8) { closeOverlay(overlay, sheet, true); openHiddenVaultWithPinCheck() })
        utilRow.addView(fullBtn("Backup / Restore", 0) { closeOverlay(overlay, sheet, true); showBackupRestoreModal() })
        panel.addView(utilRow)

        scroll.addView(panel); sheet.addView(scroll); overlay.addView(sheet); rootFrame.addView(overlay)
        customizeOverlay = overlay; customizeSheet = sheet
    }

    private fun ensureModal() {
        if (modalOverlay != null) return
        val overlay = makeBackdrop(135) { hideKeyboard(); closeOverlay(modalOverlay!!, modalCard!!, false) }
        val card = makeGlassCard(26, FrameLayout.LayoutParams(dp(312), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        val scroll = ScrollView(this).apply { overScrollMode = View.OVER_SCROLL_NEVER }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(body); card.addView(scroll); overlay.addView(card); rootFrame.addView(overlay)
        modalOverlay = overlay; modalCard = card; modalBody = body
    }

    // In-place modal switcher (eliminates close/open flicker when jumping between modals)
    private fun presentModal(build: (LinearLayout) -> Unit) {
        ensureModal()
        val overlay = modalOverlay!!; val card = modalCard!!; val body = modalBody!!
        body.removeAllViews(); build(body)
        if (overlay.visibility == View.VISIBLE && !closingOverlays.contains(overlay)) {
            card.scaleX = 0.96f; card.scaleY = 0.96f
            springs.springTo(card, scale = 1f, stiffness = 380f, damping = 26f)
        } else {
            openOverlay(overlay, card, false)
        }
    }

    // -------------------------------------------------------------------------
    // Modals: Context Menu, App Shortcuts, Folders, Rename, PIN Vault, Backup
    // -------------------------------------------------------------------------
    private fun queryAppShortcuts(pkg: String): List<ShortcutInfo> {
        val la = getSystemService(LAUNCHER_APPS_SERVICE) as? LauncherApps ?: return emptyList()
        if (!la.hasShortcutHostPermission()) return emptyList()
        return runCatching {
            val q = LauncherApps.ShortcutQuery().setPackage(pkg).setQueryFlags(
                LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
            )
            la.getShortcuts(q, Process.myUserHandle()).orEmpty().filter { it.isEnabled }.take(4)
        }.getOrDefault(emptyList())
    }

    private fun showAppContextMenu(app: AppEntry) {
        rootFrame.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        presentModal { card ->
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(2), dp(4), dp(10)) }
            val iv = ImageView(this).apply { layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { rightMargin = dp(10) } }
            loadIconImage(iv, app.packageName, 36); head.addView(iv)
            head.addView(TextView(this).apply { text = app.label; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            card.addView(head)

            val shortcuts = queryAppShortcuts(app.packageName)
            if (shortcuts.isNotEmpty()) {
                val la = getSystemService(LAUNCHER_APPS_SERVICE) as? LauncherApps
                for (sc in shortcuts) {
                    val label = (sc.shortLabel ?: sc.longLabel)?.toString()?.trim().orEmpty()
                    if (label.isEmpty()) continue
                    card.addView(dividerLine())
                    card.addView(TextView(this).apply {
                        text = "->  $label"; setTextColor(Color.parseColor("#93C5FD")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setPadding(dp(8), dp(10), dp(8), dp(10)); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                        setOnClickListener { closeOverlay(modalOverlay!!, modalCard!!, false); runCatching { la?.startShortcut(sc, null, null) } }
                    })
                }
            }

            val dockList = store.getDockApps(); val dockIdx = dockList.indexOf(app.packageName)
            val inFolder = store.folders.find { it.packages.contains(app.packageName) }

            if (dockIdx >= 0 && dockList.size > 1) {
                card.addView(dividerLine())
                val moveRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(6)) }
                moveRow.addView(fullBtn("<- Left", 8) { if (store.moveDockApp(app.packageName, -1)) renderDock(force = true); closeOverlay(modalOverlay!!, modalCard!!, false) })
                moveRow.addView(fullBtn("Right ->", 0) { if (store.moveDockApp(app.packageName, 1)) renderDock(force = true); closeOverlay(modalOverlay!!, modalCard!!, false) })
                card.addView(moveRow)
            }

            val items = listOf(
                Triple(if (dockIdx >= 0) "Remove from Dock" else "Pin to Dock", true) { toggleDockPin(app.packageName) },
                Triple(if (inFolder != null) "Remove from \"${inFolder.name}\"" else "Add to Folder", inFolder != null) {
                    if (inFolder != null) removeFromFolder(inFolder, app.packageName) else showAddToFolderModal(app)
                },
                Triple("Rename App", false) { showRenameAppModal(app) },
                Triple("Hide App", true) { hideApp(app.packageName) },
                Triple("App Info (Force Stop / Cache)", true) { safeStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}"))) },
                Triple("Uninstall App", true) { safeStart(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.packageName}"))) }
            )

            items.forEachIndexed { idx, (label, closesModal, act) ->
                card.addView(dividerLine())
                card.addView(TextView(this).apply {
                    text = label; setTextColor(if (idx == items.lastIndex) Color.parseColor("#FF7B7B") else Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setPadding(dp(8), dp(10), dp(8), dp(10))
                    setOnClickListener { if (closesModal) closeOverlay(modalOverlay!!, modalCard!!, false); act() }
                })
            }
        }
    }

    private fun showAddToFolderModal(app: AppEntry) {
        presentModal { card ->
            card.addView(titleText("Add ${app.label} to Folder", 15.5f, 10))
            val hidden = store.getHiddenApps()
            for (f in store.folders) {
                val count = f.packages.count { !hidden.contains(it) && appByPkg.containsKey(it) }
                card.addView(dividerLine())
                card.addView(TextView(this).apply {
                    text = "${f.name} ($count apps)"; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setPadding(dp(8), dp(11), dp(8), dp(11))
                    setOnClickListener {
                        val dock = store.getDockApps().toMutableList(); if (dock.remove(app.packageName)) store.setDockApps(dock)
                        if (!f.packages.contains(app.packageName)) f.packages.add(app.packageName)
                        store.saveFolders(); refreshAllSurfaces(); closeOverlay(modalOverlay!!, modalCard!!, false)
                    }
                })
            }
            card.addView(dividerLine())
            val newInput = glassEditText("New folder name...")
            card.addView(newInput)
            card.addView(accentBtn("Create Folder & Add") {
                val dock = store.getDockApps().toMutableList(); if (dock.remove(app.packageName)) store.setDockApps(dock)
                val name = newInput.text?.toString()?.trim().orEmpty().ifEmpty { "Folder ${store.folders.size + 1}" }
                store.folders.add(FolderEntry("f_${System.currentTimeMillis()}", name, mutableListOf(app.packageName)))
                store.saveFolders(); refreshAllSurfaces(); hideKeyboard(); closeOverlay(modalOverlay!!, modalCard!!, false)
            })
        }
    }

    private fun showRenameFolderModal(folder: FolderEntry) {
        var et: EditText? = null
        presentModal { card ->
            card.addView(titleText("Rename Folder", 16f, 10))
            val input = glassEditText("Folder name").apply { setText(folder.name); setSelection(text.length) }
            et = input; card.addView(input)
            card.addView(accentBtn("Save") {
                folder.name = input.text?.toString()?.trim().orEmpty().ifEmpty { "Folder" }
                store.saveFolders(); folderTitleText?.text = folder.name; rebuildPages(); hideKeyboard(); closeOverlay(modalOverlay!!, modalCard!!, false)
            })
        }
        et?.requestFocus(); mainHandler.postDelayed({ et?.let { showKeyboard(it) } }, 120)
    }

    private fun showRenameAppModal(app: AppEntry) {
        var et: EditText? = null
        presentModal { card ->
            card.addView(titleText("Rename App", 16f, 4))
            card.addView(TextView(this).apply { text = "Original: ${app.originalLabel}"; setTextColor(Color.parseColor("#CBD5E1")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) } })
            val input = glassEditText(app.originalLabel).apply { setText(app.label); setSelection(text.length) }
            et = input; card.addView(input)
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
            row.addView(pillBtn("Reset", 8) { hideKeyboard(); applyCustomName(app.packageName, null); closeOverlay(modalOverlay!!, modalCard!!, false) })
            row.addView(accentBtn("Save") {
                hideKeyboard(); val n = input.text?.toString()?.trim().orEmpty()
                applyCustomName(app.packageName, if (n.isEmpty() || n == app.originalLabel) null else n)
                closeOverlay(modalOverlay!!, modalCard!!, false)
            })
            card.addView(row)
        }
        et?.requestFocus(); mainHandler.postDelayed({ et?.let { showKeyboard(it) } }, 120)
    }

    private fun openHiddenVaultWithPinCheck() {
        if (!store.hasPin()) { showHiddenVaultModal(); return }
        var et: EditText? = null
        presentModal { card ->
            card.addView(titleText("Enter Vault PIN", 16f, 10))
            val input = glassEditText("PIN").apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD }
            et = input; card.addView(input)
            card.addView(accentBtn("Unlock") {
                if (store.verifyPin(input.text?.toString().orEmpty())) { hideKeyboard(); showHiddenVaultModal() }
                else { input.setText(""); modalCard?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); modalCard?.let { springs.shake(it) } }
            })
        }
        et?.requestFocus(); mainHandler.postDelayed({ et?.let { showKeyboard(it) } }, 120)
    }

    private fun showHiddenVaultModal() {
        presentModal { card ->
            val hiddenSet = store.getHiddenApps()
            val hiddenList = allApps.filter { hiddenSet.contains(it.packageName) }

            val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(2), dp(2), dp(2), dp(10)) }
            top.addView(TextView(this).apply { text = "Vault (${hiddenList.size})"; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
            top.addView(pillBtn(if (!store.hasPin()) "Set PIN" else "Clear PIN", 6) {
                if (store.hasPin()) { store.clearPin(); Toast.makeText(this, "PIN removed", Toast.LENGTH_SHORT).show(); showHiddenVaultModal() }
                else showSetPinModal()
            })
            if (hiddenList.isNotEmpty()) top.addView(pillBtn("Unhide All") { store.setHiddenApps(emptySet()); refreshAllSurfaces(); closeOverlay(modalOverlay!!, modalCard!!, false) })
            card.addView(top)

            if (hiddenList.isEmpty()) {
                card.addView(TextView(this).apply { text = "Long-press any app and tap Hide App."; setTextColor(Color.parseColor("#CBD5E1")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) })
            } else {
                for (app in hiddenList) {
                    card.addView(dividerLine())
                    card.addView(TextView(this).apply {
                        text = "${app.label}  (tap to unhide)"; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setPadding(dp(6), dp(11), dp(6), dp(11))
                        setOnClickListener {
                            store.setHiddenApps(store.getHiddenApps().toMutableSet().apply { remove(app.packageName) })
                            refreshAllSurfaces(); showHiddenVaultModal()
                        }
                    })
                }
            }
        }
    }

    private fun showSetPinModal() {
        var et: EditText? = null
        presentModal { card ->
            card.addView(titleText("Set Vault PIN (4+ digits)", 16f, 10))
            val input = glassEditText("Enter PIN").apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD }
            et = input; card.addView(input)
            card.addView(accentBtn("Save PIN") {
                val p = input.text?.toString()?.trim().orEmpty()
                if (p.length < 4) { modalCard?.let { springs.shake(it) }; Toast.makeText(this, "Enter at least 4 digits", Toast.LENGTH_SHORT).show(); return@accentBtn }
                store.setPin(p); hideKeyboard(); closeOverlay(modalOverlay!!, modalCard!!, false); Toast.makeText(this, "PIN saved", Toast.LENGTH_SHORT).show()
            })
        }
        et?.requestFocus(); mainHandler.postDelayed({ et?.let { showKeyboard(it) } }, 120)
    }

    private fun showBackupRestoreModal() {
        presentModal { card ->
            card.addView(titleText("Backup & Restore Layout", 16f, 10))
            card.addView(accentBtn("Copy Backup JSON") { copyToClipboard("TabLite Backup", store.exportJson(), "Copied to clipboard") }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
            })
            val input = glassEditText("Paste backup JSON here...").apply { maxLines = 4 }
            card.addView(input)
            card.addView(fullBtn("Restore From JSON", 0) {
                hideKeyboard()
                if (store.importJson(input.text?.toString()?.trim().orEmpty())) {
                    closeOverlay(modalOverlay!!, modalCard!!, false); Toast.makeText(this, "Layout restored", Toast.LENGTH_SHORT).show(); recreate()
                } else { modalCard?.let { springs.shake(it) }; Toast.makeText(this, "Invalid JSON", Toast.LENGTH_SHORT).show() }
            })
        }
    }

    // -------------------------------------------------------------------------
    // Core Data, Home Pages, Dock, Telemetry & Launch
    // -------------------------------------------------------------------------
    private fun loadAppsAsync() {
        iconExecutor.execute {
            val pm = packageManager
            val resolved = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            val loaded = resolved.map {
                val pkg = it.activityInfo.packageName; val orig = it.loadLabel(pm).toString().trim()
                AppEntry(orig, store.customNames[pkg] ?: orig, pkg, it.activityInfo.name)
            }.filter { it.packageName != packageName }.distinctBy { it.packageName }.sortedBy { it.label.lowercase(Locale.ROOT) }

            mainHandler.post {
                allApps.clear(); allApps.addAll(loaded)
                appByPkg.clear(); loaded.forEach { appByPkg[it.packageName] = it }
                store.pruneMissingPackages(appByPkg.keys)
                store.seedDockIfNeeded(loaded.map { it.packageName })
                refreshAllSurfaces()
            }
        }
    }

    private fun refreshAllSurfaces() {
        rebuildPages(); renderDock(force = true)
        if (drawerOverlay?.visibility == View.VISIBLE) filterDrawer(drawerInput?.text?.toString().orEmpty())
        if (spotlightOverlay?.visibility == View.VISIBLE) filterSpotlight(spotlightInput?.text?.toString().orEmpty())
        if (folderOverlay?.visibility == View.VISIBLE) {
            val f = store.folders.find { it.id == activeFolderId }
            val hidden = store.getHiddenApps(); val dockSet = store.getDockApps().toSet()
            val valid = f?.packages?.filter { !hidden.contains(it) && !dockSet.contains(it) && appByPkg.containsKey(it) }.orEmpty()
            if (f == null || valid.isEmpty()) closeOverlay(folderOverlay!!, folderCard!!, false)
            else { folderResults.clear(); valid.mapNotNull { appByPkg[it] }.forEach { folderResults.add(it) }; folderAdapter?.notifyDataSetChanged() }
        }
    }

    private fun rebuildPages() {
        val hidden = store.getHiddenApps(); val dockSet = store.getDockApps().toSet()
        val folderedPkgs = HashSet<String>(); val items = mutableListOf<HomeItem>()
        for (f in store.folders) {
            val valid = f.packages.filter { !hidden.contains(it) && !dockSet.contains(it) && appByPkg.containsKey(it) }
            if (valid.isNotEmpty()) { valid.forEach { folderedPkgs.add(it) }; items.add(HomeItem.Folder(f)) }
        }
        for (app in allApps) {
            if (!hidden.contains(app.packageName) && !dockSet.contains(app.packageName) && !folderedPkgs.contains(app.packageName)) items.add(HomeItem.App(app))
        }

        val cols = calculateGridCols(); val rows = calculateGridRows()
        val firstCap = cols * (if (store.showWidgets) (rows - 2).coerceAtLeast(2) else rows)
        val normalCap = (cols * rows).coerceAtLeast(cols * 3)

        pages.clear()
        if (items.isEmpty()) pages.add(emptyList())
        else {
            val first = items.take(firstCap); pages.add(first)
            var idx = first.size
            while (idx < items.size) { val end = minOf(idx + normalCap, items.size); pages.add(items.subList(idx, end).toList()); idx = end }
        }

        val prevPage = homePager.currentPage
        homePager.removeAllViews()
        val iconDp = when { store.largeNoLabels -> 64; store.gridDensity == 0 -> 48; store.gridDensity == 2 -> 58; else -> 54 }
        for (p in pages.indices) homePager.addView(buildHomePageView(p, pages[p], cols, rows, iconDp))
        homePager.setPage(prevPage.coerceIn(0, pages.lastIndex), smooth = false)
        updatePageDots()
    }

    private fun buildHomePageView(pageIdx: Int, items: List<HomeItem>, cols: Int, rows: Int, iconDp: Int): LinearLayout {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(6), dp(16), dp(4)) }
        if (pageIdx == 0 && store.showWidgets) {
            val wRow = getOrCreateWidgetsRow()
            (wRow.parent as? ViewGroup)?.removeView(wRow); page.addView(wRow)
        }
        val targetRows = if (pageIdx == 0 && store.showWidgets) (rows - 2).coerceAtLeast(2) else rows
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }
        for (r in 0 until targetRows) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }
            for (c in 0 until cols) {
                val idx = r * cols + c
                row.addView(if (idx < items.size) buildHomeCell(items[idx], iconDp) else View(this).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f) })
            }
            wrap.addView(row)
        }
        page.addView(wrap)
        return page
    }

    private fun getOrCreateWidgetsRow(): LinearLayout {
        widgetsRowCache?.let { return it }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(130)).apply { topMargin = dp(4); bottomMargin = dp(10) } }
        val clock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; background = createGlass(28); setPadding(dp(20), dp(14), dp(20), dp(14))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.05f).apply { rightMargin = dp(12) }
            springs.attachPress(this); setOnLongClickListener { openCustomizeSheet(); true }
        }
        clock.addView(TextClock(this).apply { format12Hour = "h:mm"; format24Hour = "HH:mm"; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 40f); typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); letterSpacing = -0.03f })
        clock.addView(TextClock(this).apply { format12Hour = "EEEE, d MMMM"; format24Hour = "EEEE, d MMMM"; setTextColor(Color.parseColor("#DBE7FA")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })

        val sys = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; background = createGlass(28); setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.95f)
            springs.attachPress(this)
            setOnClickListener { refreshTelemetry(); Toast.makeText(this@MainActivity, "Memory stats updated", Toast.LENGTH_SHORT).show() }
            setOnLongClickListener { openCustomizeSheet(); true }
        }
        val rings = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }
        batteryRingView = RingGaugeView(this, Color.parseColor("#34D399")).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f); setProgress(batteryPct, "$batteryPct%", "Battery") }
        ramRingView = RingGaugeView(this, Color.parseColor("#60A5FA")).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f); setProgress(freeRamPct, "$freeRamPct%", "Free RAM") }
        rings.addView(batteryRingView); rings.addView(ramRingView)
        ramDetailText = TextView(this).apply { text = "${availRamMb} MB free of ${totalRamMb} MB"; setTextColor(Color.parseColor("#CBD5E1")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f); gravity = Gravity.CENTER; maxLines = 1 }
        sys.addView(rings); sys.addView(ramDetailText); row.addView(clock); row.addView(sys)
        widgetsRowCache = row; return row
    }

    private fun buildHomeCell(item: HomeItem, iconDp: Int): TextView {
        val label = when (item) { is HomeItem.App -> item.entry.label; is HomeItem.Folder -> item.folder.name }
        return TextView(this).apply {
            if (store.largeNoLabels) { text = null; setTextSize(TypedValue.COMPLEX_UNIT_PX, 0f); includeFontPadding = false; compoundDrawablePadding = 0 }
            else { text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); compoundDrawablePadding = dp(5) }
            setTextColor(Color.WHITE); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER; setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            springs.attachPress(this)
            when (item) {
                is HomeItem.App -> { loadIconText(this, item.entry.packageName, iconDp); setOnClickListener { launchApp(item.entry, this) }; setOnLongClickListener { showAppContextMenu(item.entry); true } }
                is HomeItem.Folder -> { loadFolderIcon(this, item.folder, iconDp); setOnClickListener { openFolder(item.folder) }; setOnLongClickListener { showRenameFolderModal(item.folder); true } }
            }
        }
    }

    private fun updatePageDots() {
        pageDotsContainer.removeAllViews()
        for (i in pages.indices) {
            val active = i == homePager.currentPage; val sz = if (active) dp(6) else dp(5)
            pageDotsContainer.addView(View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (active) Color.WHITE else Color.argb(115, 255, 255, 255)) }
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply { if (i > 0) leftMargin = dp(5) }
            })
        }
    }

    private fun renderDock(force: Boolean = false) {
        val hidden = store.getHiddenApps(); val dockPkgs = store.getDockApps()
        val pinned = dockPkgs.filter { !hidden.contains(it) }.mapNotNull { appByPkg[it] }
        val recents = if (store.showDockRecents) store.getRecentApps().filter { !dockPkgs.contains(it) && !hidden.contains(it) }.mapNotNull { appByPkg[it] }.take(2) else emptyList()
        val sig = "${pinned.joinToString(",") { it.packageName }}|${recents.joinToString(",") { it.packageName }}|${store.iconStyle}|${store.tintHue}|${store.largeNoLabels}"
        if (!force && sig == dockSignature) return
        dockSignature = sig

        dockPinnedRow.removeAllViews(); dockRecentsRow.removeAllViews()
        val iconDp = if (store.largeNoLabels) 52 else 48
        pinned.forEach { dockPinnedRow.addView(dockIcon(it, iconDp)) }
        dockDivider.visibility = if (pinned.isNotEmpty()) View.VISIBLE else View.GONE
        recents.forEach { dockRecentsRow.addView(dockIcon(it, iconDp)) }
        dockRecentsRow.addView(AppLibraryIconView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(iconDp), dp(iconDp)).apply { leftMargin = dp(5); rightMargin = dp(5) }
            springs.attachPress(this, hopUp = true)
            setOnClickListener { openAppDrawer() }; setOnLongClickListener { openCustomizeSheet(); true }
        })
    }

    private fun dockIcon(app: AppEntry, iconDp: Int) = ImageView(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(iconDp), dp(iconDp)).apply { leftMargin = dp(5); rightMargin = dp(5) }
        loadIconImage(this, app.packageName, iconDp)
        springs.attachPress(this, hopUp = true)
        setOnClickListener { launchApp(app, this) }; setOnLongClickListener { showAppContextMenu(app); true }
    }

    private fun openSpotlight() {
        ensureSpotlight(); spotlightInput?.setText(""); filterSpotlight("")
        openOverlay(spotlightOverlay!!, spotlightCard!!, false)
        spotlightGrid?.post { runCascade(spotlightGrid!!) }
        spotlightInput?.requestFocus(); mainHandler.postDelayed({ spotlightInput?.let { showKeyboard(it) } }, 120)
    }

    private fun openControlCenter() {
        ensureControlCenter(); refreshTelemetry()
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        lastVolStep = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        volumeSlider?.setFraction(lastVolStep.toFloat() / maxVol)
        brightnessSlider?.setFraction(runCatching { Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) }.getOrDefault(128) / 255f)
        ccBrightHint?.visibility = if (Settings.System.canWrite(this)) View.GONE else View.VISIBLE
        ccRamBtn?.text = "RAM: ${availRamMb} MB | Disk: %.1f GB (tap to trim)".format(readFreeStorageGb())
        ccGlassReadout?.text = "Liquid Glass: ${glassLabel(store.glassTint)} (tap to cycle)"
        openOverlay(ccOverlay!!, ccCard!!, false)
    }

    private fun openAppDrawer() {
        ensureAppDrawer(); drawerInput?.setText(""); drawerSortBtn?.text = sortLabel(store.drawerSortMode)
        drawerGrid?.numColumns = calculateGridCols(); filterDrawer("")
        openOverlay(drawerOverlay!!, drawerCard!!, true)
        drawerGrid?.post { runCascade(drawerGrid!!) }
    }

    private fun openFolder(folder: FolderEntry) {
        ensureFolderOverlay(); activeFolderId = folder.id; folderTitleText?.text = folder.name
        val hidden = store.getHiddenApps(); val dockSet = store.getDockApps().toSet()
        folderResults.clear()
        folder.packages.filter { !hidden.contains(it) && !dockSet.contains(it) }.mapNotNull { appByPkg[it] }.forEach { folderResults.add(it) }
        folderAdapter?.notifyDataSetChanged()
        openOverlay(folderOverlay!!, folderCard!!, false)
        folderGrid?.post { runCascade(folderGrid!!) }
    }

    private fun openCustomizeSheet() { ensureCustomize(); openOverlay(customizeOverlay!!, customizeSheet!!, true) }

    private fun openOverlay(backdrop: View, card: View, fromBottom: Boolean) {
        closingOverlays.remove(backdrop)
        backdrop.isClickable = true; backdrop.visibility = View.VISIBLE; backdrop.alpha = 0f
        card.scaleX = if (fromBottom) 0.96f else 0.88f; card.scaleY = if (fromBottom) 0.96f else 0.88f
        card.translationY = if (fromBottom) dpF(92f) else dpF(-34f); card.alpha = 0f
        springs.springTo(backdrop, alpha = 1f, stiffness = 360f, damping = 32f)
        springs.springTo(card, scale = 1f, alpha = 1f, ty = 0f, stiffness = 320f, damping = 26f, hwLayer = true)
    }

    private fun closeOverlay(backdrop: View, card: View, slideDown: Boolean) {
        if (backdrop.visibility != View.VISIBLE || !closingOverlays.add(backdrop)) return
        backdrop.isClickable = false
        springs.springTo(backdrop, alpha = 0f, stiffness = 430f, damping = 36f)
        springs.springTo(card, scale = 0.92f, alpha = 0f, ty = if (slideDown) dpF(84f) else dpF(-24f), stiffness = 430f, damping = 36f, hwLayer = true) {
            closingOverlays.remove(backdrop); backdrop.visibility = View.GONE
        }
    }

    private fun runCascade(gv: GridView) {
        for (i in 0 until minOf(gv.childCount, 20)) {
            val c = gv.getChildAt(i)
            c.scaleX = 0.86f; c.scaleY = 0.86f; c.translationY = dpF(16f); c.alpha = 0f
            springs.springTo(c, scale = 1f, alpha = 1f, ty = 0f, stiffness = 340f, damping = 24f, delayMs = i * 9L)
        }
    }

    private fun filterSpotlight(query: String) {
        val hidden = store.getHiddenApps(); val q = query.trim(); spotlightResults.clear()
        lastSpotlightCalc = QuickMath.evaluate(q)
        spotlightCalcBtn?.apply { if (lastSpotlightCalc != null) { text = "= $lastSpotlightCalc   (tap to copy)"; visibility = View.VISIBLE } else visibility = View.GONE }
        if (q.isEmpty()) {
            store.getRecentApps().filter { !hidden.contains(it) }.mapNotNull { appByPkg[it] }.forEach { spotlightResults.add(it) }
            for (app in allApps) { if (spotlightResults.size >= 10) break; if (!hidden.contains(app.packageName) && spotlightResults.none { it.packageName == app.packageName }) spotlightResults.add(app) }
        } else {
            allApps.filterTo(spotlightResults) { !hidden.contains(it.packageName) && (it.label.contains(q, true) || it.originalLabel.contains(q, true)) }
        }
        spotlightWebBtn?.apply { visibility = if (q.isNotEmpty() && lastSpotlightCalc == null && spotlightResults.isEmpty()) { text = "Search Web for \"$q\""; View.VISIBLE } else View.GONE }
        spotlightAdapter?.notifyDataSetChanged()
    }

    private fun filterDrawer(query: String) {
        val hidden = store.getHiddenApps(); val q = query.trim(); drawerResults.clear()
        lastDrawerCalc = QuickMath.evaluate(q)
        drawerCalcBtn?.apply { if (lastDrawerCalc != null) { text = "= $lastDrawerCalc   (tap to copy)"; visibility = View.VISIBLE } else visibility = View.GONE }
        val base = allApps.filter { !hidden.contains(it.packageName) && (q.isEmpty() || it.label.contains(q, true) || it.originalLabel.contains(q, true)) }
        val sorted = when (store.drawerSortMode) {
            1 -> base.sortedWith(compareByDescending<AppEntry> { store.usageCounts[it.packageName] ?: 0 }.thenBy { it.label.lowercase(Locale.ROOT) })
            2 -> { val ro = store.getRecentApps().withIndex().associate { it.value to it.index }; base.sortedWith(compareBy<AppEntry> { ro[it.packageName] ?: Int.MAX_VALUE }.thenBy { it.label.lowercase(Locale.ROOT) }) }
            else -> base.sortedBy { it.label.lowercase(Locale.ROOT) }
        }
        drawerResults.addAll(sorted)
        drawerWebBtn?.apply { visibility = if (q.isNotEmpty() && lastDrawerCalc == null && drawerResults.isEmpty()) { text = "Search Web for \"$q\""; View.VISIBLE } else View.GONE }
        drawerAdapter?.notifyDataSetChanged(); renderDrawerRail()
    }

    private fun renderDrawerRail() {
        val rail = drawerIndexRail ?: return; rail.removeAllViews()
        if (store.drawerSortMode != 0 || drawerResults.size < 8) { rail.visibility = View.GONE; return }
        rail.visibility = View.VISIBLE
        val map = LinkedHashMap<Char, Int>()
        drawerResults.forEachIndexed { i, a -> val c = a.label.firstOrNull()?.uppercaseChar() ?: '#'; val k = if (c in 'A'..'Z') c else '#'; if (!map.containsKey(k)) map[k] = i }
        val entries = map.entries.toList()
        entries.forEach { (ch, _) ->
            rail.addView(TextView(this).apply {
                text = ch.toString(); setTextColor(Color.parseColor("#CBD5E1")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            })
        }
        rail.setOnTouchListener { v, ev ->
            if (entries.isEmpty()) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    val target = entries[((ev.y / v.height.coerceAtLeast(1)) * entries.size).toInt().coerceIn(0, entries.lastIndex)]
                    if (target.key != lastRailLetter) {
                        lastRailLetter = target.key; v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        drawerGrid?.setSelection(target.value)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { lastRailLetter = ' '; true }
                else -> false
            }
        }
    }

    private fun refreshTelemetry() {
        val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo(); am.getMemoryInfo(mem)
        availRamMb = mem.availMem / (1024L * 1024L); totalRamMb = (mem.totalMem / (1024L * 1024L)).coerceAtLeast(1L)
        freeRamPct = ((availRamMb * 100L) / totalRamMb).toInt().coerceIn(0, 100)
        batteryPct = (getSystemService(BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
        statusTelemetry.text = "$batteryPct%  |  ${availRamMb} MB  |  CC"
        batteryRingView?.setProgress(batteryPct, "$batteryPct%", "Battery")
        ramRingView?.setProgress(freeRamPct, "$freeRamPct%", "Free RAM")
        ramDetailText?.text = "${availRamMb} MB free of ${totalRamMb} MB"
    }

    private fun readFreeStorageGb() = runCatching { StatFs(Environment.getDataDirectory().path).availableBytes / (1024f * 1024f * 1024f) }.getOrDefault(0f)

    private fun applyBrightness(f: Float, force: Boolean) {
        val c = f.coerceIn(0.05f, 1f)
        if (Settings.System.canWrite(this)) {
            val now = SystemClock.uptimeMillis()
            if (!force && now - lastBrightWriteMs < 45L) return
            lastBrightWriteMs = now
            window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
            runCatching {
                Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, (c * 255f).toInt().coerceIn(12, 255))
            }
        } else {
            window.attributes = window.attributes.apply { screenBrightness = c }
        }
    }

    private fun launchApp(app: AppEntry, src: View) {
        val intent = if (app.activityName.isNotEmpty()) Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER); component = ComponentName(app.packageName, app.activityName)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        } else packageManager.getLaunchIntentForPackage(app.packageName)?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

        if (intent == null) { Toast.makeText(this, "Cannot launch ${app.label}", Toast.LENGTH_SHORT).show(); return }
        runCatching {
            if (src.width > 0 && src.height > 0) startActivity(intent, ActivityOptions.makeScaleUpAnimation(src, 0, 0, src.width, src.height).toBundle())
            else startActivity(intent)
        }.onFailure {
            safeStart(packageManager.getLaunchIntentForPackage(app.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        store.recordUsage(app.packageName)
    }

    private fun searchWeb(q: String) = safeStart(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))))
    private fun copyToClipboard(label: String, text: String, toast: String) {
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, toast, Toast.LENGTH_SHORT).show()
    }
    private fun safeStart(intent: Intent?, fallback: (() -> Unit)? = null) {
        if (intent == null) return
        runCatching { startActivity(intent) }.onFailure { if (fallback != null) fallback() else Toast.makeText(this, "Action unavailable", Toast.LENGTH_SHORT).show() }
    }

    private fun toggleDockPin(pkg: String) {
        val dock = store.getDockApps().toMutableList()
        if (dock.contains(pkg)) dock.remove(pkg) else {
            if (dock.size >= 6) { Toast.makeText(this, "Dock limit is 6", Toast.LENGTH_SHORT).show(); return }
            dock.add(pkg); store.folders.forEach { it.packages.remove(pkg) }; store.folders.removeAll { it.packages.isEmpty() }; store.saveFolders()
        }
        store.setDockApps(dock); refreshAllSurfaces()
    }

    private fun removeFromFolder(folder: FolderEntry, pkg: String) {
        folder.packages.remove(pkg); if (folder.packages.isEmpty()) store.folders.remove(folder)
        store.saveFolders(); refreshAllSurfaces()
    }

    private fun hideApp(pkg: String) { store.setHiddenApps(store.getHiddenApps().toMutableSet().apply { add(pkg) }); refreshAllSurfaces() }

    private fun applyCustomName(pkg: String, custom: String?) {
        store.setCustomName(pkg, custom)
        for (i in allApps.indices) if (allApps[i].packageName == pkg) {
            val u = allApps[i].copy(label = store.customNames[pkg] ?: allApps[i].originalLabel)
            allApps[i] = u; appByPkg[pkg] = u
        }
        allApps.sortBy { it.label.lowercase(Locale.ROOT) }; refreshAllSurfaces()
    }

    // -------------------------------------------------------------------------
    // Built-in Framework GridView Adapter, 40 KB Wallpaper & 80px Icon Loader
    // -------------------------------------------------------------------------
    private inner class OverlayGridAdapter(private val items: List<AppEntry>, private val onLaunch: (AppEntry, View) -> Unit) : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(pos: Int) = items[pos]
        override fun getItemId(pos: Int) = items[pos].packageName.hashCode().toLong()
        override fun hasStableIds() = true
        override fun getView(pos: Int, convertView: View?, parent: ViewGroup?): View {
            val tv = (convertView as? TextView) ?: TextView(this@MainActivity).apply {
                setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER; compoundDrawablePadding = dp(5); setPadding(dp(4), dp(10), dp(4), dp(10))
                layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            springs.cancel(tv); tv.scaleX = 1f; tv.scaleY = 1f; tv.alpha = 1f; tv.translationY = 0f
            val app = items[pos]; tv.text = app.label; loadIconText(tv, app.packageName, 50)
            springs.attachPress(tv); tv.setOnClickListener { onLaunch(app, tv) }; tv.setOnLongClickListener { showAppContextMenu(app); true }
            return tv
        }
    }

    private fun applyWallpaperBackdrop() {
        if (store.wallpaperMode == 3) {
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            rootFrame.setBackgroundColor(Color.argb(76, 6, 10, 18))
            return
        }
        rootFrame.background = null
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val w = if (land) 180 else 112; val h = if (land) 112 else 180
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565); val c = Canvas(bmp); val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        when (store.wallpaperMode) {
            0 -> {
                p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(Color.parseColor("#07132B"), Color.parseColor("#0D2B57"), Color.parseColor("#091B3A")), null, Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                orb(c, w * 0.22f, h * 0.25f, w * 0.55f, Color.argb(190, 42, 165, 255)); orb(c, w * 0.80f, h * 0.20f, w * 0.50f, Color.argb(165, 34, 211, 238))
                orb(c, w * 0.65f, h * 0.82f, w * 0.60f, Color.argb(170, 56, 84, 240)); orb(c, w * 0.15f, h * 0.85f, w * 0.45f, Color.argb(130, 14, 165, 233))
            }
            1 -> {
                p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(Color.parseColor("#110924"), Color.parseColor("#241145"), Color.parseColor("#0B1026")), null, Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                orb(c, w * 0.25f, h * 0.28f, w * 0.58f, Color.argb(180, 168, 85, 247)); orb(c, w * 0.78f, h * 0.35f, w * 0.52f, Color.argb(160, 244, 114, 182))
                orb(c, w * 0.55f, h * 0.85f, w * 0.58f, Color.argb(160, 59, 130, 246))
            }
            else -> {
                p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(Color.parseColor("#0A0C10"), Color.parseColor("#181D27"), Color.parseColor("#090B0F")), null, Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                orb(c, w * 0.30f, h * 0.25f, w * 0.60f, Color.argb(120, 148, 163, 184)); orb(c, w * 0.75f, h * 0.75f, w * 0.55f, Color.argb(100, 100, 116, 139))
            }
        }
        window.setBackgroundDrawable(BitmapDrawable(resources, bmp))
    }

    private fun orb(c: Canvas, cx: Float, cy: Float, r: Float, col: Int) {
        c.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply { shader = RadialGradient(cx, cy, r, intArrayOf(col, Color.TRANSPARENT), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP) })
    }

    private fun evictPackageIcons(pkg: String) { for (k in iconCache.snapshot().keys) if (k.startsWith("$pkg|")) iconCache.remove(k) }

    private fun reloadAllIcons() {
        iconCache.evictAll(); rebuildPages(); renderDock(force = true)
        spotlightAdapter?.notifyDataSetChanged(); drawerAdapter?.notifyDataSetChanged(); folderAdapter?.notifyDataSetChanged()
    }

    private fun getPlaceholder(sz: Int) = placeholderCache.getOrPut(sz) { ColorDrawable(Color.TRANSPARENT).apply { setBounds(0, 0, sz, sz) } }

    private fun loadIconText(tv: TextView, pkg: String, sizeDp: Int) {
        val drawPx = dp(sizeDp); val bmpPx = minOf(drawPx, 80); val key = "$pkg|${store.iconStyle}|${store.tintHue}|$bmpPx"
        tv.tag = key
        iconCache.get(key)?.let { tv.setCompoundDrawables(null, BitmapDrawable(resources, it).apply { setBounds(0, 0, drawPx, drawPx) }, null, null); return }
        tv.setCompoundDrawables(null, getPlaceholder(drawPx), null, null)
        val st = store.iconStyle; val hu = store.tintHue
        iconExecutor.execute {
            runCatching {
                val bmp = iconRenderer.render(packageManager.getApplicationIcon(pkg), bmpPx, st, hu)
                iconCache.put(key, bmp)
                mainHandler.post { if (tv.tag == key) tv.setCompoundDrawables(null, BitmapDrawable(resources, bmp).apply { setBounds(0, 0, drawPx, drawPx) }, null, null) }
            }
        }
    }

    private fun loadIconImage(iv: ImageView, pkg: String, sizeDp: Int) {
        val bmpPx = minOf(dp(sizeDp), 80); val key = "$pkg|${store.iconStyle}|${store.tintHue}|$bmpPx"
        iv.tag = key
        iconCache.get(key)?.let { iv.setImageBitmap(it); return }
        iv.setImageDrawable(null)
        val st = store.iconStyle; val hu = store.tintHue
        iconExecutor.execute {
            runCatching {
                val bmp = iconRenderer.render(packageManager.getApplicationIcon(pkg), bmpPx, st, hu)
                iconCache.put(key, bmp)
                mainHandler.post { if (iv.tag == key) iv.setImageBitmap(bmp) }
            }
        }
    }

    private fun loadFolderIcon(tv: TextView, folder: FolderEntry, sizeDp: Int) {
        val drawPx = dp(sizeDp); val miniPx = minOf(dp(32), 56); val tagKey = "folder|${folder.id}|${store.iconStyle}|${store.tintHue}"
        tv.tag = tagKey; tv.setCompoundDrawables(null, getPlaceholder(drawPx), null, null)
        val hidden = store.getHiddenApps(); val dockSet = store.getDockApps().toSet()
        val pkgs = folder.packages.filter { !hidden.contains(it) && !dockSet.contains(it) && appByPkg.containsKey(it) }.take(4)
        val st = store.iconStyle; val hu = store.tintHue
        iconExecutor.execute {
            val bmps = pkgs.map { p ->
                val k = "$p|$st|$hu|$miniPx"
                iconCache.get(k) ?: runCatching { iconRenderer.render(packageManager.getApplicationIcon(p), miniPx, st, hu).also { iconCache.put(k, it) } }.getOrNull()
            }
            mainHandler.post {
                if (tv.tag == tagKey) tv.setCompoundDrawables(null, FolderIconDrawable(resources.displayMetrics.density, bmps).apply { setBounds(0, 0, drawPx, drawPx) }, null, null)
            }
        }
    }

    // -------------------------------------------------------------------------
    // UI Helpers
    // -------------------------------------------------------------------------
    private fun createGlass(radiusDp: Int): LiquidGlassDrawable {
        val d = LiquidGlassDrawable(dpF(radiusDp.toFloat()), store.glassTint, dpF(1.25f))
        glassDrawables.removeAll { it.get() == null }; glassDrawables.add(WeakReference(d))
        return d
    }

    private fun updateAllGlass(tint: Int) {
        store.glassTint = tint.coerceIn(0, 100)
        val it = glassDrawables.iterator()
        while (it.hasNext()) { val d = it.next().get(); if (d == null) it.remove() else d.setTintLevel(store.glassTint) }
        ccGlassReadout?.text = "Liquid Glass: ${glassLabel(store.glassTint)} (tap to cycle)"
    }

    private fun makeOverlayGrid(cols: Int, adapter: BaseAdapter, lp: ViewGroup.LayoutParams) = GridView(this).apply {
        numColumns = cols; this.adapter = adapter; selector = ColorDrawable(Color.TRANSPARENT)
        overScrollMode = View.OVER_SCROLL_NEVER; isVerticalScrollBarEnabled = false; layoutParams = lp
    }
    private fun makeBackdrop(alpha: Int, onClick: () -> Unit) = FrameLayout(this).apply {
        setBackgroundColor(Color.argb(alpha, 5, 9, 18)); visibility = View.GONE; this.alpha = 0f; fitsSystemWindows = true
        setPadding(dp(18), dp(18), dp(18), dp(16)); setOnClickListener { onClick() }
    }
    private fun makeGlassCard(radiusDp: Int, lp: FrameLayout.LayoutParams) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; background = createGlass(radiusDp); setPadding(dp(18), dp(16), dp(18), dp(16)); isClickable = true; layoutParams = lp
    }
    private fun actionBanner(onClick: () -> Unit) = TextView(this).apply {
        setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER; background = createGlass(18); setPadding(dp(14), dp(11), dp(14), dp(11)); visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
        setOnClickListener { onClick() }
    }
    private fun titleText(t: String, sp: Float, botDp: Int) = TextView(this).apply {
        text = t; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(botDp) }
    }
    private fun sectionLabel(t: String) = TextView(this).apply {
        text = t; setTextColor(Color.parseColor("#E2E8F0")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) }
    }
    private fun pillBtn(t: String, rightDp: Int = 0, onClick: () -> Unit) = TextView(this).apply {
        text = t; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = createGlass(16); setPadding(dp(11), dp(6), dp(11), dp(6))
        if (rightDp > 0) layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(rightDp) }
        setOnClickListener { onClick() }
    }
    private fun accentBtn(t: String, onClick: () -> Unit) = TextView(this).apply {
        text = t; gravity = Gravity.CENTER; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = GradientDrawable().apply { setColor(Color.parseColor("#3B82F6")); cornerRadius = dpF(14f) }
        setPadding(dp(16), dp(9), dp(16), dp(9)); setOnClickListener { onClick() }
    }
    private fun fullBtn(t: String, rightDp: Int, onClick: () -> Unit) = TextView(this).apply {
        text = t; gravity = Gravity.CENTER; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = createGlass(16); setPadding(dp(10), dp(10), dp(10), dp(10))
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (rightDp > 0) rightMargin = dp(rightDp) }
        setOnClickListener { onClick() }
    }
    private fun controlTile(title: String, hex: String, rightDp: Int, onClick: () -> Unit): TextView {
        val dot = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor(hex)); setBounds(0, 0, dp(12), dp(12)) }
        return TextView(this).apply {
            text = title; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER; background = createGlass(22); compoundDrawablePadding = dp(7); setCompoundDrawables(null, dot, null, null); setPadding(dp(8), dp(16), dp(8), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (rightDp > 0) rightMargin = dp(rightDp) }
            springs.attachPress(this); setOnClickListener { onClick() }
        }
    }
    private fun chipRow(names: Array<String>, init: Int, onPick: (Int) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) } }
        var sel = init; val chips = mutableListOf<TextView>()
        fun paint() = chips.forEachIndexed { i, c -> c.background = GradientDrawable().apply { setColor(if (i == sel) Color.parseColor("#3B82F6") else Color.argb(95, 255, 255, 255)); cornerRadius = dpF(16f) }; c.setTextColor(if (i == sel) Color.WHITE else Color.parseColor("#E2E8F0")) }
        names.forEachIndexed { i, n ->
            val c = TextView(this).apply {
                text = n; gravity = Gravity.CENTER; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setPadding(dp(6), dp(9), dp(6), dp(9))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = dp(8) }
                setOnClickListener { if (sel != i) { sel = i; paint(); onPick(i) } }
            }
            chips.add(c); row.addView(c)
        }
        paint(); return row
    }
    private fun optSwitch(t: String, checked: Boolean, onToggle: (Boolean) -> Unit) = Switch(this).apply {
        text = t; isChecked = checked; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); setPadding(0, dp(5), 0, dp(5))
        setOnCheckedChangeListener { _, b -> onToggle(b) }
    }
    private fun glassEditText(hintStr: String) = EditText(this).apply {
        hint = hintStr; setHintTextColor(Color.parseColor("#94A3B8")); setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        background = createGlass(16); setPadding(dp(12), dp(10), dp(12), dp(10)); setSingleLine(true)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
    }
    private fun dividerLine() = View(this).apply { setBackgroundColor(Color.argb(45, 255, 255, 255)); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)) }
    private fun simpleWatcher(onChange: (String) -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
        override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) = onChange(s?.toString().orEmpty())
        override fun afterTextChanged(s: Editable?) {}
    }
    private fun seekListener(onChange: (Int) -> Unit, onStop: () -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(sb: SeekBar?, p: Int, u: Boolean) = onChange(p)
        override fun onStartTrackingTouch(sb: SeekBar?) {}
        override fun onStopTrackingTouch(sb: SeekBar?) = onStop()
    }
    private fun glassLabel(t: Int) = when { t < 25 -> "Ultra-Clear"; t < 65 -> "Balanced"; else -> "Tinted" }
    private fun sortLabel(m: Int) = when (m) { 1 -> "Most Used"; 2 -> "Recent"; else -> "A-Z" }
    private fun calculateGridCols() = when (store.gridDensity) { 0 -> (resources.configuration.screenWidthDp / 96).coerceIn(4, 7); 2 -> (resources.configuration.screenWidthDp / 132).coerceIn(3, 5); else -> (resources.configuration.screenWidthDp / 112).coerceIn(4, 6) }
    private fun calculateGridRows() = when (store.gridDensity) { 0 -> ((resources.configuration.screenHeightDp - 155) / 92).coerceIn(3, 6); 2 -> ((resources.configuration.screenHeightDp - 175) / 124).coerceIn(3, 4); else -> ((resources.configuration.screenHeightDp - 170) / 106).coerceIn(3, 5) }
    private fun showKeyboard(et: EditText) = (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(et, InputMethodManager.SHOW_IMPLICIT)
    private fun hideKeyboard() { (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(currentFocus?.windowToken ?: rootFrame.windowToken, 0); currentFocus?.clearFocus() }
    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
    private fun dpF(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}
