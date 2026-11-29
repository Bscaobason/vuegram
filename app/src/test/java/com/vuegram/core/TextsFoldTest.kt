package com.vuegram.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** Searching folds the text: diacritics off, đ to d, lower case — either side may be typed either way. */
class TextsFoldTest {

    @Test
    fun `vietnamese title folds to plain ascii`() {
        assertEquals("hoat hinh trung quoc", Texts.fold("Hoạt Hình Trung Quốc"))
    }

    @Test
    fun `d with stroke folds to d`() {
        assertEquals("da nang", Texts.fold("Đà Nẵng"))
    }

    @Test
    fun `already plain text only lowercases`() {
        assertEquals("muse ai", Texts.fold("MUSE AI"))
    }

    @Test
    fun `query without diacritics matches a title with them`() {
        val title = Texts.fold("Hoạt Hình Trung Quốc")
        assertEquals(true, title.contains(Texts.fold("hoat")))
    }

    @Test
    fun `empty folds to empty`() {
        assertEquals("", Texts.fold(""))
    }
}
