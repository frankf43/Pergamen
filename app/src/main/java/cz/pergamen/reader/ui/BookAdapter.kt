package cz.pergamen.reader.ui

import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import cz.pergamen.reader.data.BookItem
import cz.pergamen.reader.data.DarkPergamenPalette
import cz.pergamen.reader.databinding.ItemBookBinding
import java.io.File

class BookAdapter(
    private val onBookClick: (BookItem) -> Unit,
    private val onDeleteClick: (BookItem) -> Unit
) : RecyclerView.Adapter<BookAdapter.BookViewHolder>() {

    private data class CoverPalette(
        val coverColor: Int,
        val spineColor: Int
    )

    private val items = mutableListOf<BookItem>()
    private var darkMode = false

    // Easter egg: knihy začínající na "P" mají přesný vzhled ikony aplikace Pergamen
    private val pergamenCover = CoverPalette(
        coverColor = 0xFF683E23.toInt(),
        spineColor = 0xFF512F1A.toInt()
    )

    private val otherCovers = listOf(
        CoverPalette(0xFF6B2737.toInt(), 0xFF501B28.toInt()), // Vínová
        CoverPalette(0xFF2E4E3F.toInt(), 0xFF20392D.toInt()), // Lesní zelená
        CoverPalette(0xFF33475B.toInt(), 0xFF243444.toInt()), // Břidlicově modrá
        CoverPalette(0xFF595232.toInt(), 0xFF423D24.toInt()), // Olivová
        CoverPalette(0xFF4E3859.toInt(), 0xFF3A2843.toInt())  // Švestková
    )

    fun submitList(newItems: List<BookItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    fun setDarkMode(enabled: Boolean) {
        if (darkMode == enabled) return
        darkMode = enabled
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): BookViewHolder {
        val binding = ItemBookBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return BookViewHolder(binding)
    }

    override fun onBindViewHolder(holder: BookViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class BookViewHolder(
        private val binding: ItemBookBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            binding.coverContainer.clipToOutline = true
        }

        fun bind(book: BookItem) {
            val density = binding.root.resources.displayMetrics.density
            val cardBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f * density
                if (darkMode) {
                    setColor(Color.parseColor(DarkPergamenPalette.SURFACE_HEX))
                    setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor(DarkPergamenPalette.BORDER_HEX))
                } else {
                    setColor(0xFFFAF2E2.toInt())
                    setStroke((1f * density).toInt().coerceAtLeast(1), 0xFFDDD0B6.toInt())
                }
            }
            binding.root.background = cardBg

            binding.tvBookTitle.setTextColor(
                if (darkMode) Color.parseColor(DarkPergamenPalette.TEXT_HEX) else 0xFF1A1612.toInt()
            )
            binding.tvBookAuthor.setTextColor(
                if (darkMode) Color.parseColor(DarkPergamenPalette.TEXT_SECONDARY_HEX) else 0xFF5A4D3F.toInt()
            )
            binding.tvProgressText.setTextColor(
                if (darkMode) Color.parseColor(DarkPergamenPalette.TEXT_MUTED_HEX) else 0xFF877865.toInt()
            )
            binding.btnDelete.imageTintList = ColorStateList.valueOf(
                if (darkMode) Color.parseColor(DarkPergamenPalette.TEXT_MUTED_HEX) else 0xFF877865.toInt()
            )
            binding.pbProgress.progressTintList = ColorStateList.valueOf(
                if (darkMode) Color.parseColor(DarkPergamenPalette.ACCENT_HEX) else 0xFF6B2737.toInt()
            )
            binding.pbProgress.progressBackgroundTintList = ColorStateList.valueOf(
                if (darkMode) Color.parseColor(DarkPergamenPalette.BORDER_HEX) else 0xFFDFD2B8.toInt()
            )

            binding.tvBookTitle.text = book.title
            binding.tvBookAuthor.text = book.author

            val percent = book.overallProgressPercent()
            binding.pbProgress.progress = percent
            val currentChapNum = (book.currentChapterIndex + 1).coerceAtMost(book.chapters.size.coerceAtLeast(1))
            binding.tvProgressText.text = if (percent == 0 && book.currentChapterIndex == 0 && book.currentPageInChapter == 0) {
                "Nepřečteno • ${book.chapters.size} kapitol"
            } else {
                "$percent % • Kapitola $currentChapNum z ${book.chapters.size}"
            }

            val coverFile = book.coverPath?.let { File(it) }?.takeIf { it.exists() }
            if (coverFile != null) {
                val bitmap = BitmapFactory.decodeFile(coverFile.absolutePath)
                if (bitmap != null) {
                    binding.ivCover.setImageBitmap(bitmap)
                    binding.ivCover.visibility = View.VISIBLE
                    binding.fallbackCover.visibility = View.GONE
                } else {
                    showFallbackCover(book)
                }
            } else {
                showFallbackCover(book)
            }

            binding.root.setOnClickListener { onBookClick(book) }
            binding.btnDelete.setOnClickListener { onDeleteClick(book) }
        }

        private fun showFallbackCover(book: BookItem) {
            binding.ivCover.visibility = View.GONE
            binding.fallbackCover.visibility = View.VISIBLE

            val initial = book.title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "P"
            binding.tvCoverInitial.text = initial

            val palette = if (initial == "P") {
                pergamenCover
            } else {
                val colorIndex = (book.title.hashCode() and 0x7FFFFFFF) % otherCovers.size
                otherCovers[colorIndex]
            }

            binding.fallbackCover.setBackgroundColor(palette.coverColor)
            binding.vCoverSpine.setBackgroundColor(palette.spineColor)
        }
    }
}
