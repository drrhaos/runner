package com.runner.academy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLanguageTest {

    private val supported = listOf("en", "pt-BR", "ru")

    @Test
    fun `the base language comes first and every values folder adds one`() {
        assertEquals("en", AppLanguage.supported.first())
        assertTrue("ru" in AppLanguage.supported)
    }

    @Test
    fun `no locales means the system language`() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.match("", supported))
    }

    @Test
    fun `an exact tag wins, case aside`() {
        assertEquals("pt-BR", AppLanguage.match("pt-br", supported))
    }

    @Test
    fun `a regional tag picks its language`() {
        assertEquals("ru", AppLanguage.match("ru-RU,en-US", supported))
        assertEquals("pt-BR", AppLanguage.match("pt-PT", supported))
    }

    @Test
    fun `only the first locale of the list counts`() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.match("de-DE,ru-RU", supported))
    }

    @Test
    fun `a language without strings means the system language`() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.match("de", supported))
    }

    @Test
    fun `languages are named in themselves`() {
        assertEquals("English", AppLanguage.nativeName("en"))
        assertEquals("Русский", AppLanguage.nativeName("ru"))
    }
}
