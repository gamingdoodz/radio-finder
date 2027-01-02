package de.gamingdoodz.radiofinder

import java.text.Normalizer
import java.util.Locale

/**
 * Regeln für Suche und Hit-Mix ohne Android-Abhängigkeiten (in Unit-Tests prüfbar):
 * - welche Musikrichtung jemand sucht ("Rock", "Rockmusik", "hard rock", "Songs aus den 80ern"),
 * - ob ein Sender wirklich zu einer Richtung passt (Tags/Name, nicht nur irgendwo "rock" in den Tags),
 * - ob zwei Radiotitel dasselbe Lied sind.
 */
object MixLogic {
    private val MARKS = Regex("\\p{Mn}+")
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

    /** Kleinbuchstaben, ohne Akzente/Umlaut-Punkte, nur Wörter mit einem Leerzeichen dazwischen. */
    fun normalize(s: String): String {
        val n = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(MARKS, "")
        return n.replace(NON_WORD, " ").trim()
    }

    // ---------------- Suche: welche Musikrichtung ist gemeint? ----------------

    /** Reihenfolge zählt: Speziellere Richtungen zuerst (Rock-Klassiker vor Rock, Deutschrap vor Rap). */
    private val rules: List<Pair<String, Regex>> = listOf(
        "xmas" to "weihnacht|christmas|xmas|\\badvent",
        "kids" to "kinderlied|kindermusik|kinder musik|kinderdisco|\\bkinder\\b|kids music|\\bkids\\b",
        "rockclassics" to "classic rock|rock ?klassiker|klassik ?rock|rock classics|classicrock|70er rock|80er rock",
        "80s" to "\\b80er|achtziger|\\b80s\\b|eighties",
        "90s" to "\\b90er|neunziger|\\b90s\\b|nineties",
        "2000s" to "\\b2000er|nuller|\\b2000s\\b|\\b00er",
        "oldies" to "oldie|\\b60er|\\b70er|sechziger|siebziger|\\b60s\\b|\\b70s\\b",
        "deutschrap" to "deutschrap|deutsch ?rap|german rap|deutscher rap",
        "rap" to "\\brap\\b|\\brapmusik|hip ?hop|\\brnb\\b|\\br n b\\b|\\btrap\\b|\\burban\\b",
        "schlager" to "schlager|volksmusik|discofox|volkstumlich",
        "party" to "\\bparty|ballermann|apres|mallorca|stimmungs",
        "rock" to "\\b\\w*rock(musik|n|s)?\\b|\\bpunk\\b|punkrock|grunge|\\bmetal\\b|heavy metal|\\balternative\\b|\\bindie\\b|\\bemo\\b",
        "dance" to "\\bdance|techno|\\bhouse\\b|\\bedm\\b|electro|elektro|electronic|\\btrance\\b|hardstyle|dubstep|drum (and|n) bass|\\bdnb\\b",
        "summer" to "sommerhit|summer hit|sommer hits|summer hits",
        "chill" to "chill|entspann|\\bruhig|lounge|ambient|\\brelax",
        "jazz" to "\\bjazz|\\bsoul\\b|\\bblues\\b|\\bfunk\\b|\\bswing\\b",
        "classic" to "klassik|klassisch|classical|orchester|\\boper\\b|sinfonie|symphon",
        "latin" to "\\blatin|reggaeton|\\bsalsa\\b|bachata",
        "country" to "\\bcountry\\b|\\bwestern\\b",
        "pop" to "\\bpop\\b|deutschpop|deutsch pop|popmusik|\\bkpop\\b|k pop",
        "charts" to "\\bcharts?\\b|top ?40|hitparade|aktuelle hits|\\bhits\\b",
    ).map { (k, rx) -> k to Regex(rx) }

    /** Wörter, die eine Suche nach einer Richtung nicht zu einer Liedsuche machen ("Rock Musik", "beste 80er Hits"). */
    private val filler = setOf(
        "songs", "song", "lieder", "lied", "musik", "music", "hits", "hit", "mix", "radio", "sender", "playlist",
        "aus", "den", "der", "die", "das", "und", "and", "n", "roll", "von", "mit", "nur", "gute", "guter", "beste", "besten",
        "best", "of", "neue", "neu", "alte", "alter", "top", "40", "aktuelle", "aktuell", "sachen", "irgendwas", "was",
        "hard", "heavy", "classic", "deutsch", "deutsche", "deutscher", "german", "spiel", "spiele", "play", "bitte", "mal",
        "jahre", "zum", "fur", "genre", "richtung", "stil", "ski", "hip", "hop", "r", "b", "drum", "bass", "k",
    )

