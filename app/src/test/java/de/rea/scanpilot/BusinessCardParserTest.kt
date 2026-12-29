package de.rea.scanpilot

import de.rea.scanpilot.ocr.BusinessCardParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BusinessCardParserTest {

    @Test
    fun compoundJobTitle() {
        val card = BusinessCardParser.parse("Erika Mustermann\nProjektleiterin\nBeispiel GmbH\nTel. +49 30 1234567")
        assertEquals("Erika Mustermann", card.name)
        assertEquals("Projektleiterin", card.jobTitle)
    }

    @Test
    fun germanCard() {
        val text = """
            Müller & Partner GmbH
            Dr. Anna Schneider
            Geschäftsführerin
            Hauptstraße 12
            80331 München
            Tel. +49 89 123456-0
            Mobil 0171 2345678
            Fax +49 89 123456-99
            anna.schneider@mueller-partner.de
            www.mueller-partner.de
        """.trimIndent()

        val card = BusinessCardParser.parse(text)
        assertEquals("Dr. Anna Schneider", card.name)
        assertEquals("Müller & Partner GmbH", card.company)
        assertEquals("Geschäftsführerin", card.jobTitle)
        assertEquals(listOf("anna.schneider@mueller-partner.de"), card.emails)
        assertEquals(2, card.phones.size)
        assertTrue(card.phones.none { it.contains("99") && it.endsWith("-99") })
        assertTrue(card.address.contains("Hauptstraße 12"))
        assertTrue(card.address.contains("80331 München"))
        assertTrue(card.websites.any { it.contains("www.mueller-partner.de") })
    }

    @Test
    fun englishCard() {
        val text = """
            John Miller
            Senior Sales Manager
            Acme Corp.
            +1 (415) 555-0134
            john.miller@acme.com
        """.trimIndent()

        val card = BusinessCardParser.parse(text)
        assertEquals("John Miller", card.name)
        assertEquals("Senior Sales Manager", card.jobTitle)
        assertEquals("Acme Corp.", card.company)
        assertEquals(listOf("+1 (415) 555-0134"), card.phones)
        assertEquals(listOf("john.miller@acme.com"), card.emails)
    }
}
