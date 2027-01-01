package cz.pergamen.reader

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import cz.pergamen.reader.data.BookItem
import cz.pergamen.reader.data.DarkPergamenPalette
import cz.pergamen.reader.data.LibraryRepository
import cz.pergamen.reader.databinding.ActivityMainBinding
import cz.pergamen.reader.epub.EpubParser
import cz.pergamen.reader.ui.BookAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: LibraryRepository
    private lateinit var adapter: BookAdapter
    private lateinit var shakeDetector: ShakeDetector

    private val openEpubLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            importSelectedEpub(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = LibraryRepository(this)
        adapter = BookAdapter(
            onBookClick = { book -> openReader(book) },
            onDeleteClick = { book -> confirmDelete(book) }
        )

        binding.rvBooks.layoutManager = LinearLayoutManager(this)
        binding.rvBooks.adapter = adapter

        binding.fabAddEpub.setOnClickListener {
            openEpubLauncher.launch(arrayOf("*/*"))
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

        if (savedInstanceState == null && intent?.action == Intent.ACTION_VIEW) {
            intent.data?.let { uri ->
                importSelectedEpub(uri)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val settings = repository.getReaderSettings()
        applyTheme(settings.darkMode)
        refreshLibrary()
        shakeDetector.start()
    }

    override fun onPause() {
        super.onPause()
        shakeDetector.stop()
    }

    private fun applyTheme(darkMode: Boolean) {
        val bgColor = if (darkMode) Color.parseColor(DarkPergamenPalette.BG_HEX) else getColor(R.color.parchment_bg)
        val borderColor = if (darkMode) Color.parseColor(DarkPergamenPalette.BORDER_HEX) else getColor(R.color.parchment_border)
        val primaryText = if (darkMode) Color.parseColor(DarkPergamenPalette.TEXT_HEX) else getColor(R.color.ink_primary)
        val secondaryText = if (darkMode) Color.parseColor(DarkPergamenPalette.TEXT_SECONDARY_HEX) else getColor(R.color.ink_secondary)

        binding.root.setBackgroundColor(bgColor)
        binding.headerDivider.setBackgroundColor(borderColor)
        binding.tvAppTitle.setTextColor(primaryText)
        binding.tvLibrarySubtitle.setTextColor(secondaryText)

        // Update empty state texts too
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

    private fun importSelectedEpub(uri: Uri) {
        binding.importOverlay.visibility = View.VISIBLE
        binding.fabAddEpub.isEnabled = false

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val book = EpubParser.importEpub(this@MainActivity, uri)
                    repository.addOrUpdateBook(book)
                    book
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