    /** "Rock", "Rockmusik", "hard rock", "Songs aus den 80ern" → Schlüssel der Richtung. "Rock DJ", "Kid Rock" → null (Lied/Künstler). */
    fun genreKeyFor(query: String): String? {
        val t = normalize(query)
        if (t.isEmpty()) return null
        val words = t.split(" ")
        val key = rules.firstOrNull { (_, rx) -> rx.containsMatchIn(t) }?.first ?: return null
        // Jedes Wort muss eine Richtung oder ein Füllwort sein, sonst ist es ein Lied oder Künstler ("Kid Rock")
        val onlyGenre = words.all { w -> w in filler || rules.any { (_, rx) -> rx.containsMatchIn(w) } }
        return if (onlyGenre) key else null
    }

    // ---------------- Sender: passt er wirklich zur Richtung? ----------------

    private class StationRule(val good: Regex, val bad: Regex?)

    private val stationRules: Map<String, StationRule> = mapOf(
        "rock" to StationRule(Regex("rock|metal|punk|grunge|alternative|indie"), Regex("^(pop|top 40|top40|charts|hits|schlager|dance|hip hop|news|talk|80s|90s|oldies|adult contemporary|easy listening)$")),
        "rockclassics" to StationRule(Regex("classic rock|rock|70s|hard rock|blues rock"), Regex("^(pop|top 40|charts|hits|schlager|dance|hip hop|news|talk)$")),
        "pop" to StationRule(Regex("pop|hits|charts|top 40|top40|adult contemporary"), Regex("^(news|talk|klassik|classical|schlager|metal|jazz)$")),
        "charts" to StationRule(Regex("charts|top 40|top40|hits|pop"), Regex("^(news|talk|klassik|classical|metal)$")),
        "rap" to StationRule(Regex("hip ?hop|rap|rnb|r&b|urban|trap"), Regex("^(schlager|news|talk|classical|rock|80s|oldies)$")),
        "deutschrap" to StationRule(Regex("deutschrap|deutsch rap|german rap|hip ?hop|rap"), Regex("^(schlager|news|talk|classical|rock)$")),
        "dance" to StationRule(Regex("dance|electro|electronic|edm|house|techno|trance|club|remix"), Regex("^(schlager|news|talk|classical|rock|metal|jazz|oldies)$")),
        "schlager" to StationRule(Regex("schlager|volksmusik|discofox|deutsch"), Regex("^(rock|metal|hip hop|rap|dance|techno|news|talk)$")),
        "party" to StationRule(Regex("party|ballermann|apres|mallorca|stimmung|schlager"), Regex("^(news|talk|classical|jazz)$")),
        "80s" to StationRule(Regex("80s|80er|eighties"), Regex("^(news|talk)$")),
        "90s" to StationRule(Regex("90s|90er|nineties"), Regex("^(news|talk)$")),
        "2000s" to StationRule(Regex("2000s|2000er|00s"), Regex("^(news|talk)$")),
        "oldies" to StationRule(Regex("oldies|60s|70s|50s|60er|70er"), Regex("^(news|talk|hip hop|techno)$")),
        "chill" to StationRule(Regex("chill|lounge|ambient|relax|easy listening|smooth"), Regex("^(news|talk|metal|hip hop|techno|hardstyle)$")),
        "jazz" to StationRule(Regex("jazz|soul|blues|swing|funk"), Regex("^(news|talk|schlager|metal)$")),
        "classic" to StationRule(Regex("classical|klassik|klassische|orchestra|opera|oper|baroque"), Regex("^(news|talk|pop|rock|hits)$")),
        "latin" to StationRule(Regex("latin|reggaeton|salsa|bachata|cumbia|latino"), Regex("^(news|talk|schlager)$")),
        "country" to StationRule(Regex("country|western|americana|bluegrass"), Regex("^(news|talk|hip hop|techno)$")),
        "summer" to StationRule(Regex("summer|sommer|hits|party|dance|pop"), Regex("^(news|talk|classical)$")),
    )

    /**
     * Wie gut passt ein Sender zur Richtung? Name zählt am meisten ("ROCK ANTENNE"),
     * dann passende Tags. Tags wie "pop, hits, charts" neben "rock" ziehen ab (Hit-Sender, die auch mal Rock spielen).
     * Ohne Regel (Weihnachten, Kinder: eigene Listen) oder ohne Tags: neutral 2.
     */
    fun stationScore(genreKey: String, tags: String, name: String): Int {
        val rule = stationRules[genreKey] ?: return 2
        val tokens = tags.lowercase(Locale.ROOT).split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val nameHit = rule.good.containsMatchIn(normalize(name))
        if (tokens.isEmpty()) return if (nameHit) 5 else 2
        val good = tokens.count { rule.good.containsMatchIn(it) }
        val bad = rule.bad?.let { b -> tokens.count { b.matches(it) } } ?: 0
        val firstGood = rule.good.containsMatchIn(tokens.first())
        return (if (nameHit) 3 else 0) + good.coerceAtMost(3) * 2 + (if (firstGood) 1 else 0) - bad * 2
    }

