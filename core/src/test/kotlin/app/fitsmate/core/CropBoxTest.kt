package app.fitsmate.core

import app.fitsmate.core.CropBox.Grab
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CropBoxTest {
    private val box = FinalCrop.Fractions(0.2, 0.3, 0.6, 0.7)
    private fun inside(f: FinalCrop.Fractions) = assertTrue(f.left >= 0 && f.top >= 0 && f.right <= 1 && f.bottom <= 1 && f.left < f.right && f.top < f.bottom, "$f")
    private fun near(a: Double, b: Double) = assertEquals(a, b, 1e-9)

    @Test
    fun grabsTheEightHandles() {
        val t = 0.03
        assertEquals(Grab.TopLeft, CropBox.grab(box, 0.21, 0.29, t, t))
        assertEquals(Grab.Top, CropBox.grab(box, 0.4, 0.31, t, t))
        assertEquals(Grab.TopRight, CropBox.grab(box, 0.6, 0.3, t, t))
        assertEquals(Grab.Right, CropBox.grab(box, 0.61, 0.5, t, t))
        assertEquals(Grab.BottomRight, CropBox.grab(box, 0.59, 0.71, t, t))
        assertEquals(Grab.Bottom, CropBox.grab(box, 0.4, 0.7, t, t))
        assertEquals(Grab.BottomLeft, CropBox.grab(box, 0.2, 0.7, t, t))
        assertEquals(Grab.Left, CropBox.grab(box, 0.19, 0.5, t, t))
        // Along an edge, away from a handle, still resizes that side.
        assertEquals(Grab.Top, CropBox.grab(box, 0.27, 0.3, t, t))
        assertEquals(Grab.Move, CropBox.grab(box, 0.4, 0.5, t, t))
        assertEquals(Grab.New, CropBox.grab(box, 0.9, 0.9, t, t))
    }

    @Test
    fun movingStopsAtTheEdges() {
        val f = CropBox.drag(box, Grab.Move, 0.4, 0.5, 5.0, -3.0)
        inside(f); near(1.0, f.right); near(0.0, f.top); near(0.4, f.right - f.left); near(0.4, f.bottom - f.top)
        val g = CropBox.drag(box, Grab.Move, 0.4, 0.5, -0.9, 0.95)
        inside(g); near(0.0, g.left); near(1.0, g.bottom)
    }

    @Test
    fun resizingPinsToThePicture() {
        val f = CropBox.drag(box, Grab.TopLeft, 0.2, 0.3, -1.0, -1.0)
        inside(f); near(0.0, f.left); near(0.0, f.top); near(0.6, f.right); near(0.7, f.bottom)
        val g = CropBox.drag(box, Grab.Right, 0.6, 0.5, 1.7, 0.1)
        inside(g); near(1.0, g.right); near(0.3, g.top); near(0.7, g.bottom)
        // Dragged past the opposite side: the box keeps its least size instead of turning inside out.
        val h = CropBox.drag(box, Grab.Bottom, 0.4, 0.7, 0.4, 0.0, minH = 0.05)
        inside(h); near(0.35, h.bottom)
        // Relative to where the finger went down, so grabbing a handle a little off doesn't make the box jump.
        val k = CropBox.drag(box, Grab.Left, 0.18, 0.5, 0.18, 0.5)
        near(0.2, k.left)
    }

    @Test
    fun aNewBoxStaysInside() {
        inside(CropBox.drag(box, Grab.New, 0.5, 0.5, 3.0, -2.0))
        val f = CropBox.drag(box, Grab.New, 1.0, 1.0, 1.0, 1.0, 0.05, 0.05)
        inside(f); near(0.95, f.left); near(1.0, f.right)
    }
}
