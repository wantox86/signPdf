package com.wantox86.signpdf.ui.editor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import com.wantox86.signpdf.domain.model.SignatureOverlay
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Overlay TTD/paraf buat SATU halaman -- anak langsung dari item_pdf_page.xml.
 *
 * Mendukung 2 cara resize yang tidak bentrok dengan zoom halaman:
 * 1. Drag handle pojok kanan-bawah (1 jari, aspect ratio terkunci, hit target 48dp).
 * 2. Pinch 2 jari di mana saja pada halaman selama ada overlay yang sedang selected
 *    (ZoomableContainer menahan zoom halaman saat overlay selected).
 * Tap area kosong akan meng-unselect overlay (sehingga pinch 2 jari kembali men-zoom
 * halaman) sekaligus memilih halaman ini sebagai halaman aktif.
 */
class SignatureOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private enum class InteractionMode {
        NONE,
        DRAG_PENDING,
        DRAGGING,
        RESIZING_HANDLE,
        PINCH_RESIZING,
        CLOSE_TAP_CANDIDATE,
        EMPTY_WHILE_SELECTED,
        PAGE_TAP_CANDIDATE
    }

    var onOverlaysChanged: (List<SignatureOverlay>) -> Unit = {}
    var onSelectionChanged: (String?) -> Unit = {}
    var onPageTapped: () -> Unit = {}

    private val overlays = mutableListOf<SignatureOverlay>()
    private var selectedOverlayId: String? = null
    private var interactionMode: InteractionMode = InteractionMode.NONE
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var downScreenX = 0f
    private var downScreenY = 0f
    private var downRawX = 0f
    private var downRawY = 0f
    private var closeCandidateOverlayId: String? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    // Anchor & baseline untuk drag corner resize handle (aspect ratio terkunci, tanpa loncatan).
    private var resizeAnchorX = 0f
    private var resizeAnchorY = 0f
    private var resizeStartWidth = 0f
    private var resizeAspectRatio = 0.35f
    private var resizeStartTouchX = 0f
    private var resizeStartTouchY = 0f

    // Commit perubahan drag/resize ke luar SEKALI pas gesture selesai (ACTION_UP/CANCEL).
    private var hasPendingCommit = false

    private var bitmapWidth = 0f
    private var bitmapHeight = 0f

    fun setPageBitmapSize(width: Int, height: Int) {
        bitmapWidth = width.toFloat()
        bitmapHeight = height.toFloat()
        invalidate()
    }

    fun hasSelectedOverlay(): Boolean = selectedOverlayId != null

    fun selectOverlay(id: String?) {
        val resolved = if (id != null && overlays.any { it.id == id }) id else null
        if (selectedOverlayId != resolved) {
            selectedOverlayId = resolved
            invalidate()
        }
    }

    fun clearSelection() {
        if (selectedOverlayId != null) {
            selectedOverlayId = null
            invalidate()
        }
    }

    private fun updateSelection(newId: String?) {
        if (selectedOverlayId != newId) {
            selectedOverlayId = newId
            onSelectionChanged(newId)
            invalidate()
        }
    }

    private fun scale(): Float {
        if (bitmapWidth <= 0f || width <= 0) return 1f
        return width.toFloat() / bitmapWidth
    }

    // Konversi ukuran dp layar -> ruang koordinat bitmap agar kontrol UI (handle, tombol X,
    // border, hit target) ukurannya selalu konsisten di layar berapa pun resolusi bitmap PDF.
    private fun dpToBitmap(dp: Float): Float {
        val px = dp * resources.displayMetrics.density
        val s = scale()
        return if (s > 0f) px / s else px
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#2563EB")
    }

    private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#2563EB")
    }

    private val controlRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
    }

    private val controlGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val closeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#EF4444")
    }

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                return applyPinchScale(detector.scaleFactor)
            }
        }
    )

    internal fun applyPinchScale(factor: Float): Boolean {
        val selected = selectedOverlay() ?: return false
        if (factor <= 0f || !factor.isFinite()) return false
        val aspectRatio = if (selected.width > 0f) selected.height / selected.width else 0.35f
        val minW = minWidthFor(aspectRatio)
        val maxW = maxWidthOnPage(aspectRatio)
        val newWidth = (selected.width * factor).coerceIn(minW, maxW)
        val newHeight = newWidth * aspectRatio
        val centerX = selected.x + selected.width / 2f
        val centerY = selected.y + selected.height / 2f
        updateOverlay(
            selected.copy(
                x = centerX - newWidth / 2f,
                y = centerY - newHeight / 2f,
                width = newWidth,
                height = newHeight
            )
        )
        return true
    }

    fun setOverlays(list: List<SignatureOverlay>) {
        overlays.clear()
        overlays.addAll(list)
        if (selectedOverlayId != null && overlays.none { it.id == selectedOverlayId }) {
            selectedOverlayId = null
            onSelectionChanged(null)
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val s = scale()
        val borderStroke = dpToBitmap(2f)
        borderPaint.strokeWidth = borderStroke
        borderPaint.pathEffect = DashPathEffect(floatArrayOf(dpToBitmap(6f), dpToBitmap(4f)), 0f)
        controlRingPaint.strokeWidth = dpToBitmap(2f)
        controlGlyphPaint.strokeWidth = dpToBitmap(2f)

        val handleRadius = dpToBitmap(11f)
        val closeRadius = dpToBitmap(10f)

        canvas.save()
        canvas.scale(s, s)
        overlays.forEach { overlay ->
            val dst = overlayRect(overlay)
            canvas.drawBitmap(overlay.bitmap, null, dst, null)

            if (overlay.id == selectedOverlayId) {
                canvas.drawRect(dst, borderPaint)

                // Handle resize di pojok kanan-bawah (ikon panah diagonal ↖↘)
                val hx = dst.right
                val hy = dst.bottom
                canvas.drawCircle(hx, hy, handleRadius, handleFillPaint)
                canvas.drawCircle(hx, hy, handleRadius, controlRingPaint)
                drawDiagonalArrows(canvas, hx, hy, handleRadius * 0.45f)

                // Tombol hapus (X) di pojok KIRI-ATAS (berseberangan diagonal dengan handle
                // resize kanan-bawah supaya tidak pernah tumpang tindih pada TTD/paraf kecil).
                val cx = dst.left
                val cy = dst.top
                canvas.drawCircle(cx, cy, closeRadius, closeFillPaint)
                canvas.drawCircle(cx, cy, closeRadius, controlRingPaint)
                val xOff = closeRadius * 0.38f
                canvas.drawLine(cx - xOff, cy - xOff, cx + xOff, cy + xOff, controlGlyphPaint)
                canvas.drawLine(cx + xOff, cy - xOff, cx - xOff, cy + xOff, controlGlyphPaint)
            }
        }
        canvas.restore()
    }

    private fun drawDiagonalArrows(canvas: Canvas, cx: Float, cy: Float, arm: Float) {
        // Garis diagonal ↖↘ + ujung panah kecil di kedua sisi
        val head = arm * 0.65f
        canvas.drawLine(cx - arm, cy - arm, cx + arm, cy + arm, controlGlyphPaint)
        canvas.drawLine(cx + arm, cy + arm, cx + arm - head, cy + arm, controlGlyphPaint)
        canvas.drawLine(cx + arm, cy + arm, cx + arm, cy + arm - head, controlGlyphPaint)
        canvas.drawLine(cx - arm, cy - arm, cx - arm + head, cy - arm, controlGlyphPaint)
        canvas.drawLine(cx - arm, cy - arm, cx - arm, cy - arm + head, controlGlyphPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (selectedOverlayId != null && interactionMode != InteractionMode.RESIZING_HANDLE) {
            scaleDetector.onTouchEvent(event)
        }

        val s = scale()
        val touchX = if (s != 0f) event.x / s else event.x
        val touchY = if (s != 0f) event.y / s else event.y

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downScreenX = event.x
                downScreenY = event.y
                downRawX = event.rawX
                downRawY = event.rawY
                lastTouchX = touchX
                lastTouchY = touchY
                interactionMode = InteractionMode.NONE
                closeCandidateOverlayId = null

                val selected = selectedOverlay()
                if (selected != null) {
                    val selectedRect = overlayRect(selected)
                    val hitsResize = resizeHandleHitRect(selectedRect).contains(touchX, touchY)
                    val hitsClose = closeHitRect(selectedRect).contains(touchX, touchY)
                    if (hitsResize || hitsClose) {
                        val distResize = hypot(touchX - selectedRect.right, touchY - selectedRect.bottom)
                        val distClose = hypot(touchX - selectedRect.left, touchY - selectedRect.top)
                        // Jika dua-duanya masuk area sentuh pada paraf ekstra mungil, pilih sudut
                        // terdekat (tie -> resize agar tidak tidak sengaja menghapus).
                        if (hitsClose && (!hitsResize || distClose < distResize)) {
                            // Jangan hapus di ACTION_DOWN dan jangan disallow intercept:
                            // biarkan parent (RecyclerView / ZoomableContainer) tetap bebas
                            // scroll/pan jika user ternyata menggeser halaman.
                            interactionMode = InteractionMode.CLOSE_TAP_CANDIDATE
                            closeCandidateOverlayId = selected.id
                            return true
                        }
                        interactionMode = InteractionMode.RESIZING_HANDLE
                        resizeAnchorX = selected.x
                        resizeAnchorY = selected.y
                        resizeStartWidth = selected.width
                        resizeAspectRatio = if (selected.width > 0f) selected.height / selected.width else 0.35f
                        resizeStartTouchX = touchX
                        resizeStartTouchY = touchY
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }

                // 3. Sentuh badan overlay (pilih / mulai drag)
                val touched = overlays.asReversed().firstOrNull { hitTestRect(it).contains(touchX, touchY) }
                if (touched != null) {
                    updateSelection(touched.id)
                    interactionMode = InteractionMode.DRAG_PENDING
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }

                // 4. Sentuh area kosong pada halaman:
                // - Jika ada overlay selected -> tunggu ACTION_POINTER_DOWN (pinch resize di mana
                //   saja di halaman) atau ACTION_UP (tap bersih = deselect + pilih halaman).
                //   Jangan panggil disallowIntercept dulu agar 1-jari scroll vertikal tetap mulus.
                // - Jika tidak ada overlay selected -> kandidat tap pilih halaman aktif (scroll
                //   dan pinch-zoom halaman tetap bisa intercept normal).
                interactionMode = if (selectedOverlayId != null) {
                    InteractionMode.EMPTY_WHILE_SELECTED
                } else {
                    InteractionMode.PAGE_TAP_CANDIDATE
                }
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (selectedOverlayId != null && interactionMode != InteractionMode.RESIZING_HANDLE) {
                    closeCandidateOverlayId = null
                    interactionMode = InteractionMode.PINCH_RESIZING
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }

            MotionEvent.ACTION_MOVE -> {
                when (interactionMode) {
                    InteractionMode.RESIZING_HANDLE -> {
                        val selected = selectedOverlay() ?: return false
                        val dx = touchX - resizeStartTouchX
                        val dy = touchY - resizeStartTouchY
                        // Proyeksikan gerakan jari ke sumbu diagonal (1, aspectRatio) agar
                        // mulus saat ditarik ke kanan, ke bawah, atau diagonal tanpa loncat.
                        val denom = 1f + resizeAspectRatio * resizeAspectRatio
                        val widthDelta = (dx + dy * resizeAspectRatio) / denom
                        val minW = minWidthFor(resizeAspectRatio)
                        val maxW = maxWidthFromAnchor(resizeAnchorX, resizeAnchorY, resizeAspectRatio)
                        val newWidth = (resizeStartWidth + widthDelta).coerceIn(minW, maxW)
                        val newHeight = newWidth * resizeAspectRatio
                        updateOverlay(
                            selected.copy(
                                x = resizeAnchorX,
                                y = resizeAnchorY,
                                width = newWidth,
                                height = newHeight
                            )
                        )
                        return true
                    }

                    InteractionMode.PINCH_RESIZING -> {
                        return true
                    }

                    InteractionMode.DRAG_PENDING,
                    InteractionMode.DRAGGING -> {
                        if (scaleDetector.isInProgress || event.pointerCount > 1) {
                            interactionMode = InteractionMode.PINCH_RESIZING
                            return true
                        }
                        val selected = selectedOverlay() ?: return false
                        if (interactionMode == InteractionMode.DRAG_PENDING) {
                            val movedDist = hypot(event.x - downScreenX, event.y - downScreenY)
                            if (movedDist < touchSlop) return true
                            interactionMode = InteractionMode.DRAGGING
                        }
                        val dx = touchX - lastTouchX
                        val dy = touchY - lastTouchY
                        lastTouchX = touchX
                        lastTouchY = touchY
                        updateOverlay(
                            selected.copy(
                                x = selected.x + dx,
                                y = selected.y + dy
                            )
                        )
                        return true
                    }

                    InteractionMode.CLOSE_TAP_CANDIDATE -> {
                        val movedDist = hypot(event.rawX - downRawX, event.rawY - downRawY)
                        if (movedDist >= touchSlop || event.pointerCount > 1) {
                            closeCandidateOverlayId = null
                            interactionMode = InteractionMode.NONE
                            return false
                        }
                        return true
                    }

                    InteractionMode.EMPTY_WHILE_SELECTED -> {
                        if (scaleDetector.isInProgress || event.pointerCount > 1) {
                            interactionMode = InteractionMode.PINCH_RESIZING
                            parent?.requestDisallowInterceptTouchEvent(true)
                            return true
                        }
                        val movedDist = hypot(event.x - downScreenX, event.y - downScreenY)
                        if (movedDist >= touchSlop) {
                            interactionMode = InteractionMode.NONE
                            return false
                        }
                        return true
                    }

                    InteractionMode.PAGE_TAP_CANDIDATE -> {
                        val movedDist = hypot(event.x - downScreenX, event.y - downScreenY)
                        if (movedDist >= touchSlop || event.pointerCount > 1) {
                            interactionMode = InteractionMode.NONE
                            return false
                        }
                        return true
                    }

                    InteractionMode.NONE -> return false
                }
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                val finishedMode = interactionMode
                val candidateCloseId = closeCandidateOverlayId
                interactionMode = InteractionMode.NONE
                closeCandidateOverlayId = null
                parent?.requestDisallowInterceptTouchEvent(false)

                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    when (finishedMode) {
                        InteractionMode.CLOSE_TAP_CANDIDATE -> {
                            val movedDist = hypot(event.rawX - downRawX, event.rawY - downRawY)
                            val selected = selectedOverlay()
                            if (
                                movedDist < touchSlop &&
                                event.pointerCount == 1 &&
                                candidateCloseId != null &&
                                selected != null &&
                                selected.id == candidateCloseId &&
                                closeHitRect(overlayRect(selected)).contains(touchX, touchY)
                            ) {
                                overlays.removeAll { it.id == selected.id }
                                updateSelection(null)
                                onOverlaysChanged(overlays.toList())
                                invalidate()
                            }
                        }
                        InteractionMode.EMPTY_WHILE_SELECTED -> {
                            updateSelection(null)
                            onPageTapped()
                        }
                        InteractionMode.PAGE_TAP_CANDIDATE -> {
                            onPageTapped()
                        }
                        else -> Unit
                    }
                }

                if (hasPendingCommit) {
                    hasPendingCommit = false
                    onOverlaysChanged(overlays.toList())
                }
                return true
            }
        }

        return super.onTouchEvent(event)
    }

    private fun selectedOverlay(): SignatureOverlay? {
        val id = selectedOverlayId ?: return null
        return overlays.firstOrNull { it.id == id }
    }

    private fun updateOverlay(overlay: SignatureOverlay) {
        val idx = overlays.indexOfFirst { it.id == overlay.id }
        if (idx >= 0) {
            val clamped = clampToPage(overlay)
            if (clamped == overlays[idx]) return
            overlays[idx] = clamped
            hasPendingCommit = true
            invalidate()
        }
    }

    private fun minWidthFor(aspectRatio: Float): Float {
        val minByHeight = if (aspectRatio > 0f) 15f / aspectRatio else 30f
        return max(30f, minByHeight)
    }

    private fun maxWidthOnPage(aspectRatio: Float): Float {
        if (bitmapWidth <= 0f || bitmapHeight <= 0f) return Float.MAX_VALUE
        val maxByHeight = if (aspectRatio > 0f) bitmapHeight / aspectRatio else bitmapWidth
        return max(minWidthFor(aspectRatio), min(bitmapWidth, maxByHeight))
    }

    private fun maxWidthFromAnchor(anchorX: Float, anchorY: Float, aspectRatio: Float): Float {
        if (bitmapWidth <= 0f || bitmapHeight <= 0f) return Float.MAX_VALUE
        val availW = (bitmapWidth - anchorX).coerceAtLeast(1f)
        val availH = (bitmapHeight - anchorY).coerceAtLeast(1f)
        val maxByHeight = if (aspectRatio > 0f) availH / aspectRatio else availW
        return max(minWidthFor(aspectRatio), min(availW, maxByHeight))
    }

    private fun clampToPage(overlay: SignatureOverlay): SignatureOverlay {
        if (bitmapWidth <= 0f || bitmapHeight <= 0f) return overlay
        val clampedWidth = overlay.width.coerceIn(1f, bitmapWidth)
        val clampedHeight = overlay.height.coerceIn(1f, bitmapHeight)
        val clampedX = overlay.x.coerceIn(0f, (bitmapWidth - clampedWidth).coerceAtLeast(0f))
        val clampedY = overlay.y.coerceIn(0f, (bitmapHeight - clampedHeight).coerceAtLeast(0f))
        return overlay.copy(x = clampedX, y = clampedY, width = clampedWidth, height = clampedHeight)
    }

    private fun overlayRect(overlay: SignatureOverlay): RectF {
        return RectF(
            overlay.x,
            overlay.y,
            overlay.x + overlay.width,
            overlay.y + overlay.height
        )
    }

    private fun hitTestRect(overlay: SignatureOverlay): RectF {
        val margin = dpToBitmap(20f)
        val rect = overlayRect(overlay)
        return RectF(
            rect.left - margin,
            rect.top - margin,
            rect.right + margin,
            rect.bottom + margin
        )
    }

    private fun resizeHandleHitRect(overlayRect: RectF): RectF {
        val half = dpToBitmap(24f) // 48dp touch target
        return RectF(
            overlayRect.right - half,
            overlayRect.bottom - half,
            overlayRect.right + half,
            overlayRect.bottom + half
        )
    }

    private fun effectiveZoomScale(): Float {
        var totalScale = scaleX.coerceAtLeast(0.01f)
        var current: View? = parent as? View
        while (current != null) {
            totalScale *= current.scaleX.coerceAtLeast(0.01f)
            current = current.parent as? View
        }
        return totalScale.coerceAtLeast(1f)
    }

    private fun closeHitRect(overlayRect: RectF): RectF {
        val half = dpToBitmap(15f) / effectiveZoomScale() // 30dp touch target di layar fisik
        return RectF(
            overlayRect.left - half,
            overlayRect.top - half,
            overlayRect.left + half,
            overlayRect.top + half
        )
    }
}
