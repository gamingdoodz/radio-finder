package de.gamingdoodz.radiofinder

/** Zusätze in Radio-Titeln entfernen, damit Cover- und Längen-Suche das Lied finden ("Künstler - Titel" bleibt übrig). */
object TitleClean {
    private val URL = Regex("(?i)(https?://|www\\.)\\S+|#\\w+")
    private val PREFIX = Regex("(?i)^(?:[\\s*#>•♪♫▶]+|(?:jetzt|aktuell|gerade|now playing|now|np|on air|ab jetzt)\\s*[:：]\\s*)+")
    private val BRACKETS = Regex("\\{[^}]*\\}|\\([^)]*\\)|\\[[^\\]]*\\]")
    private val TAYLOR = Regex("(?i)\\s*taylor'?s version")
    private val KEYWORD = Regex("(?i)\\b(remaster(ed)?|re-?mix|edit|version|mix|live|acoustic|explicit|clean|mono|stereo|extended|instrumental|karaoke|bonus|demo|radio|single|album|original|deluxe)\\b")
    private val FEAT = Regex("(?i)\\s+(feat\\.?|ft\\.?|featuring)\\s+.+$")

    fun strip(raw: String): String {
        var s = raw.replace(URL, " ")
        // "SenderXY | Künstler - Titel" oder "Künstler - Titel | SenderXY": den Teil mit " - " nehmen
        if (s.contains('|') || s.contains('｜')) {
            val parts = s.split('|', '｜').map { it.trim() }
            s = parts.firstOrNull { it.contains(" - ") || it.contains(" – ") } ?: parts.first()
        }
        s = s.replace(PREFIX, "").replace(BRACKETS, " ").replace(TAYLOR, "").replace(" – ", " - ")
        // "Künstler - Titel - Remastered 2011" / "- Radio Edit" / "- Live": Zusatz hinter dem zweiten Strich weg
        while (s.indexOf(" - ") != s.lastIndexOf(" - ")) {
            val i = s.lastIndexOf(" - ")
            if (!KEYWORD.containsMatchIn(s.substring(i + 3))) break
            s = s.substring(0, i)
        }
        // "Titel feat. Gast" -> "Titel" (nur im Titelteil)
        val d = s.indexOf(" - ")
        if (d >= 0) s = s.substring(0, d + 3) + s.substring(d + 3).replace(FEAT, "")
        s = s.replace(Regex("\\s+"), " ").trim().trimEnd('-', '–', ' ')
        return s.ifBlank { raw.trim() }
    }
}
