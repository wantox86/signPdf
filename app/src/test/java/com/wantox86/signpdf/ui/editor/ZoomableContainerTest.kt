package com.wantox86.signpdf.ui.editor

import android.app.Application
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ZoomableContainerTest {
    private lateinit var container: ZoomableContainer

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        container = ZoomableContainer(context)
        val child = View(context)
        container.addView(child)
        container.layout(0, 0, 1000, 1800)
        child.layout(0, 0, 1000, 1800)
    }

    @Test
    fun `does not intercept two-finger pinch when overlay is selected`() {
        container.shouldDisallowZoom = { true }

        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 200f, 200f, 0)
        assertFalse(container.onInterceptTouchEvent(down))

        val props = arrayOf(
            MotionEvent.PointerProperties().apply { id = 0 },
            MotionEvent.PointerProperties().apply { id = 1 }
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply { x = 200f; y = 200f },
            MotionEvent.PointerCoords().apply { x = 600f; y = 600f }
        )
        val pointerDown = MotionEvent.obtain(
            0L, 16L, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            2, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0
        )

        assertFalse(
            "ZoomableContainer must yield 2-finger pinch to SignatureOverlayView while an overlay is selected",
            container.onInterceptTouchEvent(pointerDown)
        )

        down.recycle()
        pointerDown.recycle()
    }

    @Test
    fun `intercepts two-finger pinch for page zoom when no overlay is selected`() {
        container.shouldDisallowZoom = { false }

        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 200f, 200f, 0)
        assertFalse(container.onInterceptTouchEvent(down))

        val props = arrayOf(
            MotionEvent.PointerProperties().apply { id = 0 },
            MotionEvent.PointerProperties().apply { id = 1 }
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply { x = 200f; y = 200f },
            MotionEvent.PointerCoords().apply { x = 600f; y = 600f }
        )
        val pointerDown = MotionEvent.obtain(
            0L, 16L, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            2, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0
        )

        assertTrue(container.onInterceptTouchEvent(pointerDown))

        down.recycle()
        pointerDown.recycle()
    }
}