    /** Klare Richtung eines Senders (z. B. "rock" bei ROCK ANTENNE), null = gemischt/unklar (Hits, Pop, Sommer). */
    fun mainGenre(tags: String, name: String): String? =
        stationRules.keys.filter { it != "summer" }
            .map { it to stationScore(it, tags, name) }
            .filter { it.second >= 5 }
            .maxByOrNull { it.second }?.first

    /** Sender passt zur Richtung (mindestens ein passender Tag und nicht vor allem ein Hit-/Pop-Sender). */
    fun stationFits(genreKey: String, tags: String, name: String) = stationScore(genreKey, tags, name) >= 2

    /**
     * Mix mit klarer Richtung: dort darf nie "irgendeine Musik" kommen, nur Lieder der Liste oder
     * Musik auf passenden Sendern. Offen sind nur Charts, "Mein Mix", Lieblingssender und Meistgespielt.
     */
    fun focused(genreKey: String?): Boolean =
        genreKey != null && genreKey !in setOf("charts", "mine", "favs", "radiocharts", "pl:rising", "pl:radiocharts", "pl:community")

    /** Bei diesen Richtungen gehören die deutschen Top-Charts dazu, bei allen anderen nicht (sonst Pop im Rock-Mix). */
    fun chartsBelongTo(genreKey: String?): Boolean = genreKey == null || genreKey == "charts" || genreKey == "pop"

    // ---------------- Lieder vergleichen ----------------

    /**
     * Dasselbe Lied, nur anders geschrieben ("(Radio Edit)", "feat.", andere Reihenfolge)?
     * Beide Titel normalisiert. Mindestens 2 gemeinsame Wörter; der kürzere steckt ganz im längeren, oder 85 % sind gleich.
     */
    fun sameSong(a: String, b: String?): Boolean {
        if (b == null) return false
        if (a == b) return true
        val wa = songWords(a)
        val wb = songWords(b)
        if (wa.isEmpty() || wb.isEmpty()) return false
        if (wa == wb) return true
        val common = wa.intersect(wb).size
        if (common < 2) return false
        // Ein Titel steckt ganz im anderen ("… feat. Sia", "Live"): dasselbe Lied – aber nur bei genug Wörtern
        // (nur "Ed Sheeran" ist nicht "Ed Sheeran - Perfect")
        if (common == minOf(wa.size, wb.size)) return common >= 3 && maxOf(wa.size, wb.size) - common <= 2
        // Beide haben eigene Wörter: fast alles muss gleich sein. Sonst wären zwei Lieder desselben Künstlers
        // mit langem Namen ("Red Hot Chili Peppers - Californication" / "- Otherside") fälschlich gleich.
        return common >= 0.85 * maxOf(wa.size, wb.size)
    }

    /** Zusätze, die nichts über das Lied sagen. */
    private val noise = setOf("radio", "edit", "version", "remastered", "remaster", "feat", "ft", "featuring", "mix", "original", "single", "album", "the", "der", "die", "das")

    private fun songWords(s: String) = s.split(" ").filter { it.length >= 2 && it !in noise }.toSet()

    /** Kommt das Wort als ganzes Wort vor? Kurze Wörter (bis 3 Buchstaben) nur ganz, sonst reicht der Wortanfang ("love" in "lovesong"). */
    fun hasWord(normalizedText: String, word: String): Boolean {
        if (word.isEmpty()) return false
        var i = normalizedText.indexOf(word)
        while (i >= 0) {
            val startOk = i == 0 || normalizedText[i - 1] == ' '
            val end = i + word.length
            val endOk = end == normalizedText.length || normalizedText[end] == ' ' || word.length >= 4
            if (startOk && endOk) return true
            i = normalizedText.indexOf(word, i + 1)
        }
        return false
    }

    /**
     * Sender schickt seinen Namen als "Künstler" ("ROCK ANTENNE - Wir rocken Bayern", "RADIO BOB! - Live"):
     * das ist ein Jingle/Slogan, kein Lied. Nur wenn der Teil vor dem Strich genau der Sendername ist
     * (so bleibt "Bob Marley - Jamming" auf Radio Bob ein Lied).
     */
    private val jingleWords = setOf("web", "digital", "stream", "online", "webradio", "live", "radio", "hits", "mix", "channel", "hq", "hd", "aac", "mp3", "hiphop", "hip", "hop", "rock", "pop", "dance", "charts", "music")

    fun isStationJingle(title: String, stationName: String?): Boolean {
        if (stationName.isNullOrBlank()) return false
        val artist = normalize(title.substringBefore(" - ").substringBefore(" – "))
        if (artist.isEmpty() || artist == normalize(title)) return false
        val name = normalize(stationName)
        if (name.length < 3) return false
        val core = name.split(" ").filter { it !in stationNoise }.joinToString(" ")
        if (artist == name || (core.length >= 3 && artist == core)) return true
        // Marke vorn im Sendernamen ("90s90s - DIGITAL WEB" bei "90s90s Hits"): Ziffern in der Marke oder Beschreibung wie web/hiphop/stream
        if (artist.length >= 4 && name.startsWith("$artist ")) {
            val song = normalize(title.substringAfter(" - ").substringAfter(" – "))
            if (artist.any { it.isDigit() } || song.split(" ").all { it in jingleWords || it in name.split(" ") }) return true
        }
        // Marke ohne Leerzeichen im Sendernamen ("ROCK ANTENNE - Classic Perlen" bei "ROCKANTENNE Classic Perlen (64 kbps AAC)")
        val sq = artist.replace(" ", "")
        if (sq.length >= 5 && name.replace(" ", "").startsWith(sq)) {
            val song = normalize(title.substringAfter(" - ").substringAfter(" – ")).split(" ")
            if (song.all { it in jingleWords || it in name.split(" ") }) return true
        }
        return false
    }

