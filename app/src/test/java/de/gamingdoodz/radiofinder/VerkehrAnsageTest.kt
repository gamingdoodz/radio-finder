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

    @Test fun pfeilWirdRichtung() = assertEquals("A 7 in Richtung München.", VerkehrAnsage.sprechtext(listOf("A7 -> München")))

    @Test fun zeichenUndAbkuerzungen() {
        assertEquals("Stau 3 Kilometer, Anschlussstelle Nürnberg Fürth.", VerkehrAnsage.sprechtext(listOf("Stau 3 km - AS Nürnberg-Fürth")))
        assertEquals("A 9, Berlin. Richtung Süden.", VerkehrAnsage.sprechtext(listOf("A9 | Berlin", "", "Richtung Süden")))
    }

    @Test fun keineSonderzeichen() {
        val t = VerkehrAnsage.sprechtext(listOf("A1 > Köln (Stau) *Achtung* & Gefahr <b>"))
        assertFalse(t.any { it in "<>()*&|" })
    }

    @Test fun dauerSchaetzung() {
        assertEquals(0L, VerkehrAnsage.estimate(listOf("")))
        // 130 Zeichen = 10 s, zwei Texte = eine Pause von 0,7 s
        assertEquals(10_000L + 10_000L + 700L, VerkehrAnsage.estimate(listOf("a".repeat(130), "b".repeat(130))))
    }

    @Test fun keinStatusOhneVorlesen() = org.junit.Assert.assertNull(VerkehrAnsage.status())
}
