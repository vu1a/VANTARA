package com.vantara.plugins.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrtConfigTest {
    @Test fun `heavy xnnpack sessions do not multiply idle ORT worker pools`() {
        assertEquals(1, Ort.CURRENT.ortThreads)
        assertEquals(4, Ort.CURRENT.xnnThreads)
        assertFalse(Ort.CURRENT.spin)
    }

    @Test fun `three detectors side by side do not keep three pages of memory each`() {
        assertFalse(Ort.Engine("detector-1", 1, 0).arena); assertFalse(Ort.Engine("detector-4", 4, 0).arena)
        listOf(Ort.CURRENT, Ort.DYNAMIC, Ort.QUICK_LINE).forEach { assertTrue(it.name, it.arena) }
    }
}