    /** Markenname eines Senders ohne Leerzeichen ("RADIO BOB! Classic Rock" -> "radiobob", "Sunshine Live - Techno" -> "sunshinelive"). */
    fun stationBrands(stationName: String): List<String> {
        val full = normalize(stationName).replace(" ", "")
        val head = normalize(stationName.substringBefore(" - ").substringBefore(" – ").substringBefore("!").substringBefore("|").substringBefore("(")).replace(" ", "")
        return listOf(full, head).filter { it.length >= 4 }.distinct()
    }

    private val radioWord = Regex("radio\\b|fm\\b|\\blive\\b|antenne|\\bsender\\b")
    private val programWords = setOf("rock", "classic", "classics", "metal", "power", "stoner", "emo", "punk", "techno", "house", "trance",
        "party", "lounge", "festival", "festivalsommer", "simulcast", "chillout", "chill", "unplugged", "songs", "hits", "mix", "woodstock",
        "kuschelrock", "christmas", "weihnachten", "mittelalter", "drum", "n", "and", "bass", "nu", "disco", "soft", "hard", "alternative",
        "gute", "nacht", "musik", "music", "live", "deep", "sleep", "meditation", "late", "night", "jingle", "70er", "80er", "90er", "2000er",
        "60er", "50er", "70s", "80s", "90s", "oldies", "schlager", "pop", "dance", "charts", "top", "40", "100", "best", "of", "the", "die", "der",
        "das", "und", "radio", "fm", "stream", "kids", "kinder", "test", "a", "b", "rwi", "1", "2", "3", "lounge", "edm", "club", "summer", "sommer")

    /**
     * Sendername statt Lied, z. B. "RADIO BOB - Classic Rock", "SUNSHINE LIVE - Techno", "Rockland Radio - Neuwied":
     * Künstler-Teil ist ein Sendername (oder klingt wie einer) und der Rest ist nur Programm/Ort.
     * "Queen - Bohemian Rhapsody" bleibt ein Lied, auch wenn es einen Sender "Queen" gibt.
     */
    fun isProgramTitle(title: String, brands: Set<String>): Boolean {
        if (!title.contains(" - ") && !title.contains(" – ")) return false
        val artistRaw = normalize(title.substringBefore(" - ").substringBefore(" – "))
        val song = normalize(title.substringAfter(" - ").substringAfter(" – "))
        if (artistRaw.isEmpty() || song.isEmpty()) return false
        val artist = artistRaw.replace(" ", "")
        val radioish = radioWord.containsMatchIn(artistRaw)
        val brand = artist.length >= 4 && (artist in brands || brands.any { it.startsWith(artist) && it.length - artist.length <= 25 })
        val programSong = song.split(" ").all { it in programWords || it.all(Char::isDigit) }
        // Sendername mit Vorsilbe ("Radio Burgenland" bei "ORF Radio Burgenland") und Slogan als Titel
        val brandInside = radioish && artist.length >= 8 && brands.any { it.contains(artist) || (it.length >= 4 && artist.contains(it)) }
        return (programSong && (radioish || brand)) || (brand && radioish) || brandInside || artistRaw == "jingle"
    }

    private val stationNoise = setOf("radio", "fm", "live", "stream", "webradio", "online", "de", "the", "das", "der", "die")

    // ---------------- Liedtitel oder Ansage? ----------------

    private val talkWords = Regex("(?i)nachrichten|news|verkehr|wetter|werbung|podcast|interview|magazin|sendung|moderation|gewinnspiel|horoskop|b[öo]rsen|sportschau|sportnachrichten|wetterbericht|verkehrsmeldung|h[öo]rspiel|kolumne|werbeblock|werbepause")

    private val junk = Regex("(?i)verbraucherinfo|ein angebot de[rs]|livestream|anzeige|hotline|jetzt anrufen|www\\.|" +
        "\\b[\\w-]+\\.(com|de|ch|at|fm|net|org|info|eu|io|radio)\\b|\\d{3,}[\\s/-]\\d{2,}")

