package com.wantox86.signpdf.ui.editor

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import kotlin.math.abs
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.wantox86.signpdf.MainActivity
import com.wantox86.signpdf.R
import com.wantox86.signpdf.domain.model.OverlayType
import com.wantox86.signpdf.ui.signature.SignatureViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * End-to-end emulator QA for both reported SignPDF issues using a synthetic 2-page
 * landscape Letter (792 x 612 pt) PDF matching the geometry of the reference form:
 * 1. Tapping Page 2 selects Page 2 (even when both pages fit on screen at once) and
 *    placing a signature lands on pageIndex == 1 (Page 2), not Page 1.
 * 2. Dragging the bottom-right corner handle resizes the signature proportionally
 *    without zooming the page, and ZoomableContainer yields 2-finger pinch while
 *    selected (and restores page zoom after tapping empty space to deselect).
 */
@RunWith(AndroidJUnit4::class)
class PdfEditorPageAndResizeInstrumentedTest {

    private fun createTwoPageLandscapePdf(context: Context): File {
        val file = File(context.cacheDir, "qa_two_page_landscape.pdf")
        PDDocument().use { doc ->
            // Landscape US Letter: 792 x 612 pt (exact same dimensions as reference PDF)
            doc.addPage(PDPage(PDRectangle(792f, 612f)))
            doc.addPage(PDPage(PDRectangle(792f, 612f)))
            doc.save(file)
        }
        return file
    }

    private fun createDummySignatureBitmap(): Bitmap {
        val bmp = Bitmap.createBitmap(200, 80, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(Color.BLACK)
        return bmp
    }

    private fun waitUntil(timeoutMs: Long = 10_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        assertTrue("Condition timed out after ${timeoutMs}ms", condition())
    }

    @Test
    fun canSelectPage2PlaceSignatureAndResizeWithoutPageZoomConflict() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pdfFile = createTwoPageLandscapePdf(context)
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.fromFile(pdfFile)
        }

        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            // 1. Wait until both landscape pages are rendered and bound in RecyclerView
            waitUntil {
                var ready = false
                scenario.onActivity { activity ->
                    val rv = activity.findViewById<RecyclerView>(R.id.recycler_pdf_pages)
                    val loading = activity.findViewById<View>(R.id.progress_loading_pages)
                    ready = rv != null &&
                        rv.adapter?.itemCount == 2 &&
                        rv.findViewHolderForAdapterPosition(0) != null &&
                        rv.findViewHolderForAdapterPosition(1) != null &&
                        loading?.visibility == View.GONE
                }
                ready
            }

            // Seed a saved signature bitmap on activity SignatureViewModel
            scenario.onActivity { activity ->
                val sigVm = ViewModelProvider(activity)[SignatureViewModel::class.java]
                kotlinx.coroutines.runBlocking {
                    sigVm.saveBitmapNow(createDummySignatureBitmap(), OverlayType.TTD)
                }
            }

