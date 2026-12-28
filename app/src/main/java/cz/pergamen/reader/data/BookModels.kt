package cz.pergamen.reader.data

data class ChapterInfo(
    val title: String,
    val relativePath: String
)

data class BookItem(
    val id: String,
    val title: String,
    val author: String,
    val extractedDir: String,
    val coverPath: String?,
    val chapters: List<ChapterInfo>,
    val currentChapterIndex: Int = 0,
    val currentPageInChapter: Int = 0,
    val totalPagesInChapter: Int = 1,
    val chapterProgressRatio: Double = 0.0,
    val lastReadTimestamp: Long = System.currentTimeMillis()
) {
    fun overallProgressPercent(): Int {
        if (chapters.isEmpty()) return 0
        val completedChapters = currentChapterIndex.toDouble()
        val currentFraction = if (totalPagesInChapter <= 1) {
            if (currentChapterIndex == chapters.lastIndex) 1.0 else chapterProgressRatio
        } else {
            currentPageInChapter.toDouble() / (totalPagesInChapter - 1).coerceAtLeast(1)
        }
        val ratio = (completedChapters + currentFraction.coerceIn(0.0, 1.0)) / chapters.size.toDouble()
        return (ratio * 100.0).toInt().coerceIn(0, 100)
    }
}

enum class PaperTheme(val id: String, val bgHex: String, val grainHex: String) {
    CLASSIC("classic", "#F3E8D2", "#DFCFAF"),
    LIGHT("light", "#FAF6EE", "#E8E0D0"),
    WARM("warm", "#EAD9B9", "#D4BE96");

    companion object {
        fun fromId(id: String?): PaperTheme =
            entries.firstOrNull { it.id == id } ?: CLASSIC
    }
}

data class ReaderSettings(
    val fontSizePx: Int = 19,
    val paperTheme: PaperTheme = PaperTheme.CLASSIC
)
