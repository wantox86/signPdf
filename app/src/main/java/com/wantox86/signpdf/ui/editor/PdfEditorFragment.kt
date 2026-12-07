package com.wantox86.signpdf.ui.editor

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.android.material.snackbar.Snackbar
import com.wantox86.signpdf.R
import com.wantox86.signpdf.databinding.FragmentPdfEditorBinding
import com.wantox86.signpdf.domain.model.OverlayType
import com.wantox86.signpdf.ui.common.applyBottomSystemBarMargin
import com.wantox86.signpdf.ui.common.applyTopSystemBarPadding
import com.wantox86.signpdf.ui.signature.SignaturePickerBottomSheet
import com.wantox86.signpdf.ui.signature.SignatureViewModel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class PdfEditorFragment : Fragment() {
    private var _binding: FragmentPdfEditorBinding? = null
    private val binding get() = _binding!!
    private val viewModel: PdfEditorViewModel by viewModels()
    private val signatureViewModel: SignatureViewModel by activityViewModels()
    private val adapter = PdfPageAdapter()
    private var pendingImportType: OverlayType = OverlayType.TTD
    private var awaitingOverlayType: OverlayType? = null
    private var awaitingPreviousBitmapRef: Any? = null
    private var pendingTargetPageIndex: Int? = null
    private var progressDialog: AlertDialog? = null
    private var totalPages: Int = 0
    private var activePageIndex: Int = 0
    private var hasUserSelectedPage: Boolean = false
    private var lastKnownOverlayIds: Set<String> = emptySet()
    private var currentZoomPercent: Int = 100

    private val importImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            signatureViewModel.importFromUri(uri, pendingImportType)
        } else {
            clearAwaitingOverlay()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentPdfEditorBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.toolbarEditor.applyTopSystemBarPadding()
        binding.floatingDock.applyBottomSystemBarMargin()
        binding.recyclerPdfPages.adapter = adapter
        // notifyItemChanged() default-nya mainin change-animation (crossfade ke ViewHolder
        // pengganti) -- kalau itu kejadian di item yang overlay-nya lagi disentuh, view penerima
        // touch di-swap di tengah gesture dan drag-nya putus. Matikan biar rebind terjadi
        // in-place di holder yang sama.
        (binding.recyclerPdfPages.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        // Overlay sekarang jadi bagian dari tiap item halaman (lihat PdfPageAdapter /
        // SignatureOverlayView) -- callback ini udah dikasih tau pageIndex halaman yang bener
        // dari adapter, nggak perlu nebak/remap pakai currentPageIndex() lagi kayak desain lama
        // (yang jadi sumber bug overlay ke-taruh di halaman salah pas scroll).
        adapter.onOverlaysChangedForPage = { pageIndex, overlaysForThatPage ->
            viewModel.updateOverlaysForPage(pageIndex, overlaysForThatPage)
        }

        // Tap area kosong di halaman mana pun memilih halaman itu sebagai target TTD/paraf
        // (penting untuk dokumen pendek / landscape yang 2 halamannya muat sekaligus di layar).
        adapter.onPageTapped = { pageIndex ->
            selectActivePage(pageIndex, fromUser = true)
        }

        adapter.onOverlaySelectionChanged = { pageIndex, selectedId ->
            if (selectedId != null) {
                selectActivePage(pageIndex, fromUser = true)
            }
        }

        binding.recyclerPdfPages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                syncActivePageFromScroll(dy)
                updateDocumentMeta()
            }
        })

        binding.zoomableContainer.shouldDisallowZoom = {
            adapter.hasSelectedOverlay()
        }

        binding.zoomableContainer.onScaleChanged = { scale ->
            currentZoomPercent = (scale * 100f).roundToInt()
            updateDocumentMeta()
        }

        binding.btnBack.setOnClickListener {
            findNavController().navigateUp()
        }

        binding.btnExport.setOnClickListener {
            viewModel.export()
        }

        binding.btnUndo.setOnClickListener {
            viewModel.undoOverlay()
        }

        binding.btnRedo.setOnClickListener {
            viewModel.redoOverlay()
        }

        binding.btnDockSign.setOnClickListener {
            // Bersihin state awaiting sisa dari flow import/canvas yang dibatalkan sebelumnya
            // biar saveBitmapNow() dari inline draw tidak memicu addOverlay() dua kali.
            clearAwaitingOverlay()
            SignaturePickerBottomSheet.newInstance(
                overlayType = OverlayType.TTD,
                hasSavedSignature = signatureViewModel.ttdBitmap.value != null,
                totalPages = totalPages.coerceAtLeast(1),
                targetPageIndex = currentPageIndex()
            ).show(parentFragmentManager, "signature_picker_ttd")
        }

        binding.btnDockInitial.setOnClickListener {
            clearAwaitingOverlay()
            SignaturePickerBottomSheet.newInstance(
                overlayType = OverlayType.PARAF,
                hasSavedSignature = signatureViewModel.parafBitmap.value != null,
                totalPages = totalPages.coerceAtLeast(1),
                targetPageIndex = currentPageIndex()
            ).show(parentFragmentManager, "signature_picker_paraf")
        }

        parentFragmentManager.setFragmentResultListener(
            SignaturePickerBottomSheet.RESULT_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            val action = bundle.getString("action") ?: return@setFragmentResultListener
            val typeName = bundle.getString("type") ?: OverlayType.TTD.name
            val overlayType = OverlayType.valueOf(typeName)
            val chosenPage = bundle.getInt(
                SignaturePickerBottomSheet.RESULT_PAGE_INDEX,
                currentPageIndex()
            ).coerceIn(0, (totalPages - 1).coerceAtLeast(0))
            selectActivePage(chosenPage, fromUser = true)

            when (action) {
                "canvas" -> {
                    awaitingOverlayType = overlayType
                    pendingTargetPageIndex = chosenPage
                    awaitingPreviousBitmapRef = when (overlayType) {
                        OverlayType.TTD -> signatureViewModel.ttdBitmap.value
                        OverlayType.PARAF -> signatureViewModel.parafBitmap.value
                    }
                    findNavController().navigate(
                        R.id.signatureCanvasFragment,
                        bundleOf("type" to overlayType.name)
                    )
                }

                "import" -> {
                    awaitingOverlayType = overlayType
                    pendingTargetPageIndex = chosenPage
                    awaitingPreviousBitmapRef = when (overlayType) {
                        OverlayType.TTD -> signatureViewModel.ttdBitmap.value
                        OverlayType.PARAF -> signatureViewModel.parafBitmap.value
                    }
                    pendingImportType = overlayType
                    importImageLauncher.launch("image/*")
                }

                "saved" -> {
                    clearAwaitingOverlay()
                    val savedBitmap = when (overlayType) {
                        OverlayType.TTD -> signatureViewModel.ttdBitmap.value
                        OverlayType.PARAF -> signatureViewModel.parafBitmap.value
                    }
                    if (savedBitmap != null) {
                        viewModel.addOverlay(overlayType, savedBitmap, chosenPage)
                    } else {
                        Snackbar.make(
                            binding.root,
                            getString(R.string.no_saved_signature),
                            Snackbar.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }

        parentFragmentManager.setFragmentResultListener(
            ExportBottomSheet.RESULT_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            val action = bundle.getString(ExportBottomSheet.RESULT_ACTION)
                ?: return@setFragmentResultListener
            if (action == ExportBottomSheet.ACTION_PREVIEW) {
                val filePath = bundle.getString(ExportBottomSheet.RESULT_FILE_PATH)
                    ?: return@setFragmentResultListener
                val firstSignedPage = bundle.getInt(ExportBottomSheet.RESULT_FIRST_SIGNED_PAGE, 0)
                findNavController().navigate(
                    R.id.action_pdfEditorFragment_to_pdfPreviewFragment,
                    bundleOf(
                        "filePath" to filePath,
                        "firstSignedPage" to firstSignedPage
                    )
                )
            }
        }

        val pdfUri = arguments?.getString("pdfUri")
        pdfUri?.let { viewModel.loadPdf(it) }

        // viewLifecycleOwner.lifecycleScope + repeatOnLifecycle (bukan lifecycleScope Fragment +
        // launchWhenStarted): lifecycleScope milik Fragment BERTAHAN lintas re-create view (mis.
        // balik dari back-stack), jadi launchWhenStarted lama nggak pernah ke-cancel -- tiap kali
        // Fragment ini kelihatan lagi, collector BARU numpuk di atas yang lama. repeatOnLifecycle
        // terikat viewLifecycleOwner, otomatis cancel bersih tiap onDestroyView.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.documentTitle.collectLatest { title ->
                        binding.tvDocumentTitle.text = title
                    }
                }

                launch {
                    viewModel.pages.collectLatest { pages ->
                        totalPages = pages.size
                        activePageIndex = activePageIndex.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
                        updateDocumentMeta()
                        binding.recyclerPdfPages.post {
                            if (_binding != null) {
                                adapter.setPages(pages)
                                if (totalPages > 1) adapter.setActivePage(activePageIndex)
                            }
                        }
                    }
                }

                launch {
                    viewModel.isLoadingPages.collectLatest { loading ->
                        binding.progressLoadingPages.visibility = if (loading) View.VISIBLE else View.GONE
                        // Disable tombol tambah sampe render semua halaman kelar biar ukuran
                        // halaman sudah pasti benar sebelum overlay ditempatkan.
                        binding.btnDockSign.isEnabled = !loading
                        binding.btnDockInitial.isEnabled = !loading
                        binding.btnDockInitial.alpha = if (loading) 0.4f else 1f
                        binding.btnExport.isEnabled = !loading
                    }
                }

                launch {
                    viewModel.canUndo.collectLatest { enabled ->
                        binding.btnUndo.isEnabled = enabled
                        binding.btnUndo.alpha = if (enabled) 1f else 0.35f
                    }
                }

                launch {
                    viewModel.canRedo.collectLatest { enabled ->
                        binding.btnRedo.isEnabled = enabled
                        binding.btnRedo.alpha = if (enabled) 1f else 0.35f
                    }
                }

                launch {
                    viewModel.overlays.collectLatest { overlays ->
                        val newlyAdded = overlays.lastOrNull { it.id !in lastKnownOverlayIds }
                        lastKnownOverlayIds = overlays.map { it.id }.toSet()
                        adapter.setOverlays(overlays)
                        // Otomatis pilih overlay yang baru saja ditambahkan biar user langsung
                        // melihat handle resize & bisa drag/pinch tanpa perlu tap ekstra.
                        if (newlyAdded != null) {
                            adapter.selectOverlay(newlyAdded.pageIndex, newlyAdded.id)
                            selectActivePage(newlyAdded.pageIndex, fromUser = true)
                        }
                    }
                }

                launch {
                    signatureViewModel.ttdBitmap.collectLatest { bitmap ->
                        if (
                            awaitingOverlayType == OverlayType.TTD &&
                            bitmap != null &&
                            bitmap !== awaitingPreviousBitmapRef
                        ) {
                            val target = pendingTargetPageIndex ?: currentPageIndex()
                            viewModel.addOverlay(OverlayType.TTD, bitmap, target)
                            clearAwaitingOverlay()
                        }
                    }
                }

                launch {
                    signatureViewModel.parafBitmap.collectLatest { bitmap ->
                        if (
                            awaitingOverlayType == OverlayType.PARAF &&
                            bitmap != null &&
                            bitmap !== awaitingPreviousBitmapRef
                        ) {
                            val target = pendingTargetPageIndex ?: currentPageIndex()
                            viewModel.addOverlay(OverlayType.PARAF, bitmap, target)
                            clearAwaitingOverlay()
                        }
                    }
                }

                launch {
                    viewModel.exportState.collectLatest { state ->
                        when (state) {
                            is ExportState.Idle -> hideProgress()
                            is ExportState.Loading -> showProgress()
                            is ExportState.Success -> {
                                hideProgress()
                                if (parentFragmentManager.findFragmentByTag(ExportBottomSheet.TAG) == null) {
                                    ExportBottomSheet.newInstance(
                                        filePath = state.file.absolutePath,
                                        firstSignedPage = state.firstSignedPage
                                    ).show(parentFragmentManager, ExportBottomSheet.TAG)
                                }
                                viewModel.resetExportState()
                            }

                            is ExportState.Error -> {
                                hideProgress()
                                Snackbar.make(binding.root, state.message, Snackbar.LENGTH_LONG).show()
                                viewModel.resetExportState()
                            }
                        }
                    }
                }

                launch {
                    viewModel.loadError.collectLatest { errorMessage ->
                        if (errorMessage != null) {
                            AlertDialog.Builder(requireContext())
                                .setTitle("Error")
                                .setMessage(errorMessage)
                                .setCancelable(false)
                                .setPositiveButton("OK") { _, _ ->
                                    viewModel.clearLoadError()
                                    findNavController().navigateUp()
                                }
                                .show()
                        }
                    }
                }
            }
        }
    }

    private fun updateDocumentMeta() {
        val currentBinding = _binding ?: return
        if (totalPages <= 0) {
            currentBinding.tvDocumentMeta.text = ""
            return
        }
        val pageNumber = (currentPageIndex() + 1).coerceIn(1, totalPages)
        currentBinding.tvDocumentMeta.text = getString(
            R.string.editor_page_meta,
            pageNumber,
            totalPages,
            currentZoomPercent
        )
    }

    private fun selectActivePage(pageIndex: Int, fromUser: Boolean) {
        if (totalPages <= 0) return
        val clamped = pageIndex.coerceIn(0, totalPages - 1)
        activePageIndex = clamped
        if (fromUser) hasUserSelectedPage = true
        if (totalPages > 1) postActivePageToAdapter(clamped)
        updateDocumentMeta()
    }

    private fun postActivePageToAdapter(pageIndex: Int) {
        val rv = _binding?.recyclerPdfPages ?: return
        if (rv.isComputingLayout || rv.scrollState != RecyclerView.SCROLL_STATE_IDLE) {
            rv.post {
                if (_binding != null && totalPages > 1) {
                    adapter.setActivePage(activePageIndex)
                }
            }
        } else {
            adapter.setActivePage(pageIndex)
        }
    }

    private fun syncActivePageFromScroll(dy: Int) {
        if (totalPages <= 1) return
        val layoutManager = binding.recyclerPdfPages.layoutManager as? LinearLayoutManager ?: return
        val first = layoutManager.findFirstVisibleItemPosition()
        val last = layoutManager.findLastVisibleItemPosition()
        if (first < 0) return

        // Jika user secara eksplisit sudah memilih halaman (via tap atau picker) dan halaman itu
        // masih terlihat di layar, pertahankan pilihannya (penting saat 2 halaman pendek muat
        // sekaligus di viewport).
        if (hasUserSelectedPage && activePageIndex in first..last) return

        val dominant = dominantVisiblePageIndex(layoutManager, first, last, dy)
        if (dominant != activePageIndex) {
            hasUserSelectedPage = false
            activePageIndex = dominant
            // onScrolled bisa dipanggil saat RecyclerView masih di tengah layout/scroll pass,
            // jadi post() agar notifyItemChanged tidak melempar IllegalStateException.
            binding.recyclerPdfPages.post {
                if (_binding != null && totalPages > 1) {
                    adapter.setActivePage(activePageIndex)
                }
            }
        }
    }

    private fun currentPageIndex(): Int {
        if (totalPages <= 0) return 0
        if (hasUserSelectedPage && activePageIndex in 0 until totalPages) {
            return activePageIndex
        }
        val layoutManager = binding.recyclerPdfPages.layoutManager as? LinearLayoutManager
            ?: return activePageIndex.coerceIn(0, totalPages - 1)
        val first = layoutManager.findFirstVisibleItemPosition()
        val last = layoutManager.findLastVisibleItemPosition()
        if (first < 0) return activePageIndex.coerceIn(0, totalPages - 1)
        return dominantVisiblePageIndex(layoutManager, first, last, dy = 0)
    }

    private fun dominantVisiblePageIndex(
        layoutManager: LinearLayoutManager,
        first: Int,
        last: Int,
        dy: Int
    ): Int {
        val recyclerHeight = binding.recyclerPdfPages.height
        val atBottom = !binding.recyclerPdfPages.canScrollVertically(1)
        var bestIndex = first
        var bestVisibleHeight = -1
        for (index in first..last) {
            val itemView = layoutManager.findViewByPosition(index) ?: continue
            val visibleTop = maxOf(itemView.top, 0)
            val visibleBottom = minOf(itemView.bottom, recyclerHeight)
            val visibleHeight = visibleBottom - visibleTop
            val wins = visibleHeight > bestVisibleHeight ||
                (atBottom && dy > 0 && visibleHeight == bestVisibleHeight)
            if (wins) {
                bestVisibleHeight = visibleHeight
                bestIndex = index
            }
        }
        return bestIndex
    }

    private fun showProgress() {
        if (progressDialog?.isShowing == true) return
        progressDialog = AlertDialog.Builder(requireContext())
            .setView(ProgressBar(requireContext()))
            .setCancelable(false)
            .create()
        progressDialog?.show()
    }

    private fun hideProgress() {
        progressDialog?.dismiss()
        progressDialog = null
    }

    private fun clearAwaitingOverlay() {
        awaitingOverlayType = null
        awaitingPreviousBitmapRef = null
        pendingTargetPageIndex = null
    }

    override fun onDestroyView() {
        hideProgress()
        super.onDestroyView()
        _binding = null
    }
}