    /** Verkehr/Nachrichten/Wetter-Ansage als Titel (ohne "Künstler - Titel"), z. B. "*** Verkehr". Im Auto erwünscht, sonst wie Werbung. */
    fun isServiceTitle(title: String) = title.isNotBlank() && !title.contains(" - ") && !title.contains(" – ") &&
        Regex("(?i)verkehr|nachrichten|news|wetter|staumeldung|blitzer").containsMatchIn(title)

    fun isTrafficTitle(title: String) = isServiceTitle(title) && Regex("(?i)verkehr|stau|blitzer").containsMatchIn(title)

    /** Ein Liedtitel sieht meist so aus: "Künstler - Titel". Sendungen, Nachrichten, Werbung nicht. */
    fun isMusicTitle(title: String) =
        (title.contains(" - ") || title.contains(" – ")) && !talkWords.containsMatchIn(title) && !junk.containsMatchIn(title) && !numbersOnly.matches(title.trim()) &&
            !decorated.containsMatchIn(title.trim()) && !freqLike.containsMatchIn(title.substringBefore(" - ").substringBefore(" – ")) && !showLike.containsMatchIn(title) && !urlLike.containsMatchIn(title) && !infoText.containsMatchIn(title)

    /** Sender-Slogan mit Frequenz vorn ("Berliner Rundfunk 91,4 - Die besten Hits aller Zeiten.") ist kein Lied. */
    private val freqLike = Regex("\\b(8[7-9]|9\\d|10[0-8])[,.]\\d\\b")

    /** Sendung/Podcast statt Lied: Datum im Titel ("du 14.12.2026"), "Part 4", "Episode", "Folge", "Podcast". */
    private val showLike = Regex("(?i)\\b\\d{1,2}[./]\\d{1,2}[./]\\d{2,4}\\b|\\b(part|teil|episode|folge|ep\\.?)\\s*\\d+\\b|podcast|\\bsampler\\b|\\bjournal\\b|radio station|number (1|one) radio|hit music only|\\bnonstop\\b|(christmas|xmas|weihnachts)\\s+special|special\\s+(19|20)\\d\\d")

    /** Hinweistexte der Sender ("1LIVE DIGGI - Infos und Playlist auch im Netz") sind kein Lied. */
    private val infoText = Regex("(?i)\\bim netz\\b|infos und playlist|playlist auch|mehr infos|im internet")

    private val urlLike = Regex("(?i)\\b[\\w-]+\\.(com|de|ch|at|fm|net|org|info|eu|io|radio)\\b|www\\.")

    /** Senderkennung statt Lied ("*** NDR 2 - ndr.de/ndr2"): nicht als Titel zeigen, lieber den Sendernamen. Verkehr/Nachrichten bleiben sichtbar. */
    fun isStationTag(title: String): Boolean {
        val t = title.trim()
        if (t.isEmpty() || isServiceTitle(t.trimStart('*', '#', '+', '=', '>', '~', '_', '|', ' '))) return false
        return decorated.containsMatchIn(t) || infoText.containsMatchIn(t) || (urlLike.containsMatchIn(t) && !isMusicTitle(t))
    }

    /** Senderkennungen mit Zierzeichen vorn ("*** Bayern 1 - Gehört ins Leben", "### Sender ###") sind kein Lied. */
    private val decorated = Regex("^[*#+=>~_|]{2,}")

    /** Nur Nummern ("9999999 - 9999999", Kennungen mancher Sender-Systeme) ist kein Liedtitel. */
    private val numbersOnly = Regex("^[\\d\\s._#–-]+$")

    // ---------------- Daumen runter ----------------

    /** Künstler-Teil eines Radiotitels ("Künstler - Titel"), normalisiert. */
    fun artistOf(title: String): String = normalize(title.substringBefore(" - ").substringBefore(" – "))

    /** Schlüssel eines Liedes (normalisiert, ohne Zusätze wie "Radio Edit"), für "nicht mehr spielen". */
    fun songKey(title: String): String = normalize(title.replace(BRACKETS, " "))
    private val BRACKETS = Regex("\\(.*?\\)|\\[.*?\\]")

    /**
     * Soll dieses Lied im Mix nicht kommen? Gleiches Lied (auch anders geschrieben) oder ein abgelehnter Künstler
     * (als ganze Wörter im Künstler-Teil, "Queen" sperrt nicht "Queensryche" … aber "Queen & David Bowie").
     */
    fun disliked(title: String, songs: Set<String>, artists: Set<String>): Boolean {
        if (songs.isEmpty() && artists.isEmpty()) return false
        val key = songKey(title)
        if (songs.any { it == key || sameSong(key, it) }) return true
        val artist = artistOf(title)
        if (artist.isEmpty()) return false
        return artists.any { a -> a.isNotEmpty() && a.split(" ").all { w -> artist.split(" ").contains(w) } }
    }

    // ---------------- Fast vorbei, obwohl der Anfang unbekannt ist ----------------

