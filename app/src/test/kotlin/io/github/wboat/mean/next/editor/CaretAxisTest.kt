package io.github.wboat.mean.next.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaretAxisTest {
    @Test fun frameRateDoesNotChangeTravelAndRetargetKeepsMomentum() {
        val coarse = CaretAxis()
        val fine = CaretAxis()
        coarse.step(100f, 32)
        repeat(4) { fine.step(100f, 8) }
        assertEquals(coarse.position, fine.position, .001f)
        val prior = fine.position
        fine.step(prior, 8)
        assertTrue(fine.position > prior)
        assertFalse(fine.step(prior, 1000))
        assertEquals(prior, fine.position, 0f)
    }
}
