package com.wantox86.signpdf.ui.editor

import android.app.Application
import android.graphics.Bitmap
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.wantox86.signpdf.domain.model.OverlayType
import com.wantox86.signpdf.domain.model.SignatureOverlay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SignatureOverlayViewTest {
    private lateinit var view: SignatureOverlayView
    private lateinit var overlay: SignatureOverlay

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        view = SignatureOverlayView(context)
        view.layout(0, 0, 1000, 1400)
        view.setPageBitmapSize(1000, 1400)
        overlay = SignatureOverlay(
            type = OverlayType.TTD,
            bitmap = Bitmap.createBitmap(200, 80, Bitmap.Config.ARGB_8888),
            pageIndex = 0,
            x = 400f,
            y = 600f,
            width = 100f,
            height = 40f
        )
        view.setOverlays(listOf(overlay))
    }

    @Test
    fun `tap with micro-jitter below touchSlop does not emit onOverlaysChanged`() {
        var commitCount = 0
        view.onOverlaysChanged = { commitCount++ }

        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 450f, 620f, 0)
        val microMove = MotionEvent.obtain(0L, 16L, MotionEvent.ACTION_MOVE, 451f, 621f, 0)
        val up = MotionEvent.obtain(0L, 32L, MotionEvent.ACTION_UP, 451f, 621f, 0)

        view.onTouchEvent(down)
        view.onTouchEvent(microMove)
        view.onTouchEvent(up)

        down.recycle()
        microMove.recycle()
        up.recycle()

        assertEquals(0, commitCount)
    }

    @Test
    fun `drag beyond touchSlop emits onOverlaysChanged once on ACTION_UP`() {
        val commits = mutableListOf<List<SignatureOverlay>>()
        view.onOverlaysChanged = { commits.add(it) }

        val slop = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
        val delta = slop + 40f

        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 450f, 620f, 0)
        val move = MotionEvent.obtain(0L, 16L, MotionEvent.ACTION_MOVE, 450f + delta, 620f + delta, 0)
        val up = MotionEvent.obtain(0L, 32L, MotionEvent.ACTION_UP, 450f + delta, 620f + delta, 0)

        view.onTouchEvent(down)
        view.onTouchEvent(move)
        view.onTouchEvent(up)

        down.recycle()
        move.recycle()
        up.recycle()

        assertEquals(1, commits.size)
        val moved = commits.single().single()
        assertTrue(moved.x > overlay.x)
        assertTrue(moved.y > overlay.y)
    }

    @Test
    fun `dragging bottom-right resize handle scales proportionally while anchoring top-left`() {
        val commits = mutableListOf<List<SignatureOverlay>>()
        view.onOverlaysChanged = { commits.add(it) }
        view.selectOverlay(overlay.id)

        // Bottom-right corner of overlay is (500, 640)
        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 500f, 640f, 0)
        val move = MotionEvent.obtain(0L, 16L, MotionEvent.ACTION_MOVE, 600f, 680f, 0)
        val up = MotionEvent.obtain(0L, 32L, MotionEvent.ACTION_UP, 600f, 680f, 0)

        view.onTouchEvent(down)
        view.onTouchEvent(move)
        view.onTouchEvent(up)

        down.recycle()
        move.recycle()
        up.recycle()

        assertEquals(1, commits.size)
        val resized = commits.single().single()
        assertEquals(overlay.x, resized.x, 0.5f)
        assertEquals(overlay.y, resized.y, 0.5f)
        assertTrue("Expected width to grow, got ${resized.width}", resized.width > 180f)
        // Aspect ratio preserved (0.4)
        assertEquals(overlay.height / overlay.width, resized.height / resized.width, 0.01f)
    }

    @Test
    fun `dragging bottom-right resize handle inward shrinks overlay down to minimum`() {
        val commits = mutableListOf<List<SignatureOverlay>>()
        view.onOverlaysChanged = { commits.add(it) }
        view.selectOverlay(overlay.id)

        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 500f, 640f, 0)
        val move = MotionEvent.obtain(0L, 16L, MotionEvent.ACTION_MOVE, 420f, 608f, 0)
        val up = MotionEvent.obtain(0L, 32L, MotionEvent.ACTION_UP, 420f, 608f, 0)

        view.onTouchEvent(down)
        view.onTouchEvent(move)
        view.onTouchEvent(up)

        down.recycle()
        move.recycle()
        up.recycle()

        assertEquals(1, commits.size)
        val shrunk = commits.single().single()
        assertTrue("Expected width < 100, got ${shrunk.width}", shrunk.width < overlay.width)
        assertTrue("Expected min width >= 30, got ${shrunk.width}", shrunk.width >= 30f)
        assertEquals(overlay.height / overlay.width, shrunk.height / shrunk.width, 0.01f)
    }

    @Test
    fun `pinch scale while selected resizes proportionally around center`() {
        val commits = mutableListOf<List<SignatureOverlay>>()
        view.onOverlaysChanged = { commits.add(it) }
        view.selectOverlay(overlay.id)

        assertTrue(view.applyPinchScale(1.5f))
        val up = MotionEvent.obtain(0L, 32L, MotionEvent.ACTION_UP, 100f, 100f, 0)
        view.onTouchEvent(up)
        up.recycle()

        assertEquals(1, commits.size)
        val scaled = commits.single().single()
        assertEquals(150f, scaled.width, 0.5f)
        assertEquals(60f, scaled.height, 0.5f)
        // Center stays at (450, 620)
        assertEquals(450f, scaled.x + scaled.width / 2f, 0.5f)
        assertEquals(620f, scaled.y + scaled.height / 2f, 0.5f)
    }

    @Test
    fun `tapping empty page area deselects overlay and notifies onPageTapped`() {
        var latestSelection: String? = overlay.id
        var pageTapCount = 0
        view.onSelectionChanged = { latestSelection = it }
        view.onPageTapped = { pageTapCount++ }
        view.selectOverlay(overlay.id)
        assertTrue(view.hasSelectedOverlay())

        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 50f, 50f, 0)
        val up = MotionEvent.obtain(0L, 20L, MotionEvent.ACTION_UP, 50f, 50f, 0)
        view.onTouchEvent(down)
        view.onTouchEvent(up)
        down.recycle()
        up.recycle()

        assertFalse(view.hasSelectedOverlay())
        assertNull(latestSelection)
        assertEquals(1, pageTapCount)
    }

    @Test
    fun `tapping empty page area when nothing selected triggers onPageTapped`() {
        var pageTapCount = 0
        view.onPageTapped = { pageTapCount++ }

        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 50f, 50f, 0)
        val up = MotionEvent.obtain(0L, 20L, MotionEvent.ACTION_UP, 50f, 50f, 0)
        view.onTouchEvent(down)
        view.onTouchEvent(up)
        down.recycle()
        up.recycle()

        assertEquals(1, pageTapCount)
    }

    @Test
    fun `dragging resize handle on small overlay resizes and does not trigger delete`() {
        val smallOverlay = overlay.copy(x = 400f, y = 400f, width = 97f, height = 34f)
        view.setOverlays(listOf(smallOverlay))
        view.selectOverlay(smallOverlay.id)
        val commits = mutableListOf<List<SignatureOverlay>>()
        view.onOverlaysChanged = { commits.add(it) }

        // Bottom-right corner of small overlay is (497, 434)
        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 497f, 434f, 0)
        val move = MotionEvent.obtain(0L, 16L, MotionEvent.ACTION_MOVE, 597f, 470f, 0)
        val up = MotionEvent.obtain(0L, 32L, MotionEvent.ACTION_UP, 597f, 470f, 0)
        view.onTouchEvent(down)
        view.onTouchEvent(move)
        view.onTouchEvent(up)
        down.recycle()
        move.recycle()
        up.recycle()

        assertEquals(1, commits.size)
        assertEquals(1, commits.single().size)
        assertTrue(commits.single().single().width > smallOverlay.width)
    }

    @Test
    fun `tapping top-left close button removes overlay`() {
        view.selectOverlay(overlay.id)
        val commits = mutableListOf<List<SignatureOverlay>>()
        view.onOverlaysChanged = { commits.add(it) }

        // Top-left corner of overlay is (400, 600)
        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 400f, 600f, 0)
        val up = MotionEvent.obtain(0L, 20L, MotionEvent.ACTION_UP, 400f, 600f, 0)
        view.onTouchEvent(down)
        view.onTouchEvent(up)
        down.recycle()
        up.recycle()

        assertEquals(1, commits.size)
        assertTrue(commits.single().isEmpty())
    }

    @Test
    fun `ACTION_DOWN on close button alone does not immediately remove overlay`() {
        view.selectOverlay(overlay.id)
        val commits = mutableListOf<List<SignatureOverlay>>()
        view.onOverlaysChanged = { commits.add(it) }

        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 400f, 600f, 0)
        val handled = view.onTouchEvent(down)
        down.recycle()

        assertTrue(handled)
        assertTrue("ACTION_DOWN alone must not delete overlay", commits.isEmpty())
        assertTrue("Overlay must remain selected until ACTION_UP", view.hasSelectedOverlay())
    }

    @Test
    fun `dragging past touchSlop starting on close button cancels delete and yields to parent`() {
        view.selectOverlay(overlay.id)
        val commits = mutableListOf<List<SignatureOverlay>>()
        view.onOverlaysChanged = { commits.add(it) }

        val slop = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 400f, 600f, 0)
        val move = MotionEvent.obtain(0L, 16L, MotionEvent.ACTION_MOVE, 400f, 600f - slop - 20f, 0)
        val up = MotionEvent.obtain(0L, 32L, MotionEvent.ACTION_UP, 400f, 600f - slop - 20f, 0)

        assertTrue(view.onTouchEvent(down))
        val moveHandled = view.onTouchEvent(move)
        view.onTouchEvent(up)
        down.recycle()
        move.recycle()
        up.recycle()

        assertFalse("ACTION_MOVE past touchSlop should return false so parent can scroll/pan", moveHandled)
        assertTrue("Drag starting on close button must not delete overlay", commits.isEmpty())
        assertTrue(view.hasSelectedOverlay())
    }

    @Test
    fun `ACTION_CANCEL after ACTION_DOWN on close button does not remove overlay`() {
        view.selectOverlay(overlay.id)
        val commits = mutableListOf<List<SignatureOverlay>>()
        view.onOverlaysChanged = { commits.add(it) }

        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 400f, 600f, 0)
        val cancel = MotionEvent.obtain(0L, 16L, MotionEvent.ACTION_CANCEL, 400f, 600f, 0)

        view.onTouchEvent(down)
        view.onTouchEvent(cancel)
        down.recycle()
        cancel.recycle()

        assertTrue("Parent intercept (ACTION_CANCEL) must not delete overlay", commits.isEmpty())
        assertTrue(view.hasSelectedOverlay())
    }

    @Test
    fun `zoomed parent shrinks closeHitRect in view coordinates so outer touch does not delete`() {
        val parent = FrameLayout(view.context)
        parent.scaleX = 2f
        parent.scaleY = 2f
        parent.addView(view)

        view.selectOverlay(overlay.id)
        val commits = mutableListOf<List<SignatureOverlay>>()
        view.onOverlaysChanged = { commits.add(it) }

        val density = view.resources.displayMetrics.density
        // At 1x zoom, closeHitRect half is 15dp; at 2x zoom, compensated half is 7.5dp.
        // Touching 10dp outside top-left corner must NOT trigger close at 2x zoom.
        val outerX = overlay.x - 10f * density
        val outerY = overlay.y - 10f * density
        val downOuter = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, outerX, outerY, 0)
        val upOuter = MotionEvent.obtain(0L, 20L, MotionEvent.ACTION_UP, outerX, outerY, 0)
        view.onTouchEvent(downOuter)
        view.onTouchEvent(upOuter)
        downOuter.recycle()
        upOuter.recycle()

        assertTrue("Outer touch outside compensated closeHitRect at 2x zoom must not delete", commits.isEmpty())
        assertTrue(view.hasSelectedOverlay())

        // Direct tap at top-left corner (0dp offset) still deletes overlay at 2x zoom.
        val downCenter = MotionEvent.obtain(0L, 40L, MotionEvent.ACTION_DOWN, overlay.x, overlay.y, 0)
        val upCenter = MotionEvent.obtain(0L, 60L, MotionEvent.ACTION_UP, overlay.x, overlay.y, 0)
        view.onTouchEvent(downCenter)
        view.onTouchEvent(upCenter)
        downCenter.recycle()
        upCenter.recycle()

        assertEquals(1, commits.size)
        assertTrue(commits.single().isEmpty())
    }
}