    /**
     * als es dauert (minus 2 Min.), oder ohne Länge schon über 2 Min., ist es wohl fast vorbei (echtes Alter ist höher).
     * als es dauert (minus 1 Min.), oder ohne Länge schon über 3 Min., ist es wohl fast vorbei.
     */
    fun unknownStartAlmostOver(seenForMs: Long, durMs: Long): Boolean =
        if (durMs > 0) seenForMs > durMs - 180_000L else seenForMs > 90_000L

    /**
     * Lied mit (ungefähr) bekanntem Anfang fast vorbei? Unsicherheit des Anfangs (accMs, vom Server) wird abgezogen:
     * lieber ein Lied auslassen, als bei einem mit nur noch 30 s Rest zu landen.
     * Länge unbekannt: ein Radio-Lied dauert meist 3–3,5 Min. – nach 2 Min. ist es zu spät (früher 3,5 Min.,
     * da kamen Lieder mit unter 1 Min. Rest).
     */
    fun almostOver(ageMs: Long, durMs: Long, accMs: Long = 0L): Boolean {
        val age = ageMs + accMs.coerceIn(0L, 30_000L)
        return if (durMs > 0) durMs - age < 90_000L else age > 120_000L
    }

    /**
     * Gemerkte Liedende-Abweichung eines Senders nachführen. Erste Messung gilt voll (statt nur zu einem Drittel),
     * danach 1/3; eine Messung weit neben dem Gewohnten (>15 s) zählt nur 1/6 (Ausreißer: Werbung, Übergang).
     */
    fun nextEndOffset(old: Long, samples: Int, err: Long): Long {
        val e = err.coerceIn(-20_000L, 20_000L)
        val v = when {
            samples <= 0 -> e
            kotlin.math.abs(e - old) > 15_000L -> old + (e - old) / 6
            else -> old + (e - old) / 3
        }
        return v.coerceIn(-20_000L, 20_000L)
    }

    /** Wie viel vom Lied ist noch übrig (ms)? null = Länge unbekannt. */
    fun leftMs(ageMs: Long, durMs: Long): Long? = if (durMs > 0) durMs - ageMs else null

    /** Pegel (dBFS) aus Quadratsumme und Anzahl. */
    fun levelDb(sumSq: Double, n: Int): Float =
        if (n <= 0 || sumSq <= 0.0) -90f else (10.0 * kotlin.math.log10(sumSq / n)).toFloat()

    /** Kurze Pause zwischen Liedern: sehr leise und deutlich leiser als die gewohnte Musik dieses Senders. */
    fun isGap(db: Float, musicDb: Float): Boolean =
        db < -42f && (musicDb.isNaN() || db < musicDb - 22f)

    /**
     * Musik/Sprache aus gemittelten YAMNet-Werten (speech, music, singing = höchste Klasse je Gruppe).
     * Meldet der Sender gerade einen Liedtitel und ist deutlich Gesang dabei, gilt "Sprache" nicht (Gesang/Rap wird oft so erkannt).
     */
    fun soundVerdict(speech: Float, music: Float, singing: Float, songTitle: Boolean): SoundSense.State = when {
        music >= 0.45f && speech < 0.35f -> SoundSense.State.MUSIC
        speech >= 0.45f && speech >= music * 0.7f ->
            if (songTitle && singing >= 0.25f && music >= 0.3f) SoundSense.State.UNKNOWN else SoundSense.State.TALK
        else -> SoundSense.State.UNKNOWN
    }

    // ---------------- Gleiche Lautstärke zwischen Sendern ----------------

    /** Zielpegel für Musik (dBFS, gemessen als RMS). */
    const val TARGET_DB = -16f

    /** Verstärkung in dB, damit ein Sender mit diesem Pegel so laut ist wie die anderen (höchstens ±8 dB). */
    fun loudnessGain(stationDb: Float): Float =
        if (stationDb.isNaN() || stationDb < -60f) 0f else (TARGET_DB - stationDb).coerceIn(-8f, 8f)

    /** RMS-Pegel eines Tonstücks in dBFS (-90 bei Stille). */
    fun rmsDb(samples: FloatArray): Float {
        if (samples.isEmpty()) return -90f
        var sum = 0.0
        for (v in samples) sum += v * v
        val rms = kotlin.math.sqrt(sum / samples.size)
        return if (rms <= 1e-5) -90f else (20 * kotlin.math.log10(rms)).toFloat()
    }

    // ---------------- Gleicher Sender, andere Qualität ----------------

    private val quality = Regex("^(flac|meta|aac|aacplus|aac\\+|mp3|ogg|opus|hq|lq|hd|hifi|lossless|\\d+k|\\d+kbps|kbps|kbit|kbit/s|stream|mobile)$")

    /** Zeile für den Player: welches Lied als Nächstes kommt (leer = nichts anzeigen). */
    fun nextUpLine(title: String?): String? =
        title?.trim()?.takeIf { it.length >= 3 }?.let { "Als Nächstes: " + if (it.length > 60) it.take(59) + "…" else it }

