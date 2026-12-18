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

    @Test fun zeitenWerdenNichtVorgelesen() {
        val t = VerkehrAnsage.sprechtext(listOf("A9 | Nürnberg - München", "Stau", "Beginn: 17.12.2026 08:00", "Ende: 17.12.2026 18:00", "Länge: 3 km"))
        assertEquals("A 9, Nürnberg, München. Stau. Länge: 3 Kilometer.", t)
        assertFalse(t.contains("17.12"))
        assertFalse(t.contains("08:00"))
    }

    @Test fun zeitImSatzWirdEntfernt() =
        assertEquals("Stau.", VerkehrAnsage.sprechtext(listOf("Stau am 17.12.2026 um 08:00 Uhr")))

    @Test fun nurZeitZeile() {
        assertEquals(true, VerkehrAnsage.zeitZeile("Beginn: 17.12.2026 08:00"))
        assertEquals(false, VerkehrAnsage.zeitZeile("Stau mit 3 km Länge"))
    }

    @Test fun echteMeldung() {
        val k = VerkehrAnsage.kopf("A93", " Weiden -> Holledau")
        assertEquals("A93 in Richtung Holledau", k)
        val t = VerkehrAnsage.sprechtext(k, listOf(
            "A93: Weiden in Richtung Holledau, zwischen 0.4 Kilometer hinter Harberhof Ost und 0.3 Kilometer vor Anschlussstelle Siegenburg.",
            "Ereignisnummer: NLSB 2026 004186.", "Beginn: 17.12.2026 08:52"))
        assertEquals("A 93 in Richtung Holledau. zwischen 0,4 Kilometer hinter Harberhof Ost und 0,3 Kilometer vor Anschlussstelle Siegenburg.", t)
    }

    @Test fun echteZeilenMitPfeil() {
        val t = VerkehrAnsage.sprechtext("A93 in Richtung Holledau", listOf(
            "Beginn: 17.12.26 um 08:52 Uhr",
            "A93: Weiden -> Holledau, zwischen 0.4 km hinter Harberhof Ost und 0.3 km vor AS Siegenburg",
            "Ereignisnummer: NLSB_2026_004186"))
        assertEquals("A 93 in Richtung Holledau. zwischen 0,4 Kilometer hinter Harberhof Ost und 0,3 Kilometer vor Anschlussstelle Siegenburg.", t)
    }

    @Test fun sperrungMitArt() {
        assertEquals("Sperrung auf A93 in Richtung Holledau", VerkehrAnsage.kopf("A93", "Weiden -> Holledau", "Sperrung"))
        val t = VerkehrAnsage.sprechtext("Sperrung auf A93 in Richtung Holledau", listOf("A93: Weiden -> Holledau, zwischen AS Siegenburg und Abensberg"))
        assertEquals("Sperrung auf A 93 in Richtung Holledau. zwischen Anschlussstelle Siegenburg und Abensberg.", t)
    }

    @Test fun stauArt() {
        assertEquals("Stau", VerkehrAnsage.staubArt("STATIONARY_TRAFFIC"))
        assertEquals("Zähfließender Verkehr", VerkehrAnsage.staubArt("slow_traffic"))
        assertEquals("", VerkehrAnsage.staubArt(""))
    }
}
