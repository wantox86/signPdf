package com.wantox86.signpdf.ui.editor

import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.wantox86.signpdf.R
import com.wantox86.signpdf.databinding.ItemPdfPageBinding
import com.wantox86.signpdf.domain.model.SignatureOverlay

class PdfPageAdapter : RecyclerView.Adapter<PdfPageAdapter.PdfPageViewHolder>() {
    private val pages = mutableListOf<Bitmap?>()
    private var overlaysByPage: Map<Int, List<SignatureOverlay>> = emptyMap()

    // -1 = tidak menampilkan indikator halaman aktif (dipakai layar Preview read-only).
    private var activePageIndex: Int = -1
    private var selectedOverlayPageIndex: Int = -1
    private var selectedOverlayId: String? = null

    var onOverlaysChangedForPage: (Int, List<SignatureOverlay>) -> Unit = { _, _ -> }
    var onPageTapped: (Int) -> Unit = {}
    var onOverlaySelectionChanged: (Int, String?) -> Unit = { _, _ -> }

    fun hasSelectedOverlay(): Boolean = selectedOverlayId != null

    fun setActivePage(pageIndex: Int) {
        val normalized = if (pages.size > 1 && pageIndex in pages.indices) pageIndex else -1
        if (activePageIndex == normalized) return
        val old = activePageIndex
        activePageIndex = normalized
        if (old in pages.indices) notifyItemChanged(old)
        if (activePageIndex in pages.indices) notifyItemChanged(activePageIndex)
    }

    fun selectOverlay(pageIndex: Int, overlayId: String?) {
        val oldPage = selectedOverlayPageIndex
        val oldId = selectedOverlayId
        if (oldPage == pageIndex && oldId == overlayId) return
        selectedOverlayPageIndex = if (overlayId != null) pageIndex else -1
        selectedOverlayId = overlayId
        if (oldPage in pages.indices && oldPage != pageIndex) notifyItemChanged(oldPage)
        if (pageIndex in pages.indices) notifyItemChanged(pageIndex)
    }

    fun setPages(newPages: List<Bitmap?>) {
        if (pages.size != newPages.size) {
            pages.clear()
            pages.addAll(newPages)
            if (pages.size <= 1) activePageIndex = -1
            notifyDataSetChanged()
            return
        }

        for (index in newPages.indices) {
            if (pages[index] !== newPages[index]) {
                pages[index] = newPages[index]
                notifyItemChanged(index)
            }
        }
    }

    fun setOverlays(allOverlays: List<SignatureOverlay>) {
        val newMap = allOverlays.groupBy { it.pageIndex }
        if (newMap == overlaysByPage) return
        val changedPages = (newMap.keys + overlaysByPage.keys)
            .filter { newMap[it] != overlaysByPage[it] }
        overlaysByPage = newMap
        if (selectedOverlayId != null && allOverlays.none { it.id == selectedOverlayId }) {
            selectedOverlayId = null
            selectedOverlayPageIndex = -1
        }
        changedPages.forEach { pageIndex ->
            if (pageIndex in pages.indices) notifyItemChanged(pageIndex)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PdfPageViewHolder {
        val binding = ItemPdfPageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return PdfPageViewHolder(binding)
    }

    override fun onBindViewHolder(holder: PdfPageViewHolder, position: Int) {
        holder.binding.signatureOverlayView.onOverlaysChanged = { newOverlaysForThisPage ->
            onOverlaysChangedForPage(position, newOverlaysForThisPage)
        }
        holder.binding.signatureOverlayView.onPageTapped = {
            onPageTapped(position)
        }
        holder.binding.signatureOverlayView.onSelectionChanged = { newSelectedId ->
            val previousPage = selectedOverlayPageIndex
            if (newSelectedId != null) {
                selectedOverlayId = newSelectedId
                selectedOverlayPageIndex = position
                if (previousPage in pages.indices && previousPage != position) {
                    notifyItemChanged(previousPage)
                }
            } else if (selectedOverlayPageIndex == position) {
                selectedOverlayId = null
                selectedOverlayPageIndex = -1
            }
            onOverlaySelectionChanged(position, newSelectedId)
        }
        val selectedForThisPage = if (selectedOverlayPageIndex == position) selectedOverlayId else null
        val isActive = pages.size > 1 && position == activePageIndex
        holder.bind(pages[position], overlaysByPage[position].orEmpty(), selectedForThisPage, position, isActive)
    }

    override fun getItemCount(): Int = pages.size

    override fun onViewRecycled(holder: PdfPageViewHolder) {
        super.onViewRecycled(holder)
        holder.recycle()
    }

    class PdfPageViewHolder(val binding: ItemPdfPageBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(
            bitmap: Bitmap?,
            overlaysForPage: List<SignatureOverlay>,
            selectedOverlayId: String?,
            pageIndex: Int,
            isActivePage: Boolean
        ) {
            if (bitmap == null) {
                binding.imgPdfPage.setImageDrawable(null)
                binding.viewSkeleton.visibility = View.VISIBLE
                binding.signatureOverlayView.setOverlays(emptyList())
                binding.signatureOverlayView.clearSelection()
            } else {
                binding.viewSkeleton.visibility = View.GONE
                binding.imgPdfPage.setImageBitmap(bitmap)
                binding.signatureOverlayView.setPageBitmapSize(bitmap.width, bitmap.height)
                binding.signatureOverlayView.setOverlays(overlaysForPage)
                binding.signatureOverlayView.selectOverlay(selectedOverlayId)
            }
            binding.viewActivePageBorder.visibility = if (isActivePage) View.VISIBLE else View.GONE
            binding.tvActivePageBadge.visibility = if (isActivePage) View.VISIBLE else View.GONE
            if (isActivePage) {
                binding.tvActivePageBadge.text =
                    binding.root.context.getString(R.string.active_page_badge, pageIndex + 1)
            }
        }

        fun recycle() {
            binding.imgPdfPage.setImageDrawable(null)
        }
    }
}
