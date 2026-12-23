package de.gamingdoodz.radiofinder

import org.junit.Assert.assertTrue
import org.junit.Test

class JetztImRadioTest {
    private fun now(cc: String, title: String) =
        LiveIndex.Now(Station("$cc$title", "S", "u", "", false, "", cc), title, 0L, 1_000L)

    @Test fun unbekanntesAuslandHinterHeimat() {
        val t = 60_000L
        val de = now("DE", "Unbekannt Lied")
        val pl = now("PL", "Na Swieta")
        val pop = mapOf(pl.normalized to 4, de.normalized to 1)   // Ausland sogar auf mehreren Sendern
        assertTrue(LiveIndex.score(de, pop, t) > LiveIndex.score(pl, pop, t))
    }
}
