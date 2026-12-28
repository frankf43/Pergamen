package cz.pergamen.reader

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import cz.pergamen.reader.data.BookItem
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
            // "*/*" zajistí, že soubory .epub nebudou zašedlé v žádném správci souborů
            openEpubLauncher.launch(arrayOf("*/*"))
        }

        // Pokud uživatel otevře .epub přímo ze správce souborů v telefonu
        if (savedInstanceState == null && intent?.action == Intent.ACTION_VIEW) {
            intent.data?.let { uri ->
                importSelectedEpub(uri)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshLibrary()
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
