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

    @Test
    fun namedFilesKeepOriginalNameAndNumberConflicts() {
        assertEquals("报告 2026.pdf", FileNaming.buildNamedFileName("报告 2026.pdf"))
        assertEquals("报告 2026-2.pdf", FileNaming.buildNamedFileName("报告 2026.pdf", 2))
        assertEquals("archive.tar-3.gz", FileNaming.buildNamedFileName("archive.tar.gz", 3))
        assertEquals("notes-2", FileNaming.buildNamedFileName("notes", 2))
        assertEquals("passwd", FileNaming.buildNamedFileName("../../etc/passwd"))
        assertEquals("evil.exe", FileNaming.buildNamedFileName("..\\..\\evil.exe"))
        assertEquals("file", FileNaming.buildNamedFileName(".."))
        assertEquals("hidden", FileNaming.buildNamedFileName(".hidden"))
        assertEquals("file-2", FileNaming.buildNamedFileName("..", 2))
    }
}
