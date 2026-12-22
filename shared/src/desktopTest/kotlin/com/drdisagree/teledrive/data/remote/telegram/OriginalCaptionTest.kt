package com.drdisagree.teledrive.data.remote.telegram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OriginalCaptionTest {

    @Test
    fun `attaches and reads original caption`() {
        val updated = OriginalCaption.attachIfMissing(null, "  Vacation clip from 2024  ")
        assertEquals("Vacation clip from 2024", OriginalCaption.read(updated))
    }

    @Test
    fun `keeps existing original caption instead of overwriting`() {
        val first = OriginalCaption.attachIfMissing(null, "First caption")
        val second = OriginalCaption.attachIfMissing(first, "Later caption")
        assertEquals("First caption", OriginalCaption.read(second))
    }

    @Test
    fun `ignores blank captions`() {
        assertNull(OriginalCaption.attachIfMissing(null, "   "))
        val existing = OriginalCaption.attachIfMissing(null, "Saved")
        assertEquals(existing, OriginalCaption.attachIfMissing(existing, ""))
    }

    @Test
    fun `caps long captions to stay safely under Telegram limit`() {
        val veryLong = "x".repeat(600)
        val saved = OriginalCaption.attachIfMissing(null, veryLong)
        assertEquals(OriginalCaption.MAX_LENGTH, OriginalCaption.read(saved)?.length)
    }

    @Test
    fun `preserves unrelated extra manifest fields`() {
        val existing = """{"custom":"value"}"""
        val updated = OriginalCaption.attachIfMissing(existing, "Original note")
        assertEquals("Original note", OriginalCaption.read(updated))
        assertEquals("value", ExtraFields.fromText(updated)["custom"]?.toString()?.trim('"'))
    }
}
