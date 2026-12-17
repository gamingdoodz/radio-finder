package de.gamingdoodz.radiofinder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TagesfixesTest {
    private val home = setOf("DE", "AT", "CH", "LI", "LU")

    @Test fun schonfristOhneTitel() {
        assertEquals(6_000L, MixLogic.talkNeededMs(true, 5_000L))
        assertEquals(3_000L, MixLogic.talkNeededMs(true, 25_000L))
        assertEquals(3_000L, MixLogic.talkNeededMs(false, 5_000L))
    }

    @Test fun kinderGeschichtenNurImHeimatland() {
        assertTrue(MixLogic.kidsStoryStation("kinder,märchen", "Schwany7 Märchen/Kinderradio", "DE", home))
        assertTrue(MixLogic.kidsStoryStation("hörspiel", "Radio", "", home))
        assertFalse(MixLogic.kidsStoryStation("kids", "Kids FM", "US", home))
        assertFalse(MixLogic.kidsStoryStation("pop,hits", "Radio Dresden", "DE", home))
    }

    @Test fun liveSchildFuerLaufendesLied() {
        assertTrue(MixLogic.playingMatches("Sia - Snowman Christmas Radio", "Snowman", "Sia · Vorschau"))
        assertFalse(MixLogic.playingMatches("Mariah Carey - All I Want For Christmas", "Snowman", "Sia · Vorschau"))
        assertFalse(MixLogic.playingMatches("Snowman Someone Else", "Snowman", "Sia · Vorschau"))
    }
}
