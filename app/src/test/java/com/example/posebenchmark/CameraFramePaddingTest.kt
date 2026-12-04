package com.example.posebenchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraFramePaddingTest {
    @Test fun detectsTopAndBottomBands() {
        val padding = CameraFramePadding.detect(480, 640) { _, y ->
            if (y < 72 || y >= 568) 0x111111 else 0x202932
        }
        assertEquals(.1125f, padding.top, .022f)
        assertEquals(.1125f, padding.bottom, .022f)
        assertEquals(0f, padding.left)
        assertEquals(0f, padding.right)
    }

    @Test fun detectsSideBandsWithDifferentWidths() {
        val padding = CameraFramePadding.detect(480, 640) { x, _ ->
            if (x < 40 || x >= 408) 0 else 0x394650
        }
        assertTrue(padding.left > 0)
        assertTrue(padding.right > padding.left)
        assertEquals(0f, padding.top)
    }

    @Test fun blackFrameOrSingleDarkEdgeDoesNotZoom() {
        assertEquals(CameraFramePadding(), CameraFramePadding.detect(480, 640) { _, _ -> 0 })
        assertEquals(CameraFramePadding(), CameraFramePadding.detect(480, 640) { _, y ->
            if (y < 75) 0 else 0x394650
        })
    }
}
