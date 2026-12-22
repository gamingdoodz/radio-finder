package de.gamingdoodz.radiofinder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SchalterQuellenTest {
    @Test fun hostZuQuelle() {
        assertEquals("jamendo", Schalter.quelleVon("api.jamendo.com"))
        assertEquals("radiobrowser", Schalter.quelleVon("de1.api.radio-browser.info"))
        assertEquals("verkehr", Schalter.quelleVon("verkehr.autobahn.de"))
        assertEquals(null, Schalter.quelleVon("evilarchive.org"))
    }
    @Test fun ohneSchalterAlleAn() {
        assertTrue(Schalter.urlErlaubt("https://api.jamendo.com/v3.0/tracks"))
        assertTrue(Schalter.quelleAn("deezer"))
    }
}
