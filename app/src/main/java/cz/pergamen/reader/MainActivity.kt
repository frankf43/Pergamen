package cz.pergamen.reader

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import cz.pergamen.reader.data.BookItem
import cz.pergamen.reader.data.CoverPalettes
import cz.pergamen.reader.data.DarkPergamenPalette
import cz.pergamen.reader.data.GestureInput
import cz.pergamen.reader.data.LibraryRepository
import cz.pergamen.reader.data.ReaderAction
import cz.pergamen.reader.databinding.ActivityMainBinding
import cz.pergamen.reader.epub.EpubParser
import cz.pergamen.reader.ui.BookAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: LibraryRepository
    private lateinit var adapter: BookAdapter
    private lateinit var shakeDetector: ShakeDetector

    private var onCoverImagePicked: ((Uri) -> Unit)? = null

    // 7x rapid tap Easter egg exclusively on top library header bar
    private var headerTapCount = 0
    private var lastHeaderTapTime = 0L
    private var easterToast: Toast? = null

    private val openEpubLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            importSelectedEpub(uri)
        }
    }

    private val pickCoverLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            onCoverImagePicked?.invoke(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = LibraryRepository(this)
        adapter = BookAdapter(
            onBookClick = { book -> openReader(book) },
            onBookLongClick = { book -> showEditBookDialog(book) },
            onDeleteClick = { book -> confirmDelete(book) }
        )

        binding.rvBooks.layoutManager = LinearLayoutManager(this)
        binding.rvBooks.adapter = adapter

        binding.fabAddEpub.setOnClickListener {
            openEpubLauncher.launch(arrayOf("*/*"))
        }

        binding.btnTutorial.setOnClickListener {
            openTutorial()
        }

        // 7x rapid tap exclusively on the top header bar
        binding.headerBar.setOnClickListener {
            handleHeaderBarTap()
        }

        shakeDetector = ShakeDetector(this) {
            runOnUiThread {
                val nowDark = repository.toggleDarkMode()
                applyTheme(nowDark)
                binding.root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                val msg = if (nowDark) R.string.dark_mode_on_title else R.string.dark_mode_off_title
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }

        val launchedWithBook = savedInstanceState == null && intent?.action == Intent.ACTION_VIEW && intent.data != null
        if (launchedWithBook) {
            intent.data?.let { uri ->
                importSelectedEpub(uri)
            }
        } else if (!repository.isTutorialPromptShown()) {
            binding.root.post {
                showFirstLaunchTutorialDialog()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val settings = repository.getReaderSettings()
        applyTheme(settings.darkMode)
        refreshLibrary()
        syncShakeSensor()
    }

    override fun onPause() {
        super.onPause()
        shakeDetector.stop()
    }

    private fun syncShakeSensor() {
        val shakeAction = repository.getGestureMap()[GestureInput.SHAKE] ?: ReaderAction.NONE
        if (shakeAction == ReaderAction.TOGGLE_DARK_MODE) {
            shakeDetector.start()
        } else {
            shakeDetector.stop()
        }
    }

    private fun handleHeaderBarTap() {
        val now = SystemClock.uptimeMillis()
        if (now - lastHeaderTapTime > 950L) {
            headerTapCount = 1
        } else {
            headerTapCount++
        }
        lastHeaderTapTime = now

        if (headerTapCount >= 7) {
            headerTapCount = 0
            easterToast?.cancel()
            binding.headerBar.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            showGestureSettingsDialog()
        } else if (headerTapCount >= 4) {
            val remaining = 7 - headerTapCount
            val msg = if (remaining == 1) {
                "Ještě 1 klepnutí do tajného nastavení…"
            } else {
                "Ještě $remaining klepnutí do tajného nastavení…"
            }
            easterToast?.cancel()
            easterToast = Toast.makeText(this, msg, Toast.LENGTH_SHORT).also { it.show() }
        }
    }

    private fun openTutorial() {
        val intent = Intent(this, ReaderActivity::class.java).apply {
            putExtra(ReaderActivity.EXTRA_TUTORIAL_MODE, true)
        }
        startActivity(intent)
    }

    private fun showFirstLaunchTutorialDialog() {
        if (isFinishing || isDestroyed) return
        val dark = repository.getReaderSettings().darkMode
        val density = resources.displayMetrics.density

        val surfaceColor = if (dark) Color.parseColor(DarkPergamenPalette.SURFACE_HEX) else 0xFFFAF3E4.toInt()
        val borderColor = if (dark) Color.parseColor(DarkPergamenPalette.BORDER_HEX) else getColor(R.color.parchment_border)
        val primaryText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_HEX) else getColor(R.color.ink_primary)
        val secondaryText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_SECONDARY_HEX) else getColor(R.color.ink_secondary)
        val accentColor = if (dark) Color.parseColor(DarkPergamenPalette.ACCENT_HEX) else getColor(R.color.accent_burgundy)
        val onAccent = if (dark) Color.parseColor(DarkPergamenPalette.BG_HEX) else getColor(R.color.white)

        val pad = (22 * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, (18 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 20f * density
                setColor(surfaceColor)
                setStroke((1.2f * density).toInt().coerceAtLeast(1), borderColor)
            }
        }

        val tvTitle = TextView(this).apply {
            text = getString(R.string.tutorial_welcome_title)
            textSize = 20f
            setTextColor(primaryText)
            typeface = android.graphics.Typeface.create("serif", android.graphics.Typeface.BOLD)
        }
        val tvMsg = TextView(this).apply {
            text = getString(R.string.tutorial_welcome_message)
            textSize = 14f
            setTextColor(secondaryText)
            setLineSpacing(0f, 1.25f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10 * density).toInt() }
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (18 * density).toInt() }
        }

        val btnLater = TextView(this).apply {
            text = getString(R.string.tutorial_later)
            textSize = 14f
            setTextColor(secondaryText)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding((16 * density).toInt(), (10 * density).toInt(), (16 * density).toInt(), (10 * density).toInt())
        }

        val btnStart = TextView(this).apply {
            text = getString(R.string.tutorial_start)
            textSize = 14f
            setTextColor(onAccent)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding((18 * density).toInt(), (10 * density).toInt(), (18 * density).toInt(), (10 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(accentColor)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (8 * density).toInt() }
        }

        btnRow.addView(btnLater)
        btnRow.addView(btnStart)
        container.addView(tvTitle)
        container.addView(tvMsg)
        container.addView(btnRow)

        val dialog = AlertDialog.Builder(this)
            .setView(container)
            .setCancelable(true)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        btnLater.setOnClickListener {
            repository.setTutorialPromptShown(true)
            dialog.dismiss()
        }
        btnStart.setOnClickListener {
            repository.setTutorialPromptShown(true)
            dialog.dismiss()
            openTutorial()
        }
        dialog.setOnCancelListener {
            repository.setTutorialPromptShown(true)
        }
        dialog.show()
    }

    private fun showGestureSettingsDialog() {
        val dark = repository.getReaderSettings().darkMode
        val density = resources.displayMetrics.density

        val dialogView = layoutInflater.inflate(R.layout.dialog_gesture_settings, null)
        val root = dialogView.findViewById<View>(R.id.secretDialogRoot)
        val tvTitle = dialogView.findViewById<TextView>(R.id.tvSecretTitle)
        val tvSubtitle = dialogView.findViewById<TextView>(R.id.tvSecretSubtitle)
        val headerDiv = dialogView.findViewById<View>(R.id.secretHeaderDivider)
        val rowsContainer = dialogView.findViewById<LinearLayout>(R.id.secretRowsContainer)
        val footerDiv = dialogView.findViewById<View>(R.id.secretFooterDivider)
        val btnReset = dialogView.findViewById<TextView>(R.id.btnSecretReset)
        val btnDone = dialogView.findViewById<TextView>(R.id.btnSecretDone)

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
        tvTitle.setTextColor(primaryText)
        tvSubtitle.setTextColor(secondaryText)
        headerDiv.setBackgroundColor(borderColor)
        footerDiv.setBackgroundColor(borderColor)

        btnReset.setTextColor(accentColor)
        btnDone.setTextColor(onAccentText)
        btnDone.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * density
            setColor(accentColor)
        }

        val allActions = ReaderAction.entries.toList()
        val actionLabels = allActions.map { it.label }
        val spinnerPairs = mutableListOf<Pair<GestureInput, Spinner>>()
        var suppressSelection = false

        fun buildRows() {
            rowsContainer.removeAllViews()
            spinnerPairs.clear()
            val currentMap = repository.getGestureMap()

            for (input in GestureInput.entries) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, (7 * density).toInt(), 0, (7 * density).toInt())
                }

                val tvLabel = TextView(this).apply {
                    text = input.label
                    textSize = 13f
                    setTextColor(primaryText)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                }

                val spinnerWrap = FrameLayout(this).apply {
                    setPadding((6 * density).toInt(), (1 * density).toInt(), (6 * density).toInt(), (1 * density).toInt())
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 10f * density
                        setColor(fieldBgColor)
                        setStroke((1f * density).toInt().coerceAtLeast(1), borderColor)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (4 * density).toInt() }
                }

                val spinner = Spinner(this, Spinner.MODE_DROPDOWN).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        (40 * density).toInt()
                    )
                    setPopupBackgroundDrawable(ColorDrawable(surfaceColor))
                }

                val spinnerAdapter = object : ArrayAdapter<String>(
                    this,
                    android.R.layout.simple_spinner_item,
                    actionLabels
                ) {
                    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                        val tv = super.getView(position, convertView, parent) as TextView
                        val isNone = allActions[position] == ReaderAction.NONE
                        tv.setTextColor(if (isNone) mutedText else primaryText)
                        tv.textSize = 13.5f
                        tv.maxLines = 1
                        return tv
                    }

                    override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                        val tv = super.getDropDownView(position, convertView, parent) as TextView
                        val isNone = allActions[position] == ReaderAction.NONE
                        tv.setTextColor(if (isNone) mutedText else primaryText)
                        tv.setBackgroundColor(surfaceColor)
                        tv.textSize = 13.5f
                        val padH = (14 * density).toInt()
                        val padV = (11 * density).toInt()
                        tv.setPadding(padH, padV, padH, padV)
                        return tv
                    }
                }
                spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                spinner.adapter = spinnerAdapter

                val selectedAction = currentMap[input] ?: ReaderAction.NONE
                val selectedIdx = allActions.indexOf(selectedAction).coerceAtLeast(0)
                spinner.setSelection(selectedIdx, false)

                spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                        if (suppressSelection) return
                        val chosen = allActions[position]
                        if (currentMap[input] != chosen) {
                            currentMap[input] = chosen
                            repository.setGestureAction(input, chosen)
                            syncShakeSensor()
                        }
                    }

                    override fun onNothingSelected(parent: AdapterView<*>?) {}
                }

                spinnerWrap.addView(spinner)
                row.addView(tvLabel)
                row.addView(spinnerWrap)
                rowsContainer.addView(row)
                spinnerPairs.add(input to spinner)
            }
        }

        buildRows()

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        btnReset.setOnClickListener {
            val defaults = repository.resetGestureMapToDefaults()
            suppressSelection = true
            for ((input, sp) in spinnerPairs) {
                val defAction = defaults[input] ?: ReaderAction.NONE
                val idx = allActions.indexOf(defAction).coerceAtLeast(0)
                sp.setSelection(idx, false)
            }
            rowsContainer.post { suppressSelection = false }
            syncShakeSensor()
            Toast.makeText(this, R.string.secret_menu_reset_done, Toast.LENGTH_SHORT).show()
        }

        btnDone.setOnClickListener {
            syncShakeSensor()
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun applyTheme(darkMode: Boolean) {
        val density = resources.displayMetrics.density
        val bgColor = if (darkMode) Color.parseColor(DarkPergamenPalette.BG_HEX) else getColor(R.color.parchment_bg)
        val surfaceColor = if (darkMode) Color.parseColor(DarkPergamenPalette.SURFACE_HEX) else 0xFFFAF2E2.toInt()
        val borderColor = if (darkMode) Color.parseColor(DarkPergamenPalette.BORDER_HEX) else getColor(R.color.parchment_border)
        val primaryText = if (darkMode) Color.parseColor(DarkPergamenPalette.TEXT_HEX) else getColor(R.color.ink_primary)
        val secondaryText = if (darkMode) Color.parseColor(DarkPergamenPalette.TEXT_SECONDARY_HEX) else getColor(R.color.ink_secondary)

        binding.root.setBackgroundColor(bgColor)
        binding.headerDivider.setBackgroundColor(borderColor)
        binding.tvAppTitle.setTextColor(primaryText)
        binding.tvLibrarySubtitle.setTextColor(secondaryText)
        binding.tvImportingLabel.setTextColor(primaryText)

        binding.btnTutorial.setTextColor(primaryText)
        binding.btnTutorial.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 18f * density
            setColor(surfaceColor)
            setStroke((1f * density).toInt().coerceAtLeast(1), borderColor)
        }

        for (i in 0 until binding.emptyState.childCount) {
            val child = binding.emptyState.getChildAt(i)
            if (child is TextView) {
                child.setTextColor(if (i == 1) primaryText else secondaryText)
            }
        }

        binding.importOverlay.setBackgroundColor(
            if (darkMode) 0xCC1B1612.toInt() else 0xB3F3E8D2.toInt()
        )

        if (darkMode) {
            val accent = Color.parseColor(DarkPergamenPalette.ACCENT_HEX)
            val onAccent = Color.parseColor(DarkPergamenPalette.BG_HEX)
            binding.fabAddEpub.backgroundTintList = ColorStateList.valueOf(accent)
            binding.fabAddEpub.setTextColor(onAccent)
            binding.fabAddEpub.iconTint = ColorStateList.valueOf(onAccent)
        } else {
            binding.fabAddEpub.backgroundTintList = ColorStateList.valueOf(getColor(R.color.accent_burgundy))
            binding.fabAddEpub.setTextColor(getColor(R.color.white))
            binding.fabAddEpub.iconTint = ColorStateList.valueOf(getColor(R.color.white))
        }

        window.statusBarColor = bgColor
        window.navigationBarColor = bgColor
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        insets.isAppearanceLightStatusBars = !darkMode
        insets.isAppearanceLightNavigationBars = !darkMode

        adapter.setDarkMode(darkMode)
    }

    private fun refreshLibrary() {
        val books = repository.getBooks()
        adapter.submitList(books)
        binding.emptyState.visibility = if (books.isEmpty()) View.VISIBLE else View.GONE
        binding.rvBooks.visibility = if (books.isEmpty()) View.GONE else View.VISIBLE

        binding.tvLibrarySubtitle.text = when (books.size) {
            0 -> getString(R.string.library_subtitle)
            1 -> "1 kniha v lokální knihovně"
            in 2..4 -> "${books.size} knihy v lokální knihovně"
            else -> "${books.size} knih v lokální knihovně"
        }
    }

    private fun showEditBookDialog(book: BookItem) {
        val dark = repository.getReaderSettings().darkMode
        val density = resources.displayMetrics.density

        val dialogView = layoutInflater.inflate(R.layout.dialog_edit_book, null)
        val rootLayout = dialogView.findViewById<LinearLayout>(R.id.editDialogRoot)
        val tvTitle = dialogView.findViewById<TextView>(R.id.tvEditDialogTitle)
        val previewContainer = dialogView.findViewById<FrameLayout>(R.id.previewCoverContainer)
        val ivPreviewCover = dialogView.findViewById<ImageView>(R.id.ivPreviewCover)
        val previewFallback = dialogView.findViewById<FrameLayout>(R.id.previewFallbackCover)
        val vPreviewSpine = dialogView.findViewById<View>(R.id.vPreviewSpine)
        val tvPreviewInitial = dialogView.findViewById<TextView>(R.id.tvPreviewInitial)
        val btnPickCover = dialogView.findViewById<TextView>(R.id.btnPickCover)
        val cbIgnoreCover = dialogView.findViewById<CheckBox>(R.id.cbIgnoreCover)
        val colorPickerSection = dialogView.findViewById<LinearLayout>(R.id.colorPickerSection)
        val tvCoverColorLabel = dialogView.findViewById<TextView>(R.id.tvCoverColorLabel)
        val colorSwatchesRow = dialogView.findViewById<LinearLayout>(R.id.colorSwatchesRow)
        val tvTitleLabel = dialogView.findViewById<TextView>(R.id.tvEditFieldTitleLabel)
        val etBookTitle = dialogView.findViewById<EditText>(R.id.etBookTitle)
        val tvAuthorLabel = dialogView.findViewById<TextView>(R.id.tvEditFieldAuthorLabel)
        val etBookAuthor = dialogView.findViewById<EditText>(R.id.etBookAuthor)
        val btnCancel = dialogView.findViewById<TextView>(R.id.btnEditCancel)
        val btnSave = dialogView.findViewById<TextView>(R.id.btnEditSave)

        val surfaceColor = if (dark) Color.parseColor(DarkPergamenPalette.SURFACE_HEX) else 0xFFFAF3E4.toInt()
        val inputBgColor = if (dark) Color.parseColor(DarkPergamenPalette.BG_HEX) else 0xFFF3E8D2.toInt()
        val borderColor = if (dark) Color.parseColor(DarkPergamenPalette.BORDER_HEX) else getColor(R.color.parchment_border)
        val primaryText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_HEX) else getColor(R.color.ink_primary)
        val secondaryText = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_SECONDARY_HEX) else getColor(R.color.ink_secondary)
        val accentColor = if (dark) Color.parseColor(DarkPergamenPalette.ACCENT_HEX) else getColor(R.color.accent_burgundy)
        val onAccentText = if (dark) Color.parseColor(DarkPergamenPalette.BG_HEX) else getColor(R.color.white)

        rootLayout.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20f * density
            setColor(surfaceColor)
            setStroke((1.2f * density).toInt().coerceAtLeast(1), borderColor)
        }

        previewContainer.clipToOutline = true
        previewContainer.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8f * density
            setColor(borderColor)
        }

        tvTitle.setTextColor(primaryText)
        tvCoverColorLabel.setTextColor(secondaryText)
        tvTitleLabel.setTextColor(secondaryText)
        tvAuthorLabel.setTextColor(secondaryText)
        cbIgnoreCover.setTextColor(primaryText)
        cbIgnoreCover.buttonTintList = ColorStateList.valueOf(accentColor)

        fun styleInput(et: EditText) {
            et.setTextColor(primaryText)
            et.setHintTextColor(secondaryText)
            et.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                setColor(inputBgColor)
                setStroke((1f * density).toInt().coerceAtLeast(1), borderColor)
            }
        }
        styleInput(etBookTitle)
        styleInput(etBookAuthor)

        btnPickCover.setTextColor(primaryText)
        btnPickCover.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 10f * density
            setColor(inputBgColor)
            setStroke((1.2f * density).toInt().coerceAtLeast(1), accentColor)
        }

        btnCancel.setTextColor(secondaryText)
        btnSave.setTextColor(onAccentText)
        btnSave.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * density
            setColor(accentColor)
        }

        etBookTitle.setText(book.title)
        etBookAuthor.setText(book.author)
        cbIgnoreCover.isChecked = book.ignoreCover

        var stagedCoverUri: Uri? = null
        var stagedCoverBitmap: Bitmap? = null
        var selectedManualColorId: String? = if (book.isManualColor) book.fallbackColorId else null
        var autoPreviewColorId: String = book.fallbackColorId ?: repository.pickBalancedFallbackColorId(book.title, excludeBookId = book.id)
        var userTappedAuto = false

        val swatchViews = mutableListOf<Pair<String?, TextView>>()

        fun updateSwatchBorders() {
            val ringColor = if (dark) Color.parseColor(DarkPergamenPalette.TEXT_HEX) else getColor(R.color.ink_primary)
            for ((colorId, view) in swatchViews) {
                val isSelected = (colorId == selectedManualColorId)
                val bg = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (colorId == null) {
                        setColor(inputBgColor)
                    } else {
                        setColor(CoverPalettes.byId(colorId)?.coverColor ?: CoverPalettes.PERGAMEN.coverColor)
                    }
                    if (isSelected) {
                        setStroke((3f * density).toInt().coerceAtLeast(3), ringColor)
                    } else {
                        setStroke((1.2f * density).toInt().coerceAtLeast(1), borderColor)
                    }
                }
                view.background = bg
            }
        }

        fun updatePreview() {
            val currentTitle = etBookTitle.text?.toString().orEmpty().ifBlank { book.title }
            val initial = currentTitle.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "P"
            tvPreviewInitial.text = initial

            val ignore = cbIgnoreCover.isChecked
            val existingCoverPath = book.customCoverPath?.takeIf { File(it).exists() }
                ?: book.coverPath?.takeIf { File(it).exists() }

            val activeBitmap: Bitmap? = when {
                ignore -> null
                stagedCoverBitmap != null -> stagedCoverBitmap
                existingCoverPath != null -> BitmapFactory.decodeFile(existingCoverPath)
                else -> null
            }

            if (activeBitmap != null) {
                ivPreviewCover.setImageBitmap(activeBitmap)
                ivPreviewCover.visibility = View.VISIBLE
                previewFallback.visibility = View.GONE
                colorPickerSection.visibility = View.GONE
            } else {
                ivPreviewCover.visibility = View.GONE
                previewFallback.visibility = View.VISIBLE
                colorPickerSection.visibility = View.VISIBLE

                val paletteId = selectedManualColorId ?: run {
                    if (initial == "P") {
                        CoverPalettes.PERGAMEN.id
                    } else if (autoPreviewColorId == CoverPalettes.PERGAMEN.id) {
                        autoPreviewColorId = repository.pickBalancedFallbackColorId(currentTitle, excludeBookId = book.id)
                        autoPreviewColorId
                    } else {
                        autoPreviewColorId
                    }
                }
                val palette = CoverPalettes.byId(paletteId) ?: CoverPalettes.PERGAMEN
                previewFallback.setBackgroundColor(palette.coverColor)
                vPreviewSpine.setBackgroundColor(palette.spineColor)
            }
        }

        val swatchSize = (40 * density).toInt()
        val swatchMargin = (8 * density).toInt()

        val autoSwatch = TextView(this).apply {
            text = getString(R.string.edit_cover_color_auto)
            textSize = 10f
            setTextColor(primaryText)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(swatchSize, swatchSize).apply {
                marginEnd = swatchMargin
            }
            setOnClickListener {
                selectedManualColorId = null
                userTappedAuto = true
                val curTitle = etBookTitle.text?.toString().orEmpty().ifBlank { book.title }
                autoPreviewColorId = repository.pickBalancedFallbackColorId(curTitle, excludeBookId = book.id)
                updateSwatchBorders()
                updatePreview()
            }
        }
        colorSwatchesRow.addView(autoSwatch)
        swatchViews.add(null to autoSwatch)

        for (palette in CoverPalettes.ALL) {
            val swatch = TextView(this).apply {
                contentDescription = palette.label
                layoutParams = LinearLayout.LayoutParams(swatchSize, swatchSize).apply {
                    marginEnd = swatchMargin
                }
                setOnClickListener {
                    selectedManualColorId = palette.id
                    userTappedAuto = false
                    updateSwatchBorders()
                    updatePreview()
                }
            }
            colorSwatchesRow.addView(swatch)
            swatchViews.add(palette.id to swatch)
        }

        updateSwatchBorders()
        updatePreview()

        cbIgnoreCover.setOnCheckedChangeListener { _, _ ->
            updatePreview()
        }

        etBookTitle.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                updatePreview()
            }
        })

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        onCoverImagePicked = { uri ->
            lifecycleScope.launch {
                val decoded = withContext(Dispatchers.IO) {
                    decodeScaledBitmap(uri, maxDim = 600)
                }
                if (decoded != null) {
                    stagedCoverUri = uri
                    stagedCoverBitmap = decoded
                    cbIgnoreCover.isChecked = false
                    updatePreview()
                } else {
                    Toast.makeText(this@MainActivity, R.string.edit_cover_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }

        btnPickCover.setOnClickListener {
            pickCoverLauncher.launch(arrayOf("image/*"))
        }

        btnCancel.setOnClickListener {
            dialog.dismiss()
        }

        btnSave.setOnClickListener {
            val newTitle = etBookTitle.text?.toString()?.trim().orEmpty()
            if (newTitle.isBlank()) {
                Toast.makeText(this, R.string.edit_title_empty, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val newAuthor = etBookAuthor.text?.toString()?.trim().orEmpty().ifBlank { "Neznámý autor" }
            val ignore = cbIgnoreCover.isChecked

            lifecycleScope.launch {
                val finalCustomCoverPath = withContext(Dispatchers.IO) {
                    val bmp = stagedCoverBitmap
                    if (stagedCoverUri != null && bmp != null) {
                        saveCustomCover(book, bmp)
                    } else {
                        book.customCoverPath
                    }
                }

                val manualColor = selectedManualColorId
                val existingColor = book.fallbackColorId
                val isManual = manualColor != null
                val finalColorId = when {
                    manualColor != null -> manualColor
                    userTappedAuto -> autoPreviewColorId
                    newTitle.firstOrNull()?.uppercaseChar() == 'P' -> CoverPalettes.PERGAMEN.id
                    existingColor != null && existingColor != CoverPalettes.PERGAMEN.id -> existingColor
                    else -> autoPreviewColorId
                }

                repository.updateBookMetadata(
                    bookId = book.id,
                    newTitle = newTitle,
                    newAuthor = newAuthor,
                    customCoverPath = finalCustomCoverPath,
                    ignoreCover = ignore,
                    fallbackColorId = finalColorId,
                    isManualColor = isManual
                )

                refreshLibrary()
                dialog.dismiss()
                Toast.makeText(this@MainActivity, R.string.edit_book_saved, Toast.LENGTH_SHORT).show()
            }
        }

        dialog.setOnDismissListener {
            onCoverImagePicked = null
        }

        dialog.show()
    }

    private fun decodeScaledBitmap(uri: Uri, maxDim: Int): Bitmap? {
        return try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

            var sampleSize = 1
            while (boundsOpts.outWidth / sampleSize > maxDim * 2 || boundsOpts.outHeight / sampleSize > maxDim * 2) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val rawBitmap = contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return null

            val rotationDegrees = try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } ?: 0f
            } catch (_: Exception) {
                0f
            }

            val oriented = if (rotationDegrees != 0f) {
                val matrix = Matrix().apply { postRotate(rotationDegrees) }
                Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
            } else {
                rawBitmap
            }

            val largest = maxOf(oriented.width, oriented.height)
            if (largest > maxDim) {
                val scale = maxDim.toFloat() / largest.toFloat()
                Bitmap.createScaledBitmap(
                    oriented,
                    (oriented.width * scale).toInt().coerceAtLeast(1),
                    (oriented.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else {
                oriented
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun saveCustomCover(book: BookItem, bitmap: Bitmap): String? {
        return try {
            val dir = File(book.extractedDir)
            if (!dir.exists()) dir.mkdirs()
            dir.listFiles { f -> f.name.startsWith("pergamen_custom_cover_") }?.forEach { it.delete() }

            val outFile = File(dir, "pergamen_custom_cover_${System.currentTimeMillis()}.jpg")
            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 88, fos)
            }
            outFile.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    private fun importSelectedEpub(uri: Uri) {
        binding.importOverlay.visibility = View.VISIBLE
        binding.fabAddEpub.isEnabled = false

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val book = EpubParser.importEpub(this@MainActivity, uri)
                    repository.addOrUpdateBook(book)
                    repository.getBookById(book.id) ?: book
                }
            }

            binding.importOverlay.visibility = View.GONE
            binding.fabAddEpub.isEnabled = true

            result.onSuccess { book ->
                refreshLibrary()
                openReader(book)
            }.onFailure {
                Toast.makeText(this@MainActivity, R.string.import_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun openReader(book: BookItem) {
        val intent = Intent(this, ReaderActivity::class.java).apply {
            putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
        }
        startActivity(intent)
    }

    private fun confirmDelete(book: BookItem) {
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_book_title)
            .setMessage(getString(R.string.delete_book_message, book.title))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                repository.deleteBook(book.id)
                refreshLibrary()
            }
            .show()
    }
}
