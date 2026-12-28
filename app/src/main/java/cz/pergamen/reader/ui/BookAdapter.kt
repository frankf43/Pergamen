package cz.pergamen.reader.ui

import android.graphics.BitmapFactory
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import cz.pergamen.reader.data.BookItem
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
