package dev.stratus.core.i18n

import kotlin.test.Test
import kotlin.test.assertEquals

class LanguageTest {

    @Test
    fun aSentenceIsSaidInTheFirstLanguageThePhonePrefersThatTheAppSpeaks() {
        assertEquals("Cancelar", translate(listOf("es-ES"), "Cancel"))
        assertEquals("Cancelar", translate(listOf("es_MX"), "Cancel"))
        // Catalan is not spoken, so the next one down is.
        assertEquals("Cancelar", translate(listOf("ca-ES", "es-ES", "en-GB"), "Cancel"))
        // English before Spanish is English, and so is nothing known at all.
        assertEquals("Cancel", translate(listOf("en-GB", "es-ES"), "Cancel"))
        assertEquals("Cancel", translate(listOf("de-DE"), "Cancel"))
        assertEquals("Cancel", translate(emptyList(), "Cancel"))
    }

    @Test
    fun aSentenceALanguageLacksIsSaidInEnglish() {
        assertEquals("Not in any catalogue", translate(listOf("es"), "Not in any catalogue"))
    }

    @Test
    fun whatVariesIsPutWhereTheLanguagePutsIt() {
        val sentence = "Nothing is published at {0} on {1}. Type the full path to your files."
        assertEquals(
            "Nothing is published at / on host. Type the full path to your files.",
            translate(listOf("en"), sentence, "/", "host"),
        )
        assertEquals(
            "No hay nada publicado en / en host. Escribe la ruta completa a tus archivos.",
            translate(listOf("es"), sentence, "/", "host"),
        )
        // A place with nothing given for it is left to be seen, not dropped.
        assertEquals("{0} does not answer over https.", translate(listOf("en"), "{0} does not answer over https."))
    }
}
