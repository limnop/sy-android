package com.sy.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNamingTest {
    @Test
    fun formatsTimeSourceAndExtension() {
        val ext1 = FileNaming.extractExtension("report.PDF", "application/octet-stream")
        assertEquals("pdf", ext1)

        val ext2 = FileNaming.extractExtension(null, "image/png")
        assertEquals("png", ext2)

        val name1 = FileNaming.buildFileName(1_766_063_299_000L, "Pixel 9/Pro", "png", 1)
        assertTrue(name1.matches(Regex("\\d{8}-\\d{6}-Pixel_9_Pro\\.png")))

        val name2 = FileNaming.buildFileName(1_766_063_299_000L, "archlinux", "pdf", 2)
        assertTrue(name2.matches(Regex("\\d{8}-\\d{6}-archlinux-2\\.pdf")))
    }
}
