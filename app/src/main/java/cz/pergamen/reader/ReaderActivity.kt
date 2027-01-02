package cz.pergamen.reader

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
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
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.NumberPicker
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import cz.pergamen.reader.data.BookItem
import cz.pergamen.reader.data.ChapterInfo
import cz.pergamen.reader.data.DarkPergamenPalette
import cz.pergamen.reader.data.GestureDefaults
import cz.pergamen.reader.data.GestureInput
import cz.pergamen.reader.data.LibraryRepository
import cz.pergamen.reader.data.PaperTheme
import cz.pergamen.reader.data.ReaderAction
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
        const val EXTRA_TUTORIAL_MODE = "extra_tutorial_mode"
        private const val KEEP_SCREEN_ON_TIMEOUT_MS = 15L * 60L * 1000L
    }

    private data class TutorialStep(
        val action: ReaderAction,
        val primaryInput: GestureInput,
        val allInputs: List<GestureInput>
    )

    private lateinit var binding: ActivityReaderBinding
    private lateinit var repository: LibraryRepository
    private lateinit var book: BookItem
    private lateinit var settings: ReaderSettings
    private lateinit var shakeDetector: ShakeDetector
    private var gestureMap: Map<GestureInput, ReaderAction> = GestureDefaults.MAP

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

    private val clearKeepScreenOnRunnable = Runnable {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private var tutorialAdvanceRunnable: Runnable? = null

    private var tutorialMode = false
    private var tutorialSteps: List<TutorialStep> = emptyList()
    private var tutorialStepIndex = 0
    private var tutorialStepCompleted = false
    private var tutorialShowingFinal = false
    private var pendingDialogTutorialAction: ReaderAction? = null

    private var currentChapterIndex = 0
    private var currentPage = 0
    private var totalPages = 1
    private var activeTocIndex = 0
    private var pinchPanelVisible = false
    private var pendingTargetPage = 0
    private var pendingOpenAtLastPage = false
    private var pendingTargetAnchor: String? = null
    private var lastMultiTouchTime = 0L
    private var tocDialog: BottomSheetDialog? = null
    private var jumpDialog: AlertDialog? = null

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReaderBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = LibraryRepository(this)
        settings = repository.getReaderSettings()
        gestureMap = repository.getGestureMap()
        tutorialMode = intent.getBooleanExtra(EXTRA_TUTORIAL_MODE, false)

        if (tutorialMode) {
            book = createTutorialBook()
            currentChapterIndex = 0
            currentPage = 0
            totalPages = 1
            activeTocIndex = 0
        } else {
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
        }

        setupWebView()
        setupPinchPanel()
        setupShakeDetector()
        if (tutorialMode) {
            setupTutorial()
        }
        applyReaderTheme(syncWebView = false)
        enterImmersiveMode()

        loadChapter(
            index = currentChapterIndex,
            targetPage = currentPage,
            openAtLastPage = false,
            targetAnchor = null
        )
    }

    override fun onResume() {
        super.onResume()
        gestureMap = repository.getGestureMap()
        enterImmersiveMode()
        if (isShakeMapped()) {
            shakeDetector.start()
        } else {
            shakeDetector.stop()
        }
        resetKeepScreenOnTimer()
    }

    override fun onPause() {
        super.onPause()
        shakeDetector.stop()
        stopKeepScreenOnTimer()
        persistPosition()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(hideBannerRunnable)
        tutorialAdvanceRunnable?.let { uiHandler.removeCallbacks(it) }
        stopKeepScreenOnTimer()
        binding.gestureAnimView.stopAnimation()
        tocDialog?.dismiss()
        jumpDialog?.dismiss()
        super.onDestroy()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        resetKeepScreenOnTimer()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enterImmersiveMode()
        }
    }

    private fun isShakeMapped(): Boolean {
        return (gestureMap[GestureInput.SHAKE] ?: ReaderAction.NONE) != ReaderAction.NONE
    }

    private fun resetKeepScreenOnTimer() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        uiHandler.removeCallbacks(clearKeepScreenOnRunnable)
        uiHandler.postDelayed(clearKeepScreenOnRunnable, KEEP_SCREEN_ON_TIMEOUT_MS)
    }

    private fun stopKeepScreenOnTimer() {
        uiHandler.removeCallbacks(clearKeepScreenOnRunnable)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun enterImmersiveMode() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    // ---------------------------------------------------------
    // Dynamic Gesture Mapping Dispatch
    // ---------------------------------------------------------

    private fun dispatchInput(input: GestureInput): Boolean {
        val action = gestureMap[input] ?: ReaderAction.NONE
        if (action == ReaderAction.NONE) return false
        executeAction(action)
        return true
    }

    private fun executeAction(action: ReaderAction) {
        when (action) {
            ReaderAction.NONE -> return
            ReaderAction.NEXT_PAGE -> {
                goToNextPage()
                notifyTutorialActionTriggered(action)
            }
            ReaderAction.PREV_PAGE -> {
                goToPreviousPage()
                notifyTutorialActionTriggered(action)
            }
            ReaderAction.FONT_PANEL -> {
                setPinchPanelVisible(!pinchPanelVisible)
                binding.root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                if (pinchPanelVisible) {
                    notifyTutorialActionTriggered(action)
                }
            }
            ReaderAction.TOC -> {
                if (tutorialMode && isCurrentTutorialAction(action) && !tutorialStepCompleted) {
                    pendingDialogTutorialAction = action
                }
                showTocBottomSheet()
            }
            ReaderAction.JUMP_DIALOG -> {
                if (tutorialMode && isCurrentTutorialAction(action) && !tutorialStepCompleted) {
                    pendingDialogTutorialAction = action
                }
                showJumpPageDialog()
            }
            ReaderAction.TOGGLE_DARK_MODE -> {
                toggleDarkMode()
                notifyTutorialActionTriggered(action)
            }
            ReaderAction.NEXT_CHAPTER -> {
                if (currentChapterIndex < book.chapters.lastIndex) {
                    loadChapter(currentChapterIndex + 1, targetPage = 0, openAtLastPage = false, targetAnchor = null)
                } else {
                    Toast.makeText(this, "Jsi v poslední kapitole", Toast.LENGTH_SHORT).show()
                }
                notifyTutorialActionTriggered(action)
            }
            ReaderAction.PREV_CHAPTER -> {
                if (currentChapterIndex > 0) {
                    loadChapter(currentChapterIndex - 1, targetPage = 0, openAtLastPage = false, targetAnchor = null)
                } else {
                    Toast.makeText(this, "Jsi v první kapitole", Toast.LENGTH_SHORT).show()
                }
                notifyTutorialActionTriggered(action)
            }
        }
    }

    // ---------------------------------------------------------
    // Interactive Game-Style Tutorial (respects custom GestureMap)
    // ---------------------------------------------------------

    private fun setupTutorial() {
        tutorialSteps = buildDynamicTutorialSteps()
        tutorialStepIndex = 0
        tutorialStepCompleted = false
        tutorialShowingFinal = false

        binding.tutorialCard.visibility = View.VISIBLE

        binding.btnTutorialClose.setOnClickListener {
            finish()
        }

        binding.btnTutorialSkip.setOnClickListener {
            advanceTutorialStep()
        }

        binding.btnTutorialPrimary.setOnClickListener {
            if (tutorialShowingFinal) {
                finish()
            } else {
                if (pinchPanelVisible) {
                    setPinchPanelVisible(false)
                }
                advanceTutorialStep()
            }
        }

        renderCurrentTutorialStep()
    }

    private fun buildDynamicTutorialSteps(): List<TutorialStep> {
        val steps = mutableListOf<TutorialStep>()
        for (action in GestureDefaults.TUTORIAL_ACTION_ORDER) {
            val mappedInputs = GestureInput.entries.filter { gestureMap[it] == action }
            if (mappedInputs.isEmpty()) continue
            val primary = mappedInputs.firstOrNull { it.isTouchGesture } ?: mappedInputs.first()
            steps.add(TutorialStep(action = action, primaryInput = primary, allInputs = mappedInputs))
        }
        return steps
    }

    private fun isCurrentTutorialAction(action: ReaderAction): Boolean {
        if (!tutorialMode || tutorialShowingFinal) return false
        val step = tutorialSteps.getOrNull(tutorialStepIndex) ?: return false
        return step.action == action
    }

    private fun renderCurrentTutorialStep() {
        tutorialAdvanceRunnable?.let { uiHandler.removeCallbacks(it) }
        tutorialAdvanceRunnable = null
        tutorialStepCompleted = false
        pendingDialogTutorialAction = null

        if (tutorialStepIndex >= tutorialSteps.size) {
            renderFinalTutorialCard()
            return
        }

        tutorialShowingFinal = false
        val step = tutorialSteps[tutorialStepIndex]

        // Ensure there's a previous page to turn back to if user skipped NEXT_PAGE
        if (step.action == ReaderAction.PREV_PAGE && currentPage == 0 && totalPages > 1) {
            binding.webView.evaluateJavascript("window.PergamenReader && window.PergamenReader.goToPage(1);", null)
        }

        binding.tvTutorialStepBadge.text = "TUTORIÁL • KROK ${tutorialStepIndex + 1} / ${tutorialSteps.size}"
        binding.btnTutorialSkip.visibility = View.VISIBLE
        binding.btnTutorialPrimary.visibility = View.GONE
        binding.tvTutorialSecretHint.visibility = View.GONE
        binding.gestureAnimView.visibility = View.VISIBLE
        binding.gestureAnimView.setGesture(step.primaryInput)

        binding.tvTutorialTitle.text = step.action.tutorialTitle
        val extras = step.allInputs.filter { it != step.primaryInput }
        val promptText = if (extras.isEmpty()) {
            "${step.primaryInput.imperativePrompt}."
        } else {
            val altList = extras.joinToString(", ") { it.shortPhrase }
            "${step.primaryInput.imperativePrompt} (funguje i $altList)."
        }
        binding.tvTutorialPrompt.text = promptText
        styleTutorialCard(celebrating = false)
    }

    private fun notifyTutorialActionTriggered(action: ReaderAction) {
        if (!tutorialMode || tutorialShowingFinal || tutorialStepCompleted) return
        val step = tutorialSteps.getOrNull(tutorialStepIndex) ?: return
        if (step.action != action) return

        tutorialStepCompleted = true
        binding.root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        binding.tvTutorialTitle.text = "✓  Splněno!"
        binding.tvTutorialPrompt.text = step.action.tutorialSuccessMessage
        binding.btnTutorialSkip.visibility = View.GONE
        styleTutorialCard(celebrating = true)

        if (action == ReaderAction.FONT_PANEL) {
            // Let the user experiment with −, +, and long-press ✓ freely before moving on
            binding.btnTutorialPrimary.text = getString(R.string.tutorial_next)
            binding.btnTutorialPrimary.visibility = View.VISIBLE
        } else {
            val nextRun = Runnable { advanceTutorialStep() }
            tutorialAdvanceRunnable = nextRun
            uiHandler.postDelayed(nextRun, 1550L)
        }
    }

    private fun onTutorialDialogClosed() {
        val pending = pendingDialogTutorialAction ?: return
        pendingDialogTutorialAction = null
        notifyTutorialActionTriggered(pending)
    }

    private fun advanceTutorialStep() {
        tutorialAdvanceRunnable?.let { uiHandler.removeCallbacks(it) }
        tutorialAdvanceRunnable = null
        if (pinchPanelVisible) {
            setPinchPanelVisible(false)
        }
        tutorialStepIndex++
        renderCurrentTutorialStep()
    }

    private fun renderFinalTutorialCard() {
        tutorialShowingFinal = true
        binding.gestureAnimView.stopAnimation()
        binding.gestureAnimView.visibility = View.GONE
        binding.btnTutorialSkip.visibility = View.GONE

        binding.tvTutorialStepBadge.text = "TUTORIÁL DOKONČEN"
        binding.tvTutorialTitle.text = getString(R.string.tutorial_finish_title)
        binding.tvTutorialPrompt.text = if (tutorialSteps.isEmpty()) {
            getString(R.string.tutorial_no_gestures_body)
        } else {
            getString(R.string.tutorial_finish_body)
        }
        binding.tvTutorialSecretHint.visibility = View.VISIBLE
        binding.btnTutorialPrimary.text = getString(R.string.tutorial_finish)
        binding.btnTutorialPrimary.visibility = View.VISIBLE
        styleTutorialCard(celebrating = true)
    }

    private fun styleTutorialCard(celebrating: Boolean) {
        val dark = settings.darkMode
        val density = resources.displayMetrics.density
        val surfaceColor = if (dark) Color.parseColor(DarkPergamenPalette.SURFACE_HEX) else 0xFFFCF6EA.toInt()
        val borderColor = when {
            celebrating && dark -> Color.parseColor(DarkPergamenPalette.ACCENT_HEX)
            celebrating -> getColor(R.color.accent_burgundy)
            dark -> Color.parseColor(DarkPergamenPalette.BORDER_HEX)
            else -> getColor(R.color.parchment_border)
        }
        val primaryText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_HEX) else getColor(R.color.ink_primary)
        val secondaryText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_SECONDARY_HEX) else getColor(R.color.ink_secondary)
        val accentColor = if (dark) Color.parseColor(DarkPergamenPalette.ACCENT_HEX) else getColor(R.color.accent_burgundy)
        val onAccent = if (dark) Color.parseColor(DarkPergamenPalette.BG_HEX) else getColor(R.color.white)
        val hintBg = if (dark) Color.parseColor(DarkPergamenPalette.BG_HEX) else 0xFFF2E6CE.toInt()

        binding.tutorialCard.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 18f * density
            setColor(surfaceColor)
            val strokePx = ((if (celebrating) 2f else 1.2f) * density).toInt().coerceAtLeast(1)
            setStroke(strokePx, borderColor)
        }

        binding.tvTutorialStepBadge.setTextColor(accentColor)
        binding.tvTutorialTitle.setTextColor(if (celebrating) accentColor else primaryText)
        binding.tvTutorialPrompt.setTextColor(if (celebrating) primaryText else secondaryText)
        binding.btnTutorialSkip.setTextColor(secondaryText)
        binding.btnTutorialClose.setTextColor(secondaryText)

        binding.tvTutorialSecretHint.setTextColor(primaryText)
        binding.tvTutorialSecretHint.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * density
            setColor(hintBg)
            setStroke((1f * density).toInt().coerceAtLeast(1), accentColor)
        }

        binding.btnTutorialPrimary.setTextColor(onAccent)
        binding.btnTutorialPrimary.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * density
            setColor(accentColor)
        }

        binding.gestureAnimView.setTheme(dark)
    }

    private fun createTutorialBook(): BookItem {
        val chapters = listOf(
            ChapterInfo("Kapitola I — O tichém čtení", "tutorial_1"),
            ChapterInfo("Kapitola II — Kouzlo pergamenu", "tutorial_2")
        )
        val toc = listOf(
            TocEntry("Kapitola I — O tichém čtení", spineIndex = 0, anchor = null, level = 0, startPercent = 0),
            TocEntry("Jak funguje přibití řádku", spineIndex = 0, anchor = "tut-pin", level = 1, startPercent = 25),
            TocEntry("Kapitola II — Kouzlo pergamenu", spineIndex = 1, anchor = null, level = 0, startPercent = 55)
        )
        return BookItem(
            id = "__tutorial__",
            title = "Průvodce Pergamenem",
            author = "Pergamen",
            extractedDir = "",
            coverPath = null,
            chapters = chapters,
            tocItems = toc
        )
    }

    private fun tutorialChapterHtml(chapterIndex: Int): String {
        return if (chapterIndex == 0) {
            """
            <h1>Kapitola I — O tichém čtení</h1>
            <p>Vítej na cvičných stránkách Pergamenu. Tahle krátká knížka tu slouží jen pro tvůj trénink, takže nic nerozbiješ a tvoje vlastní knihovna zůstane přesně tak, jak jsi ji nechal.</p>
            <p>Když čteš papírovou knihu, kolem textu nesvítí žádné lišty, tlačítka ani vyskakovací ikony. Jen papír, písmena a ticho. Přesně podle téhle myšlenky vznikl i Pergamen — všechno ovládání se schovalo pod přirozená gesta, která za chvíli dostaneš do ruky.</p>
            <p>Listování probíhá klidným klepnutím k pravému nebo levému okraji obrazovky. Vodorovné přejetí prstem je v základu schválně vypnuté, aby se nehádalo se systémovým gestem Zpět v Androidu, když se chceš rychle vrátit do knihovny.</p>
            <h2 id="tut-pin">Jak funguje přibití řádku</h2>
            <p>Každý čtenář zná ten nepříjemný moment, kdy si v tramvaji nebo večer v posteli zvětší písmo a čtečka ho najednou vystřelí o dva odstavce jinam. Musíš pak očima lovit poslední větu, kterou jsi před vteřinou dočetl.</p>
            <p>Pergamen si při změně velikosti písma zapamatuje úplně první slovo na horním řádku aktuální stránky a přibije ho na začátek. Mění se jen to, kolik řádků se pod něj nově vejde nebo nevejde. Tvoje oči tak zůstanou na stejném místě.</p>
            <p>Kromě toho displej během čtení automaticky nezhasíná celých patnáct minut po každém tvém dotyku. A když u napínavé pasáže přece jen usneš, telefon po čtvrthodině sám šetrně zhasne a ušetří baterii.</p>
            <p>Teď klidně zkus úkol v horní kartě, nebo projdi další stránky téhle cvičné kapitoly. Na další straně čeká pokračování o temném pergamenu a rychlém skákání mezi kapitolami.</p>
            """.trimIndent()
        } else {
            """
            <h1>Kapitola II — Kouzlo pergamenu</h1>
            <p>Druhá kapitola je tu hlavně proto, aby sis mohl vyzkoušet přechod v rejstříku kapitol i skokový dialog. V každém EPUBu umí Pergamen číst nejen hlavní kapitoly, ale i vnořené podkapitoly a přesné HTML kotvy uvnitř textu.</p>
            <p>Když čteš pozdě večer, stačí jednoduchý pohyb a teplý pergamen se promění v tlumený noční režim bez ostré bílé záře. Poslední zvolený vzhled si čtečka uloží, takže při dalším otevření neoslní ani v úplné tmě.</p>
            <p>A co knihovna? Jakmile se do ní vrátíš, zkus někdy dlouze podržet prst na libovolné knize. Otevře se úprava názvu, autora i obálky — můžeš vložit vlastní obrázek z galerie nebo přepnout knihu na barevnou pergamenovou vazbu.</p>
            <p>Čtení by mělo být radost bez ladění desítek přepínačů. A kdybys přece jen někdy zatoužil si ovládání přeskládat přesně podle sebe, na konci tohoto průvodce tě čeká malé tajemství.</p>
            """.trimIndent()
        }
    }

    // ---------------------------------------------------------
    // Sensors, Theme, WebView, Dialogs
    // ---------------------------------------------------------

    private fun setupShakeDetector() {
        shakeDetector = ShakeDetector(this) {
            runOnUiThread {
                resetKeepScreenOnTimer()
                dispatchInput(GestureInput.SHAKE)
            }
        }
    }

    private fun toggleDarkMode() {
        settings = settings.copy(darkMode = !settings.darkMode)
        repository.saveReaderSettings(settings)
        applyReaderTheme(syncWebView = true)
        binding.root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        showModeBanner(settings.darkMode)
        if (tocDialog?.isShowing == true) {
            tocDialog?.dismiss()
            showTocBottomSheet()
        }
        if (jumpDialog?.isShowing == true) {
            jumpDialog?.dismiss()
            showJumpPageDialog()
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

        uiHandler.postDelayed(hideBannerRunnable, 2400L)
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
                        dispatchInput(GestureInput.PINCH)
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
                        if (tutorialMode && isCurrentTutorialAction(ReaderAction.FONT_PANEL) && tutorialStepCompleted) {
                            advanceTutorialStep()
                        }
                        return true
                    }
                    val width = binding.webView.width.coerceAtLeast(1)
                    val ratio = e.x / width.toFloat()
                    val input = when {
                        ratio < 0.30f -> GestureInput.TAP_LEFT
                        ratio > 0.70f -> GestureInput.TAP_RIGHT
                        else -> GestureInput.TAP_CENTER
                    }
                    dispatchInput(input)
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
                    if (abs(dx) > 100 && abs(dx) > abs(dy) * 1.4f) {
                        val input = if (dx < 0) GestureInput.SWIPE_LEFT else GestureInput.SWIPE_RIGHT
                        return dispatchInput(input)
                    }
                    if (abs(dy) > 100 && abs(dy) > abs(dx) * 1.4f) {
                        val input = if (dy < 0) GestureInput.SWIPE_UP else GestureInput.SWIPE_DOWN
                        return dispatchInput(input)
                    }
                    return false
                }
            }
        )

        binding.webView.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                resetKeepScreenOnTimer()
            }
            scaleDetector.onTouchEvent(event)
            if (event.pointerCount > 1) {
                lastMultiTouchTime = SystemClock.uptimeMillis()
            } else if (!scaleDetector.isInProgress && SystemClock.uptimeMillis() - lastMultiTouchTime > 260L) {
                gestureDetector.onTouchEvent(event)
            }
            true
        }
    }

    private fun setupPinchPanel() {
        updatePinchPanelLabel()

        binding.btnPinchMinus.setOnClickListener {
            resetKeepScreenOnTimer()
            updateFontSize(settings.fontSizePx - 1)
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }

        binding.btnPinchPlus.setOnClickListener {
            resetKeepScreenOnTimer()
            updateFontSize(settings.fontSizePx + 1)
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }

        binding.btnPinchConfirm.setOnClickListener {
            resetKeepScreenOnTimer()
            setPinchPanelVisible(false)
            if (tutorialMode && isCurrentTutorialAction(ReaderAction.FONT_PANEL) && tutorialStepCompleted) {
                advanceTutorialStep()
            }
        }

        binding.btnPinchConfirm.setOnLongClickListener {
            resetKeepScreenOnTimer()
            updateFontSize(ReaderSettings.DEFAULT_FONT_SIZE_PX)
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            Toast.makeText(this, R.string.font_reset_default, Toast.LENGTH_SHORT).show()
            true
        }
    }

    private fun setPinchPanelVisible(visible: Boolean) {
        pinchPanelVisible = visible
        if (visible) {
            updatePinchPanelLabel()
            binding.pinchPanel.visibility = View.VISIBLE
        } else {
            binding.pinchPanel.visibility = View.GONE
            binding.webView.evaluateJavascript(
                "window.PergamenReader && window.PergamenReader.endFontSession();",
                null
            )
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
        updatePinchPanelLabel()
        binding.webView.evaluateJavascript("window.PergamenReader && window.PergamenReader.setFontSize($clamped);", null)
    }

    private fun showJumpPageDialog() {
        val tocList = book.effectiveToc()
        if (tocList.isEmpty()) return

        jumpDialog?.dismiss()
        val dialogView = layoutInflater.inflate(R.layout.dialog_jump_page, null)
        val root = dialogView.findViewById<View>(R.id.jumpDialogRoot)
        val tvTitle = dialogView.findViewById<TextView>(R.id.tvJumpTitle)
        val tvChapterLabel = dialogView.findViewById<TextView>(R.id.tvJumpChapterLabel)
        val spinnerContainer = dialogView.findViewById<View>(R.id.spinnerContainer)
        val spinnerChapter = dialogView.findViewById<Spinner>(R.id.spinnerChapter)
        val tvChapterHint = dialogView.findViewById<TextView>(R.id.tvJumpChapterHint)
        val divider = dialogView.findViewById<View>(R.id.jumpDivider)
        val tvPageLabel = dialogView.findViewById<TextView>(R.id.tvJumpPageLabel)
        val npTargetPage = dialogView.findViewById<NumberPicker>(R.id.npTargetPage)
        val btnCancel = dialogView.findViewById<TextView>(R.id.btnJumpCancel)
        val btnGo = dialogView.findViewById<TextView>(R.id.btnJumpGo)

        val dark = settings.darkMode
        val density = resources.displayMetrics.density
        val surfaceColor = if (dark) Color.parseColor(DarkPergamenPalette.SURFACE_HEX) else 0xFFFAF3E4.toInt()
        val fieldBgColor = if (dark) Color.parseColor(DarkPergamenPalette.BG_HEX) else 0xFFF3E8D2.toInt()
        val borderColor = if (dark) Color.parseColor(DarkPergamenPalette.BORDER_HEX) else getColor(R.color.parchment_border)
        val primaryText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_HEX) else getColor(R.color.ink_primary)
        val secondaryText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_SECONDARY_HEX) else getColor(R.color.ink_secondary)
        val mutedText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_MUTED_HEX) else getColor(R.color.ink_muted)
        val accentColor = if (dark) Color.parseColor(DarkPergamenPalette.ACCENT_HEX) else getColor(R.color.accent_burgundy)
        val onAccentText = if (dark) Color.parseColor(DarkPergamenPalette.BG_HEX) else getColor(R.color.white)

        root.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20f * density
            setColor(surfaceColor)
            setStroke((1.2f * density).toInt().coerceAtLeast(1), borderColor)
        }

        spinnerContainer.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 10f * density
            setColor(fieldBgColor)
            setStroke((1f * density).toInt().coerceAtLeast(1), borderColor)
        }

        tvTitle.setTextColor(primaryText)
        tvChapterLabel.setTextColor(secondaryText)
        tvChapterHint.setTextColor(mutedText)
        divider.setBackgroundColor(borderColor)
        tvPageLabel.setTextColor(secondaryText)
        tvPageLabel.text = getString(R.string.jump_page_label, totalPages.coerceAtLeast(1))

        btnCancel.setTextColor(secondaryText)
        btnGo.setTextColor(onAccentText)
        btnGo.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * density
            setColor(accentColor)
        }

        val initialTocIndex = activeTocIndex.coerceIn(0, tocList.lastIndex)
        val chapterLabels = tocList.map { entry ->
            val indent = if (entry.level > 0) "  ◦ " else ""
            "$indent${entry.title}"
        }

        val spinnerAdapter = object : ArrayAdapter<String>(
            this,
            android.R.layout.simple_spinner_item,
            chapterLabels
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getView(position, convertView, parent) as TextView
                tv.setTextColor(primaryText)
                tv.textSize = 14f
                tv.maxLines = 1
                return tv
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getDropDownView(position, convertView, parent) as TextView
                tv.setTextColor(if (position == initialTocIndex) accentColor else primaryText)
                tv.setBackgroundColor(surfaceColor)
                tv.textSize = 14f
                val padH = (16 * density).toInt()
                val padV = (12 * density).toInt()
                tv.setPadding(padH, padV, padH, padV)
                return tv
            }
        }
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerChapter.adapter = spinnerAdapter
        spinnerChapter.setPopupBackgroundDrawable(ColorDrawable(surfaceColor))
        spinnerChapter.setSelection(initialTocIndex, false)

        val safeMaxPage = totalPages.coerceAtLeast(1)
        npTargetPage.minValue = 1
        npTargetPage.maxValue = safeMaxPage
        npTargetPage.value = (currentPage + 1).coerceIn(1, safeMaxPage)
        npTargetPage.wrapSelectorWheel = false
        styleNumberPicker(npTargetPage, primaryText)

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        fun commitPageJump() {
            npTargetPage.clearFocus()
            val chosenPageZeroBased = (npTargetPage.value - 1).coerceIn(0, safeMaxPage - 1)
            dialog.dismiss()
            binding.webView.evaluateJavascript(
                "window.PergamenReader && window.PergamenReader.goToPage($chosenPageZeroBased);",
                null
            )
        }

        for (i in 0 until npTargetPage.childCount) {
            val child = npTargetPage.getChildAt(i)
            if (child is EditText) {
                child.imeOptions = EditorInfo.IME_ACTION_DONE
                child.setOnEditorActionListener { _, actionId, _ ->
                    if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO) {
                        commitPageJump()
                        true
                    } else {
                        false
                    }
                }
            }
        }

        var spinnerReady = false
        spinnerChapter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (!spinnerReady) {
                    spinnerReady = true
                    return
                }
                if (position != initialTocIndex) {
                    val targetEntry = tocList[position]
                    activeTocIndex = position
                    dialog.dismiss()
                    loadChapter(
                        index = targetEntry.spineIndex,
                        targetPage = 0,
                        openAtLastPage = false,
                        targetAnchor = targetEntry.anchor
                    )
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnCancel.setOnClickListener { dialog.dismiss() }
        btnGo.setOnClickListener { commitPageJump() }

        dialog.setOnDismissListener {
            enterImmersiveMode()
            onTutorialDialogClosed()
        }

        jumpDialog = dialog
        dialog.show()
    }

    private fun styleNumberPicker(picker: NumberPicker, textColor: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            picker.textColor = textColor
        }
        for (i in 0 until picker.childCount) {
            val child = picker.getChildAt(i)
            if (child is EditText) {
                child.setTextColor(textColor)
            }
        }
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
        val borderColor = if (dark) Color.parseColor(DarkPergamenPalette.BORDER_HEX) else getColor(R.color.parchment_border)
        val primaryText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_HEX) else getColor(R.color.ink_primary)
        val secondaryText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_SECONDARY_HEX) else getColor(R.color.ink_secondary)
        val mutedText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_MUTED_HEX) else getColor(R.color.ink_muted)

        binding.readerRoot.setBackgroundColor(bgColor)
        binding.webView.setBackgroundColor(bgColor)
        binding.tvFooterChapter.setTextColor(mutedText)
        binding.tvFooterPage.setTextColor(mutedText)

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

        // Style Mode Banner pill
        binding.modeBanner.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 16f * density
            setColor(if (dark) Color.parseColor(DarkPergamenPalette.SURFACE_HEX) else 0xFFFBF5E8.toInt())
            setStroke(
                (1.2f * density).toInt().coerceAtLeast(1),
                if (dark) Color.parseColor(DarkPergamenPalette.ACCENT_HEX) else getColor(R.color.accent_brown)
            )
        }
        binding.tvModeBannerIcon.setTextColor(
            if (dark) Color.parseColor(DarkPergamenPalette.ACCENT_HEX) else getColor(R.color.accent_brown)
        )
        binding.tvModeBannerTitle.setTextColor(primaryText)
        binding.tvModeBannerSubtitle.setTextColor(secondaryText)

        if (tutorialMode) {
            styleTutorialCard(celebrating = tutorialStepCompleted || tutorialShowingFinal)
        }

        // System bars
        window.statusBarColor = bgColor
        window.navigationBarColor = bgColor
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
        val baseUrl: String
        val bodyContent: String

        if (tutorialMode) {
            baseUrl = "file:///android_asset/"
            bodyContent = tutorialChapterHtml(currentChapterIndex)
        } else {
            val chapterFile = File(book.extractedDir, chapter.relativePath)
            baseUrl = "file://${chapterFile.parentFile?.absolutePath ?: book.extractedDir}/"
            val rawHtml = if (chapterFile.exists()) {
                chapterFile.readText(Charsets.UTF_8)
            } else {
                "<p>Kapitolu se nepodařilo načíst.</p>"
            }
            bodyContent = extractBodyHtml(rawHtml)
        }

        val wrappedHtml = buildReaderHtml(
            bodyHtml = bodyContent,
            fontSizePx = settings.fontSizePx,
            darkMode = settings.darkMode,
            paperTheme = settings.paperTheme,
            extraTopMarginPx = if (tutorialMode) 196 else 28
        )

        val displayTitle = book.effectiveToc().getOrNull(activeTocIndex)?.title ?: chapter.title
        binding.tvFooterChapter.text = displayTitle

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
        binding.webView.evaluateJavascript("window.PergamenReader && window.PergamenReader.nextPage();", null)
    }

    private fun goToPreviousPage() {
        binding.webView.evaluateJavascript("window.PergamenReader && window.PergamenReader.prevPage();", null)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                resetKeepScreenOnTimer()
                if (dispatchInput(GestureInput.VOLUME_DOWN)) true else super.onKeyDown(keyCode, event)
            }
            KeyEvent.KEYCODE_VOLUME_UP -> {
                resetKeepScreenOnTimer()
                if (dispatchInput(GestureInput.VOLUME_UP)) true else super.onKeyDown(keyCode, event)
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

        dialog.setOnDismissListener {
            enterImmersiveMode()
            onTutorialDialogClosed()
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
            binding.tvFooterChapter.text = activeTitle
        }

        book = book.copy(
            currentChapterIndex = currentChapterIndex,
            currentPageInChapter = currentPage,
            totalPagesInChapter = totalPages
        )

        val percent = book.overallProgressPercent()
        binding.tvFooterPage.text = "Str. ${currentPage + 1} / $totalPages  •  $percent %"

        persistPosition()
    }

    private fun persistPosition() {
        if (tutorialMode) return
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
        paperTheme: PaperTheme,
        extraTopMarginPx: Int
    ): String {
        val bgHex = if (darkMode) DarkPergamenPalette.BG_HEX else paperTheme.bgHex
        val textHex = if (darkMode) DarkPergamenPalette.TEXT_HEX else "#161310"
        val headingHex = if (darkMode) DarkPergamenPalette.TEXT_HEX else "#120E0B"
        val linkHex = if (darkMode) DarkPergamenPalette.ACCENT_HEX else "#4A1C26"
        val borderHex = if (darkMode) DarkPergamenPalette.BORDER_HEX else "#C5B293"
        val bodyClass = if (darkMode) "dark-mode" else ""
        val totalVertPad = extraTopMarginPx + 40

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
        height: calc(100vh - ${totalVertPad}px);
        margin-top: ${extraTopMarginPx}px;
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

    /* Varianta A: Přibití prvního řádku na začátek stránky při změně písma */
    #columns .pergamen-pin-block {
        break-before: column !important;
        -webkit-column-break-before: always !important;
        margin-top: 0 !important;
    }

    #columns .pergamen-pin-cont {
        break-before: column !important;
        -webkit-column-break-before: always !important;
        text-indent: 0 !important;
        margin-top: 0 !important;
    }

    #columns li.pergamen-pin-cont {
        list-style: none !important;
    }

    #columns .pergamen-pin-head {
        margin-bottom: 0 !important;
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
    var topContentMargin = ${extraTopMarginPx};

    // Varianta A: stav přibití 1. řádku během ladění velikosti písma
    var fontSessionActive = false;
    var pinElement = null;
    var pinAtChapterStart = false;
    var fontResizeTimer = null;

    function pageWidth() {
        return Math.max(window.innerWidth || document.documentElement.clientWidth || 360, 1);
    }

    function pageHeight() {
        return Math.max(window.innerHeight || document.documentElement.clientHeight || 640, 1);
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

    function getCharRect(textNode, offset) {
        if (!textNode || offset < 0 || offset >= textNode.nodeValue.length) return null;
        var r = document.createRange();
        r.setStart(textNode, offset);
        r.setEnd(textNode, offset + 1);
        var rect = r.getBoundingClientRect();
        return (rect && rect.width > 0 && rect.height > 0) ? rect : null;
    }

    function isRectOnCurrentPage(rect, w, h) {
        return rect &&
            rect.left >= 14 &&
            rect.right <= w - 8 &&
            rect.top >= Math.max(18, topContentMargin - 10) &&
            rect.bottom <= h - 30;
    }

    function locateFirstVisibleWord() {
        if (!document.caretRangeFromPoint) return null;
        var cols = document.getElementById('columns');
        var w = pageWidth();
        var h = pageHeight();
        var startY = Math.max(26, topContentMargin - 2);
        var maxY = Math.min(startY + 200, h - 48);

        for (var y = startY; y <= maxY; y += 6) {
            for (var x = 22; x <= w - 26; x += 8) {
                var range = document.caretRangeFromPoint(x, y);
                if (!range || !range.startContainer) continue;
                var node = range.startContainer;
                if (node.nodeType !== Node.TEXT_NODE) continue;
                if (!cols.contains(node)) continue;
                if (node.parentNode && node.parentNode.id === 'pergamen-end-marker') continue;

                var text = node.nodeValue || '';
                if (!text.trim()) continue;

                var offset = Math.min(range.startOffset, text.length - 1);
                if (offset < 0) continue;

                while (offset < text.length && /\s/.test(text.charAt(offset))) {
                    offset++;
                }
                if (offset >= text.length) continue;

                var hitRect = getCharRect(node, offset);
                if (!isRectOnCurrentPage(hitRect, w, h)) continue;

                while (offset > 0 && !/\s/.test(text.charAt(offset - 1))) {
                    var prevRect = getCharRect(node, offset - 1);
                    if (!prevRect || !isRectOnCurrentPage(prevRect, w, h)) break;
                    if (Math.abs(prevRect.top - hitRect.top) > 10) break;
                    offset--;
                }

                return { node: node, offset: offset };
            }
        }
        return null;
    }

    function clearPin() {
        var splits = document.querySelectorAll('[data-pergamen-split="1"]');
        splits.forEach(function(tail) {
            var prev = tail.previousElementSibling;
            if (prev && prev.classList.contains('pergamen-pin-head')) {
                prev.classList.remove('pergamen-pin-head');
                while (tail.firstChild) {
                    prev.appendChild(tail.firstChild);
                }
                prev.normalize();
                if (tail.parentNode) tail.parentNode.removeChild(tail);
            } else {
                tail.classList.remove('pergamen-pin-cont');
                tail.removeAttribute('data-pergamen-split');
            }
        });
        document.querySelectorAll('.pergamen-pin-block').forEach(function(el) {
            el.classList.remove('pergamen-pin-block');
        });
        document.querySelectorAll('.pergamen-pin-head').forEach(function(el) {
            el.classList.remove('pergamen-pin-head');
        });
        pinElement = null;
    }

    function findEnclosingBlock(node, cols) {
        var blockTags = {
            P: 1, DIV: 1, H1: 1, H2: 1, H3: 1, H4: 1, H5: 1, H6: 1,
            LI: 1, BLOCKQUOTE: 1, PRE: 1, SECTION: 1, ARTICLE: 1
        };
        var cur = node.nodeType === Node.ELEMENT_NODE ? node : node.parentNode;
        while (cur && cur !== cols && cur !== document.body) {
            if (cur.nodeType === Node.ELEMENT_NODE && blockTags[cur.tagName]) {
                return cur;
            }
            cur = cur.parentNode;
        }
        return null;
    }

    function hasVisibleContentBeforeMarker(block, marker) {
        var r = document.createRange();
        r.setStart(block, 0);
        r.setEndBefore(marker);
        var textBefore = r.toString();
        if (textBefore && textBefore.trim().length > 0) return true;
        var frag = r.cloneContents();
        if (frag.querySelector && frag.querySelector('img, svg, hr, br')) return true;
        return false;
    }

    function capturePinForCurrentPage() {
        var cols = document.getElementById('columns');
        pinAtChapterStart = false;

        if (currentPage === 0) {
            clearPin();
            pinAtChapterStart = true;
            return;
        }

        var hit = locateFirstVisibleWord();
        if (!hit) {
            pinElement = null;
            return;
        }

        var marker = document.createElement('span');
        marker.id = 'pergamen-pin-temp-marker';
        marker.style.display = 'inline';

        var targetNode = hit.node;
        var splitNode = hit.offset > 0 ? targetNode.splitText(hit.offset) : targetNode;
        splitNode.parentNode.insertBefore(marker, splitNode);

        clearPin();

        if (!marker.parentNode || !cols.contains(marker)) {
            pinElement = null;
            return;
        }

        var block = findEnclosingBlock(marker, cols);
        if (!block) {
            var wrap = document.createElement('div');
            wrap.className = 'pergamen-pin-cont';
            wrap.setAttribute('data-pergamen-split', '1');
            marker.parentNode.insertBefore(wrap, marker);
            var nextSibling = marker.nextSibling;
            marker.parentNode.removeChild(marker);
            while (nextSibling && nextSibling.id !== 'pergamen-end-marker') {
                var n = nextSibling.nextSibling;
                wrap.appendChild(nextSibling);
                nextSibling = n;
            }
            pinElement = wrap;
            return;
        }

        if (!hasVisibleContentBeforeMarker(block, marker)) {
            marker.parentNode.removeChild(marker);
            block.classList.add('pergamen-pin-block');
            pinElement = block;
        } else {
            var tailRange = document.createRange();
            tailRange.setStartAfter(marker);
            tailRange.setEnd(block, block.childNodes.length);
            var extracted = tailRange.extractContents();
            if (marker.parentNode) marker.parentNode.removeChild(marker);

            var tagName = block.tagName.toLowerCase();
            var tail = document.createElement(tagName);
            tail.className = 'pergamen-pin-cont';
            tail.setAttribute('data-pergamen-split', '1');
            tail.appendChild(extracted);

            block.classList.add('pergamen-pin-head');
            block.parentNode.insertBefore(tail, block.nextSibling);
            pinElement = tail;
        }
    }

    function computePageForElement(el) {
        if (!el || !document.body.contains(el)) return -1;
        var cols = document.getElementById('columns');
        var w = pageWidth();

        var prevTransition = cols.style.transition;
        cols.style.transition = 'none';
        cols.style.transform = 'translate3d(0px, 0px, 0px)';

        var colsRect = cols.getBoundingClientRect();
        var elRect = el.getBoundingClientRect();
        var relLeft = elRect.left - colsRect.left;

        cols.style.transform = 'translate3d(' + (-currentPage * w) + 'px, 0px, 0px)';
        void cols.offsetWidth;
        cols.style.transition = prevTransition || 'transform 0.14s ease-out';

        if (relLeft < -4) return 0;
        return Math.max(0, Math.min(Math.floor((relLeft + 8) / w), totalPages - 1));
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
                markerPages = Math.floor((relLeft + 2) / w) + 1;
            }
        }
        totalPages = Math.max(1, Math.max(markerPages, scrollPages));
        if (marker && markerPages >= 1 && scrollPages > markerPages) {
            totalPages = markerPages;
        }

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
                        pIdx = Math.max(0, Math.min(Math.floor((elLeft + 8) / w), totalPages - 1));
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
            fontSessionActive = false;
            pinElement = null;
            pinAtChapterStart = false;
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
                        currentPage = Math.max(0, Math.min(Math.floor((relLeft + 8) / w), totalPages - 1));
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
            fontSessionActive = false;
            if (currentPage < totalPages - 1) {
                currentPage++;
                applyTransform(true);
            } else if (window.AndroidBridge) {
                window.AndroidBridge.onRequestNextChapter();
            }
        },
        prevPage: function() {
            fontSessionActive = false;
            if (currentPage > 0) {
                currentPage--;
                applyTransform(true);
            } else if (window.AndroidBridge) {
                window.AndroidBridge.onRequestPreviousChapter();
            }
        },
        goToPage: function(pageIdx) {
            fontSessionActive = false;
            currentPage = Math.max(0, Math.min(pageIdx, totalPages - 1));
            applyTransform(false);
        },
        endFontSession: function() {
            fontSessionActive = false;
        },
        setFontSize: function(px) {
            var fallbackRatio = totalPages > 1 ? currentPage / (totalPages - 1) : 0;
            if (!fontSessionActive) {
                capturePinForCurrentPage();
                fontSessionActive = true;
            }
            document.documentElement.style.setProperty('--font-size', px + 'px');
            if (fontResizeTimer) {
                clearTimeout(fontResizeTimer);
            }
            fontResizeTimer = setTimeout(function() {
                measurePages();
                if (pinAtChapterStart) {
                    currentPage = 0;
                } else if (pinElement && document.body.contains(pinElement)) {
                    var pinnedPage = computePageForElement(pinElement);
                    if (pinnedPage >= 0) {
                        currentPage = pinnedPage;
                    } else {
                        currentPage = Math.max(0, Math.min(Math.round(fallbackRatio * (totalPages - 1)), totalPages - 1));
                    }
                } else {
                    currentPage = Math.max(0, Math.min(Math.round(fallbackRatio * (totalPages - 1)), totalPages - 1));
                }
                applyTransform(false);
            }, 45);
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
        if (pinElement && document.body.contains(pinElement)) {
            var pinnedPage = computePageForElement(pinElement);
            if (pinnedPage >= 0) {
                currentPage = pinnedPage;
                applyTransform(false);
                return;
            }
        }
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
                } else if (!tutorialMode) {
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
