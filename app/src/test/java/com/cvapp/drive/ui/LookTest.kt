package com.cvapp.drive.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** The port must give cv-look.js's colours exactly: these were computed by cv-look.js itself under node. */
class LookTest {
    private fun hex(c: IntArray) = "#" + c.joinToString("") { "%02x".format(it) }
    private fun tokens(family: String, shade: String) =
        Look.rawTokens(Look.FAMILIES.first { it.id == family }, Look.SHADES.first { it.id == shade })

    @Test
    fun amberClassicIsTheCvDefault() {
        val t = tokens("amber", "classic")
        assertEquals("#b87848", hex(t.getValue("accent")))
        assertEquals("#100e0e", hex(t.getValue("bg")))
        assertEquals("#e4e0e1", hex(t.getValue("text")))
        assertEquals("#b87848", hex(t.getValue("bubble-accent")))
        assertEquals("#ffffff", hex(t.getValue("on-bubble-accent")))
        assertEquals("#1b1919", hex(t.getValue("card")))
    }

    @Test
    fun oceanPaleLiftsTheBubbleAndInksItsIcons() {
        val t = tokens("ocean", "pale")
        assertEquals("#a1cae8", hex(t.getValue("accent")))
        assertEquals("#0c0e12", hex(t.getValue("bg")))
        assertEquals("#9a9fa7", hex(t.getValue("text-2")))
        assertEquals("#a1cae8", hex(t.getValue("bubble-accent")))
        assertEquals("#121c23", hex(t.getValue("on-bubble-accent")))
    }

    @Test
    fun backgroundFollowsTheColour() {
        val dots = Look.paletteColours(Look.FAMILIES[0], Look.SHADES[2]).map { it.toList() }
        assertEquals(listOf(listOf(214, 147, 99), listOf(151, 125, 191), listOf(218, 175, 125),
            listOf(180, 106, 77), listOf(185, 167, 215), listOf(196, 137, 95)), dots)
    }
}