    /** "Radio Paradise Mellow Mix FLAC+meta" und "… 128k AAC" sind derselbe Sender: Name ohne Qualitätsangaben. */
    fun stationBaseName(name: String): String =
        normalize(name).split(" ").filter { it.isNotEmpty() && !quality.matches(it) }.joinToString(" ").ifEmpty { normalize(name) }

    // ---------------- Suche: Treffer finden (auch beim Tippen und mit kleinen Tippfehlern) ----------------

    /** Wie viele Buchstaben dürfen bei einem Suchwort falsch sein? Kurze Wörter genau, ab 5 einer, ab 8 zwei. */
    fun typoAllowance(word: String) = when { word.length >= 8 -> 2; word.length >= 5 -> 1; else -> 0 }

    /** Unterschied zweier Wörter in Buchstaben (Einfügen, Löschen, Tauschen), höchstens bis max (sonst max + 1). */
    fun editDistance(a: String, b: String, max: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > max) return max + 1
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            var rowMin = cur[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (cur[j] < rowMin) rowMin = cur[j]
            }
            if (rowMin > max) return max + 1
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    /**
     * Passt ein Suchwort zu einem Wort im Text? Genau, als Wortanfang (beim Tippen: "helen" findet "Helene"),
     * zusammengeschrieben ("acdc" = "ac dc") und – nur wenn fuzzy – mit kleinem Tippfehler ("fisher" = "Fischer").
     * Nie mitten im Wort ("up" findet nicht "superstar").
     */
    fun wordMatches(q: String, textWord: String, fuzzy: Boolean): Boolean {
        if (q == textWord) return true
        if (q.length >= 3 && textWord.startsWith(q)) return true
        if (!fuzzy) return false
        val max = typoAllowance(q)
        if (max == 0) return false
        // Auch beim Tippen mit Fehler: Anfang des Textworts vergleichen ("fishe" ~ "fische…")
        if (textWord.length > q.length + max && editDistance(q, textWord.substring(0, q.length), max) <= max) return true
        return editDistance(q, textWord, max) <= max
    }

    /** Alle Suchwörter (normalisiert) kommen im normalisierten Text vor? */
    fun searchMatches(normalizedText: String, queryWords: List<String>, fuzzy: Boolean = false): Boolean {
        if (queryWords.isEmpty()) return false
        val words = normalizedText.split(' ').filter { it.isNotEmpty() }
        return queryWords.all { q ->
            words.any { wordMatches(q, it, fuzzy) } ||
                // zusammengeschrieben: "acdc" passt zu "ac dc", "dietoten" zu "die toten"
                (q.length >= 4 && words.indices.any { i -> i + 1 < words.size && (words[i] + words[i + 1]).let { it == q || it.startsWith(q) } })
        }
    }

    /** Sendername passt? Wie oben, zusätzlich Wortteile ab 4 Buchstaben ("antenne" in "Rockantenne"). */
    fun stationNameMatches(normalizedName: String, queryWords: List<String>, fuzzy: Boolean = false): Boolean =
        queryWords.isNotEmpty() && (
            // Leerzeichen egal: "radio7" = "Radio 7"
            queryWords.joinToString("").let { it.length >= 4 && normalizedName.replace(" ", "").contains(it) } ||
            queryWords.all { q ->
                (q.length >= 4 && normalizedName.contains(q)) || searchMatches(normalizedName, listOf(q), fuzzy)
            })

    /** "Radio in München", "Sender aus Köln" -> "münchen"/"köln": Füllwörter weg, der Ort sucht in den Sendernamen. */
    fun stationQuery(query: String): String {
        val w = normalize(query).split(" ").filter { it.isNotEmpty() }
        if (w.size >= 3 && w[0] in setOf("radio", "radios", "sender", "radiosender", "radiosendern") && w[1] in setOf("in", "aus", "von", "bei"))
            return w.drop(2).joinToString(" ")
        return query
    }

    /** Wie gut passt ein Sendername zur Suche? 0 = gar nicht (Teiltreffer mitten in Zahlen/Wörtern), 100 = genau. */
    fun stationRank(normalizedName: String, queryWords: List<String>): Int {
        if (queryWords.isEmpty()) return 0
        val q = queryWords.joinToString(" ")
        val cq = queryWords.joinToString("")
        val c = normalizedName.replace(" ", "")
        return when {
            normalizedName == q || c == cq -> 100
            normalizedName.startsWith("$q ") -> 90
            cq.length >= 4 && c.startsWith(cq) -> 80
            searchMatches(normalizedName, queryWords) -> 60
            stationNameMatches(normalizedName, queryWords) -> 40
            stationNameMatches(normalizedName, queryWords, fuzzy = true) -> 20
            else -> 0
        }
    }

    /** Mittlerer Wert (Ausreißer zählen nicht so stark wie beim Durchschnitt). */
    fun median(values: List<Long>): Long {
        if (values.isEmpty()) return 0L
        val v = values.sorted()
        return if (v.size % 2 == 1) v[v.size / 2] else (v[v.size / 2 - 1] + v[v.size / 2]) / 2
    }

