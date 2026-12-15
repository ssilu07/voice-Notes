package com.royals.voicenotes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FtsQuerySanitizerTest {

    @Test
    fun buildFtsQuery_hyphenatedWord_splitsSafely() {
        assertEquals("to* do*", NoteRepository.buildFtsQuery("to-do"))
    }

    @Test
    fun buildFtsQuery_plusSigns_stripsSpecialChars() {
        assertEquals("c*", NoteRepository.buildFtsQuery("c++"))
    }

    @Test
    fun buildFtsQuery_colonOperator_stripsColon() {
        assertEquals("test* 123*", NoteRepository.buildFtsQuery("test:123"))
    }

    @Test
    fun buildFtsQuery_quotedString_stripsQuotes() {
        assertEquals("quoted*", NoteRepository.buildFtsQuery("\"quoted\""))
    }

    @Test
    fun buildFtsQuery_onlySpecialChars_returnsNull() {
        assertNull(NoteRepository.buildFtsQuery("---"))
        assertNull(NoteRepository.buildFtsQuery("@#$%^&*()"))
        assertNull(NoteRepository.buildFtsQuery("   "))
    }

    @Test
    fun buildFtsQuery_ftsOperators_lowercasedSafely() {
        assertEquals("foo* or* bar* not* baz*", NoteRepository.buildFtsQuery("foo OR bar NOT baz"))
    }

    @Test
    fun buildFtsQuery_unicodeLetters_preserved() {
        assertEquals("café* résumé*", NoteRepository.buildFtsQuery("Café & Résumé!"))
    }
}
