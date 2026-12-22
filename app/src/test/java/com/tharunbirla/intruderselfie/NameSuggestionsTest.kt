package com.tharunbirla.intruderselfie

import org.junit.Assert.*
import org.junit.Test

class NameSuggestionsTest {
    @Test fun matchingNamesFirst() {
        val saved = listOf("Alex", "João", "Maria")
        assertEquals(OWNER, suggestedNames("", listOf(OWNER) + saved, listOf(OWNER)).last())
        assertEquals("Maria", suggestedNames("", saved, listOf("Maria", "Alex", "Maria")).first())
        assertEquals(listOf("João"), suggestedNames("joao", saved, emptyList()))
        assertEquals(listOf("Maria"), suggestedNames("mria", saved, emptyList()))
        assertTrue(suggestedNames("", emptyList(), listOf(NOT_RECOGNIZED)).isEmpty())
    }

    @Test fun variantsShareAKeyButNearMatchesStaySeparate() {
        assertEquals(nameKey("  José  Silva "), nameKey("JOSE Silva"))
        assertEquals(nameKey("Ana Maria"), nameKey("ANAmaRÍa"))
        assertEquals(nameKey("JOSÉ SILVA"), nameKey("Jose\u0301\u00a0Si Lva"))
        assertEquals(listOf("José Silva"), suggestedNames("", listOf("José Silva", "JOSESILVA"), emptyList()))
        assertEquals(hiddenKey("name:Ana Maria"), personKey("ANAMARIA"))
        assertNotEquals(personKey(OWNER), personKey("M é"))
        assertNotEquals(nameKey("Alex"), nameKey("Alec"))
    }
}
