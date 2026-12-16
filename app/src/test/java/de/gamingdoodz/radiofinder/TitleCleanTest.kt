package de.gamingdoodz.radiofinder

import org.junit.Assert.assertEquals
import org.junit.Test

class TitleCleanTest {
    private fun c(s: String) = TitleClean.strip(s)

    @Test fun klammernUndJahr() {
        assertEquals("Paul Young - I'm Gonna Tear Your Playhouse", c("Paul Young - I'm Gonna Tear Your Playhouse {1984}"))
        assertEquals("Queen - Bohemian Rhapsody", c("Queen - Bohemian Rhapsody (Remastered 2011)"))
        assertEquals("Queen - Bohemian Rhapsody", c("Queen - Bohemian Rhapsody [1975]"))
        assertEquals("Adele - Hello", c("Adele - Hello (Explicit)"))
        assertEquals("Taylor Swift - Love Story", c("Taylor Swift - Love Story (Taylor's Version)"))
        assertEquals("Taylor Swift - Love Story", c("Taylor Swift - Love Story Taylor's Version"))
    }

    @Test fun zusatzNachStrich() {
        assertEquals("Queen - Radio Ga Ga", c("Queen - Radio Ga Ga - Remastered 2011"))
        assertEquals("Wham! - Last Christmas", c("Wham! - Last Christmas - Radio Edit"))
        assertEquals("Wham! - Last Christmas", c("Wham! - Last Christmas – 2011 Remaster"))
        assertEquals("Depeche Mode - Enjoy the Silence", c("Depeche Mode - Enjoy the Silence - Club Mix"))
        assertEquals("Oasis - Wonderwall", c("Oasis - Wonderwall - Live"))
        assertEquals("Oasis - Wonderwall", c("Oasis - Wonderwall - Acoustic"))
        assertEquals("Avicii - Levels", c("Avicii - Levels - Original Mix"))
        assertEquals("Abba - Waterloo", c("Abba - Waterloo - Mono"))
    }

    @Test fun echterTitelBleibt() {
        // nur ein Strich: kein Zusatz abschneiden, auch wenn ein Stichwort im Titel vorkommt
        assertEquals("Queen - Live and Let Die", c("Queen - Live and Let Die"))
        assertEquals("Paul McCartney - Live and Let Die", c("Paul McCartney - Live and Let Die"))
        assertEquals("Mix Master - Radio Gaga", c("Mix Master - Radio Gaga"))
    }

    @Test fun featImTitel() {
        assertEquals("Calvin Harris - This Is What You Came For", c("Calvin Harris - This Is What You Came For feat. Rihanna"))
        assertEquals("Calvin Harris - Summer", c("Calvin Harris - Summer (feat. Someone)"))
        // Gast beim Künstler bleibt (wird später beim Suchen abgetrennt)
        assertEquals("Calvin Harris feat. Rihanna - We Found Love", c("Calvin Harris feat. Rihanna - We Found Love"))
    }

    @Test fun senderZusaetze() {
        assertEquals("Adele - Hello", c("*** Adele - Hello"))
        assertEquals("Adele - Hello", c("Jetzt: Adele - Hello"))
        assertEquals("Adele - Hello", c("NP: Adele - Hello"))
        assertEquals("Adele - Hello", c("Adele - Hello | SenderXY"))
        assertEquals("Adele - Hello", c("SenderXY | Adele - Hello"))
        assertEquals("Adele - Hello", c("Adele - Hello www.sender.de"))
        assertEquals("Adele - Hello", c("Adele - Hello #radio #hits"))
        assertEquals("Adele - Hello", c("Adele - Hello https://sender.de/hits"))
    }

    @Test fun nichtsLeerMachen() {
        assertEquals("(Intro)", c("(Intro)"))
        assertEquals("Verkehr", c("Verkehr"))
    }

    @Test fun reihenfolgeUmgekehrtGrossUmlaute() {
        // Wörter werden unabhängig von Reihenfolge, Groß-/Kleinschreibung und Akzenten verglichen
        val song = LiveIndex.Song(Entry("", Kind.TRACK, "Hello", "Adele", "", "", ""))
        assertEquals(true, song.matches(Scanner.normalize(c("HELLO - ADELE"))))
        assertEquals(true, song.matches(Scanner.normalize(c("The Adele - Hello"))))
        val s2 = LiveIndex.Song(Entry("", Kind.TRACK, "Über den Wolken", "Reinhard Mey", "", "", ""))
        assertEquals(true, s2.matches(Scanner.normalize(c("Reinhard Mey - Ueber den Wolken"))) || s2.matches(Scanner.normalize(c("Reinhard Mey - Uber den Wolken"))))
    }
}

class SenderKennungTest {
    @Test fun senderKennungKeinLied() {
        assertEquals(true, MixLogic.isStationTag("*** NDR 2 - ndr.de/ndr2"))
        assertEquals(true, MixLogic.isStationTag("NDR 2 - ndr.de/ndr2"))
        assertEquals(true, MixLogic.isStationTag("### Radio XY ###"))
        assertEquals(true, MixLogic.isTalkStation("classical,klassik", "Radio Swiss Classic"))
        assertEquals(false, MixLogic.isTalkStation("classic rock,rock", "Rock Antenne"))
        assertEquals(true, MixLogic.isTalkStation("", "WDR 3"))
        assertEquals(false, MixLogic.isTalkStation("pop", "WDR 2 Rhein und Ruhr"))
        assertEquals(true, MixLogic.isStationTag("1LIVE DIGGI - Infos und Playlist auch im Netz: 1LIVEDIGGI.de"))
        assertEquals(false, MixLogic.isMusicTitle("1LIVE DIGGI - Infos und Playlist auch im Netz: 1LIVEDIGGI.de"))
        assertEquals(true, MixLogic.isMusicTitle("Sia - Snowman"))
        assertEquals(false, MixLogic.isMusicTitle("Good old Country - Christmas Special 2020.2"))
        assertEquals(false, MixLogic.isStationTag("*** Verkehr"))
        assertEquals(false, MixLogic.isStationTag("Adele - Hello"))
        assertEquals(false, MixLogic.isStationTag("Wham! - Last Christmas"))
    }
}

class MarkeTest {
    @Test fun markeVornImSendernamen() {
        assertEquals(true, MixLogic.isStationJingle("90s90s - DIGITAL WEB", "90s90s Hits"))
        assertEquals(true, MixLogic.isStationJingle("90s90s - HipHop", "90s90s HipHop Charts"))
        assertEquals(false, MixLogic.isStationJingle("Queen - Bohemian Rhapsody", "Queen Greatest Songs"))
        assertEquals(false, MixLogic.isStationJingle("Adele - Hello", "Adele Fan Radio"))
    }
}

class SenderTextTest {
    @Test fun senderTextMitAdresseKeinLied() {
        val t = "Radio SRF 3 - Ein Angebot der SRG SSR - srf3.ch - studio@srf3.ch - instagram/srf3"
        assertEquals(false, MixLogic.isMusicTitle(t))
        assertEquals(true, MixLogic.isStationTag(t))
    }
}
