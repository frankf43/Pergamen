package cz.pergamen.reader

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import cz.pergamen.reader.data.BookItem
import cz.pergamen.reader.data.LibraryRepository
import cz.pergamen.reader.data.PaperTheme
import cz.pergamen.reader.data.ReaderSettings
import cz.pergamen.reader.databinding.ActivityReaderBinding
import java.io.File
import kotlin.math.abs

class ReaderActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "extra_book_id"
    }

    private lateinit var binding: ActivityReaderBinding
    private lateinit var repository: LibraryRepository
    private lateinit var book: BookItem
    private lateinit var settings: ReaderSettings

    private var currentChapterIndex = 0
    private var currentPage = 0
    private var totalPages = 1
    private var controlsVisible = false
    private var suppressSeekCallback = false
    private var pendingTargetPage = 0
    private var pendingOpenAtLastPage = false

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

        setupWebView()
        setupControls()
        applyPaperChrome()
        setControlsVisible(false)

        loadChapter(
            index = currentChapterIndex,
            targetPage = currentPage,
            openAtLastPage = false
        )
    }

    override fun onPause() {
        super.onPause()
        persistPosition()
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
                binding.webView.evaluateJavascript("window.PergamenReader && window.PergamenReader.init($target);", null)
            }
        }

        val gestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapUp(e: MotionEvent): Boolean {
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
                    if (e1 == null) return false
                    val dx = e2.x - e1.x
                    val dy = e2.y - e1.y
                    if (abs(dx) > 90 && abs(dx) > abs(dy) * 1.4f) {
                        if (dx < 0) goToNextPage() else goToPreviousPage()
                        return true
                    }
                    return false
                }
            }
        )

        binding.webView.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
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
            showTocDialog()
        }

        binding.btnZones.setOnClickListener {
            setControlsVisible(false)
            binding.tapZonesOverlay.visibility = View.VISIBLE
        }

        binding.tapZonesOverlay.setOnClickListener {
            binding.tapZonesOverlay.visibility = View.GONE
        }

        binding.btnPrevChapter.setOnClickListener {
            if (currentChapterIndex > 0) {
                loadChapter(currentChapterIndex - 1, targetPage = 0, openAtLastPage = false)
            }
        }

        binding.btnNextChapter.setOnClickListener {
            if (currentChapterIndex < book.chapters.lastIndex) {
                loadChapter(currentChapterIndex + 1, targetPage = 0, openAtLastPage = false)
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

    private fun updateFontSize(newSize: Int) {
        val clamped = newSize.coerceIn(13, 32)
        if (clamped == settings.fontSizePx) return
        settings = settings.copy(fontSizePx = clamped)
        repository.saveReaderSettings(settings)
        binding.tvFontSize.text = clamped.toString()
        binding.webView.evaluateJavascript("window.PergamenReader && window.PergamenReader.setFontSize($clamped);", null)
    }

    private fun updatePaperTheme(theme: PaperTheme) {
        settings = settings.copy(paperTheme = theme)
        repository.saveReaderSettings(settings)
        applyPaperChrome()
        binding.webView.evaluateJavascript(
            "window.PergamenReader && window.PergamenReader.setPaper('${theme.bgHex}', '${theme.grainHex}');",
            null
        )
    }

    private fun applyPaperChrome() {
        val bgColor = Color.parseColor(settings.paperTheme.bgHex)
        binding.readerRoot.setBackgroundColor(bgColor)
        binding.webView.setBackgroundColor(bgColor)
        updateThemeButtonHighlight()
    }

    private fun updateThemeButtonHighlight() {
        val activeColor = getColor(R.color.accent_burgundy)
        val normalColor = getColor(R.color.ink_primary)
        binding.btnPaperClassic.setTextColor(if (settings.paperTheme == PaperTheme.CLASSIC) activeColor else normalColor)
        binding.btnPaperLight.setTextColor(if (settings.paperTheme == PaperTheme.LIGHT) activeColor else normalColor)
        binding.btnPaperWarm.setTextColor(if (settings.paperTheme == PaperTheme.WARM) activeColor else normalColor)
    }

    private fun loadChapter(index: Int, targetPage: Int, openAtLastPage: Boolean) {
        currentChapterIndex = index.coerceIn(0, book.chapters.lastIndex)
        pendingTargetPage = targetPage.coerceAtLeast(0)
        pendingOpenAtLastPage = openAtLastPage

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
            paperBg = settings.paperTheme.bgHex,
            paperGrain = settings.paperTheme.grainHex
        )

        binding.tvTopChapterTitle.text = chapter.title
        binding.tvFooterChapter.text = chapter.title
        binding.btnPrevChapter.isEnabled = currentChapterIndex > 0
        binding.btnNextChapter.isEnabled = currentChapterIndex < book.chapters.lastIndex

        binding.webView.loadDataWithBaseURL(baseUrl, wrappedHtml, "text/html", "UTF-8", null)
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

    private fun showTocDialog() {
        val titles = book.chapters.mapIndexed { idx, ch ->
            val marker = if (idx == currentChapterIndex) "▶ " else ""
            "$marker${idx + 1}. ${ch.title}"
        }.toTypedArray()

        val adapter = ArrayAdapter(this, R.layout.item_toc, titles)
        AlertDialog.Builder(this)
            .setTitle(R.string.toc_title)
            .setAdapter(adapter) { _, which ->
                setControlsVisible(false)
                loadChapter(which, targetPage = 0, openAtLastPage = false)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun updatePageUi(page: Int, total: Int) {
        currentPage = page.coerceAtLeast(0)
        totalPages = total.coerceAtLeast(1)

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
        paperBg: String,
        paperGrain: String
    ): String {
        return """
<!DOCTYPE html>
<html lang="cs">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
<style>
    :root {
        --paper-bg: $paperBg;
        --paper-grain: $paperGrain;
        --ink-color: #161310;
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
        color: #120E0B !important;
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
        color: #4A1C26 !important;
        text-decoration: none;
    }

    #columns blockquote {
        margin: 0.8em 0 0.8em 1.2em;
        padding-left: 0.9em;
        border-left: 2px solid #9A8465;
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
        border-top: 1px solid #C5B293;
        margin: 1.2em 25%;
    }
</style>
</head>
<body>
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

    function pageWidth() {
        return Math.max(window.innerWidth || document.documentElement.clientWidth || 360, 1);
    }

    function measurePages() {
        var cols = document.getElementById('columns');
        var marker = document.getElementById('pergamen-end-marker');
        var w = pageWidth();

        var prevTransition = cols.style.transition;
        cols.style.transition = 'none';
        cols.style.transform = 'translate3d(0px, 0px, 0px)';

        var scrollPages = Math.max(1, Math.round(cols.scrollWidth / w));
        var markerPages = 1;
        if (marker) {
            var colsRect = cols.getBoundingClientRect();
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

        cols.style.transform = 'translate3d(' + (-currentPage * w) + 'px, 0px, 0px)';
        void cols.offsetWidth;
        cols.style.transition = prevTransition || 'transform 0.14s ease-out';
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
            window.AndroidBridge.onPageChanged(currentPage, totalPages);
        }
    }

    window.PergamenReader = {
        init: function(targetPage) {
            measurePages();
            if (targetPage < 0) {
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
        setPaper: function(bgHex, grainHex) {
            document.documentElement.style.setProperty('--paper-bg', bgHex);
            document.documentElement.style.setProperty('--paper-grain', grainHex);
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

    inner class ReaderJsBridge {
        @JavascriptInterface
        fun onPageChanged(page: Int, total: Int) {
            runOnUiThread {
                updatePageUi(page, total)
            }
        }

        @JavascriptInterface
        fun onRequestNextChapter() {
            runOnUiThread {
                if (currentChapterIndex < book.chapters.lastIndex) {
                    loadChapter(currentChapterIndex + 1, targetPage = 0, openAtLastPage = false)
                } else {
                    Toast.makeText(this@ReaderActivity, "Konec knihy", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun onRequestPreviousChapter() {
            runOnUiThread {
                if (currentChapterIndex > 0) {
                    loadChapter(currentChapterIndex - 1, targetPage = 0, openAtLastPage = true)
                }
            }
        }
    }
}
