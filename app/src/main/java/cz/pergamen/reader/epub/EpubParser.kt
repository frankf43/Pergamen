package cz.pergamen.reader.epub

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Xml
import cz.pergamen.reader.data.BookItem
import cz.pergamen.reader.data.ChapterInfo
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream
import java.net.URLDecoder
import java.util.UUID
import java.util.zip.ZipInputStream

object EpubParser {

    private data class ManifestItem(
        val id: String,
        val href: String,
        val mediaType: String,
        val properties: String
    )

    fun importEpub(context: Context, sourceUri: Uri): BookItem {
        val bookId = UUID.randomUUID().toString()
        val booksRoot = File(context.filesDir, "books")
        val rawTargetDir = File(booksRoot, bookId)
        rawTargetDir.mkdirs()
        val targetDir = rawTargetDir.canonicalFile

        try {
            unzipSafely(context, sourceUri, targetDir)

            val containerFile = File(targetDir, "META-INF/container.xml")
            require(containerFile.exists()) { "Chybí META-INF/container.xml" }

            val opfRelativePath = parseContainerOpfPath(containerFile)
                ?: throw IllegalArgumentException("Nepodařilo se najít OPF soubor v EPUBu.")

            val opfFile = File(targetDir, opfRelativePath)
            require(opfFile.exists()) { "OPF soubor neexistuje: $opfRelativePath" }

            val opfBaseDir = opfFile.parentFile ?: targetDir

            var title = ""
            var author = ""
            var metaCoverId: String? = null
            var spineTocId: String? = null
            val manifest = linkedMapOf<String, ManifestItem>()
            val spineIds = mutableListOf<String>()

            parseOpf(
                opfFile = opfFile,
                onTitle = { if (title.isBlank()) title = it },
                onAuthor = { if (author.isBlank()) author = it },
                onCoverMeta = { metaCoverId = it },
                onManifestItem = { manifest[it.id] = it },
                onSpineToc = { spineTocId = it },
                onSpineItemRef = { spineIds.add(it) }
            )

            // Parse TOC titles (EPUB 3 nav or EPUB 2 toc.ncx)
            val tocTitleMap = mutableMapOf<String, String>()
            val navItem = manifest.values.firstOrNull {
                it.properties.split(" ").contains("nav")
            }
            if (navItem != null) {
                val navFile = resolveHref(opfBaseDir, navItem.href)
                if (navFile.exists()) {
                    parseEpub3Nav(navFile, targetDir, tocTitleMap)
                }
            }
            if (tocTitleMap.isEmpty()) {
                val ncxItem = spineTocId?.let { manifest[it] }
                    ?: manifest.values.firstOrNull {
                        it.mediaType.contains("dtbncx", ignoreCase = true) ||
                            it.href.endsWith(".ncx", ignoreCase = true)
                    }
                if (ncxItem != null) {
                    val ncxFile = resolveHref(opfBaseDir, ncxItem.href)
                    if (ncxFile.exists()) {
                        parseNcxToc(ncxFile, targetDir, tocTitleMap)
                    }
                }
            }

            // Build ordered chapter list from spine
            val chapters = mutableListOf<ChapterInfo>()
            for ((index, idRef) in spineIds.withIndex()) {
                val item = manifest[idRef] ?: continue
                val file = resolveHref(opfBaseDir, item.href)
                if (!file.exists()) continue

                val relToBook = file.relativeTo(targetDir).path.replace('\\', '/')
                val chapterTitle = tocTitleMap[relToBook]
                    ?: extractHtmlTitle(file)
                    ?: "Kapitola ${index + 1}"

                chapters.add(ChapterInfo(title = chapterTitle, relativePath = relToBook))
            }

            require(chapters.isNotEmpty()) { "EPUB neobsahuje žádné čitelné kapitoly." }

            // Resolve cover image path if available
            val coverItem = manifest.values.firstOrNull {
                it.properties.split(" ").contains("cover-image")
            } ?: metaCoverId?.let { manifest[it] }
                ?: manifest.values.firstOrNull {
                    it.mediaType.startsWith("image/", ignoreCase = true) &&
                        (it.id.contains("cover", ignoreCase = true) || it.href.contains("cover", ignoreCase = true))
                }

            val coverFile = coverItem?.let { resolveHref(opfBaseDir, it.href) }?.takeIf { it.exists() }

            val fallbackTitle = queryDisplayName(context, sourceUri)
                ?.removeSuffix(".epub")
                ?.removeSuffix(".EPUB")
                ?.ifBlank { "Neznámá kniha" }
                ?: "Neznámá kniha"

            return BookItem(
                id = bookId,
                title = title.ifBlank { fallbackTitle }.trim(),
                author = author.ifBlank { "Neznámý autor" }.trim(),
                extractedDir = targetDir.absolutePath,
                coverPath = coverFile?.absolutePath,
                chapters = chapters,
                currentChapterIndex = 0,
                currentPageInChapter = 0,
                totalPagesInChapter = 1,
                chapterProgressRatio = 0.0,
                lastReadTimestamp = System.currentTimeMillis()
            )
        } catch (e: Exception) {
            targetDir.deleteRecursively()
            throw e
        }
    }

