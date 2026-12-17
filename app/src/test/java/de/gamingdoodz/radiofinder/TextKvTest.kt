package de.gamingdoodz.radiofinder

import org.junit.Assert.assertEquals
import org.junit.Test

class TextKvTest {
    @Test fun schluesselWertTitel() {
        assertEquals("Dean Martin - White Christmas", Text.clean("Dean Martin - text=\"White Christmas\" song_spot=\"M\" MediaBaseId=\"123\""))
        assertEquals("Song", Text.clean("text=\"Song\" song_spot=\"M\""))
        assertEquals("Eminem Lose Yourself", Text.clean("Eminem_Lose_Yourself"))
    }
}
