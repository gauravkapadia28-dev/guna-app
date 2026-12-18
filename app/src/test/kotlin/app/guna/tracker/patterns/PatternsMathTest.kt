package app.guna.tracker.patterns

import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PatternsMathTest {
    @Test
    fun barycentricVerticesAndCenterAreExact() {
        val a = barycentricPoint(1.0, 0.0, 0.0)!!
        assertEquals(0f, a.x, 1e-5f)
        assertEquals(0f, a.y, 1e-5f)

        val b = barycentricPoint(0.0, 1.0, 0.0)!!
        assertEquals(1f, b.x, 1e-5f)
        assertEquals(0f, b.y, 1e-5f)

        val c = barycentricPoint(0.0, 0.0, 1.0)!!
        assertEquals(0.5f, c.x, 1e-5f)
        assertEquals((sqrt(3.0) / 2.0).toFloat(), c.y, 1e-5f)

        val center = barycentricPoint(2.0, 2.0, 2.0)!!
        assertEquals(0.5f, center.x, 1e-5f)
        assertEquals((sqrt(3.0) / 6.0).toFloat(), center.y, 1e-5f)

        assertNull(barycentricPoint(0.0, 0.0, 0.0))
    }

    @Test
    fun centeredTripletShiftsReferenceToEqualShares() {
        val centered = centerTriplet(2.0, 1.0, 1.0, 2.0, 1.0, 1.0)!!
        assertEquals(1.0, centered.first, 1e-5)
        assertEquals(1.0, centered.second, 1e-5)
        assertEquals(1.0, centered.third, 1e-5)
    }
}