    private fun unzipSafely(context: Context, uri: Uri, destDir: File) {
        val canonicalDest = destDir.canonicalPath + File.separator
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Soubor nelze otevřít.")

        input.use { rawStream ->
            ZipInputStream(rawStream).use { zis ->
                var entry = zis.nextEntry
                var extractedAny = false
                while (entry != null) {
                    val outFile = File(destDir, entry.name)
                    val canonicalOut = outFile.canonicalPath
                    if (!canonicalOut.startsWith(canonicalDest)) {
                        throw SecurityException("Neplatná cesta v ZIP archivu: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        outFile.outputStream().use { fos ->
                            zis.copyTo(fos)
                        }
                        extractedAny = true
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
                require(extractedAny) { "Archiv je prázdný nebo není platný EPUB." }
            }
        }
    }

    private fun parseContainerOpfPath(containerFile: File): String? {
        FileInputStream(containerFile).use { fis ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(fis, "UTF-8")
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "rootfile") {
                    val fullPath = parser.getAttributeValue(null, "full-path")
                    if (!fullPath.isNullOrBlank()) {
                        return decodeHref(fullPath)
                    }
                }
                event = parser.next()
            }
        }
        return null
    }

    private fun parseOpf(
        opfFile: File,
        onTitle: (String) -> Unit,
        onAuthor: (String) -> Unit,
        onCoverMeta: (String) -> Unit,
        onManifestItem: (ManifestItem) -> Unit,
        onSpineToc: (String) -> Unit,
        onSpineItemRef: (String) -> Unit
    ) {
        FileInputStream(opfFile).use { fis ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(fis, "UTF-8")

            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (parser.name.lowercase()) {
                        "title" -> {
                            val text = readSafeText(parser).trim()
                            if (text.isNotBlank()) onTitle(text)
                        }
                        "creator" -> {
                            val text = readSafeText(parser).trim()
                            if (text.isNotBlank()) onAuthor(text)
                        }
                        "meta" -> {
                            val name = parser.getAttributeValue(null, "name")
                            val content = parser.getAttributeValue(null, "content")
                            if (name.equals("cover", ignoreCase = true) && !content.isNullOrBlank()) {
                                onCoverMeta(content)
                            }
                        }
                        "item" -> {
                            val id = parser.getAttributeValue(null, "id").orEmpty()
                            val href = parser.getAttributeValue(null, "href").orEmpty()
                            val mediaType = parser.getAttributeValue(null, "media-type").orEmpty()
                            val props = parser.getAttributeValue(null, "properties").orEmpty()
                            if (id.isNotBlank() && href.isNotBlank()) {
                                onManifestItem(ManifestItem(id, href, mediaType, props))
                            }
                        }
                        "spine" -> {
                            val toc = parser.getAttributeValue(null, "toc")
                            if (!toc.isNullOrBlank()) onSpineToc(toc)
                        }
                        "itemref" -> {
                            val idRef = parser.getAttributeValue(null, "idref")
                            val linear = parser.getAttributeValue(null, "linear")
                            if (!idRef.isNullOrBlank() && !linear.equals("no", ignoreCase = true)) {
                                onSpineItemRef(idRef)
                            }
                        }
                    }
                }
                event = parser.next()
            }
        }
    }

    private fun parseNcxToc(ncxFile: File, bookRoot: File, outMap: MutableMap<String, String>) {
        val baseDir = ncxFile.parentFile ?: bookRoot
        try {
            FileInputStream(ncxFile).use { fis ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                parser.setInput(fis, "UTF-8")

                var currentLabel: String? = null
                var inNavLabel = false
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> {
                            when (parser.name.lowercase()) {
                                "navlabel" -> inNavLabel = true
                                "text" -> if (inNavLabel) {
                                    currentLabel = readSafeText(parser).trim()
                                }
                                "content" -> {
                                    val src = parser.getAttributeValue(null, "src")
                                    if (!src.isNullOrBlank() && !currentLabel.isNullOrBlank()) {
                                        val cleanSrc = src.substringBefore('#')
                                        val resolved = resolveHref(baseDir, cleanSrc)
                                        if (resolved.exists()) {
                                            val rel = resolved.relativeTo(bookRoot).path.replace('\\', '/')
                                            outMap.putIfAbsent(rel, currentLabel!!)
                                        }
                                    }
                                }
                            }
                        }
                        XmlPullParser.END_TAG -> {
                            if (parser.name.equals("navlabel", ignoreCase = true)) {
                                inNavLabel = false
                            }
                        }
                    }
                    event = parser.next()
                }
            }
        } catch (_: Exception) {
            // Fallback titles will be used if NCX is malformed
        }
    }

    private fun parseEpub3Nav(navFile: File, bookRoot: File, outMap: MutableMap<String, String>) {
        val baseDir = navFile.parentFile ?: bookRoot
        try {
            val content = navFile.readText(Charsets.UTF_8)
            val linkRegex = Regex(
                "<a[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            )
            for (match in linkRegex.findAll(content)) {
                val rawHref = match.groupValues[1].substringBefore('#').trim()
                val label = match.groupValues[2]
                    .replace(Regex("<[^>]+>"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (rawHref.isNotBlank() && label.isNotBlank()) {
                    val resolved = resolveHref(baseDir, rawHref)
                    if (resolved.exists()) {
                        val rel = resolved.relativeTo(bookRoot).path.replace('\\', '/')
                        outMap.putIfAbsent(rel, label)
                    }
                }
            }
        } catch (_: Exception) {
            // Fallback titles will be used
        }
    }

    private fun extractHtmlTitle(chapterFile: File): String? {
        return try {
            val headText = chapterFile.bufferedReader(Charsets.UTF_8).use { reader ->
                val buf = CharArray(4096)
                val read = reader.read(buf)
                if (read > 0) String(buf, 0, read) else ""
            }
            val headingRegex = Regex(
                "<h[1-3][^>]*>(.*?)</h[1-3]>",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            )
            val match = headingRegex.find(headText)
            val raw = match?.groupValues?.get(1)
                ?.replace(Regex("<[^>]+>"), " ")
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
            raw?.takeIf { it.length in 2..90 }
        } catch (_: Exception) {
            null
        }
    }

    private fun readSafeText(parser: XmlPullParser): String {
        return if (parser.next() == XmlPullParser.TEXT) {
            parser.text ?: ""
        } else {
            ""
        }
    }

    private fun resolveHref(baseDir: File, href: String): File {
        val decoded = decodeHref(href.substringBefore('#'))
        return File(baseDir, decoded).canonicalFile
    }

    private fun decodeHref(value: String): String {
        return try {
            URLDecoder.decode(value, "UTF-8")
        } catch (_: Exception) {
            value
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
