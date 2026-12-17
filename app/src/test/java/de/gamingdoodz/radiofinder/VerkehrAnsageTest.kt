package de.gamingdoodz.radiofinder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class VerkehrAnsageTest {
    @Test fun ok() = assertEquals("Verkehr jetzt: Land BY, Standort, 15 Straßen, 3 Meldungen, 1.5 s", VerkehrAnsage.diagText("BY", true, 15, 3, 1500))

    @Test fun fehlerUndOhneLand() {
        val t = VerkehrAnsage.diagText("", false, 0, null, 8000)
        assertEquals("Verkehr jetzt: Land ?, Einstellung, 0 Straßen, FEHLER (nicht erreichbar), 8.0 s", t)
        assertFalse(t.contains("Meldungen"))
    }
}
