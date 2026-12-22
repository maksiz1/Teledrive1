package com.drdisagree.teledrive.core.transfer

import org.junit.Assert.assertEquals
import org.junit.Test

class FilePartsTest {

    private val mb = 1024L * 1024

    @Test
    fun `default part size remains 512 MiB`() {
        assertEquals(512L * mb, FileParts.PART_SIZE)
        assertEquals(1, FileParts.countFor(512L * mb))
        assertEquals(2, FileParts.countFor(512L * mb + 1))
    }

    @Test
    fun `custom part size computes count offset size and index consistently`() {
        val chunk = 64L * mb
        val total = 150L * mb

        assertEquals(3, FileParts.countFor(total, chunk))
        assertEquals(0L, FileParts.offsetOf(0, chunk))
        assertEquals(64L * mb, FileParts.offsetOf(1, chunk))
        assertEquals(128L * mb, FileParts.offsetOf(2, chunk))
        assertEquals(64L * mb, FileParts.sizeOf(0, total, chunk))
        assertEquals(22L * mb, FileParts.sizeOf(2, total, chunk))
        assertEquals(2, FileParts.indexOf(140L * mb, chunk))
    }

    @Test
    fun `normalizePartSize clamps out-of-range values`() {
        assertEquals(FileParts.MIN_PART_SIZE, FileParts.normalizePartSize(1L * mb))
        assertEquals(FileParts.MAX_PART_SIZE, FileParts.normalizePartSize(4096L * mb))
        assertEquals(128L * mb, FileParts.partSizeFromMb(128))
    }
}