            // 2. Verify both pages fit / are visible, then tap Page 2 -> toolbar updates to "Page 2 of 2"
            scenario.onActivity { activity ->
                val rv = activity.findViewById<RecyclerView>(R.id.recycler_pdf_pages)
                val page2Holder = rv.findViewHolderForAdapterPosition(1)
                assertNotNull("Page 2 holder should be visible", page2Holder)
                val overlayView2 = page2Holder!!.itemView.findViewById<SignatureOverlayView>(R.id.signature_overlay_view)
                val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 50f, 50f, 0)
                val up = MotionEvent.obtain(0L, 20L, MotionEvent.ACTION_UP, 50f, 50f, 0)
                overlayView2.onTouchEvent(down)
                overlayView2.onTouchEvent(up)
                down.recycle()
                up.recycle()
            }

            waitUntil {
                var isPage2 = false
                scenario.onActivity { activity ->
                    val meta = activity.findViewById<TextView>(R.id.tv_document_meta)?.text?.toString().orEmpty()
                    val rv = activity.findViewById<RecyclerView>(R.id.recycler_pdf_pages)
                    val badge2 = rv.findViewHolderForAdapterPosition(1)
                        ?.itemView?.findViewById<TextView>(R.id.tv_active_page_badge)
                    isPage2 = meta.startsWith("Page 2 of 2") && badge2?.visibility == View.VISIBLE
                }
                isPage2
            }

            // 3. Open Sign picker bottom sheet -> verify Page 2 chip is visible & checked, then tap saved TTD
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.btn_dock_sign).performClick()
            }

            waitUntil {
                var sheetReady = false
                scenario.onActivity { activity ->
                    val navHost = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment)
                    val sheet = navHost?.childFragmentManager?.findFragmentByTag("signature_picker_ttd")
                    val root = sheet?.view
                    val sectionPage = root?.findViewById<View>(R.id.section_target_page)
                    val savedCard = root?.findViewById<View>(R.id.card_sheet_saved_ttd)
                    if (sectionPage?.visibility == View.VISIBLE && savedCard?.visibility == View.VISIBLE) {
                        savedCard.performClick()
                        sheetReady = true
                    }
                }
                sheetReady
            }

            // 4. Verify overlay landed on Page 2 (pageIndex == 1), is auto-selected, and ZoomableContainer yields zoom
            var initialWidth = 0f
            var initialHeight = 0f
            waitUntil {
                var placedOnPage2 = false
                scenario.onActivity { activity ->
                    val navHost = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment)
                    val editor = navHost?.childFragmentManager?.fragments?.firstOrNull { it is PdfEditorFragment } as? PdfEditorFragment
                    if (editor != null) {
                        val vm = ViewModelProvider(editor)[PdfEditorViewModel::class.java]
                        val ovs = vm.overlays.value
                        val rv = activity.findViewById<RecyclerView>(R.id.recycler_pdf_pages)
                        val ovView2 = rv.findViewHolderForAdapterPosition(1)
                            ?.itemView?.findViewById<SignatureOverlayView>(R.id.signature_overlay_view)
                        if (ovs.size == 1 && ovs[0].pageIndex == 1 && ovView2?.hasSelectedOverlay() == true) {
                            initialWidth = ovs[0].width
                            initialHeight = ovs[0].height
                            placedOnPage2 = true
                        }
                    }
                }
                placedOnPage2
            }
            assertTrue("Initial width should be positive", initialWidth > 0f)

            // 5. Verify ZoomableContainer does NOT intercept 2-finger pinch while overlay is selected,
            //    and drag bottom-right corner handle on Page 2 to enlarge proportionally!
            scenario.onActivity { activity ->
                val zoomContainer = activity.findViewById<ZoomableContainer>(R.id.zoomable_container)
                assertTrue("ZoomableContainer must disallow page zoom while overlay is selected", zoomContainer.shouldDisallowZoom())

                val rv = activity.findViewById<RecyclerView>(R.id.recycler_pdf_pages)
                val ovView2 = rv.findViewHolderForAdapterPosition(1)!!
                    .itemView.findViewById<SignatureOverlayView>(R.id.signature_overlay_view)
                val navHost = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment)
                val editor = navHost!!.childFragmentManager.fragments.first { it is PdfEditorFragment } as PdfEditorFragment
                val ov = ViewModelProvider(editor)[PdfEditorViewModel::class.java].overlays.value.single()

                val scale = ovView2.width.toFloat() / 1080f
                val handleX = (ov.x + ov.width) * scale
                val handleY = (ov.y + ov.height) * scale

                val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, handleX, handleY, 0)
                val move = MotionEvent.obtain(0L, 16L, MotionEvent.ACTION_MOVE, handleX + 120f, handleY + 48f, 0)
                val up = MotionEvent.obtain(0L, 32L, MotionEvent.ACTION_UP, handleX + 120f, handleY + 48f, 0)
                ovView2.onTouchEvent(down)
                ovView2.onTouchEvent(move)
                ovView2.onTouchEvent(up)
                down.recycle()
                move.recycle()
                up.recycle()
            }

            waitUntil {
                var resizedOk = false
                scenario.onActivity { activity ->
                    val navHost = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment)
                    val editor = navHost!!.childFragmentManager.fragments.first { it is PdfEditorFragment } as PdfEditorFragment
                    val ov = ViewModelProvider(editor)[PdfEditorViewModel::class.java].overlays.value.single()
                    val meta = activity.findViewById<TextView>(R.id.tv_document_meta)?.text?.toString().orEmpty()
                    if (ov.pageIndex == 1 && ov.width > initialWidth * 1.4f && meta.contains("100%")) {
                        // Aspect ratio stays locked
                        assertEquals(initialHeight / initialWidth, ov.height / ov.width, 0.02f)
                        resizedOk = true
                    }
                }
                resizedOk
            }

            // 6. Tap empty area on Page 2 -> deselects overlay -> ZoomableContainer re-enables page zoom
            scenario.onActivity { activity ->
                val rv = activity.findViewById<RecyclerView>(R.id.recycler_pdf_pages)
                val ovView2 = rv.findViewHolderForAdapterPosition(1)!!
                    .itemView.findViewById<SignatureOverlayView>(R.id.signature_overlay_view)
                val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 20f, 20f, 0)
                val up = MotionEvent.obtain(0L, 20L, MotionEvent.ACTION_UP, 20f, 20f, 0)
                ovView2.onTouchEvent(down)
                ovView2.onTouchEvent(up)
                down.recycle()
                up.recycle()

                val zoomContainer = activity.findViewById<ZoomableContainer>(R.id.zoomable_container)
                assertFalse("After deselecting overlay, page zoom must be re-enabled", zoomContainer.shouldDisallowZoom())
            }
        }
        pdfFile.delete()
    }

    private fun createFourPagePortraitPdf(context: Context): File {
        val file = File(context.cacheDir, "qa_four_page_portrait.pdf")
        PDDocument().use { doc ->
            repeat(4) {
                doc.addPage(PDPage(PDRectangle(612f, 792f)))
            }
            doc.save(file)
        }
        return file
    }

    private fun overlayPointInZoomContainer(
        zoomContainer: ZoomableContainer,
        rv: RecyclerView,
        ovView: SignatureOverlayView,
        bitmapX: Float,
        bitmapY: Float
    ): Pair<Float, Float> {
        val scale = ovView.width.toFloat() / 1080f
        val localX = bitmapX * scale
        val localY = bitmapY * scale
        val ovLoc = IntArray(2)
        val zcLoc = IntArray(2)
        ovView.getLocationInWindow(ovLoc)
        zoomContainer.getLocationInWindow(zcLoc)
        val xInZoom = (ovLoc[0] - zcLoc[0]) + localX * rv.scaleX
        val yInZoom = (ovLoc[1] - zcLoc[1]) + localY * rv.scaleY
        return xInZoom to yInZoom
    }

    private fun dispatchDragOnZoomContainer(
        zoomContainer: ZoomableContainer,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        steps: Int = 10
    ) {
        val downTime = SystemClock.uptimeMillis()
        var eventTime = downTime
        val down = MotionEvent.obtain(downTime, eventTime, MotionEvent.ACTION_DOWN, startX, startY, 0)
        zoomContainer.dispatchTouchEvent(down)
        down.recycle()

        for (i in 1..steps) {
            eventTime += 16L
            val fraction = i.toFloat() / steps.toFloat()
            val curX = startX + (endX - startX) * fraction
            val curY = startY + (endY - startY) * fraction
            val move = MotionEvent.obtain(downTime, eventTime, MotionEvent.ACTION_MOVE, curX, curY, 0)
            zoomContainer.dispatchTouchEvent(move)
            move.recycle()
        }

        eventTime += 16L
        val up = MotionEvent.obtain(downTime, eventTime, MotionEvent.ACTION_UP, endX, endY, 0)
        zoomContainer.dispatchTouchEvent(up)
        up.recycle()
    }

    private fun dispatchTapOnZoomContainer(
        zoomContainer: ZoomableContainer,
        x: Float,
        y: Float
    ) {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(downTime, downTime + 20L, MotionEvent.ACTION_UP, x, y, 0)
        zoomContainer.dispatchTouchEvent(down)
        zoomContainer.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    @Test
    fun draggingOrPanningNearCloseCornerPreservesOverlayAndCleanTapDeletesIt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pdfFile = createFourPagePortraitPdf(context)
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.fromFile(pdfFile)
        }

        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            // 1. Wait until pages are rendered and Page 1 holder is bound
            waitUntil {
                var ready = false
                scenario.onActivity { activity ->
                    val rv = activity.findViewById<RecyclerView>(R.id.recycler_pdf_pages)
                    val loading = activity.findViewById<View>(R.id.progress_loading_pages)
                    ready = rv != null &&
                        rv.adapter?.itemCount == 4 &&
                        rv.findViewHolderForAdapterPosition(0) != null &&
                        loading?.visibility == View.GONE
                }
                ready
            }

            // Seed saved TTD bitmap
            scenario.onActivity { activity ->
                val sigVm = ViewModelProvider(activity)[SignatureViewModel::class.java]
                kotlinx.coroutines.runBlocking {
                    sigVm.saveBitmapNow(createDummySignatureBitmap(), OverlayType.TTD)
                }
            }

            // Place TTD on Page 1 via dock button + picker sheet
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.btn_dock_sign).performClick()
            }

            waitUntil {
                var placed = false
                scenario.onActivity { activity ->
                    val navHost = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment)
                    val sheet = navHost?.childFragmentManager?.findFragmentByTag("signature_picker_ttd")
                    val savedCard = sheet?.view?.findViewById<View>(R.id.card_sheet_saved_ttd)
                    if (savedCard?.visibility == View.VISIBLE) {
                        savedCard.performClick()
                        placed = true
                    }
                }
                placed
            }

            waitUntil {
                var selected = false
                scenario.onActivity { activity ->
                    val navHost = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment)
                    val editor = navHost?.childFragmentManager?.fragments
                        ?.firstOrNull { it is PdfEditorFragment } as? PdfEditorFragment
                    val rv = activity.findViewById<RecyclerView>(R.id.recycler_pdf_pages)
                    val ovView0 = rv.findViewHolderForAdapterPosition(0)
                        ?.itemView?.findViewById<SignatureOverlayView>(R.id.signature_overlay_view)
                    if (editor != null && ovView0 != null) {
                        val ovs = ViewModelProvider(editor)[PdfEditorViewModel::class.java].overlays.value
                        selected = ovs.size == 1 && ovView0.hasSelectedOverlay()
                    }
                }
                selected
            }

            // 2. Unzoomed scroll starting right on top-left closeHitRect of selected TTD:
            //    overlay must survive AND RecyclerView must scroll vertically.
            scenario.onActivity { activity ->
                val zoomContainer = activity.findViewById<ZoomableContainer>(R.id.zoomable_container)
                val rv = activity.findViewById<RecyclerView>(R.id.recycler_pdf_pages)
                val ovView0 = rv.findViewHolderForAdapterPosition(0)!!
                    .itemView.findViewById<SignatureOverlayView>(R.id.signature_overlay_view)
                val navHost = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment)
                val editor = navHost!!.childFragmentManager.fragments
                    .first { it is PdfEditorFragment } as PdfEditorFragment
                val vm = ViewModelProvider(editor)[PdfEditorViewModel::class.java]
                val ov = vm.overlays.value.single()

                val initialScroll = rv.computeVerticalScrollOffset()
                val (closeX, closeY) = overlayPointInZoomContainer(zoomContainer, rv, ovView0, ov.x, ov.y)
                dispatchDragOnZoomContainer(zoomContainer, closeX, closeY, closeX, closeY - 260f)

                assertEquals("Unzoomed drag from closeHitRect must NOT delete TTD", 1, vm.overlays.value.size)
                assertTrue(
                    "Unzoomed drag from closeHitRect must scroll page (before=$initialScroll, after=${rv.computeVerticalScrollOffset()})",
                    rv.computeVerticalScrollOffset() > initialScroll
                )
            }

            // Reset scroll to top so Page 1 & TTD are centered before zooming
            scenario.onActivity { activity ->
                val rv = activity.findViewById<RecyclerView>(R.id.recycler_pdf_pages)
                rv.scrollToPosition(0)
            }
            waitUntil {
                var atTop = false
                scenario.onActivity { activity ->
                    val rv = activity.findViewById<RecyclerView>(R.id.recycler_pdf_pages)
                    atTop = rv.computeVerticalScrollOffset() == 0 &&
                        rv.findViewHolderForAdapterPosition(0) != null
                }
                atTop
            }

            // 3. Zoomed (~1.8x) pan starting near top-left close corner of TTD:
            //    overlay must survive AND ZoomableContainer must pan child RecyclerView.
            scenario.onActivity { activity ->
                val zoomContainer = activity.findViewById<ZoomableContainer>(R.id.zoomable_container)
                val rv = activity.findViewById<RecyclerView>(R.id.recycler_pdf_pages)
                val ovView0 = rv.findViewHolderForAdapterPosition(0)!!
                    .itemView.findViewById<SignatureOverlayView>(R.id.signature_overlay_view)
                val navHost = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment)
                val editor = navHost!!.childFragmentManager.fragments
                    .first { it is PdfEditorFragment } as PdfEditorFragment
                val vm = ViewModelProvider(editor)[PdfEditorViewModel::class.java]
                val ov = vm.overlays.value.single()

                zoomContainer.setZoomScale(1.8f)
                val initialTx = rv.translationX
                val initialTy = rv.translationY

                val (closeX, closeY) = overlayPointInZoomContainer(zoomContainer, rv, ovView0, ov.x, ov.y)
                dispatchDragOnZoomContainer(zoomContainer, closeX, closeY, closeX - 140f, closeY - 120f)

                assertEquals("Zoomed pan from close corner must NOT delete TTD", 1, vm.overlays.value.size)
                val panned = abs(rv.translationX - initialTx) > 20f || abs(rv.translationY - initialTy) > 20f
                assertTrue(
                    "Zoomed pan from close corner must translate RecyclerView (tx=${rv.translationX}, ty=${rv.translationY})",
                    panned
                )

                // Reset zoom back to 1x before testing clean close tap
                zoomContainer.setZoomScale(1f)
            }

            // 4. Clean tap directly on top-left close button deletes TTD
            scenario.onActivity { activity ->
                val zoomContainer = activity.findViewById<ZoomableContainer>(R.id.zoomable_container)
                val rv = activity.findViewById<RecyclerView>(R.id.recycler_pdf_pages)
                val ovView0 = rv.findViewHolderForAdapterPosition(0)!!
                    .itemView.findViewById<SignatureOverlayView>(R.id.signature_overlay_view)
                val navHost = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment)
                val editor = navHost!!.childFragmentManager.fragments
                    .first { it is PdfEditorFragment } as PdfEditorFragment
                val vm = ViewModelProvider(editor)[PdfEditorViewModel::class.java]
                val ov = vm.overlays.value.single()

                val (closeX, closeY) = overlayPointInZoomContainer(zoomContainer, rv, ovView0, ov.x, ov.y)
                dispatchTapOnZoomContainer(zoomContainer, closeX, closeY)
            }

            waitUntil {
                var deleted = false
                scenario.onActivity { activity ->
                    val navHost = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment)
                    val editor = navHost!!.childFragmentManager.fragments
                        .first { it is PdfEditorFragment } as PdfEditorFragment
                    deleted = ViewModelProvider(editor)[PdfEditorViewModel::class.java].overlays.value.isEmpty()
                }
                deleted
            }
        }
        pdfFile.delete()
    }
}
