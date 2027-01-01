package cz.pergamen.reader

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import cz.pergamen.reader.data.BookItem
import cz.pergamen.reader.data.DarkPergamenPalette
import cz.pergamen.reader.data.LibraryRepository
import cz.pergamen.reader.data.PaperTheme
import cz.pergamen.reader.data.ReaderSettings
import cz.pergamen.reader.data.TocEntry
import cz.pergamen.reader.databinding.ActivityReaderBinding
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

class ReaderActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "extra_book_id"
    }

    private lateinit var binding: ActivityReaderBinding
    private lateinit var repository: LibraryRepository
    private lateinit var book: BookItem
    private lateinit var settings: ReaderSettings
    private lateinit var shakeDetector: ShakeDetector

    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideBannerRunnable = Runnable {
        binding.modeBanner.animate()
            .alpha(0f)
            .setDuration(220L)
            .withEndAction {
                binding.modeBanner.visibility = View.GONE
                binding.modeBanner.alpha = 1f
            }
            .start()
    }

    private var currentChapterIndex = 0
    private var currentPage = 0
    private var totalPages = 1
    private var activeTocIndex = 0
    private var controlsVisible = false
    private var pinchPanelVisible = false
    private var suppressSeekCallback = false
    private var pendingTargetPage = 0
    private var pendingOpenAtLastPage = false
    private var pendingTargetAnchor: String? = null
    private var lastMultiTouchTime = 0L
    private var tocDialog: BottomSheetDialog? = null

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReaderBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = LibraryRepository(this)
        settings = repository.getReaderSettings()

        val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
        val loaded = bookId?.let { repository.getBookById(it) }
        if (loaded == null || loaded.chapters.isEmpty()) {
            Toast.makeText(this, "Knihu se nepodařilo otevřít.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        book = loaded
        currentChapterIndex = book.currentChapterIndex.coerceIn(0, book.chapters.lastIndex)
        currentPage = book.currentPageInChapter.coerceAtLeast(0)
        totalPages = book.totalPagesInChapter.coerceAtLeast(1)
        activeTocIndex = findDefaultTocIndexForSpine(currentChapterIndex)

        setupWebView()
        setupControls()
        setupPinchPanel()
        setupShakeDetector()
        applyReaderTheme(syncWebView = false)
        setControlsVisible(false)

        loadChapter(
            index = currentChapterIndex,
            targetPage = currentPage,
            openAtLastPage = false,
            targetAnchor = null
        )
    }

    override fun onResume() {
        super.onResume()
        shakeDetector.start()
    }

    override fun onPause() {
        super.onPause()
        shakeDetector.stop()
        persistPosition()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(hideBannerRunnable)
        tocDialog?.dismiss()
        super.onDestroy()
    }

    private fun setupShakeDetector() {
        shakeDetector = ShakeDetector(this) {
            runOnUiThread {
                toggleDarkModeByShake()
            }
        }
    }

    private fun toggleDarkModeByShake() {
        settings = settings.copy(darkMode = !settings.darkMode)
        repository.saveReaderSettings(settings)
        applyReaderTheme(syncWebView = true)
        binding.root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        showModeBanner(settings.darkMode)
        // Pokud byl otevřený rejstřík, obnov ho v nových barvách
        if (tocDialog?.isShowing == true) {
            tocDialog?.dismiss()
            showTocBottomSheet()
        }
    }

    private fun showModeBanner(darkMode: Boolean) {
        uiHandler.removeCallbacks(hideBannerRunnable)
        binding.modeBanner.animate().cancel()
        binding.modeBanner.alpha = 1f
        binding.modeBanner.visibility = View.VISIBLE

        binding.tvModeBannerIcon.text = if (darkMode) "☾" else "☀"
        binding.tvModeBannerTitle.setText(
            if (darkMode) R.string.dark_mode_on_title else R.string.dark_mode_off_title
        )
        binding.tvModeBannerSubtitle.setText(R.string.mode_saved_subtitle)

        uiHandler.postDelayed(hideBannerRunnable, 2600L)
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun setupWebView() {
        binding.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            allowFileAccess = true
            allowContentAccess = false
            builtInZoomControls = false
            displayZoomControls = false
            setSupportZoom(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
            defaultTextEncodingName = "UTF-8"
        }

        binding.webView.isVerticalScrollBarEnabled = false
        binding.webView.isHorizontalScrollBarEnabled = false
        binding.webView.overScrollMode = View.OVER_SCROLL_NEVER
        binding.webView.addJavascriptInterface(ReaderJsBridge(), "AndroidBridge")

        binding.webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val target = if (pendingOpenAtLastPage) -1 else pendingTargetPage
                val anchorJs = JSONObject.quote(pendingTargetAnchor.orEmpty())
                val anchorsJson = buildChapterAnchorsJson(currentChapterIndex)
                binding.webView.evaluateJavascript(
                    "window.PergamenReader && window.PergamenReader.init($target, $anchorJs, $anchorsJson);",
                    null
                )
            }
        }

        val scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                private var triggeredThisPinch = false

                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    triggeredThisPinch = false
                    lastMultiTouchTime = SystemClock.uptimeMillis()
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    lastMultiTouchTime = SystemClock.uptimeMillis()
                    if (!triggeredThisPinch && abs(detector.scaleFactor - 1.0f) > 0.035f) {
                        triggeredThisPinch = true
                        setPinchPanelVisible(true)
                        binding.root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    }
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    lastMultiTouchTime = SystemClock.uptimeMillis()
                }
            }
        )

        val gestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    if (pinchPanelVisible) {
                        setPinchPanelVisible(false)
                        return true
                    }
                    val width = binding.webView.width.coerceAtLeast(1)
                    val ratio = e.x / width.toFloat()
                    when {
                        ratio < 0.30f -> goToPreviousPage()
                        ratio > 0.70f -> goToNextPage()
                        else -> setControlsVisible(!controlsVisible)
                    }
                    return true
                }

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float
                ): Boolean {
                    if (e1 == null || pinchPanelVisible) return false
                    val dx = e2.x - e1.x
                    val dy = e2.y - e1.y
                    // Vodorovné přejetí = další / předchozí strana
                    if (abs(dx) > 90 && abs(dx) > abs(dy) * 1.4f) {
                        if (dx < 0) goToNextPage() else goToPreviousPage()
                        return true
                    }
                    // Potažení nahoru = vysunutí rejstříku kapitol
                    if (dy < -110 && abs(dy) > abs(dx) * 1.4f) {
                        setControlsVisible(false)
                        showTocBottomSheet()
                        return true
                    }
                    return false
                }
            }
        )

        binding.webView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            if (event.pointerCount > 1) {
                lastMultiTouchTime = SystemClock.uptimeMillis()
            } else if (!scaleDetector.isInProgress && SystemClock.uptimeMillis() - lastMultiTouchTime > 260L) {
                gestureDetector.onTouchEvent(event)
            }
            true
        }
    }

    private fun setupControls() {
        binding.tvTopBookTitle.text = book.title
        binding.tvFontSize.text = settings.fontSizePx.toString()

        binding.btnBack.setOnClickListener {
            persistPosition()
            finish()
        }

        binding.btnToc.setOnClickListener {
            setControlsVisible(false)
            showTocBottomSheet()
        }

        binding.btnZones.setOnClickListener {
            setControlsVisible(false)
            setPinchPanelVisible(false)
            binding.tapZonesOverlay.visibility = View.VISIBLE
        }

        binding.tapZonesOverlay.setOnClickListener {
            binding.tapZonesOverlay.visibility = View.GONE
        }

        binding.btnPrevChapter.setOnClickListener {
            if (currentChapterIndex > 0) {
                loadChapter(currentChapterIndex - 1, targetPage = 0, openAtLastPage = false, targetAnchor = null)
            }
        }

        binding.btnNextChapter.setOnClickListener {
            if (currentChapterIndex < book.chapters.lastIndex) {
                loadChapter(currentChapterIndex + 1, targetPage = 0, openAtLastPage = false, targetAnchor = null)
            }
        }

        binding.btnFontDecrease.setOnClickListener {
            updateFontSize(settings.fontSizePx - 1)
        }

        binding.btnFontIncrease.setOnClickListener {
            updateFontSize(settings.fontSizePx + 1)
        }

        binding.btnPaperClassic.setOnClickListener { updatePaperTheme(PaperTheme.CLASSIC) }
        binding.btnPaperLight.setOnClickListener { updatePaperTheme(PaperTheme.LIGHT) }
        binding.btnPaperWarm.setOnClickListener { updatePaperTheme(PaperTheme.WARM) }

        binding.seekPage.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && !suppressSeekCallback) {
                    binding.webView.evaluateJavascript("window.PergamenReader && window.PergamenReader.goToPage($progress);", null)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun setupPinchPanel() {
        updatePinchPanelLabel()

        binding.btnPinchMinus.setOnClickListener {
            updateFontSize(settings.fontSizePx - 1)
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }

        binding.btnPinchPlus.setOnClickListener {
            updateFontSize(settings.fontSizePx + 1)
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }

        binding.btnPinchConfirm.setOnClickListener {
            setPinchPanelVisible(false)
        }

        binding.btnPinchConfirm.setOnLongClickListener {
            updateFontSize(ReaderSettings.DEFAULT_FONT_SIZE_PX)
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            Toast.makeText(this, R.string.font_reset_default, Toast.LENGTH_SHORT).show()
            true
        }
    }

    private fun setPinchPanelVisible(visible: Boolean) {
        pinchPanelVisible = visible
        if (visible) {
            setControlsVisible(false)
            updatePinchPanelLabel()
            binding.pinchPanel.visibility = View.VISIBLE
        } else {
            binding.pinchPanel.visibility = View.GONE
        }
    }

    private fun updatePinchPanelLabel() {
        val percent = ((settings.fontSizePx.toFloat() / ReaderSettings.DEFAULT_FONT_SIZE_PX.toFloat()) * 100f).roundToInt()
        binding.tvPinchTitle.text = "VELIKOST PÍSMA: $percent % (${settings.fontSizePx} px)"
    }

    private fun updateFontSize(newSize: Int) {
        val clamped = newSize.coerceIn(ReaderSettings.MIN_FONT_SIZE_PX, ReaderSettings.MAX_FONT_SIZE_PX)
        if (clamped == settings.fontSizePx) return
        settings = settings.copy(fontSizePx = clamped)
        repository.saveReaderSettings(settings)
        binding.tvFontSize.text = clamped.toString()
        updatePinchPanelLabel()
        binding.webView.evaluateJavascript("window.PergamenReader && window.PergamenReader.setFontSize($clamped);", null)
    }

    private fun updatePaperTheme(theme: PaperTheme) {
        settings = settings.copy(paperTheme = theme, darkMode = false)
        repository.saveReaderSettings(settings)
        applyReaderTheme(syncWebView = true)
    }

    private fun applyReaderTheme(syncWebView: Boolean) {
        val dark = settings.darkMode
        val density = resources.displayMetrics.density

        val bgHex = if (dark) DarkPergamenPalette.BG_HEX else settings.paperTheme.bgHex
        val textHex = if (dark) DarkPergamenPalette.TEXT_HEX else "#161310"
        val headingHex = if (dark) DarkPergamenPalette.TEXT_HEX else "#120E0B"
        val linkHex = if (dark) DarkPergamenPalette.ACCENT_HEX else "#4A1C26"
        val borderHex = if (dark) DarkPergamenPalette.BORDER_HEX else "#C5B293"

        val bgColor = Color.parseColor(bgHex)
        val surfaceColor = if (dark) Color.parseColor(DarkPergamenPalette.SURFACE_HEX) else getColor(R.color.parchment_hud)
        val borderColor = if (dark) Color.parseColor(DarkPergamenPalette.BORDER_HEX) else getColor(R.color.parchment_border)
        val primaryText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_HEX) else getColor(R.color.ink_primary)
        val secondaryText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_SECONDARY_HEX) else getColor(R.color.ink_secondary)
        val mutedText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_MUTED_HEX) else getColor(R.color.ink_muted)
        val accentColor = if (dark) Color.parseColor(DarkPergamenPalette.ACCENT_HEX) else getColor(R.color.accent_burgundy)

        binding.readerRoot.setBackgroundColor(bgColor)
        binding.webView.setBackgroundColor(bgColor)
        binding.topBar.setBackgroundColor(surfaceColor)
        binding.bottomBar.setBackgroundColor(surfaceColor)

        binding.tvTopBookTitle.setTextColor(primaryText)
        binding.tvTopChapterTitle.setTextColor(secondaryText)
        binding.tvFooterChapter.setTextColor(mutedText)
        binding.tvFooterPage.setTextColor(mutedText)
        binding.tvSeekLabel.setTextColor(secondaryText)
        binding.tvFontSize.setTextColor(primaryText)

        val iconTint = ColorStateList.valueOf(primaryText)
        binding.btnBack.imageTintList = iconTint
        binding.btnZones.imageTintList = iconTint
        binding.btnToc.imageTintList = iconTint

        binding.seekPage.progressTintList = ColorStateList.valueOf(accentColor)
        binding.seekPage.thumbTintList = ColorStateList.valueOf(accentColor)

        binding.btnPrevChapter.setTextColor(primaryText)
        binding.btnNextChapter.setTextColor(primaryText)
        binding.btnFontDecrease.setTextColor(primaryText)
        binding.btnFontIncrease.setTextColor(primaryText)

        binding.tvZonePrev.setTextColor(primaryText)
        binding.tvZoneMenu.setTextColor(primaryText)
        binding.tvZoneNext.setTextColor(primaryText)

        // Style paper theme buttons
        val activeColor = accentColor
        binding.btnPaperClassic.setTextColor(if (!dark && settings.paperTheme == PaperTheme.CLASSIC) activeColor else primaryText)
        binding.btnPaperLight.setTextColor(if (!dark && settings.paperTheme == PaperTheme.LIGHT) activeColor else primaryText)
        binding.btnPaperWarm.setTextColor(if (!dark && settings.paperTheme == PaperTheme.WARM) activeColor else primaryText)

        // Style floating Pinch Zoom panel & its 3 circular buttons
        binding.pinchPanel.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 22f * density
            setColor(if (dark) Color.parseColor(DarkPergamenPalette.SURFACE_HEX) else 0xFFFBF5E8.toInt())
            setStroke((1.2f * density).toInt().coerceAtLeast(1), borderColor)
        }
        binding.tvPinchTitle.setTextColor(primaryText)
        binding.tvPinchSubtitle.setTextColor(secondaryText)
        binding.tvPinchMinusLabel.setTextColor(secondaryText)
        binding.tvPinchConfirmLabel.setTextColor(secondaryText)
        binding.tvPinchPlusLabel.setTextColor(secondaryText)

        val circleFill = if (dark) Color.parseColor(DarkPergamenPalette.ACCENT_HEX) else getColor(R.color.accent_brown)
        val circleText = if (dark) Color.parseColor(DarkPergamenPalette.BG_HEX) else 0xFFF8F0DF.toInt()
        val ringColor = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_HEX) else 0xFF9C7853.toInt()

        fun makeCircleDrawable(withRing: Boolean): GradientDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(circleFill)
            if (withRing) {
                setStroke((2.5f * density).toInt().coerceAtLeast(2), ringColor)
            }
        }
        binding.btnPinchMinus.background = makeCircleDrawable(false)
        binding.btnPinchConfirm.background = makeCircleDrawable(true)
        binding.btnPinchPlus.background = makeCircleDrawable(false)
        binding.btnPinchMinus.setTextColor(circleText)
        binding.btnPinchConfirm.setTextColor(circleText)
        binding.btnPinchPlus.setTextColor(circleText)

        // Style Mode Banner pill (for shake dark-mode feedback)
        binding.modeBanner.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 16f * density
            setColor(if (dark) Color.parseColor(DarkPergamenPalette.SURFACE_HEX) else 0xFFFBF5E8.toInt())
            setStroke((1.2f * density).toInt().coerceAtLeast(1), if (dark) Color.parseColor(DarkPergamenPalette.ACCENT_HEX) else getColor(R.color.accent_brown))
        }
        binding.tvModeBannerIcon.setTextColor(if (dark) Color.parseColor(DarkPergamenPalette.ACCENT_HEX) else getColor(R.color.accent_brown))
        binding.tvModeBannerTitle.setTextColor(primaryText)
        binding.tvModeBannerSubtitle.setTextColor(secondaryText)

        // System bars
        window.statusBarColor = surfaceColor
        window.navigationBarColor = surfaceColor
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        insets.isAppearanceLightStatusBars = !dark
        insets.isAppearanceLightNavigationBars = !dark

        if (syncWebView) {
            binding.webView.evaluateJavascript(
                "window.PergamenReader && window.PergamenReader.setTheme('$bgHex', '$textHex', '$headingHex', '$linkHex', '$borderHex', $dark);",
                null
            )
        }
    }

    private fun loadChapter(index: Int, targetPage: Int, openAtLastPage: Boolean, targetAnchor: String?) {
        currentChapterIndex = index.coerceIn(0, book.chapters.lastIndex)
        pendingTargetPage = targetPage.coerceAtLeast(0)
        pendingOpenAtLastPage = openAtLastPage
        pendingTargetAnchor = targetAnchor

        if (targetAnchor.isNullOrBlank()) {
            activeTocIndex = findDefaultTocIndexForSpine(currentChapterIndex)
        }

        val chapter = book.chapters[currentChapterIndex]
        val chapterFile = File(book.extractedDir, chapter.relativePath)
        val baseUrl = "file://${chapterFile.parentFile?.absolutePath ?: book.extractedDir}/"

        val rawHtml = if (chapterFile.exists()) {
            chapterFile.readText(Charsets.UTF_8)
        } else {
            "<p>Kapitolu se nepodařilo načíst.</p>"
        }

        val bodyContent = extractBodyHtml(rawHtml)
        val wrappedHtml = buildReaderHtml(
            bodyHtml = bodyContent,
            fontSizePx = settings.fontSizePx,
            darkMode = settings.darkMode,
            paperTheme = settings.paperTheme
        )

        val displayTitle = book.effectiveToc().getOrNull(activeTocIndex)?.title ?: chapter.title
        binding.tvTopChapterTitle.text = displayTitle
        binding.tvFooterChapter.text = displayTitle
        binding.btnPrevChapter.isEnabled = currentChapterIndex > 0
        binding.btnNextChapter.isEnabled = currentChapterIndex < book.chapters.lastIndex

        binding.webView.loadDataWithBaseURL(baseUrl, wrappedHtml, "text/html", "UTF-8", null)
    }

    private fun buildChapterAnchorsJson(spineIdx: Int): String {
        val toc = book.effectiveToc()
        val arr = JSONArray()
        for ((idx, entry) in toc.withIndex()) {
            if (entry.spineIndex == spineIdx) {
                arr.put(
                    JSONObject().apply {
                        put("tocIndex", idx)
                        put("anchor", entry.anchor.orEmpty())
                    }
                )
            }
        }
        return arr.toString()
    }

    private fun findDefaultTocIndexForSpine(spineIdx: Int): Int {
        val toc = book.effectiveToc()
        val exact = toc.indexOfFirst { it.spineIndex == spineIdx }
        if (exact >= 0) return exact
        val prev = toc.indexOfLast { it.spineIndex <= spineIdx }
        return prev.coerceAtLeast(0)
    }

    private fun goToNextPage() {
        if (controlsVisible) {
            setControlsVisible(false)
            return
        }
        binding.webView.evaluateJavascript("window.PergamenReader && window.PergamenReader.nextPage();", null)
    }

    private fun goToPreviousPage() {
        if (controlsVisible) {
            setControlsVisible(false)
            return
        }
        binding.webView.evaluateJavascript("window.PergamenReader && window.PergamenReader.prevPage();", null)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                goToNextPage()
                true
            }
            KeyEvent.KEYCODE_VOLUME_UP -> {
                goToPreviousPage()
                true
            }
            KeyEvent.KEYCODE_BACK -> {
                if (pinchPanelVisible) {
                    setPinchPanelVisible(false)
                    true
                } else {
                    super.onKeyDown(keyCode, event)
                }
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        val vis = if (visible) View.VISIBLE else View.GONE
        binding.topBar.visibility = vis
        binding.bottomBar.visibility = vis

        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (visible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun showTocBottomSheet() {
        val tocList = book.effectiveToc()
        if (tocList.isEmpty()) return

        tocDialog?.dismiss()
        val dialog = BottomSheetDialog(this)
        val sheetView = layoutInflater.inflate(R.layout.bottom_sheet_toc, null)
        dialog.setContentView(sheetView)

        val dark = settings.darkMode
        val density = resources.displayMetrics.density
        val surfaceColor = if (dark) Color.parseColor(DarkPergamenPalette.SURFACE_HEX) else 0xFFFAF3E4.toInt()
        val borderColor = if (dark) Color.parseColor(DarkPergamenPalette.BORDER_HEX) else getColor(R.color.parchment_border)
        val primaryText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_HEX) else getColor(R.color.ink_primary)
        val secondaryText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_SECONDARY_HEX) else getColor(R.color.ink_secondary)

        val sheetRoot = sheetView.findViewById<View>(R.id.tocSheetRoot)
        sheetRoot.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(
                24f * density, 24f * density,
                24f * density, 24f * density,
                0f, 0f,
                0f, 0f
            )
            setColor(surfaceColor)
        }

        val handleView = sheetView.findViewById<View>(R.id.tocHandle)
        handleView.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 4f * density
            setColor(if (dark) Color.parseColor(DarkPergamenPalette.TEXT_MUTED_HEX) else 0xFFC5B69B.toInt())
        }

        sheetView.findViewById<TextView>(R.id.tvTocSheetTitle).setTextColor(primaryText)
        val subtitleView = sheetView.findViewById<TextView>(R.id.tvTocSheetSubtitle)
        subtitleView.setTextColor(secondaryText)
        subtitleView.text = "Obsah knihy • ${tocList.size} kapitol"
        sheetView.findViewById<View>(R.id.tocHeaderDivider).setBackgroundColor(borderColor)

        val rvToc = sheetView.findViewById<RecyclerView>(R.id.rvToc)
        val layoutManager = LinearLayoutManager(this)
        rvToc.layoutManager = layoutManager
        rvToc.adapter = TocAdapter(
            items = tocList,
            activeIndex = activeTocIndex.coerceIn(0, tocList.lastIndex),
            darkMode = dark,
            onSelect = { selectedIdx, entry ->
                activeTocIndex = selectedIdx
                dialog.dismiss()
                setControlsVisible(false)
                loadChapter(
                    index = entry.spineIndex,
                    targetPage = 0,
                    openAtLastPage = false,
                    targetAnchor = entry.anchor
                )
            }
        )

        rvToc.post {
            layoutManager.scrollToPositionWithOffset((activeTocIndex - 1).coerceAtLeast(0), (24 * density).toInt())
        }

        dialog.setOnShowListener {
            val bottomSheet = dialog.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            if (bottomSheet != null) {
                bottomSheet.setBackgroundColor(Color.TRANSPARENT)
                val behavior = BottomSheetBehavior.from(bottomSheet)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }

        tocDialog = dialog
        dialog.show()
    }

    private fun updatePageUi(page: Int, total: Int, resolvedTocIndex: Int) {
        currentPage = page.coerceAtLeast(0)
        totalPages = total.coerceAtLeast(1)

        if (resolvedTocIndex >= 0 && resolvedTocIndex < book.effectiveToc().size) {
            activeTocIndex = resolvedTocIndex
            val activeTitle = book.effectiveToc()[resolvedTocIndex].title
            binding.tvTopChapterTitle.text = activeTitle
            binding.tvFooterChapter.text = activeTitle
        }

        book = book.copy(
            currentChapterIndex = currentChapterIndex,
            currentPageInChapter = currentPage,
            totalPagesInChapter = totalPages
        )

        val percent = book.overallProgressPercent()
        binding.tvFooterPage.text = "Str. ${currentPage + 1} / $totalPages  •  $percent %"
        binding.tvSeekLabel.text = "${currentPage + 1} / $totalPages"

        suppressSeekCallback = true
        binding.seekPage.max = (totalPages - 1).coerceAtLeast(0)
        binding.seekPage.progress = currentPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        suppressSeekCallback = false

        persistPosition()
    }

    private fun persistPosition() {
        repository.updateReadingProgress(
            bookId = book.id,
            chapterIndex = currentChapterIndex,
            pageInChapter = currentPage,
            totalPagesInChapter = totalPages
        )
    }

    private fun extractBodyHtml(rawHtml: String): String {
        val bodyRegex = Regex("<body[^>]*>(.*?)</body>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val match = bodyRegex.find(rawHtml)
        val inner = match?.groupValues?.get(1) ?: rawHtml
        return inner
            .replace(Regex("<script[^>]*>.*?</script>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")
            .replace(Regex("<style[^>]*>.*?</style>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")
    }

    private fun buildReaderHtml(
        bodyHtml: String,
        fontSizePx: Int,
        darkMode: Boolean,
        paperTheme: PaperTheme
    ): String {
        val bgHex = if (darkMode) DarkPergamenPalette.BG_HEX else paperTheme.bgHex
        val textHex = if (darkMode) DarkPergamenPalette.TEXT_HEX else "#161310"
        val headingHex = if (darkMode) DarkPergamenPalette.TEXT_HEX else "#120E0B"
        val linkHex = if (darkMode) DarkPergamenPalette.ACCENT_HEX else "#4A1C26"
        val borderHex = if (darkMode) DarkPergamenPalette.BORDER_HEX else "#C5B293"
        val bodyClass = if (darkMode) "dark-mode" else ""

        return """
<!DOCTYPE html>
<html lang="cs">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
<style>
    :root {
        --paper-bg: $bgHex;
        --ink-color: $textHex;
        --heading-color: $headingHex;
        --link-color: $linkHex;
        --border-color: $borderHex;
        --font-size: ${fontSizePx}px;
    }

    * {
        box-sizing: border-box;
        -webkit-tap-highlight-color: transparent;
        -webkit-user-select: none;
        user-select: none;
    }

    html, body {
        margin: 0;
        padding: 0;
        width: 100vw;
        height: 100vh;
        overflow: hidden;
        background-color: var(--paper-bg);
        background-image:
            radial-gradient(ellipse at center, rgba(255,250,240,0.35) 0%, rgba(160,130,85,0.14) 100%),
            repeating-linear-gradient(0deg, rgba(120,95,60,0.018) 0px, rgba(120,95,60,0.018) 1px, transparent 1px, transparent 4px);
        color: var(--ink-color);
        font-family: Georgia, "Noto Serif", "Times New Roman", serif;
    }

    body.dark-mode {
        background-image:
            radial-gradient(ellipse at center, rgba(255,235,205,0.03) 0%, rgba(0,0,0,0.22) 100%),
            repeating-linear-gradient(0deg, rgba(223,211,193,0.012) 0px, rgba(223,211,193,0.012) 1px, transparent 1px, transparent 4px);
    }

    #viewport {
        position: fixed;
        inset: 0;
        width: 100vw;
        height: 100vh;
        overflow: hidden;
    }

    #columns {
        height: calc(100vh - 68px);
        margin-top: 28px;
        margin-bottom: 40px;
        padding-left: 24px;
        padding-right: 24px;
        column-width: calc(100vw - 48px);
        column-gap: 48px;
        column-fill: auto;
        font-size: var(--font-size);
        line-height: 1.62;
        text-align: justify;
        hyphens: auto;
        -webkit-hyphens: auto;
        word-wrap: break-word;
        transition: transform 0.14s ease-out;
        will-change: transform;
    }

    #columns, #columns p, #columns div, #columns span, #columns li, #columns blockquote, #columns td, #columns th {
        color: var(--ink-color) !important;
        background: transparent !important;
        font-family: Georgia, "Noto Serif", "Times New Roman", serif !important;
    }

    #columns p {
        margin: 0 0 0.72em 0;
        text-indent: 1.25em;
        orphans: 2;
        widows: 2;
    }

    #columns h1, #columns h2, #columns h3, #columns h4 {
        color: var(--heading-color) !important;
        text-align: left;
        line-height: 1.3;
        margin: 0.4em 0 0.7em 0;
        break-after: avoid;
        page-break-after: avoid;
    }

    #columns h1 { font-size: 1.45em; }
    #columns h2 { font-size: 1.25em; }
    #columns h3 { font-size: 1.12em; }

    #columns a {
        color: var(--link-color) !important;
        text-decoration: none;
    }

    #columns blockquote {
        margin: 0.8em 0 0.8em 1.2em;
        padding-left: 0.9em;
        border-left: 2px solid var(--border-color);
        font-style: italic;
    }

    #columns img, #columns svg {
        max-width: 100% !important;
        max-height: calc(100vh - 110px) !important;
        width: auto !important;
        height: auto !important;
        display: block;
        margin: 0.8em auto;
        break-inside: avoid;
        page-break-inside: avoid;
    }

    #columns hr {
        border: none;
        border-top: 1px solid var(--border-color);
        margin: 1.2em 25%;
    }
</style>
</head>
<body class="$bodyClass">
<div id="viewport">
    <div id="columns">
        $bodyHtml
        <span id="pergamen-end-marker" style="display:inline-block;width:1px;height:1px;"></span>
    </div>
</div>
<script>
(function() {
    var currentPage = 0;
    var totalPages = 1;
    var chapterAnchors = [];
    var anchorPages = [];

    function pageWidth() {
        return Math.max(window.innerWidth || document.documentElement.clientWidth || 360, 1);
    }

    function findAnchorElement(anchorId) {
        if (!anchorId) return null;
        var el = document.getElementById(anchorId);
        if (el) return el;
        try {
            return document.querySelector('[name="' + anchorId.replace(/"/g, '\\"') + '"]');
        } catch (e) {
            return null;
        }
    }

    function measurePages() {
        var cols = document.getElementById('columns');
        var marker = document.getElementById('pergamen-end-marker');
        var w = pageWidth();

        var prevTransition = cols.style.transition;
        cols.style.transition = 'none';
        cols.style.transform = 'translate3d(0px, 0px, 0px)';

        var colsRect = cols.getBoundingClientRect();
        var scrollPages = Math.max(1, Math.round(cols.scrollWidth / w));
        var markerPages = 1;
        if (marker) {
            var markerRect = marker.getBoundingClientRect();
            var relLeft = markerRect.left - colsRect.left;
            if (relLeft >= 0) {
                markerPages = Math.floor(relLeft / w) + 1;
            }
        }
        totalPages = Math.max(1, Math.max(markerPages, scrollPages));
        if (marker && markerPages >= 1 && scrollPages > markerPages) {
            totalPages = markerPages;
        }

        // Measure page indices for all TOC anchors in this spine file
        anchorPages = [];
        for (var i = 0; i < chapterAnchors.length; i++) {
            var item = chapterAnchors[i];
            var pIdx = 0;
            if (item.anchor) {
                var el = findAnchorElement(item.anchor);
                if (el) {
                    var elRect = el.getBoundingClientRect();
                    var elLeft = elRect.left - colsRect.left;
                    if (elLeft >= 0) {
                        pIdx = Math.max(0, Math.min(Math.floor(elLeft / w), totalPages - 1));
                    }
                }
            }
            anchorPages.push({ tocIndex: item.tocIndex, anchor: item.anchor, page: pIdx });
        }

        cols.style.transform = 'translate3d(' + (-currentPage * w) + 'px, 0px, 0px)';
        void cols.offsetWidth;
        cols.style.transition = prevTransition || 'transform 0.14s ease-out';
    }

    function resolveActiveTocIndex() {
        if (!anchorPages || anchorPages.length === 0) return -1;
        var active = anchorPages[0].tocIndex;
        for (var i = 0; i < anchorPages.length; i++) {
            if (anchorPages[i].page <= currentPage) {
                active = anchorPages[i].tocIndex;
            }
        }
        return active;
    }

    function applyTransform(animate) {
        var cols = document.getElementById('columns');
        var w = pageWidth();
        if (!animate) {
            cols.style.transition = 'none';
        }
        cols.style.transform = 'translate3d(' + (-currentPage * w) + 'px, 0px, 0px)';
        if (!animate) {
            void cols.offsetWidth;
            cols.style.transition = 'transform 0.14s ease-out';
        }
        if (window.AndroidBridge) {
            window.AndroidBridge.onPageChanged(currentPage, totalPages, resolveActiveTocIndex());
        }
    }

    window.PergamenReader = {
        init: function(targetPage, targetAnchor, anchorsList) {
            chapterAnchors = Array.isArray(anchorsList) ? anchorsList : [];
            measurePages();
            if (targetAnchor) {
                var matched = null;
                for (var i = 0; i < anchorPages.length; i++) {
                    if (anchorPages[i].anchor === targetAnchor) {
                        matched = anchorPages[i];
                        break;
                    }
                }
                if (matched) {
                    currentPage = matched.page;
                } else {
                    var el = findAnchorElement(targetAnchor);
                    if (el) {
                        var cols = document.getElementById('columns');
                        var w = pageWidth();
                        cols.style.transition = 'none';
                        cols.style.transform = 'translate3d(0px, 0px, 0px)';
                        var relLeft = el.getBoundingClientRect().left - cols.getBoundingClientRect().left;
                        currentPage = Math.max(0, Math.min(Math.floor(relLeft / w), totalPages - 1));
                    } else {
                        currentPage = 0;
                    }
                }
            } else if (targetPage < 0) {
                currentPage = Math.max(0, totalPages - 1);
            } else {
                currentPage = Math.max(0, Math.min(targetPage, totalPages - 1));
            }
            applyTransform(false);

            var imgs = document.querySelectorAll('img');
            imgs.forEach(function(img) {
                if (!img.complete) {
                    img.addEventListener('load', function() {
                        var ratio = totalPages > 1 ? currentPage / (totalPages - 1) : 0;
                        measurePages();
                        currentPage = Math.max(0, Math.min(Math.round(ratio * (totalPages - 1)), totalPages - 1));
                        applyTransform(false);
                    });
                }
            });
        },
        nextPage: function() {
            if (currentPage < totalPages - 1) {
                currentPage++;
                applyTransform(true);
            } else if (window.AndroidBridge) {
                window.AndroidBridge.onRequestNextChapter();
            }
        },
        prevPage: function() {
            if (currentPage > 0) {
                currentPage--;
                applyTransform(true);
            } else if (window.AndroidBridge) {
                window.AndroidBridge.onRequestPreviousChapter();
            }
        },
        goToPage: function(pageIdx) {
            currentPage = Math.max(0, Math.min(pageIdx, totalPages - 1));
            applyTransform(false);
        },
        setFontSize: function(px) {
            var ratio = totalPages > 1 ? currentPage / (totalPages - 1) : 0;
            document.documentElement.style.setProperty('--font-size', px + 'px');
            setTimeout(function() {
                measurePages();
                currentPage = Math.max(0, Math.min(Math.round(ratio * (totalPages - 1)), totalPages - 1));
                applyTransform(false);
            }, 40);
        },
        setTheme: function(bgHex, textHex, headingHex, linkHex, borderHex, isDark) {
            var root = document.documentElement;
            root.style.setProperty('--paper-bg', bgHex);
            root.style.setProperty('--ink-color', textHex);
            root.style.setProperty('--heading-color', headingHex);
            root.style.setProperty('--link-color', linkHex);
            root.style.setProperty('--border-color', borderHex);
            if (isDark) {
                document.body.classList.add('dark-mode');
            } else {
                document.body.classList.remove('dark-mode');
            }
        }
    };

    window.addEventListener('resize', function() {
        var ratio = totalPages > 1 ? currentPage / (totalPages - 1) : 0;
        measurePages();
        currentPage = Math.max(0, Math.min(Math.round(ratio * (totalPages - 1)), totalPages - 1));
        applyTransform(false);
    });
})();
</script>
</body>
</html>
        """.trimIndent()
    }

    private inner class TocAdapter(
        private val items: List<TocEntry>,
        private val activeIndex: Int,
        private val darkMode: Boolean,
        private val onSelect: (Int, TocEntry) -> Unit
    ) : RecyclerView.Adapter<TocAdapter.TocViewHolder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TocViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_toc, parent, false)
            return TocViewHolder(view)
        }

        override fun onBindViewHolder(holder: TocViewHolder, position: Int) {
            holder.bind(position, items[position])
        }

        override fun getItemCount(): Int = items.size

        inner class TocViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val card: View = itemView.findViewById(R.id.tocItemCard)
            private val tvTitle: TextView = itemView.findViewById(R.id.tvTocTitle)
            private val tvBadge: TextView = itemView.findViewById(R.id.tvTocBadge)
            private val tvPercent: TextView = itemView.findViewById(R.id.tvTocPercent)
            private val divider: View = itemView.findViewById(R.id.tocItemDivider)

            fun bind(position: Int, entry: TocEntry) {
                val isActive = position == activeIndex
                val density = itemView.resources.displayMetrics.density
                val extraIndent = (entry.level * 16 * density).toInt()
                val basePadH = (14 * density).toInt()
                val basePadV = (12 * density).toInt()
                card.setPadding(basePadH + extraIndent, basePadV, basePadH, basePadV)

                val prefix = if (entry.level > 0) "◦ " else "• "
                tvTitle.text = "$prefix${entry.title}"
                tvPercent.text = "${entry.startPercent} %"

                if (isActive) {
                    card.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 12f * density
                        if (darkMode) {
                            setColor(0xFF4A2E1B.toInt())
                            setStroke((1.2f * density).toInt().coerceAtLeast(1), Color.parseColor(DarkPergamenPalette.ACCENT_HEX))
                        } else {
                            setColor(0xFF683E23.toInt())
                        }
                    }
                    tvTitle.setTextColor(0xFFF6EED9.toInt())
                    tvPercent.setTextColor(0xFFE5D4B6.toInt())
                    tvBadge.setTextColor(if (darkMode) Color.parseColor(DarkPergamenPalette.ACCENT_HEX) else 0xFFE5C992.toInt())
                    tvBadge.visibility = View.VISIBLE
                    divider.visibility = View.GONE
                } else {
                    card.background = null
                    tvTitle.setTextColor(
                        if (darkMode) Color.parseColor(DarkPergamenPalette.TEXT_HEX) else 0xFF1A1612.toInt()
                    )
                    tvPercent.setTextColor(
                        if (darkMode) Color.parseColor(DarkPergamenPalette.TEXT_MUTED_HEX) else 0xFF877865.toInt()
                    )
                    tvBadge.visibility = View.GONE
                    divider.visibility = View.VISIBLE
                    divider.setBackgroundColor(
                        if (darkMode) Color.parseColor(DarkPergamenPalette.BORDER_HEX) else 0xFFDDD0B6.toInt()
                    )
                }

                itemView.setOnClickListener { onSelect(position, entry) }
            }
        }
    }

    inner class ReaderJsBridge {
        @JavascriptInterface
        fun onPageChanged(page: Int, total: Int, resolvedTocIndex: Int) {
            runOnUiThread {
                updatePageUi(page, total, resolvedTocIndex)
            }
        }

        @JavascriptInterface
        fun onRequestNextChapter() {
            runOnUiThread {
                if (currentChapterIndex < book.chapters.lastIndex) {
                    loadChapter(currentChapterIndex + 1, targetPage = 0, openAtLastPage = false, targetAnchor = null)
                } else {
                    Toast.makeText(this@ReaderActivity, "Konec knihy", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun onRequestPreviousChapter() {
            runOnUiThread {
                if (currentChapterIndex > 0) {
                    loadChapter(currentChapterIndex - 1, targetPage = 0, openAtLastPage = true, targetAnchor = null)
                }
            }
        }
    }
}
