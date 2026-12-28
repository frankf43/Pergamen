package cz.pergamen.reader.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class LibraryRepository(context: Context) {

    private val appContext = context.applicationContext
    private val libraryFile = File(appContext.filesDir, "library.json")
    private val prefs = appContext.getSharedPreferences("pergamen_prefs", Context.MODE_PRIVATE)

    @Synchronized
    fun getBooks(): List<BookItem> {
        if (!libraryFile.exists()) return emptyList()
        return try {
            val raw = libraryFile.readText(Charsets.UTF_8)
            val arr = JSONArray(raw)
            val result = mutableListOf<BookItem>()
            for (i in 0 until arr.length()) {
                result.add(fromJson(arr.getJSONObject(i)))
            }
            result.sortedByDescending { it.lastReadTimestamp }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun getBookById(id: String): BookItem? {
        return getBooks().firstOrNull { it.id == id }
    }

    @Synchronized
    fun addOrUpdateBook(book: BookItem) {
        val current = getBooks().filterNot { it.id == book.id }.toMutableList()
        current.add(book)
        saveAll(current)
    }

    @Synchronized
    fun updateReadingProgress(
        bookId: String,
        chapterIndex: Int,
        pageInChapter: Int,
        totalPagesInChapter: Int
    ) {
        val books = getBooks().toMutableList()
        val idx = books.indexOfFirst { it.id == bookId }
        if (idx == -1) return
        val old = books[idx]
        val safeTotal = totalPagesInChapter.coerceAtLeast(1)
        val safePage = pageInChapter.coerceIn(0, safeTotal - 1)
        val ratio = if (safeTotal <= 1) 0.0 else safePage.toDouble() / (safeTotal - 1).toDouble()
        books[idx] = old.copy(
            currentChapterIndex = chapterIndex.coerceIn(0, (old.chapters.size - 1).coerceAtLeast(0)),
            currentPageInChapter = safePage,
            totalPagesInChapter = safeTotal,
            chapterProgressRatio = ratio,
            lastReadTimestamp = System.currentTimeMillis()
        )
        saveAll(books)
    }

    @Synchronized
    fun deleteBook(bookId: String) {
        val books = getBooks()
        val target = books.firstOrNull { it.id == bookId }
        if (target != null) {
            File(target.extractedDir).deleteRecursively()
        }
        saveAll(books.filterNot { it.id == bookId })
    }

    fun getReaderSettings(): ReaderSettings {
        val fontSize = prefs.getInt("font_size_px", 19).coerceIn(13, 32)
        val theme = PaperTheme.fromId(prefs.getString("paper_theme", PaperTheme.CLASSIC.id))
        return ReaderSettings(fontSizePx = fontSize, paperTheme = theme)
    }

    fun saveReaderSettings(settings: ReaderSettings) {
        prefs.edit()
            .putInt("font_size_px", settings.fontSizePx.coerceIn(13, 32))
            .putString("paper_theme", settings.paperTheme.id)
            .apply()
    }

    private fun saveAll(books: List<BookItem>) {
        val arr = JSONArray()
        for (book in books) {
            arr.put(toJson(book))
        }
        libraryFile.writeText(arr.toString(2), Charsets.UTF_8)
    }

    private fun toJson(book: BookItem): JSONObject {
        val chaptersArr = JSONArray()
        for (ch in book.chapters) {
            chaptersArr.put(
                JSONObject().apply {
                    put("title", ch.title)
                    put("relativePath", ch.relativePath)
                }
            )
        }
        return JSONObject().apply {
            put("id", book.id)
            put("title", book.title)
            put("author", book.author)
            put("extractedDir", book.extractedDir)
            put("coverPath", book.coverPath ?: JSONObject.NULL)
            put("chapters", chaptersArr)
            put("currentChapterIndex", book.currentChapterIndex)
            put("currentPageInChapter", book.currentPageInChapter)
            put("totalPagesInChapter", book.totalPagesInChapter)
            put("chapterProgressRatio", book.chapterProgressRatio)
            put("lastReadTimestamp", book.lastReadTimestamp)
        }
    }

    private fun fromJson(obj: JSONObject): BookItem {
        val chaptersArr = obj.optJSONArray("chapters") ?: JSONArray()
        val chapters = mutableListOf<ChapterInfo>()
        for (i in 0 until chaptersArr.length()) {
            val c = chaptersArr.getJSONObject(i)
            chapters.add(
                ChapterInfo(
                    title = c.optString("title", "Kapitola ${i + 1}"),
                    relativePath = c.getString("relativePath")
                )
            )
        }
        val coverRaw = obj.optString("coverPath", "")
        return BookItem(
            id = obj.getString("id"),
            title = obj.optString("title", "Bez názvu"),
            author = obj.optString("author", "Neznámý autor"),
            extractedDir = obj.getString("extractedDir"),
            coverPath = coverRaw.takeIf { it.isNotBlank() && it != "null" },
            chapters = chapters,
            currentChapterIndex = obj.optInt("currentChapterIndex", 0),
            currentPageInChapter = obj.optInt("currentPageInChapter", 0),
            totalPagesInChapter = obj.optInt("totalPagesInChapter", 1),
            chapterProgressRatio = obj.optDouble("chapterProgressRatio", 0.0),
            lastReadTimestamp = obj.optLong("lastReadTimestamp", System.currentTimeMillis())
        )
    }
}