    private val countryNames = mapOf(
        "deutschland" to "DE", "germany" to "DE", "oesterreich" to "AT", "osterreich" to "AT", "austria" to "AT",
        "schweiz" to "CH", "switzerland" to "CH", "england" to "GB", "grossbritannien" to "GB", "uk" to "GB",
        "usa" to "US", "amerika" to "US", "frankreich" to "FR", "france" to "FR", "italien" to "IT", "italia" to "IT",
        "spanien" to "ES", "espana" to "ES", "niederlande" to "NL", "holland" to "NL", "polen" to "PL", "tuerkei" to "TR", "turkei" to "TR",
    )

    /** Suche nur nach einem Land ("Österreich", "radio schweiz")? Dann der Ländercode, sonst null. */
    fun countryCodeOf(words: List<String>): String? {
        val rest = words.filter { it != "radio" && it != "sender" && it != "radios" }
        if (rest.size != 1) return null
        return countryNames[rest[0].replace("ö", "oe").replace("ü", "ue").replace("ä", "ae")]
    }

    /** "Meintest du …?": der ähnlichste Name (Sender oder Richtung) zur Eingabe, null wenn nichts nah genug ist. */
    fun didYouMean(query: String, candidates: Collection<String>): String? {
        val q = query.trim().lowercase()
        if (q.length < 4) return null
        val max = if (q.length >= 8) 3 else 2
        var best: String? = null
        var bestD = max + 1
        for (c in candidates) {
            val n = c.trim().lowercase()
            if (n == q || n.isEmpty()) continue
            val d = editDistance(q, n, max)
            if (d < bestD) { bestD = d; best = c.trim() }
        }
        return best
    }

    private val talkTags = Regex("(?i)\\b(news|talk|nachrichten|politik|politics|sprache|spoken|hörspiel|podcast|information|wort)\\b")
    private val talkNames = Regex("(?i)\\bnews\\b|nachrichten|\\bsrf ?4\\b|\\btalk\\b|info(radio| radio)|\\bwort\\b|kultur|deutschlandfunk|\\bdlf\\b|bbc radio 4|\\bnpr\\b")

    /** Wortsender (Nachrichten, Gespräche): kommt in Musik-Mixen nie infrage, auch wenn dort gerade ein "Titel" steht. */
    fun isTalkStation(tags: String, name: String): Boolean = talkTags.containsMatchIn(tags) || talkNames.containsMatchIn(name) || classicalStation.containsMatchIn(tags) || classicalStation.containsMatchIn(name)

    /** Klassik-Sender ("Radio Swiss Classic"): kein Hit-Mix-Lied. "Classic Rock" bleibt erlaubt. */
    private val classicalStation = Regex("(?i)classical|klassik|swiss classic|radio classic|barock|baroque|\\bopera\\b|\\boper\\b|\\bwdr ?3\\b|\\bswr ?2\\b|\\bhr ?2\\b|\\bsrf ?2\\b|\\bö1\\b|\\bbr ?klassik")

    /** Wie lange (ms) muss reine Sprache am Stück laufen, bevor stumm/gesperrt wird? Sender ohne Titel bekommen in den ersten 20 s mehr Zeit (Titel kommt oft später). */
    fun talkNeededMs(noTitle: Boolean, sinceTuneMs: Long): Long = if (noTitle && sinceTuneMs < 20_000L) 6_000L else 3_000L

    private val kidsStationRx = Regex("(?i)kinder|märchen|maerchen|hörspiel|hoerspiel|geschichten|kids|children|schwany")

    /** Kindersender im Heimatland: Sprache (Geschichten) ist im Kinder-Mix gewollt. Land leer = unbekannt, wird erlaubt. */
    fun kidsStoryStation(tags: String, name: String, country: String, home: Set<String>): Boolean =
        (country.isEmpty() || country.uppercase() in home) && kidsStationRx.containsMatchIn("$tags $name")

    /** Läuft dieses Lied gerade im Player (Titel vom Sender)? Dann ist es auch in Listen LIVE. */
    fun playingMatches(playerText: String, title: String, artistLine: String): Boolean {
        val cur = Scanner.normalize(playerText)
        val t = Scanner.normalize(title)
        val a = Scanner.normalize(artistLine.substringBefore(" · "))
        return t.length >= 3 && cur.contains(t) && (a.isEmpty() || cur.contains(a.split(' ').first()))
    }

    /** Titel eines Weihnachtsliedes (für "Mehr wie …": Thema geht vor Ähnlichkeit). */
    fun isXmasSong(title: String): Boolean = XMAS.containsMatchIn(title)
    private val XMAS = Regex("(?i)christmas|xmas|weihnacht|santa claus|jingle bell|navidad|rudolph|sleigh|mistletoe|let it snow|snowman|winter wonderland|silent night|stille nacht|tannenbaum|\\badvent\\b|nikolaus|leise rieselt|frosty|wonderful christmastime")
}
