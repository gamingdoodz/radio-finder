package de.gamingdoodz.radiofinder

import org.junit.Assert.assertTrue
import org.junit.Test

class ErklaerungTest {
    @Test fun karten_sind_gefuellt() {
        assertTrue(Erklaerung.karten.size >= 10)
        Erklaerung.karten.forEach { assertTrue(it.titel, it.titel.isNotBlank() && it.punkte.isNotEmpty() && it.punkte.all { p -> p.isNotBlank() }) }
    }

    @Test fun keine_rechtsgarantie_und_keine_privaten_daten() {
        val alles = Erklaerung.karten.joinToString(" ") { it.titel + " " + it.punkte.joinToString(" ") }.lowercase()
        assertTrue(!alles.contains("garantiert") && !alles.contains("100 %"))
        assertTrue(alles.contains("keine rechtsgarantie"))
        assertTrue(Regex("[a-z0-9._-]+@[a-z0-9.-]+").findAll(alles).all { it.value == "hitradar.app@gmail.com" })
    }
}
