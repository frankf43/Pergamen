package cz.pergamen.reader.data

data class ChapterInfo(
    val title: String,
    val relativePath: String
)

data class TocEntry(
    val title: String,
    val spineIndex: Int,
    val anchor: String? = null,
    val level: Int = 0,
    val startPercent: Int = 0
)

data class CoverPalette(
    val id: String,
    val label: String,
    val coverColor: Int,
    val spineColor: Int
)

object CoverPalettes {
    val PERGAMEN = CoverPalette("pergamen", "Pergamen", 0xFF683E23.toInt(), 0xFF512F1A.toInt())
    val BURGUNDY = CoverPalette("burgundy", "Vínová", 0xFF6B2737.toInt(), 0xFF501B28.toInt())
    val FOREST = CoverPalette("forest", "Lesní", 0xFF2E4E3F.toInt(), 0xFF20392D.toInt())
    val SLATE = CoverPalette("slate", "Břidlicová", 0xFF33475B.toInt(), 0xFF243444.toInt())
    val OLIVE = CoverPalette("olive", "Olivová", 0xFF595232.toInt(), 0xFF423D24.toInt())
    val PLUM = CoverPalette("plum", "Švestková", 0xFF4E3859.toInt(), 0xFF3A2843.toInt())

    val ALL = listOf(PERGAMEN, BURGUNDY, FOREST, SLATE, OLIVE, PLUM)
    val RANDOM_POOL = listOf(BURGUNDY, FOREST, SLATE, OLIVE, PLUM)

    fun byId(id: String?): CoverPalette? = ALL.firstOrNull { it.id == id }

    fun deterministicFallbackForTitle(title: String): CoverPalette {
        val initial = title.trim().firstOrNull()?.uppercaseChar()
        if (initial == 'P') return PERGAMEN
        val idx = (title.hashCode() and 0x7FFFFFFF) % RANDOM_POOL.size
        return RANDOM_POOL[idx]
    }
}

data class BookItem(
    val id: String,
    val title: String,
    val author: String,
    val extractedDir: String,
    val coverPath: String?,
    val customCoverPath: String? = null,
    val ignoreCover: Boolean = false,
    val fallbackColorId: String? = null,
    val isManualColor: Boolean = false,
    val chapters: List<ChapterInfo>,
    val tocItems: List<TocEntry> = emptyList(),
    val currentChapterIndex: Int = 0,
    val currentPageInChapter: Int = 0,
    val totalPagesInChapter: Int = 1,
    val chapterProgressRatio: Double = 0.0,
    val lastReadTimestamp: Long = System.currentTimeMillis()
) {
    fun effectiveCoverPath(): String? {
        if (ignoreCover) return null
        return customCoverPath?.takeIf { it.isNotBlank() }
            ?: coverPath?.takeIf { it.isNotBlank() }
    }

    fun resolvedFallbackPalette(): CoverPalette {
        return CoverPalettes.byId(fallbackColorId)
            ?: CoverPalettes.deterministicFallbackForTitle(title)
    }

    fun effectiveToc(): List<TocEntry> {
        if (tocItems.isNotEmpty()) return tocItems
        if (chapters.isEmpty()) return emptyList()
        return chapters.mapIndexed { idx, ch ->
            TocEntry(
                title = ch.title,
                spineIndex = idx,
                anchor = null,
                level = 0,
                startPercent = (idx * 100) / chapters.size.coerceAtLeast(1)
            )
        }
    }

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

object DarkPergamenPalette {
    const val BG_HEX = "#1B1612"
    const val SURFACE_HEX = "#261F1A"
    const val BORDER_HEX = "#3A3028"
    const val TEXT_HEX = "#DFD3C1"
    const val TEXT_SECONDARY_HEX = "#AFA08C"
    const val TEXT_MUTED_HEX = "#8E7F6D"
    const val ACCENT_HEX = "#C59458"
}

data class ReaderSettings(
    val fontSizePx: Int = DEFAULT_FONT_SIZE_PX,
    val paperTheme: PaperTheme = PaperTheme.CLASSIC,
    val darkMode: Boolean = false
) {
    companion object {
        const val DEFAULT_FONT_SIZE_PX = 19
        const val MIN_FONT_SIZE_PX = 13
        const val MAX_FONT_SIZE_PX = 32
    }
}
